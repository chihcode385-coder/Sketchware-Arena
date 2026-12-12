package pro.sketchware.projects.manager;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import a.a.a.MapUtils;
import a.a.a.lC;
import a.a.a.wq;
import mod.hey.studios.project.backup.BackupFactory;
import pro.sketchware.ai.agent.AgentWorkspace;
import pro.sketchware.history.ProjectHistory;
import pro.sketchware.utility.FileUtil;

/** Where the files of a project live, their sizes, and reading / writing the encrypted data files. */
public final class ProjectFiles {

    private static final Map<String, Long> lastModifiedCache = new ConcurrentHashMap<>();

    private ProjectFiles() {
    }

    /** Every folder of a project, by a short key (used by the trash). */
    public static Map<String, File> folders(String scId) {
        Map<String, File> map = new LinkedHashMap<>();
        map.put("list", new File(wq.c(scId)));
        map.put("data", new File(wq.b(scId)));
        map.put("bak", new File(wq.a(scId)));
        map.put("mysc", new File(wq.d(scId)));
        map.put("mysc-flutter", new File(wq.d(scId) + "-flutter"));
        map.put("mysc-gradle", new File(wq.d(scId) + "-gradle"));
        map.put("images", new File(wq.g(), scId));
        map.put("sounds", new File(wq.t(), scId));
        map.put("fonts", new File(wq.d(), scId));
        map.put("icons", new File(wq.e(), scId));
        map.put("history", ProjectHistory.historyDir(scId));
        return map;
    }

    public static File dataDir(String scId) {
        return new File(wq.b(scId));
    }

    public static File imagesDir(String scId) {
        return new File(wq.g(), scId);
    }

    public static File soundsDir(String scId) {
        return new File(wq.t(), scId);
    }

    public static File fontsDir(String scId) {
        return new File(wq.d(), scId);
    }

    /** The debug APK of the last build ({@code mysc/<id>/bin/<name>.apk}), or null. */
    @Nullable
    public static File debugApk(String scId) {
        File bin = new File(wq.d(scId), "bin");
        HashMap<String, Object> project = lC.b(scId);
        if (project != null) {
            File apk = new File(bin, MapUtils.c(project, "my_ws_name") + ".apk");
            if (apk.isFile()) return apk;
        }
        File[] apks = bin.listFiles((d, n) -> n.endsWith(".apk"));
        if (apks == null || apks.length == 0) return null;
        File newest = apks[0];
        for (File f : apks) if (f.lastModified() > newest.lastModified()) newest = f;
        return newest;
    }

    public static long size(@Nullable File file) {
        if (file == null || !file.exists()) return 0;
        if (file.isFile()) return file.length();
        long total = 0;
        File[] children = file.listFiles();
        if (children != null) for (File c : children) total += size(c);
        return total;
    }

    /** Newest modification time of the project's own files (data, resources, project file). Background thread. */
    public static long lastModified(String scId) {
        long newest = newest(new File(wq.c(scId)), 0);
        newest = Math.max(newest, newest(dataDir(scId), 3));
        newest = Math.max(newest, newest(imagesDir(scId), 1));
        lastModifiedCache.put(scId, newest);
        return newest;
    }

    /** The value of the last {@link #lastModified} call (0 if never computed). */
    public static long cachedLastModified(String scId) {
        Long v = lastModifiedCache.get(scId);
        return v == null ? 0 : v;
    }

