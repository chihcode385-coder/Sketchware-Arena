package pro.sketchware.importer;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prepares pasted / AI written source for the code importer: markdown fences and file name headers are removed and
 * several files pasted together (more than one {@code package} declaration, or a package declaration after imports /
 * classes) are split into separate compilation units. The unit holding the Activity is the one converted into blocks,
 * the others are copied into the Java manager.
 */
public final class PastedSourceSplitter {

    private static final Pattern FENCE = Pattern.compile("(?m)^[ \\t]*(?:```|~~~).*$");
    private static final Pattern LANGUAGE_LABEL = Pattern.compile("(?i)^\\s*(?:java|kotlin|kt|copy|copy code|edit)\\s*$");
    private static final Pattern FILE_HEADER = Pattern.compile(
            "(?m)^[ \\t]*(?:#+[ \\t]*|\\*\\*|//[ \\t]*(?:file:?[ \\t]*)?)?[\\w/.\\-]+\\.(?:java|kt)[ \\t]*(?:\\*\\*)?[ \\t]*:?[ \\t]*$");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^[ \\t]*package[ \\t]+[\\w.]+[ \\t]*;?[ \\t]*$");
    private static final Pattern CODE_BEFORE_PACKAGE = Pattern.compile("\\b(?:import|class|interface|enum|object|fun)\\b");
    private static final Pattern JAVA_ACTIVITY = Pattern.compile("\\bclass\\s+\\w+[^{]*?\\bextends\\s+[\\w.]*Activity\\b");
    private static final Pattern KOTLIN_ACTIVITY = Pattern.compile("\\bclass\\s+\\w+[^{=]*?:\\s*[\\w.]*Activity\\s*(?:<[^{(]*>)?\\s*\\(");
    private static final Pattern KOTLIN_HINT = Pattern.compile("\\bfun\\s+|\\bval\\s+\\w+|\\bobject\\s+\\w+");
    private static final Pattern PUBLIC_TYPE = Pattern.compile(
            "\\bpublic\\s+(?:(?:final|abstract|sealed|non-sealed|strictfp)\\s+)*(?:class|interface|enum|record|@interface)\\s+(\\w+)");
    private static final Pattern ANY_TYPE = Pattern.compile(
            "\\b(?:class|interface|enum|record|object)\\s+(\\w+)");

    public static final class Unit {
        public final String text;
        /** File name for the Java manager, e.g. Utils.java */
        public final String fileName;
        public final boolean kotlin;

        Unit(String text, String fileName, boolean kotlin) {
            this.text = text;
            this.fileName = fileName;
            this.kotlin = kotlin;
        }
    }

    public static final class Split {
        /** Source of the Activity to convert. */
        public String main;
        /** Other files that were pasted with it. */
        public final List<Unit> extras = new ArrayList<>();
    }

    private PastedSourceSplitter() {
    }

