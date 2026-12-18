package pro.sketchware.apk.module;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import pro.sketchware.modules.AndroidModules;

/**
 * What jadx wrote → something usable: a fixed Android Studio project (ZIP) or an Android library module of the
 * current project ({@link AndroidModules}). Pure Java.
 */
public final class ApkProjects {

    static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    /** what stays in src/main; jadx puts the APK's other root files (kotlin/, META-INF/, *.bin…) there too */
    private static final Set<String> SOURCE_SET_DIRS = new HashSet<>(Arrays.asList(
            "java", "res", "assets", "AndroidManifest.xml", "jniLibs", "resources"));
    private static final Set<String> LIBRARY_PACKAGES = new HashSet<>(Arrays.asList(
            "android", "androidx", "kotlin", "kotlinx", "com/google", "org/intellij", "org/jetbrains", "_COROUTINE",
            "j$", "okhttp3", "okio", "retrofit2", "com/squareup", "io/reactivex", "dagger", "javax"));

    private ApkProjects() {
    }

    /** The library packages (a/b form) the class decompilers can leave out. */
    static java.util.List<String> libraryPackages() {
        java.util.List<String> list = new java.util.ArrayList<>(LIBRARY_PACKAGES);
        java.util.Collections.sort(list);
        return list;
    }

    // ------------------------------------------------------------------ APK inspection

    /** What the APK is made of (the warnings of the report). */
    public static final class Info {
        public int dexFiles;
        public final Set<String> abis = new TreeSet<>();
        public int nativeLibraries;
        public boolean flutter;
        public boolean reactNative;
        public boolean hermes;
        public boolean unity;
        public boolean xamarin;
        public boolean kotlin;
        public boolean compose;
        public boolean splitApk;
    }

