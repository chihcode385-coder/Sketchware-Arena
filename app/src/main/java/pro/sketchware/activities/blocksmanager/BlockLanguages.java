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
        return block != null && BlockPaletteOps.in(block, DIRECT_PALETTE);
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
            // Kotlin projects convert the Java code of blocks to Kotlin (or use the block's Kotlin translation)
            case KOTLIN -> KOTLIN.equals(blockLanguage) || JAVA.equals(blockLanguage);
            default -> JAVA.equals(blockLanguage);
        };
    }

    public static boolean isCompatible(@Nullable Map<String, Object> block, @NonNull String projectLanguage) {
        return isCompatible(of(block), projectLanguage) || (block != null && translation(block, projectLanguage) != null);
    }

    // ------------------------------------------------------------------ Sketchware Arena: translations

    /**
     * The block's code in other languages (Block Manager → long press → Add a programming language), in block.json:
     * {@code "translations": {"kotlin": {"code": "…", "imports": "…", "files": [{"name", "content"}]}}}. A project uses
     * the translation of its language instead of the block's own code ({@link #forProject}).
     */
    public static final String KEY_TRANSLATIONS = "translations";

    /** The saved translation of the block into {@code language} (code, imports, files), or null. */
    @Nullable
    @SuppressWarnings("unchecked")
    public static Map<String, Object> translation(@NonNull Map<String, Object> block, @NonNull String language) {
        Object all = block.get(KEY_TRANSLATIONS);
        if (!(all instanceof Map<?, ?> map)) return null;
        Object t = map.get(normalize(language));
        if (t instanceof String code) {
            // a project's custom_blocks (backups) keep only the code: language → code
            if (code.trim().isEmpty()) return null;
            Map<String, Object> only = new java.util.HashMap<>();
            only.put("code", code);
            return only;
        }
        if (!(t instanceof Map<?, ?> tm)) return null;
        Object code = tm.get("code");
        if (code == null || code.toString().trim().isEmpty()) return null;
        return (Map<String, Object>) tm;
    }

    /** The languages the block has a translation in. */
    @NonNull
    public static java.util.List<String> translatedLanguages(@NonNull Map<String, Object> block) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String l : ALL) if (translation(block, l) != null) out.add(l);
        return out;
    }

    @SuppressWarnings("unchecked")
    public static void putTranslation(@NonNull Map<String, Object> block, @NonNull String language, @NonNull String code,
                                      @Nullable String imports, @Nullable Map<String, String> files) {
        Object all = block.get(KEY_TRANSLATIONS);
        Map<String, Object> map = all instanceof Map<?, ?> m ? (Map<String, Object>) m : new java.util.LinkedHashMap<>();
        Map<String, Object> t = new java.util.LinkedHashMap<>();
        t.put("code", code);
        if (imports != null && !imports.trim().isEmpty()) t.put("imports", imports.trim());
        if (files != null && !files.isEmpty()) {
            java.util.ArrayList<java.util.HashMap<String, Object>> list = new java.util.ArrayList<>();
            for (Map.Entry<String, String> e : files.entrySet()) {
                java.util.HashMap<String, Object> f = new java.util.HashMap<>();
                f.put("name", e.getKey());
                f.put("content", e.getValue());
                list.add(f);
            }
            t.put(BlockAttachments.KEY_FILES, list);
        }
        map.put(normalize(language), t);
        block.put(KEY_TRANSLATIONS, map);
    }

    @SuppressWarnings("unchecked")
    public static void removeTranslation(@NonNull Map<String, Object> block, @NonNull String language) {
        Object all = block.get(KEY_TRANSLATIONS);
        if (!(all instanceof Map<?, ?> m)) return;
        ((Map<String, Object>) m).remove(normalize(language));
        if (m.isEmpty()) block.remove(KEY_TRANSLATIONS);
    }

    /**
     * The block as a project of {@code projectLanguage} uses it: its own code when that is the project's language,
     * otherwise its saved translation into that language (code, imports and – if the translation has some – files
     * replaced), otherwise the block itself (Java blocks in Kotlin projects are converted automatically).
     */
    @NonNull
    public static Map<String, Object> forProject(@NonNull Map<String, Object> block, @NonNull String projectLanguage) {
        String language = normalize(projectLanguage);
        if (of(block).equals(language)) return block;
        Map<String, Object> t = translation(block, language);
        if (t == null) return block;
        java.util.HashMap<String, Object> copy = new java.util.HashMap<>(block);
        copy.put("code", t.get("code").toString());
        Object imports = t.get("imports");
        if (imports == null) copy.remove("imports");
        else copy.put("imports", imports.toString());
        if (t.get(BlockAttachments.KEY_FILES) != null) copy.put(BlockAttachments.KEY_FILES, t.get(BlockAttachments.KEY_FILES));
        copy.put(KEY_LANGUAGE, language);
        copy.remove(KEY_TRANSLATIONS);
        return copy;
    }

    /** Translated code of a block of a project's custom_blocks / block.json, by language. */
    @NonNull
    public static java.util.LinkedHashMap<String, String> translatedCode(@NonNull Map<String, Object> block) {
        java.util.LinkedHashMap<String, String> out = new java.util.LinkedHashMap<>();
        for (String l : translatedLanguages(block)) {
            Map<String, Object> t = translation(block, l);
            if (t != null) out.put(l, t.get("code").toString());
        }
        return out;
    }

    @NonNull
    public static String blocksFilePath() {
        return SketchwarePaths.fromStoragePath(ConfigActivity.getStringSettingValueOrSetAndGet(
                ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_BLOCK_FILE_PATH,
                (String) ConfigActivity.getDefaultValue(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_BLOCK_FILE_PATH)));
    }

    /** The palette file the Block Manager uses (its folders file is next to it). */
    @NonNull
    public static String paletteFilePath() {
        return SketchwarePaths.fromStoragePath(ConfigActivity.getStringSettingValueOrSetAndGet(
                ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH,
                (String) ConfigActivity.getDefaultValue(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH)));
    }
}
