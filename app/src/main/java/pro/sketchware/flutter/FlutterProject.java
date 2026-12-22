package pro.sketchware.flutter;

import android.util.Pair;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ComponentBean;
import com.besome.sketch.beans.EventBean;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import a.a.a.eC;
import a.a.a.hC;
import a.a.a.jC;
import a.a.a.kC;
import a.a.a.lC;
import a.a.a.wq;
import mod.hey.studios.moreblock.ReturnMoreblockManager;
import mod.hey.studios.util.ProjectFile;

/**
 * Reads a Sketchware project into a {@link FlutterGenerator.Project} and writes the Flutter project
 * ({@code mysc/<sc_id>-flutter}) that the Terminal / GitHub builds use.
 */
public final class FlutterProject {

    public static final String OUTPUT_APK = ".sketchware/terminal-output.apk";
    /** Web build of the terminal (copy of build/web). */
    public static final String OUTPUT_WEB = ".sketchware/web";
    /** Linux desktop bundle of the terminal (tar.gz of build/linux/arm64/release/bundle). */
    public static final String OUTPUT_LINUX = ".sketchware/linux-bundle.tar.gz";
    /** Windows desktop app of the terminal (zip of the Release folder: exe, flutter_windows.dll, data/). */
    public static final String OUTPUT_WINDOWS = ".sketchware/windows-x64.zip";
    /** Unsigned iOS app built in the terminal (Terminal target iOS). */
    public static final String OUTPUT_IOS = ".sketchware/ios-arm64.ipa";
    /** macOS app built in the terminal (zip of the universal, ad-hoc signed .app). */
    public static final String OUTPUT_MACOS = ".sketchware/macos.zip";
    /**
     * ProjectSettings key: "true" for an imported Flutter project. Its Dart code, pubspec.yaml, assets and android/
     * folder are kept as they are (edited in the file browser), Sketchware doesn't generate them from the design.
     */
    public static final String SETTING_KEEP_SOURCES = "flutter_keep_sources";
    /** Marker file: the build uses the project's own android/ folder (imported Flutter projects). */
    public static final String KEEP_ANDROID_MARKER = "sketchware/keep_android";

    private FlutterProject() {
    }

    /** Folder of the generated Flutter project, on the shared storage (reachable from the Ubuntu terminal). */
    public static File projectDir(String scId) {
        return new File(wq.d(scId) + "-flutter");
    }

    public static File outputApk(String scId) {
        return new File(projectDir(scId), OUTPUT_APK);
    }

    public static File outputWeb(String scId) {
        return new File(projectDir(scId), OUTPUT_WEB);
    }

    public static File outputLinux(String scId) {
        return new File(projectDir(scId), OUTPUT_LINUX);
    }

    public static File outputWindows(String scId) {
        return new File(projectDir(scId), OUTPUT_WINDOWS);
    }

    public static File outputIos(String scId) {
        return new File(projectDir(scId), OUTPUT_IOS);
    }

    public static File outputMacos(String scId) {
        return new File(projectDir(scId), OUTPUT_MACOS);
    }

