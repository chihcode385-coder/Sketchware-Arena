package pro.sketchware.importer;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Finds the application module of an Android Studio (Gradle) or legacy Eclipse project and
 * collects everything the importer needs: manifest info, Gradle config, sources and resources.
 * <p>
 * Pure Java (no Android APIs) so it can be unit tested on the JVM.
 */
public class AndroidProjectScanner {

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    public static class ActivityInfo {
        /** Fully qualified class name, e.g. com.example.app.ui.LoginActivity */
        public String className;
        public boolean launcher;
        public String screenOrientation;
        public String windowSoftInputMode;
        public String theme;
        /** Source file (.java or .kt), null if not found */
        public File sourceFile;

        public String simpleName() {
            int dot = className.lastIndexOf('.');
            return dot >= 0 ? className.substring(dot + 1) : className;
        }

        public String packageName() {
            int dot = className.lastIndexOf('.');
            return dot >= 0 ? className.substring(0, dot) : "";
        }

        public boolean isKotlin() {
            return sourceFile != null && sourceFile.getName().endsWith(".kt");
        }
    }

    public static class ProjectInfo {
        public File projectRoot;
        public File moduleDir;
        public File manifestFile;
        public File resDir;
        public File assetsDir;
        public final List<File> sourceRoots = new ArrayList<>();
        public final List<File> jniLibsDirs = new ArrayList<>();
        public final List<File> jarLibs = new ArrayList<>();

        public String manifestPackage = "";
        public String namespace = "";
        public String applicationId = "";
        public String appLabel = "";
        public String appIcon = "";
        public String appRoundIcon = "";
        public String applicationClass = "";
        public String versionCode = "1";
        public String versionName = "1.0";
        public int minSdk = 0;
        public int targetSdk = 0;
        public boolean viewBinding;
        public boolean usesKotlin;
        /** Jetpack Compose is enabled in the module (the Compose libraries are added on import) */
        public boolean usesCompose;

        public final List<ActivityInfo> activities = new ArrayList<>();
        public final List<String> services = new ArrayList<>();
        public final List<String> receivers = new ArrayList<>();
        public final List<String> providers = new ArrayList<>();
        public final Set<String> permissions = new LinkedHashSet<>();
        public final List<String> dependencies = new ArrayList<>();

        /** All source files keyed by fully qualified class name (top level classes only). */
        public final Map<String, File> sourceFiles = new LinkedHashMap<>();
        /**
         * Classes declared in a Kotlin file with another name (Kotlin allows e.g. Screens.kt with class MainActivity):
         * fully qualified class name -> file. Only used to find the source of activities.
         */
        public final Map<String, File> kotlinClasses = new LinkedHashMap<>();
        /** Layout name (without .xml) -> file from res/layout */
        public final Map<String, File> layouts = new LinkedHashMap<>();

        /** The package the generated Sketchware classes should live in. */
        public String codePackage() {
            if (!namespace.isEmpty()) return namespace;
            if (!manifestPackage.isEmpty()) return manifestPackage;
            if (!applicationId.isEmpty()) return applicationId;
            return "com.my.imported";
        }

        public String finalApplicationId() {
            if (!applicationId.isEmpty()) return applicationId;
            return codePackage();
        }
    }

    public interface Logger {
        void log(String message);
    }

    private final Logger logger;

    public AndroidProjectScanner(Logger logger) {
        this.logger = logger == null ? m -> {
        } : logger;
    }

