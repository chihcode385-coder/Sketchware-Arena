package pro.sketchware.history;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Line diff between two versions of a project file. Sketchware's logic / view files are split into
 * their "@section" blocks first (one section = one event, More Block, variable list or layout), each
 * section is compared on its own and block / view JSON lines are shown in a readable form.
 */
public final class HistoryDiff {

    public enum Type {FILE, SECTION, CONTEXT, ADDED, REMOVED, INFO}

    public static final class Line {
        public final Type type;
        public final String text;

        Line(Type type, String text) {
            this.type = type;
            this.text = text;
        }
    }

    public static final class Stats {
        public int added;
        public int removed;
    }

    private static final int CONTEXT = 2;
    private static final long MAX_CELLS = 3_000_000L;
    private static final Pattern PARAM = Pattern.compile("%[a-zA-Z](\\.[a-zA-Z0-9_]+)*");

    private HistoryDiff() {
    }

    /** Diff of one file. {@code before}/{@code after} are null when the file doesn't exist in that version. */
    public static List<Line> diffFile(String path, @Nullable String before, @Nullable String after, Stats stats) {
        List<Line> out = new ArrayList<>();
        out.add(new Line(Type.FILE, ProjectHistory.displayName(path)));
        if (before == null && after == null) {
            out.add(new Line(Type.INFO, "binary file changed"));
            return out;
        }
        String a = before != null ? before : "";
        String b = after != null ? after : "";
        if (looksSectioned(a) || looksSectioned(b)) {
            Map<String, List<String>> sa = sections(a);
            Map<String, List<String>> sb = sections(b);
            List<String> names = new ArrayList<>(sa.keySet());
            for (String n : sb.keySet()) if (!sa.containsKey(n)) names.add(n);
            for (String name : names) {
                List<String> la = sa.get(name);
                List<String> lb = sb.get(name);
                if (la != null && la.equals(lb)) continue;
                String title = prettySection(name);
                if (la == null) title += "  (new)";
                else if (lb == null) title += "  (deleted)";
                out.add(new Line(Type.SECTION, title));
                diffLines(la != null ? la : new ArrayList<>(), lb != null ? lb : new ArrayList<>(), out, stats);
            }
        } else {
            diffLines(split(a), split(b), out, stats);
        }
        return out;
    }

    // ------------------------------------------------------------------ sections

    private static boolean looksSectioned(String text) {
        return text.startsWith("@") || text.contains("\n@");
    }

