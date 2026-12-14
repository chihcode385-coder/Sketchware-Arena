package pro.sketchware.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/**
 * The Android modules of a project (Gradle subprojects like {@code :core} or {@code :libs:ui} of an imported
 * Android Studio project), kept in {@code data/<sc_id>/files/modules/<name>} with an index {@code modules.json}.
 * <ul>
 *     <li>Sketchware's own build merges the enabled modules into the app ({@link ModuleBuildMerger}): their
 *     Java/Kotlin sources, resources (R class of their namespace), assets, manifest entries and JARs.</li>
 *     <li>Gradle builds (Terminal Android / GitHub Actions / exported project) get them as real subprojects:
 *     {@code include ':name'} in settings.gradle and {@code implementation project(':name')} in the app
 *     ({@link #writeIntoGradleProject}).</li>
 * </ul>
 * Pure Java (no Android APIs) so it can be tested on the JVM.
 */
public final class AndroidModules {

    public static final String TYPE_ANDROID_LIBRARY = "android-library";
    public static final String TYPE_JAVA_LIBRARY = "java-library";
    public static final String TYPE_KOTLIN_JVM = "kotlin-jvm";
    public static final String TYPE_ANDROID_APP = "android-app";
    public static final String TYPE_DYNAMIC_FEATURE = "dynamic-feature";
    public static final String TYPE_OTHER = "other";

    public static final String INDEX_FILE = "modules.json";
    /** Root files of the imported project the modules' build scripts use (version catalog). */
    public static final String SHARED_DIR = "_gradle";
    /** Kotlin Gradle plugin for Kotlin/JVM modules (Android modules use the built-in Kotlin of AGP 9). */
    static final String KOTLIN_GRADLE_PLUGIN = "org.jetbrains.kotlin:kotlin-gradle-plugin:2.2.21";

    /** Folders of Sketchware's Gradle project a module can't use. */
    static final Set<String> RESERVED_GRADLE_DIRS = new HashSet<>(Arrays.asList(
            "app", "bin", "gen", "build", "gradle", ".gradle", ".sketchware"));

    private static final Set<String> SKIPPED_DIRS = new HashSet<>(Arrays.asList(
            "build", ".gradle", ".cxx", ".externalNativeBuild", ".idea", ".git", ".kotlin"));

    public interface Logger {
        void log(String message);
    }

    /** One module. */
    public static final class Module {
        /** folder name in the modules folder */
        public String name;
        /** Gradle path, e.g. ":core:ui" */
        public String gradlePath;
        public String type = TYPE_OTHER;
        /** merged into the app / included in Gradle builds */
        public boolean enabled = true;
        /** the app module of the imported project depends on it (directly or through other modules) */
        public boolean appDependency;
        public File dir;

        /** Android / Java / Kotlin libraries can be built with the app. */
        public boolean isBuildable() {
            return TYPE_ANDROID_LIBRARY.equals(type) || TYPE_JAVA_LIBRARY.equals(type) || TYPE_KOTLIN_JVM.equals(type);
        }

        public boolean isAndroid() {
            return TYPE_ANDROID_LIBRARY.equals(type);
        }

        /** Folder of the module in a Gradle project: ":libs:ui" → libs/ui */
        public String gradleDir() {
            String p = gradlePath == null || gradlePath.isEmpty() ? name : gradlePath;
            while (p.startsWith(":")) p = p.substring(1);
            return p.replace(':', '/');
        }

        public File manifest() {
            return new File(dir, "src/main/AndroidManifest.xml");
        }

        /** Namespace (R class package) from build.gradle, else the manifest package; "" if none. */
        public String namespace() {
            return namespaceOf(dir);
        }
    }

    private AndroidModules() {
    }

    // ------------------------------------------------------------------ index

    /** Modules of a modules folder (the index + module folders added by hand). */
    public static List<Module> list(File modulesDir) {
        List<Module> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        File index = new File(modulesDir, INDEX_FILE);
        if (index.isFile()) {
            try {
                JSONArray array = new JSONArray(read(index));
                for (int i = 0; i < array.length(); i++) {
                    JSONObject o = array.optJSONObject(i);
                    if (o == null) continue;
                    String name = o.optString("name", "");
                    if (!isValidName(name) || seen.contains(name)) continue;
                    File dir = new File(modulesDir, name);
                    if (!dir.isDirectory()) continue;
                    Module m = new Module();
                    m.name = name;
                    m.dir = dir;
                    m.gradlePath = o.optString("path", ":" + name);
                    m.type = o.optString("type", detectType(dir));
                    m.enabled = o.optBoolean("enabled", true);
                    m.appDependency = o.optBoolean("appDependency", false);
                    out.add(m);
                    seen.add(name);
                }
            } catch (Exception ignored) {
                /* rebuilt from the folders below */
            }
        }
        File[] dirs = modulesDir.listFiles(File::isDirectory);
        if (dirs != null) {
            Arrays.sort(dirs, Comparator.comparing(File::getName));
            for (File dir : dirs) {
                if (!isValidName(dir.getName()) || seen.contains(dir.getName())) continue;
                Module m = new Module();
                m.name = dir.getName();
                m.dir = dir;
                m.gradlePath = ":" + m.name;
                m.type = detectType(dir);
                m.enabled = m.isBuildable();
                out.add(m);
            }
        }
        return out;
    }