    public static Split split(String source) {
        Split out = new Split();
        String text = clean(source == null ? "" : source);
        String masked = mask(text);
        List<int[]> packages = new ArrayList<>();
        Matcher pm = PACKAGE.matcher(masked);
        while (pm.find()) packages.add(new int[]{pm.start(), pm.end()});

        if (packages.size() <= 1) {
            if (packages.size() == 1) {
                int[] p = packages.get(0);
                if (CODE_BEFORE_PACKAGE.matcher(masked.substring(0, p[0])).find()) {
                    // a package declaration after the imports / classes: move it to the top
                    String line = text.substring(p[0], p[1]).trim();
                    text = line + "\n" + text.substring(0, p[0]) + text.substring(p[1]);
                }
            }
            out.main = text.trim() + "\n";
            return out;
        }

        List<String> units = new ArrayList<>();
        String head = text.substring(0, packages.get(0)[0]);
        if (CODE_BEFORE_PACKAGE.matcher(masked.substring(0, packages.get(0)[0])).find()) units.add(head);
        for (int i = 0; i < packages.size(); i++) {
            int start = packages.get(i)[0];
            int end = i + 1 < packages.size() ? packages.get(i + 1)[0] : text.length();
            String unit = text.substring(start, end);
            if (i == 0 && units.isEmpty()) unit = head + unit;
            units.add(unit);
        }

        int mainIndex = -1;
        for (int i = 0; i < units.size() && mainIndex < 0; i++) {
            String m = mask(units.get(i));
            if (JAVA_ACTIVITY.matcher(m).find() || KOTLIN_ACTIVITY.matcher(m).find()) mainIndex = i;
        }
        for (int i = 0; i < units.size() && mainIndex < 0; i++) {
            if (mask(units.get(i)).contains("onCreate")) mainIndex = i;
        }
        if (mainIndex < 0) mainIndex = 0;

        List<String> names = new ArrayList<>();
        for (int i = 0; i < units.size(); i++) {
            String unit = units.get(i).trim() + "\n";
            if (i == mainIndex) {
                out.main = unit;
                continue;
            }
            String m = mask(unit);
            Matcher pkg = PACKAGE.matcher(m);
            boolean kotlin = pkg.find() ? !m.substring(pkg.start(), pkg.end()).trim().endsWith(";")
                    : KOTLIN_HINT.matcher(m).find();
            Matcher type = PUBLIC_TYPE.matcher(m);
            String name = type.find() ? type.group(1) : null;
            if (name == null) {
                Matcher any = ANY_TYPE.matcher(m);
                name = any.find() ? any.group(1) : "Pasted" + (i + 1);
            }
            String fileName = name + (kotlin ? ".kt" : ".java");
            int n = 2;
            while (names.contains(fileName.toLowerCase())) fileName = name + n++ + (kotlin ? ".kt" : ".java");
            names.add(fileName.toLowerCase());
            out.extras.add(new Unit(unit, fileName, kotlin));
        }
        return out;
    }

    /** Removes what isn't code: BOM, markdown fences, language labels and file name headers. */
    static String clean(String source) {
        String text = source.replace("\uFEFF", "").replace("\r\n", "\n");
        text = FENCE.matcher(text).replaceAll("");
        text = FILE_HEADER.matcher(text).replaceAll("");
        // language label / "Copy code" lines before the code
        String[] lines = text.split("\n", -1);
        int first = 0;
        while (first < lines.length && (lines[first].isBlank() || LANGUAGE_LABEL.matcher(lines[first]).matches())) first++;
        StringBuilder sb = new StringBuilder();
        for (int i = first; i < lines.length; i++) {
            sb.append(lines[i]);
            if (i + 1 < lines.length) sb.append('\n');
        }
        return sb.toString();
    }

    /** Same length as {@code text}, comments and string / char literals replaced by spaces. */
    static String mask(String text) {
        char[] c = text.toCharArray();
        int i = 0;
        while (i < c.length) {
            if (c[i] == '/' && i + 1 < c.length && c[i + 1] == '/') {
                while (i < c.length && c[i] != '\n') c[i++] = ' ';
            } else if (c[i] == '/' && i + 1 < c.length && c[i + 1] == '*') {
                c[i++] = ' ';
                c[i++] = ' ';
                while (i < c.length && !(c[i] == '*' && i + 1 < c.length && c[i + 1] == '/')) {
                    if (c[i] != '\n') c[i] = ' ';
                    i++;
                }
                if (i < c.length) c[i++] = ' ';
                if (i < c.length) c[i++] = ' ';
            } else if (c[i] == '"' && i + 2 < c.length && c[i + 1] == '"' && c[i + 2] == '"') {
                i += 3;
                while (i < c.length && !(c[i] == '"' && i + 2 < c.length && c[i + 1] == '"' && c[i + 2] == '"')) {
                    if (c[i] != '\n') c[i] = ' ';
                    i++;
                }
                i += 3;
            } else if (c[i] == '"' || c[i] == '\'') {
                char quote = c[i++];
                while (i < c.length && c[i] != quote && c[i] != '\n') {
                    if (c[i] == '\\' && i + 1 < c.length) c[i++] = ' ';
                    c[i++] = ' ';
                }
                i++;
            } else {
                i++;
            }
        }
        return new String(c);
    }
}
