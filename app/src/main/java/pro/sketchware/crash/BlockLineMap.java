package pro.sketchware.crash;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps lines of the generated Java files back to the blocks that produced them, so a crash
 * ({@code at com.my.app.MainActivity$3.onClick(MainActivity.java:182)}) can be shown as
 * "error in block X inside the onClick event of button1" and the block can be opened.
 * <p>
 * How it works: while a debug build generates the sources, {@link a.a.a.Fx} appends an invisible
 * marker comment ({@code /*@swb:N*}{@code /}) to the first line of every statement block and an end
 * marker to the last line of every event. {@link #process} records the line of each marker and
 * removes them, so the compiled code is byte-for-byte the code that would be generated without
 * markers. Markers are only emitted on the thread that called {@link #begin}, i.e. never for the
 * source viewer, exports or Android Studio projects.
 * <p>
 * The map is stored as JSON in the APK ({@link #ASSET}) and next to the build:
 * <pre>
 * { "sc_id": "601", "files": { "MainActivity.java": {
 *     "events": [[startLine, endLine, "button1", "onClick"], ...],
 *     "blocks": [[line, eventIndex, "12", "textview1 setText \"Hi\""], ...] } } }
 * </pre>
 */
public final class BlockLineMap {

    public static final String ASSET = "sketchware/blockmap.json";
    public static final String FILE_NAME = "sketchware_blockmap.json";
    private static final Pattern MARKER = Pattern.compile("/\\*@sw([be]):(\\d+)\\*/");
    private static final ThreadLocal<Session> SESSION = new ThreadLocal<>();

    private BlockLineMap() {
    }

    private static final class Event {
        final String target;
        final String event;

        Event(String target, String event) {
            this.target = target;
            this.event = event;
        }
    }

    private static final class Block {
        final int event;
        final String blockId;
        final String text;

        Block(int event, String blockId, String text) {
            this.event = event;
            this.blockId = blockId;
            this.text = text;
        }
    }

    private static final class Session {
        final String scId;
        final List<Event> events = new ArrayList<>();
        final List<Block> blocks = new ArrayList<>();
        final Map<String, JSONObject> files = new LinkedHashMap<>();

        Session(String scId) {
            this.scId = scId;
        }
    }

    /** Starts recording on the current thread. */
    public static void begin(String scId) {
        SESSION.set(new Session(scId));
    }

    /** Stops recording; returns the map, or null if nothing was recorded. */
    @Nullable
    public static JSONObject end() {
        Session s = SESSION.get();
        SESSION.remove();
        if (s == null || s.files.isEmpty()) return null;
        try {
            JSONObject files = new JSONObject();
            for (Map.Entry<String, JSONObject> e : s.files.entrySet()) files.put(e.getKey(), e.getValue());
            return new JSONObject().put("sc_id", s.scId).put("version", 1).put("files", files);
        } catch (JSONException e) {
            return null;
        }
    }

    public static boolean isActive() {
        return SESSION.get() != null;
    }

    /** @return an event id for {@link #blockMarker}/{@link #endMarker}, or -1 if not recording */
    public static int startEvent(@Nullable String target, @Nullable String event) {
        Session s = SESSION.get();
        if (s == null || target == null || event == null) return -1;
        s.events.add(new Event(target, event));
        return s.events.size() - 1;
    }

    public static String blockMarker(int eventId, String blockId, String text) {
        Session s = SESSION.get();
        if (s == null || eventId < 0) return "";
        s.blocks.add(new Block(eventId, blockId, text.length() > 160 ? text.substring(0, 157) + "…" : text));
        return "/*@swb:" + (s.blocks.size() - 1) + "*/";
    }

    public static String endMarker(int eventId) {
        if (SESSION.get() == null || eventId < 0) return "";
        return "/*@swe:" + eventId + "*/";
    }

    /** Appends {@code marker} to the first line of {@code code}. */
    public static String markFirstLine(String code, String marker) {
        if (marker.isEmpty() || code.isEmpty()) return code;
        int nl = code.indexOf('\n');
        if (nl < 0) return code + marker;
        int end = nl > 0 && code.charAt(nl - 1) == '\r' ? nl - 1 : nl;
        return code.substring(0, end) + marker + code.substring(end);
    }

    /** Removes all markers (for code that is inspected before {@link #process}). */
    public static String strip(String code) {
        if (code.indexOf("/*@sw") < 0) return code;
        return MARKER.matcher(code).replaceAll("");
    }

    /** Records the marker lines of a generated file and returns the file without markers. */
    public static String process(String fileName, String code) {
        Session s = SESSION.get();
        if (code.indexOf("/*@sw") < 0) return code;
        if (s == null || !fileName.endsWith(".java")) return strip(code);

        Map<Integer, int[]> eventRanges = new LinkedHashMap<>(); // event -> [start, end]
        List<int[]> blockLines = new ArrayList<>(); // [line, blockIndex]
        StringBuilder out = new StringBuilder(code.length());
        int line = 1;
        int start = 0;
        while (start <= code.length()) {
            int nl = code.indexOf('\n', start);
            String text = nl < 0 ? code.substring(start) : code.substring(start, nl);
            if (text.contains("/*@sw")) {
                Matcher m = MARKER.matcher(text);
                while (m.find()) {
                    int id = Integer.parseInt(m.group(2));
                    if ("b".equals(m.group(1))) {
                        if (id < s.blocks.size()) {
                            blockLines.add(new int[]{line, id});
                            int ev = s.blocks.get(id).event;
                            int[] range = eventRanges.get(ev);
                            if (range == null) eventRanges.put(ev, new int[]{line, line});
                            else range[0] = Math.min(range[0], line);
                        }
                    } else {
                        int[] range = eventRanges.get(id);
                        if (range == null) eventRanges.put(id, new int[]{line, line});
                        else range[1] = Math.max(range[1], line);
                    }
                }
                text = m.reset().replaceAll("");
            }
            out.append(text);
            if (nl < 0) break;
            out.append('\n');
            start = nl + 1;
            line++;
        }

        try {
            JSONArray events = new JSONArray();
            Map<Integer, Integer> eventIndex = new LinkedHashMap<>();
            for (Map.Entry<Integer, int[]> e : eventRanges.entrySet()) {
                Event ev = s.events.get(e.getKey());
                int[] r = e.getValue();
                eventIndex.put(e.getKey(), events.length());
                events.put(new JSONArray().put(r[0]).put(Math.max(r[0], r[1])).put(ev.target).put(ev.event));
            }
            JSONArray blocks = new JSONArray();
            for (int[] bl : blockLines) {
                Block b = s.blocks.get(bl[1]);
                Integer idx = eventIndex.get(b.event);
                if (idx == null) continue;
                blocks.put(new JSONArray().put(bl[0]).put(idx).put(b.blockId).put(b.text));
            }
            if (blocks.length() > 0) {
                s.files.put(fileName, new JSONObject().put("events", events).put("blocks", blocks));
            }
        } catch (JSONException ignored) {
        }
        return out.toString();
    }
}