    public static void save(File modulesDir, List<Module> modules) throws IOException {
        JSONArray array = new JSONArray();
        try {
            for (Module m : modules) {
                JSONObject o = new JSONObject();
                o.put("name", m.name);
                o.put("path", m.gradlePath);
                o.put("type", m.type);
                o.put("enabled", m.enabled);
                o.put("appDependency", m.appDependency);
                array.put(o);
            }
            write(new File(modulesDir, INDEX_FILE), array.toString(2));
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
    }

    /** Module folder names: no separators, not the shared folder. */
    static boolean isValidName(String name) {
        return name != null && !name.isEmpty() && !name.startsWith("_") && !name.startsWith(".")
                && !name.contains("/") && !name.contains("\\") && !name.equals("..");
    }

    // ------------------------------------------------------------------ single module (Sketchware Arena)

    /** A folder can be imported as a module if it has a build script or sources. */
    public static boolean looksLikeModule(File dir) {
        return dir != null && dir.isDirectory() && (buildScript(dir) != null
                || new File(dir, "src/main/AndroidManifest.xml").isFile() || new File(dir, "src").isDirectory());
    }

    /** Folder name for a new module: the source folder's name made safe and unique. */
    static String uniqueName(File modulesDir, String wanted) {
        String base = wanted.replaceAll("[^A-Za-z0-9_.-]", "_").replaceFirst("^[_.]+", "");
        if (base.isEmpty()) base = "module";
        String name = base;
        for (int i = 2; new File(modulesDir, name).exists(); i++) name = base + i;
        return name;
    }

    /**
     * Copies one module folder into {@code modulesDir} (build outputs skipped) and adds it to the index.
     *
     * @throws IOException if the folder isn't a module or can't be copied
     */
    public static Module importModule(File source, File modulesDir) throws IOException {
        if (!looksLikeModule(source)) throw new IOException("Not a module folder: " + source.getName());
        if (source.getCanonicalPath().startsWith(modulesDir.getCanonicalPath() + File.separator)) {
            throw new IOException("The folder is already inside the modules folder");
        }
        List<Module> modules = list(modulesDir);
        Module m = new Module();
        m.name = uniqueName(modulesDir, source.getName());
        m.dir = new File(modulesDir, m.name);
        mirror(source, m.dir);
        m.gradlePath = ":" + m.name;
        m.type = detectType(m.dir);
        m.enabled = m.isBuildable();
        modules.add(m);
        save(modulesDir, modules);
        return m;
    }

    /** Error message for a new module folder name, or null. */
    public static String validateNewName(File modulesDir, String name) {
        if (!isValidName(name) || !name.matches("[A-Za-z0-9_.-]+")) return "invalid";
        if (new File(modulesDir, name).exists()) return "exists";
        return null;
    }

    /**
     * Renames a module folder and its Gradle path (":old" → ":new", ":group:old" → ":group:new") and saves the index.
     */
    public static void renameModule(File modulesDir, List<Module> modules, Module module, String newName) throws IOException {
        File target = new File(modulesDir, newName);
        if (target.exists()) throw new IOException("Exists: " + newName);
        if (!module.dir.renameTo(target)) throw new IOException("Can't rename " + module.dir.getName());
        String path = module.gradlePath == null || module.gradlePath.isEmpty() ? ":" + module.name : module.gradlePath;
        int colon = path.lastIndexOf(':');
        module.gradlePath = (colon >= 0 ? path.substring(0, colon + 1) : ":") + newName;
        module.name = newName;
        module.dir = target;
        save(modulesDir, modules);
    }

    // ------------------------------------------------------------------ import

    /**
     * Copies the modules of an Android Studio project (all subprojects of settings.gradle except the app module)
     * into {@code modulesDir}. The modules the app depends on are enabled.
     *
     * @param appGradle build script of the app module (its {@code project(':x')} dependencies)
     */
    public static List<Module> importModules(File projectRoot, File appModuleDir, String appGradle, File modulesDir,
                                             Logger logger) throws IOException {
        Logger log = logger == null ? m -> {
        } : logger;
        Map<String, File> includes = settingsIncludes(projectRoot);
        String appCanonical = appModuleDir == null ? "" : appModuleDir.getCanonicalPath();
        /* folders of all modules: a module inside another one isn't copied twice */
        Set<String> moduleDirs = new HashSet<>();
        for (File dir : includes.values()) moduleDirs.add(dir.getCanonicalPath());

        Map<String, Module> byPath = new LinkedHashMap<>();
        Set<String> names = new HashSet<>();
        for (Map.Entry<String, File> e : includes.entrySet()) {
            File dir = e.getValue();
            if (!dir.isDirectory() || dir.getCanonicalPath().equals(appCanonical)) continue;
            if (buildScript(dir) == null && !new File(dir, "src/main/AndroidManifest.xml").isFile()) {
                continue; // a folder grouping other modules
            }
            Module m = new Module();
            m.gradlePath = e.getKey();
            String base = e.getKey().replaceFirst("^:+", "").replace(':', '-').replaceAll("[^A-Za-z0-9_.-]", "_");
            if (base.isEmpty()) base = "module";
            String name = base;
            for (int i = 2; names.contains(name.toLowerCase(Locale.ROOT)); i++) name = base + i;
            names.add(name.toLowerCase(Locale.ROOT));
            m.name = name;
            m.dir = new File(modulesDir, name);
            m.type = detectType(dir);
            deleteRecursively(m.dir);
            int files = copyModule(dir, m.dir, moduleDirs);
            byPath.put(m.gradlePath, m);
            log.log("Module " + m.gradlePath + " (" + m.type + "): " + files + " files");
        }
        if (byPath.isEmpty()) return new ArrayList<>();

        /* the modules the app needs: its project(...) dependencies and theirs */
        Set<String> needed = new LinkedHashSet<>();
        List<String> queue = new ArrayList<>(projectDependencies(appGradle == null ? "" : appGradle, byPath.keySet()));
        while (!queue.isEmpty()) {
            String path = queue.remove(0);
            if (!needed.add(path)) continue;
            Module m = byPath.get(path);
            if (m == null) continue;
            String script = buildScript(m.dir);
            if (script != null) queue.addAll(projectDependencies(script, byPath.keySet()));
        }
        for (Module m : byPath.values()) {
            m.appDependency = needed.contains(m.gradlePath);
            m.enabled = m.isBuildable() && (m.appDependency || needed.isEmpty());
            if (!m.isBuildable()) log.log("  " + m.gradlePath + " is kept but not built (" + m.type + ")");
        }

        File catalog = new File(projectRoot, "gradle/libs.versions.toml");
        if (catalog.isFile()) {
            copyFile(catalog, new File(modulesDir, SHARED_DIR + "/libs.versions.toml"));
        }
        List<Module> list = new ArrayList<>(byPath.values());
        save(modulesDir, list);
        return list;
    }

    /**
     * Subprojects of settings.gradle(.kts): Gradle path → folder. Without a settings file, folders with a
     * build script (up to 2 levels deep) are the modules.
     */
    public static Map<String, File> settingsIncludes(File root) {
        Map<String, File> out = new LinkedHashMap<>();
        File settings = new File(root, "settings.gradle");
        if (!settings.isFile()) settings = new File(root, "settings.gradle.kts");
        if (settings.isFile()) {
            String text;
            try {
                text = stripComments(read(settings));
            } catch (IOException e) {
                text = "";
            }
            Map<String, String> projectDirs = new LinkedHashMap<>();
            Matcher pd = Pattern.compile("project\\(\\s*[\"'](:[^\"']+)[\"']\\s*\\)\\s*\\.\\s*projectDir\\s*=\\s*(?:new\\s+)?(?:File|file)\\s*\\(\\s*"
                    + "(?:(?:rootDir|settingsDir|rootProject\\.projectDir)\\s*,\\s*)?[\"']([^\"']+)[\"']\\s*\\)").matcher(text);
            while (pd.find()) projectDirs.put(pd.group(1), pd.group(2));
            Matcher inc = Pattern.compile("(?m)^\\s*include\\s*\\(?\\s*((?:[\"'][^\"']+[\"']\\s*,?\\s*)+)\\)?").matcher(text);
            while (inc.find()) {
                Matcher q = Pattern.compile("[\"']([^\"']+)[\"']").matcher(inc.group(1));
                while (q.find()) {
                    String path = q.group(1).trim();
                    if (!path.startsWith(":")) path = ":" + path;
                    String rel = projectDirs.get(path);
                    File dir = rel != null ? (new File(rel).isAbsolute() ? new File(rel) : new File(root, rel))
                            : new File(root, path.substring(1).replace(':', '/'));
                    out.put(path, dir);
                }
            }
            return out;
        }
        collectModuleDirs(root, root, 0, out);
        return out;
    }

    private static void collectModuleDirs(File root, File dir, int depth, Map<String, File> out) {
        if (depth > 2) return;
        File[] children = dir.listFiles(File::isDirectory);
        if (children == null) return;
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File child : children) {
            if (SKIPPED_DIRS.contains(child.getName()) || child.getName().startsWith(".") || child.getName().equals("src")
                    || child.getName().equals("gradle")) {
                continue;
            }
            if (buildScript(child) != null) {
                String rel = root.toPath().relativize(child.toPath()).toString().replace(File.separatorChar, '/');
                out.put(":" + rel.replace('/', ':'), child);
            }
            collectModuleDirs(root, child, depth + 1, out);
        }
    }

