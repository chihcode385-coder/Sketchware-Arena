package pro.sketchware.activities.main.fragments.projects;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import a.a.a.wq;

/**
 * Manages "virtual" folders for the Projects screen.
 * <p>
 * Projects are NOT moved on disk (they stay in .sketchware/mysc/list/&lt;sc_id&gt;), so nothing else
 * in the app is affected. Folders and the project -> folder mapping are stored in
 * <code>.sketchware/data/system/project_folders.json</code>:
 * <pre>
 * {
 *   "version": 1,
 *   "folders":  [ { "id": "...", "name": "Games", "parent": "", "created": 1733400000000 } ],
 *   "projects": { "601": "folder-id", "605": "other-folder-id" }
 * }
 * </pre>
 * A parent of {@link #ROOT} (empty string) means the folder lives on the main Projects screen.
 * Projects without a mapping live on the main Projects screen as well.
 */
public final class ProjectFoldersManager {

    public static final String ROOT = "";
    public static final int MAX_NAME_LENGTH = 50;

    private static final String TAG = "ProjectFoldersManager";
    private static final String FILE_NAME = "project_folders.json";
    private static ProjectFoldersManager instance;

    private final File file;
    private final LinkedHashMap<String, Folder> folders = new LinkedHashMap<>();
    private final HashMap<String, String> projectFolders = new HashMap<>();
    private boolean loaded;

    private ProjectFoldersManager() {
        file = new File(wq.getAbsolutePathOf(wq.EXTRA_SYSTEM_DATA), FILE_NAME);
    }

    public static synchronized ProjectFoldersManager getInstance() {
        if (instance == null) {
            instance = new ProjectFoldersManager();
        }
        return instance;
    }

    public static boolean isRoot(@Nullable String folderId) {
        return folderId == null || folderId.isEmpty();
    }

    // region Folder queries

    @Nullable
    public synchronized Folder getFolder(@Nullable String folderId) {
        ensureLoaded();
        if (isRoot(folderId)) return null;
        Folder folder = folders.get(folderId);
        return folder == null ? null : folder.copy();
    }

    public synchronized boolean folderExists(@Nullable String folderId) {
        ensureLoaded();
        return !isRoot(folderId) && folders.containsKey(folderId);
    }

    /**
     * @return direct sub-folders of the given folder, sorted by name.
     */
    @NonNull
    public synchronized List<Folder> getChildFolders(@Nullable String parentId) {
        ensureLoaded();
        String parent = normalize(parentId);
        List<Folder> result = new ArrayList<>();
        for (Folder folder : folders.values()) {
            if (folder.parentId.equals(parent)) {
                result.add(folder.copy());
            }
        }
        result.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return result;
    }

    public synchronized int countSubFolders(@Nullable String folderId) {
        ensureLoaded();
        String id = normalize(folderId);
        int count = 0;
        for (Folder folder : folders.values()) {
            if (folder.parentId.equals(id)) count++;
        }
        return count;
    }

    public synchronized int countProjects(@Nullable String folderId) {
        ensureLoaded();
        String id = normalize(folderId);
        int count = 0;
        for (String value : projectFolders.values()) {
            if (value.equals(id)) count++;
        }
        return count;
    }

    /**
     * @return the names of the folder and all of its parents, from the top-most one down to the folder itself.
     */
    @NonNull
    public synchronized List<String> getPathNames(@Nullable String folderId) {
        ensureLoaded();
        List<String> names = new ArrayList<>();
        String current = normalize(folderId);
        int guard = 0;
        while (!isRoot(current) && guard++ < 256) {
            Folder folder = folders.get(current);
            if (folder == null) break;
            names.add(0, folder.name);
            current = folder.parentId;
        }
        return names;
    }

    /**
     * @return every folder, depth-first (parents before children), each one with its depth.
     */
    @NonNull
    public synchronized List<FolderEntry> getFolderTree() {
        ensureLoaded();
        List<FolderEntry> result = new ArrayList<>();
        appendTree(ROOT, 0, result);
        return result;
    }

    private void appendTree(String parentId, int depth, List<FolderEntry> out) {
        if (depth > 64) return;
        List<Folder> children = new ArrayList<>();
        for (Folder folder : folders.values()) {
            if (folder.parentId.equals(parentId)) children.add(folder);
        }
        children.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        for (Folder child : children) {
            out.add(new FolderEntry(child.copy(), depth));
            appendTree(child.id, depth + 1, out);
        }
    }

