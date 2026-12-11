package pro.sketchware.activities.blocksmanager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.aldi.sayuti.block.ExtraBlockFile;
import mod.hey.studios.util.Helper;
import pro.sketchware.utility.FileUtil;

/**
 * Sketchware Arena: the folders of the Block Manager in the logic editor.
 * <p>
 * The palette column shows the basic categories, then the top folders (instead of the palettes that are in folders),
 * then the old palettes that aren't in a folder. A folder opens like a file browser: its sub-folders, its palettes and
 * the blocks that are directly in it.
 * <p>
 * Folders get palette ids from {@link #FOLDER_ID_BASE}; an id stays the same while the app runs.
 */
public final class BlockBrowser {

    public static final int FOLDER_ID_BASE = 1_000_000;
    public static final int FOLDER_COLOR = 0xff78909c;
    private static final List<String> FOLDER_IDS = new ArrayList<>();

    private BlockBrowser() {
    }

    @NonNull
    public static BlockFoldersStore store() {
        return new BlockFoldersStore(ExtraBlockFile.EXTRA_BLOCKS_PALETTE_FILE.getAbsolutePath());
    }

    public static boolean isFolderId(int paletteId) {
        return paletteId >= FOLDER_ID_BASE;
    }

    public static synchronized int idOf(@NonNull String folderId) {
        int index = FOLDER_IDS.indexOf(folderId);
        if (index < 0) {
            FOLDER_IDS.add(folderId);
            index = FOLDER_IDS.size() - 1;
        }
        return FOLDER_ID_BASE + index;
    }

    /** The folder of a palette id, {@link BlockFoldersStore#ROOT} for the root, null if it isn't a folder id. */
    @Nullable
    public static synchronized String folderOf(int paletteId) {
        int index = paletteId - FOLDER_ID_BASE;
        return index >= 0 && index < FOLDER_IDS.size() ? FOLDER_IDS.get(index) : null;
    }

    /** The palettes of palette.json (the same file the logic editor reads), in order: the palette id is index + 9. */
    @NonNull
    public static ArrayList<HashMap<String, Object>> palettes() {
        try {
            String content = ExtraBlockFile.getPaletteBlockFile();
            if (content == null || content.trim().isEmpty()) return new ArrayList<>();
            ArrayList<HashMap<String, Object>> list = new Gson().fromJson(content, Helper.TYPE_MAP_LIST);
            return list == null ? new ArrayList<>() : list;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /** Palette ids (index + 9) of the palettes that are in a folder: they are shown inside it, not in the column. */
    @NonNull
    public static Set<Integer> palettesInFolders(@NonNull BlockFoldersStore store, @NonNull List<HashMap<String, Object>> palettes) {
        Set<Integer> ids = new HashSet<>();
        for (int i = 0; i < palettes.size(); i++) {
            if (!BlockFoldersStore.isRoot(store.getPaletteFolder(palettes.get(i)))) ids.add(i + 9);
        }
        return ids;
    }

    /** Whether the root of the Block Manager has blocks that are directly in it. */
    public static boolean rootHasBlocks(@NonNull BlockFoldersStore store) {
        try {
            String content = FileUtil.readFile(ExtraBlockFile.EXTRA_BLOCKS_DATA_FILE.getAbsolutePath());
            if (content == null || content.trim().isEmpty()) return false;
            ArrayList<HashMap<String, Object>> blocks = new Gson().fromJson(content, Helper.TYPE_MAP_LIST);
            if (blocks == null) return false;
            for (HashMap<String, Object> block : blocks) {
                if (BlockLanguages.isDirect(block) && BlockFoldersStore.isRoot(BlockLanguages.folderOf(block, store))) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }
}
