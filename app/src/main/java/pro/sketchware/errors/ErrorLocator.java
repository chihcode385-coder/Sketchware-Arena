package pro.sketchware.errors;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.ProjectFileBean;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.jC;
import a.a.a.wq;
import pro.sketchware.R;
import pro.sketchware.crash.CrashBlockResolver;
import pro.sketchware.gradle.GradleBuildMode;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Finds where a {@link BuildErrorParser.BuildError} comes from inside the Sketchware project: a block
 * (through the block line map of the build), a More Block, an Activity's generated code, a layout, the
 * manifest, a file of the Java / Resource manager, a file of the Gradle project...
 */
public final class ErrorLocator {

    public enum Kind {
        /** A block inside an event or More Block (opens the logic editor with the block highlighted). */
        BLOCK,
        /** Inside a More Block / event, but not on a block line (opens the event). */
        EVENT,
        /** Generated code of an Activity that isn't part of a block (opens the source viewer). */
        ACTIVITY_SOURCE,
        /** Sketchware layout (opens the Design tab). */
        LAYOUT,
        MANIFEST,
        /** File of the Java / Resource / Assets manager (opens the code editor). */
        CUSTOM_FILE,
        /** File of the Android Studio project mysc/<sc_id>-gradle (opens the code editor). */
        GRADLE_FILE,
        /** Other generated file (opens the source viewer). */
        SOURCE,
        /** No file: Gradle summary, R8/D8, tool crash... */
        GENERAL
    }

    public static final class Location {
        public Kind kind = Kind.GENERAL;
        /** Tree level 1: file / screen. */
        public String groupKey = "general";
        public String groupTitle = "Build";
        public String groupSubtitle = "";
        public int groupIcon = R.drawable.ic_mtrl_warning;
        public int groupOrder = 9;
        /** Tree level 2 (Activities only): event / More Block, or null. */
        public String eventKey;
        public String eventTitle;
        /** Logic editor target. */
        public String javaName;
        public String target;
        public String event;
        public String blockId;
        public String blockText;
        public String xmlName;
        /** File to open in the code editor / generated file name for the source viewer. */
        @Nullable
        public File file;
        public String sourceName;
        public int line;
        /** The generated line of code at {@link #line}, if known. */
        @Nullable
        public String codeLine;

        public boolean canOpen() {
            return kind != Kind.GENERAL;
        }
    }

    private static final Pattern METHOD = Pattern.compile(
            "^(\\s*)(?:@\\w+\\s+)*(?:(?:public|private|protected|static|final|synchronized|abstract)\\s+)*[\\w<>\\[\\], ?.]+\\s+(\\w+)\\s*\\([^;{]*\\)\\s*(?:throws [\\w., ]+)?\\s*\\{?\\s*$");

    private final String scId;
    private final List<ProjectFileBean> activities = new ArrayList<>();
    private final List<ProjectFileBean> layouts = new ArrayList<>();
    private final File generatedJavaDir;
    private final File gradleDir;
    private final File customDir;

    public ErrorLocator(String scId) {
        this.scId = scId;
        try {
            ArrayList<ProjectFileBean> a = jC.b(scId).b();
            if (a != null) activities.addAll(a);
            ArrayList<ProjectFileBean> c = jC.b(scId).c();
            layouts.addAll(activities);
            if (c != null) layouts.addAll(c);
        } catch (Throwable ignored) {
            // project not loaded: blocks can still be found through the block map
        }
        generatedJavaDir = new File(wq.d(scId), "app/src/main/java");
        gradleDir = GradleBuildMode.getGradleProjectDir(scId);
        customDir = new File(SketchwarePaths.getRoot(), "data/" + scId + "/files");
    }

