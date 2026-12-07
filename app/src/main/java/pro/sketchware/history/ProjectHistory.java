package pro.sketchware.history;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import pro.sketchware.utility.SketchwarePaths;

/**
 * Version history of a Sketchware project, stored git-like under {@code .sketchware/history/<sc_id>/}:
 * <ul>
 *     <li>{@code objects/<sha1>} - gzip'ed file contents, stored once (deduplicated across versions)</li>
 *     <li>{@code snapshots/<millis>.json} - one version: time, label, pinned, map path -> sha1/size</li>
 *     <li>{@code index.json} - cache path -> (size, mtime, sha1) so unchanged files aren't re-hashed</li>
 * </ul>
 * Tracked files: {@code data/<sc_id>/**}, {@code resources/{images,sounds,fonts,icons}/<sc_id>/**}
 * and {@code mysc/list/<sc_id>/project}. Paths inside a snapshot are relative to the Sketchware root.
 */
public final class ProjectHistory {

    public static final String PREFS = "project_history";
    private static final String KEY_AUTO = "auto_snapshot";
    private static final String KEY_KEEP = "keep_count";
    public static final int DEFAULT_KEEP = 100;
    private static final long MAX_FILE_SIZE = 25L * 1024 * 1024;
    private static final String[] RESOURCE_FOLDERS = {"images", "sounds", "fonts", "icons"};
    /** Encrypted Sketchware project files (AES, key "sketchwaresecure"). */
    private static final String[] ENCRYPTED = {"file", "library", "logic", "resource", "view"};

    private ProjectHistory() {
    }

    // ------------------------------------------------------------------ model

    public static final class Snapshot {
        public final String scId;
        public final long time;
        public String label;
        public boolean pinned;
        public boolean auto;
        /** The current (unsaved-to-history) state of the project files, see {@link #current(String)}. */
        public boolean live;
        /** path -> [sha1, size] */
        public final Map<String, Entry> files = new TreeMap<>();

        Snapshot(String scId, long time) {
            this.scId = scId;
            this.time = time;
        }

        public long totalSize() {
            long sum = 0;
            for (Entry e : files.values()) sum += e.size;
            return sum;
        }

        public String id() {
            return String.valueOf(time);
        }
    }

    public static final class Entry {
        public final String sha;
        public final long size;

        Entry(String sha, long size) {
            this.sha = sha;
            this.size = size;
        }
    }

    public enum Change {ADDED, REMOVED, MODIFIED}

    // ------------------------------------------------------------------ settings

    public static boolean isAutoEnabled(Context context) {
        return prefs(context).getBoolean(KEY_AUTO, true);
    }

