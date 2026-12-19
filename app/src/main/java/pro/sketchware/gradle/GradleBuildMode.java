package pro.sketchware.gradle;

import java.io.File;

import a.a.a.wq;
import mod.hey.studios.project.ProjectSettings;

/**
 * Per-project build system: Sketchware's default pipeline, or "Gradle Android", which builds an
 * Android Studio project kept in {@code .sketchware/mysc/<sc_id>-gradle}.
 */
public final class GradleBuildMode {

    public static final String SETTING_BUILD_SYSTEM = "build_system";
    public static final String BUILD_SYSTEM_SKETCHWARE = "sketchware";
    public static final String BUILD_SYSTEM_GRADLE = "gradle";
    /** "Terminal Android": real Gradle + Android SDK inside the embedded Ubuntu terminal. */
    public static final String BUILD_SYSTEM_TERMINAL = "terminal";
    /** "GitHub Actions": the Gradle project is built on GitHub's servers in a temporary repository. */
    public static final String BUILD_SYSTEM_GITHUB = "github";

    private GradleBuildMode() {
    }

    public static boolean isGradle(String scId) {
        return BUILD_SYSTEM_GRADLE.equals(new ProjectSettings(scId).getValue(SETTING_BUILD_SYSTEM, BUILD_SYSTEM_SKETCHWARE));
    }

    public static boolean isTerminal(String scId) {
        return BUILD_SYSTEM_TERMINAL.equals(new ProjectSettings(scId).getValue(SETTING_BUILD_SYSTEM, BUILD_SYSTEM_SKETCHWARE));
    }

    public static boolean isGitHub(String scId) {
        return BUILD_SYSTEM_GITHUB.equals(new ProjectSettings(scId).getValue(SETTING_BUILD_SYSTEM, BUILD_SYSTEM_SKETCHWARE));
    }

    // ------------------------------------------------------------------ build type (Sketchware Arena)

    public static final String BUILD_TYPE_DEBUG = "debug";
    public static final String BUILD_TYPE_RELEASE = "release";
    private static final String SETTING_BUILD_TYPE_PREFIX = "build_type_";

    /**
     * Debug or release for one build system (long press on it in the build sheet). By default everything builds
     * debug, except Flutter on GitHub Actions (release, as before). Flutter in the terminal builds release APKs
     * with Google's x86_64 AOT compiler run through qemu (Google publishes none for ARM Linux).
     */
    public static String getBuildType(String scId, String buildSystem) {
        // Sketchware Arena: GitHub Actions only builds Release (no Debug: one build type, the one that gets shipped)
        if (BUILD_SYSTEM_GITHUB.equals(buildSystem)) return BUILD_TYPE_RELEASE;
        boolean flutter = pro.sketchware.project.ProjectLanguage.isFlutter(scId);
        if (flutter && !BUILD_SYSTEM_GITHUB.equals(buildSystem) && !BUILD_SYSTEM_TERMINAL.equals(buildSystem)) {
            return BUILD_TYPE_DEBUG;
        }
        // GitHub with release signing on built signed releases before the build type existed: keep that default
        boolean signing = false;
        if (!flutter && BUILD_SYSTEM_GITHUB.equals(buildSystem)) {
            try {
                signing = pro.sketchware.activities.github.GitHubSigning.load(
                        pro.sketchware.SketchApplication.getContext(), scId).enabled;
            } catch (Throwable ignored) {
            }
        }
        String def = flutter || signing ? BUILD_TYPE_RELEASE : BUILD_TYPE_DEBUG;
        String value = new ProjectSettings(scId).getValue(SETTING_BUILD_TYPE_PREFIX + buildSystem, def);
        return BUILD_TYPE_RELEASE.equals(value) ? BUILD_TYPE_RELEASE : BUILD_TYPE_DEBUG;
    }

    public static boolean isRelease(String scId, String buildSystem) {
        return BUILD_TYPE_RELEASE.equals(getBuildType(scId, buildSystem));
    }

    public static void setBuildType(String scId, String buildSystem, String buildType) {
        new ProjectSettings(scId).setValue(SETTING_BUILD_TYPE_PREFIX + buildSystem,
                BUILD_TYPE_RELEASE.equals(buildType) ? BUILD_TYPE_RELEASE : BUILD_TYPE_DEBUG);
    }

    // ------------------------------------------------------------------ build target (Sketchware Arena)

