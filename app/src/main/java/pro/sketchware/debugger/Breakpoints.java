package pro.sketchware.debugger;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The breakpoints of each project: class (binary top-level name, e.g. com.my.app.MainActivity) → 1-based lines.
 * Kept across restarts; listeners hear about every change (main thread).
 */
public final class Breakpoints {

    public interface Listener {
        /** @param fqcn the class whose lines changed, or null for "all of the project" */
        void onBreakpointsChanged(String scId, String fqcn);
    }

    private static Breakpoints instance;
    private final SharedPreferences prefs;
    private final Map<String, Map<String, TreeSet<Integer>>> cache = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    private Breakpoints(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("debugger_breakpoints", Context.MODE_PRIVATE);
    }

    public static synchronized Breakpoints get(Context context) {
        if (instance == null) instance = new Breakpoints(context);
        return instance;
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    /** A copy: class → lines. */
    public synchronized Map<String, Set<Integer>> of(String scId) {
        Map<String, Set<Integer>> out = new LinkedHashMap<>();
        for (Map.Entry<String, TreeSet<Integer>> e : load(scId).entrySet()) out.put(e.getKey(), new TreeSet<>(e.getValue()));
        return out;
    }

    public synchronized Set<Integer> lines(String scId, String fqcn) {
        TreeSet<Integer> lines = load(scId).get(fqcn);
        return lines == null ? Collections.emptySet() : new TreeSet<>(lines);
    }

    public synchronized int count(String scId) {
        int n = 0;
        for (TreeSet<Integer> lines : load(scId).values()) n += lines.size();
        return n;
    }

    /** @return true when the line now has a breakpoint */
    public boolean toggle(String scId, String fqcn, int line) {
        boolean added;
        synchronized (this) {
            Map<String, TreeSet<Integer>> project = load(scId);
            TreeSet<Integer> lines = project.get(fqcn);
            if (lines == null) {
                lines = new TreeSet<>();
                project.put(fqcn, lines);
            }
            added = lines.add(line);
            if (!added) lines.remove(line);
            if (lines.isEmpty()) project.remove(fqcn);
            save(scId);
        }
        changed(scId, fqcn);
        return added;
    }

    public void set(String scId, String fqcn, Set<Integer> lines) {
        synchronized (this) {
            Map<String, TreeSet<Integer>> project = load(scId);
            TreeSet<Integer> old = project.get(fqcn);
            if (old == null ? lines.isEmpty() : old.equals(lines)) return;
            if (lines.isEmpty()) project.remove(fqcn);
            else project.put(fqcn, new TreeSet<>(lines));
            save(scId);
        }
        changed(scId, fqcn);
    }

    public void clear(String scId) {
        synchronized (this) {
            load(scId).clear();
            save(scId);
        }
        changed(scId, null);
    }

    private void changed(String scId, String fqcn) {
        Runnable r = () -> {
            for (Listener l : listeners) l.onBreakpointsChanged(scId, fqcn);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else main.post(r);
    }

    private Map<String, TreeSet<Integer>> load(String scId) {
        Map<String, TreeSet<Integer>> project = cache.get(scId);
        if (project != null) return project;
        project = new LinkedHashMap<>();
        try {
            JSONObject json = new JSONObject(prefs.getString(scId, "{}"));
            JSONArray names = json.names();
            for (int i = 0; names != null && i < names.length(); i++) {
                String fqcn = names.getString(i);
                JSONArray arr = json.getJSONArray(fqcn);
                TreeSet<Integer> lines = new TreeSet<>();
                for (int k = 0; k < arr.length(); k++) lines.add(arr.getInt(k));
                if (!lines.isEmpty()) project.put(fqcn, lines);
            }
        } catch (Exception ignored) {
        }
        cache.put(scId, project);
        return project;
    }

    private void save(String scId) {
        try {
            JSONObject json = new JSONObject();
            for (Map.Entry<String, TreeSet<Integer>> e : load(scId).entrySet()) {
                JSONArray arr = new JSONArray();
                for (int line : e.getValue()) arr.put(line);
                json.put(e.getKey(), arr);
            }
            prefs.edit().putString(scId, json.toString()).apply();
        } catch (Exception ignored) {
        }
    }
}
