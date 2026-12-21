package pro.sketchware.inspector;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import pro.sketchware.crash.CrashBlockResolver;

/**
 * Code Inspector: the blocks recorded by the trace of a debug build. The generator puts a call in front of every
 * statement block (see {@link pro.sketchware.crash.BlockLineMap#enableTrace}); the build's block map names the
 * trace ids: {@code "trace": [[file, target, event, blockId, text], …]}.
 */
final class BlockTrace {

    /** One block that ran. */
    static final class Entry {
        long seq;
        long time;
        String file;
        String target;
        String event;
        String blockId;
        String text;

        boolean sameEvent(Entry other) {
            return file.equals(other.file) && target.equals(other.target) && event.equals(other.event);
        }
    }

    /** One run of an event: the blocks that ran, in order. */
    static final class Run {
        final Entry first;
        final List<Entry> entries = new ArrayList<>();
        final Set<String> ran = new LinkedHashSet<>();

        Run(Entry first) {
            this.first = first;
            add(first);
        }

        void add(Entry e) {
            if (entries.size() < 2000) entries.add(e);
            ran.add(e.blockId);
        }

        Entry last() {
            return entries.get(entries.size() - 1);
        }

        String javaName() {
            return first.file;
        }

        String target() {
            return first.target;
        }

        String event() {
            return first.event;
        }

        long start() {
            return first.time;
        }
    }

    final long token;
    private final JSONArray trace;
    private final Map<String, Set<String>> traceable = new HashMap<>();

    private BlockTrace(long token, JSONArray trace) {
        this.token = token;
        this.trace = trace;
        for (int i = 0; i < trace.length(); i++) {
            JSONArray t = trace.optJSONArray(i);
            if (t == null) continue;
            String key = t.optString(0) + "|" + t.optString(1) + "|" + t.optString(2);
            Set<String> set = traceable.get(key);
            if (set == null) traceable.put(key, set = new LinkedHashSet<>());
            set.add(t.optString(3));
        }
    }

    /** The trace names of the project's last debug build, or null if it has none. */
    @Nullable
    static BlockTrace load(@Nullable String scId) {
        if (scId == null) return null;
        JSONObject map = CrashBlockResolver.loadMap(scId);
        JSONArray trace = map == null ? null : map.optJSONArray("trace");
        if (trace == null || trace.length() == 0) return null;
        return new BlockTrace(map.optLong("trace_token", -1), trace);
    }

    @Nullable
    Entry decode(int id, long seq, long time) {
        JSONArray t = trace.optJSONArray(id);
        if (t == null) return null;
        Entry e = new Entry();
        e.seq = seq;
        e.time = time;
        e.file = t.optString(0);
        e.target = t.optString(1);
        e.event = t.optString(2);
        // the generator names onCreate's blocks after initializeLogic
        if (e.event.equals("initializeLogic")) e.target = "onCreate";
        e.blockId = t.optString(3);
        e.text = t.optString(4);
        return e;
    }

    /** blocks of the event that have a trace call (so not running means skipped) */
    Set<String> traceable(String javaName, String target, String event) {
        Set<String> set = traceable.get(javaName + "|" + target + "|" + event);
        if (set == null && event.equals("initializeLogic")) {
            set = traceable.get(javaName + "|initializeLogic|initializeLogic");
        }
        return set == null ? new LinkedHashSet<>() : set;
    }

    Set<String> skipped(Run run) {
        Set<String> set = new LinkedHashSet<>(traceable(run.javaName(), run.target(), run.event()));
        set.removeAll(run.ran);
        return set;
    }

    /**
     * Groups the blocks into runs of events. A More Block called from an event is its own run and the event goes on
     * after it; the first block of an event running again starts a new run.
     */
    static final class Grouper {
        private static final long PAUSE = 1500;
        private static final int MAX_RUNS = 300;
        private final List<Run> open = new ArrayList<>();
        private long lastTime;

        void reset() {
            open.clear();
            lastTime = 0;
        }

        void add(Entry e, List<Run> runs) {
            if (!open.isEmpty() && e.time - lastTime > PAUSE) open.clear();
            lastTime = e.time;
            for (int i = open.size() - 1; i >= 0; i--) {
                Run run = open.get(i);
                if (!run.first.sameEvent(e)) continue;
                while (open.size() > i + 1) open.remove(open.size() - 1);
                if (run.first.blockId.equals(e.blockId)) {
                    open.remove(i);
                    break;
                }
                run.add(e);
                return;
            }
            Run run = new Run(e);
            runs.add(run);
            open.add(run);
            while (runs.size() > MAX_RUNS) {
                open.remove(runs.remove(0));
            }
        }
    }
}