    /** An imported Flutter project: its sources are kept, not generated from the design. */
    public static boolean keepsSources(String scId) {
        try {
            return "true".equals(new mod.hey.studios.project.ProjectSettings(scId).getValue(SETTING_KEEP_SOURCES, "false"));
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * configure_android.sh of an imported Flutter project: {@code flutter create} only when it has no Android runner,
     * its android/ folder isn't changed otherwise.
     */
    static String keepSourcesConfigureScript(String projectName, String packageName) {
        String pkg = packageName == null || packageName.isEmpty() ? "com.my.newproject" : packageName;
        int dot = pkg.lastIndexOf('.');
        String org = dot > 0 ? pkg.substring(0, dot) : "com.sketchware";
        String name = projectName == null || projectName.isEmpty() ? FlutterGenerator.packageName(pkg) : projectName;
        return "#!/bin/bash\n"
                + "# Imported Flutter project (Sketchware Arena): the project's own android/ folder is used.\n"
                + "# Usage: bash sketchware/configure_android.sh [--no-ndk]   (run in the project folder)\n"
                + "set -e\n"
                + "ORG=" + FlutterGenerator.shell(org) + "\n"
                + "NAME=" + FlutterGenerator.shell(name) + "\n"
                + """
                if [ ! -f android/app/src/main/AndroidManifest.xml ]; then
                  echo "Creating the Android runner (flutter create)"
                  flutter create --org "$ORG" --project-name "$NAME" --platforms android --no-pub .
                fi
                if [ "$1" = "--no-ndk" ]; then
                  # The NDK isn't available for ARM Linux hosts: debug builds don't need it
                  G=android/app/build.gradle.kts
                  [ -f "$G" ] || G=android/app/build.gradle
                  [ -f "$G" ] && sed -i -E '/ndkVersion/d' "$G"
                fi
                echo "Android runner: android/ of the project"
                """;
    }

    /** "name:" of pubspec.yaml, "" if none. */
    public static String pubspecName(File pubspec) {
        try {
            for (String line : new String(Files.readAllBytes(pubspec.toPath()), StandardCharsets.UTF_8).split("\n")) {
                if (line.startsWith("name:")) {
                    return line.substring(5).replaceAll("#.*$", "").trim().replace("\"", "").replace("'", "");
                }
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    /** Reads the activities, views, events, images and fonts of a project. */
    public static FlutterGenerator.Project load(String scId) {
        FlutterGenerator.Project p = new FlutterGenerator.Project();
        HashMap<String, Object> meta = lC.b(scId);
        if (meta != null) {
            p.appName = nonEmpty(meta.get("my_app_name"), p.appName);
            p.packageName = nonEmpty(meta.get("my_sc_pkg_name"), p.packageName);
            p.versionName = nonEmpty(meta.get("sc_ver_name"), p.versionName);
            p.versionCode = nonEmpty(meta.get("sc_ver_code"), p.versionCode);
        }
        try {
            p.colorPrimary = ProjectFile.getColor(scId, ProjectFile.COLOR_PRIMARY);
            p.colorAccent = ProjectFile.getColor(scId, ProjectFile.COLOR_ACCENT);
        } catch (Exception ignored) {
        }

        hC files = jC.b(scId);
        eC data = jC.a(scId);
        List<ProjectFileBean> activities = new ArrayList<>(files.b());
        /* main first: it is the start screen */
        activities.sort((a, b) -> Boolean.compare(!"main".equals(a.fileName), !"main".equals(b.fileName)));
        for (ProjectFileBean file : activities) {
            FlutterGenerator.Screen s = new FlutterGenerator.Screen();
            s.fileName = file.fileName;
            s.className = FlutterGenerator.screenClassName(file.fileName);
            s.route = "main".equals(file.fileName) ? "/" : "/" + file.fileName;
            s.title = p.appName;
            s.toolbar = file.hasActivityOption(ProjectFileBean.OPTION_ACTIVITY_TOOLBAR);
            s.fullscreen = file.hasActivityOption(ProjectFileBean.OPTION_ACTIVITY_FULLSCREEN);
            ArrayList<ViewBean> views = data.d(file.getXmlName());
            if (views != null) s.views = views;
            if (file.hasActivityOption(ProjectFileBean.OPTION_ACTIVITY_FAB)) {
                s.fab = data.h(file.getXmlName());
            }
            if (file.hasActivityOption(ProjectFileBean.OPTION_ACTIVITY_DRAWER)) {
                ArrayList<ViewBean> drawer = data.d(file.getDrawerXmlName());
                s.drawerViews = drawer == null ? new ArrayList<>() : drawer;
            }
            String javaName = file.getJavaName();
            ArrayList<EventBean> events = data.g(javaName);
            if (events != null) {
                for (EventBean event : events) {
                    if (event.targetId == null || event.eventName == null) continue;
                    s.events.add(new FlutterGenerator.Event(event.eventType, event.targetId, event.eventName));
                    if (!"onClick".equals(event.eventName)) continue;
                    String target = event.targetId;
                    if (target.startsWith("_drawer_")) target = target.substring("_drawer_".length());
                    s.clickEvents.add(target);
                }
            }
            loadLogic(data, javaName, s);
            p.screens.add(s);
            collectCustomViews(data, s.views, p.customViews);
            if (s.drawerViews != null) collectCustomViews(data, s.drawerViews, p.customViews);
        }

        kC resources = jC.d(scId);
        try {
            for (String name : resources.m()) {
                String path = resources.f(name);
                if (path == null) continue;
                File f = new File(path);
                if (f.isFile()) p.images.put(name, name + extension(f.getName(), ".png"));
            }
        } catch (Exception ignored) {
        }
        try {
            for (String name : resources.p()) {
                String path = resources.i(name);
                if (path == null) continue;
                File f = new File(path);
                if (f.isFile()) p.sounds.put(name, name + extension(f.getName(), ".mp3"));
            }
        } catch (Exception ignored) {
        }
        try {
            for (FlutterGenerator.Screen s : p.screens) {
                collectFonts(resources, s.views, p.fonts);
                if (s.drawerViews != null) collectFonts(resources, s.drawerViews, p.fonts);
            }
            for (List<ViewBean> views : p.customViews.values()) collectFonts(resources, views, p.fonts);
        } catch (Exception ignored) {
        }
        loadStrings(new File(wq.b(scId) + "/files/resource/values/strings.xml"), p.strings);
        /* Library, Dart manager, Assets, Permissions, AndroidManifest, Strings Translate, Code shrinking, Resource */
        FlutterExtras.load(scId, p);
        return p;
    }

    /** String resources of the project (getResStr / getResString blocks). */
    static void loadStrings(File file, Map<String, String> out) {
        if (!file.isFile()) return;
        try {
            String xml = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<string\\s+[^>]*name=\"([^\"]+)\"[^>]*>(.*?)</string>", java.util.regex.Pattern.DOTALL)
                    .matcher(xml);
            while (m.find()) {
                String value = m.group(2);
                if (value.startsWith("<![CDATA[") && value.endsWith("]]>")) {
                    value = value.substring(9, value.length() - 3);
                } else {
                    value = value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                            .replace("&apos;", "'").replace("&amp;", "&")
                            .replace("\\n", "\n").replace("\\t", "\t").replace("\\'", "'").replace("\\\"", "\"");
                }
                out.put(m.group(1), value);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    /** Blocks, variables, lists and More Blocks of an activity (for the Dart code of its events). */
    private static void loadLogic(eC data, String javaName, FlutterGenerator.Screen s) {
        try {
            HashMap<String, ArrayList<BlockBean>> blocks = data.b(javaName);
            if (blocks != null) {
                for (Map.Entry<String, ArrayList<BlockBean>> entry : blocks.entrySet()) {
                    if (entry.getValue() != null) s.blocks.put(entry.getKey(), entry.getValue());
                }
            }
            ArrayList<Pair<Integer, String>> variables = data.k(javaName);
            if (variables != null) {
                for (Pair<Integer, String> v : variables) s.variables.add(new FlutterGenerator.Variable(v.first, v.second));
            }
            ArrayList<Pair<Integer, String>> lists = data.j(javaName);
            if (lists != null) {
                for (Pair<Integer, String> l : lists) s.lists.add(new FlutterGenerator.Variable(l.first, l.second));
            }
            ArrayList<ComponentBean> components = data.e(javaName);
            if (components != null) {
                for (ComponentBean c : components) {
                    s.components.add(new FlutterGenerator.Component(c.type, c.componentId, c.param1));
                }
            }
            ArrayList<Pair<String, String>> moreBlocks = data.i(javaName);
            if (moreBlocks != null) {
                for (Pair<String, String> mb : moreBlocks) {
                    FlutterGenerator.MoreBlock m = new FlutterGenerator.MoreBlock();
                    m.name = ReturnMoreblockManager.getMbName(mb.first);
                    m.spec = mb.second;
                    m.returnType = ReturnMoreblockManager.getMbTypeCode(mb.first);
                    m.blocksKey = mb.first + "_moreBlock";
                    s.moreBlocks.add(m);
                }
            }
        } catch (Exception ignored) {
            /* the design is still generated */
        }
    }

    private static void collectCustomViews(eC data, List<ViewBean> views, Map<String, List<ViewBean>> out) {
        for (ViewBean v : views) {
            String custom = v.customView;
            if (custom == null || custom.isEmpty() || "none".equalsIgnoreCase(custom) || out.containsKey(custom)) continue;
            ArrayList<ViewBean> customViews = data.d(custom + ".xml");
            if (customViews != null) {
                out.put(custom, customViews);
                collectCustomViews(data, customViews, out);
            }
        }
    }

    private static void collectFonts(kC resources, List<ViewBean> views, Map<String, String> out) {
        for (ViewBean v : views) {
            if (v.text == null) continue;
            String font = v.text.textFont;
            if (font == null || font.isEmpty() || "default_font".equals(font) || out.containsKey(font)) continue;
            String path = resources.d(font);
            if (path != null && new File(path).isFile()) out.put(font, font + extension(path, ".ttf"));
        }
    }

    /** {@code lib/main.dart} and {@code pubspec.yaml} of a project (for "Show source code"). */
    public static LinkedHashMap<String, String> generateSources(String scId) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (keepsSources(scId)) {
            File dir = projectDir(scId);
            for (String path : new String[]{"lib/main.dart", "pubspec.yaml"}) {
                File f = new File(dir, path);
                try {
                    out.put(f.getName(), f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "");
                } catch (IOException e) {
                    out.put(f.getName(), "// " + e.getMessage());
                }
            }
            return out;
        }
        FlutterGenerator generator = new FlutterGenerator(load(scId));
        out.put("main.dart", generator.mainDart());
        out.put("pubspec.yaml", generator.pubspec());
        return out;
    }

    /**
     * Writes the Flutter project to {@link #projectDir}: lib/main.dart, pubspec.yaml, the images and fonts,
     * and sketchware/configure_android.sh (adds the Android runner with {@code flutter create}).
     */
    public static File export(String scId) throws IOException {
        if (keepsSources(scId)) {
            /* imported Flutter project: only the build helper files, the sources are the user's */
            File dir = projectDir(scId);
            if (!new File(dir, "pubspec.yaml").isFile()) {
                throw new IOException("The imported Flutter project has no pubspec.yaml: " + dir);
            }
            HashMap<String, Object> meta = lC.b(scId);
            String pkg = meta == null ? "" : nonEmpty(meta.get("my_sc_pkg_name"), "");
            write(new File(dir, "sketchware/configure_android.sh"),
                    keepSourcesConfigureScript(pubspecName(new File(dir, "pubspec.yaml")), pkg));
            write(new File(dir, KEEP_ANDROID_MARKER), "The build uses the android/ folder of this project.\n");
            return dir;
        }
        FlutterGenerator.Project project = load(scId);
        FlutterGenerator generator = new FlutterGenerator(project);
        String mainDart = generator.mainDart();
        String pubspec = generator.pubspec();
        File dir = projectDir(scId);
        write(new File(dir, "lib/main.dart"), mainDart);
        write(new File(dir, "pubspec.yaml"), pubspec);
        write(new File(dir, "sketchware/configure_android.sh"), generator.configureAndroidScript());
        write(new File(dir, ".gitignore"), ".dart_tool/\n.packages\nbuild/\n.flutter-plugins\n.flutter-plugins-dependencies\n"
                + "android/\n.sketchware/\n");
        write(new File(dir, "README.md"), "# " + project.appName + "\n\nFlutter project generated by Sketchware Arena from the"
                + " design of the Sketchware project " + scId + ".\n\n"
                + "```\nbash sketchware/configure_android.sh   # adds the Android runner (flutter create)\n"
                + "flutter run\n```\n");

        kC resources = jC.d(scId);
        File images = new File(dir, "assets/images");
        deleteRecursively(images);
        if (!project.images.isEmpty()) {
            images.mkdirs();
            for (Map.Entry<String, String> e : project.images.entrySet()) {
                String path = resources.f(e.getKey());
                if (path != null && new File(path).isFile()) {
                    Files.copy(new File(path).toPath(), new File(images, e.getValue()).toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        File sounds = new File(dir, "assets/sounds");
        deleteRecursively(sounds);
        if (!generator.usedSounds().isEmpty()) {
            sounds.mkdirs();
            for (String sound : generator.usedSounds()) {
                String path = resources.i(sound);
                String file = project.sounds.get(sound);
                if (path != null && file != null && new File(path).isFile()) {
                    Files.copy(new File(path).toPath(), new File(sounds, file).toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        File fonts = new File(dir, "assets/fonts");
        deleteRecursively(fonts);
        if (!generator.usedFonts().isEmpty()) {
            fonts.mkdirs();
            for (String font : generator.usedFonts()) {
                String path = resources.d(font);
                String file = project.fonts.get(font);
                if (path != null && file != null && new File(path).isFile()) {
                    Files.copy(new File(path).toPath(), new File(fonts, file).toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        FlutterExtras.export(scId, project, generator, dir);
        return dir;
    }

    private static void write(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (file.isFile() && java.util.Arrays.equals(Files.readAllBytes(file.toPath()), bytes)) return;
        Files.write(file.toPath(), bytes);
    }

    private static void deleteRecursively(File file) {
        File[] kids = file.listFiles();
        if (kids != null) for (File kid : kids) deleteRecursively(kid);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static String extension(String name, String fallback) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot < name.lastIndexOf('/')) return fallback;
        String ext = name.substring(dot).toLowerCase(Locale.ROOT);
        return ext.length() > 6 ? fallback : ext;
    }

    private static String nonEmpty(Object value, String fallback) {
        if (value == null) return fallback;
        String s = value.toString();
        if (value instanceof Double d && d == Math.rint(d)) s = Long.toString(d.longValue());
        return s.trim().isEmpty() ? fallback : s;
    }
}
