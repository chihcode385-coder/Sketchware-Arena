package <?package_name?>;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.TrafficStats;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.FrameMetrics;
import android.view.Window;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sketchware "Profiler" agent. It is only added to debug builds of the built-in builder.
 * Sketchware asks it about once a second for the app's CPU, memory, network and frames, and can record the
 * methods that run (CPU recording), list the threads or write a heap dump. Nothing runs until Sketchware asks.
 */
public class SketchProfilerAgent extends ContentProvider {

    public static final String ACTION = "pro.sketchware.action.PROFILE";
    private static final String HOST_AUTHORITY = "<?host_authority?>";
    private static final String TAG = "SketchProfiler";
    private static final int RESULT_OK = 1;
    private static final int RESULT_FAILED = 3;
    private static final int RESULT_NOT_RUNNING = 4;
    private static final long MAX_RECORDING = 120000;
    private static final int MAX_NODES = 200000;

    private static final Object LOCK = new Object();
    private static long startedAt = SystemClock.uptimeMillis();
    private static volatile boolean hadActivity;
    private static WeakReference<Activity> resumed;
    private static volatile boolean foreground;
    private static final List<String[]> events = new ArrayList<String[]>();
    private static volatile long lastSampleAt;
    private static Handler worker;

    private static int frames;
    private static int janky;
    private static float slowest;
    private static Object frameListener;
    private static WeakReference<Window> frameWindow;

    private static Sampler sampler;

    private static volatile long jobId;
    private static volatile String jobName;
    private static volatile String jobState;
    private static volatile String jobError;
    private static volatile long jobBytes;

    @Override
    public boolean onCreate() {
        startedAt = SystemClock.uptimeMillis();
        try {
            Context app = getContext().getApplicationContext();
            if (app instanceof Application) {
                ((Application) app).registerActivityLifecycleCallbacks(new Tracker());
            }
        } catch (Throwable t) {
            Log.e(TAG, "Profiler agent failed to start", t);
        }
        return true;
    }

