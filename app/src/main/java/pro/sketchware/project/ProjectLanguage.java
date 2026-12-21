package pro.sketchware.project;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import a.a.a.lC;
import a.a.a.wq;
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
    /** Sketchware Arena: a website — the screens become HTML + CSS pages, the logic is JavaScript (no blocks). */
    public static final String WEB = "web";

    private static final Map<String, String> METADATA_CACHE = new ConcurrentHashMap<>();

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
        if (value == null || value.isEmpty()) {
            value = getFromMetadata(scId);
        }
        return normalize(value);
    }

    /**
     * Fallback for when the project settings don't contain the language (e.g. they were rewritten):
     * the language is also stored in the project metadata when the project is created. The result is
     * cached per metadata file version, as reading the metadata means decrypting it.
     */
    @NonNull
    private static String getFromMetadata(@NonNull String scId) {
        try {
            File metadataFile = new File(wq.c(scId), "project");
            String cacheKey = scId + ":" + metadataFile.lastModified();
            String cached = METADATA_CACHE.get(cacheKey);
            if (cached != null) return cached;
            HashMap<String, Object> metadata = lC.b(scId);
            Object stored = metadata == null ? null : metadata.get(KEY);
            String value = stored == null ? JAVA : normalize(stored.toString());
            METADATA_CACHE.put(cacheKey, value);
            if (!JAVA.equals(value)) {
                // Repair the project settings
                new ProjectSettings(scId).setValue(KEY, value);
            }
            return value;
        } catch (Exception e) {
            return JAVA;
        }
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
            case WEB -> WEB;
            default -> JAVA;
        };
    }

    public static boolean isFlutter(@Nullable String scId) {
        return FLUTTER.equals(get(scId));
    }

    /** A web project: HTML / CSS pages from the Designer + one JavaScript file per screen. */
    public static boolean isWeb(@Nullable String scId) {
        return WEB.equals(get(scId));
    }

    /**
     * All languages can be chosen: Flutter projects keep Sketchware's designer, their views are converted
     * to Flutter widgets ({@link pro.sketchware.flutter.FlutterGenerator}).
     */
    public static boolean isAvailable(@NonNull String language) {
        return true;
    }

    @StringRes
    public static int getTitle(@NonNull String language) {
        return switch (language) {
            case KOTLIN -> R.string.project_language_kotlin;
            case FLUTTER -> R.string.project_language_flutter;
            case WEB -> R.string.project_language_web;
            default -> R.string.project_language_java;
        };
    }

    @StringRes
    public static int getDescription(@NonNull String language) {
        return switch (language) {
            case KOTLIN -> R.string.project_language_kotlin_desc;
            case FLUTTER -> R.string.project_language_flutter_desc;
            case WEB -> R.string.project_language_web_desc;
            default -> R.string.project_language_java_desc;
        };
    }

    @DrawableRes
    public static int getIcon(@NonNull String language) {
        return switch (language) {
            case KOTLIN -> R.drawable.ic_mtrl_kotlin;
            case FLUTTER -> R.drawable.ic_lang_flutter;
            case WEB -> R.drawable.ic_mtrl_web;
            default -> R.drawable.ic_mtrl_java;
        };
    }

    /**
     * @return The name of the source file shown to the user for an activity, e.g.
     * {@code MainActivity.java} or {@code MainActivity.kt}.
     */
    @NonNull
    public static String getSourceFileName(@Nullable String scId, @NonNull String javaFileName) {
        if (isFlutter(scId) && javaFileName.endsWith(".java")) return dartFileName(javaFileName);
        if (isWeb(scId) && javaFileName.endsWith(".java")) return pro.sketchware.web.WebProject.pageFileName(javaFileName);
        if (isKotlin(scId) && javaFileName.endsWith(".java")) {
            return javaFileName.substring(0, javaFileName.length() - 5) + ".kt";
        }
        return javaFileName;
    }

    /**
     * Sketchware Arena: the Dart name of a screen of a Flutter project, in Dart's snake_case file naming
     * ({@code MainActivity.java} → {@code main.dart}, {@code SecondPageActivity.java} → {@code second_page.dart}).
     */
    @NonNull
    public static String dartFileName(@NonNull String javaFileName) {
        String name = javaFileName.endsWith(".java") ? javaFileName.substring(0, javaFileName.length() - 5) : javaFileName;
        if (name.endsWith("Activity") && name.length() > "Activity".length()) {
            name = name.substring(0, name.length() - "Activity".length());
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c)) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') sb.append('_');
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return (sb.length() == 0 ? "main" : sb.toString()) + ".dart";
    }
}