    public ProjectInfo scan(File root) throws IOException {
        if (root == null || !root.exists()) {
            throw new IOException("Project folder doesn't exist: " + root);
        }
        ProjectInfo info = new ProjectInfo();
        info.projectRoot = root;

        File module = findAppModule(root);
        if (module == null) {
            throw new IOException("Couldn't find an Android application module (no AndroidManifest.xml found)");
        }
        info.moduleDir = module;

        File gradleManifest = new File(module, "src/main/AndroidManifest.xml");
        if (gradleManifest.isFile()) {
            info.manifestFile = gradleManifest;
            info.resDir = new File(module, "src/main/res");
            info.assetsDir = new File(module, "src/main/assets");
            addIfDir(info.sourceRoots, new File(module, "src/main/java"));
            addIfDir(info.sourceRoots, new File(module, "src/main/kotlin"));
            addIfDir(info.jniLibsDirs, new File(module, "src/main/jniLibs"));
        } else {
            // Eclipse / ADT style project
            info.manifestFile = new File(module, "AndroidManifest.xml");
            info.resDir = new File(module, "res");
            info.assetsDir = new File(module, "assets");
            addIfDir(info.sourceRoots, new File(module, "src"));
            addIfDir(info.jniLibsDirs, new File(module, "libs"));
        }
        File libsDir = new File(module, "libs");
        File[] jars = libsDir.listFiles((d, n) -> n.endsWith(".jar") || n.endsWith(".aar"));
        if (jars != null) info.jarLibs.addAll(Arrays.asList(jars));

        logger.log("Module: " + relative(root, module));

        parseGradle(info);
        parseManifest(info);
        collectSources(info);
        collectLayouts(info);
        resolveAppLabel(info);
        return info;
    }

    // ---------------------------------------------------------------- module detection

    static File findAppModule(File root) {
        List<File> candidates = new ArrayList<>();
        collectManifestDirs(root, 0, candidates);
        if (candidates.isEmpty()) return null;

        File best = null;
        int bestScore = Integer.MIN_VALUE;
        for (File dir : candidates) {
            int score = 0;
            String gradle = readGradleText(dir);
            if (gradle.contains("com.android.application") || gradle.contains("android.application")
                    || gradle.contains("applicationId")) {
                score += 100;
            }
            if (gradle.contains("com.android.library") || gradle.contains("android.library")) {
                score -= 50;
            }
            if (dir.getName().equals("app")) score += 20;
            if (new File(dir, "src/main/res/layout").isDirectory() || new File(dir, "res/layout").isDirectory()) {
                score += 10;
            }
            score -= depth(root, dir);
            if (score > bestScore) {
                bestScore = score;
                best = dir;
            }
        }
        return best;
    }

    private static int depth(File root, File dir) {
        int d = 0;
        File f = dir;
        while (f != null && !f.equals(root)) {
            d++;
            f = f.getParentFile();
        }
        return d;
    }