    /** Android APK (debug or release: {@link #getBuildType}). */
    public static final String TARGET_ANDROID = "android";
    /** Flutter web (terminal: built, then opened in the browser). */
    public static final String TARGET_WEB = "web";
    /** Flutter Linux desktop (terminal: arm64 bundle, GitHub: x64 bundle). */
    public static final String TARGET_LINUX = "linux";
    /** Flutter iOS: unsigned .ipa built on a macOS runner (GitHub Actions). */
    public static final String TARGET_IOS = "ios";
    /** Flutter Windows desktop: x64 build on a Windows runner (GitHub Actions). */
    public static final String TARGET_WINDOWS = "windows";
    /** Flutter macOS desktop: universal .app (GitHub: macOS runner, terminal: built without a Mac). */
    public static final String TARGET_MACOS = "macos";
    private static final String SETTING_BUILD_TARGET_PREFIX = "build_target_";

    /** Targets a build system can build for the project (Android only, unless it's a Flutter project). */
    public static String[] getTargets(String scId, String buildSystem) {
        if (!pro.sketchware.project.ProjectLanguage.isFlutter(scId)) return new String[]{TARGET_ANDROID};
        if (BUILD_SYSTEM_GITHUB.equals(buildSystem)) {
            return new String[]{TARGET_ANDROID, TARGET_IOS, TARGET_MACOS, TARGET_WINDOWS, TARGET_LINUX};
        }
        if (BUILD_SYSTEM_TERMINAL.equals(buildSystem)) return new String[]{TARGET_ANDROID, TARGET_WEB, TARGET_LINUX, TARGET_WINDOWS, TARGET_IOS, TARGET_MACOS};
        return new String[]{TARGET_ANDROID};
    }

    /** Target of a build system (long press on it in the build sheet), {@link #TARGET_ANDROID} by default. */
    public static String getTarget(String scId, String buildSystem) {
        String value = new ProjectSettings(scId).getValue(SETTING_BUILD_TARGET_PREFIX + buildSystem, TARGET_ANDROID);
        for (String target : getTargets(scId, buildSystem)) {
            if (target.equals(value)) return target;
        }
        return TARGET_ANDROID;
    }

    public static void setTarget(String scId, String buildSystem, String target) {
        new ProjectSettings(scId).setValue(SETTING_BUILD_TARGET_PREFIX + buildSystem, target);
    }

    /** The build system of the project (one of the BUILD_SYSTEM_ constants). */
    public static String getBuildSystem(String scId) {
        return new ProjectSettings(scId).getValue(SETTING_BUILD_SYSTEM, BUILD_SYSTEM_SKETCHWARE);
    }

    public static void setBuildSystem(String scId, String buildSystem) {
        new ProjectSettings(scId).setValue(SETTING_BUILD_SYSTEM, buildSystem);
    }

    public static void setGradle(String scId, boolean gradle) {
        new ProjectSettings(scId).setValue(SETTING_BUILD_SYSTEM, gradle ? BUILD_SYSTEM_GRADLE : BUILD_SYSTEM_SKETCHWARE);
    }

    /**
     * @return {@code .sketchware/mysc/<sc_id>-gradle}
     */
    public static File getGradleProjectDir(String scId) {
        return new File(wq.d(scId) + "-gradle");
    }

    public static boolean isConverted(String scId) {
        File dir = getGradleProjectDir(scId);
        if (isOriginalProject(scId)) return true;
        return new File(dir, "settings.gradle").isFile() && new File(dir, "app/src/main/AndroidManifest.xml").isFile();
    }

    /**
     * Marker in the Gradle project of an imported Android Studio project: the folder holds the ORIGINAL project
     * (kept as it was imported), built as is by Terminal / GitHub builds. Sketchware's generated files are never
     * synced into it. Content: {@code module=<path of the app module, e.g. app>}.
     */
    public static final String ORIGINAL_MARKER = ".sketchware/original-project.properties";

    /** @return whether the project's Gradle folder holds the original Android Studio project of an import */
    public static boolean isOriginalProject(String scId) {
        return new File(getGradleProjectDir(scId), ORIGINAL_MARKER).isFile();
    }

    /** The app module of the Gradle project ("app" unless the imported original project names it differently). */
    public static String appModule(File gradleDir) {
        File marker = new File(gradleDir, ORIGINAL_MARKER);
        if (marker.isFile()) {
            java.util.Properties p = new java.util.Properties();
            try (java.io.InputStream in = new java.io.FileInputStream(marker)) {
                p.load(in);
                String module = p.getProperty("module", "").trim();
                if (!module.isEmpty() && new File(gradleDir, module).isDirectory()) return module;
            } catch (java.io.IOException ignored) {
            }
        }
        return "app";
    }
}
