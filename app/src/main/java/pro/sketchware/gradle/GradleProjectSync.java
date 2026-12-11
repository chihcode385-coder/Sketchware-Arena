package pro.sketchware.gradle;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import a.a.a.ProjectBuilder;
import a.a.a.yq;
import mod.hey.studios.project.ProjectSettings;

/**
 * "Gradle Android" build: keeps an Android Studio project in {@code mysc/<sc_id>-gradle} and builds it.
 * <ol>
 *     <li>First build: Sketchware's generated project + Gradle files are copied there once.</li>
 *     <li>Next builds: only what Sketchware changes reaches the Gradle project — files under
 *     {@code app/src/main} (code, res, assets, manifest) whose generated content changed since the
 *     last sync, and local libraries (as {@code app/libs/*.aar}, declared in {@code app/build.gradle}).
 *     Everything else the user edits in the Gradle project stays as is.</li>
 *     <li>The build compiles the Gradle project's {@code app/src/main} and the extra JAR / AAR files
 *     in {@code app/libs}, with Sketchware's on-device tools (aapt2, kotlinc, ecj, D8).</li>
 * </ol>
 * Gradle itself doesn't run on the device (like CodeAssist): plugins / custom build logic in the
 * build scripts are not executed, Maven dependencies must be added through Sketchware's libraries.
 */
public final class GradleProjectSync {

    private static final String STATE_FILE = ".sketchware/sync-state.properties";
    private static final Set<String> NOT_COPIED_ON_CONVERSION = new HashSet<>(Arrays.asList("bin", "gen", "build", ".gradle"));

    private final yq q;
    private final ProjectBuilder builder;
    private final File gradleDir;
    private final File myscDir;
    private final Properties state = new Properties();
    private int copied;

    private GradleProjectSync(yq q, ProjectBuilder builder) {
        this.q = q;
        this.builder = builder;
        gradleDir = GradleBuildMode.getGradleProjectDir(q.sc_id);
        myscDir = new File(q.projectMyscPath);
    }

    /**
     * Converts (first time) / syncs the Gradle project, then makes the build compile it.
     * Call after Sketchware generated the project's files and before resources get compiled.
     */
    public static void prepare(yq q, ProjectBuilder builder) throws IOException {
        new GradleProjectSync(q, builder).run();
    }

    /**
     * "Terminal Android" build: converts / syncs the Android Studio project in {@code mysc/<sc_id>-gradle}
     * only (real Gradle builds it inside the Ubuntu terminal). @return the Gradle project folder
     */
    public static File prepareForTerminal(yq q, ProjectBuilder builder) throws IOException {
        GradleProjectSync sync = new GradleProjectSync(q, builder);
        if (GradleBuildMode.isOriginalProject(q.sc_id)) {
            // the original Android Studio project of an import: built as it is, Sketchware's files aren't synced into it
            return sync.gradleDir;
        }
        q.generateGradleFiles();
        sync.loadState();
        if (!GradleBuildMode.isConverted(q.sc_id)) {
            sync.convert();
        } else {
            sync.syncMain();
            sync.syncLibraries();
            sync.syncModules();
        }
        sync.saveState();
        return sync.gradleDir;
    }

    private void run() throws IOException {
        long started = System.currentTimeMillis();
        if (GradleBuildMode.isOriginalProject(q.sc_id)) {
            GradleBuildLog.append("Original Android Studio project (kept from the import): building "
                    + gradleDir.getAbsolutePath() + " as it is, Sketchware's changes aren't synced into it");
            mirrorIntoBuildDirectory();
            addExtraLibraries();
            GradleBuildLog.append("Gradle project ready in " + (System.currentTimeMillis() - started) + " ms");
            return;
        }
        q.generateGradleFiles();
        loadState();
        if (!GradleBuildMode.isConverted(q.sc_id)) {
            GradleBuildLog.append("Converting the project to an Android Studio project: " + gradleDir.getAbsolutePath());
            convert();
            GradleBuildLog.append("Conversion done (" + copied + " files). Next builds use this folder.");
        } else {
            GradleBuildLog.append("Syncing Sketchware changes into " + gradleDir.getAbsolutePath());
            syncMain();
            syncLibraries();
            syncModules();
            GradleBuildLog.append("Sync done: " + copied + " file(s) updated from Sketchware");
        }
        saveState();

        mirrorIntoBuildDirectory();
        addExtraLibraries();
        GradleBuildLog.append("Gradle project ready in " + (System.currentTimeMillis() - started) + " ms");
    }

    // ------------------------------------------------------------------ conversion / sync

