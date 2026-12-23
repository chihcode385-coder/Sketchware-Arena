package pro.sketchware.activities.blocksmanager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import pro.sketchware.utility.FileUtil;

/**
 * Folders for the Block Manager palettes.
 * <p>
 * Folders are saved in {@code palette_folders.json} next to the palettes file. Each palette keeps the id of
 * its folder in its own map (key {@link #PALETTE_FOLDER_KEY}), so the folder follows the palette when
 * palettes are reordered, inserted or deleted. Palettes without a (valid) folder are in the root.
 */
public class BlockFoldersStore {

    public static final String ROOT = "";
    public static final String PALETTE_FOLDER_KEY = "folder";
    private static final String FILE_NAME = "palette_folders.json";

    public static final class Folder {
        public final String id;
        public String name;
        public String parentId;

        Folder(String id, String name, String parentId) {
            this.id = id;
            this.name = name;
            this.parentId = parentId;
        }
    }

    private final File file;
    private final Map<String, Folder> folders = new LinkedHashMap<>();

    public BlockFoldersStore(@NonNull String paletteFilePath) {
        File parent = new File(paletteFilePath).getParentFile();
        file = new File(parent == null ? new File(paletteFilePath).getAbsoluteFile().getParentFile() : parent, FILE_NAME);
        load();
    }

    public static boolean isRoot(@Nullable String id) {
        return id == null || id.isEmpty();
    }

    // ------------------------------------------------------------------ persistence

    private void load() {
        folders.clear();
        if (!file.isFile()) return;
        try {
            JSONArray array = new JSONObject(FileUtil.readFile(file.getAbsolutePath())).optJSONArray("folders");
            if (array == null) return;
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                String name = o.optString("name", "");
                if (id.isEmpty() || name.isEmpty()) continue;
                folders.put(id, new Folder(id, name, o.optString("parent", ROOT)));
            }
            // Repair broken parents and cycles
            for (Folder folder : folders.values()) {
                if (!isRoot(folder.parentId) && (!folders.containsKey(folder.parentId) || isInside(folder.parentId, folder.id))) {
                    folder.parentId = ROOT;
                }
            }
        } catch (Exception ignored) {
            folders.clear();
        }
    }

    private void save() {
        try {
            JSONArray array = new JSONArray();
            for (Folder folder : folders.values()) {
                JSONObject o = new JSONObject();
                o.put("id", folder.id);
                o.put("name", folder.name);
                o.put("parent", folder.parentId == null ? ROOT : folder.parentId);
                array.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("folders", array);
            FileUtil.writeFile(file.getAbsolutePath(), root.toString(2));
        } catch (Exception ignored) {
        }
    }

    /** Snapshot used to stage a complete folder import without partially mutating the live store. */
    public ArrayList<HashMap<String, Object>> snapshotRecords() {
        ArrayList<HashMap<String, Object>> records = new ArrayList<>();
        for (Folder folder : folders.values()) {
            HashMap<String, Object> row = new HashMap<>();
            row.put("id", folder.id); row.put("name", folder.name);
            row.put("parent", folder.parentId == null ? ROOT : folder.parentId); records.add(row);
        }
        return records;
    }

    public File storageFile() { return file; }

    // ------------------------------------------------------------------ queries

    @Nullable
    public Folder get(@Nullable String id) {
        return isRoot(id) ? null : folders.get(id);
    }

    public boolean exists(@Nullable String id) {
        return !isRoot(id) && folders.containsKey(id);
    }

    @NonNull
    public List<Folder> getChildren(@Nullable String parentId) {
        String parent = isRoot(parentId) ? ROOT : parentId;
        List<Folder> out = new ArrayList<>();
        for (Folder folder : folders.values()) {
            if (parent.equals(folder.parentId == null ? ROOT : folder.parentId)) out.add(folder);
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    /** Names from the root down to {@code id}. */
    @NonNull
    public List<String> getPathNames(@Nullable String id) {
        List<String> names = new ArrayList<>();
        Folder folder = get(id);
        int guard = 0;
        while (folder != null && guard++ < 100) {
            names.add(folder.name);
            folder = get(folder.parentId);
        }
        Collections.reverse(names);
        return names;
    }

    /** @return true if {@code id} is {@code ancestorId} or one of its sub-folders */
    public boolean isInside(@Nullable String id, @NonNull String ancestorId) {
        Folder folder = get(id);
        int guard = 0;
        while (folder != null && guard++ < 100) {
            if (folder.id.equals(ancestorId)) return true;
            folder = get(folder.parentId);
        }
        return false;
    }

    /** {@code id} and all its sub-folders. */
    @NonNull
    public Set<String> getSubtree(@NonNull String id) {
        Set<String> out = new HashSet<>();
        for (Folder folder : folders.values()) {
            if (isInside(folder.id, id)) out.add(folder.id);
        }
        out.add(id);
        return out;
    }

    /** The folder of a palette, or {@link #ROOT} if it has none or its folder doesn't exist anymore. */
    @NonNull
    public String getPaletteFolder(@NonNull Map<String, Object> palette) {
        Object value = palette.get(PALETTE_FOLDER_KEY);
        String id = value == null ? ROOT : value.toString();
        return exists(id) ? id : ROOT;
    }

    public static void setPaletteFolder(@NonNull Map<String, Object> palette, @Nullable String folderId) {
        if (isRoot(folderId)) {
            palette.remove(PALETTE_FOLDER_KEY);
        } else {
            palette.put(PALETTE_FOLDER_KEY, folderId);
        }
    }

    public boolean nameExists(@Nullable String parentId, @NonNull String name, @Nullable String exceptId) {
        for (Folder folder : getChildren(parentId)) {
            if (folder.name.equalsIgnoreCase(name.trim()) && !folder.id.equals(exceptId)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ changes

    @NonNull
    public Folder create(@NonNull String name, @Nullable String parentId) {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Folder folder = new Folder(id, name.trim(), isRoot(parentId) || !exists(parentId) ? ROOT : parentId);
        folders.put(id, folder);
        save();
        return folder;
    }

    public void rename(@NonNull String id, @NonNull String name) {
        Folder folder = folders.get(id);
        if (folder == null) return;
        folder.name = name.trim();
        save();
    }

    /** @return false if the move isn't possible (into itself or one of its sub-folders) */
    public boolean move(@NonNull String id, @Nullable String newParentId) {
        Folder folder = folders.get(id);
        if (folder == null) return false;
        String target = isRoot(newParentId) ? ROOT : newParentId;
        if (!isRoot(target) && (!exists(target) || isInside(target, id))) return false;
        folder.parentId = target;
        save();
        return true;
    }

    /**
     * Removes a folder (and its sub-folders) from the folders file.
     * When {@code keepContents} is true, its sub-folders and palettes move to its parent first.
     *
     * @param palettes all palettes; their folder keys are updated when {@code keepContents} is true
     */
    public void delete(@NonNull String id, boolean keepContents, @NonNull List<? extends Map<String, Object>> palettes) {
        Folder folder = folders.get(id);
        if (folder == null) return;
        if (keepContents) {
            String parent = folder.parentId == null ? ROOT : folder.parentId;
            for (Folder child : folders.values()) {
                if (id.equals(child.parentId)) child.parentId = parent;
            }
            for (Map<String, Object> palette : palettes) {
                if (id.equals(getPaletteFolder(palette))) setPaletteFolder(palette, parent);
            }
            folders.remove(id);
        } else {
            for (String removed : getSubtree(id)) folders.remove(removed);
        }
        save();
    }
}
