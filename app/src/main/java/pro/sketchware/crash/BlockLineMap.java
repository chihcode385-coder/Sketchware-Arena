package pro.sketchware.crash;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        /** a trace call may be put in front of it (not code blocks such as "add source directly") */
        final boolean traceable;

        Block(int event, String blockId, String text, boolean traceable) {
            this.event = event;
            this.blockId = blockId;
            this.text = text;
            this.traceable = traceable;
        }
    }

    private static final class Session {
        final String scId;
        final List<Event> events = new ArrayList<>();
        final List<Block> blocks = new ArrayList<>();
        final Map<String, JSONObject> files = new LinkedHashMap<>();
        /** Code Inspector trace: class of the generated recorder, or null when off */
        String traceClass;
        long traceToken;
        /** trace id -> [file, target, event, blockId, text] */
        final JSONArray trace = new JSONArray();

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
            JSONObject map = new JSONObject().put("sc_id", s.scId).put("version", 1).put("files", files);
            if (s.trace.length() > 0) map.put("trace", s.trace).put("trace_token", s.traceToken);
            return map;
        } catch (JSONException e) {
            return null;
        }
    }

    public static boolean isActive() {
        return SESSION.get() != null;
    }

    // ------------------------------------------------------------------ Code Inspector trace

    /** Name of the class the generator adds to debug builds that record which blocks ran. */
    public static final String TRACE_CLASS = "SketchTrace";

    /**
     * Code Inspector: while recording, {@link #process} also puts a call that records the block in front of the
     * first line of every statement block (on the same line, so line numbers and the crash map don't change).
     */
    public static void enableTrace(String packageName) {
        Session s = SESSION.get();
        if (s == null || packageName == null || packageName.isEmpty()) return;
        s.traceClass = packageName + "." + TRACE_CLASS;
        s.traceToken = (new java.util.Random().nextLong() & 0x000FFFFFFFFFFFFFL) | 1L;
    }

    /** @return true if {@link #process} added trace calls, so the {@link #traceSource} class must be added */
    public static boolean hasTrace() {
        Session s = SESSION.get();
        return s != null && s.trace.length() > 0;
    }

    /** Source of the recorder class called by the trace calls. */
    public static String traceSource(String packageName) {
        Session s = SESSION.get();
        long token = s == null ? 0 : s.traceToken;
        return "package " + packageName + ";\n\n"
                + "/** Sketchware Arena (debug builds only): which blocks ran, read by the Code Inspector. Generated. */\n"
                + "public final class " + TRACE_CLASS + " {\n"
                + "    public static final long TOKEN = " + token + "L;\n"
                + "    private static final int SIZE = 4096;\n"
                + "    private static final int[] IDS = new int[SIZE];\n"
                + "    private static final long[] TIMES = new long[SIZE];\n"
                + "    private static long count;\n\n"
                + "    private " + TRACE_CLASS + "() {\n    }\n\n"
                + "    public static void t(int id) {\n"
                + "        long now = System.currentTimeMillis();\n"
                + "        synchronized (IDS) {\n"
                + "            int i = (int) (count % SIZE);\n"
                + "            IDS[i] = id;\n"
                + "            TIMES[i] = now;\n"
                + "            count++;\n"
                + "        }\n"
                + "    }\n\n"
                + "    /** JSON of the entries from {@code since} on ([seq, id, time]); none if since < 0. */\n"
                + "    public static String read(long since) {\n"
                + "        StringBuilder sb = new StringBuilder(256);\n"
                + "        synchronized (IDS) {\n"
                + "            long first = Math.max(0, count - SIZE);\n"
                + "            sb.append(\"{\\\"token\\\":\").append(TOKEN).append(\",\\\"count\\\":\").append(count)\n"
                + "                    .append(\",\\\"first\\\":\").append(first).append(\",\\\"entries\\\":[\");\n"
                + "            if (since >= 0) {\n"
                + "                long from = Math.max(since, first);\n"
                + "                for (long seq = from; seq < count; seq++) {\n"
                + "                    int i = (int) (seq % SIZE);\n"
                + "                    if (seq > from) sb.append(',');\n"
                + "                    sb.append('[').append(seq).append(',').append(IDS[i]).append(',').append(TIMES[i]).append(']');\n"
                + "                }\n"
                + "            }\n"
                + "            sb.append(\"]}\");\n"
                + "        }\n"
                + "        return sb.toString();\n"
                + "    }\n"
                + "}\n";
    }

    private static final Set<String> NO_TRACE_WORDS = new HashSet<>(Arrays.asList("else", "catch", "finally", "case",
            "default", "public", "private", "protected", "static", "abstract", "class", "interface", "enum", "import",
            "package", "extends", "implements", "throws", "native", "transient", "volatile", "strictfp", "record"));

    /**
     * Whether a statement can safely be put in front of {@code line}: the previous code line ends a statement or
     * opens / closes a block, and the line starts a statement (not "else", a declaration, a label…).
     */
    static boolean canTrace(@Nullable String previous, String line) {
        String t = line.trim();
        if (t.isEmpty() || previous == null || previous.isEmpty() || previous.contains("//")) return false;
        char last = previous.charAt(previous.length() - 1);
        if (last != '{' && last != '}' && last != ';') return false;
        char c = t.charAt(0);
        if (c != '(' && !Character.isJavaIdentifierStart(c)) return false;
        int end = 0;
        while (end < t.length() && Character.isJavaIdentifierPart(t.charAt(end))) end++;
        String word = t.substring(0, end);
        if (NO_TRACE_WORDS.contains(word)) return false;
        if (word.equals("while") && last == '}') return false; // the end of a do-while
        if (t.startsWith("super(") || t.startsWith("this(") || t.startsWith("super (") || t.startsWith("this (")) return false;
        // labels ("outer:") are skipped too, they must stay right in front of their loop
        return end >= t.length() || t.charAt(end) != ':' || t.startsWith(word + "::");
    }

    /**
     * Key of a generated file in the map: its name, except Kotlin screens ({@code MainActivity.kt}) which use the
     * screen's Java name ({@code MainActivity.java}) like the project data, the Code Inspector and crash frames do.
     */
    public static String mapKey(String fileName) {
        return fileName != null && fileName.endsWith(".kt") ? fileName.substring(0, fileName.length() - 3) + ".java" : fileName;
    }

    private static final Set<String> KOTLIN_KEYWORDS = new HashSet<>(Arrays.asList("as", "break", "class", "continue",
            "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null", "object", "package", "return",
            "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while"));

    /** {@code com.my.in.SketchTrace} → {@code com.my.`in`.SketchTrace} (package parts that are Kotlin keywords). */
    static String kotlinName(String dotted) {
        StringBuilder sb = new StringBuilder(dotted.length() + 4);
        for (String part : dotted.split("\\.")) {
            if (sb.length() > 0) sb.append('.');
            sb.append(KOTLIN_KEYWORDS.contains(part) ? "`" + part + "`" : part);
        }
        return sb.toString();
    }

    private static final Set<String> KOTLIN_NO_TRACE_WORDS = new HashSet<>(Arrays.asList("else", "catch", "finally",
            "fun", "class", "object", "interface", "companion", "init", "constructor", "import", "package", "public",
            "private", "protected", "internal", "override", "open", "abstract", "final", "sealed", "data", "enum",
            "inner", "annotation", "lateinit", "const", "inline", "infix", "operator", "suspend", "tailrec", "external",
            "get", "set", "where", "by", "in", "is", "as", "typealias", "actual", "expect", "vararg", "noinline",
            "crossinline", "reified", "out"));
    private static final Pattern KOTLIN_LAMBDA_HEADER = Pattern.compile(".*\\{[^{}\"]*->$");
    private static final Pattern KOTLIN_BRACELESS_HEADER = Pattern.compile("^(?:\\}\\s*)?(?:else\\s+)?(?:if|for|while)\\s*\\(.*\\)$");

    /**
     * Kotlin version of {@link #canTrace}: Kotlin statements don't end with ';', so the previous code line must end
     * a statement (not an operator, ',' or '(' that continues an expression), open a block or a lambda
     * ({@code { _view ->}), and must not be the header of a brace-less if / else / for / while. The line itself
     * must start a statement: not a declaration, else / catch, a label, or a continuation ({@code .x}, {@code ?:}…).
     */
    static boolean canTraceKotlin(@Nullable String previous, String line) {
        String t = line.trim();
        if (t.isEmpty() || previous == null || previous.isEmpty() || previous.contains("//")) return false;
        String p = previous.trim();
        char last = p.charAt(p.length() - 1);
        if (p.endsWith("->")) {
            if (!KOTLIN_LAMBDA_HEADER.matcher(p).matches()) return false; // a when branch: its body is the next line
        } else if (last != '{' && last != '}' && last != ';' && last != ')' && last != ']' && last != '"'
                && last != '\'' && !Character.isJavaIdentifierPart(last)) {
            return false; // operator, ',', '(', '=', ':' … : the expression continues on this line
        }
        if (p.endsWith("else") && (p.length() == 4 || !Character.isJavaIdentifierPart(p.charAt(p.length() - 5)))) {
            return false; // "else" / "} else" without a brace
        }
        if (p.endsWith("try") || p.endsWith("do")) {
            String w = p.replaceFirst("^\\}\\s*", "");
            if (w.equals("try") || w.equals("do")) return false;
        }
        if (last == ')' && KOTLIN_BRACELESS_HEADER.matcher(p).matches()) return false; // "if (x)" with the body below
        // annotations and modifiers alone on the previous line belong to this line
        if (p.charAt(0) == '@' && !p.contains(" ")) return false;
        char c = t.charAt(0);
        if (!Character.isJavaIdentifierStart(c)) return false; // ".", "?.", "?:", "&&", ")", "(", "@", "}"…
        int end = 0;
        while (end < t.length() && Character.isJavaIdentifierPart(t.charAt(end))) end++;
        String word = t.substring(0, end);
        if (KOTLIN_NO_TRACE_WORDS.contains(word)) return false;
        if (word.equals("while") && last == '}') return false; // the end of a do-while
        if (end < t.length()) {
            char after = t.charAt(end);
            // labels ("outer@ for") must stay in front of their loop; this@X, return@x, super@X are fine
            if (after == '@' && !(word.equals("this") || word.equals("return") || word.equals("super")
                    || word.equals("break") || word.equals("continue"))) return false;
        }
        // a leading word that is a binary operator continues the previous line ("x\n  in list", "?: …" handled above)
        return true;
    }

    /** @return an event id for {@link #blockMarker}/{@link #endMarker}, or -1 if not recording */
    public static int startEvent(@Nullable String target, @Nullable String event) {
        Session s = SESSION.get();
        if (s == null || target == null || event == null) return -1;
        s.events.add(new Event(target, event));
        return s.events.size() - 1;
    }

    public static String blockMarker(int eventId, String blockId, String text) {
        return blockMarker(eventId, blockId, text, true);
    }

    /** @param traceable false for code blocks ("add source directly"…): no trace call in front of them */
    public static String blockMarker(int eventId, String blockId, String text, boolean traceable) {
        Session s = SESSION.get();
        if (s == null || eventId < 0) return "";
        s.blocks.add(new Block(eventId, blockId, text.length() > 160 ? text.substring(0, 157) + "…" : text, traceable));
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

    /** Records the marker lines of a generated Java or Kotlin file and returns the file without markers. */
    public static String process(String fileName, String code) {
        Session s = SESSION.get();
        if (code.indexOf("/*@sw") < 0) return code;
        boolean kotlin = fileName.endsWith(".kt");
        if (s == null || !(kotlin || fileName.endsWith(".java"))) return strip(code);
        // Kotlin screens are stored under the screen's Java name, like everything else that names a screen
        String key = mapKey(fileName);
        String traceCall = s.traceClass == null ? null : (kotlin ? kotlinName(s.traceClass) : s.traceClass) + ".t(";

        Map<Integer, int[]> eventRanges = new LinkedHashMap<>(); // event -> [start, end]
        List<int[]> blockLines = new ArrayList<>(); // [line, blockIndex]
        StringBuilder out = new StringBuilder(code.length());
        int line = 1;
        int start = 0;
        String previous = null;
        while (start <= code.length()) {
            int nl = code.indexOf('\n', start);
            String text = nl < 0 ? code.substring(start) : code.substring(start, nl);
            if (text.contains("/*@sw")) {
                Matcher m = MARKER.matcher(text);
                int outermost = -1;
                while (m.find()) {
                    int id = Integer.parseInt(m.group(2));
                    if ("b".equals(m.group(1))) {
                        if (id < s.blocks.size()) {
                            // markers are appended: the last one on a line belongs to the block the line starts with
                            outermost = id;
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
                if (traceCall != null && outermost >= 0 && s.blocks.get(outermost).traceable
                        && (kotlin ? canTraceKotlin(previous, text.replace("\r", ""))
                        : canTrace(previous, text.replace("\r", "")))) {
                    Block b = s.blocks.get(outermost);
                    Event ev = s.events.get(b.event);
                    int traceId = s.trace.length();
                    s.trace.put(new JSONArray().put(key).put(ev.target).put(ev.event).put(b.blockId).put(b.text));
                    int indent = 0;
                    while (indent < text.length() && Character.isWhitespace(text.charAt(indent))) indent++;
                    text = text.substring(0, indent) + traceCall + traceId + ");" + text.substring(indent);
                }
            }
            String trimmed = text.trim();
            if (!trimmed.isEmpty()) previous = trimmed;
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
                s.files.put(key, new JSONObject().put("events", events).put("blocks", blocks));
            }
        } catch (JSONException ignored) {
        }
        return out.toString();
    }
}
