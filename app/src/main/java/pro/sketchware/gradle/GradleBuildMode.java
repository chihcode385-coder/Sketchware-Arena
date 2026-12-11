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
