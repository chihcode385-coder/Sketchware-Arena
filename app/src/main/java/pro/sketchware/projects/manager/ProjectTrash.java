package pro.sketchware.projects.manager;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import a.a.a.DB;
import a.a.a.MapUtils;
import a.a.a.lC;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.utility.FileUtil;

/**
 * Deleted projects go to {@code .sketchware/manager/trash/<id>-<time>/} for 30 days and can be restored.
 */
public final class ProjectTrash {

    private static final String TAG = "ProjectTrash";
    public static final long KEEP_MS = 30L * 24 * 3600_000L;

    private ProjectTrash() {
    }

    public static File dir() {
        File d = new File(ProjectMeta.dir(), "trash");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static final class Entry {
        public final File dir;
        public final String scId;
        public final String name;
        public final String appName;
        public final String packageName;
        public final long deletedAt;
        public final String folderId;

        Entry(File dir, JSONObject info) {
            this.dir = dir;
            scId = info.optString("scId");
            name = info.optString("name");
            appName = info.optString("appName");
            packageName = info.optString("package");
            deletedAt = info.optLong("deletedAt");
            folderId = info.optString("folder", ProjectFoldersManager.ROOT);
        }

        public long daysLeft() {
            long left = deletedAt + KEEP_MS - System.currentTimeMillis();
            return Math.max(0, (left + 24 * 3600_000L - 1) / (24 * 3600_000L));
        }
    }

    /** Moves a project to the trash. Background thread. Falls back to deleting it if moving fails. */
    public static boolean moveToTrash(Context context, String scId) {
        HashMap<String, Object> project = lC.b(scId);
        File target = new File(dir(), scId + "-" + System.currentTimeMillis());
        try {
            JSONObject info = new JSONObject();
            info.put("scId", scId);
            info.put("name", project == null ? scId : MapUtils.c(project, "my_ws_name"));
            info.put("appName", project == null ? "" : MapUtils.c(project, "my_app_name"));
            info.put("package", project == null ? "" : MapUtils.c(project, "my_sc_pkg_name"));
            info.put("deletedAt", System.currentTimeMillis());
            info.put("folder", ProjectFoldersManager.getInstance().getProjectFolder(scId));
            //noinspection ResultOfMethodCallIgnored
            target.mkdirs();
            Files.write(new File(target, "info.json").toPath(), info.toString(1).getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, File> e : ProjectFiles.folders(scId).entrySet()) {
                ProjectFiles.move(e.getValue(), new File(target, e.getKey()));
            }
            clearPreferences(context, scId);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Couldn't move " + scId + " to the trash, deleting it", e);
            lC.a(context, scId);
            return false;
        }
    }

    private static void clearPreferences(Context context, String scId) {
        for (String prefix : new String[]{"D01_", "D02_", "D03_", "D04_"}) {
            new DB(context, prefix + scId).a();
        }
    }

    public static List<Entry> list() {
        List<Entry> list = new ArrayList<>();
        File[] dirs = dir().listFiles(File::isDirectory);
        if (dirs == null) return list;
        for (File d : dirs) {
            File info = new File(d, "info.json");
            if (!info.isFile()) continue;
            try {
                list.add(new Entry(d, new JSONObject(ProjectFiles.readText(info))));
            } catch (Exception ignored) {
            }
        }
        list.sort((a, b) -> Long.compare(b.deletedAt, a.deletedAt));
        return list;
    }

    /** Restores a trashed project; returns its id (a new one if the old id is taken now). Background thread. */
    public static String restore(@NonNull Entry entry) throws IOException {
        String scId = entry.scId;
        boolean taken = new File(a.a.a.wq.c(scId)).exists();
        if (taken) scId = lC.b();
        Map<String, File> folders = ProjectFiles.folders(scId);
        for (Map.Entry<String, File> e : folders.entrySet()) {
            File from = new File(entry.dir, e.getKey());
            if (!from.exists()) continue;
            if (e.getValue().exists()) FileUtil.deleteFile(e.getValue().getAbsolutePath());
            ProjectFiles.move(from, e.getValue());
        }
        if (taken) {
            HashMap<String, Object> project = readProjectFile(new File(a.a.a.wq.c(scId), "project"));
            if (project == null) throw new IOException("The project file couldn't be read");
            project.put("sc_id", scId);
            lC.b(scId, project);
            ProjectMeta.move(entry.scId, scId);
        }
        if (!ProjectFoldersManager.isRoot(entry.folderId) && ProjectFoldersManager.getInstance().folderExists(entry.folderId)) {
            ProjectFoldersManager.getInstance().setProjectFolder(scId, entry.folderId);
        }
        FileUtil.deleteFile(entry.dir.getAbsolutePath());
        return scId;
    }

    private static HashMap<String, Object> readProjectFile(File file) {
        try {
            String text = pro.sketchware.history.ProjectHistory.decrypt(Files.readAllBytes(file.toPath()));
            if (text == null) return null;
            return a.a.a.JsonMapUtils.a(text);
        } catch (Exception e) {
            return null;
        }
    }

    public static void deleteForever(Entry entry) {
        FileUtil.deleteFile(entry.dir.getAbsolutePath());
        // the id may already belong to another project again
        if (!new File(a.a.a.wq.c(entry.scId)).exists()) ProjectMeta.forget(entry.scId);
    }

    /** Deletes what has been in the trash for more than 30 days. Background thread. */
    public static int purgeExpired() {
        int n = 0;
        for (Entry e : list()) {
            if (System.currentTimeMillis() - e.deletedAt > KEEP_MS) {
                deleteForever(e);
                n++;
            }
        }
        return n;
    }

    public static long totalSize() {
        return ProjectFiles.size(dir());
    }
}