    private static void collectManifestDirs(File dir, int depth, List<File> out) {
        if (depth > 6 || dir == null) return;
        String name = dir.getName();
        if (depth > 0 && (name.startsWith(".") || name.equals("build") || name.equals("node_modules")
                || name.equals("intermediates") || name.equals("generated"))) {
            return;
        }
        if (new File(dir, "src/main/AndroidManifest.xml").isFile()) {
            out.add(dir);
        } else if (new File(dir, "AndroidManifest.xml").isFile() && !name.equals("main")) {
            out.add(dir);
        }
        File[] children = dir.listFiles(File::isDirectory);
        if (children == null) return;
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File child : children) {
            if (child.getName().equals("src") && new File(child, "main/AndroidManifest.xml").isFile()) {
                continue; // already handled through parent
            }
            collectManifestDirs(child, depth + 1, out);
        }
    }

    private static void addIfDir(List<File> list, File dir) {
        if (dir.isDirectory()) list.add(dir);
    }

    // ---------------------------------------------------------------- gradle

    private static String readGradleText(File moduleDir) {
        for (String name : new String[]{"build.gradle", "build.gradle.kts"}) {
            File f = new File(moduleDir, name);
            if (f.isFile()) {
                try {
                    return readText(f);
                } catch (IOException ignored) {
                }
            }
        }
        return "";
    }

    static String firstGroup(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : "";
    }

    void parseGradle(ProjectInfo info) {
        String gradle = stripComments(readGradleText(info.moduleDir));
        if (gradle.isEmpty()) {
            logger.log("No build.gradle found in module, using manifest values only");
            return;
        }
        info.namespace = firstGroup(gradle, "namespace\\s*=?\\s*[\"']([\\w.]+)[\"']");
        info.applicationId = firstGroup(gradle, "applicationId\\s*=?\\s*[\"']([\\w.]+)[\"']");
        String vc = firstGroup(gradle, "versionCode\\s*=?\\s*(\\d+)");
        if (!vc.isEmpty()) info.versionCode = vc;
        String vn = firstGroup(gradle, "versionName\\s*=?\\s*[\"']([^\"']+)[\"']");
        if (!vn.isEmpty()) info.versionName = vn;
        String min = firstGroup(gradle, "minSdk(?:Version)?\\s*[=(]?\\s*(\\d+)");
        if (!min.isEmpty()) info.minSdk = Integer.parseInt(min);
        String target = firstGroup(gradle, "targetSdk(?:Version)?\\s*[=(]?\\s*(\\d+)");
        if (!target.isEmpty()) info.targetSdk = Integer.parseInt(target);
        info.viewBinding = Pattern.compile("viewBinding\\s*(?:\\{[^\\}]*enabled\\s*=?\\s*true|=\\s*true|true)").matcher(gradle).find()
                || gradle.contains("viewBinding = true") || gradle.contains("viewBinding true");
        info.usesKotlin = gradle.contains("kotlin");
        info.usesCompose = usesCompose(gradle);

        info.dependencies.addAll(parseDependencies(gradle));
    }

    /** Jetpack Compose is enabled in a module build script (build feature, compiler plugin or Compose libraries). */
    public static boolean usesCompose(String gradleText) {
        String g = stripComments(gradleText == null ? "" : gradleText);
        return Pattern.compile("\\bcompose\\s*=?\\s*true").matcher(g).find()
                || g.contains("plugin.compose") || g.contains("plugins.kotlin.compose") || g.contains("plugins.compose.compiler")
                || g.contains("androidx.compose") || g.contains("compose.bom") || g.contains("compose-bom")
                || g.contains("activity.compose") || g.contains("activity-compose");
    }

    /** "implementation x:y:1" lines of a build script (project / file / platform dependencies skipped). */
    public static List<String> parseDependencies(String gradleText) {
        List<String> out = new ArrayList<>();
        String gradle = stripComments(gradleText == null ? "" : gradleText);
        Matcher dep = Pattern.compile("(?m)^\\s*(implementation|api|compileOnly|kapt|annotationProcessor)\\s*\\(?\\s*([^\\n]+)").matcher(gradle);
        while (dep.find()) {
            String value = dep.group(2).trim();
            if (value.endsWith(")")) value = value.substring(0, value.length() - 1).trim();
            value = value.replace("\"", "").replace("'", "");
            // platform(...) / enforcedPlatform(...): a BOM giving the versions of the versionless dependencies
            for (String prefix : new String[]{"platform(", "enforcedPlatform("}) {
                if (value.startsWith(prefix)) {
                    String inner = value.substring(prefix.length());
                    int close = inner.lastIndexOf(')');
                    if (close >= 0) inner = inner.substring(0, close);
                    inner = inner.trim();
                    if (!inner.isEmpty() && !inner.startsWith("project(")) out.add("platform " + inner);
                    value = "";
                    break;
                }
            }
            if (value.isEmpty()) continue;
            if (value.startsWith("fileTree") || value.startsWith("project(") || value.startsWith("platform(")
                    || value.startsWith("projects.") || value.startsWith("files(")) {
                continue;
            }
            out.add(dep.group(1) + " " + value);
        }
        return out;
    }

    /** Build script text of a module folder ("" if none). */
    public static String gradleTextOf(File moduleDir) {
        return readGradleText(moduleDir);
    }

    static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    // ---------------------------------------------------------------- manifest

    void parseManifest(ProjectInfo info) throws IOException {
        Document doc = parseXml(info.manifestFile);
        Element manifest = doc.getDocumentElement();
        info.manifestPackage = manifest.getAttribute("package");
        String vc = attr(manifest, "versionCode");
        if (!vc.isEmpty() && "1".equals(info.versionCode)) info.versionCode = vc;
        String vn = attr(manifest, "versionName");
        if (!vn.isEmpty() && "1.0".equals(info.versionName)) info.versionName = vn;

        NodeList usesSdk = manifest.getElementsByTagName("uses-sdk");
        if (usesSdk.getLength() > 0) {
            Element sdk = (Element) usesSdk.item(0);
            if (info.minSdk == 0) info.minSdk = parseIntSafe(attr(sdk, "minSdkVersion"));
            if (info.targetSdk == 0) info.targetSdk = parseIntSafe(attr(sdk, "targetSdkVersion"));
        }

        NodeList perms = manifest.getElementsByTagName("uses-permission");
        for (int i = 0; i < perms.getLength(); i++) {
            String name = attr((Element) perms.item(i), "name");
            if (!name.isEmpty()) info.permissions.add(name);
        }

        String pkg = info.codePackage();
        NodeList apps = manifest.getElementsByTagName("application");
        if (apps.getLength() == 0) return;
        Element app = (Element) apps.item(0);
        info.appLabel = attr(app, "label");
        info.appIcon = attr(app, "icon");
        info.appRoundIcon = attr(app, "roundIcon");
        String appClass = attr(app, "name");
        if (!appClass.isEmpty()) info.applicationClass = resolveClassName(pkg, appClass);

        for (Node n = app.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e)) continue;
            String tag = e.getTagName();
            String name = attr(e, "name");
            if (name.isEmpty()) continue;
            String className = resolveClassName(pkg, name);
            switch (tag) {
                case "activity", "activity-alias" -> {
                    if (tag.equals("activity-alias")) break;
                    ActivityInfo activity = new ActivityInfo();
                    activity.className = className;
                    activity.screenOrientation = attr(e, "screenOrientation");
                    activity.windowSoftInputMode = attr(e, "windowSoftInputMode");
                    activity.theme = attr(e, "theme");
                    activity.launcher = isLauncher(e);
                    info.activities.add(activity);
                }
                case "service" -> info.services.add(className);
                case "receiver" -> info.receivers.add(className);
                case "provider" -> info.providers.add(className);
                default -> {
                }
            }
        }
        // Make sure exactly one launcher activity exists (first activity as fallback)
        boolean hasLauncher = false;
        for (ActivityInfo a : info.activities) {
            if (a.launcher) {
                if (hasLauncher) a.launcher = false;
                hasLauncher = true;
            }
        }
        if (!hasLauncher && !info.activities.isEmpty()) {
            info.activities.get(0).launcher = true;
        }
    }

    private static boolean isLauncher(Element activity) {
        NodeList filters = activity.getElementsByTagName("intent-filter");
        for (int i = 0; i < filters.getLength(); i++) {
            Element filter = (Element) filters.item(i);
            boolean main = false, launcher = false;
            NodeList actions = filter.getElementsByTagName("action");
            for (int j = 0; j < actions.getLength(); j++) {
                if ("android.intent.action.MAIN".equals(attr((Element) actions.item(j), "name"))) main = true;
            }
            NodeList categories = filter.getElementsByTagName("category");
            for (int j = 0; j < categories.getLength(); j++) {
                if ("android.intent.category.LAUNCHER".equals(attr((Element) categories.item(j), "name"))) launcher = true;
            }
            if (main && launcher) return true;
        }
        return false;
    }

    static String resolveClassName(String pkg, String name) {
        if (name.startsWith(".")) return pkg + name;
        if (!name.contains(".")) return pkg.isEmpty() ? name : pkg + "." + name;
        return name;
    }

    private static String attr(Element e, String localName) {
        String v = e.getAttributeNS(ANDROID_NS, localName);
        if (v == null || v.isEmpty()) v = e.getAttribute("android:" + localName);
        return v == null ? "" : v;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static Document parseXml(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            } catch (Exception ignored) {
            }
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(in);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Couldn't parse " + file.getName() + ": " + e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------- sources & layouts

    void collectSources(ProjectInfo info) {
        for (File root : info.sourceRoots) {
            collectSourceFiles(root, root, info);
        }
        for (ActivityInfo activity : info.activities) {
            activity.sourceFile = info.sourceFiles.get(activity.className);
            if (activity.sourceFile == null) {
                // Manifest package / namespace differs from the source package: match the class by its simple name
                String simple = activity.simpleName();
                String match = null;
                int matches = 0;
                for (String fqcn : info.sourceFiles.keySet()) {
                    if (fqcn.equals(simple) || fqcn.endsWith("." + simple)) {
                        match = fqcn;
                        matches++;
                    }
                }
                if (matches == 1) {
                    logger.log("Activity " + activity.className + " found as " + match);
                    activity.className = match;
                    activity.sourceFile = info.sourceFiles.get(match);
                }
            }
            if (activity.sourceFile == null) {
                // Kotlin: the activity class can live in a file with another name
                File file = info.kotlinClasses.get(activity.className);
                String found = activity.className;
                if (file == null) {
                    String simple = activity.simpleName();
                    int matches = 0;
                    for (Map.Entry<String, File> e : info.kotlinClasses.entrySet()) {
                        if (e.getKey().equals(simple) || e.getKey().endsWith("." + simple)) {
                            file = e.getValue();
                            found = e.getKey();
                            matches++;
                        }
                    }
                    if (matches != 1) file = null;
                }
                if (file != null) {
                    logger.log("Activity " + activity.className + " found in " + file.getName());
                    activity.className = found;
                    activity.sourceFile = file;
                }
            }
        }
        addUndeclaredActivities(info);
    }

    /**
     * Activities of the sources that the manifest doesn't declare (a class extending ...Activity): they are
     * imported as screens too. Base classes extended by other activities and abstract classes are left as
     * source files.
     */
    void addUndeclaredActivities(ProjectInfo info) {
        Set<String> known = new HashSet<>();
        for (ActivityInfo a : info.activities) known.add(a.className);
        /* classes of the sources: file classes + other top level classes of Kotlin files */
        Map<String, File> classes = new LinkedHashMap<>(info.sourceFiles);
        for (Map.Entry<String, File> e : info.kotlinClasses.entrySet()) classes.putIfAbsent(e.getKey(), e.getValue());
        Map<File, String> fileTexts = new HashMap<>();
        Map<String, String> texts = new LinkedHashMap<>();
        for (Map.Entry<String, File> e : classes.entrySet()) {
            String text = fileTexts.get(e.getValue());
            if (text == null) {
                try {
                    text = readText(e.getValue());
                } catch (IOException ignored) {
                    continue;
                }
                fileTexts.put(e.getValue(), text);
            }
            texts.put(e.getKey(), text);
        }
        for (Map.Entry<String, String> e : texts.entrySet()) {
            String fqcn = e.getKey();
            if (known.contains(fqcn)) continue;
            int dot = fqcn.lastIndexOf('.');
            String simple = dot >= 0 ? fqcn.substring(dot + 1) : fqcn;
            String text = e.getValue();
            String q = Pattern.quote(simple);
            File file = classes.get(fqcn);
            boolean kotlin = file.getName().endsWith(".kt");
            Pattern declaration = kotlin
                    ? Pattern.compile("(?m)^\\s*((?:\\w+\\s+)*)class\\s+" + q + "\\b[^{=]*?:\\s*([\\w.]*Activity)\\s*(?:<[^{(]*>)?\\s*\\(")
                    : Pattern.compile("(?m)^\\s*((?:\\w+\\s+)*)class\\s+" + q + "\\b[^{]*?\\bextends\\s+([\\w.]*Activity)\\b");
            Matcher m = declaration.matcher(text);
            if (!m.find() || m.group(1).contains("abstract")) continue;
            boolean isBase = false;
            Pattern extendsIt = Pattern.compile("\\bextends\\s+(?:[\\w.]+\\.)?" + q + "\\b|[:,]\\s*(?:[\\w.]+\\.)?" + q + "\\s*(?:<[^{(]*>)?\\s*\\(");
            for (Map.Entry<File, String> other : fileTexts.entrySet()) {
                String otherText = other.getKey().equals(file) ? text.replace(m.group(), "") : other.getValue();
                if (extendsIt.matcher(otherText).find()) {
                    isBase = true;
                    break;
                }
            }
            if (isBase) {
                logger.log("Activity " + fqcn + " is a base class of other activities, it stays a source file");
                continue;
            }
            ActivityInfo activity = new ActivityInfo();
            activity.className = fqcn;
            activity.sourceFile = file;
            activity.screenOrientation = "";
            activity.windowSoftInputMode = "";
            activity.theme = "";
            info.activities.add(activity);
            known.add(fqcn);
            logger.log("Activity " + fqcn + " (not in the manifest) is imported as a screen");
        }
        if (!info.activities.isEmpty()) {
            boolean hasLauncher = false;
            for (ActivityInfo a : info.activities) hasLauncher |= a.launcher;
            if (!hasLauncher) {
                // No launcher in the manifest: prefer an activity called MainActivity
                ActivityInfo launcher = info.activities.get(0);
                for (ActivityInfo a : info.activities) {
                    if (a.simpleName().equals("MainActivity")) {
                        launcher = a;
                        break;
                    }
                }
                launcher.launcher = true;
            }
        }
    }

    /** Top level classes of a Kotlin file (not nested ones: only declarations at brace depth 0). */
    static List<String> kotlinTopLevelClasses(String text) {
        List<String> out = new ArrayList<>();
        String masked = text.replaceAll("\"\"\"[\\s\\S]*?\"\"\"", "\"\"")
                .replaceAll("\"(?:\\\\.|[^\"\\\\\\n])*\"", "\"\"")
                .replaceAll("'(?:\\\\.|[^'\\\\\\n])'", "' '")
                .replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", "");
        int depth = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[{}]|\\bclass\\s+(\\w+)").matcher(masked);
        while (m.find()) {
            String t = m.group();
            if (t.equals("{")) depth++;
            else if (t.equals("}")) depth = Math.max(0, depth - 1);
            else if (depth == 0) out.add(m.group(1));
        }
        return out;
    }

    private void collectSourceFiles(File root, File dir, ProjectInfo info) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            if (f.isDirectory()) {
                collectSourceFiles(root, f, info);
            } else if (f.getName().endsWith(".java") || f.getName().endsWith(".kt")) {
                String rel = root.toURI().relativize(f.toURI()).getPath();
                String noExt = rel.substring(0, rel.lastIndexOf('.'));
                String fqcn = noExt.replace('/', '.');
                // Prefer the declared package if it differs from the folder structure
                try {
                    String text = readText(f);
                    String declared = firstGroup(text, "(?m)^\\s*package\\s+([\\w.]+)");
                    if (!declared.isEmpty()) {
                        String simple = f.getName().substring(0, f.getName().lastIndexOf('.'));
                        fqcn = declared + "." + simple;
                    }
                } catch (IOException ignored) {
                }
                info.sourceFiles.put(fqcn, f);
                if (f.getName().endsWith(".kt")) {
                    info.usesKotlin = true;
                    try {
                        String text = readText(f);
                        String declared = firstGroup(text, "(?m)^\\s*package\\s+([\\w.]+)");
                        for (String cls : kotlinTopLevelClasses(text)) {
                            String name = declared.isEmpty() ? cls : declared + "." + cls;
                            if (!name.equals(fqcn)) info.kotlinClasses.put(name, f);
                        }
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    void collectLayouts(ProjectInfo info) {
        File[] dirs = info.resDir.listFiles(f -> f.isDirectory()
                && (f.getName().equals("layout") || f.getName().startsWith("layout-")));
        if (dirs == null) return;
        // Default resources always win. Qualified-only resources still need a Designer screen;
        // choose one reproducibly, leaving all variants in the original resource/project backup.
        Arrays.sort(dirs, Comparator.comparing((File f) -> !f.getName().equals("layout"))
                .thenComparing(File::getName));
        for (File dir : dirs) {
            File[] files = dir.listFiles(f -> f.isFile() && f.getName().endsWith(".xml"));
            if (files == null) continue;
            Arrays.sort(files, Comparator.comparing(File::getName));
            for (File f : files) {
                String name = f.getName().substring(0, f.getName().length() - 4);
                if (!info.layouts.containsKey(name)) {
                    info.layouts.put(name, f);
                    if (!dir.getName().equals("layout")) logger.log("Layout " + name
                            + " has no default variant; Designer uses " + dir.getName() + "/" + f.getName());
                }
            }
        }
    }

    void resolveAppLabel(ProjectInfo info) {
        String label = info.appLabel;
        if (label.startsWith("@string/")) {
            String key = label.substring("@string/".length());
            String resolved = findStringResource(info.resDir, key);
            info.appLabel = resolved == null ? key : resolved;
        }
        if (info.appLabel.isEmpty()) {
            info.appLabel = info.projectRoot.getName();
        }
    }

    static String findStringResource(File resDir, String key) {
        File values = new File(resDir, "values");
        File[] files = values.listFiles((d, n) -> n.endsWith(".xml"));
        if (files == null) return null;
        for (File f : files) {
            try {
                Document doc = parseXml(f);
                NodeList strings = doc.getElementsByTagName("string");
                for (int i = 0; i < strings.getLength(); i++) {
                    Element e = (Element) strings.item(i);
                    if (key.equals(e.getAttribute("name"))) {
                        return e.getTextContent().replace("\\'", "'").replace("\\\"", "\"").trim();
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    /**
     * Reads a color from res/values/*.xml (e.g. colorPrimary), returns null when missing or not a literal.
     */
    public static Integer findColorResource(File resDir, String... names) {
        File values = new File(resDir, "values");
        File[] files = values.listFiles((d, n) -> n.endsWith(".xml"));
        if (files == null) return null;
        for (String key : names) {
            for (File f : files) {
                try {
                    Document doc = parseXml(f);
                    NodeList colors = doc.getElementsByTagName("color");
                    for (int i = 0; i < colors.getLength(); i++) {
                        Element e = (Element) colors.item(i);
                        if (key.equals(e.getAttribute("name"))) {
                            Integer parsed = parseColor(e.getTextContent().trim());
                            if (parsed != null) return parsed;
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return null;
    }

    static Integer parseColor(String value) {
        if (!value.startsWith("#")) return null;
        String hex = value.substring(1);
        try {
            if (hex.length() == 3) {
                hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
            }
            if (hex.length() == 6) {
                return (int) (0xff000000L | Long.parseLong(hex, 16));
            }
            if (hex.length() == 8) {
                return (int) Long.parseLong(hex, 16);
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    // ---------------------------------------------------------------- utils

    public static String readText(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    public static String relative(File root, File f) {
        String rel = root.toURI().relativize(f.toURI()).getPath();
        if (rel.isEmpty()) return ".";
        return rel.endsWith("/") ? rel.substring(0, rel.length() - 1) : rel;
    }

    /**
     * Converts a class name like "ProductDetailActivity" to a Sketchware file name ("product_detail").
     * Returns null when the class name can't round-trip through Sketchware's naming.
     */
    public static String toSketchwareFileName(String simpleClassName) {
        String base = simpleClassName;
        if (base.endsWith("Activity") && base.length() > "Activity".length()) {
            base = base.substring(0, base.length() - "Activity".length());
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0) sb.append('_');
                sb.append(Character.toLowerCase(c));
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String name = sb.toString().replaceAll("_+", "_");
        while (name.startsWith("_")) name = name.substring(1);
        while (name.endsWith("_")) name = name.substring(0, name.length() - 1);
        if (name.isEmpty() || !Character.isLetter(name.charAt(0))) {
            name = "screen_" + name;
        }
        return name.toLowerCase(Locale.ROOT);
    }

    /** Same algorithm as ProjectFileBean.getActivityName(String). */
    public static String sketchwareActivityName(String fileName) {
        String name = fileName.toLowerCase(Locale.ROOT);
        while (name.contains("_")) {
            int index = name.indexOf('_');
            if (index + 1 == name.length()) {
                name = name.substring(0, name.length() - 1);
            } else {
                String firstPart = index == 0 ? "" : name.substring(0, index);
                char camelCase = Character.toUpperCase(name.charAt(index + 1));
                String lastPart = name.substring(index + 2);
                name = firstPart + camelCase + lastPart;
            }
        }
        name += "Activity";
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}