    public static Info inspect(File apk) throws IOException {
        Info info = new Info();
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.matches("classes\\d*\\.dex")) info.dexFiles++;
                else if (name.startsWith("lib/") && name.endsWith(".so")) {
                    String[] parts = name.split("/");
                    if (parts.length == 3) {
                        info.abis.add(parts[1]);
                        info.nativeLibraries++;
                        String lib = parts[2];
                        if (lib.equals("libflutter.so") || lib.equals("libapp.so")) info.flutter = true;
                        if (lib.equals("libunity.so") || lib.equals("libil2cpp.so")) info.unity = true;
                        if (lib.equals("libmonodroid.so") || lib.equals("libmonosgen-2.0.so")) info.xamarin = true;
                        if (lib.equals("libhermes.so")) info.hermes = true;
                        if (lib.equals("libreactnativejni.so")) info.reactNative = true;
                    }
                } else if (name.equals("assets/index.android.bundle")) info.reactNative = true;
                else if (name.equals("assets/flutter_assets/AssetManifest.json") || name.startsWith("assets/flutter_assets/")) {
                    info.flutter = true;
                } else if (name.startsWith("kotlin/") || (name.startsWith("META-INF/") && name.endsWith(".kotlin_module"))) {
                    info.kotlin = true;
                } else if (name.startsWith("META-INF/androidx.compose.")) info.compose = true;
                else if (name.startsWith("assemblies/")) info.xamarin = true;
            }
            /* split APKs (App Bundle installs) have no code of their own */
            info.splitApk = info.dexFiles == 0 && zip.getEntry("resources.arsc") != null;
        }
        if (info.nativeLibraries > 0 && info.abis.isEmpty()) info.nativeLibraries = 0;
        return info;
    }

    // ------------------------------------------------------------------ jadx output → valid source set

    /** Counts of {@link #fixSourceSet}. */
    public static final class Fixes {
        public int javaResources;
        public int nativeLibraries;
        public int signatureFiles;
    }

    /**
     * Makes the app module jadx wrote a valid Gradle source set: lib/&lt;abi&gt; → jniLibs, the APK's other root files
     * → resources/ (Java resources: kotlin/, META-INF/services…), signature files of the APK dropped.
     */
    public static Fixes fixSourceSet(File appDir) throws IOException {
        Fixes fixes = new Fixes();
        File main = new File(appDir, "src/main");
        /* baseline profile of the APK: AGP generates its own */
        File dexopt = new File(main, "assets/dexopt");
        if (dexopt.isDirectory()) {
            ApkDecompiler.deleteRecursively(dexopt);
            File assets = new File(main, "assets");
            if (listOrEmpty(assets).length == 0) Files.deleteIfExists(assets.toPath());
        }
        File[] children = main.listFiles();
        if (children == null) return fixes;
        for (File c : children) {
            String name = c.getName();
            if (SOURCE_SET_DIRS.contains(name)) continue;
            if (name.equals("lib") && c.isDirectory()) {
                File jni = new File(main, "jniLibs");
                fixes.nativeLibraries += moveTree(c, jni);
                continue;
            }
            if (name.equals("META-INF") && c.isDirectory()) {
                for (File f : listOrEmpty(c)) {
                    String n = f.getName().toUpperCase(Locale.ROOT);
                    if (f.isFile() && (n.equals("MANIFEST.MF") || n.endsWith(".SF") || n.endsWith(".RSA")
                            || n.endsWith(".DSA") || n.endsWith(".EC"))) {
                        Files.delete(f.toPath());
                        fixes.signatureFiles++;
                    }
                }
                /* AGP writes its own app-metadata.properties */
                ApkDecompiler.deleteRecursively(new File(c, "com/android/build/gradle"));
                if (listOrEmpty(c).length == 0) {
                    Files.delete(c.toPath());
                    continue;
                }
            }
            fixes.javaResources += moveTree(c, new File(main, "resources/" + name));
        }
        return fixes;
    }

    /** Share of the app's own classes with obfuscated names (a.java, bc.java…): 0..1, -1 if none. */
    public static float obfuscation(File javaDir) {
        int[] counts = new int[2];
        countClasses(javaDir, "", counts);
        return counts[0] == 0 ? -1 : counts[1] / (float) counts[0];
    }

    private static void countClasses(File dir, String rel, int[] counts) {
        for (File f : listOrEmpty(dir)) {
            String path = rel.isEmpty() ? f.getName() : rel + "/" + f.getName();
            if (f.isDirectory()) {
                if (!isLibraryPackage(path)) countClasses(f, path, counts);
            } else if (f.getName().endsWith(".java")) {
                counts[0]++;
                String simple = f.getName().substring(0, f.getName().length() - 5);
                if (simple.length() <= 2 || dir.getName().length() <= 2 && rel.contains("/")) counts[1]++;
            }
        }
    }

    static boolean isLibraryPackage(String path) {
        for (String p : LIBRARY_PACKAGES) if (path.equals(p)) return true;
        return false;
    }

    /** Is the folder {@code dir} (a/b/c) a library package or inside one? */
    static boolean inLibraryPackage(String dir) {
        for (String p : LIBRARY_PACKAGES) if (dir.equals(p) || dir.startsWith(p + "/")) return true;
        return false;
    }

    /** Kotlin Gradle plugin of the Android Studio project jadx writes (AGP 8: Kotlin is a separate plugin there). */
    static final String KOTLIN_GRADLE_PLUGIN = "2.1.21";

    /**
     * The Android Studio project jadx wrote now has Kotlin sources: the Kotlin plugin in both build scripts
     * (the plugin adds the standard library itself).
     */
    public static void enableKotlin(File projectDir, File appDir) throws IOException {
        File root = new File(projectDir, "build.gradle");
        if (root.isFile()) {
            String g = read(root);
            if (!g.contains("kotlin-gradle-plugin")) {
                String withKotlin = g.replaceFirst("(classpath\\s+['\"]com\\.android\\.tools\\.build:gradle:[^'\"]+['\"])",
                        "$1\n        classpath 'org.jetbrains.kotlin:kotlin-gradle-plugin:" + KOTLIN_GRADLE_PLUGIN + "'");
                if (!withKotlin.equals(g)) write(root, withKotlin);
            }
        }
        File app = new File(appDir, "build.gradle");
        if (app.isFile()) write(app, withKotlinPlugin(read(app), "kotlin-android"));
    }

    /** A build script with the Kotlin Android plugin and JVM target 1.8 (as the Java options). */
    static String withKotlinPlugin(String gradle, String pluginId) {
        if (gradle.contains("kotlin-android") || gradle.contains("org.jetbrains.kotlin.android")) return gradle;
        String g = gradle.replaceFirst("(id\\s+['\"]com\\.android\\.(?:application|library)['\"])", "$1\n    id '" + pluginId + "'");
        Matcher m = Pattern.compile("(?m)^android\\s*\\{").matcher(g);
        if (m.find()) {
            g = g.substring(0, m.end()) + "\n    kotlinOptions {\n        jvmTarget = '1.8'\n    }\n" + g.substring(m.end());
        }
        return g;
    }

    // ------------------------------------------------------------------ ZIP (Android Studio project)

    /** Zips the project folder with {@code rootName}/ as its top folder. @return files written */
    public static int zip(File projectDir, File zipFile, String rootName) throws IOException {
        File parent = zipFile.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        File temp = new File(zipFile.getPath() + ".part");
        int n;
        try (ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temp), 1 << 16))) {
            n = zipTree(projectDir, rootName, out);
        }
        if (zipFile.exists()) Files.delete(zipFile.toPath());
        if (!temp.renameTo(zipFile)) throw new IOException("Can't write " + zipFile);
        return n;
    }

    private static int zipTree(File f, String path, ZipOutputStream out) throws IOException {
        if (f.isDirectory()) {
            int n = 0;
            File[] children = listOrEmpty(f);
            Arrays.sort(children);
            if (children.length == 0) {
                out.putNextEntry(new ZipEntry(path + "/"));
                out.closeEntry();
            }
            for (File c : children) n += zipTree(c, path + "/" + c.getName(), out);
            return n;
        }
        out.putNextEntry(new ZipEntry(path));
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
        }
        out.closeEntry();
        return 1;
    }

    // ------------------------------------------------------------------ module of the current project

    /**
     * Copies the app module jadx wrote ({@link #fixSourceSet} done) into the project's modules as an Android
     * library, <b>disabled</b> (decompiled code rarely builds as is). @return the new module
     */
    public static AndroidModules.Module toModule(File appDir, File modulesDir, String wantedName, String appPackage)
            throws IOException {
        if (!modulesDir.isDirectory() && !modulesDir.mkdirs()) throw new IOException("Can't create " + modulesDir);
        String appGradle = read(new File(appDir, "build.gradle"));
        String pkg = namespaceOf(appGradle, new File(appDir, "src/main/AndroidManifest.xml"));
        if (pkg.isEmpty()) pkg = appPackage == null ? "decompiled.app" : appPackage;

        List<AndroidModules.Module> modules = AndroidModules.list(modulesDir);
        String name = moduleName(modulesDir, wantedName);
        File dir = new File(modulesDir, name);
        File staging = new File(modulesDir, "." + name + ".part");
        ApkDecompiler.deleteRecursively(staging);
        try {
            AndroidModules.copyTree(new File(appDir, "src"), new File(staging, "src"), true);
            File manifest = new File(staging, "src/main/AndroidManifest.xml");
            if (manifest.isFile()) write(manifest, libraryManifest(read(manifest), pkg));
            /* fixed IDs (0x7f…) of the APK: wrong once merged into another app */
            File publicXml = new File(staging, "src/main/res/values/public.xml");
            if (publicXml.isFile()) Files.delete(publicXml.toPath());
            /* Kotlin sources (src/main/kotlin) need no plugin: the in-app build runs kotlinc for the modules, and
             * Sketchware's Gradle project (AGP 9) has Kotlin built in */
            write(new File(staging, "build.gradle"), libraryBuildScript(appGradle, pkg));
            write(new File(staging, "proguard-rules.pro"), "# rules of the decompiled app\n");
            if (!staging.renameTo(dir)) throw new IOException("Can't create " + dir);
        } finally {
            ApkDecompiler.deleteRecursively(staging);
        }
        AndroidModules.Module m = new AndroidModules.Module();
        m.name = name;
        m.dir = dir;
        m.gradlePath = ":" + name;
        m.type = AndroidModules.TYPE_ANDROID_LIBRARY;
        m.enabled = false;
        modules.add(m);
        AndroidModules.save(modulesDir, modules);
        return m;
    }

    /** android:name of &lt;application&gt; (the app's Application class), "" if none. */
    public static String applicationClass(File manifest) {
        try {
            Matcher m = Pattern.compile("<application\\b[^>]*?\\bandroid:name\\s*=\\s*\"([\\w.$]+)\"").matcher(read(manifest));
            return m.find() ? m.group(1) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** A free, valid module folder name from the app name ("My App" → my_app, my_app2…). */
    static String moduleName(File modulesDir, String wanted) {
        String base = wanted == null ? "" : wanted.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_.-]+", "_").replaceAll("_+", "_").replaceFirst("^[_.-]+", "").replaceFirst("[_.-]+$", "");
        if (base.isEmpty()) base = "decompiled";
        if (Character.isDigit(base.charAt(0))) base = "m_" + base;
        if (base.length() > 40) base = base.substring(0, 40);
        String name = base;
        for (int i = 2; new File(modulesDir, name).exists() || AndroidModules.validateNewName(modulesDir, name) != null; i++) {
            name = base + i;
        }
        return name;
    }

    static String namespaceOf(String gradle, File manifest) {
        Matcher m = Pattern.compile("namespace\\s*=?\\s*[\"']([\\w.]+)[\"']").matcher(gradle);
        if (m.find()) return m.group(1);
        if (manifest.isFile()) {
            try {
                m = Pattern.compile("<manifest\\b[^>]*\\bpackage\\s*=\\s*\"([\\w.]+)\"").matcher(read(manifest));
                if (m.find()) return m.group(1);
            } catch (IOException ignored) {
            }
        }
        return "";
    }

    /** The app's build.gradle (from jadx) → an Android library build script. */
    static String libraryBuildScript(String appGradle, String namespace) {
        int compileSdk = intValue(appGradle, "compileSdk(?:Version)?", 35);
        int minSdk = Math.max(21, intValue(appGradle, "minSdk(?:Version)?", 21));
        return "// Decompiled from an APK by Sketchware Arena (APK → Module).\n"
                + "// The code comes from jadx: it may need fixes before it builds.\n"
                + "plugins {\n"
                + "    id 'com.android.library'\n"
                + "}\n\n"
                + "android {\n"
                + "    namespace '" + namespace + "'\n"
                + "    compileSdk " + Math.max(compileSdk, 34) + "\n\n"
                + "    defaultConfig {\n"
                + "        minSdk " + minSdk + "\n"
                + "        vectorDrawables.useSupportLibrary = true\n"
                + "        consumerProguardFiles 'proguard-rules.pro'\n"
                + "    }\n\n"
                + "    compileOptions {\n"
                + "        sourceCompatibility JavaVersion.VERSION_1_8\n"
                + "        targetCompatibility JavaVersion.VERSION_1_8\n"
                + "    }\n\n"
                + "    lint {\n"
                + "        abortOnError false\n"
                + "    }\n"
                + "}\n\n"
                + "dependencies {\n"
                + "    // the APK's libraries are decompiled into src/main/java with the app's code\n"
                + "}\n";
    }

    private static int intValue(String gradle, String key, int fallback) {
        Matcher m = Pattern.compile("(?m)^\\s*" + key + "\\s*=?\\s*(\\d+)").matcher(gradle);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    /**
     * The app's manifest → a library manifest: no package / version / uses-sdk, no attributes on
     * &lt;application&gt; (they would clash with the app's), no launcher entry, and the original package in
     * authorities / own permissions replaced by ${applicationId} (else installing it next to the original app fails).
     */
    public static String libraryManifest(String xml, String pkg) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            Element root = doc.getDocumentElement();
            for (String a : new String[]{"package", "platformBuildVersionCode", "platformBuildVersionName", "split",
                    "android:versionCode", "android:versionName", "android:compileSdkVersion",
                    "android:compileSdkVersionCodename", "android:installLocation", "android:sharedUserId",
                    "android:sharedUserLabel", "android:isSplitRequired", "android:requiredSplitTypes", "android:splitTypes"}) {
                removeAttribute(root, a);
            }
            for (Element e : children(root, "uses-sdk")) root.removeChild(e);
            for (Element application : children(root, "application")) {
                while (application.getAttributes().getLength() > 0) {
                    Node a = application.getAttributes().item(0);
                    application.removeAttributeNode((org.w3c.dom.Attr) a);
                }
                for (Element component : allChildren(application)) {
                    for (Element filter : children(component, "intent-filter")) {
                        if (isLauncher(filter)) component.removeChild(filter);
                    }
                }
            }
            String prefix = pkg + ".";
            NodeList all = doc.getElementsByTagName("*");
            for (int i = 0; i < all.getLength(); i++) {
                Element e = (Element) all.item(i);
                String tag = e.getTagName();
                replacePackage(e, "authorities", pkg);
                if (tag.equals("permission") || tag.equals("uses-permission") || tag.equals("permission-tree")
                        || tag.equals("permission-group")) {
                    String name = e.getAttributeNS(ANDROID_NS, "name");
                    if (name.startsWith(prefix)) e.setAttributeNS(ANDROID_NS, "android:name", "${applicationId}." + name.substring(prefix.length()));
                }
                for (String a : new String[]{"permission", "readPermission", "writePermission", "taskAffinity"}) {
                    String v = e.getAttributeNS(ANDROID_NS, a);
                    if (v.startsWith(prefix)) e.setAttributeNS(ANDROID_NS, "android:" + a, "${applicationId}." + v.substring(prefix.length()));
                }
            }
            Transformer t = TransformerFactory.newInstance().newTransformer();
            t.setOutputProperty(OutputKeys.INDENT, "yes");
            t.setOutputProperty(OutputKeys.ENCODING, "utf-8");
            try {
                t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
            } catch (IllegalArgumentException ignored) {
            }
            StringWriter w = new StringWriter();
            t.transform(new DOMSource(doc), new StreamResult(w));
            /* drop the blank lines the indenting leaves where nodes were removed */
            return w.toString().replaceAll("(?m)^[ \\t]+\\r?\\n", "").replaceAll("\\n{2,}", "\n");
        } catch (Exception e) {
            throw new IOException("Manifest: " + e.getMessage(), e);
        }
    }

    private static void replacePackage(Element e, String attr, String pkg) {
        String v = e.getAttributeNS(ANDROID_NS, attr);
        if (v.isEmpty()) return;
        StringBuilder out = new StringBuilder();
        for (String part : v.split(";")) {
            if (out.length() > 0) out.append(';');
            if (part.equals(pkg)) out.append("${applicationId}");
            else if (part.startsWith(pkg + ".")) out.append("${applicationId}").append(part.substring(pkg.length()));
            else out.append(part);
        }
        e.setAttributeNS(ANDROID_NS, "android:" + attr, out.toString());
    }

    private static boolean isLauncher(Element filter) {
        boolean main = false;
        boolean launcher = false;
        for (Element c : allChildren(filter)) {
            String name = c.getAttributeNS(ANDROID_NS, "name");
            if (c.getTagName().equals("action") && name.equals("android.intent.action.MAIN")) main = true;
            if (c.getTagName().equals("category") && (name.equals("android.intent.category.LAUNCHER")
                    || name.equals("android.intent.category.LEANBACK_LAUNCHER"))) launcher = true;
        }
        return main && launcher;
    }

    private static void removeAttribute(Element e, String qualified) {
        if (qualified.startsWith("android:")) e.removeAttributeNS(ANDROID_NS, qualified.substring(8));
        else e.removeAttribute(qualified);
    }

    private static List<Element> children(Element parent, String tag) {
        List<Element> out = new ArrayList<>();
        for (Element e : allChildren(parent)) if (e.getTagName().equals(tag)) out.add(e);
        return out;
    }

    private static List<Element> allChildren(Element parent) {
        List<Element> out = new ArrayList<>();
        NodeList list = parent.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) if (list.item(i) instanceof Element) out.add((Element) list.item(i));
        return out;
    }

    // ------------------------------------------------------------------ files

    private static int moveTree(File from, File to) throws IOException {
        if (from.isDirectory()) {
            int n = 0;
            for (File c : listOrEmpty(from)) n += moveTree(c, new File(to, c.getName()));
            Files.deleteIfExists(from.toPath());
            return n;
        }
        File parent = to.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        if (to.exists()) Files.delete(to.toPath());
        if (!from.renameTo(to)) {
            Files.copy(from.toPath(), to.toPath());
            Files.delete(from.toPath());
        }
        return 1;
    }

    private static File[] listOrEmpty(File dir) {
        File[] f = dir.listFiles();
        return f == null ? new File[0] : f;
    }

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static void write(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }
}