    /** Gradle paths a build script depends on: project(':x') and type-safe accessors (projects.x). */
    static List<String> projectDependencies(String script, Set<String> known) {
        List<String> out = new ArrayList<>();
        String text = stripComments(script);
        Matcher m = Pattern.compile("project\\s*\\(\\s*(?:path\\s*[:=]\\s*)?[\"'](:[^\"']+)[\"']").matcher(text);
        while (m.find()) if (!out.contains(m.group(1))) out.add(m.group(1));
        Matcher accessor = Pattern.compile("\\bprojects\\.([A-Za-z][\\w.]*)").matcher(text);
        while (accessor.find()) {
            String a = accessor.group(1);
            for (String path : known) {
                if (accessorOf(path).equals(a) && !out.contains(path)) out.add(path);
            }
        }
        return out;
    }

    /** ":core-ui:data" → "coreUi.data" (Gradle's type-safe project accessor). */
    static String accessorOf(String path) {
        StringBuilder sb = new StringBuilder();
        for (String part : path.replaceFirst("^:+", "").split(":")) {
            if (sb.length() > 0) sb.append('.');
            StringBuilder p = new StringBuilder();
            boolean upper = false;
            for (char c : part.toCharArray()) {
                if (c == '-' || c == '_') {
                    upper = true;
                } else {
                    p.append(upper ? Character.toUpperCase(c) : c);
                    upper = false;
                }
            }
            sb.append(p);
        }
        return sb.toString();
    }

    private static int copyModule(File from, File to, Set<String> otherModules) throws IOException {
        int count = 0;
        File[] children = from.listFiles();
        if (children == null) return 0;
        for (File child : children) {
            if (child.isDirectory()) {
                if (SKIPPED_DIRS.contains(child.getName()) || otherModules.contains(child.getCanonicalPath())) continue;
                count += copyModule(child, new File(to, child.getName()), otherModules);
            } else if (child.isFile()) {
                copyFile(child, new File(to, child.getName()));
                count++;
            }
        }
        return count;
    }