    public Location locate(BuildErrorParser.BuildError e) {
        Location loc = new Location();
        loc.line = e.line;
        if (!e.hasFile()) {
            return loc;
        }
        String name = e.fileName;
        String lower = name.toLowerCase(Locale.ROOT);
        loc.sourceName = name;

        if (lower.endsWith(".java") || lower.endsWith(".kt")) {
            locateCode(e, loc);
        } else if (lower.equals("androidmanifest.xml")) {
            File custom = customFile(e.path);
            setGroup(loc, "manifest", "AndroidManifest.xml", "Manifest · tap to open the AndroidManifest manager", R.drawable.ic_mtrl_deployed_code, 3);
            loc.kind = Kind.MANIFEST;
            if (custom != null) loc.file = custom;
        } else if (lower.endsWith(".xml") || lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpg") || lower.endsWith(".json")) {
            locateResource(e, loc);
        } else if (lower.endsWith(".gradle") || lower.endsWith(".kts") || lower.endsWith(".pro") || lower.endsWith(".properties") || lower.endsWith(".toml")) {
            File f = findBySuffix(gradleDir, e.path);
            setGroup(loc, "file:" + name, name, "Gradle project", R.drawable.ic_mtrl_folder_code, 6);
            if (f != null) {
                loc.kind = Kind.GRADLE_FILE;
                loc.file = f;
                loc.groupSubtitle = relative(gradleDir, f) + " · Gradle project";
            }
        } else {
            setGroup(loc, "file:" + name, name, e.path, R.drawable.ic_mtrl_file_present, 8);
        }
        return loc;
    }

    private void locateCode(BuildErrorParser.BuildError e, Location loc) {
        String name = e.fileName;
        String className = name.replaceAll("\\.(java|kt)$", "");
        ProjectFileBean activity = activityByJava(className + ".java");

        CrashBlockResolver.Location block = (name.endsWith(".java") || name.endsWith(".kt")) && e.line > 0
                ? CrashBlockResolver.resolve(scId, name, e.line) : null;
        File generated = findFile(generatedJavaDir, name, e.path);
        if (generated == null) generated = findBySuffix(gradleDir, e.path);
        if (generated != null) loc.codeLine = readLine(generated, e.line);

        if (block != null) {
            loc.kind = Kind.BLOCK;
            loc.javaName = block.javaName;
            loc.target = block.target;
            loc.event = block.event;
            loc.blockId = block.blockId;
            loc.blockText = block.blockText;
            setActivityGroup(loc, className, name);
            setEvent(loc, block.target, block.event);
            return;
        }

        File custom = customFile(e.path);
        if (custom == null && activity == null) custom = findFile(customDir, name, e.path);
        if (custom != null) {
            loc.kind = Kind.CUSTOM_FILE;
            loc.file = custom;
            loc.codeLine = readLine(custom, e.line);
            setGroup(loc, "custom:" + custom.getAbsolutePath(), name, relative(customDir, custom) + " · " + managerName(custom),
                    R.drawable.ic_mtrl_java, 4);
            return;
        }

        if (activity != null) {
            loc.javaName = activity.getJavaName();
            setActivityGroup(loc, className, name);
            String method = generated != null ? enclosingMethod(generated, e.line) : null;
            if (method != null && method.startsWith("_") && method.length() > 1 && hasMoreBlock(loc.javaName, method.substring(1))) {
                loc.kind = Kind.EVENT;
                loc.target = method.substring(1);
                loc.event = "moreBlock";
                setEvent(loc, loc.target, loc.event);
            } else if ("initializeLogic".equals(method)) {
                loc.kind = Kind.EVENT;
                loc.target = "onCreate";
                loc.event = "initializeLogic";
                setEvent(loc, loc.target, loc.event);
            } else {
                loc.kind = Kind.ACTIVITY_SOURCE;
                loc.eventKey = "code:" + (method == null ? "" : method);
                loc.eventTitle = method == null ? "Generated code (not a block)" : "Generated code in " + method + "()";
            }
            return;
        }

        File gradleFile = findBySuffix(gradleDir, e.path);
        if (gradleFile != null && !isGenerated(name)) {
            loc.kind = Kind.GRADLE_FILE;
            loc.file = gradleFile;
            loc.codeLine = readLine(gradleFile, e.line);
            setGroup(loc, "file:" + gradleFile.getAbsolutePath(), name, relative(gradleDir, gradleFile) + " · Gradle project", R.drawable.ic_mtrl_folder_code, 6);
            return;
        }

        loc.kind = Kind.SOURCE;
        setGroup(loc, "src:" + name, name, "Generated by Sketchware · tap to view the source", R.drawable.ic_mtrl_frame_source, 7);
    }

