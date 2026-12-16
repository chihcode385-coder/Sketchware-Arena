package pro.sketchware.profiler;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** The samples of the running app received so far (one a second), with the rates worked out from them. */
public final class ProfilerSession {

    public static final int MAX_SAMPLES = 900;

    public static final class Sample {
        public long time;
        /** % of all CPU cores */
        public float cpu;
        public int threads;
        /** MB */
        public float java, nativeHeap, graphics, stack, code, other, total;
        public float heapUsed, heapMax;
        /** KB/s */
        public float rx, tx;
        public int frames, janky;
        public float slowest;
        public boolean framesOn;
        public boolean gc;
        public String activity = "";
        public boolean foreground;
        /** [activity, state] that happened since the previous sample */
        public final List<String[]> events = new ArrayList<>();
    }

    public static final class Job {
        public long id;
        public String name = "";
        public String state = "";
        public String error = "";
        public long bytes;
    }

    public final List<Sample> samples = new ArrayList<>();
    public int pid;
    public boolean recording;
    @Nullable
    public Job job;
    private long lastCpu = -1, lastTime, lastRx = -1, lastTx = -1, lastGc = -1;

    public void clear() {
        samples.clear();
        lastCpu = -1;
        lastRx = -1;
        lastTx = -1;
        lastGc = -1;
    }

    /** Adds the agent's answer to "sample"; returns it. */
    public Sample add(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        int newPid = o.optInt("pid");
        if (newPid != pid) {
            // the app was started again: rates start over
            pid = newPid;
            lastCpu = -1;
            lastRx = -1;
            lastTx = -1;
            lastGc = -1;
        }
        Sample s = new Sample();
        s.time = o.optLong("t");
        long cpu = o.optLong("cpu", -1);
        int cores = Math.max(1, o.optInt("cores", 1));
        if (lastCpu >= 0 && cpu >= lastCpu && s.time > lastTime) {
            s.cpu = Math.min(100f, (cpu - lastCpu) * 100f / ((s.time - lastTime) * (float) cores));
        }
        float seconds = lastTime > 0 && s.time > lastTime ? (s.time - lastTime) / 1000f : 1f;
        lastCpu = cpu;
        s.threads = o.optInt("threads");
        JSONObject mem = o.optJSONObject("mem");
        if (mem != null) {
            s.java = mem.optLong("java") / 1024f;
            s.nativeHeap = mem.optLong("native") / 1024f;
            s.graphics = mem.optLong("graphics") / 1024f;
            s.stack = mem.optLong("stack") / 1024f;
            s.code = mem.optLong("code") / 1024f;
            s.other = (mem.optLong("other") + mem.optLong("system")) / 1024f;
            s.total = mem.optLong("total") / 1024f;
        }
        s.heapUsed = o.optLong("heapUsed") / 1024f;
        s.heapMax = o.optLong("heapMax") / 1024f;
        long rx = o.optLong("rx", -1), tx = o.optLong("tx", -1);
        if (lastRx >= 0 && rx >= lastRx) s.rx = (rx - lastRx) / 1024f / seconds;
        if (lastTx >= 0 && tx >= lastTx) s.tx = (tx - lastTx) / 1024f / seconds;
        lastRx = rx;
        lastTx = tx;
        long gc = o.optLong("gc", -1);
        s.gc = lastGc >= 0 && gc > lastGc;
        lastGc = gc;
        lastTime = s.time;
        s.framesOn = o.optBoolean("framesOn");
        s.frames = o.optInt("frames");
        s.janky = o.optInt("janky");
        s.slowest = (float) o.optDouble("slowest", 0);
        s.activity = o.optString("activity");
        s.foreground = o.optBoolean("foreground");
        JSONArray events = o.optJSONArray("events");
        if (events != null) {
            for (int i = 0; i < events.length(); i++) {
                JSONArray event = events.optJSONArray(i);
                if (event != null) s.events.add(new String[]{event.optString(1), event.optString(2)});
            }
        }
        recording = o.optBoolean("recording");
        JSONObject job = o.optJSONObject("job");
        if (job != null) {
            Job j = new Job();
            j.id = job.optLong("id");
            j.name = job.optString("name");
            j.state = job.optString("state");
            j.error = job.optString("error");
            j.bytes = job.optLong("bytes");
            this.job = j;
        } else {
            this.job = null;
        }
        samples.add(s);
        while (samples.size() > MAX_SAMPLES) samples.remove(0);
        return s;
    }

    @Nullable
    public Sample last() {
        return samples.isEmpty() ? null : samples.get(samples.size() - 1);
    }
}