    private static synchronized Handler worker() {
        if (worker == null) {
            HandlerThread thread = new HandlerThread(TAG);
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        return worker;
    }

    // ------------------------------------------------------------------ requests from Sketchware

    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(final Context context, final Intent intent) {
            if (!ACTION.equals(intent.getAction())) return;
            final Uri uri = intent.getData();
            if (uri == null || !HOST_AUTHORITY.equals(uri.getAuthority())) {
                setResultCode(RESULT_FAILED);
                setResultData("Untrusted sender");
                return;
            }
            final OutputStream out;
            try {
                // only Sketchware can let us write there: proves who asks
                out = context.getContentResolver().openOutputStream(uri, "w");
                if (out == null) throw new java.io.IOException("Cannot write " + uri);
            } catch (Throwable t) {
                setResultCode(RESULT_FAILED);
                setResultData(String.valueOf(t));
                return;
            }
            final String command = intent.getStringExtra("command") == null ? "sample" : intent.getStringExtra("command");
            if (!hadActivity && SystemClock.uptimeMillis() - startedAt < 5000) {
                // the process was only started to answer: the app isn't running, don't leave it running
                closeQuietly(out);
                setResultCode(RESULT_NOT_RUNNING);
                setResultData(null);
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!hadActivity) Process.killProcess(Process.myPid());
                    }
                }, 1500);
                return;
            }
            final Context app = context.getApplicationContext();
            final PendingResult pending = goAsync();
            worker().post(new Runnable() {
                @Override
                public void run() {
                    int code = RESULT_OK;
                    String data = null;
                    boolean keepOpen = false;
                    try {
                        if ("sample".equals(command)) {
                            data = sample().toString();
                        } else if ("threads".equals(command)) {
                            write(out, threads().toString());
                        } else if ("cpu_start".equals(command)) {
                            startRecording(intent.getIntExtra("interval", 5), intent.getBooleanExtra("all", false));
                        } else if ("cpu_stop".equals(command)) {
                            JSONObject profile = stopRecording();
                            if (profile == null) {
                                code = RESULT_FAILED;
                                data = "Not recording";
                            } else {
                                write(out, profile.toString());
                            }
                        } else if ("heap_dump".equals(command)) {
                            startHeapDump(app, out, intent.getLongExtra("job", SystemClock.elapsedRealtime()));
                            keepOpen = true;
                        } else if ("gc".equals(command)) {
                            Runtime.getRuntime().gc();
                            System.runFinalization();
                            Runtime.getRuntime().gc();
                        } else {
                            code = RESULT_FAILED;
                            data = "Unknown command " + command;
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, command + " failed", t);
                        code = RESULT_FAILED;
                        data = String.valueOf(t);
                    } finally {
                        if (!keepOpen) closeQuietly(out);
                    }
                    pending.setResultCode(code);
                    pending.setResultData(data);
                    pending.finish();
                }
            });
        }
    }

    private static void write(OutputStream out, String text) throws Exception {
        out.write(text.getBytes("UTF-8"));
        out.flush();
    }

    private static void closeQuietly(OutputStream out) {
        try {
            out.close();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ live sample

    private static JSONObject sample() throws Exception {
        long now = SystemClock.elapsedRealtime();
        lastSampleAt = now;
        JSONObject o = new JSONObject();
        o.put("t", now);
        o.put("pid", Process.myPid());
        o.put("cores", Runtime.getRuntime().availableProcessors());
        o.put("cpu", processCpuMs());
        o.put("threads", threadCount());
        Runtime runtime = Runtime.getRuntime();
        o.put("heapUsed", (runtime.totalMemory() - runtime.freeMemory()) / 1024);
        o.put("heapMax", runtime.maxMemory() / 1024);

        JSONObject mem = new JSONObject();
        Debug.MemoryInfo info = new Debug.MemoryInfo();
        Debug.getMemoryInfo(info);
        if (Build.VERSION.SDK_INT >= 23) {
            String[][] keys = {{"java", "summary.java-heap"}, {"native", "summary.native-heap"}, {"code", "summary.code"},
                    {"stack", "summary.stack"}, {"graphics", "summary.graphics"}, {"other", "summary.private-other"},
                    {"system", "summary.system"}, {"total", "summary.total-pss"}};
            for (String[] key : keys) mem.put(key[0], parseLong(info.getMemoryStat(key[1])));
            o.put("gc", parseLong(Debug.getRuntimeStat("art.gc.gc-count")));
        } else {
            mem.put("java", info.dalvikPss);
            mem.put("native", info.nativePss);
            mem.put("other", info.otherPss);
            mem.put("total", info.getTotalPss());
        }
        o.put("mem", mem);

        int uid = Process.myUid();
        o.put("rx", TrafficStats.getUidRxBytes(uid));
        o.put("tx", TrafficStats.getUidTxBytes(uid));

        Activity activity = resumed == null ? null : resumed.get();
        o.put("activity", activity == null ? "" : activity.getClass().getSimpleName());
        o.put("foreground", foreground);
        synchronized (LOCK) {
            o.put("framesOn", frameListener != null);
            o.put("frames", frames);
            o.put("janky", janky);
            o.put("slowest", (double) slowest);
            frames = 0;
            janky = 0;
            slowest = 0;
            JSONArray list = new JSONArray();
            for (String[] event : events) {
                JSONArray item = new JSONArray();
                item.put(Long.parseLong(event[0]));
                item.put(event[1]);
                item.put(event[2]);
                list.put(item);
            }
            events.clear();
            o.put("events", list);
        }
        if (frameListener == null && activity != null && foreground && Build.VERSION.SDK_INT >= 24) {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    Activity current = resumed == null ? null : resumed.get();
                    if (current != null && foreground) attachFrames(current);
                }
            });
        }
        o.put("recording", sampler != null && sampler.running);
        if (jobName != null) {
            JSONObject job = new JSONObject();
            job.put("id", jobId);
            job.put("name", jobName);
            job.put("state", jobState);
            job.put("error", jobError == null ? "" : jobError);
            job.put("bytes", jobBytes);
            o.put("job", job);
        }
        return o;
    }

    private static long parseLong(String value) {
        try {
            return value == null ? 0 : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long clockTicks() {
        try {
            long ticks = android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK);
            if (ticks > 0) return ticks;
        } catch (Throwable ignored) {
        }
        return 100;
    }

    /** utime + stime of a /proc/.../stat line, in milliseconds (-1: unknown) */
    private static long cpuMs(String stat) {
        if (stat == null) return -1;
        int close = stat.lastIndexOf(')');
        if (close < 0) return -1;
        String[] fields = stat.substring(close + 2).trim().split(" ");
        if (fields.length < 13) return -1;
        return (parseLong(fields[11]) + parseLong(fields[12])) * 1000 / clockTicks();
    }

    private static long processCpuMs() {
        return cpuMs(readLine("/proc/self/stat"));
    }

    private static String readLine(String path) {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader(path));
            return reader.readLine();
        } catch (Throwable t) {
            return null;
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int threadCount() {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader("/proc/self/status"));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Threads:")) return (int) parseLong(line.substring(8));
            }
        } catch (Throwable ignored) {
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return Thread.activeCount();
    }

    // ------------------------------------------------------------------ frames (Android 7+)

    private static void attachFrames(Activity activity) {
        if (Build.VERSION.SDK_INT < 24) return;
        detachFrames();
        try {
            Window window = activity.getWindow();
            float rate = 60f;
            try {
                rate = activity.getWindowManager().getDefaultDisplay().getRefreshRate();
            } catch (Throwable ignored) {
            }
            final float budget = 1000f / Math.max(rate, 30f) + 0.5f;
            Window.OnFrameMetricsAvailableListener listener = new Window.OnFrameMetricsAvailableListener() {
                @Override
                public void onFrameMetricsAvailable(Window w, FrameMetrics metrics, int dropped) {
                    float ms = metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1000000f;
                    synchronized (LOCK) {
                        frames += 1 + dropped;
                        if (ms > budget) janky++;
                        if (ms > slowest) slowest = ms;
                    }
                    if (SystemClock.elapsedRealtime() - lastSampleAt > 6000) {
                        // Sketchware stopped asking
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            @Override
                            public void run() {
                                detachFrames();
                            }
                        });
                    }
                }
            };
            window.addOnFrameMetricsAvailableListener(listener, worker());
            synchronized (LOCK) {
                frameListener = listener;
                frameWindow = new WeakReference<Window>(window);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Frame metrics: " + t);
        }
    }

    private static void detachFrames() {
        if (Build.VERSION.SDK_INT < 24) return;
        Object listener;
        Window window;
        synchronized (LOCK) {
            listener = frameListener;
            window = frameWindow == null ? null : frameWindow.get();
            frameListener = null;
            frameWindow = null;
        }
        if (listener != null && window != null) {
            try {
                window.removeOnFrameMetricsAvailableListener((Window.OnFrameMetricsAvailableListener) listener);
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ threads

    private static JSONObject threads() throws Exception {
        // CPU time of every thread of the process, by name (the kernel keeps the first 15 characters)
        Map<String, List<long[]>> cpuByName = new HashMap<String, List<long[]>>();
        List<String[]> nativeThreads = new ArrayList<String[]>();
        File[] tasks = new File("/proc/self/task").listFiles();
        if (tasks != null) {
            for (File task : tasks) {
                String stat = readLine(task.getPath() + "/stat");
                if (stat == null) continue;
                int open = stat.indexOf('(');
                int close = stat.lastIndexOf(')');
                if (open < 0 || close < open) continue;
                String name = stat.substring(open + 1, close);
                long ms = cpuMs(stat);
                List<long[]> list = cpuByName.get(name);
                if (list == null) cpuByName.put(name, list = new ArrayList<long[]>());
                list.add(new long[]{ms, parseLong(task.getName()), 0});
            }
        }
        JSONArray array = new JSONArray();
        Thread main = Looper.getMainLooper().getThread();
        for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
            Thread thread = entry.getKey();
            JSONObject o = new JSONObject();
            o.put("name", thread.getName());
            o.put("id", thread.getId());
            o.put("state", String.valueOf(thread.getState()));
            o.put("daemon", thread.isDaemon());
            o.put("priority", thread.getPriority());
            o.put("main", thread == main);
            long cpu = -1;
            String key = thread == main ? null : thread.getName().length() > 15 ? thread.getName().substring(0, 15) : thread.getName();
            List<long[]> list = key == null ? null : cpuByName.get(key);
            if (thread == main) {
                // the main thread's id is the process id
                for (List<long[]> candidates : cpuByName.values()) {
                    for (long[] candidate : candidates) {
                        if (candidate[1] == Process.myPid() && candidate[2] == 0) {
                            cpu = candidate[0];
                            candidate[2] = 1;
                        }
                    }
                }
            } else if (list != null) {
                for (long[] candidate : list) {
                    if (candidate[2] == 0) {
                        cpu = candidate[0];
                        candidate[2] = 1;
                        break;
                    }
                }
            }
            o.put("cpu", cpu);
            JSONArray stack = new JSONArray();
            for (StackTraceElement element : entry.getValue()) {
                JSONArray frame = new JSONArray();
                frame.put(element.getClassName());
                frame.put(element.getMethodName());
                frame.put(element.getFileName() == null ? "" : element.getFileName());
                frame.put(element.getLineNumber());
                stack.put(frame);
            }
            o.put("stack", stack);
            array.put(o);
        }
        // threads without a Java Thread (native / runtime)
        for (Map.Entry<String, List<long[]>> entry : cpuByName.entrySet()) {
            for (long[] candidate : entry.getValue()) {
                if (candidate[2] != 0) continue;
                JSONObject o = new JSONObject();
                o.put("name", entry.getKey());
                o.put("id", candidate[1]);
                o.put("state", "NATIVE");
                o.put("daemon", true);
                o.put("priority", 0);
                o.put("main", false);
                o.put("cpu", candidate[0]);
                o.put("stack", new JSONArray());
                array.put(o);
            }
        }
        JSONObject result = new JSONObject();
        result.put("threads", array);
        result.put("processCpu", processCpuMs());
        return result;
    }

    // ------------------------------------------------------------------ CPU recording (sampled call stacks)

    private static synchronized void startRecording(int interval, boolean allThreads) {
        if (sampler != null) sampler.running = false;
        sampler = new Sampler(Math.max(1, Math.min(interval, 100)), allThreads);
        sampler.start();
    }

    private static JSONObject stopRecording() throws Exception {
        Sampler current;
        synchronized (SketchProfilerAgent.class) {
            current = sampler;
            sampler = null;
        }
        if (current == null) return null;
        current.running = false;
        current.join(2000);
        return current.json();
    }

    private static final class Node {
        final String method;
        String file;
        int line;
        int total;
        int self;
        LinkedHashMap<String, Node> children;

        Node(String method) {
            this.method = method;
        }

        JSONObject json() throws Exception {
            JSONObject o = new JSONObject();
            o.put("m", method);
            if (file != null) o.put("f", file);
            if (line > 0) o.put("l", line);
            o.put("c", total);
            if (self > 0) o.put("s", self);
            if (children != null) {
                JSONArray array = new JSONArray();
                for (Node child : children.values()) array.put(child.json());
                o.put("ch", array);
            }
            return o;
        }
    }

    private static final class Sampler extends Thread {
        final int interval;
        final boolean allThreads;
        volatile boolean running = true;
        final Map<Long, Object[]> trees = new LinkedHashMap<Long, Object[]>();
        long started;
        long ended;
        int samples;
        int nodes;

        Sampler(int interval, boolean allThreads) {
            super("SketchProfilerSampler");
            this.interval = interval;
            this.allThreads = allThreads;
            setDaemon(true);
            setPriority(Thread.MAX_PRIORITY);
        }

        @Override
        public void run() {
            Thread main = Looper.getMainLooper().getThread();
            started = SystemClock.elapsedRealtime();
            try {
                while (running && SystemClock.elapsedRealtime() - started < MAX_RECORDING) {
                    synchronized (this) {
                        if (allThreads) {
                            for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
                                Thread thread = entry.getKey();
                                if (thread == this) continue;
                                add(thread, entry.getValue(), thread == main);
                            }
                        } else {
                            add(main, main.getStackTrace(), true);
                        }
                        samples++;
                    }
                    SystemClock.sleep(interval);
                }
            } catch (Throwable t) {
                Log.e(TAG, "CPU recording stopped", t);
            }
            ended = SystemClock.elapsedRealtime();
            running = false;
        }

        private void add(Thread thread, StackTraceElement[] stack, boolean isMain) {
            Object[] tree = trees.get(thread.getId());
            if (tree == null) {
                tree = new Object[]{thread.getName(), new Node(thread.getName()), isMain};
                trees.put(thread.getId(), tree);
            }
            Node node = (Node) tree[1];
            node.total++;
            for (int i = stack.length - 1; i >= 0; i--) {
                StackTraceElement element = stack[i];
                String key = element.getClassName() + "." + element.getMethodName();
                Node child = node.children == null ? null : node.children.get(key);
                if (child == null) {
                    if (nodes >= MAX_NODES) break;
                    if (node.children == null) node.children = new LinkedHashMap<String, Node>();
                    child = new Node(key);
                    node.children.put(key, child);
                    nodes++;
                }
                child.total++;
                child.file = element.getFileName();
                if (element.getLineNumber() > 0) child.line = element.getLineNumber();
                node = child;
            }
            node.self++;
        }

        synchronized JSONObject json() throws Exception {
            JSONObject o = new JSONObject();
            o.put("interval", interval);
            o.put("mode", allThreads ? "all" : "main");
            o.put("samples", samples);
            o.put("duration", (ended > 0 ? ended : SystemClock.elapsedRealtime()) - started);
            o.put("truncated", nodes >= MAX_NODES);
            JSONArray threads = new JSONArray();
            for (Object[] tree : trees.values()) {
                Node root = (Node) tree[1];
                JSONObject thread = new JSONObject();
                thread.put("name", tree[0]);
                thread.put("main", tree[2]);
                thread.put("samples", root.total);
                thread.put("root", root.json());
                if (Boolean.TRUE.equals(tree[2])) {
                    // main thread first
                    JSONArray reordered = new JSONArray();
                    reordered.put(thread);
                    for (int i = 0; i < threads.length(); i++) reordered.put(threads.get(i));
                    threads = reordered;
                } else {
                    threads.put(thread);
                }
            }
            o.put("threads", threads);
            return o;
        }
    }

    // ------------------------------------------------------------------ heap dump

    private static void startHeapDump(final Context context, final OutputStream out, long id) {
        if ("heap".equals(jobName) && "running".equals(jobState)) {
            closeQuietly(out);
            throw new IllegalStateException("A heap dump is already being written");
        }
        jobId = id;
        jobName = "heap";
        jobState = "running";
        jobError = null;
        jobBytes = 0;
        new Thread(new Runnable() {
            @Override
            public void run() {
                File file = new File(context.getCacheDir(), "sketch-profiler.hprof");
                InputStream in = null;
                try {
                    Runtime.getRuntime().gc();
                    System.runFinalization();
                    Runtime.getRuntime().gc();
                    Debug.dumpHprofData(file.getAbsolutePath());
                    in = new FileInputStream(file);
                    byte[] buffer = new byte[256 * 1024];
                    int n;
                    long total = 0;
                    while ((n = in.read(buffer)) > 0) {
                        out.write(buffer, 0, n);
                        total += n;
                        jobBytes = total;
                    }
                    out.flush();
                    jobState = "done";
                } catch (Throwable t) {
                    Log.e(TAG, "Heap dump failed", t);
                    jobError = String.valueOf(t);
                    jobState = "failed";
                } finally {
                    if (in != null) {
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    closeQuietly(out);
                    file.delete();
                }
            }
        }, "SketchProfilerHeap").start();
    }

    // ------------------------------------------------------------------ activities

    private static void event(Activity activity, String state) {
        synchronized (LOCK) {
            if (events.size() > 200) events.remove(0);
            events.add(new String[]{String.valueOf(SystemClock.elapsedRealtime()), activity.getClass().getSimpleName(), state});
        }
    }

    private static class Tracker implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
            hadActivity = true;
            event(activity, "created");
        }

        @Override
        public void onActivityStarted(Activity activity) {
        }

        @Override
        public void onActivityResumed(Activity activity) {
            resumed = new WeakReference<Activity>(activity);
            foreground = true;
            event(activity, "resumed");
            if (SystemClock.elapsedRealtime() - lastSampleAt < 6000) attachFrames(activity);
        }

        @Override
        public void onActivityPaused(Activity activity) {
            foreground = false;
            event(activity, "paused");
            detachFrames();
        }

        @Override
        public void onActivityStopped(Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
            event(activity, "destroyed");
            if (resumed != null && resumed.get() == activity) resumed = null;
        }
    }

    // ------------------------------------------------------------------ unused ContentProvider API

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