    private void locateResource(BuildErrorParser.BuildError e, Location loc) {
        String name = e.fileName;
        String rel = resRelative(e.path);
        File custom = customFile(e.path);
        if (custom == null && rel != null) {
            File f = new File(customDir, "resource/" + rel);
            if (f.isFile()) custom = f;
        }
        if (custom != null) {
            loc.kind = Kind.CUSTOM_FILE;
            loc.file = custom;
            loc.codeLine = readLine(custom, e.line);
            setGroup(loc, "custom:" + custom.getAbsolutePath(), name, relative(customDir, custom) + " · " + managerName(custom),
                    R.drawable.ic_mtrl_folder_code, 4);
            return;
        }
        if (rel != null && rel.startsWith("layout") && layoutByXml(name) != null) {
            loc.kind = Kind.LAYOUT;
            loc.xmlName = name;
            setGroup(loc, "layout:" + name, name, "Layout · tap to open it in the Design tab", R.drawable.ic_mtrl_devices, 2);
            return;
        }
        File gradleFile = findBySuffix(gradleDir, e.path);
        if (gradleFile != null && (GradleBuildMode.isGitHub(scId) || GradleBuildMode.isGradle(scId) || GradleBuildMode.isTerminal(scId))) {
            loc.kind = Kind.GRADLE_FILE;
            loc.file = gradleFile;
            loc.codeLine = readLine(gradleFile, e.line);
            setGroup(loc, "file:" + gradleFile.getAbsolutePath(), name, relative(gradleDir, gradleFile) + " · Gradle project", R.drawable.ic_mtrl_folder_code, 6);
            return;
        }
        loc.kind = Kind.SOURCE;
        setGroup(loc, "src:" + (rel == null ? name : rel), name, (rel == null ? "" : "res/" + rel + " · ") + "Generated by Sketchware",
                R.drawable.ic_mtrl_frame_source, 7);
    }

    // ------------------------------------------------------------------ groups

    private void setActivityGroup(Location loc, String className, String fileName) {
        boolean isActivity = activityByJava(className + ".java") != null;
        setGroup(loc, "activity:" + className, className, fileName + (isActivity ? " · Activity" : ""), R.drawable.ic_mtrl_java, 1);
    }

    private static void setEvent(Location loc, String target, String event) {
        loc.eventKey = "event:" + target + ":" + event;
        if ("moreBlock".equals(event)) {
            loc.eventTitle = "More Block: " + target;
        } else {
            String d = CrashBlockResolver.describeEvent(target, event);
            if (d.startsWith("the ")) d = d.substring(4);
            loc.eventTitle = Character.toUpperCase(d.charAt(0)) + d.substring(1);
        }
    }

    private static void setGroup(Location loc, String key, String title, String subtitle, int icon, int order) {
        loc.groupKey = key;
        loc.groupTitle = title;
        loc.groupSubtitle = subtitle == null ? "" : subtitle;
        loc.groupIcon = icon;
        loc.groupOrder = order;
    }

    // ------------------------------------------------------------------ project lookups

    @Nullable
    private ProjectFileBean activityByJava(String javaName) {
        for (ProjectFileBean b : activities) if (javaName.equals(b.getJavaName())) return b;
        return null;
    }

    @Nullable
    private ProjectFileBean layoutByXml(String xmlName) {
        for (ProjectFileBean b : layouts) if (xmlName.equals(b.getXmlName())) return b;
        return null;
    }