    public synchronized boolean nameExists(@Nullable String parentId, @NonNull String name, @Nullable String excludeFolderId) {
        ensureLoaded();
        String parent = normalize(parentId);
        String trimmed = name.trim();
        for (Folder folder : folders.values()) {
            if (folder.parentId.equals(parent)
                    && folder.name.equalsIgnoreCase(trimmed)
                    && !folder.id.equals(excludeFolderId)) {
                return true;
            }
        }
        return false;
    }

    // endregion

    // region Folder mutations

    @NonNull
    public synchronized Folder createFolder(@Nullable String parentId, @NonNull String name) {
        ensureLoaded();
        String parent = folderExists(parentId) ? parentId : ROOT;
        Folder folder = new Folder(UUID.randomUUID().toString(), name.trim(), parent, System.currentTimeMillis());
        folders.put(folder.id, folder);
        save();
        return folder.copy();
    }

    public synchronized boolean renameFolder(@NonNull String folderId, @NonNull String newName) {
        ensureLoaded();
        Folder folder = folders.get(folderId);
        if (folder == null) return false;
        folder.name = newName.trim();
        save();
        return true;
    }

    // region Folder icons

    /** Folder icons (images picked by the user, copied here) live next to {@code project_folders.json}. */
    @NonNull
    public File getIconsDir() {
        return new File(file.getParentFile(), "project_folder_icons");
    }

    /** @return the icon image of the folder, or null when it uses the default folder icon. */
    @Nullable
    public synchronized File getIconFile(@Nullable Folder folder) {
        if (folder == null || folder.icon == null || folder.icon.isEmpty()) return null;
        File icon = new File(getIconsDir(), folder.icon);
        return icon.isFile() ? icon : null;
    }

    /** @return a new file to write the folder's icon to; pass its name to {@link #setFolderIcon}. */
    @NonNull
    public File newIconFile(@NonNull String folderId) {
        File dir = getIconsDir();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        // a new name each time, so image caches never show the old icon
        return new File(dir, folderId + "_" + System.currentTimeMillis() + ".png");
    }

    /**
     * Sets the icon of the folder ({@code iconFileName} is a file in {@link #getIconsDir()}), or removes it when
     * {@code iconFileName} is null / empty. The previous icon file is deleted.
     */
    public synchronized boolean setFolderIcon(@NonNull String folderId, @Nullable String iconFileName) {
        ensureLoaded();
        Folder folder = folders.get(folderId);
        if (folder == null) return false;
        String newIcon = iconFileName == null ? "" : iconFileName;
        if (!folder.icon.equals(newIcon)) deleteIconFile(folder.icon);
        folder.icon = newIcon;
        save();
        return true;
    }

    private void deleteIconFile(@Nullable String iconFileName) {
        if (iconFileName == null || iconFileName.isEmpty() || iconFileName.contains("/")) return;
        //noinspection ResultOfMethodCallIgnored
        new File(getIconsDir(), iconFileName).delete();
    }

    // endregion

    /**
     * @return the ids of all folders inside the given folder (recursively), not including the folder itself.
     */
    @NonNull
    public synchronized java.util.Set<String> getDescendantIds(@Nullable String folderId) {
        ensureLoaded();
        java.util.Set<String> result = new java.util.HashSet<>();
        if (isRoot(folderId)) {
            result.addAll(folders.keySet());
            return result;
        }
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(folderId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (Folder folder : folders.values()) {
                if (folder.parentId.equals(current) && result.add(folder.id)) {
                    queue.add(folder.id);
                }
            }
        }
        return result;
    }

    /**
     * @return whether the folder can be moved into the new parent (it can't be moved into itself or its sub-folders).
     */
    public synchronized boolean canMoveFolder(@NonNull String folderId, @Nullable String newParentId) {
        ensureLoaded();
        if (!folders.containsKey(folderId)) return false;
        if (isRoot(newParentId)) return true;
        if (!folders.containsKey(newParentId) || folderId.equals(newParentId)) return false;
        return !getDescendantIds(folderId).contains(newParentId);
    }

    /**
     * Moves a folder (with everything inside it) into another folder.
     *
     * @return true if the folder was moved
     */
    public synchronized boolean moveFolder(@NonNull String folderId, @Nullable String newParentId) {
        if (!canMoveFolder(folderId, newParentId)) return false;
        Folder folder = folders.get(folderId);
        folder.parentId = normalize(newParentId);
        save();
        return true;
    }

