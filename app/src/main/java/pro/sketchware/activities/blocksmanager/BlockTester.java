package pro.sketchware.activities.blocksmanager;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;
import mod.jbk.build.BuiltInLibraries;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Sketchware Arena: tests a custom block in a throw-away (dummy) project before it is used.
 * <p>
 * A screen like the ones Sketchware generates is written with the views / variables the block's parameters need,
 * the block is used in it with sample values (text, number, view…), its files are put in the dummy project's
 * package, its libraries are downloaded, and everything is compiled with the same compiler (ECJ) and the same
 * libraries (android.jar, AndroidX, Material…) as a real build, for Java 7 like new projects. Errors come back
 * as text the AI (or the user) can fix. Kotlin blocks are compiled with kotlinc (like Kotlin projects), Dart blocks
 * can't be compiled on the phone.
 */
public final class BlockTester {

    public static final String TEST_PACKAGE = "com.arena.blocktest";
    private static final String TEST_CLASS = "TestActivity";
    private static final Pattern PARAM = Pattern.compile("%(s|d|b|m\\.[A-Za-z0-9_]+)");

    /** The resources of the dummy project (blocks may use R.drawable.%s with a drawable parameter). */
    private static final String R_STUB = "package " + TEST_PACKAGE + ";\n\npublic final class R {\n"
            + "    public static final class drawable { public static final int default_image = 0x7f010000; public static final int app_icon = 0x7f010001; }\n"
            + "    public static final class layout { public static final int main = 0x7f020000; }\n"
            + "    public static final class id { public static final int linear1 = 0x7f030000; }\n"
            + "    public static final class string { public static final int app_name = 0x7f040000; }\n"
            + "    public static final class raw { }\n"
            + "    public static final class color { public static final int colorPrimary = 0x7f050000; public static final int colorAccent = 0x7f050001; }\n"
            + "}\n";

    private BlockTester() {
    }

    public interface Log {
        void log(@NonNull String line);
    }

    public static final class Result {
        /** compiled without errors */
        public final boolean ok;
        /** not tested (Dart block, or compiler preparation/execution wasn't available) */
        public final boolean skipped;
        /** the compiler's errors, short and readable ("" when ok) */
        public final String errors;
        /** the dummy screen the block was tested in */
        public final String source;
        /** Structured unresolved roots, not scraped log prefixes. */
        public final Set<String> unavailableDependencies;

        Result(boolean ok, boolean skipped, String errors, String source) {
            this(ok, skipped, errors, source, java.util.Collections.emptySet());
        }