    // ------------------------------------------------------------------ module info

    /** Text of build.gradle / build.gradle.kts, null if the folder has none. */
    public static String buildScript(File dir) {
        for (String name : new String[]{"build.gradle", "build.gradle.kts"}) {
            File f = new File(dir, name);
            if (f.isFile()) {
                try {
                    return read(f);
                } catch (IOException ignored) {
                }
            }
        }
        return null;
    }

    public static String detectType(File dir) {
        String script = buildScript(dir);
        String s = script == null ? "" : stripComments(script);
        if (s.contains("com.android.application") || s.contains("android.application")) return TYPE_ANDROID_APP;
        if (s.contains("com.android.dynamic-feature") || s.contains("android.dynamic.feature")
                || s.contains("android.dynamic-feature")) {
            return TYPE_DYNAMIC_FEATURE;
        }
        if (s.contains("com.android.library") || s.contains("android.library") || s.contains("android-library")) {
            return TYPE_ANDROID_LIBRARY;
        }
        if (s.contains("kotlin(\"jvm\")") || s.contains("org.jetbrains.kotlin.jvm") || s.contains("kotlin.jvm")
                || s.contains("'kotlin'") || s.contains("\"kotlin\"")) {
            return TYPE_KOTLIN_JVM;
        }
        if (s.contains("java-library") || Pattern.compile("id\\s*\\(?\\s*[\"']java[\"']").matcher(s).find()
                || Pattern.compile("(?m)^\\s*(`java-library`|java)\\s*$").matcher(s).find()
                || s.contains("apply plugin: 'java'")) {
            return TYPE_JAVA_LIBRARY;
        }
        if (new File(dir, "src/main/AndroidManifest.xml").isFile()) return TYPE_ANDROID_LIBRARY;
        if (new File(dir, "src/main/java").isDirectory()) return TYPE_JAVA_LIBRARY;
        return TYPE_OTHER;
    }

    /** Namespace of build.gradle (namespace 'x' / namespace = "x"), else the package of the manifest; "" if none. */
    public static String namespaceOf(File dir) {
        String script = buildScript(dir);
        if (script != null) {
            Matcher m = Pattern.compile("namespace\\s*=?\\s*[\"']([\\w.]+)[\"']").matcher(stripComments(script));
            if (m.find()) return m.group(1);
        }
        File manifest = new File(dir, "src/main/AndroidManifest.xml");
        if (manifest.isFile()) {
            try {
                Matcher m = Pattern.compile("<manifest\\b[^>]*\\bpackage\\s*=\\s*\"([\\w.]+)\"").matcher(read(manifest));
                if (m.find()) return m.group(1);
            } catch (IOException ignored) {
            }
        }
        return "";
    }

