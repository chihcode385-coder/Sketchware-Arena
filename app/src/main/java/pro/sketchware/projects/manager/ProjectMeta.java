package pro.sketchware.projects.manager;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import pro.sketchware.utility.SketchwarePaths;

/**
 * Project Manager data that isn't part of the project itself: tags, favorites, notes, TODO list, last opened /
 * built time, time spent, lock, linked GitHub repository, release settings…
 * Stored as one JSON file in {@code .sketchware/manager/meta.json} (it survives reinstalls, like the projects).
 */
public final class ProjectMeta {

    private static final String TAG = "ProjectMeta";
    public static final int[] TAG_COLORS = {0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF00ACC1, 0xFF1E88E5,
            0xFF8E24AA, 0xFFD81B60, 0xFF6D4C41, 0xFF546E7A};

    private static JSONObject root;
    private static long loadedFrom = -1;

    private ProjectMeta() {
    }

    public static File dir() {
        File dir = new File(SketchwarePaths.getRoot(), "manager");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static File file() {
        return new File(dir(), "meta.json");
    }

    private static synchronized JSONObject root() {
        File f = file();
        long modified = f.lastModified();
        if (root == null || modified != loadedFrom) {
            root = new JSONObject();
            if (f.isFile()) {
                try {
                    root = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                } catch (Exception e) {
                    Log.w(TAG, "meta.json couldn't be read", e);
                }
            }
            loadedFrom = modified;
        }
        return root;
    }

    private static synchronized void save() {
        File f = file();
        File tmp = new File(f.getParentFile(), "meta.json.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(root().toString(1).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.w(TAG, "meta.json couldn't be written", e);
            return;
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(f);
        }
        loadedFrom = f.lastModified();
    }

    private static synchronized JSONObject project(String scId) {
        JSONObject projects = root().optJSONObject("projects");
        if (projects == null) {
            projects = new JSONObject();
            put(root(), "projects", projects);
        }
        JSONObject p = projects.optJSONObject(scId);
        if (p == null) {
            p = new JSONObject();
            put(projects, scId, p);
        }
        return p;
    }

    private static synchronized JSONObject settings() {
        JSONObject s = root().optJSONObject("settings");
        if (s == null) {
            s = new JSONObject();
            put(root(), "settings", s);
        }
        return s;
    }

    private static void put(JSONObject o, String key, Object value) {
        try {
            o.put(key, value);
        } catch (JSONException ignored) {
        }
    }

    // ------------------------------------------------------------------ generic per-project values

    public static synchronized String getString(String scId, String key, String def) {
        return project(scId).optString(key, def);
    }

    public static synchronized void setString(String scId, String key, @Nullable String value) {
        if (value == null) project(scId).remove(key);
        else put(project(scId), key, value);
        save();
    }

    public static synchronized long getLong(String scId, String key) {
        return project(scId).optLong(key, 0);
    }

    public static synchronized void setLong(String scId, String key, long value) {
        put(project(scId), key, value);
        save();
    }

    public static synchronized boolean getBool(String scId, String key) {
        return project(scId).optBoolean(key, false);
    }

    public static synchronized void setBool(String scId, String key, boolean value) {
        put(project(scId), key, value);
        save();
    }

    /** Forgets everything about a project (deleted for good). */
    public static synchronized void forget(String scId) {
        JSONObject projects = root().optJSONObject("projects");
        if (projects != null && projects.has(scId)) {
            projects.remove(scId);
            save();
        }
    }

    /** The data of a project moves with it (a trashed project restored under a new id). */
    public static synchronized void move(String fromScId, String toScId) {
        if (fromScId.equals(toScId)) return;
        JSONObject projects = root().optJSONObject("projects");
        if (projects == null || !projects.has(fromScId)) return;
        put(projects, toScId, projects.opt(fromScId));
        projects.remove(fromScId);
        save();
    }

    public static synchronized String getSetting(String key, String def) {
        return settings().optString(key, def);
    }

    public static synchronized void setSetting(String key, String value) {
        put(settings(), key, value);
        save();
    }

    // ------------------------------------------------------------------ favorites

    public static boolean isFavorite(String scId) {
        return getBool(scId, "favorite");
    }

    public static void setFavorite(String scId, boolean favorite) {
        setBool(scId, "favorite", favorite);
    }

    // ------------------------------------------------------------------ tags

    public static final class Tag {
        public final String id;
        public final String name;
        public final int color;

        Tag(String id, String name, int color) {
            this.id = id;
            this.name = name;
            this.color = color;
        }
    }

    public static synchronized List<Tag> tags() {
        List<Tag> list = new ArrayList<>();
        JSONArray array = root().optJSONArray("tags");
        if (array == null) return list;
        for (int i = 0; i < array.length(); i++) {
            JSONObject t = array.optJSONObject(i);
            if (t != null) list.add(new Tag(t.optString("id"), t.optString("name"), t.optInt("color", TAG_COLORS[0])));
        }
        return list;
    }

    @Nullable
    public static Tag tag(String id) {
        for (Tag t : tags()) if (t.id.equals(id)) return t;
        return null;
    }

    public static synchronized Tag addTag(String name, int color) {
        JSONArray array = root().optJSONArray("tags");
        if (array == null) {
            array = new JSONArray();
            put(root(), "tags", array);
        }
        String id = UUID.randomUUID().toString().substring(0, 8);
        JSONObject t = new JSONObject();
        put(t, "id", id);
        put(t, "name", name);
        put(t, "color", color);
        array.put(t);
        save();
        return new Tag(id, name, color);
    }

    public static synchronized void updateTag(String id, String name, int color) {
        JSONArray array = root().optJSONArray("tags");
        if (array == null) return;
        for (int i = 0; i < array.length(); i++) {
            JSONObject t = array.optJSONObject(i);
            if (t != null && id.equals(t.optString("id"))) {
                put(t, "name", name);
                put(t, "color", color);
            }
        }
        save();
    }

    public static synchronized void deleteTag(String id) {
        JSONArray array = root().optJSONArray("tags");
        if (array == null) return;
        JSONArray kept = new JSONArray();
        for (int i = 0; i < array.length(); i++) {
            JSONObject t = array.optJSONObject(i);
            if (t != null && !id.equals(t.optString("id"))) kept.put(t);
        }
        put(root(), "tags", kept);
        JSONObject projects = root().optJSONObject("projects");
        if (projects != null) {
            for (java.util.Iterator<String> it = projects.keys(); it.hasNext(); ) {
                JSONObject p = projects.optJSONObject(it.next());
                if (p != null) removeFromArray(p, "tags", id);
            }
        }
        save();
    }

    public static synchronized List<String> projectTags(String scId) {
        List<String> list = new ArrayList<>();
        JSONArray array = project(scId).optJSONArray("tags");
        if (array != null) for (int i = 0; i < array.length(); i++) list.add(array.optString(i));
        return list;
    }

    /** The project's tags that still exist. */
    public static List<Tag> projectTagObjects(String scId) {
        List<Tag> result = new ArrayList<>();
        List<String> ids = projectTags(scId);
        for (Tag t : tags()) if (ids.contains(t.id)) result.add(t);
        return result;
    }

    public static synchronized void setProjectTags(String scId, List<String> tagIds) {
        put(project(scId), "tags", new JSONArray(tagIds));
        save();
    }

    public static synchronized void addProjectTag(String scId, String tagId) {
        List<String> ids = projectTags(scId);
        if (!ids.contains(tagId)) {
            ids.add(tagId);
            setProjectTags(scId, ids);
        }
    }

    private static void removeFromArray(JSONObject o, String key, String value) {
        JSONArray array = o.optJSONArray(key);
        if (array == null) return;
        JSONArray kept = new JSONArray();
        for (int i = 0; i < array.length(); i++) if (!value.equals(array.optString(i))) kept.put(array.optString(i));
        put(o, key, kept);
    }

    // ------------------------------------------------------------------ notes & TODO

    public static String notes(String scId) {
        return getString(scId, "notes", "");
    }

    public static void setNotes(String scId, String notes) {
        setString(scId, "notes", notes);
    }

    public static final class Todo {
        public String text;
        public boolean done;

        public Todo(String text, boolean done) {
            this.text = text;
            this.done = done;
        }
    }

    public static synchronized List<Todo> todos(String scId) {
        List<Todo> list = new ArrayList<>();
        JSONArray array = project(scId).optJSONArray("todos");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject t = array.optJSONObject(i);
                if (t != null) list.add(new Todo(t.optString("text"), t.optBoolean("done")));
            }
        }
        return list;
    }

    public static synchronized void setTodos(String scId, List<Todo> todos) {
        JSONArray array = new JSONArray();
        for (Todo t : todos) {
            JSONObject o = new JSONObject();
            put(o, "text", t.text);
            put(o, "done", t.done);
            array.put(o);
        }
        put(project(scId), "todos", array);
        save();
    }

    /** Open TODO items (shown as a badge). */
    public static int openTodos(String scId) {
        int n = 0;
        for (Todo t : todos(scId)) if (!t.done) n++;
        return n;
    }

    // ------------------------------------------------------------------ activity: opened, built, time spent

    public static void recordOpened(String scId) {
        if (scId == null) return;
        setLong(scId, "lastOpened", System.currentTimeMillis());
    }

    public static synchronized void recordBuild(String scId, boolean success) {
        if (scId == null) return;
        JSONObject p = project(scId);
        long now = System.currentTimeMillis();
        put(p, "lastBuilt", now);
        put(p, "lastBuildOk", success);
        put(p, success ? "buildsOk" : "buildsFailed", p.optLong(success ? "buildsOk" : "buildsFailed") + 1);
        if (success) put(p, "lastBuildOkTime", now);
        save();
    }

    private static final java.util.Map<String, Long> sessionStarts = new java.util.HashMap<>();

    /** The editor of the project is in front (time spent counts from now). */
    public static synchronized void sessionStart(String scId) {
        if (scId != null) sessionStarts.put(scId, System.currentTimeMillis());
    }

    /** The editor went to the background: adds the time since {@link #sessionStart}. */
    public static synchronized void sessionEnd(String scId) {
        if (scId == null) return;
        Long start = sessionStarts.remove(scId);
        if (start == null) return;
        long spent = System.currentTimeMillis() - start;
        // more than 12 hours in one go: the device was left on, don't count it
        if (spent <= 0 || spent > 12L * 3600_000L) return;
        JSONObject p = project(scId);
        put(p, "timeSpent", p.optLong("timeSpent") + spent);
        put(p, "lastEdited", System.currentTimeMillis());
        save();
    }

    /** Last time the project was opened, edited or built. */
    public static long lastActivity(String scId) {
        JSONObject p;
        synchronized (ProjectMeta.class) {
            p = project(scId);
        }
        return Math.max(p.optLong("lastOpened"), Math.max(p.optLong("lastEdited"), p.optLong("lastBuilt")));
    }

    /** Project ids by last activity, most recent first (only projects that were used at least once). */
    public static synchronized List<String> recentProjects(int max) {
        List<String> ids = new ArrayList<>();
        JSONObject projects = root().optJSONObject("projects");
        if (projects == null) return ids;
        for (java.util.Iterator<String> it = projects.keys(); it.hasNext(); ) {
            String id = it.next();
            if (lastActivity(id) > 0) ids.add(id);
        }
        ids.sort((a, b) -> Long.compare(lastActivity(b), lastActivity(a)));
        return ids.size() > max ? new ArrayList<>(ids.subList(0, max)) : ids;
    }

    // ------------------------------------------------------------------ GitHub link

    @Nullable
    public static String githubRepo(String scId) {
        String repo = getString(scId, "githubRepo", "");
        return repo.isEmpty() ? null : repo;
    }

    public static void setGithubRepo(@NonNull String scId, @Nullable String fullName) {
        setString(scId, "githubRepo", fullName);
    }
}
