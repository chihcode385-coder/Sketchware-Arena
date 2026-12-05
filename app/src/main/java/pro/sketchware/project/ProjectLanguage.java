package pro.sketchware.project;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import mod.hey.studios.project.ProjectSettings;
import pro.sketchware.R;

/**
 * The programming language a project is generated in.
 * <p>
 * Stored in the project's {@link ProjectSettings} (key {@link #KEY}); it is also written to the
 * project metadata for reference. Projects created before this setting existed are Java projects.
 */
public final class ProjectLanguage {

    public static final String KEY = "project_language";

    public static final String JAVA = "java";
    public static final String KOTLIN = "kotlin";
    public static final String FLUTTER = "flutter";

    private ProjectLanguage() {
    }

    @NonNull
    public static String get(@Nullable String scId) {
        if (scId == null || scId.isEmpty()) return JAVA;
        String value = "";
        try {
            value = new ProjectSettings(scId).getValue(KEY, "");
        } catch (Exception ignored) {
        }
        return normalize(value);
    }

    public static boolean isKotlin(@Nullable String scId) {
        return KOTLIN.equals(get(scId));
    }

    public static void set(@NonNull String scId, @NonNull String language) {
        new ProjectSettings(scId).setValue(KEY, normalize(language));
    }

    @NonNull
    public static String normalize(@Nullable String value) {
        if (value == null) return JAVA;
        return switch (value.trim().toLowerCase()) {
            case KOTLIN -> KOTLIN;
            case FLUTTER -> FLUTTER;
            default -> JAVA;
        };
    }

    /**
     * Flutter projects are not supported yet.
     */
    public static boolean isAvailable(@NonNull String language) {
        return !FLUTTER.equals(language);
    }

    @StringRes
    public static int getTitle(@NonNull String language) {
        return switch (language) {
            case KOTLIN -> R.string.project_language_kotlin;
            case FLUTTER -> R.string.project_language_flutter;
            default -> R.string.project_language_java;
        };
    }

    @StringRes
    public static int getDescription(@NonNull String language) {
        return switch (language) {
            case KOTLIN -> R.string.project_language_kotlin_desc;
            case FLUTTER -> R.string.project_language_flutter_desc;
            default -> R.string.project_language_java_desc;
        };
    }

    @DrawableRes
    public static int getIcon(@NonNull String language) {
        return switch (language) {
            case KOTLIN -> R.drawable.ic_mtrl_kotlin;
            case FLUTTER -> R.drawable.ic_lang_flutter;
            default -> R.drawable.ic_mtrl_java;
        };
    }

    /**
     * @return The name of the source file shown to the user for an activity, e.g.
     * {@code MainActivity.java} or {@code MainActivity.kt}.
     */
    @NonNull
    public static String getSourceFileName(@Nullable String scId, @NonNull String javaFileName) {
        if (isKotlin(scId) && javaFileName.endsWith(".java")) {
            return javaFileName.substring(0, javaFileName.length() - 5) + ".kt";
        }
        return javaFileName;
    }
}