    /** Number of files of a module (for the list). */
    public static int countFiles(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return 0;
        int n = 0;
        for (File c : children) {
            if (c.isDirectory()) {
                if (!SKIPPED_DIRS.contains(c.getName())) n += countFiles(c);
            } else {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ Gradle project

    /**
     * Copies the enabled modules into a Gradle project (build scripts made compatible with its root project:
     * no version catalog, namespace set, AGP 9 built-in Kotlin) and declares them in settings.gradle and
     * app/build.gradle. @return the modules written
     */
    public static List<Module> writeIntoGradleProject(File modulesDir, File gradleRoot, Logger logger) throws IOException {
        Logger log = logger == null ? m -> {
        } : logger;
        List<Module> modules = new ArrayList<>();
        for (Module m : list(modulesDir)) if (m.enabled && m.isBuildable()) modules.add(m);
        if (modules.isEmpty()) return modules;
        Catalog catalog = Catalog.read(new File(modulesDir, SHARED_DIR + "/libs.versions.toml"));
        List<Module> written = new ArrayList<>();
        for (Module m : modules) {
            String top = m.gradleDir().split("/")[0];
            if (RESERVED_GRADLE_DIRS.contains(top)) {
                log.log("  module " + m.gradlePath + " skipped: the folder " + top + " is used by the app project");
                continue;
            }
            written.add(m);
            File target = new File(gradleRoot, m.gradleDir());
            mirror(m.dir, target);
            File groovy = new File(target, "build.gradle");
            File kts = new File(target, "build.gradle.kts");
            File script = groovy.isFile() ? groovy : kts.isFile() ? kts : null;
            String namespace = m.namespace();
            if (script == null) {
                script = groovy;
                write(script, defaultBuildScript(m, namespace));
            } else {
                write(script, normalizeBuildScript(read(script), script == kts, m.type, namespace, catalog));
            }
            File manifest = new File(target, "src/main/AndroidManifest.xml");
            if (m.isAndroid() && manifest.isFile() && !namespace.isEmpty()) {
                /* AGP 8+: the namespace comes from build.gradle, a package attribute is an error */
                write(manifest, read(manifest).replaceFirst("(<manifest\\b[^>]*?)\\s+package\\s*=\\s*\"[^\"]*\"", "$1"));
            }
            log.log("  module " + m.gradlePath + " → " + m.gradleDir());
        }
        patchGradleScripts(gradleRoot, written);
        return written;
    }

    /**
     * Makes {@code to} a copy of {@code from}: changed files are copied (size / date), files that no longer
     * exist are deleted. Build outputs are skipped. @return files copied
     */
    public static int mirror(File from, File to) throws IOException {
        int copied = 0;
        if (!to.isDirectory() && !to.mkdirs()) throw new IOException("Can't create " + to);
        Set<String> present = new HashSet<>();
        File[] children = from.listFiles();
        if (children != null) {
            for (File c : children) {
                if (c.isDirectory() && SKIPPED_DIRS.contains(c.getName())) continue;
                present.add(c.getName());
                File t = new File(to, c.getName());
                if (c.isDirectory()) {
                    if (t.isFile()) deleteRecursively(t);
                    copied += mirror(c, t);
                } else if (c.isFile()) {
                    if (t.isDirectory()) deleteRecursively(t);
                    if (!t.isFile() || t.length() != c.length() || c.lastModified() > t.lastModified()) {
                        copyFile(c, t);
                        copied++;
                    }
                }
            }
        }
        File[] existing = to.listFiles();
        if (existing != null) {
            for (File e : existing) {
                if (!present.contains(e.getName()) && !(e.isDirectory() && SKIPPED_DIRS.contains(e.getName()))) {
                    deleteRecursively(e);
                }
            }
        }
        return copied;
    }

    /** Declares the modules in settings.gradle, app/build.gradle and (Kotlin/JVM) the root build.gradle. Idempotent. */
    public static void patchGradleScripts(File gradleRoot, List<Module> modules) throws IOException {
        File settings = new File(gradleRoot, "settings.gradle");
        boolean settingsKts = !settings.isFile() && new File(gradleRoot, "settings.gradle.kts").isFile();
        if (settingsKts) settings = new File(gradleRoot, "settings.gradle.kts");
        String s = settings.isFile() ? read(settings) : "include ':app'\n";
        StringBuilder sb = new StringBuilder(s);
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
        for (Module m : modules) {
            String path = m.gradlePath;
            if (!Pattern.compile("[\"']" + Pattern.quote(path) + "[\"']").matcher(stripComments(s)).find()) {
                sb.append(settingsKts ? "include(\"" + path + "\")\n" : "include '" + path + "'\n");
            }
        }
        write(settings, sb.toString());

        File app = new File(gradleRoot, "app/build.gradle");
        boolean appKts = !app.isFile() && new File(gradleRoot, "app/build.gradle.kts").isFile();
        if (appKts) app = new File(gradleRoot, "app/build.gradle.kts");
        if (app.isFile()) write(app, addProjectDependencies(read(app), modules, appKts));

        boolean kotlinJvm = false;
        for (Module m : modules) kotlinJvm |= TYPE_KOTLIN_JVM.equals(m.type);
        File root = new File(gradleRoot, "build.gradle");
        if (kotlinJvm && root.isFile()) {
            String r = read(root);
            if (!r.contains("kotlin-gradle-plugin")) {
                r = r.replaceFirst("(buildscript\\s*\\{[\\s\\S]*?dependencies\\s*\\{)",
                        "$1\r\n        classpath '" + KOTLIN_GRADLE_PLUGIN + "'");
                write(root, r);
            }
        }
    }

    static String addProjectDependencies(String script, List<Module> modules, boolean kts) {
        StringBuilder lines = new StringBuilder();
        String plain = stripComments(script);
        for (Module m : modules) {
            if (Pattern.compile("project\\s*\\(\\s*(?:path\\s*[:=]\\s*)?[\"']" + Pattern.quote(m.gradlePath) + "[\"']").matcher(plain).find()) {
                continue;
            }
            lines.append(kts ? "    implementation(project(\"" + m.gradlePath + "\"))\n"
                    : "    implementation project('" + m.gradlePath + "')\n");
        }
        if (lines.length() == 0) return script;
        Matcher deps = Pattern.compile("(?m)^dependencies\\s*\\{[ \\t]*\\r?\\n").matcher(script);
        if (deps.find()) return script.substring(0, deps.end()) + lines + script.substring(deps.end());
        return script + (script.endsWith("\n") ? "" : "\n") + "dependencies {\n" + lines + "}\n";
    }

    private static String defaultBuildScript(Module m, String namespace) {
        if (!m.isAndroid()) return "plugins {\n    id 'java-library'\n}\n";
        return "plugins {\n    id 'com.android.library'\n}\n\nandroid {\n"
                + (namespace.isEmpty() ? "" : "    namespace '" + namespace + "'\n")
                + "    compileSdk 36\n    defaultConfig {\n        minSdk 21\n    }\n}\n";
    }

    /**
     * Makes a module's build script work in Sketchware's Gradle project: version catalog references become
     * plain coordinates / plugin ids / values, the Kotlin Android plugin and kotlinOptions are removed (AGP 9
     * has Kotlin built in) and a missing namespace is added.
     */
    public static String normalizeBuildScript(String script, boolean kts, String type, String namespace, Catalog catalog) {
        String s = script.replace("\r\n", "\n");
        /* plugins: alias(libs.plugins.x) → id */
        Matcher alias = Pattern.compile("alias\\s*\\(\\s*libs\\.plugins\\.([\\w.]+)\\s*\\)(\\s*apply\\s*\\(?\\s*(?:true|false)\\s*\\)?)?").matcher(s);
        StringBuffer out = new StringBuffer(); // Matcher.appendReplacement(StringBuilder) only exists on Android 14+
        while (alias.find()) {
            String id = catalog.plugin(alias.group(1));
            alias.appendReplacement(out, Matcher.quoteReplacement(kts ? "id(\"" + id + "\")" : "id '" + id + "'"));
        }
        alias.appendTail(out);
        s = out.toString();
        /* AGP 9 has Kotlin built in: the Kotlin Android plugin is an error */
        s = s.replaceAll("(?m)^[ \\t]*(?:id\\s*\\(?\\s*[\"'](?:org\\.jetbrains\\.kotlin\\.android|kotlin-android)[\"']\\s*\\)?(?:\\s*version\\s*\\(?\\s*[\"'][^\"']*[\"']\\s*\\)?)?"
                + "|kotlin\\s*\\(\\s*\"android\"\\s*\\)|apply\\s+plugin\\s*:\\s*[\"'](?:kotlin-android|org\\.jetbrains\\.kotlin\\.android)[\"'])[ \\t]*\\n", "");
        s = removeBlock(s, "kotlinOptions");
        /* the root project has AGP on its classpath: a version on the Android plugins is an error */
        s = s.replaceAll("(id\\s*\\(?\\s*[\"']com\\.android\\.(?:library|application)[\"']\\s*\\)?)\\s*version\\s*\\(?\\s*[\"'][^\"']*[\"']\\s*\\)?", "$1");
        /* versions: libs.versions.x.get() → "value" */
        Matcher version = Pattern.compile("libs\\.versions\\.([\\w.]+)\\.get\\(\\)").matcher(s);
        out = new StringBuffer();
        while (version.find()) {
            String v = catalog.version(version.group(1));
            version.appendReplacement(out, Matcher.quoteReplacement(v == null ? version.group() : "\"" + v + "\""));
        }
        version.appendTail(out);
        s = out.toString();
        /* bundles: one dependency line per library */
        Matcher bundle = Pattern.compile("(?m)^([ \\t]*)(\\w+)\\s*\\(?\\s*libs\\.bundles\\.([\\w.]+)\\s*\\)?[ \\t]*$").matcher(s);
        out = new StringBuffer();
        while (bundle.find()) {
            List<String> libs = catalog.bundle(bundle.group(3));
            if (libs == null) {
                bundle.appendReplacement(out, Matcher.quoteReplacement(bundle.group()));
                continue;
            }
            StringBuilder lines = new StringBuilder();
            for (String coordinate : libs) {
                if (lines.length() > 0) lines.append('\n');
                lines.append(bundle.group(1)).append(dependencyLine(bundle.group(2), coordinate, kts));
            }
            bundle.appendReplacement(out, Matcher.quoteReplacement(lines.toString()));
        }
        bundle.appendTail(out);
        s = out.toString();
        /* libraries: libs.x.y → "group:name:version" (platform(...) too) */
        Matcher lib = Pattern.compile("\\blibs\\.(?!plugins\\.|versions\\.|bundles\\.)([\\w.]+)").matcher(s);
        out = new StringBuffer();
        while (lib.find()) {
            String coordinate = catalog.library(lib.group(1));
            lib.appendReplacement(out, Matcher.quoteReplacement(coordinate == null ? lib.group()
                    : kts ? "\"" + coordinate + "\"" : "'" + coordinate + "'"));
        }
        lib.appendTail(out);
        s = out.toString();
        /* namespace (AGP 8+) */
        if (TYPE_ANDROID_LIBRARY.equals(type) && !namespace.isEmpty()
                && !Pattern.compile("\\bnamespace\\s*=?\\s*[\"']").matcher(stripComments(s)).find()) {
            Matcher android = Pattern.compile("(?m)^android\\s*\\{[ \\t]*\\n").matcher(s);
            String line = kts ? "    namespace = \"" + namespace + "\"\n" : "    namespace '" + namespace + "'\n";
            if (android.find()) s = s.substring(0, android.end()) + line + s.substring(android.end());
        }
        return s;
    }

    private static String dependencyLine(String configuration, String coordinate, boolean kts) {
        return kts ? configuration + "(\"" + coordinate + "\")" : configuration + " '" + coordinate + "'";
    }

    /** Removes "name { ... }" (balanced braces). */
    static String removeBlock(String s, String name) {
        Matcher m = Pattern.compile("(?m)^[ \\t]*" + Pattern.quote(name) + "\\s*\\{").matcher(s);
        while (m.find()) {
            int depth = 0;
            int i = m.end() - 1;
            for (; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '{') depth++;
                else if (c == '}' && --depth == 0) break;
            }
            if (i >= s.length()) return s;
            int end = i + 1;
            if (end < s.length() && s.charAt(end) == '\n') end++;
            s = s.substring(0, m.start()) + s.substring(end);
            m = Pattern.compile("(?m)^[ \\t]*" + Pattern.quote(name) + "\\s*\\{").matcher(s);
        }
        return s;
    }

    /** gradle/libs.versions.toml: versions, libraries, bundles and plugins (accessor → value). */
    public static final class Catalog {
        final Map<String, String> versions = new LinkedHashMap<>();
        final Map<String, String> libraries = new LinkedHashMap<>();
        final Map<String, List<String>> bundles = new LinkedHashMap<>();
        final Map<String, String> plugins = new LinkedHashMap<>();

        public static Catalog read(File toml) {
            Catalog c = new Catalog();
            if (toml == null || !toml.isFile()) return c;
            try {
                c.parse(AndroidModules.read(toml));
            } catch (IOException ignored) {
            }
            return c;
        }

        public static Catalog fromText(String toml) {
            Catalog c = new Catalog();
            c.parse(toml);
            return c;
        }

        private void parse(String toml) {
            String section = "";
            /* multi-line arrays of bundles are joined first */
            String text = toml.replaceAll("\\[\\s*\\n", "[").replaceAll(",\\s*\\n\\s*", ", ").replaceAll("\\s*\\n\\s*]", "]");
            Map<String, String> rawLibraries = new LinkedHashMap<>();
            Map<String, String> rawPlugins = new LinkedHashMap<>();
            for (String raw : text.split("\n")) {
                String line = raw.replaceAll("\\s+#.*$", "").trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("[") && line.endsWith("]") && !line.contains("=")) {
                    section = line.substring(1, line.length() - 1).trim();
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq < 0) continue;
                String key = accessor(line.substring(0, eq).trim().replace("\"", ""));
                String value = line.substring(eq + 1).trim();
                switch (section) {
                    case "versions" -> versions.put(key, unquote(value));
                    case "libraries" -> rawLibraries.put(key, value);
                    case "plugins" -> rawPlugins.put(key, value);
                    case "bundles" -> {
                        List<String> list = new ArrayList<>();
                        Matcher q = Pattern.compile("[\"']([^\"']+)[\"']").matcher(value);
                        while (q.find()) list.add(accessor(q.group(1)));
                        bundles.put(key, list);
                    }
                    default -> {
                    }
                }
            }
            for (Map.Entry<String, String> e : rawLibraries.entrySet()) {
                String coordinate = libraryCoordinate(e.getValue());
                if (coordinate != null) libraries.put(e.getKey(), coordinate);
            }
            for (Map.Entry<String, String> e : rawPlugins.entrySet()) {
                String v = e.getValue();
                String id = v.startsWith("{") ? field(v, "id") : unquote(v).split(":")[0];
                if (id != null) plugins.put(e.getKey(), id);
            }
        }

        private String libraryCoordinate(String v) {
            if (!v.startsWith("{")) {
                String s = unquote(v);
                return s.isEmpty() ? null : s;
            }
            String module = field(v, "module");
            if (module == null) {
                String group = field(v, "group");
                String name = field(v, "name");
                if (group == null || name == null) return null;
                module = group + ":" + name;
            }
            String version = field(v, "version");
            String ref = field(v, "version.ref");
            if (ref == null) {
                Matcher m = Pattern.compile("version\\s*=\\s*\\{\\s*ref\\s*=\\s*[\"']([^\"']+)[\"']").matcher(v);
                if (m.find()) ref = m.group(1);
            }
            if (ref != null) version = versions.get(accessor(ref));
            return version == null || version.isEmpty() ? module : module + ":" + version;
        }

        private static String field(String inline, String name) {
            Matcher m = Pattern.compile("(?:^|[{,\\s])" + Pattern.quote(name) + "\\s*=\\s*[\"']([^\"']*)[\"']").matcher(inline);
            return m.find() ? m.group(1) : null;
        }

        static String accessor(String key) {
            return key.replace('-', '.').replace('_', '.');
        }

        String library(String accessor) {
            return libraries.get(accessor(accessor));
        }

        String version(String accessor) {
            return versions.get(accessor(accessor));
        }

        List<String> bundle(String accessor) {
            List<String> refs = bundles.get(accessor(accessor));
            if (refs == null) return null;
            List<String> out = new ArrayList<>();
            for (String r : refs) {
                String c = libraries.get(r);
                if (c == null) return null;
                out.add(c);
            }
            return out;
        }

        String plugin(String accessor) {
            String a = accessor(accessor);
            String id = plugins.get(a);
            if (id != null) return id;
            return switch (a) {
                case "android.application" -> "com.android.application";
                case "android.library" -> "com.android.library";
                case "kotlin.android" -> "org.jetbrains.kotlin.android";
                case "kotlin.jvm" -> "org.jetbrains.kotlin.jvm";
                case "kotlin.compose", "compose.compiler" -> "org.jetbrains.kotlin.plugin.compose";
                case "kotlin.parcelize" -> "org.jetbrains.kotlin.plugin.parcelize";
                case "kotlin.serialization" -> "org.jetbrains.kotlin.plugin.serialization";
                case "ksp" -> "com.google.devtools.ksp";
                default -> a;
            };
        }

        private static String unquote(String v) {
            String s = v.trim();
            if (s.length() >= 2 && (s.charAt(0) == '"' || s.charAt(0) == '\'')) s = s.substring(1, s.length() - 1);
            return s;
        }
    }

    // ------------------------------------------------------------------ manifest merge (Sketchware's build)

    /**
     * Adds the permissions, features, queries and application components (activities, services, receivers,
     * providers, meta-data) of a library manifest that the app manifest doesn't have. Class names starting with
     * "." are resolved against the library package, {@code ${applicationId}} becomes the app package.
     */
    public static String mergeManifest(String appManifest, String libraryManifest, String libraryPackage, String appPackage)
            throws Exception {
        Document app = parse(appManifest);
        Document lib = parse(libraryManifest.replace("${applicationId}", appPackage));
        Element appRoot = app.getDocumentElement();
        Element libRoot = lib.getDocumentElement();
        String pkg = libraryPackage == null || libraryPackage.isEmpty() ? libRoot.getAttribute("package") : libraryPackage;
        Element appApplication = firstChild(appRoot, "application");
        boolean changed = false;
        for (Node n = libRoot.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e)) continue;
            String tag = e.getTagName();
            switch (tag) {
                case "uses-permission", "uses-permission-sdk-23", "permission", "uses-feature" -> {
                    if (!hasNamed(appRoot, tag, nameOf(e))) {
                        Node copy = app.importNode(e, true);
                        if (appApplication != null) appRoot.insertBefore(copy, appApplication);
                        else appRoot.appendChild(copy);
                        changed = true;
                    }
                }
                case "queries" -> {
                    Node copy = app.importNode(e, true);
                    if (appApplication != null) appRoot.insertBefore(copy, appApplication);
                    else appRoot.appendChild(copy);
                    changed = true;
                }
                case "application" -> {
                    if (appApplication == null) break;
                    for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
                        if (!(c instanceof Element component)) continue;
                        String ctag = component.getTagName();
                        if (!Arrays.asList("activity", "activity-alias", "service", "receiver", "provider", "meta-data",
                                "uses-library").contains(ctag)) {
                            continue;
                        }
                        if ("remove".equals(component.getAttribute("tools:node"))) continue;
                        if (isLauncher(component)) continue; // a library's launcher activity (debug tools) isn't wanted
                        Element copy = (Element) app.importNode(component, true);
                        String name = nameOf(copy);
                        if (!ctag.equals("meta-data") && !ctag.equals("uses-library") && name.startsWith(".")) {
                            name = pkg + name;
                            setName(copy, name);
                        } else if (ctag.matches("activity|service|receiver|provider") && !name.isEmpty() && !name.contains(".")) {
                            name = pkg + "." + name;
                            setName(copy, name);
                        }
                        if (!name.isEmpty() && hasNamed(appApplication, ctag, name)) {
                            // the component exists (e.g. androidx.startup's InitializationProvider): its meta-data
                            // entries (initializers) are merged into it
                            if (mergeMetaData(app, findNamed(appApplication, ctag, name), copy)) changed = true;
                            continue;
                        }
                        if (name.isEmpty()) continue;
                        stripToolsAttributes(copy);
                        appApplication.appendChild(copy);
                        changed = true;
                    }
                }
                default -> {
                }
            }
        }
        if (!changed) return appManifest;
        Transformer t = TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(OutputKeys.INDENT, "yes");
        t.setOutputProperty(OutputKeys.ENCODING, "utf-8");
        StringWriter w = new StringWriter();
        t.transform(new DOMSource(app), new StreamResult(w));
        return w.toString();
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static Element firstChild(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTagName().equals(tag)) return e;
        }
        return null;
    }

    private static String nameOf(Element e) {
        return e.getAttribute("android:name");
    }

    private static void setName(Element e, String name) {
        e.setAttribute("android:name", name);
    }

    private static boolean hasNamed(Element parent, String tag, String name) {
        if (name.isEmpty()) return false;
        NodeList list = parent.getElementsByTagName(tag);
        for (int i = 0; i < list.getLength(); i++) {
            if (name.equals(nameOf((Element) list.item(i)))) return true;
        }
        return false;
    }

    private static boolean isLauncher(Element component) {
        if (!component.getTagName().startsWith("activity")) return false;
        NodeList categories = component.getElementsByTagName("category");
        for (int i = 0; i < categories.getLength(); i++) {
            if ("android.intent.category.LAUNCHER".equals(nameOf((Element) categories.item(i)))) return true;
        }
        return false;
    }

    private static Element findNamed(Element parent, String tag, String name) {
        NodeList list = parent.getElementsByTagName(tag);
        for (int i = 0; i < list.getLength(); i++) {
            if (name.equals(nameOf((Element) list.item(i)))) return (Element) list.item(i);
        }
        return null;
    }

    /** The meta-data children of {@code from} that {@code into} doesn't have yet are added to it. */
    private static boolean mergeMetaData(Document app, Element into, Element from) {
        if (into == null) return false;
        boolean changed = false;
        for (Node c = from.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (!(c instanceof Element meta) || !meta.getTagName().equals("meta-data")) continue;
            if ("remove".equals(meta.getAttribute("tools:node"))) continue;
            String metaName = nameOf(meta);
            if (metaName.isEmpty()) continue;
            boolean present = false;
            for (Node e = into.getFirstChild(); e != null; e = e.getNextSibling()) {
                if (e instanceof Element existing && existing.getTagName().equals("meta-data") && metaName.equals(nameOf(existing))) {
                    present = true;
                    break;
                }
            }
            if (present) continue;
            Element copy = (Element) app.importNode(meta, true);
            stripToolsAttributes(copy);
            into.appendChild(copy);
            changed = true;
        }
        return changed;
    }

    /** tools:node / tools:replace only mean something to Gradle's manifest merger. */
    private static void stripToolsAttributes(Element e) {
        List<String> remove = new ArrayList<>();
        for (int i = 0; i < e.getAttributes().getLength(); i++) {
            String name = e.getAttributes().item(i).getNodeName();
            if (name.startsWith("tools:")) remove.add(name);
        }
        for (String name : remove) e.removeAttribute(name);
        for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element child) stripToolsAttributes(child);
        }
    }

    // ------------------------------------------------------------------ files

    static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)(^|[^:])//.*$", "$1");
    }

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static void write(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    static void copyFile(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        Files.copy(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** Copies a folder; existing files are kept when {@code overwrite} is false. @return files copied */
    public static int copyTree(File from, File to, boolean overwrite) throws IOException {
        if (from.isFile()) {
            if (!overwrite && to.exists()) return 0;
            copyFile(from, to);
            return 1;
        }
        int n = 0;
        File[] children = from.listFiles();
        if (children == null) return 0;
        for (File c : children) n += copyTree(c, new File(to, c.getName()), overwrite);
        return n;
    }

    public static void deleteRecursively(File file) {
        if (!file.exists()) return;
        File[] children = file.isDirectory() ? file.listFiles() : null;
        if (children != null) for (File c : children) deleteRecursively(c);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
