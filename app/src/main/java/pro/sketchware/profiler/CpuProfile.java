package pro.sketchware.profiler;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A CPU recording: the call stacks sampled in the app, as a tree per thread. */
public final class CpuProfile {

    public int interval;
    public String mode = "main";
    public int samples;
    public long duration;
    public boolean truncated;
    public final List<ThreadProfile> threads = new ArrayList<>();

    public static final class ThreadProfile {
        public String name = "";
        public boolean main;
        public int samples;
        public Node root;
    }

    public static final class Node {
        /** "package.Class.method" (the root: the thread's name) */
        public String method = "";
        @Nullable
        public String file;
        public int line;
        public int total;
        public int self;
        public int depth;
        @Nullable
        public Node parent;
        public final List<Node> children = new ArrayList<>();

        public String className() {
            int dot = method.lastIndexOf('.');
            return dot > 0 ? method.substring(0, dot) : method;
        }

        /** "Class.method" without the package */
        public String shortName() {
            return shortName(method);
        }

        public static String shortName(String method) {
            int dot = method.lastIndexOf('.');
            if (dot <= 0) return method;
            int previous = method.lastIndexOf('.', dot - 1);
            return previous >= 0 ? method.substring(previous + 1) : method;
        }
    }

    /** A method with its time over the whole tree (for the bottom-up list). */
    public static final class MethodStat {
        public String method;
        @Nullable
        public String file;
        public int line;
        public int self;
        public int total;
    }

    public static CpuProfile read(File file) throws Exception {
        String text;
        try (InputStream in = new FileInputStream(file)) {
            text = new String(AppProfiler.readAll(in), StandardCharsets.UTF_8);
        }
        JSONObject o = new JSONObject(text);
        CpuProfile profile = new CpuProfile();
        profile.interval = o.optInt("interval");
        profile.mode = o.optString("mode", "main");
        profile.samples = o.optInt("samples");
        profile.duration = o.optLong("duration");
        profile.truncated = o.optBoolean("truncated");
        JSONArray threads = o.optJSONArray("threads");
        if (threads != null) {
            for (int i = 0; i < threads.length(); i++) {
                JSONObject t = threads.getJSONObject(i);
                ThreadProfile thread = new ThreadProfile();
                thread.name = t.optString("name");
                thread.main = t.optBoolean("main");
                thread.samples = t.optInt("samples");
                thread.root = node(t.getJSONObject("root"), null, 0);
                if (thread.root.total > 0) profile.threads.add(thread);
            }
        }
        // busiest threads first (the main thread stays first)
        Collections.sort(profile.threads, (a, b) -> a.main != b.main ? (a.main ? -1 : 1) : busy(b) - busy(a));
        return profile;
    }

    /** samples in which the thread was doing something (not parked / waiting) */
    private static int busy(ThreadProfile thread) {
        int idle = 0;
        for (Node child : thread.root.children) idle += idleSamples(child);
        return thread.root.total - idle;
    }

    private static int idleSamples(Node node) {
        if (node.children.isEmpty()) return isIdle(node.method) ? node.self : 0;
        int sum = isIdle(node.method) ? node.self : 0;
        for (Node child : node.children) sum += idleSamples(child);
        return sum;
    }

    /** Methods a thread sits in when it has nothing to do. */
    public static boolean isIdle(String method) {
        return method.endsWith("MessageQueue.nativePollOnce") || method.equals("java.lang.Object.wait")
                || method.equals("sun.misc.Unsafe.park") || method.equals("jdk.internal.misc.Unsafe.park")
                || method.equals("java.lang.Thread.sleep") || method.endsWith(".epoll_wait")
                || method.equals("java.net.PlainSocketImpl.socketAccept") || method.endsWith("Daemons$Daemon.run")
                || method.equals("java.lang.VMThread.sleep") || method.endsWith("Object.wait0");
    }

    private static Node node(JSONObject o, @Nullable Node parent, int depth) throws Exception {
        Node node = new Node();
        node.method = o.optString("m");
        node.file = o.has("f") ? o.optString("f") : null;
        node.line = o.optInt("l");
        node.total = o.optInt("c");
        node.self = o.optInt("s");
        node.parent = parent;
        node.depth = depth;
        JSONArray children = o.optJSONArray("ch");
        if (children != null) {
            for (int i = 0; i < children.length(); i++) node.children.add(node(children.getJSONObject(i), node, depth + 1));
            Collections.sort(node.children, (a, b) -> b.total - a.total);
        }
        return node;
    }

    /** milliseconds of one sample (the real interval, slower than asked when many threads are sampled) */
    public float msPerSample() {
        return samples > 0 ? duration / (float) samples : interval;
    }

    /** Every method of the tree: its own time and its total time (counted once when it calls itself). */
    public static List<MethodStat> bottomUp(Node root) {
        Map<String, MethodStat> stats = new HashMap<>();
        Map<String, Integer> onPath = new HashMap<>();
        for (Node child : root.children) collect(child, stats, onPath);
        List<MethodStat> list = new ArrayList<>(stats.values());
        Collections.sort(list, (a, b) -> b.self != a.self ? b.self - a.self : b.total - a.total);
        return list;
    }

    private static void collect(Node node, Map<String, MethodStat> stats, Map<String, Integer> onPath) {
        MethodStat stat = stats.get(node.method);
        if (stat == null) {
            stat = new MethodStat();
            stat.method = node.method;
            stats.put(node.method, stat);
        }
        if (stat.file == null && node.file != null) {
            stat.file = node.file;
            stat.line = node.line;
        }
        stat.self += node.self;
        Integer count = onPath.get(node.method);
        if (count == null || count == 0) stat.total += node.total;
        onPath.put(node.method, count == null ? 1 : count + 1);
        for (Node child : node.children) collect(child, stats, onPath);
        onPath.put(node.method, onPath.get(node.method) - 1);
    }

    /** The busiest path from the root (to open the top-down tree on it). */
    public static List<Node> hotPath(Node root) {
        List<Node> path = new ArrayList<>();
        Node node = root;
        while (!node.children.isEmpty()) {
            Node next = node.children.get(0);
            if (next.total * 10 < root.total) break;
            path.add(next);
            node = next;
        }
        return path;
    }
}