    private boolean hasMoreBlock(String javaName, String name) {
        try {
            var moreBlocks = jC.a(scId).i(javaName);
            if (moreBlocks == null) return false;
            for (var pair : moreBlocks) if (name.equals(pair.first)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isGenerated(String name) {
        return name.equals("SketchwareUtil.java") || name.equals("FileUtil.java") || name.equals("RequestNetwork.java")
                || name.equals("RequestNetworkController.java") || name.equals("DebugActivity.java") || name.equals("SketchApplication.java");
    }

    // ------------------------------------------------------------------ files

    /** The file itself when the log path points into the project's Java / Resource / Assets managers. */
    @Nullable
    private File customFile(@Nullable String path) {
        if (path == null) return null;
        File f = new File(path);
        if (f.isFile() && f.getAbsolutePath().startsWith(customDir.getAbsolutePath() + File.separator)) return f;
        String marker = "/data/" + scId + "/files/";
        int i = path.indexOf(marker);
        if (i >= 0) {
            File g = new File(customDir, path.substring(i + marker.length()));
            if (g.isFile()) return g;
        }
        return null;
    }

    /** "layout/main.xml" for any path containing /res/. */
    @Nullable
    private static String resRelative(@Nullable String path) {
        if (path == null) return null;
        int i = path.lastIndexOf("/res/");
        return i >= 0 ? path.substring(i + 5) : null;
    }

    /** Looks for {@code name} below {@code dir}, preferring the one whose path matches the end of {@code path}. */
    @Nullable
    static File findFile(File dir, String name, @Nullable String path) {
        if (path != null) {
            File direct = new File(path);
            if (direct.isFile() && direct.getAbsolutePath().startsWith(dir.getAbsolutePath())) return direct;
            File bySuffix = findBySuffix(dir, path);
            if (bySuffix != null) return bySuffix;
        }
        return search(dir, name, 0);
    }

    @Nullable
    private static File search(File dir, String name, int depth) {
        if (depth > 12) return null;
        File[] children = dir.listFiles();
        if (children == null) return null;
        for (File c : children) if (c.isFile() && c.getName().equals(name)) return c;
        for (File c : children) {
            if (c.isDirectory() && !c.getName().equals("build") && !c.getName().startsWith(".")) {
                File f = search(c, name, depth + 1);
                if (f != null) return f;
            }
        }
        return null;
    }

    /** {@code dir/<longest tail of path>} that exists, e.g. a GitHub runner path mapped to the local Gradle project. */
    @Nullable
    static File findBySuffix(File dir, @Nullable String path) {
        if (path == null || !dir.isDirectory()) return null;
        String p = path.replace('\\', '/');
        int from = 0;
        while (true) {
            int slash = p.indexOf('/', from);
            if (slash < 0) break;
            String tail = p.substring(slash + 1);
            if (!tail.isEmpty()) {
                File f = new File(dir, tail);
                if (f.isFile()) return f;
            }
            from = slash + 1;
        }
        return null;
    }

    private static String relative(File dir, File f) {
        String d = dir.getAbsolutePath();
        String p = f.getAbsolutePath();
        return p.startsWith(d + File.separator) ? p.substring(d.length() + 1) : f.getName();
    }

    private String managerName(File f) {
        String rel = relative(customDir, f);
        if (rel.startsWith("java")) return "Java manager";
        if (rel.startsWith("resource")) return "Resource manager";
        if (rel.startsWith("assets")) return "Assets manager";
        return "Project files";
    }

    @Nullable
    static String readLine(File f, int line) {
        if (line <= 0 || f == null || !f.isFile() || f.length() > 4 * 1024 * 1024) return null;
        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            return line <= lines.size() ? lines.get(line - 1).trim() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Name of the method around {@code line} of a generated Java file. */
    @Nullable
    static String enclosingMethod(File f, int line) {
        if (line <= 0 || !f.isFile()) return null;
        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            int depth = 0;
            for (int i = Math.min(line, lines.size()) - 1; i >= 0; i--) {
                String l = lines.get(i);
                for (int k = l.length() - 1; k >= 0; k--) {
                    char c = l.charAt(k);
                    if (c == '}') depth++;
                    else if (c == '{') depth--;
                }
                if (depth < 0) {
                    Matcher m = METHOD.matcher(l.replaceAll("\\{\\s*$", "{"));
                    if (m.matches()) {
                        String name = m.group(2);
                        if (!name.equals("if") && !name.equals("for") && !name.equals("while") && !name.equals("switch")
                                && !name.equals("catch") && !name.equals("synchronized")) {
                            if (m.group(1).length() <= 4) return name;
                        }
                    }
                    depth = 0;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