    /**
     * Deletes a folder. Its sub-folders and projects are moved to the folder's parent,
     * so no project is ever deleted by this operation.
     */
    public synchronized void deleteFolder(@NonNull String folderId) {
        ensureLoaded();
        Folder folder = folders.remove(folderId);
        if (folder == null) return;
        deleteIconFile(folder.icon);
        String parent = folder.parentId;

        for (Folder child : folders.values()) {
            if (child.parentId.equals(folderId)) {
                child.parentId = parent;
            }
        }
        Iterator<Map.Entry<String, String>> iterator = projectFolders.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, String> entry = iterator.next();
            if (entry.getValue().equals(folderId)) {
                if (isRoot(parent)) {
                    iterator.remove();
                } else {
                    entry.setValue(parent);
                }
            }
        }
        save();
    }

    // endregion

    // region Project mapping

    /**
     * @return the id of the folder that contains the project, or {@link #ROOT}.
     */
    @NonNull
    public synchronized String getProjectFolder(@Nullable String scId) {
        ensureLoaded();
        if (scId == null) return ROOT;
        String folderId = projectFolders.get(scId);
        if (folderId == null || !folders.containsKey(folderId)) return ROOT;
        return folderId;
    }

    public synchronized void setProjectFolder(@NonNull String scId, @Nullable String folderId) {
        ensureLoaded();
        if (folderExists(folderId)) {
            projectFolders.put(scId, folderId);
        } else {
            projectFolders.remove(scId);
        }
        save();
    }

    public synchronized void removeProject(@NonNull String scId) {
        ensureLoaded();
        if (projectFolders.remove(scId) != null) {
            save();
        }
    }

    /**
     * Removes mappings for projects that no longer exist, or that point to deleted folders.
     */
    public synchronized void pruneProjects(@NonNull Collection<String> existingScIds) {
        ensureLoaded();
        boolean changed = false;
        Iterator<Map.Entry<String, String>> iterator = projectFolders.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, String> entry = iterator.next();
            if (!existingScIds.contains(entry.getKey()) || !folders.containsKey(entry.getValue())) {
                iterator.remove();
                changed = true;
            }
        }
        if (changed) save();
    }

    // endregion

    // region Persistence

    /**
     * Forces the data to be read from disk again on next access (e.g. after storage permission was granted).
     */
    public synchronized void invalidate() {
        loaded = false;
    }

    private void ensureLoaded() {
        if (loaded) return;
        folders.clear();
        projectFolders.clear();

        if (!file.exists()) {
            loaded = true;
            return;
        }

        try (InputStream in = new FileInputStream(file)) {
            byte[] bytes = readAll(in);
            JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));

            JSONArray folderArray = root.optJSONArray("folders");
            if (folderArray != null) {
                for (int i = 0; i < folderArray.length(); i++) {
                    JSONObject obj = folderArray.optJSONObject(i);
                    if (obj == null) continue;
                    String id = obj.optString("id", "");
                    String name = obj.optString("name", "");
                    if (id.isEmpty() || name.isEmpty()) continue;
                    Folder loadedFolder = new Folder(id, name, obj.optString("parent", ROOT), obj.optLong("created", 0));
                    loadedFolder.icon = obj.optString("icon", "");
                    folders.put(id, loadedFolder);
                }
            }
            // Folders whose parent no longer exists go back to the root
            for (Folder folder : folders.values()) {
                if (!isRoot(folder.parentId) && (!folders.containsKey(folder.parentId) || folder.parentId.equals(folder.id))) {
                    folder.parentId = ROOT;
                }
            }

            JSONObject projects = root.optJSONObject("projects");
            if (projects != null) {
                Iterator<String> keys = projects.keys();
                while (keys.hasNext()) {
                    String scId = keys.next();
                    String folderId = projects.optString(scId, "");
                    if (!folderId.isEmpty()) projectFolders.put(scId, folderId);
                }
            }
            loaded = true;
        } catch (Exception e) {
            // Keep "loaded" false so we never overwrite a file we failed to read (e.g. missing permission)
            Log.e(TAG, "Failed to read " + file, e);
        }
    }

    private void save() {
        try { saveOrThrow(); }
        catch (Exception e) { Log.e(TAG, "Failed to save " + file, e); }
    }

    private void saveOrThrow() throws IOException {
        if (!loaded) throw new IOException("Project folders could not be loaded");
        try {
            JSONObject root = new JSONObject(); root.put("version", 1);
            JSONArray folderArray = new JSONArray();
            for (Folder folder : folders.values()) {
                JSONObject obj = new JSONObject();
                obj.put("id", folder.id); obj.put("name", folder.name);
                obj.put("parent", folder.parentId); obj.put("created", folder.createdAt);
                if (!folder.icon.isEmpty()) obj.put("icon", folder.icon);
                folderArray.put(obj);
            }
            root.put("folders", folderArray);
            JSONObject projects = new JSONObject();
            for (Map.Entry<String, String> entry : projectFolders.entrySet()) projects.put(entry.getKey(), entry.getValue());
            root.put("projects", projects);
            java.nio.file.Files.createDirectories(file.getParentFile().toPath());
            java.nio.file.Path temp=java.nio.file.Files.createTempFile(file.getParentFile().toPath(),"project-folders-", ".tmp");
            try {
                java.nio.file.Files.write(temp,root.toString(2).getBytes(StandardCharsets.UTF_8));
                try { java.nio.file.Files.move(temp,file.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
                catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                    java.nio.file.Files.move(temp,file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } finally { java.nio.file.Files.deleteIfExists(temp); }
        } catch (org.json.JSONException error) { throw new IOException("Invalid project folder metadata",error); }
    }

    /** Install a validated portable subtree in one metadata write, with fresh IDs and no existing-folder merges. */
    public synchronized String importTree(pro.sketchware.projects.manager.ProjectFolderArchive.Manifest tree,
            Map<String,String> restored,Map<String,File> icons,String destination) throws IOException {
        ensureLoaded();
        if (!loaded || (!isRoot(destination) && !folders.containsKey(destination)))
            throw new IOException("Destination folder no longer exists or cannot be read");
        pro.sketchware.projects.manager.ProjectFolderArchive.validate(tree);
        if (restored.size()!=tree.projects.size()) throw new IOException("Incomplete project restore");
        var oldFolders=new LinkedHashMap<>(folders);var oldMappings=new HashMap<>(projectFolders);
        Map<String,String> ids=new HashMap<>();List<File> addedIcons=new ArrayList<>();
        try {
            for (var record:tree.folders) {
                String parent=record.parent.isEmpty()?normalize(destination):ids.get(record.parent);
                if(getPathNames(parent).size()>64)throw new IOException("Imported folder hierarchy exceeds 64 levels at this destination");
                String base=record.name.trim(),name=base;
                for(int n=2;nameExists(parent,name,null);n++) {
                    String suffix=" ("+n+")";
                    name=base.substring(0,Math.min(base.length(),MAX_NAME_LENGTH-suffix.length()))+suffix;
                }
                String id=UUID.randomUUID().toString();ids.put(record.id,id);
                Folder folder=new Folder(id,name,parent,System.currentTimeMillis());
                if(record.icon!=null && !record.icon.isEmpty()) {
                    File source=icons.get(record.icon);
                    if(source==null || !source.isFile())throw new IOException("Missing folder icon");
                    File icon=newIconFile(id);addedIcons.add(icon);
                    java.nio.file.Files.copy(source.toPath(),icon.toPath());folder.icon=icon.getName();
                }
                folders.put(id,folder);
            }
            java.util.Set<String> newProjects=new java.util.HashSet<>();
            for(var project:tree.projects) {
                String sc=restored.get(project.entry);
                if(sc==null || !sc.matches("[0-9]+") || !newProjects.add(sc) || projectFolders.containsKey(sc))
                    throw new IOException("Invalid or existing imported project ID");
                projectFolders.put(sc,ids.get(project.folder));
            }
            saveOrThrow();
            return ids.get(tree.folders.get(0).id);
        } catch (IOException|RuntimeException failed) {
            folders.clear();folders.putAll(oldFolders);projectFolders.clear();projectFolders.putAll(oldMappings);
            for(File icon:addedIcons)try { java.nio.file.Files.deleteIfExists(icon.toPath()); }
                catch(IOException error){failed.addSuppressed(error);}
            throw failed;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static String normalize(@Nullable String folderId) {
        return folderId == null ? ROOT : folderId;
    }

    // endregion

    public static final class Folder {
        public final String id;
        public final long createdAt;
        public String name;
        public String parentId;
        /** File name of the folder's icon in {@link ProjectFoldersManager#getIconsDir()}, empty = default icon. */
        public String icon = "";

        Folder(String id, String name, String parentId, long createdAt) {
            this.id = id;
            this.name = name;
            this.parentId = parentId == null ? ROOT : parentId;
            this.createdAt = createdAt;
        }

        Folder copy() {
            Folder folder = new Folder(id, name, parentId, createdAt);
            folder.icon = icon;
            return folder;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Folder)) return false;
            Folder other = (Folder) o;
            return id.equals(other.id) && name.equals(other.name) && parentId.equals(other.parentId) && icon.equals(other.icon);
        }

        @Override
        public int hashCode() {
            return id.hashCode();
        }
    }

    public static final class FolderEntry {
        public final Folder folder;
        public final int depth;

        FolderEntry(Folder folder, int depth) {
            this.folder = folder;
            this.depth = depth;
        }
    }
}