        Result(boolean ok, boolean skipped, String errors, String source, Set<String> unavailable) {
            this.unavailableDependencies = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(unavailable));
            this.ok = ok;
            this.skipped = skipped;
            this.errors = errors;
            this.source = source;
        }
    }

    /**
     * Tests the block (worker thread: may extract the compiler's files and download libraries). The dummy project is
     * deleted when everything was checked – whatever the result.
     */
    @NonNull
    public static Result test(@NonNull Context context, @NonNull Map<String, Object> block, @Nullable Log log) {
        File root = new File(context.getCacheDir(), "block_test/" + java.util.UUID.randomUUID());
        try {
            return testIn(context, block, log, root);
        } finally {
            deleteRecursively(root);
            if (log != null) log.log("🧹 Dummy project deleted");
        }
    }

    private static Result testIn(@NonNull Context context, @NonNull Map<String, Object> block, @Nullable Log log, File root) {
        String language = BlockLanguages.of(block);
        if (BlockLanguages.DART.equals(language)) {
            return new Result(false, true, "Dart blocks need the Flutter SDK, they are tested when the Flutter project is built.", "");
        }
        boolean kotlin = BlockLanguages.KOTLIN.equals(language);
        Log out = log == null ? line -> {
        } : log;
        DependencyCheck checked = resolveDependencies(context, block, out);
        if (!checked.problems.isEmpty()) return dependencyFailure(checked);
        try {
            out.log("🧪 Preparing the dummy project…");
            BuiltInLibraries.extractCompileAssets();
        } catch (Throwable t) {
            return new Result(false, true, "The compiler files couldn't be prepared: " + t.getMessage(), "");
        }
        File androidJar = new File(BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH, "android.jar");
        if (!androidJar.isFile()) return new Result(false, true, "android.jar is missing (build a project once).", "");

        deleteRecursively(root);
        File src = new File(root, "src/" + TEST_PACKAGE.replace('.', '/'));
        File classes = new File(root, "classes");
        if (!src.mkdirs() || !classes.mkdirs()) return new Result(false, true, "Can't write " + root, "");

        // classpath: android.jar + the built-in libraries (+ the block's libraries)
        StringBuilder classpath = new StringBuilder(androidJar.getAbsolutePath());
        File[] libs = BuiltInLibraries.EXTRACTED_BUILT_IN_LIBRARIES_PATH.listFiles();
        if (libs != null) for (File lib : libs) {
            File jar = new File(lib, "classes.jar");
            if (jar.isFile()) classpath.append(':').append(jar.getAbsolutePath());
        }
        File localLibs = new File(SketchwarePaths.getRootPath(), "libs/local_libs");
        for (String name : checked.names) {
            File jar = new File(localLibs, name + "/classes.jar");
            if (jar.isFile()) classpath.append(':').append(jar.getAbsolutePath());
        }

        // the block's files, in the dummy project's package
        List<File> sources = new ArrayList<>();
        List<File> kotlinSources = new ArrayList<>();
        Set<String> oldPackages = BlockAttachments.filePackages(block);
        StringBuilder xmlErrors = new StringBuilder();
        LinkedHashMap<String, Set<String>> resources = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, String> f : BlockAttachments.files(block).entrySet()) {
                String name = f.getKey();
                String lower = name.toLowerCase(Locale.ROOT);
                if (BlockAttachments.isXml(name)) {
                    // XML: must be well-formed; resources get an R field, the manifest part is merged in builds
                    boolean manifest = name.equals(BlockAttachments.MANIFEST_FILE);
                    String error = checkXml(f.getValue(), manifest);
                    if (error != null) {
                        xmlErrors.append("ERROR in ").append(name).append(" (XML)\n").append(error).append("\n----------\n");
                    }
                    out.log((error == null ? "📄 " : "❌ ") + name + (manifest
                            ? " – merged into AndroidManifest.xml when a project is built"
                            : " – res/" + name) + (error == null ? "" : ": " + error));
                    if (!manifest) {
                        int slash = name.indexOf('/');
                        String dir = slash < 0 ? "xml" : name.substring(0, slash);
                        int dash = dir.indexOf('-');
                        if (dash > 0) dir = dir.substring(0, dash);
                        String res = name.substring(slash + 1, name.length() - 4);
                        if (!dir.equals("values")) resources.computeIfAbsent(dir, k -> new LinkedHashSet<>()).add(res);
                    }
                    continue;
                }
                boolean kt = lower.endsWith(".kt");
                if (!lower.endsWith(".java") && !(kt && kotlin)) {
                    out.log("⚠ " + name + (kt ? " is a Kotlin file of a Java block, not tested" : " isn't a source file, not tested"));
                    continue;
                }
                File file = new File(src, name);
                Files.write(file.toPath(), BlockAttachments.withPackage(f.getValue(), TEST_PACKAGE, kt, oldPackages)
                        .getBytes(StandardCharsets.UTF_8));
                if (kt) kotlinSources.add(file);
                else sources.add(file);
            }
            String screen;
            try {
                screen = screenSource(block, kotlin);
            } catch (IllegalArgumentException e) {
                out.log("❌ " + e.getMessage());
                return new Result(false, false, String.valueOf(e.getMessage()), "");
            }
            File rFile = new File(src, "R.java");
            Files.write(rFile.toPath(), rStub(resources).getBytes(StandardCharsets.UTF_8));
            sources.add(rFile);
            File screenFile = new File(src, TEST_CLASS + (kotlin ? ".kt" : ".java"));
            Files.write(screenFile.toPath(), screen.getBytes(StandardCharsets.UTF_8));
            if (kotlin) kotlinSources.add(0, screenFile);
            else sources.add(0, screenFile);
            out.log("⚙ Compiling " + (sources.size() + kotlinSources.size()) + " file(s) of the dummy project"
                    + (kotlin ? " (Kotlin with kotlinc, then Java with ECJ)…" : "…"));
            String errors = "";
            if (kotlin) {
                out.log("⚙ kotlinc: " + kotlinSources.size() + " Kotlin file(s)…");
                try {
                    // like Kotlin project builds: kotlinc reads the Java sources too, then ECJ compiles them
                    List<File> all = new ArrayList<>(kotlinSources);
                    all.addAll(sources);
                    errors = compileKotlin(all, classes, classpath.toString(), root);
                } catch (Throwable t) {
                    deleteRecursively(classes);
                    return new Result(false, true, "The Kotlin compiler couldn't run: " + t, screen);
                }
            }
            if (errors.isEmpty() && !sources.isEmpty()) {
                errors = compile(sources, classes, kotlin ? classes.getAbsolutePath() + ":" + classpath : classpath.toString(), root);
            }
            deleteRecursively(classes);
            if (xmlErrors.length() > 0) errors = (xmlErrors + errors).trim();
            if (errors.isEmpty()) {
                out.log("✅ The block compiles");
                return new Result(true, false, "", screen);
            }
            int count = countErrors(errors);
            out.log("❌ " + count + " error(s)");
            return new Result(false, false, errors, screen);
        } catch (Throwable t) {
            return new Result(false, true, "The test couldn't run: " + t, "");
        }
    }

    private static final class DependencyCheck {
        final List<String> names = new ArrayList<>(), problems = new ArrayList<>();
        final Set<String> unavailable = new LinkedHashSet<>();
    }

    /** Also used when automatic compiler testing was disabled: dependency recovery must still run. */
    public static Result checkDependencies(Context context, Map<String, Object> block, @Nullable Log log) {
        if (BlockLanguages.DART.equals(BlockLanguages.of(block))) return new Result(true, false, "", "");
        DependencyCheck checked = resolveDependencies(context, block, log == null ? line -> {} : log);
        return checked.problems.isEmpty() ? new Result(true, false, "", "") : dependencyFailure(checked);
    }

    private static Result dependencyFailure(DependencyCheck checked) {
        return new Result(false, false, "ERROR in dependencies (Maven)\n" + String.join("\n", checked.problems)
                + "\n" + BlockDependencyRecovery.prompt(checked.unavailable), "", checked.unavailable);
    }

    private static DependencyCheck resolveDependencies(Context context, Map<String, Object> block, Log out) {
        DependencyCheck checked = new DependencyCheck();
        String dependencies = BlockAttachments.dependencies(block);
        if (dependencies.trim().isEmpty()) return checked;
        List<ProjectLibraryDownloader.Coordinate> coordinates = new ArrayList<>();
        try {
            for (String value : BlockDependencyRecovery.coordinates(dependencies)) {
                String[] p = value.split(":", 3);
                coordinates.add(new ProjectLibraryDownloader.Coordinate(p[0], p[1], p[2]));
            }
        } catch (IllegalArgumentException invalid) {
            checked.problems.add(invalid.getMessage());checked.unavailable.add(dependencies.trim());return checked;
        }
        if (coordinates.isEmpty()) return checked;
        List<String> names = cachedLibraries(context, coordinates);
        if (names != null) {
            out.log("📦 The block's complete dependency set was downloaded before: " + coordinates);
            checked.names.addAll(names);return checked;
        }
        try {
            out.log("📦 Resolving the block's dependencies: " + coordinates);
            ProjectLibraryDownloader.DownloadReport report = ProjectLibraryDownloader.downloadOnlyChecked(coordinates, out::log);
            checked.names.addAll(report.names);checked.problems.addAll(report.failed);checked.unavailable.addAll(report.unavailable);
            if (report.complete()) rememberLibraries(context, coordinates, report.names);
        } catch (Exception failed) {
            checked.problems.add(String.valueOf(failed.getMessage()));for (var c : coordinates) checked.unavailable.add(c.toString());
        }
        return checked;
    }

    // ------------------------------------------------------------------ downloaded libraries

    private static File librariesFile(Context context) {
        return new File(context.getFilesDir(), "block_test_libraries.properties");
    }

    private static String key(List<ProjectLibraryDownloader.Coordinate> coordinates) {
        List<String> parts = new ArrayList<>();
        for (ProjectLibraryDownloader.Coordinate c : coordinates) parts.add(c.toString());
        java.util.Collections.sort(parts);
        return "checked-v2:" + String.join(",", parts);
    }

    /** The local libraries an earlier test downloaded for these coordinates, if they are all still there; else null. */
    @Nullable
    private static synchronized List<String> cachedLibraries(Context context, List<ProjectLibraryDownloader.Coordinate> coordinates) {
        java.util.Properties p = new java.util.Properties();
        File file = librariesFile(context);
        if (!file.isFile()) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            p.load(in);
        } catch (Exception e) {
            return null;
        }
        String value = p.getProperty(key(coordinates));
        if (value == null || value.isEmpty()) return null;
        List<String> names = new ArrayList<>();
        for (String name : value.split(",")) {
            if (name.isEmpty()) continue;
            // Only prepared compiler inputs may satisfy a cached dependency set.
            File dir = new File(SketchwarePaths.getRootPath(), "libs/local_libs/" + name);
            if (!new File(dir, "classes.jar").isFile() || !new File(dir, "classes.dex").isFile()
                    || new File(dir, "classes.dex").length() == 0) return null;
            names.add(name);
        }
        return names.isEmpty() ? null : names;
    }

    private static synchronized void rememberLibraries(Context context, List<ProjectLibraryDownloader.Coordinate> coordinates,
                                                       List<String> names) {
        if (names == null || names.isEmpty()) return;
        java.util.Properties p = new java.util.Properties();
        File file = librariesFile(context);
        if (file.isFile()) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                p.load(in);
            } catch (Exception ignored) {
            }
        }
        p.setProperty(key(coordinates), String.join(",", new LinkedHashSet<>(names)));
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(file)) {
            p.store(o, "Block test: libraries per block dependencies");
        } catch (Exception ignored) {
        }
    }

    /** The R class of the dummy project, with the resources of the block's XML files. */
    private static String rStub(Map<String, Set<String>> resources) {
        if (resources.isEmpty()) return R_STUB;
        StringBuilder sb = new StringBuilder(R_STUB.substring(0, R_STUB.lastIndexOf('}')));
        int id = 0x7f100000;
        for (Map.Entry<String, Set<String>> e : resources.entrySet()) {
            String cls = e.getKey();
            String marker = "    public static final class " + cls + " {";
            int at0 = sb.indexOf(marker);
            String existing = at0 < 0 ? "" : sb.substring(at0, sb.indexOf("\n", at0));
            StringBuilder fields = new StringBuilder();
            for (String name : e.getValue()) {
                if (existing.contains(" int " + name + " ")) continue;
                fields.append(" public static final int ").append(name).append(" = 0x").append(Integer.toHexString(id++)).append(';');
            }
            int at = sb.indexOf(marker);
            if (at >= 0) sb.insert(at + marker.length(), fields);
            else sb.append(marker).append(fields).append(" }\n");
        }
        return sb.append("}\n").toString();
    }

    /** null if well-formed, otherwise the parser's error. A manifest part may be loose elements. */
    @Nullable
    static String checkXml(String xml, boolean manifestPart) {
        String text = xml.trim();
        if (text.isEmpty()) return "the file is empty";
        if (manifestPart && !text.contains("<manifest")) {
            text = "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" "
                    + "xmlns:tools=\"http://schemas.android.com/tools\">" + text.replaceAll("(?s)<\\?xml.*?\\?>", "") + "</manifest>";
        }
        try {
            org.xmlpull.v1.XmlPullParser parser = android.util.Xml.newPullParser();
            parser.setInput(new java.io.StringReader(text));
            int event;
            do {
                event = parser.next();
            } while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT);
            return null;
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
    }

    /** A field of the dummy screen: its Java and Kotlin declarations. */
    private static final class Field {
        final String java;
        final String kotlin;

        Field(String java, String kotlin) {
            this.java = java;
            this.kotlin = kotlin;
        }
    }

    private static String viewField(Map<String, Field> fields, Set<String> imports, String className, String id) {
        imports.add(className);
        String simple = className.substring(className.lastIndexOf('.') + 1);
        fields.put(id, new Field("private " + simple + " " + id + ";", "private lateinit var " + id + ": " + simple));
        return id;
    }

    private static String field(Map<String, Field> fields, String name, String java, String kotlin) {
        fields.put(name, new Field(java, kotlin));
        return name;
    }

    @NonNull
    static String screenSource(@NonNull Map<String, Object> block) {
        return screenSource(block, false);
    }

    /**
     * The dummy screen: fields for what the parameters need, the block used once with sample values. Kotlin: a
     * Kotlin Activity like the ones of Kotlin projects (numbers are Double, views are fields).
     */
    @NonNull
    static String screenSource(@NonNull Map<String, Object> block, boolean kotlin) {
        String spec = String.valueOf(block.get("spec"));
        String type = String.valueOf(block.get("type") == null ? " " : block.get("type"));
        String code = String.valueOf(block.get("code") == null ? "" : block.get("code"));
        LinkedHashSet<String> imports = new LinkedHashSet<>();
        imports.add("androidx.appcompat.app.AppCompatActivity");
        imports.add("android.os.Bundle");
        imports.add("android.view.View");
        imports.add("java.util.ArrayList");
        imports.add("java.util.HashMap");
        LinkedHashMap<String, Field> fields = new LinkedHashMap<>();
        List<String> args = new ArrayList<>();
        Matcher m = PARAM.matcher(spec);
        while (m.find()) {
            String p = m.group(1);
            switch (p) {
                case "s" -> args.add("\"Hello\"");
                case "d" -> args.add(kotlin ? "1.0" : "1");
                case "b" -> args.add("true");
                default -> {
                    String lower = p.substring(2).toLowerCase(Locale.ROOT);
                    switch (lower) {
                        case "textview" -> args.add(viewField(fields, imports, "android.widget.TextView", "textview1"));
                        case "edittext" -> args.add(viewField(fields, imports, "android.widget.EditText", "edittext1"));
                        case "imageview" -> args.add(viewField(fields, imports, "android.widget.ImageView", "imageview1"));
                        case "listview" -> args.add(viewField(fields, imports, "android.widget.ListView", "listview1"));
                        case "button" -> args.add(viewField(fields, imports, "android.widget.Button", "button1"));
                        case "checkbox" -> args.add(viewField(fields, imports, "android.widget.CheckBox", "checkbox1"));
                        case "switch" -> args.add(viewField(fields, imports, "android.widget.Switch", "switch1"));
                        case "seekbar" -> args.add(viewField(fields, imports, "android.widget.SeekBar", "seekbar1"));
                        case "progressbar" -> args.add(viewField(fields, imports, "android.widget.ProgressBar", "progressbar1"));
                        case "webview" -> args.add(viewField(fields, imports, "android.webkit.WebView", "webview1"));
                        case "spinner" -> args.add(viewField(fields, imports, "android.widget.Spinner", "spinner1"));
                        case "recyclerview" -> args.add(viewField(fields, imports, "androidx.recyclerview.widget.RecyclerView", "recyclerview1"));
                        case "linearlayout", "layout", "view" -> args.add(viewField(fields, imports, "android.widget.LinearLayout", "linear1"));
                        case "varmap" -> args.add(field(fields, "map", "private HashMap<String, Object> map = new HashMap<>();",
                                "private var map: HashMap<String, Any> = HashMap()"));
                        case "liststr", "list" -> args.add(field(fields, "listStr", "private ArrayList<String> listStr = new ArrayList<>();",
                                "private var listStr: ArrayList<String> = ArrayList()"));
                        case "listint" -> args.add(field(fields, "listNum", "private ArrayList<Double> listNum = new ArrayList<>();",
                                "private var listNum: ArrayList<Double> = ArrayList()"));
                        case "listmap" -> args.add(field(fields, "listMap", "private ArrayList<HashMap<String, Object>> listMap = new ArrayList<>();",
                                "private var listMap: ArrayList<HashMap<String, Any>> = ArrayList()"));
                        case "intent" -> {
                            imports.add("android.content.Intent");
                            args.add(field(fields, "intent1", "private Intent intent1 = new Intent();", "private var intent1: Intent = Intent()"));
                        }
                        case "activity" -> args.add(TEST_CLASS);
                        case "color" -> args.add(kotlin ? "0xFF2196F3.toInt()" : "0xFF2196F3");
                        case "drawable", "resicon", "image" -> args.add("default_image");
                        case "calendar" -> {
                            imports.add("java.util.Calendar");
                            args.add(field(fields, "calendar", "private Calendar calendar = Calendar.getInstance();",
                                    "private var calendar: Calendar = Calendar.getInstance()"));
                        }
                        case "timer" -> {
                            imports.add("java.util.Timer");
                            args.add(field(fields, "timer", "private Timer timer = new Timer();", "private var timer: Timer = Timer()"));
                        }
                        case "file" -> {
                            imports.add("android.content.SharedPreferences");
                            args.add(field(fields, "sp", "private SharedPreferences sp;", "private lateinit var sp: SharedPreferences"));
                        }
                        case "varstr" -> args.add(field(fields, "text", "private String text = \"\";", "private var text: String = \"\""));
                        case "varint" -> args.add(field(fields, "number", "private double number = 0;", "private var number: Double = 0.0"));
                        case "varbool" -> args.add(field(fields, "flag", "private boolean flag = false;", "private var flag: Boolean = false"));
                        default -> args.add(viewField(fields, imports, "android.widget.LinearLayout", "linear1"));
                    }
                }
            }
        }
        // the two inner areas ("c" / "e" blocks), always passed like the code generator does
        args.add(kotlin ? "android.util.Log.d(\"BlockTest\", \"inside 1\")" : "android.util.Log.d(\"BlockTest\", \"inside 1\");");
        args.add(kotlin ? "android.util.Log.d(\"BlockTest\", \"inside 2\")" : "android.util.Log.d(\"BlockTest\", \"inside 2\");");
        String formatted;
        try {
            formatted = String.format(Locale.ROOT, code, args.toArray(new Object[0]));
        } catch (Exception e) {
            throw new IllegalArgumentException("The block's code can't be filled with its parameters (" + e
                    + "). Use one %s (or %1$s, %2$s…) per parameter of the spec, then the inner areas; write a literal "
                    + "percent sign as %%.");
        }
        for (String i : BlockAttachments.cleanImports(block, !kotlin)) imports.add(i);
        StringBuilder sb = new StringBuilder();
        if (kotlin) {
            sb.append("package ").append(TEST_PACKAGE).append("\n\n");
            for (String i : imports) sb.append("import ").append(i).append('\n');
            sb.append("\nclass ").append(TEST_CLASS).append(" : AppCompatActivity() {\n\n");
            for (Field f : fields.values()) sb.append("    ").append(f.kotlin).append('\n');
            sb.append("\n    override fun onCreate(savedInstanceState: Bundle?) {\n")
                    .append("        super.onCreate(savedInstanceState)\n        initializeLogic()\n    }\n\n");
            sb.append("    private fun initializeLogic() {\n");
            switch (type) {
                case "s" -> sb.append("        val _result: String = ").append(formatted).append('\n');
                case "d" -> sb.append("        val _result: Double = (").append(formatted).append(").toDouble()\n");
                case "b" -> sb.append("        val _result: Boolean = ").append(formatted).append('\n');
                default -> sb.append("        ").append(formatted.replace("\n", "\n        ")).append('\n');
            }
            if (type.equals("s") || type.equals("d") || type.equals("b")) {
                sb.append("        android.util.Log.d(\"BlockTest\", _result.toString())\n");
            }
            sb.append("    }\n}\n");
            return sb.toString();
        }
        sb.append("package ").append(TEST_PACKAGE).append(";\n\n");
        for (String i : imports) sb.append("import ").append(i).append(";\n");
        sb.append("\npublic class ").append(TEST_CLASS).append(" extends AppCompatActivity {\n\n");
        for (Field f : fields.values()) sb.append("    ").append(f.java).append('\n');
        sb.append("\n    @Override\n    protected void onCreate(Bundle _savedInstanceState) {\n")
                .append("        super.onCreate(_savedInstanceState);\n        initializeLogic();\n    }\n\n");
        sb.append("    private void initializeLogic() {\n");
        switch (type) {
            case "s" -> sb.append("        String _result = ").append(formatted).append(";\n");
            case "d" -> sb.append("        double _result = ").append(formatted).append(";\n");
            case "b" -> sb.append("        boolean _result = ").append(formatted).append(";\n");
            default -> sb.append("        ").append(formatted.replace("\n", "\n        ")).append('\n');
        }
        sb.append("    }\n}\n");
        return sb.toString();
    }

    /**
     * Compiles Kotlin sources with kotlinc (the compiler of Kotlin project builds) against the Java classes already
     * compiled into {@code classes}. Returns "" or the errors.
     */
    private static String compileKotlin(List<File> sources, File classes, String classpath, File root) {
        org.jetbrains.kotlin.cli.jvm.K2JVMCompiler compiler = new org.jetbrains.kotlin.cli.jvm.K2JVMCompiler();
        mod.hey.studios.compiler.kotlin.DiagnosticCollector collector = new mod.hey.studios.compiler.kotlin.DiagnosticCollector();
        org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments args =
                new org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments();
        File kotlinHome = new File(root, "kotlin_home");
        //noinspection ResultOfMethodCallIgnored
        kotlinHome.mkdirs();
        args.setCompileJava(false);
        args.setIncludeRuntime(false);
        args.setNoJdk(true);
        args.setNoReflect(true);
        args.setNoStdlib(true);
        args.setKotlinHome(kotlinHome.getAbsolutePath());
        args.setDestination(classes.getAbsolutePath());
        args.setClasspath(classes.getAbsolutePath() + ":" + classpath);
        List<String> paths = new ArrayList<>();
        for (File f : sources) paths.add(f.getAbsolutePath());
        args.setFreeArgs(paths);
        compiler.exec(collector, org.jetbrains.kotlin.config.Services.EMPTY, args);
        if (!collector.hasErrors()) return "";
        String text = collector.getDiagnostics(false);
        String prefix = new File(root, "src").getAbsolutePath() + "/";
        text = text.replace(prefix + TEST_PACKAGE.replace('.', '/') + "/", "").replace(prefix, "");
        if (text.length() > 5000) text = text.substring(0, 5000) + "…";
        return text.trim();
    }

    private static String compile(List<File> sources, File classes, String classpath, File root) {
        StringBuilder err = new StringBuilder();
        OutputStream errStream = new OutputStream() {
            @Override
            public void write(int b) {
                err.append((char) b);
            }
        };
        OutputStream nothing = new OutputStream() {
            @Override
            public void write(int b) {
            }
        };
        List<String> args = new ArrayList<>();
        args.add("-1.7");
        args.add("-nowarn");
        args.add("-proc:none");
        args.add("-encoding");
        args.add("UTF-8");
        args.add("-d");
        args.add(classes.getAbsolutePath());
        args.add("-cp");
        args.add(classpath);
        for (File f : sources) args.add(f.getAbsolutePath());
        try (PrintWriter outWriter = new PrintWriter(nothing); PrintWriter errWriter = new PrintWriter(errStream)) {
            org.eclipse.jdt.internal.compiler.batch.Main main =
                    new org.eclipse.jdt.internal.compiler.batch.Main(outWriter, errWriter, false, null, null);
            boolean compiled = main.compile(args.toArray(new String[0]));
            errWriter.flush();
            if (compiled && main.globalErrorsCount == 0) return "";
            if (err.length() == 0) err.append("ERROR: compiler did not complete successfully");
        }
        String text = new String(err.toString().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        String prefix = new File(root, "src").getAbsolutePath() + "/";
        text = text.replace(prefix + TEST_PACKAGE.replace('.', '/') + "/", "").replace(prefix, "");
        // only the errors (no warnings), short
        StringBuilder sb = new StringBuilder();
        for (String part : text.split("----------")) {
            String p = part.trim();
            if (p.isEmpty() || !p.contains("ERROR")) continue;
            sb.append(p).append("\n\n");
            if (sb.length() > 5000) {
                sb.append("…");
                break;
            }
        }
        String result = sb.toString().trim();
        return result.isEmpty() ? text.trim() : result;
    }

    private static int countErrors(String errors) {
        int count = 0;
        Matcher m = Pattern.compile("ERROR( in|\\n|\\r)").matcher(errors);
        while (m.find()) count++;
        return Math.max(1, count);
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File c : children) deleteRecursively(c);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