    private static long newest(File f, int depth) {
        if (!f.exists()) return 0;
        long t = f.lastModified();
        if (f.isDirectory() && depth > 0) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) t = Math.max(t, newest(c, depth - 1));
        }
        return t;
    }

    // ------------------------------------------------------------------ data files

    /** Decrypted text of {@code data/<id>/<name>} (file, logic, view, resource, library), "" if missing. */
    @NonNull
    public static String readData(String scId, String name) {
        File f = new File(dataDir(scId), name);
        if (!f.isFile()) return "";
        try {
            String text = ProjectHistory.decrypt(Files.readAllBytes(f.toPath()));
            return text == null ? "" : text;
        } catch (IOException e) {
            return "";
        }
    }

    /** Encrypts and writes a data file, and drops the editor's unsaved copy so it isn't loaded over it. */
    public static void writeData(String scId, String name, String text) throws IOException {
        File dir = dataDir(scId);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File target = new File(dir, name);
        File tmp = new File(dir, name + ".pm-tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(AgentWorkspace.encrypt(text));
        }
        if (!tmp.renameTo(target)) {
            Files.copy(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        FileUtil.deleteFile(wq.a(scId));
        a.a.a.jC.a();
    }

    /** Sections of a data file: header (without '@') → lines (blank lines dropped), in file order. */
    public static LinkedHashMap<String, List<String>> sections(String text) {
        LinkedHashMap<String, List<String>> map = new LinkedHashMap<>();
        List<String> current = null;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("@")) {
                current = map.get(line.substring(1));
                if (current == null) {
                    current = new ArrayList<>();
                    map.put(line.substring(1), current);
                }
            } else if (!line.isEmpty() && current != null) {
                current.add(raw);
            }
        }
        return map;
    }

    public static String joinSections(Map<String, List<String>> sections) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<String>> e : sections.entrySet()) {
            sb.append('@').append(e.getKey()).append('\n');
            for (String line : e.getValue()) sb.append(line).append('\n');
            sb.append('\n');
        }
        return sb.toString();
    }

    public static String readText(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    public static void copy(File from, File to) throws IOException {
        if (from.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            to.mkdirs();
            File[] children = from.listFiles();
            if (children != null) for (File c : children) copy(c, new File(to, c.getName()));
            return;
        }
        File parent = to.getParentFile();
        //noinspection ResultOfMethodCallIgnored
        if (parent != null) parent.mkdirs();
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    /** Moves a file or folder (rename, or copy + delete across file systems). */
    public static void move(File from, File to) throws IOException {
        if (!from.exists()) return;
        File parent = to.getParentFile();
        //noinspection ResultOfMethodCallIgnored
        if (parent != null) parent.mkdirs();
        if (from.renameTo(to)) return;
        copy(from, to);
        FileUtil.deleteFile(from.getAbsolutePath());
    }

    // ------------------------------------------------------------------ .swb backups

    /** Creates a full .swb of the project (local libraries and custom blocks included) at {@code target}. Background thread. */
    public static File createSwb(Context context, String scId, File target) throws IOException {
        HashMap<String, Object> project = lC.b(scId);
        if (project == null) throw new IOException("Project " + scId + " not found");
        BackupFactory backup = new BackupFactory(scId);
        backup.setBackupLocalLibs(true);
        backup.setBackupCustomBlocks(true);
        backup.backup(context, MapUtils.c(project, "my_ws_name"));
        File out = backup.getOutFile();
        if (out == null || !out.isFile()) throw new IOException("Backup failed: " + backup.getError());
        move(out, target);
        // the per-project folder BackupFactory made in the backups folder, if now empty
        File parent = out.getParentFile();
        String[] left = parent == null ? null : parent.list();
        //noinspection ResultOfMethodCallIgnored
        if (left != null && left.length == 0) parent.delete();
        return target;
    }

    /**
     * Restores a .swb as project {@code scId} (a new id: use {@link lC#b()}). Background thread.
     * Returns null on success, or the error.
     */
    @Nullable
    public static String restoreSwb(File swb, String scId) {
        BackupFactory factory = new BackupFactory(scId);
        factory.setBackupLocalLibs(true);
        try {
            factory.restore(swb);
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
        return factory.isRestoreSuccess() ? null : String.valueOf(factory.getError());
    }

    /** A name usable as a file name. */
    public static String safeName(String name) {
        String s = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        return s.isEmpty() ? "project" : s;
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024f);
        if (bytes < 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576f);
        return String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824f);
    }
}
