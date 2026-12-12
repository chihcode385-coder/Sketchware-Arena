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
 * as text the AI (or the user) can fix. Kotlin and Dart blocks can't be compiled on the phone this way.
 */
public final class BlockTester {

    public static final String TEST_PACKAGE = "com.arena.blocktest";
    private static final String TEST_CLASS = "TestActivity";
    private static final Pattern COORDINATE = Pattern.compile("([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.+\\-]+)");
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
        /** not tested (Kotlin / Dart block, or the compiler isn't available) */
        public final boolean skipped;
        /** the compiler's errors, short and readable ("" when ok) */
        public final String errors;
        /** the dummy screen the block was tested in */
        public final String source;

        Result(boolean ok, boolean skipped, String errors, String source) {
            this.ok = ok;
            this.skipped = skipped;
            this.errors = errors;
            this.source = source;
        }
    }

    /** Tests the block (worker thread: may extract the compiler's files and download libraries). */
    @NonNull
    public static Result test(@NonNull Context context, @NonNull Map<String, Object> block, @Nullable Log log) {
        String language = BlockLanguages.of(block);
        if (!BlockLanguages.JAVA.equals(language)) {
            return new Result(false, true, BlockLanguages.DART.equals(language)
                    ? "Dart blocks need the Flutter SDK, they are tested when the Flutter project is built."
                    : "Kotlin blocks need the Kotlin compiler of a project build, they are tested when the project is built.", "");
        }
        Log out = log == null ? line -> {
        } : log;
        try {
            out.log("🧪 Preparing the dummy project…");
            BuiltInLibraries.extractCompileAssets();
        } catch (Throwable t) {
            return new Result(false, true, "The compiler files couldn't be prepared: " + t.getMessage(), "");
        }
        File androidJar = new File(BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH, "android.jar");
        if (!androidJar.isFile()) return new Result(false, true, "android.jar is missing (build a project once).", "");

        File root = new File(context.getCacheDir(), "block_test");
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
        String dependencies = BlockAttachments.dependencies(block);
        if (!dependencies.trim().isEmpty()) {
            List<ProjectLibraryDownloader.Coordinate> coordinates = new ArrayList<>();
            Matcher m = COORDINATE.matcher(dependencies);
            while (m.find()) coordinates.add(new ProjectLibraryDownloader.Coordinate(m.group(1), m.group(2), m.group(3)));
            if (!coordinates.isEmpty()) {
                out.log("📦 Downloading the block's libraries: " + coordinates);
                List<String> names = ProjectLibraryDownloader.downloadOnly(coordinates, message -> {
                    if (message.startsWith("!")) out.log("   " + message);
                });
                File localLibs = new File(SketchwarePaths.getRootPath(), "libs/local_libs");
                for (String name : names) {
                    File jar = new File(localLibs, name + "/classes.jar");
                    if (jar.isFile()) classpath.append(':').append(jar.getAbsolutePath());
                }
            }
        }

        // the block's files, in the dummy project's package
        List<File> sources = new ArrayList<>();
        Set<String> oldPackages = BlockAttachments.filePackages(block);
        try {
            for (Map.Entry<String, String> f : BlockAttachments.files(block).entrySet()) {
                String name = f.getKey();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".java")) {
                    out.log("⚠ " + name + " isn't a Java file, not tested");
                    continue;
                }
                File file = new File(src, name);
                Files.write(file.toPath(), BlockAttachments.withPackage(f.getValue(), TEST_PACKAGE, false, oldPackages)
                        .getBytes(StandardCharsets.UTF_8));
                sources.add(file);
            }
            String screen;
            try {
                screen = screenSource(block);
            } catch (IllegalArgumentException e) {
                out.log("❌ " + e.getMessage());
                return new Result(false, false, String.valueOf(e.getMessage()), "");
            }
            File rFile = new File(src, "R.java");
            Files.write(rFile.toPath(), R_STUB.getBytes(StandardCharsets.UTF_8));
            sources.add(rFile);
            File screenFile = new File(src, TEST_CLASS + ".java");
            Files.write(screenFile.toPath(), screen.getBytes(StandardCharsets.UTF_8));
            sources.add(0, screenFile);
            out.log("⚙ Compiling " + sources.size() + " file(s) of the dummy project…");
            String errors = compile(sources, classes, classpath.toString(), root);
            deleteRecursively(classes);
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

    /** The dummy screen: fields for what the parameters need, the block used once with sample values. */
    @NonNull
    static String screenSource(@NonNull Map<String, Object> block) {
        String spec = String.valueOf(block.get("spec"));
        String type = String.valueOf(block.get("type") == null ? " " : block.get("type"));
        String code = String.valueOf(block.get("code") == null ? "" : block.get("code"));
        LinkedHashSet<String> imports = new LinkedHashSet<>();
        imports.add("androidx.appcompat.app.AppCompatActivity");
        imports.add("android.os.Bundle");
        imports.add("android.view.View");
        imports.add("java.util.ArrayList");
        imports.add("java.util.HashMap");
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        List<String> args = new ArrayList<>();
        Matcher m = PARAM.matcher(spec);
        while (m.find()) {
            String p = m.group(1);
            switch (p) {
                case "s" -> args.add("\"Hello\"");
                case "d" -> args.add("1");
                case "b" -> args.add("true");
                default -> {
                    String menu = p.substring(2);
                    String lower = menu.toLowerCase(Locale.ROOT);
                    switch (lower) {
                        case "textview" -> args.add(view(fields, imports, "android.widget.TextView", "textview1"));
                        case "edittext" -> args.add(view(fields, imports, "android.widget.EditText", "edittext1"));
                        case "imageview" -> args.add(view(fields, imports, "android.widget.ImageView", "imageview1"));
                        case "listview" -> args.add(view(fields, imports, "android.widget.ListView", "listview1"));
                        case "button" -> args.add(view(fields, imports, "android.widget.Button", "button1"));
                        case "checkbox" -> args.add(view(fields, imports, "android.widget.CheckBox", "checkbox1"));
                        case "switch" -> args.add(view(fields, imports, "android.widget.Switch", "switch1"));
                        case "seekbar" -> args.add(view(fields, imports, "android.widget.SeekBar", "seekbar1"));
                        case "progressbar" -> args.add(view(fields, imports, "android.widget.ProgressBar", "progressbar1"));
                        case "webview" -> args.add(view(fields, imports, "android.webkit.WebView", "webview1"));
                        case "spinner" -> args.add(view(fields, imports, "android.widget.Spinner", "spinner1"));
                        case "recyclerview" -> args.add(view(fields, imports, "androidx.recyclerview.widget.RecyclerView", "recyclerview1"));
                        case "linearlayout", "layout" -> args.add(view(fields, imports, "android.widget.LinearLayout", "linear1"));
                        case "view" -> args.add(view(fields, imports, "android.widget.LinearLayout", "linear1"));
                        case "varmap" -> {
                            fields.put("map", "private HashMap<String, Object> map = new HashMap<>();");
                            args.add("map");
                        }
                        case "liststr" -> {
                            fields.put("listStr", "private ArrayList<String> listStr = new ArrayList<>();");
                            args.add("listStr");
                        }
                        case "listint" -> {
                            fields.put("listNum", "private ArrayList<Double> listNum = new ArrayList<>();");
                            args.add("listNum");
                        }
                        case "listmap" -> {
                            fields.put("listMap", "private ArrayList<HashMap<String, Object>> listMap = new ArrayList<>();");
                            args.add("listMap");
                        }
                        case "list" -> {
                            fields.put("listStr", "private ArrayList<String> listStr = new ArrayList<>();");
                            args.add("listStr");
                        }
                        case "intent" -> {
                            imports.add("android.content.Intent");
                            fields.put("intent", "private Intent intent = new Intent();");
                            args.add("intent");
                        }
                        case "activity" -> args.add(TEST_CLASS);
                        case "color" -> args.add("0xFF2196F3");
                        case "drawable", "resicon", "image" -> args.add("default_image");
                        case "calendar" -> {
                            imports.add("java.util.Calendar");
                            fields.put("calendar", "private Calendar calendar = Calendar.getInstance();");
                            args.add("calendar");
                        }
                        case "timer" -> {
                            imports.add("java.util.Timer");
                            fields.put("timer", "private Timer timer = new Timer();");
                            args.add("timer");
                        }
                        case "file" -> {
                            imports.add("android.content.SharedPreferences");
                            fields.put("sp", "private SharedPreferences sp;");
                            args.add("sp");
                        }
                        case "varstr" -> {
                            fields.put("text", "private String text = \"\";");
                            args.add("text");
                        }
                        case "varint" -> {
                            fields.put("number", "private double number = 0;");
                            args.add("number");
                        }
                        case "varbool" -> {
                            fields.put("flag", "private boolean flag = false;");
                            args.add("flag");
                        }
                        default -> args.add(view(fields, imports, "android.widget.LinearLayout", "linear1"));
                    }
                }
            }
        }
        // the two inner areas (\"c\" / \"e\" blocks), always passed like the code generator does
        args.add("android.util.Log.d(\"BlockTest\", \"inside 1\");");
        args.add("android.util.Log.d(\"BlockTest\", \"inside 2\");");
        String formatted;
        try {
            formatted = String.format(Locale.ROOT, code, args.toArray(new Object[0]));
        } catch (Exception e) {
            throw new IllegalArgumentException("The block's code can't be filled with its parameters (" + e
                    + "). Use one %s (or %1$s, %2$s…) per parameter of the spec, then the inner areas; write a literal "
                    + "percent sign as %%.");
        }
        for (String i : BlockAttachments.cleanImports(block, true)) imports.add(i);
        StringBuilder sb = new StringBuilder();
        sb.append("package ").append(TEST_PACKAGE).append(";\n\n");
        for (String i : imports) sb.append("import ").append(i).append(";\n");
        sb.append("\npublic class ").append(TEST_CLASS).append(" extends AppCompatActivity {\n\n");
        for (String f : fields.values()) sb.append("    ").append(f).append('\n');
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

    private static String view(Map<String, String> fields, Set<String> imports, String className, String id) {
        imports.add(className);
        String simple = className.substring(className.lastIndexOf('.') + 1);
        fields.put(id, "private " + simple + " " + id + ";");
        return id;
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
            main.compile(args.toArray(new String[0]));
            errWriter.flush();
            if (main.globalErrorsCount == 0) return "";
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
        Matcher m = Pattern.compile("ERROR in").matcher(errors);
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
