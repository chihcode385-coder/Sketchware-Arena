package pro.sketchware.importer;

import android.content.Context;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ProjectLibraryBean;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.DateTimeUtils;
import a.a.a.DeviceUtils;
import a.a.a.eC;
import a.a.a.hC;
import a.a.a.iC;
import a.a.a.lC;
import a.a.a.oB;
import a.a.a.wq;
import mod.hey.studios.project.ProjectSettings;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.flutter.FlutterProject;
import pro.sketchware.managers.inject.InjectRootLayoutManager;
import pro.sketchware.project.ProjectLanguage;

/**
 * Imports a ready Flutter project (pubspec.yaml + lib/*.dart) as a Flutter project of Sketchware: the whole project
 * is copied to {@link FlutterProject#projectDir} and kept as it is ({@link FlutterProject#SETTING_KEEP_SOURCES}).
 * The Dart code is edited in the file browser and built with Terminal (Flutter) or GitHub Actions; the project's own
 * android/ folder is used when it has one.
 */
public final class FlutterProjectImporter {

    /** Folders that are never copied (build outputs, caches, IDE files). */
    private static final Set<String> SKIPPED = new HashSet<>(Arrays.asList(
            "build", ".dart_tool", ".gradle", ".idea", ".git", ".kotlin", ".cxx", ".fvm", "Pods", ".symlinks",
            ".pub-cache", ".pub", "ephemeral"));
    private static final Set<String> SKIPPED_FILES = new HashSet<>(Arrays.asList(
            "local.properties", ".flutter-plugins", ".flutter-plugins-dependencies", ".packages"));

    public static class Info {
        public File root;
        /** pubspec "name" */
        public String name = "";
        public String description = "";
        public String versionName = "1.0.0";
        public String versionCode = "1";
        /** applicationId / namespace of android/app, "" if none */
        public String packageName = "";
        /** android:label of android/app, "" if none */
        public String appLabel = "";
        public boolean hasAndroid;
        public int dartFiles;
    }

    public static class Report {
        public String scId;
        public int files;
        public int dartFiles;
    }

    private final Context context;
    private final AndroidProjectImporter.Listener listener;