    private void convert() throws IOException {
        if (!gradleDir.exists() && !gradleDir.mkdirs()) throw new IOException("Can't create " + gradleDir);
        File[] children = myscDir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (NOT_COPIED_ON_CONVERSION.contains(child.getName())) continue;
                copyTracked(child, new File(gradleDir, child.getName()), child.getName());
            }
        }
        writeIfMissing(new File(gradleDir, ".gitignore"), "/build\n/app/build\n/.gradle\n/local.properties\n/.sketchware\n");
    }

    private void copyTracked(File source, File target, String relative) throws IOException {
        if (source.isDirectory()) {
            File[] children = source.listFiles();
            if (children == null) return;
            for (File child : children) {
                copyTracked(child, new File(target, child.getName()), relative + "/" + child.getName());
            }
        } else {
            copyFile(source, target);
            state.setProperty(relative, relative.startsWith("app/libs/") ? "size:" + source.length() : hash(source));
            copied++;
        }
    }

    /**
     * Copies files of {@code app/src/main} that Sketchware generated differently than at the last sync.
     */
    private void syncMain() throws IOException {
        syncTree(new File(myscDir, "app/src/main"), new File(gradleDir, "app/src/main"), "app/src/main");
    }

    private void syncTree(File source, File target, String relative) throws IOException {
        if (source.isDirectory()) {
            File[] children = source.listFiles();
            if (children == null) return;
            for (File child : children) {
                syncTree(child, new File(target, child.getName()), relative + "/" + child.getName());
            }
            return;
        }
        String generated = hash(source);
        String lastSynced = state.getProperty(relative);
        boolean changedBySketchware = !generated.equals(lastSynced);
        boolean neverSynced = lastSynced == null;
        if (changedBySketchware || (neverSynced && !target.exists())) {
            if (!target.exists() || !generated.equals(hash(target))) {
                copyFile(source, target);
                copied++;
                GradleBuildLog.append("  updated " + relative);
            }
            state.setProperty(relative, generated);
        }
    }

    /**
     * Local libraries from Sketchware: {@code app/libs/<name>.aar}, declared in {@code app/build.gradle}.
     */
    private void syncLibraries() throws IOException {
        File libs = new File(myscDir, "app/libs");
        File[] archives = libs.listFiles();
        if (archives == null) return;
        File buildGradle = new File(gradleDir, "app/build.gradle");
        String script = buildGradle.isFile() ? new String(Files.readAllBytes(buildGradle.toPath()), StandardCharsets.UTF_8) : null;
        StringBuilder newDependencies = new StringBuilder();
        for (File archive : archives) {
            if (!archive.isFile()) continue;
            String relative = "app/libs/" + archive.getName();
            /* AARs are re-zipped on every build (new timestamps), so compare by size */
            String generated = "size:" + archive.length();
            File target = new File(gradleDir, relative);
            if (!generated.equals(state.getProperty(relative)) || !target.exists()) {
                copyFile(archive, target);
                state.setProperty(relative, generated);
                copied++;
                GradleBuildLog.append("  library " + archive.getName());
            }
            String declaration = "files('libs/" + archive.getName() + "')";
            if (script != null && !script.contains(declaration) && !script.contains("fileTree(dir: 'libs', include: ['*.aar'")) {
                newDependencies.append("    implementation ").append(declaration).append('\n');
            }
        }
        if (script != null && newDependencies.length() > 0) {
            int dependencies = script.indexOf("dependencies {");
            if (dependencies >= 0) {
                int lineEnd = script.indexOf('\n', dependencies);
                if (lineEnd < 0) lineEnd = script.length() - 1;
                script = script.substring(0, lineEnd + 1) + newDependencies + script.substring(lineEnd + 1);
            } else {
                script = script + "\ndependencies {\n" + newDependencies + "}\n";
            }
            Files.write(buildGradle.toPath(), script.getBytes(StandardCharsets.UTF_8));
            GradleBuildLog.append("  declared new libraries in app/build.gradle");
        }
    }

    /**
     * Android modules (Design drawer → Android modules): files changed in Sketchware since the last sync reach the
     * Gradle project's module folders; the modules are declared in settings.gradle / app/build.gradle.
     */
    private void syncModules() throws IOException {
        List<pro.sketchware.modules.AndroidModules.Module> modules = new ArrayList<>();
        for (pro.sketchware.modules.AndroidModules.Module m : pro.sketchware.modules.AndroidModules.list(
                pro.sketchware.modules.ModuleBuildMerger.modulesDir(q.sc_id))) {
            if (!m.enabled || !m.isBuildable()) continue;
            File generated = new File(myscDir, m.gradleDir());
            if (!generated.isDirectory()) continue;
            syncTree(generated, new File(gradleDir, m.gradleDir()), m.gradleDir());
            modules.add(m);
        }
        if (!modules.isEmpty()) {
            pro.sketchware.modules.AndroidModules.patchGradleScripts(gradleDir, modules);
        }
    }

    // ------------------------------------------------------------------ building the Gradle project

    /**
     * The build tools read {@code mysc/<sc_id>/app/src/main}: replace it with the Gradle project's
     * sources so build outputs (view binding, R.java, ...) never land in the Gradle project.
     */
    private void mirrorIntoBuildDirectory() throws IOException {
        String module = GradleBuildMode.appModule(gradleDir);
        File gradleMain = new File(gradleDir, module + "/src/main");
        if (!gradleMain.isDirectory()) throw new IOException("No " + module + "/src/main in " + gradleDir);
        File buildMain = new File(myscDir, "app/src/main");
        deleteRecursively(buildMain);
        copyRecursively(gradleMain, buildMain);
        File kotlinDir = new File(gradleMain, "kotlin");
        if (kotlinDir.isDirectory()) {
            copyRecursively(kotlinDir, new File(q.javaFilesPath));
        }
        GradleBuildLog.append("Compiling sources of " + gradleMain.getAbsolutePath());
    }

    /**
     * JARs / AARs the user put in the Gradle project's {@code app/libs} (local libraries from
     * Sketchware are built by the usual pipeline): classpath + DEX.
     */
    private void addExtraLibraries() throws IOException {
        Set<String> sketchwareLibraries = new HashSet<>();
        String[] generated = new File(myscDir, "app/libs").list();
        if (generated != null) sketchwareLibraries.addAll(Arrays.asList(generated));

        File[] files = new File(gradleDir, GradleBuildMode.appModule(gradleDir) + "/libs").listFiles();
        if (files == null) return;
        List<File> jars = new ArrayList<>();
        File cache = new File(gradleDir, "build/sketchware");
        for (File file : files) {
            if (!file.isFile() || sketchwareLibraries.contains(file.getName())) continue;
            String name = file.getName();
            if (name.endsWith(".jar")) {
                jars.add(file);
            } else if (name.endsWith(".aar")) {
                File classesJar = new File(cache, "aar/" + name + "-" + file.lastModified() + "/classes.jar");
                if (!classesJar.isFile()) extractEntry(file, "classes.jar", classesJar);
                if (classesJar.isFile()) {
                    jars.add(classesJar);
                    GradleBuildLog.append("  " + name + ": only its classes are used, resources of AARs in app/libs aren't merged");
                }
            }
        }
        if (jars.isEmpty()) return;

        for (File jar : jars) builder.extraClasspathJars.add(jar.getAbsolutePath());
        for (File jar : jars) {
            File dexDir = new File(cache, "libs-dex/" + jar.getName() + "-" + jar.length() + "-" + jar.lastModified());
            File dex = new File(dexDir, "classes.dex");
            if (!dex.isFile()) {
                GradleBuildLog.append("  dexing " + jar.getName());
                dexJar(jar, dexDir);
            }
            File[] dexFiles = dexDir.listFiles((dir, n) -> n.endsWith(".dex"));
            if (dexFiles != null) builder.extraDexFiles.addAll(Arrays.asList(dexFiles));
        }
        GradleBuildLog.append("Added " + jars.size() + " library file(s) from app/libs");
    }

    private void dexJar(File jar, File outputDir) throws IOException {
        if (!outputDir.exists() && !outputDir.mkdirs()) throw new IOException("Can't create " + outputDir);
        int minApi;
        try {
            minApi = Integer.parseInt(builder.settings.getValue(ProjectSettings.SETTING_MINIMUM_SDK_VERSION, "21"));
        } catch (NumberFormatException e) {
            minApi = 21;
        }
        List<Path> libraries = new LinkedList<>();
        for (String entry : builder.getClasspath().split(":")) {
            if (!entry.isEmpty() && !entry.equals(jar.getAbsolutePath()) && new File(entry).exists()) {
                libraries.add(Paths.get(entry));
            }
        }
        try {
            D8.run(D8Command.builder()
                    .setMode(CompilationMode.RELEASE)
                    .setIntermediate(true)
                    .setMinApiLevel(minApi)
                    .addLibraryFiles(libraries)
                    .addProgramFiles(jar.toPath())
                    .setOutput(outputDir.toPath(), OutputMode.DexIndexed)
                    .build());
        } catch (Exception e) {
            deleteRecursively(outputDir);
            throw new IOException("D8 failed for " + jar.getName() + ": " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ state / files

    private void loadState() {
        File file = new File(gradleDir, STATE_FILE);
        if (!file.isFile()) return;
        try (InputStream in = new FileInputStream(file)) {
            state.load(in);
        } catch (IOException ignored) {
        }
    }

    private void saveState() throws IOException {
        File file = new File(gradleDir, STATE_FILE);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return;
        try (OutputStream out = new FileOutputStream(file)) {
            state.store(out, "Sketchware -> Gradle project sync state (hash of the last generated version of each file)");
        }
    }

    private static void writeIfMissing(File file, String content) throws IOException {
        if (file.exists()) return;
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (InputStream in = new FileInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : digest.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return file.length() + "-" + file.lastModified();
        }
    }

    private static void copyFile(File source, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
    }

    private static void copyRecursively(File source, File target) throws IOException {
        if (source.isDirectory()) {
            if (!target.exists() && !target.mkdirs()) throw new IOException("Can't create " + target);
            File[] children = source.listFiles();
            if (children == null) return;
            for (File child : children) copyRecursively(child, new File(target, child.getName()));
        } else if (source.isFile()) {
            copyFile(source, target);
        }
    }

    private static void deleteRecursively(File file) {
        if (!file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void extractEntry(File zip, String entryName, File output) throws IOException {
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.getName().equals(entryName)) {
                    File parent = output.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) return;
                    try (OutputStream out = new FileOutputStream(output)) {
                        byte[] buffer = new byte[64 * 1024];
                        int read;
                        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                    }
                    return;
                }
            }
        }
    }
}