    public static void setAutoEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_AUTO, enabled).apply();
    }

    public static int getKeepCount(Context context) {
        return prefs(context).getInt(KEY_KEEP, DEFAULT_KEEP);
    }

    public static void setKeepCount(Context context, int count) {
        prefs(context).edit().putInt(KEY_KEEP, Math.max(5, count)).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ paths

    public static File historyDir(String scId) {
        return new File(SketchwarePaths.getRoot(), "history/" + scId);
    }

    private static File objectsDir(String scId) {
        return new File(historyDir(scId), "objects");
    }

    private static File snapshotsDir(String scId) {
        return new File(historyDir(scId), "snapshots");
    }

    private static File objectFile(String scId, String sha) {
        return new File(objectsDir(scId), sha.substring(0, 2) + "/" + sha.substring(2));
    }

    /** Current tracked files: relative path (to the Sketchware root) -> file. */
    public static Map<String, File> trackedFiles(String scId) {
        Map<String, File> out = new TreeMap<>();
        File root = SketchwarePaths.getRoot();
        collect(new File(root, "data/" + scId), "data/" + scId, out);
        for (String folder : RESOURCE_FOLDERS) {
            String rel = "resources/" + folder + "/" + scId;
            collect(new File(root, rel), rel, out);
        }
        File project = new File(root, "mysc/list/" + scId + "/project");
        if (project.isFile()) out.put("mysc/list/" + scId + "/project", project);
        return out;
    }

    private static void collect(File dir, String rel, Map<String, File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            String childRel = rel + "/" + child.getName();
            if (child.isDirectory()) {
                collect(child, childRel, out);
            } else if (child.isFile() && child.length() <= MAX_FILE_SIZE) {
                out.put(childRel, child);
            }
        }
    }

    // ------------------------------------------------------------------ snapshot

    /**
     * Records the current state of the project.
     *
     * @param onlyIfChanged skip (and return null) when nothing changed since the last version
     * @return the new snapshot, or null if skipped
     */
    @Nullable
    public static synchronized Snapshot snapshot(Context context, String scId, @Nullable String label, boolean auto,
                                                 boolean onlyIfChanged) throws IOException {
        Map<String, File> files = trackedFiles(scId);
        if (files.isEmpty()) return null;
        JSONObject index = readIndex(scId);
        JSONObject newIndex = new JSONObject();
        Snapshot snap = new Snapshot(scId, uniqueTime(scId));
        snap.label = label;
        snap.auto = auto;
        for (Map.Entry<String, File> e : files.entrySet()) {
            File f = e.getValue();
            String sha = null;
            JSONObject cached = index.optJSONObject(e.getKey());
            if (cached != null && cached.optLong("size") == f.length() && cached.optLong("mtime") == f.lastModified()) {
                sha = cached.optString("sha", null);
                if (sha != null && !objectFile(scId, sha).isFile()) sha = null;
            }
            if (sha == null) {
                byte[] data = readBytes(f);
                sha = sha1(data);
                storeObject(scId, sha, data);
            }
            snap.files.put(e.getKey(), new Entry(sha, f.length()));
            try {
                newIndex.put(e.getKey(), new JSONObject().put("size", f.length()).put("mtime", f.lastModified()).put("sha", sha));
            } catch (JSONException ignored) {
            }
        }
        writeText(new File(historyDir(scId), "index.json"), newIndex.toString());

        if (onlyIfChanged) {
            Snapshot last = latest(scId);
            if (last != null && sameFiles(last, snap)) return null;
        }
        writeSnapshot(snap);
        prune(context, scId);
        return snap;
    }

    /** Called after every project save. Runs in the background, never throws. */
    public static void onProjectSaved(Context context, String scId) {
        if (!isAutoEnabled(context)) return;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                Snapshot snap = snapshot(app, scId, null, true, true);
                if (snap != null) HistoryGitHubSync.onSnapshot(app, snap);
            } catch (Throwable t) {
                android.util.Log.w("ProjectHistory", "Snapshot of " + scId + " failed", t);
            }
        }, "ProjectHistory-" + scId).start();
    }

    private static long uniqueTime(String scId) {
        long t = System.currentTimeMillis();
        while (new File(snapshotsDir(scId), t + ".json").exists()) t++;
        return t;
    }

    private static boolean sameFiles(Snapshot a, Snapshot b) {
        if (a.files.size() != b.files.size()) return false;
        for (Map.Entry<String, Entry> e : a.files.entrySet()) {
            Entry other = b.files.get(e.getKey());
            if (other == null || !other.sha.equals(e.getValue().sha)) return false;
        }
        return true;
    }

    /** The current files of the project as a (not stored) snapshot, for comparing with a version. */
    public static Snapshot current(String scId) throws IOException {
        Snapshot snap = new Snapshot(scId, System.currentTimeMillis());
        snap.live = true;
        JSONObject index = readIndex(scId);
        for (Map.Entry<String, File> e : trackedFiles(scId).entrySet()) {
            File f = e.getValue();
            String sha = null;
            JSONObject cached = index.optJSONObject(e.getKey());
            if (cached != null && cached.optLong("size") == f.length() && cached.optLong("mtime") == f.lastModified()) {
                sha = cached.optString("sha", null);
            }
            if (sha == null) sha = sha1(readBytes(f));
            snap.files.put(e.getKey(), new Entry(sha, f.length()));
        }
        return snap;
    }

    /** Contents of {@code path} in {@code snap}, or null if the file isn't part of it. */
    @Nullable
    public static byte[] content(Snapshot snap, String path) throws IOException {
        Entry e = snap.files.get(path);
        if (e == null) return null;
        if (snap.live) return readBytes(new File(SketchwarePaths.getRoot(), path));
        return readObject(snap.scId, e.sha);
    }

    // ------------------------------------------------------------------ list / edit

    public static List<Snapshot> list(String scId) {
        List<Snapshot> out = new ArrayList<>();
        File[] files = snapshotsDir(scId).listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null) return out;
        for (File f : files) {
            Snapshot s = readSnapshot(scId, f);
            if (s != null) out.add(s);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    @Nullable
    public static Snapshot latest(String scId) {
        List<Snapshot> all = list(scId);
        return all.isEmpty() ? null : all.get(0);
    }

    @Nullable
    public static Snapshot get(String scId, String id) {
        return readSnapshot(scId, new File(snapshotsDir(scId), id + ".json"));
    }

    public static void update(Snapshot snap) throws IOException {
        writeSnapshot(snap);
    }

    public static void delete(String scId, Snapshot snap) {
        //noinspection ResultOfMethodCallIgnored
        new File(snapshotsDir(scId), snap.id() + ".json").delete();
        gc(scId);
    }

    public static void deleteAll(String scId) {
        deleteRecursive(historyDir(scId));
    }

    /** Keeps the newest N unpinned versions; pinned and labelled versions are always kept. */
    private static void prune(Context context, String scId) {
        int keep = getKeepCount(context);
        List<Snapshot> all = list(scId);
        int unpinned = 0;
        boolean removed = false;
        for (Snapshot s : all) {
            if (s.pinned || (s.label != null && !s.label.isEmpty())) continue;
            unpinned++;
            if (unpinned > keep) {
                //noinspection ResultOfMethodCallIgnored
                new File(snapshotsDir(scId), s.id() + ".json").delete();
                removed = true;
            }
        }
        if (removed) gc(scId);
    }

    /** Removes objects no snapshot refers to. */
    private static void gc(String scId) {
        Set<String> used = new HashSet<>();
        for (Snapshot s : list(scId)) for (Entry e : s.files.values()) used.add(e.sha);
        File[] buckets = objectsDir(scId).listFiles();
        if (buckets == null) return;
        for (File bucket : buckets) {
            File[] objects = bucket.listFiles();
            if (objects == null) continue;
            for (File o : objects) {
                if (!used.contains(bucket.getName() + o.getName())) {
                    //noinspection ResultOfMethodCallIgnored
                    o.delete();
                }
            }
        }
    }

    /** Disk space used by the history of a project. */
    public static long diskUsage(String scId) {
        return sizeOf(historyDir(scId));
    }

    // ------------------------------------------------------------------ restore

    /**
     * Restores {@code snap}: the current state is saved first as a "Before restore" version, files that
     * don't exist in the snapshot are deleted, the others are written back.
     */
    public static synchronized void restore(Context context, Snapshot snap) throws IOException {
        String scId = snap.scId;
        Snapshot before = snapshot(context, scId, null, true, true);
        if (before != null) {
            before.label = "Before restore";
            update(before);
        }
        File root = SketchwarePaths.getRoot();
        // Verify every object first so a broken history never leaves a half-restored project
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> e : snap.files.entrySet()) {
            contents.put(e.getKey(), readObject(scId, e.getValue().sha));
        }
        for (Map.Entry<String, File> e : trackedFiles(scId).entrySet()) {
            if (!snap.files.containsKey(e.getKey())) {
                //noinspection ResultOfMethodCallIgnored
                e.getValue().delete();
            }
        }
        for (Map.Entry<String, byte[]> e : contents.entrySet()) {
            File target = new File(root, e.getKey());
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("Couldn't create " + parent);
            }
            try (OutputStream out = new FileOutputStream(target)) {
                out.write(e.getValue());
            }
        }
        // Unsaved editor changes (.sketchware/bak/<sc_id>) would otherwise be loaded over the restored version
        deleteRecursive(new File(a.a.a.wq.a(scId)));
        // the index is keyed by mtime: force a re-hash next time
        //noinspection ResultOfMethodCallIgnored
        new File(historyDir(scId), "index.json").delete();
    }

    // ------------------------------------------------------------------ content / diff helpers

    public static byte[] readObject(String scId, String sha) throws IOException {
        File f = objectFile(scId, sha);
        if (!f.isFile()) throw new IOException("Missing history object " + sha);
        try (InputStream in = new GZIPInputStream(new FileInputStream(f))) {
            return readAll(in);
        }
    }

    /** Readable text of a tracked file (encrypted project files are decrypted), or null for binary files. */
    @Nullable
    public static String readableText(String path, byte[] data) {
        if (isEncrypted(path)) {
            String plain = decrypt(data);
            if (plain != null) return plain;
        }
        if (isBinary(path, data)) return null;
        return new String(data, StandardCharsets.UTF_8);
    }

    public static boolean isEncrypted(String path) {
        if (path.endsWith("/project") && path.startsWith("mysc/list/")) return true;
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (!path.startsWith("data/")) return false;
        // only the files directly in data/<sc_id>/
        String[] parts = path.split("/");
        if (parts.length != 3) return false;
        for (String e : ENCRYPTED) if (e.equals(name)) return true;
        return false;
    }

    private static boolean isBinary(String path, byte[] data) {
        String lower = path.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".png", ".jpg", ".jpeg", ".webp", ".gif", ".mp3", ".ogg", ".wav", ".ttf", ".otf",
                ".jar", ".aar", ".so", ".zip", ".apk", ".dex", ".9.png"}) {
            if (lower.endsWith(ext)) return true;
        }
        int n = Math.min(data.length, 4000);
        for (int i = 0; i < n; i++) if (data[i] == 0) return true;
        return false;
    }

    @Nullable
    public static String decrypt(byte[] data) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            byte[] key = "sketchwaresecure".getBytes(StandardCharsets.UTF_8);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(key));
            return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** path -> change between two versions ({@code older} may be null = everything added). */
    public static Map<String, Change> compare(@Nullable Snapshot older, @NonNull Snapshot newer) {
        Map<String, Change> out = new TreeMap<>();
        Map<String, Entry> before = older != null ? older.files : new HashMap<>();
        for (Map.Entry<String, Entry> e : newer.files.entrySet()) {
            Entry o = before.get(e.getKey());
            if (o == null) out.put(e.getKey(), Change.ADDED);
            else if (!o.sha.equals(e.getValue().sha)) out.put(e.getKey(), Change.MODIFIED);
        }
        for (String path : before.keySet()) {
            if (!newer.files.containsKey(path)) out.put(path, Change.REMOVED);
        }
        return out;
    }

    /** The version just before {@code snap}, or null. */
    @Nullable
    public static Snapshot previous(Snapshot snap) {
        Snapshot best = null;
        for (Snapshot s : list(snap.scId)) {
            if (s.time < snap.time && (best == null || s.time > best.time)) best = s;
        }
        return best;
    }

    /** Short display name of a tracked path ("logic", "images/ic_x.png", "java/MainActivity.java"…). */
    public static String displayName(String path) {
        String[] parts = path.split("/");
        if (path.startsWith("mysc/list/")) return "project";
        if (path.startsWith("data/") && parts.length >= 3) {
            StringBuilder sb = new StringBuilder();
            for (int i = 2; i < parts.length; i++) {
                if (sb.length() > 0) sb.append('/');
                sb.append(parts[i]);
            }
            return sb.toString();
        }
        if (path.startsWith("resources/") && parts.length >= 4) {
            StringBuilder sb = new StringBuilder(parts[1]);
            for (int i = 3; i < parts.length; i++) sb.append('/').append(parts[i]);
            return sb.toString();
        }
        return path;
    }

    // ------------------------------------------------------------------ io

    private static void writeSnapshot(Snapshot snap) throws IOException {
        JSONObject json = new JSONObject();
        try {
            json.put("time", snap.time);
            if (snap.label != null) json.put("label", snap.label);
            json.put("pinned", snap.pinned);
            json.put("auto", snap.auto);
            JSONObject files = new JSONObject();
            for (Map.Entry<String, Entry> e : snap.files.entrySet()) {
                files.put(e.getKey(), new JSONArray().put(e.getValue().sha).put(e.getValue().size));
            }
            json.put("files", files);
        } catch (JSONException e) {
            throw new IOException(e);
        }
        writeText(new File(snapshotsDir(snap.scId), snap.id() + ".json"), json.toString());
    }

    @Nullable
    private static Snapshot readSnapshot(String scId, File f) {
        if (!f.isFile()) return null;
        try {
            JSONObject json = new JSONObject(new String(readBytes(f), StandardCharsets.UTF_8));
            Snapshot s = new Snapshot(scId, json.getLong("time"));
            s.label = json.has("label") ? json.optString("label") : null;
            s.pinned = json.optBoolean("pinned");
            s.auto = json.optBoolean("auto");
            JSONObject files = json.optJSONObject("files");
            if (files != null) {
                JSONArray names = files.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String path = names.getString(i);
                        JSONArray v = files.getJSONArray(path);
                        s.files.put(path, new Entry(v.getString(0), v.optLong(1)));
                    }
                }
            }
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject readIndex(String scId) {
        File f = new File(historyDir(scId), "index.json");
        if (f.isFile()) {
            try {
                return new JSONObject(new String(readBytes(f), StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }
        return new JSONObject();
    }

    private static void storeObject(String scId, String sha, byte[] data) throws IOException {
        File f = objectFile(scId, sha);
        if (f.isFile()) return;
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Couldn't create " + parent);
        File tmp = new File(parent, f.getName() + ".tmp");
        try (OutputStream out = new GZIPOutputStream(new FileOutputStream(tmp))) {
            out.write(data);
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Couldn't store " + f);
        }
    }

    private static void writeText(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Couldn't create " + parent);
        File tmp = new File(parent, f.getName() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) throw new IOException("Couldn't write " + f);
    }

    static byte[] readBytes(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String sha1(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static long sizeOf(File f) {
        if (f.isFile()) return f.length();
        long sum = 0;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) sum += sizeOf(c);
        return sum;
    }

    private static void deleteRecursive(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursive(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
