package pro.sketchware.compose;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the {@code @Preview} functions of Kotlin files (a source scan, like Android Studio's preview list):
 * top-level functions and functions of {@code object}s / classes, with the annotation's options. Plain Java.
 */
public final class ComposePreviews {

    /** One preview to show. */
    public static final class Entry {
        public final File file;
        /** 1-based line of the function */
        public final int line;
        /** Binary name of the class holding the function (com.my.app.MainActivityKt) */
        public final String className;
        public final String methodName;
        /** name = "…" of the annotation, or "" */
        public String name = "";
        public String group = "";
        public boolean showBackground;
        /** ARGB, 0 = default */
        public long backgroundColor;
        public int widthDp = -1, heightDp = -1;
        public boolean night;
        public float fontScale = 1f;
        public String locale = "";
        /** Why it can't be shown, or null */
        public String unsupported;

        Entry(File file, int line, String className, String methodName) {
            this.file = file;
            this.line = line;
            this.className = className;
            this.methodName = methodName;
        }

        /** Stable id (survives a rebuild): file, function, annotation options */
        public String key() {
            return file.getName() + "#" + methodName + "#" + name + "#" + night + "#" + widthDp + "x" + heightDp + "#" + fontScale + "#" + locale;
        }

        public String title() {
            return name.isEmpty() ? methodName : methodName + " · " + name;
        }
    }

    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)");
    private static final Pattern JVM_NAME = Pattern.compile("@file\\s*:\\s*JvmName\\s*\\(\\s*\"([^\"]+)\"\\s*\\)");
    private static final Pattern PREVIEW = Pattern.compile("@(?:androidx\\.compose\\.ui\\.tooling\\.preview\\.)?(Preview|PreviewLightDark)(?![\\w])");
    private static final Pattern MODIFIER = Pattern.compile("\\G\\s*(?:private|internal|public|protected|inline|suspend|override|open|final)\\b");
    private static final Pattern ANNOTATION = Pattern.compile("\\G\\s*@[\\w.]+(?:\\s*:\\s*[\\w.]+)?");
    private static final Pattern FUN = Pattern.compile("\\G\\s*fun\\s+(?:<[^>]*>\\s*)?([A-Za-z_][\\w]*)\\s*\\(");
    private static final Pattern CONTAINER = Pattern.compile("(?:^|\\s)(object|class)\\s+([A-Za-z_]\\w*)");

    private ComposePreviews() {
    }

    /** All the .kt files under the folders. */
    public static List<File> kotlinFiles(List<File> roots) {
        List<File> out = new ArrayList<>();
        for (File root : roots) collect(root, out);
        return out;
    }

    private static void collect(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children);
        for (File child : children) {
            if (child.isDirectory()) collect(child, out);
            else if (child.getName().endsWith(".kt")) out.add(child);
        }
    }

    public static List<Entry> scan(List<File> files) {
        List<Entry> out = new ArrayList<>();
        for (File f : files) {
            try {
                out.addAll(scan(f, read(f)));
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private static String read(File f) throws IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    public static List<Entry> scan(File file, String text) {
        List<Entry> out = new ArrayList<>();
        String code = blank(text);
        Matcher pm = PACKAGE.matcher(code);
        String pkg = pm.find() ? pm.group(1) : "";
        Matcher jm = JVM_NAME.matcher(text);
        String facade = jm.find() ? jm.group(1) : facadeName(file.getName());
        Matcher m = PREVIEW.matcher(code);
        int from = 0;
        while (m.find(from)) {
            from = m.end();
            // the annotations, modifiers and the function after this one
            List<String[]> annotations = new ArrayList<>(); // {kind, args}
            int pos = m.start();
            String funName = null;
            int funParen = -1;
            while (pos < code.length()) {
                pos = skipSpace(code, pos);
                Matcher a = PREVIEW.matcher(code);
                a.region(pos, code.length());
                if (a.lookingAt()) {
                    int end = a.end();
                    String args = "";
                    int p = skipSpace(code, end);
                    if (p < code.length() && code.charAt(p) == '(') {
                        int close = matching(code, p);
                        if (close < 0) break;
                        args = text.substring(p + 1, close);
                        end = close + 1;
                    }
                    annotations.add(new String[]{a.group(1), args});
                    pos = end;
                    continue;
                }
                Matcher other = ANNOTATION.matcher(code);
                other.region(pos, code.length());
                if (other.lookingAt()) {
                    int end = other.end();
                    int p = skipSpace(code, end);
                    if (p < code.length() && code.charAt(p) == '(') {
                        int close = matching(code, p);
                        if (close < 0) break;
                        end = close + 1;
                    }
                    pos = end;
                    continue;
                }
                Matcher mod = MODIFIER.matcher(code);
                mod.region(pos, code.length());
                if (mod.lookingAt()) {
                    pos = mod.end();
                    continue;
                }
                Matcher fun = FUN.matcher(code);
                fun.region(pos, code.length());
                if (fun.lookingAt()) {
                    funName = fun.group(1);
                    funParen = fun.end() - 1;
                }
                break;
            }
            if (funName == null || annotations.isEmpty()) continue;
            from = Math.max(from, funParen);
            int close = matching(code, funParen);
            String params = close < 0 ? "" : code.substring(funParen + 1, close).trim();
            int line = lineOf(text, funParen);

            // the class holding it
            String className;
            String unsupported = null;
            List<String> containers = containersAt(code, funParen);
            if (containers.isEmpty()) {
                className = (pkg.isEmpty() ? "" : pkg + ".") + facade;
            } else {
                StringBuilder sb = new StringBuilder(pkg.isEmpty() ? "" : pkg + ".");
                for (int i = 0; i < containers.size(); i++) {
                    String header = containers.get(i);
                    Matcher c = CONTAINER.matcher(header);
                    if (!c.find() || header.contains("companion")) {
                        unsupported = "not supported here (only top-level functions and functions of objects / classes)";
                        break;
                    }
                    if (i > 0) sb.append('$');
                    sb.append(c.group(2));
                }
                className = sb.toString();
            }
            if (!params.isEmpty()) unsupported = "has parameters (@PreviewParameter isn't supported yet)";

            for (String[] annotation : annotations) {
                if ("PreviewLightDark".equals(annotation[0])) {
                    Entry light = new Entry(file, line, className, funName);
                    light.name = "Light";
                    light.unsupported = unsupported;
                    out.add(light);
                    Entry dark = new Entry(file, line, className, funName);
                    dark.name = "Dark";
                    dark.night = true;
                    dark.unsupported = unsupported;
                    out.add(dark);
                    continue;
                }
                Entry e = new Entry(file, line, className, funName);
                e.unsupported = unsupported;
                applyArguments(e, annotation[1]);
                out.add(e);
            }
        }
        return out;
    }

    static void applyArguments(Entry e, String args) {
        for (String part : splitTopLevel(args)) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            try {
                switch (key) {
                    case "name" -> e.name = unquote(value);
                    case "group" -> e.group = unquote(value);
                    case "showBackground" -> e.showBackground = value.equals("true");
                    case "backgroundColor" -> e.backgroundColor = parseLong(value);
                    case "widthDp" -> e.widthDp = (int) parseLong(value);
                    case "heightDp" -> e.heightDp = (int) parseLong(value);
                    case "uiMode" -> e.night = value.contains("NIGHT_YES") || (value.matches("\\d+") && (Integer.parseInt(value) & 0x30) == 0x20);
                    case "fontScale" -> e.fontScale = Float.parseFloat(value.replace("f", "").replace("F", ""));
                    case "locale" -> e.locale = unquote(value);
                    default -> {
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static long parseLong(String value) {
        String v = value.replace("_", "").replace("L", "").replace("u", "").replace("U", "").trim();
        if (v.startsWith("0x") || v.startsWith("0X")) return Long.parseLong(v.substring(2), 16);
        return Long.parseLong(v);
    }

    private static String unquote(String v) {
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) return v.substring(1, v.length() - 1);
        return v;
    }

    private static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean string = false;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) string = !string;
            if (string) continue;
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        if (start < s.length()) out.add(s.substring(start));
        return out;
    }

    /** Headers of the blocks ({@code class X : Y}) that contain {@code pos}, outermost first. */
    private static List<String> containersAt(String code, int pos) {
        Deque<String> stack = new ArrayDeque<>();
        int segment = 0;
        for (int i = 0; i < pos; i++) {
            char c = code.charAt(i);
            if (c == '{') {
                stack.push(code.substring(segment, i).trim());
                segment = i + 1;
            } else if (c == '}') {
                if (!stack.isEmpty()) stack.pop();
                segment = i + 1;
            } else if (c == ';') {
                segment = i + 1;
            }
        }
        List<String> out = new ArrayList<>();
        java.util.Iterator<String> it = stack.descendingIterator();
        while (it.hasNext()) {
            String header = it.next();
            // the last declaration in the segment
            int nl = Math.max(header.lastIndexOf('\n'), -1);
            String last = header;
            Matcher c = CONTAINER.matcher(header);
            int at = -1;
            while (c.find()) at = c.start();
            if (at >= 0) last = header.substring(at);
            else if (nl >= 0) last = header.substring(nl + 1);
            out.add(last);
        }
        return out;
    }

    private static int skipSpace(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static int matching(String code, int open) {
        char o = code.charAt(open);
        char c = o == '(' ? ')' : o == '{' ? '}' : ']';
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char ch = code.charAt(i);
            if (ch == o) depth++;
            else if (ch == c && --depth == 0) return i;
        }
        return -1;
    }

    private static int lineOf(String text, int pos) {
        int line = 1;
        for (int i = 0; i < pos && i < text.length(); i++) if (text.charAt(i) == '\n') line++;
        return line;
    }

    /** MainScreen.kt → MainScreenKt (Kotlin's file facade class) */
    static String facadeName(String fileName) {
        String base = fileName.endsWith(".kt") ? fileName.substring(0, fileName.length() - 3) : fileName;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            sb.append(Character.isJavaIdentifierPart(c) ? c : '_');
        }
        if (sb.length() == 0 || !Character.isJavaIdentifierStart(sb.charAt(0))) sb.insert(0, '_');
        sb.setCharAt(0, Character.toUpperCase(sb.charAt(0)));
        return sb.append("Kt").toString();
    }

    /** Comments and string contents replaced by spaces (same length, same lines). */
    static String blank(String s) {
        StringBuilder out = new StringBuilder(s);
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') out.setCharAt(i++, ' ');
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int depth = 0;
                while (i < n) {
                    if (s.startsWith("/*", i)) {
                        depth++;
                        out.setCharAt(i, ' ');
                        out.setCharAt(i + 1, ' ');
                        i += 2;
                    } else if (s.startsWith("*/", i)) {
                        depth--;
                        out.setCharAt(i, ' ');
                        out.setCharAt(i + 1, ' ');
                        i += 2;
                        if (depth == 0) break;
                    } else {
                        if (s.charAt(i) != '\n') out.setCharAt(i, ' ');
                        i++;
                    }
                }
            } else if (s.startsWith("\"\"\"", i)) {
                i += 3;
                while (i < n && !s.startsWith("\"\"\"", i)) {
                    if (s.charAt(i) != '\n') out.setCharAt(i, ' ');
                    i++;
                }
                i += 3;
            } else if (c == '"') {
                i++;
                while (i < n && s.charAt(i) != '"' && s.charAt(i) != '\n') {
                    if (s.charAt(i) == '\\' && i + 1 < n) {
                        out.setCharAt(i, ' ');
                        i++;
                    }
                    out.setCharAt(i, ' ');
                    i++;
                }
                i++;
            } else if (c == '\'' && i + 2 < n) {
                int end = s.indexOf('\'', i + 1);
                if (end > 0 && end - i <= 8) {
                    for (int k = i + 1; k < end; k++) out.setCharAt(k, ' ');
                    i = end + 1;
                } else {
                    i++;
                }
            } else {
                i++;
            }
        }
        return out.toString();
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
