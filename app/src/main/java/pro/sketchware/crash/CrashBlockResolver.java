package pro.sketchware.crash;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.utility.FileUtil;

/**
 * Sketchware-side lookup of a stack trace in the block line map of the last debug build
 * (same logic as the generated DebugActivity), used by the crash → block screen, Logcat, etc.
 */
public final class CrashBlockResolver {

    private static final Pattern FRAME = Pattern.compile("\\(([A-Za-z0-9_$]+\\.(?:java|kt)):(\\d+)\\)");

    private CrashBlockResolver() {
    }

    public static final class Location {
        public String scId;
        public String javaName;
        public String target;
        public String event;
        public String blockId;
        public String blockText;
        public int line;

        /** "the onClick event of button1", "the More Block calc", "the onCreate event"… */
        public String describeEvent() {
            return CrashBlockResolver.describeEvent(target, event);
        }
    }

    public static String describeEvent(String target, String event) {
        if ("moreBlock".equals(event)) return "the More Block " + target;
        if ("initializeLogic".equals(event)) return "the onCreate event";
        if ("onBindCustomView".equals(event)) return "onBindCustomView of " + target;
        if (target.equals(event)) return "the " + event + " event";
        return "the " + event + " event of " + target;
    }

    private static String cachedPath;
    private static long cachedModified;
    private static JSONObject cachedMap;

    @Nullable
    public static synchronized JSONObject loadMap(String scId) {
        File f = new File(a.a.a.wq.d(scId), BlockLineMap.FILE_NAME);
        if (!f.isFile()) return null;
        if (f.getAbsolutePath().equals(cachedPath) && f.lastModified() == cachedModified) return cachedMap;
        try {
            cachedMap = new JSONObject(FileUtil.readFile(f.getAbsolutePath()));
            cachedPath = f.getAbsolutePath();
            cachedModified = f.lastModified();
            return cachedMap;
        } catch (Exception e) {
            return null;
        }
    }

    /** Resolves the first "File.java:line" frame of a single log line, or null. */
    @Nullable
    public static Location resolveLine(String scId, String logLine) {
        if (scId == null || logLine == null || (logLine.indexOf(".java:") < 0 && logLine.indexOf(".kt:") < 0)) return null;
        Matcher m = FRAME.matcher(logLine);
        while (m.find()) {
            Location loc = resolve(scId, m.group(1), Integer.parseInt(m.group(2)));
            if (loc != null) return loc;
        }
        return null;
    }

    /** Opens the project in Sketchware with the block of {@code loc} highlighted. */
    public static void open(android.content.Context context, Location loc, @Nullable String error) {
        context.startActivity(new android.content.Intent(context, OpenBlockActivity.class)
                .putExtra("sc_id", loc.scId)
                .putExtra("java", loc.javaName)
                .putExtra("target", loc.target)
                .putExtra("event", loc.event)
                .putExtra("block", loc.blockId)
                .putExtra("block_text", loc.blockText)
                .putExtra("error", error));
    }

    /** Resolves the first frame of {@code trace} (deepest "Caused by" first) that maps to a block. */
    @Nullable
    public static Location resolve(String scId, String trace) {
        JSONObject map = loadMap(scId);
        if (map == null || trace == null) return null;
        JSONObject files = map.optJSONObject("files");
        if (files == null) return null;
        String[] sections = trace.split("\nCaused by: ");
        for (int s = sections.length - 1; s >= 0; s--) {
            Matcher m = FRAME.matcher(sections[s]);
            while (m.find()) {
                String key = BlockLineMap.mapKey(m.group(1));
                JSONObject file = files.optJSONObject(key);
                if (file == null) continue;
                Location loc = lookup(file, Integer.parseInt(m.group(2)));
                if (loc == null) continue;
                loc.scId = scId;
                loc.javaName = key;
                return loc;
            }
        }
        return null;
    }

    /** Resolves a single "File.java:line" position. */
    @Nullable
    public static Location resolve(String scId, String javaName, int line) {
        javaName = BlockLineMap.mapKey(javaName);
        JSONObject map = loadMap(scId);
        if (map == null) return null;
        JSONObject files = map.optJSONObject("files");
        JSONObject file = files == null ? null : files.optJSONObject(javaName);
        if (file == null) return null;
        Location loc = lookup(file, line);
        if (loc != null) {
            loc.scId = scId;
            loc.javaName = javaName;
        }
        return loc;
    }

    @Nullable
    static Location lookup(JSONObject file, int line) {
        JSONArray events = file.optJSONArray("events");
        JSONArray blocks = file.optJSONArray("blocks");
        if (events == null || blocks == null) return null;
        int event = -1;
        int eventStart = -1;
        for (int i = 0; i < events.length(); i++) {
            JSONArray e = events.optJSONArray(i);
            if (e == null) continue;
            int start = e.optInt(0);
            int end = e.optInt(1);
            if (start <= line && line <= end && start > eventStart) {
                event = i;
                eventStart = start;
            }
        }
        if (event < 0) return null;
        JSONArray best = null;
        for (int i = 0; i < blocks.length(); i++) {
            JSONArray b = blocks.optJSONArray(i);
            if (b == null || b.optInt(1) != event) continue;
            int blockLine = b.optInt(0);
            if (blockLine <= line && (best == null || blockLine >= best.optInt(0))) best = b;
        }
        if (best == null) return null;
        JSONArray e = events.optJSONArray(event);
        Location loc = new Location();
        loc.target = e.optString(2);
        loc.event = e.optString(3);
        loc.blockId = best.optString(2);
        loc.blockText = best.optString(3);
        loc.line = line;
        return loc;
    }
}
