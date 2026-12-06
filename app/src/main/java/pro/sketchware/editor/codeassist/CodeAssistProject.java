package pro.sketchware.editor.codeassist;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import a.a.a.wq;
import mod.hey.studios.build.BuildSettings;
import mod.jbk.build.BuiltInLibraries;
import pro.sketchware.gradle.GradleBuildMode;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.FileUtil;

/**
 * What the completion engines know about a Sketchware project: its classpath (android.jar, built-in
 * and local libraries, the project's classpath JARs) and its source roots (custom Java/Kotlin files,
 * the last generated sources and R.java).
 */
public final class CodeAssistProject {

    private static final HashMap<String, CodeAssistProject> CACHE = new HashMap<>();

    public final String scId;
    public final List<File> sourceRoots;
    public final List<File> jars;
    public final List<File> resDirectories;
    private volatile ClasspathIndex index;

    private CodeAssistProject(String scId, File editedFile) {
        this.scId = scId;
        sourceRoots = new ArrayList<>();
        jars = new ArrayList<>();
        resDirectories = new ArrayList<>();
        Set<File> roots = new LinkedHashSet<>();
        Set<File> res = new LinkedHashSet<>();
        String root = SketchwarePaths.getRootPath();
        if (scId != null && !scId.isEmpty()) {
            roots.add(new File(root, "data/" + scId + "/files/java"));
            String mysc = wq.d(scId);
            roots.add(new File(mysc, "app/src/main/java"));
            roots.add(new File(mysc, "app/src/main/kotlin"));
            roots.add(new File(mysc, "gen"));
            File gradle = GradleBuildMode.getGradleProjectDir(scId);
            if (gradle.isDirectory()) {
                roots.add(new File(gradle, "app/src/main/java"));
                roots.add(new File(gradle, "app/src/main/kotlin"));
                res.add(new File(gradle, "app/src/main/res"));
            }
            res.add(new File(root, "data/" + scId + "/files/resource"));
            res.add(new File(mysc, "app/src/main/res"));
        }
        if (editedFile != null) {
            File parent = editedFile.getParentFile();
            if (parent != null) roots.add(parent);
        }
        for (File r : roots) if (r.isDirectory()) sourceRoots.add(r);
        for (File r : res) if (r.isDirectory()) resDirectories.add(r);

        File androidJar = new File(BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH, "android.jar");
        if (scId != null && !scId.isEmpty()) {
            try {
                String custom = new BuildSettings(scId).getValue(BuildSettings.SETTING_ANDROID_JAR_PATH, "");
                if (!custom.isEmpty() && new File(custom).isFile()) androidJar = new File(custom);
            } catch (Throwable ignored) {
            }
        }
        jars.add(androidJar);
        File[] builtIn = BuiltInLibraries.EXTRACTED_BUILT_IN_LIBRARIES_PATH.listFiles();
        if (builtIn != null) {
            java.util.Arrays.sort(builtIn);
            for (File library : builtIn) {
                File classes = new File(library, "classes.jar");
                if (classes.isFile()) jars.add(classes);
            }
        }
        if (scId != null && !scId.isEmpty()) {
            try {
                for (HashMap<String, Object> library : new mod.agus.jcoderz.editor.manage.library.locallibrary.ManageLocalLibrary(scId).list) {
                    Object jarPath = library.get("jarPath");
                    if (jarPath instanceof String path && new File(path).isFile()) jars.add(new File(path));
                }
            } catch (Throwable ignored) {
            }
            for (String jar : FileUtil.listFiles(root + "/data/" + scId + "/files/classpath/", "jar")) {
                jars.add(new File(jar));
            }
            File gradleLibs = new File(GradleBuildMode.getGradleProjectDir(scId), "app/libs");
            File[] files = gradleLibs.listFiles((dir, name) -> name.endsWith(".jar"));
            if (files != null) java.util.Collections.addAll(jars, files);
        }
    }

    private CodeAssistProject(List<File> jars, List<File> sourceRoots, List<File> resDirectories) {
        scId = null;
        this.jars = new ArrayList<>(jars);
        this.sourceRoots = new ArrayList<>(sourceRoots);
        this.resDirectories = new ArrayList<>(resDirectories);
    }

    /** A project over explicit paths (tools / tests). */
    public static CodeAssistProject of(List<File> jars, List<File> sourceRoots, List<File> resDirectories) {
        return new CodeAssistProject(jars, sourceRoots, resDirectories);
    }

    private static final java.util.regex.Pattern PROJECT_IN_PATH =
            java.util.regex.Pattern.compile("/(?:data|mysc|bak)/(\\d{3,})(?:-gradle)?(?:/|$)");

    /** Project id from a path inside .sketchware (data/&lt;id&gt;/..., mysc/&lt;id&gt;/...), or null. */
    public static String projectIdOf(File file) {
        if (file == null) return null;
        java.util.regex.Matcher matcher = PROJECT_IN_PATH.matcher(file.getAbsolutePath());
        return matcher.find() ? matcher.group(1) : null;
    }

    public static synchronized CodeAssistProject get(String scId, File editedFile) {
        if (scId == null || scId.isEmpty()) scId = projectIdOf(editedFile);
        String key = scId + "|" + (editedFile == null || editedFile.getParentFile() == null ? "" : editedFile.getParent());
        CodeAssistProject project = CACHE.get(key);
        if (project == null) {
            if (CACHE.size() > 8) CACHE.clear();
            project = new CodeAssistProject(scId, editedFile);
            CACHE.put(key, project);
        }
        return project;
    }

    /** Classpath index, built on first use (call from a worker thread). */
    public ClasspathIndex index() {
        ClasspathIndex current = index;
        if (current == null) {
            synchronized (this) {
                current = index;
                if (current == null) {
                    if (!jars.isEmpty() && !jars.get(0).isFile() && jars.get(0).getPath().startsWith(BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH.getPath())) {
                        try {
                            // android.jar is extracted by the first build, do it now for completion
                            BuiltInLibraries.extractCompileAssets();
                        } catch (Throwable ignored) {
                        }
                    }
                    current = ClasspathIndex.get(jars);
                    index = current;
                }
            }
        }
        return current;
    }
}