    public FlutterProjectImporter(Context context, AndroidProjectImporter.Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    /** The Flutter project in {@code dir} (its pubspec.yaml is there or one / two levels below), null if none. */
    public static File findRoot(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        if (isFlutterProject(dir)) return dir;
        for (int depth = 0; depth < 2; depth++) {
            File[] children = dir.listFiles(File::isDirectory);
            if (children == null) return null;
            File only = null;
            int count = 0;
            for (File c : children) {
                if (c.getName().startsWith(".") || c.getName().equals("__MACOSX")) continue;
                if (isFlutterProject(c)) return c;
                only = c;
                count++;
            }
            if (count != 1) return null;
            dir = only;
        }
        return null;
    }

    static boolean isFlutterProject(File dir) {
        File pubspec = new File(dir, "pubspec.yaml");
        if (!pubspec.isFile() || !new File(dir, "lib").isDirectory()) return false;
        try {
            String text = read(pubspec);
            return Pattern.compile("(?m)^\\s+(sdk:\\s*flutter|flutter:)").matcher(text).find()
                    || Pattern.compile("(?m)^flutter:").matcher(text).find();
        } catch (IOException e) {
            return false;
        }
    }

    public static Info scan(File root) throws IOException {
        if (root == null || !isFlutterProject(root)) throw new IOException("No Flutter project (pubspec.yaml + lib/) in " + root);
        Info info = new Info();
        info.root = root;
        String pubspec = read(new File(root, "pubspec.yaml"));
        info.name = yamlValue(pubspec, "name");
        info.description = yamlValue(pubspec, "description");
        String version = yamlValue(pubspec, "version");
        if (!version.isEmpty()) {
            int plus = version.indexOf('+');
            info.versionName = plus >= 0 ? version.substring(0, plus) : version;
            if (plus >= 0 && version.substring(plus + 1).matches("\\d+")) info.versionCode = version.substring(plus + 1);
        }
        File androidApp = new File(root, "android/app");
        info.hasAndroid = new File(androidApp, "src/main/AndroidManifest.xml").isFile();
        for (String script : new String[]{"build.gradle.kts", "build.gradle"}) {
            File f = new File(androidApp, script);
            if (!f.isFile()) continue;
            String text = stripComments(read(f));
            info.packageName = first(text, "applicationId\\s*=?\\s*[\"']([\\w.]+)[\"']");
            if (info.packageName.isEmpty()) info.packageName = first(text, "namespace\\s*=?\\s*[\"']([\\w.]+)[\"']");
            break;
        }
        File manifest = new File(androidApp, "src/main/AndroidManifest.xml");
        if (manifest.isFile()) {
            String text = read(manifest);
            String label = first(text, "<application\\b[^>]*android:label\\s*=\\s*\"([^\"]*)\"");
            if (!label.startsWith("@")) info.appLabel = label;
            if (info.packageName.isEmpty()) info.packageName = first(text, "<manifest\\b[^>]*\\bpackage\\s*=\\s*\"([\\w.]+)\"");
        }
        info.dartFiles = countDart(new File(root, "lib"));
        return info;
    }

    public Report run(Info info, AndroidProjectImporter.Options options) throws Exception {
        Report report = new Report();
        String packageName = !isEmpty(options.packageName) ? options.packageName.trim()
                : !info.packageName.isEmpty() ? info.packageName
                : "com.my." + (info.name.isEmpty() ? "flutterapp" : info.name.replaceAll("[^a-z0-9_]", ""));
        String appName = !isEmpty(options.appName) ? options.appName.trim()
                : !info.appLabel.isEmpty() ? info.appLabel : prettyName(info.name);
        String projectName = !isEmpty(options.projectName) ? options.projectName.trim() : AndroidProjectImporter.toProjectName(appName);

        listener.onProgress(5, "project");
        String sc = lC.b();
        report.scId = sc;
        log("Creating Sketchware Flutter project #" + sc + " (" + projectName + ", " + packageName + ")");
        HashMap<String, Object> data = new HashMap<>();
        data.put("sc_id", sc);
        data.put("my_sc_pkg_name", packageName);
        data.put("my_ws_name", projectName);
        data.put("my_app_name", appName);
        data.put("my_sc_reg_dt", new DateTimeUtils().a("yyyyMMddHHmmss"));
        data.put("custom_icon", false);
        data.put("isIconAdaptive", false);
        data.put("sc_ver_code", info.versionCode);
        data.put("sc_ver_name", info.versionName);
        data.put("sketchware_ver", DeviceUtils.d(context));
        data.put(ProjectLanguage.KEY, ProjectLanguage.FLUTTER);
        lC.a(sc, data);
        wq.a(context, sc);
        new oB().b(wq.b(sc));
        new File(wq.b(sc)).mkdirs();

        ProjectSettings settings = new ProjectSettings(sc);
        settings.setValue(ProjectLanguage.KEY, ProjectLanguage.FLUTTER);
        settings.setValue(FlutterProject.SETTING_KEEP_SOURCES, "true");

        /* an empty main screen: the editor needs one, the app itself is the imported Dart code */
        listener.onProgress(15, "screen");
        hC fileManager = new hC(sc);
        fileManager.b().clear();
        fileManager.c().clear();
        eC dataManager = new eC(sc);
        new InjectRootLayoutManager(sc).set("main.xml", InjectRootLayoutManager.getDefaultRootLayout());
        dataManager.c.put("main.xml", new ArrayList<>());
        dataManager.a("main.xml");
        fileManager.a(new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY, "main"));
        fileManager.j();
        dataManager.j();
        fileManager.m();
        iC libraryManager = new iC(sc);
        ProjectLibraryBean compat = libraryManager.c();
        compat.useYn = ProjectLibraryBean.LIB_USE_Y;
        libraryManager.l();

        listener.onProgress(25, "files");
        File target = FlutterProject.projectDir(sc);
        deleteRecursively(target);
        report.files = copy(info.root, target, "");
        report.dartFiles = countDart(new File(target, "lib"));
        log("Copied " + report.files + " files (" + report.dartFiles + " Dart files) to " + target.getAbsolutePath());
        if (info.hasAndroid) {
            log("The project's android/ folder is used by the builds");
        } else {
            log("No android/ folder: the build adds the Android runner with flutter create");
        }
        File icon = new File(info.root, "android/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png");
        if (!icon.isFile()) icon = new File(info.root, "android/app/src/main/res/mipmap-xxhdpi/ic_launcher.png");
        if (icon.isFile()) {
            File out = new File(wq.e() + File.separator + sc, "icon.png");
            out.getParentFile().mkdirs();
            Files.copy(icon.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
            data.put("custom_icon", true);
            lC.a(sc, data);
            log("App icon imported");
        }
        FlutterProject.export(sc);

        if (options.folderId != null && !ProjectFoldersManager.isRoot(options.folderId)) {
            ProjectFoldersManager.getInstance().setProjectFolder(sc, options.folderId);
        }
        listener.onProgress(100, "done");
        log("Import finished: Flutter project #" + sc + ". Edit the Dart code in the file browser (Design drawer →"
                + " File manager → Flutter project) and build with Terminal (Flutter) or GitHub Actions.");
        return report;
    }

    private int copy(File from, File to, String relative) throws IOException {
        int count = 0;
        File[] children = from.listFiles();
        if (children == null) return 0;
        if (!to.isDirectory() && !to.mkdirs()) throw new IOException("Can't create " + to);
        for (File c : children) {
            String rel = relative.isEmpty() ? c.getName() : relative + "/" + c.getName();
            if (c.isDirectory()) {
                if (SKIPPED.contains(c.getName()) || rel.equals(".sketchware")) continue;
                count += copy(c, new File(to, c.getName()), rel);
            } else if (c.isFile() && !SKIPPED_FILES.contains(c.getName())) {
                Files.copy(c.toPath(), new File(to, c.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
                count++;
            }
        }
        return count;
    }

    private void log(String message) {
        listener.onLog(message);
    }

    private static int countDart(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return 0;
        int n = 0;
        for (File c : children) n += c.isDirectory() ? countDart(c) : (c.getName().endsWith(".dart") ? 1 : 0);
        return n;
    }

    private static String yamlValue(String yaml, String key) {
        Matcher m = Pattern.compile("(?m)^" + Pattern.quote(key) + ":\\s*(.*)$").matcher(yaml);
        if (!m.find()) return "";
        String v = m.group(1).replaceAll("\\s+#.*$", "").trim();
        if (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == '\'')) v = v.substring(1, v.length() - 1);
        return v;
    }

    private static String first(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)(^|[^:])//.*$", "$1");
    }

    public static String prettyName(String name) {
        if (name == null || name.isEmpty()) return "Flutter App";
        StringBuilder sb = new StringBuilder();
        for (String part : name.split("_")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.length() == 0 ? "Flutter App" : sb.toString();
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static void deleteRecursively(File file) {
        if (!file.exists()) return;
        File[] children = file.isDirectory() ? file.listFiles() : null;
        if (children != null) for (File c : children) deleteRecursively(c);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