    private static Map<String, List<String>> sections(String text) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        String current = "";
        for (String line : split(text)) {
            if (line.startsWith("@")) {
                current = line.substring(1).trim();
                if (!out.containsKey(current)) out.put(current, new ArrayList<>());
                continue;
            }
            if (line.trim().isEmpty()) continue;
            List<String> list = out.get(current);
            if (list == null) {
                list = new ArrayList<>();
                out.put(current, list);
            }
            list.add(readable(line));
        }
        return out;
    }

    /** "MainActivity.java_button1_onClick" -> "MainActivity.java · button1_onClick". */
    private static String prettySection(String name) {
        int dot = name.indexOf(".java_");
        if (dot < 0) dot = name.indexOf(".kt_");
        if (dot > 0) {
            int split = name.indexOf('_', dot);
            return name.substring(0, split) + " · " + name.substring(split + 1);
        }
        return name.isEmpty() ? "(start)" : name;
    }

    /** Block JSON -> "textview1 setText "Hello"", view JSON -> "textview1 · TextView · text=…". */
    static String readable(String line) {
        String t = line.trim();
        if (!t.startsWith("{")) return line;
        try {
            JSONObject o = new JSONObject(t);
            if (o.has("opCode")) {
                String spec = o.optString("spec", o.optString("opCode"));
                JSONArray params = o.optJSONArray("parameters");
                StringBuilder sb = new StringBuilder();
                Matcher m = PARAM.matcher(spec);
                int last = 0, i = 0;
                while (m.find()) {
                    sb.append(spec, last, m.start());
                    String p = params != null && i < params.length() ? params.optString(i) : "";
                    if (p.matches("@\\d+")) p = "[block " + p.substring(1) + "]";
                    sb.append(p.isEmpty() ? "_" : p);
                    i++;
                    last = m.end();
                }
                sb.append(spec.substring(last));
                String id = o.optString("id");
                return "#" + id + "  " + sb.toString().trim();
            }
            if (o.has("type") && o.has("id") && o.has("layout")) {
                StringBuilder sb = new StringBuilder(o.optString("id"));
                String text = o.optJSONObject("text") != null ? o.optJSONObject("text").optString("text") : "";
                String parent = o.optString("parent");
                sb.append("  ·  type ").append(o.optInt("type"));
                if (!parent.isEmpty()) sb.append("  ·  in ").append(parent);
                if (!text.isEmpty()) sb.append("  ·  \"").append(text).append('"');
                return sb.toString();
            }
        } catch (Exception ignored) {
        }
        return line;
    }

    private static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        if (text.isEmpty()) return out;
        for (String s : text.replace("\r\n", "\n").split("\n", -1)) out.add(s);
        if (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) out.remove(out.size() - 1);
        return out;
    }

    // ------------------------------------------------------------------ LCS diff with context

    private static void diffLines(List<String> a, List<String> b, List<Line> out, Stats stats) {
        int n = a.size(), m = b.size();
        // trim common prefix / suffix (cheap, makes the DP small)
        int pre = 0;
        while (pre < n && pre < m && a.get(pre).equals(b.get(pre))) pre++;
        int suf = 0;
        while (suf < n - pre && suf < m - pre && a.get(n - 1 - suf).equals(b.get(m - 1 - suf))) suf++;
        List<String> ma = a.subList(pre, n - suf);
        List<String> mb = b.subList(pre, m - suf);

        List<Line> ops = new ArrayList<>();
        for (int i = 0; i < pre; i++) ops.add(new Line(Type.CONTEXT, a.get(i)));
        if ((long) ma.size() * mb.size() > MAX_CELLS) {
            for (String s : ma) ops.add(new Line(Type.REMOVED, s));
            for (String s : mb) ops.add(new Line(Type.ADDED, s));
        } else {
            int[][] lcs = new int[ma.size() + 1][mb.size() + 1];
            for (int i = ma.size() - 1; i >= 0; i--) {
                for (int j = mb.size() - 1; j >= 0; j--) {
                    lcs[i][j] = ma.get(i).equals(mb.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
                }
            }
            int i = 0, j = 0;
            while (i < ma.size() && j < mb.size()) {
                if (ma.get(i).equals(mb.get(j))) {
                    ops.add(new Line(Type.CONTEXT, ma.get(i)));
                    i++;
                    j++;
                } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                    ops.add(new Line(Type.REMOVED, ma.get(i++)));
                } else {
                    ops.add(new Line(Type.ADDED, mb.get(j++)));
                }
            }
            while (i < ma.size()) ops.add(new Line(Type.REMOVED, ma.get(i++)));
            while (j < mb.size()) ops.add(new Line(Type.ADDED, mb.get(j++)));
        }
        for (int i = n - suf; i < n; i++) ops.add(new Line(Type.CONTEXT, a.get(i)));

        // keep only changed lines + CONTEXT lines around them
        boolean[] keep = new boolean[ops.size()];
        for (int k = 0; k < ops.size(); k++) {
            if (ops.get(k).type != Type.CONTEXT) {
                if (ops.get(k).type == Type.ADDED) stats.added++;
                else stats.removed++;
                for (int c = Math.max(0, k - CONTEXT); c <= Math.min(ops.size() - 1, k + CONTEXT); c++) keep[c] = true;
            }
        }
        boolean skipped = false;
        for (int k = 0; k < ops.size(); k++) {
            if (keep[k]) {
                if (skipped) out.add(new Line(Type.INFO, "⋯"));
                skipped = false;
                out.add(ops.get(k));
            } else {
                skipped = true;
            }
        }
    }
}
