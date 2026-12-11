package pro.sketchware.activities.blocksmanager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;

import mod.hilal.saif.activities.tools.ConfigActivity;
import pro.sketchware.R;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Sketchware Arena: custom blocks without palettes.
 * <p>
 * A block can now be created directly: it lives in a folder of the Block Manager (or its root) instead of a palette,
 * and it has the programming language of its code. In block.json such a block has
 * {@code "palette": "-2"}, {@code "folder": "<folder id>"} (missing = root) and {@code "language": "java|kotlin|dart"}.
 * Blocks of palettes keep working; they have no language key, so they are Java blocks.
 * <p>
 * The logic editor only shows the blocks whose language works with the project: Java blocks in Java projects,
 * Java + Kotlin blocks in Kotlin projects (Java code is converted to Kotlin) and Dart blocks in Flutter projects.
 */
public final class BlockLanguages {

    public static final String KEY_LANGUAGE = "language";
    public static final String KEY_FOLDER = BlockFoldersStore.PALETTE_FOLDER_KEY;
    /** The "palette" of the blocks that are directly in a folder. */
    public static final int DIRECT_PALETTE = -2;
    public static final String DIRECT_PALETTE_VALUE = "-2";
    public static final String DEFAULT_COLOR = "#8a55d7";

    public static final String JAVA = "java";
    public static final String KOTLIN = "kotlin";
    public static final String DART = "dart";

    public static final String[] ALL = {JAVA, KOTLIN, DART};

    private BlockLanguages() {
    }

    @NonNull
    public static String normalize(@Nullable Object value) {
        String language = value == null ? "" : value.toString().trim().toLowerCase(java.util.Locale.ROOT);
        return switch (language) {
            case KOTLIN, "kt" -> KOTLIN;
            case DART, "flutter" -> DART;
            default -> JAVA;
        };
    }

    /** The language of a block of block.json; blocks without one (palettes, old blocks) are Java blocks. */
    @NonNull
    public static String of(@Nullable Map<String, Object> block) {
        return normalize(block == null ? null : block.get(KEY_LANGUAGE));
    }

    public static int title(@NonNull String language) {
        return switch (language) {
            case KOTLIN -> R.string.project_language_kotlin;
            case DART -> R.string.block_language_dart;
            default -> R.string.project_language_java;
        };
    }

    public static boolean isDirect(@Nullable Map<String, Object> block) {
        return block != null && block.get("palette") != null
                && DIRECT_PALETTE_VALUE.equals(block.get("palette").toString().trim());
    }

    /** The folder of a block that is directly in a folder, {@link BlockFoldersStore#ROOT} if it is in the root. */
    @NonNull
    public static String folderOf(@NonNull Map<String, Object> block, @Nullable BlockFoldersStore store) {
        Object value = block.get(KEY_FOLDER);
        String id = value == null ? BlockFoldersStore.ROOT : value.toString();
        return store == null || store.exists(id) ? id : BlockFoldersStore.ROOT;
    }

    public static void setFolder(@NonNull Map<String, Object> block, @Nullable String folderId) {
        if (BlockFoldersStore.isRoot(folderId)) {
            block.remove(KEY_FOLDER);
        } else {
            block.put(KEY_FOLDER, folderId);
        }
    }

    /** The language the blocks of a project must have. */
    @NonNull
    public static String projectLanguage(@Nullable String scId) {
        if (scId == null || scId.isEmpty()) return JAVA;
        try {
            String language = ProjectLanguage.get(scId);
            if (ProjectLanguage.FLUTTER.equals(language)) return DART;
            if (ProjectLanguage.KOTLIN.equals(language)) return KOTLIN;
        } catch (Throwable ignored) {
        }
        return JAVA;
    }

    public static boolean isCompatible(@NonNull String blockLanguage, @NonNull String projectLanguage) {
        return switch (projectLanguage) {
            case DART -> DART.equals(blockLanguage);
            // Kotlin projects convert the Java code of blocks to Kotlin
            case KOTLIN -> KOTLIN.equals(blockLanguage) || JAVA.equals(blockLanguage);
            default -> JAVA.equals(blockLanguage);
        };
    }

    public static boolean isCompatible(@Nullable Map<String, Object> block, @NonNull String projectLanguage) {
        return isCompatible(of(block), projectLanguage);
    }

    /** The palette file the Block Manager uses (its folders file is next to it). */
    @NonNull
    public static String paletteFilePath() {
        return SketchwarePaths.fromStoragePath(ConfigActivity.getStringSettingValueOrSetAndGet(
                ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH,
                (String) ConfigActivity.getDefaultValue(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH)));
    }
}
