package pro.sketchware.modules;

import android.util.Log;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import a.a.a.ProjectBuilder;
import mod.hey.studios.project.ProjectSettings;
import pro.sketchware.gradle.GradleBuildMode;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Sketchware's own build of the project's Android modules ({@link AndroidModules}): the enabled Android / Java /
 * Kotlin library modules are merged into the app like local libraries.
 * <ul>
 *     <li>sources ({@code src/main/java}, {@code src/main/kotlin}) are compiled with the app's code;</li>
 *     <li>resources are compiled by AAPT2 and linked with an R class for the module's namespace;</li>
 *     <li>assets, {@code libs/*.jar} and manifest entries (permissions, components, ...) are added;</li>
 *     <li>a {@code BuildConfig} is generated for the module namespace when the module has none.</li>
 * </ul>
 * Gradle plugins of the modules (kapt, ksp, Hilt, Compose, ...) are not executed: Gradle builds (Terminal,
 * GitHub Actions) build the modules natively.
 */
public final class ModuleBuildMerger {

    private static final String TAG = "ModuleBuildMerger";

    private ModuleBuildMerger() {
    }

    /** {@code data/<sc_id>/files/modules} */
    public static File modulesDir(String scId) {
        return new File(SketchwarePaths.getRootPath() + File.separator + "data" + File.separator + scId
                + File.separator + "files" + File.separator + "modules");
    }

    public static boolean hasModules(String scId) {
        return !AndroidModules.list(modulesDir(scId)).isEmpty();
    }

    /**
     * Enabled, buildable modules of the project. "Gradle Android" builds compile the copies in the Gradle project
     * (the user may have edited them there).
     */
    public static List<AndroidModules.Module> buildModules(String scId) {
        List<AndroidModules.Module> out = new ArrayList<>();
        File gradleRoot = null;
        try {
            if (GradleBuildMode.isGradle(scId) && GradleBuildMode.isConverted(scId)) {
                gradleRoot = GradleBuildMode.getGradleProjectDir(scId);
            }
        } catch (Throwable ignored) {
        }
        for (AndroidModules.Module m : AndroidModules.list(modulesDir(scId))) {
            if (!m.enabled || !m.isBuildable()) continue;
            if (gradleRoot != null) {
                File copy = new File(gradleRoot, m.gradleDir());
                if (new File(copy, "src/main").isDirectory()) m.dir = copy;
            }
            out.add(m);
        }
        return out;
    }

    // ------------------------------------------------------------------ sources

    public static List<File> sourceDirs(List<AndroidModules.Module> modules) {
        List<File> out = new ArrayList<>();
        for (AndroidModules.Module m : modules) {
            for (String sub : new String[]{"src/main/java", "src/main/kotlin"}) {
                File dir = new File(m.dir, sub);
                if (dir.isDirectory()) out.add(dir);
            }
        }
        return out;
    }

    /** Source folders of the project's modules (for kotlinc, which doesn't get a ProjectBuilder). */
    public static List<File> sourceDirs(String scId) {
        return sourceDirs(buildModules(scId));
    }

    public static List<File> resDirs(List<AndroidModules.Module> modules) {
        List<File> out = new ArrayList<>();
        for (AndroidModules.Module m : modules) {
            File dir = new File(m.dir, "src/main/res");
            if (m.isAndroid() && dir.isDirectory() && hasFiles(dir)) out.add(dir);
        }
        return out;
    }

    public static List<File> assetDirs(List<AndroidModules.Module> modules) {
        List<File> out = new ArrayList<>();
        for (AndroidModules.Module m : modules) {
            File dir = new File(m.dir, "src/main/assets");
            if (dir.isDirectory() && hasFiles(dir)) out.add(dir);
        }
        return out;
    }

    public static List<File> jars(List<AndroidModules.Module> modules) {
        List<File> out = new ArrayList<>();
        for (AndroidModules.Module m : modules) {
            File[] files = new File(m.dir, "libs").listFiles((d, n) -> n.endsWith(".jar"));
            if (files == null) continue;
            Arrays.sort(files, Comparator.comparing(File::getName));
            out.addAll(Arrays.asList(files));
        }
        return out;
    }

    /** Namespaces of the Android modules with resources, each followed by ':' (AAPT2 --extra-packages). */
    public static String extraPackages(List<AndroidModules.Module> modules, String appPackage) {
        Set<String> packages = new LinkedHashSet<>();
        for (AndroidModules.Module m : modules) {
            if (!m.isAndroid()) continue;
            String ns = m.namespace();
            if (!ns.isEmpty() && !ns.equals(appPackage)) packages.add(ns);
        }
        StringBuilder sb = new StringBuilder();
        for (String p : packages) sb.append(p).append(':');
        return sb.toString();
    }

    // ------------------------------------------------------------------ manifest / BuildConfig

    /** Adds the modules' manifest entries to the generated app manifest (before AAPT2 links it). */
    public static void mergeManifests(ProjectBuilder builder, List<AndroidModules.Module> modules) {
        if (modules.isEmpty()) return;
        File appManifest = new File(builder.yq.androidManifestPath);
        if (!appManifest.isFile()) return;
        try {
            String merged = AndroidModules.read(appManifest);
            String original = merged;
            for (AndroidModules.Module m : modules) {
                File manifest = m.manifest();
                if (!m.isAndroid() || !manifest.isFile()) continue;
                try {
                    merged = AndroidModules.mergeManifest(merged, AndroidModules.read(manifest), m.namespace(),
                            builder.yq.packageName);
                } catch (Exception e) {
                    Log.w(TAG, "Couldn't merge the manifest of module " + m.name, e);
                }
            }
            if (!merged.equals(original)) AndroidModules.write(appManifest, merged);
        } catch (IOException e) {
            Log.w(TAG, "Couldn't merge module manifests", e);
        }
    }

    /**
     * Sketchware Arena: the manifests of the enabled local libraries (activities, services, receivers, providers,
     * permissions, meta-data, queries) are merged into the app's manifest like Gradle's manifest merger does; entries
     * the app already declares stay as they are.
     */
    public static void mergeLocalLibraryManifests(ProjectBuilder builder) {
        if (builder.mll == null) return;
        File appManifest = new File(builder.yq.androidManifestPath);
        if (!appManifest.isFile()) return;
        List<String[]> manifests;
        try {
            manifests = builder.mll.getManifests();
        } catch (Throwable t) {
            return;
        }
        if (manifests.isEmpty()) return;
        try {
            String merged = AndroidModules.read(appManifest);
            String original = merged;
            for (String[] m : manifests) {
                try {
                    merged = AndroidModules.mergeManifest(merged, AndroidModules.read(new File(m[0])), m[1],
                            builder.yq.packageName);
                } catch (Exception e) {
                    Log.w(TAG, "Couldn't merge the manifest of local library " + m[0], e);
                }
            }
            if (!merged.equals(original)) AndroidModules.write(appManifest, merged);
        } catch (IOException e) {
            Log.w(TAG, "Couldn't merge local library manifests", e);
        }
    }

    /** BuildConfig classes of the modules' namespaces (Gradle generates them, AAPT2 doesn't). */
    public static void writeBuildConfigs(ProjectBuilder builder, List<AndroidModules.Module> modules) {
        boolean debug = builder.yq.N == null || builder.yq.N.isDebugBuild;
        String versionCode = builder.yq.versionCode == null || builder.yq.versionCode.isEmpty() ? "1" : builder.yq.versionCode;
        String versionName = builder.yq.versionName == null ? "1.0" : builder.yq.versionName;
        Set<String> done = new LinkedHashSet<>();
        for (AndroidModules.Module m : modules) {
            if (!m.isAndroid()) continue;
            String ns = m.namespace();
            if (ns.isEmpty() || ns.equals(builder.yq.packageName) || !done.add(ns)) continue;
            String path = ns.replace('.', File.separatorChar) + File.separator + "BuildConfig.java";
            boolean ownBuildConfig = false;
            for (File dir : sourceDirs(List.of(m))) ownBuildConfig |= new File(dir, path).isFile();
            if (ownBuildConfig) continue;
            String source = "package " + ns + ";\n\n"
                    + "public final class BuildConfig {\n"
                    + "    public static final boolean DEBUG = " + debug + ";\n"
                    + "    public static final String LIBRARY_PACKAGE_NAME = \"" + ns + "\";\n"
                    + "    public static final String APPLICATION_ID = \"" + builder.yq.packageName + "\";\n"
                    + "    public static final String BUILD_TYPE = \"" + (debug ? "debug" : "release") + "\";\n"
                    + "    public static final int VERSION_CODE = " + (versionCode.matches("\\d+") ? versionCode : "1") + ";\n"
                    + "    public static final String VERSION_NAME = \"" + versionName.replace("\\", "\\\\").replace("\"", "\\\"") + "\";\n"
                    + "}\n";
            try {
                AndroidModules.write(new File(builder.yq.rJavaDirectoryPath, path), source);
            } catch (IOException e) {
                Log.w(TAG, "Couldn't write BuildConfig of " + ns, e);
            }
        }
    }

    // ------------------------------------------------------------------ DEX

    /** DEX files of the modules' JARs (cached by size / date). */
    public static List<File> dexJars(ProjectBuilder builder, List<AndroidModules.Module> modules) throws IOException {
        List<File> out = new ArrayList<>();
        List<File> jars = jars(modules);
        if (jars.isEmpty()) return out;
        File cache = new File(builder.yq.binDirectoryPath, "module-dex");
        int minApi;
        try {
            minApi = Integer.parseInt(builder.settings.getValue(ProjectSettings.SETTING_MINIMUM_SDK_VERSION, "21"));
        } catch (NumberFormatException e) {
            minApi = 21;
        }
        for (File jar : jars) {
            File dexDir = new File(cache, jar.getParentFile().getParentFile().getName() + "-" + jar.getName() + "-"
                    + jar.length() + "-" + jar.lastModified());
            if (!new File(dexDir, "classes.dex").isFile()) {
                AndroidModules.deleteRecursively(dexDir);
                if (!dexDir.mkdirs()) throw new IOException("Can't create " + dexDir);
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
                            .setOutput(dexDir.toPath(), OutputMode.DexIndexed)
                            .build());
                } catch (Exception e) {
                    AndroidModules.deleteRecursively(dexDir);
                    throw new IOException("D8 failed for module library " + jar.getName() + ": " + e.getMessage(), e);
                }
            }
            File[] dexFiles = dexDir.listFiles((d, n) -> n.endsWith(".dex"));
            if (dexFiles != null) {
                Arrays.sort(dexFiles, Comparator.comparing(File::getName));
                out.addAll(Arrays.asList(dexFiles));
            }
        }
        return out;
    }

    /** Kotlin sources in the modules (kotlinc has to run). */
    public static boolean hasKotlin(List<AndroidModules.Module> modules) {
        for (File dir : sourceDirs(modules)) if (containsKotlin(dir)) return true;
        return false;
    }

    private static boolean containsKotlin(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return false;
        for (File c : children) {
            if (c.isDirectory() ? containsKotlin(c) : c.getName().endsWith(".kt")) return true;
        }
        return false;
    }

    private static boolean hasFiles(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return false;
        for (File c : children) if (c.isFile() || (c.isDirectory() && hasFiles(c))) return true;
        return false;
    }

    /** "module-<name>" name of a module's compiled resources. */
    public static String compiledResourcesName(File resDir) {
        String module = resDir.getParentFile().getParentFile().getParentFile().getName();
        return "module-" + Pattern.compile("[^A-Za-z0-9_.-]").matcher(module).replaceAll("_") + ".zip";
    }
}
