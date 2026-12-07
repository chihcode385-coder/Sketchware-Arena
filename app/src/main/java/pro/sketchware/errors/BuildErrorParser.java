package pro.sketchware.errors;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits a build log into single errors with their file and line. Understands the output of every
 * build Sketchware runs:
 * <ul>
 *     <li>Eclipse compiler (in-app Java build): {@code 1. ERROR in /path/MainActivity.java (at line 45)}</li>
 *     <li>javac (Gradle / GitHub Actions): {@code /path/MainActivity.java:45: error: cannot find symbol}</li>
 *     <li>kotlinc: {@code e: file:///path/Main.kt:12:5 Unresolved reference: foo}</li>
 *     <li>AAPT2 (in-app and Gradle): {@code ERROR: /path/res/layout/main.xml:12: AAPT: error: ...}</li>
 *     <li>Manifest merger: {@code /path/AndroidManifest.xml:20:9-40 Error:} + message lines</li>
 *     <li>Gradle summary: {@code * What went wrong:} blocks, R8/D8 {@code ERROR:} lines</li>
 * </ul>
 * Pure Java (no Android classes) so it can be tested on the JVM.
 */
public final class BuildErrorParser {

    public enum Severity {ERROR, WARNING}

    public static final class BuildError {
        public Severity severity = Severity.ERROR;
        /** Path as printed in the log (may be a GitHub runner path), or null for general errors. */
        public String path;
        /** File name only (MainActivity.java), or null. */
        public String fileName;
        /** 1-based, 0 = unknown. */
        public int line;
        public int column;
        public String message = "";
        /** Code excerpt, caret, "symbol:" / "location:" lines... */
        public String detail = "";
        /** Position in the log, used to keep the original order inside a group. */
        public int order;

        public boolean hasFile() {
            return fileName != null;
        }

        public String key() {
            return (fileName == null ? "" : fileName) + ':' + line + ':' + message.trim();
        }

        @Override
        public String toString() {
            return severity + " " + (fileName == null ? "-" : fileName) + ":" + line + " " + message;
        }
    }

    private static final Pattern ECJ = Pattern.compile("^\\s*\\d+\\. (ERROR|WARNING|INFO) in (.+?)(?: \\(at line (\\d+)\\))?\\s*$");
    private static final Pattern JAVAC = Pattern.compile("^(?:\\[[A-Za-z]+\\]\\s*)?(\\S.*?\\.(?:java|kt)):(\\d+):(?:(\\d+):)? (error|warning): (.*)$");
    private static final Pattern KOTLIN = Pattern.compile("^([ew]): (?:file://)?(\\S.*?\\.kts?):(\\d+):(\\d+)?:?\\s*(.*)$");
    private static final Pattern KOTLIN_NEW = Pattern.compile("^([ew]): (?:file://)?(\\S.*?\\.kts?):\\((\\d+), (\\d+)\\): (.*)$");
    private static final Pattern AAPT = Pattern.compile("^(?:ERROR:\\s*|error:\\s*)?(\\S.*?\\.(?:xml|png|9\\.png|webp|jpg|json)):(\\d+)(?::(\\d+))?(?:-[\\d:]+)?:\\s*(?:AAPT:\\s*)?(error|warning|Error|Warning|ERROR|WARN):?\\s*(.*)$");
    private static final Pattern AAPT_NO_LINE = Pattern.compile("^(?:ERROR:\\s*)?(\\S.*?\\.(?:xml|png|webp|jpg)):\\s*(?:AAPT:\\s*)?(error|warning):\\s*(.*)$");
    private static final Pattern MANIFEST = Pattern.compile("^(\\S.*?AndroidManifest\\.xml):(\\d+):[\\d:-]*\\s+(Error|Warning):\\s*(.*)$");
    private static final Pattern GRADLE_FILE = Pattern.compile("^(?:Build file|Script) '(.+?\\.(?:gradle|kts))' line: (\\d+)$");
    private static final Pattern GENERIC = Pattern.compile("^(?:ERROR|Error|error|FAILURE|e):\\s*(.+)$");
    private static final Pattern TIMESTAMP = Pattern.compile("^\\d{4}-\\d\\d-\\d\\dT[\\d:.]+Z ");
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*[A-Za-z]");

    private BuildErrorParser() {
    }

    public static List<BuildError> parse(String log) {
        List<BuildError> out = new ArrayList<>();
        if (log == null || log.trim().isEmpty()) return out;
        String[] lines = ANSI.matcher(log.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("").split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            lines[i] = TIMESTAMP.matcher(lines[i]).replaceFirst("");
        }
        int order = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            Matcher m;

            if ((m = ECJ.matcher(line)).matches()) {
                BuildError e = newError(m.group(1).equals("ERROR") ? Severity.ERROR : Severity.WARNING, m.group(2), toInt(m.group(3)), 0);
                // body until "----------" (code line, caret line, message lines)
                List<String> body = new ArrayList<>();
                int j = i + 1;
                while (j < lines.length && !lines[j].startsWith("----------") && !ECJ.matcher(lines[j]).matches()) {
                    body.add(lines[j]);
                    j++;
                }
                int caret = -1;
                for (int k = 0; k < body.size(); k++) {
                    if (body.get(k).trim().matches("\\^+")) {
                        caret = k;
                        break;
                    }
                }
                StringBuilder detail = new StringBuilder();
                StringBuilder message = new StringBuilder();
                for (int k = 0; k < body.size(); k++) {
                    String b = body.get(k);
                    if (caret >= 0 && k <= caret) {
                        detail.append(b.replace("\t", "    ")).append('\n');
                    } else if (!b.trim().isEmpty()) {
                        if (message.length() > 0) message.append('\n');
                        message.append(b.trim());
                    }
                }
                e.message = message.length() > 0 ? message.toString() : "(no message)";
                e.detail = trimDetail(detail.toString());
                if (caret >= 0 && caret < body.size()) e.column = body.get(caret).indexOf('^') + 1;
                e.order = order++;
                out.add(e);
                i = j - 1;
                continue;
            }

            if ((m = JAVAC.matcher(line)).matches()) {
                BuildError e = newError(m.group(4).equals("error") ? Severity.ERROR : Severity.WARNING, m.group(1), toInt(m.group(2)), toInt(m.group(3)));
                e.message = m.group(5).trim();
                int j = i + 1;
                StringBuilder detail = new StringBuilder();
                while (j < lines.length && isContinuation(lines[j])) {
                    detail.append(lines[j].replace("\t", "    ")).append('\n');
                    j++;
                }
                e.detail = trimDetail(detail.toString());
                e.order = order++;
                out.add(e);
                i = j - 1;
                continue;
            }

            if ((m = KOTLIN_NEW.matcher(line)).matches() || (m = KOTLIN.matcher(line)).matches()) {
                BuildError e = newError(m.group(1).equals("e") ? Severity.ERROR : Severity.WARNING, m.group(2), toInt(m.group(3)), toInt(m.group(4)));
                e.message = m.group(5).trim();
                e.order = order++;
                out.add(e);
                continue;
            }

            if ((m = MANIFEST.matcher(line)).matches()) {
                BuildError e = newError(m.group(3).equals("Error") ? Severity.ERROR : Severity.WARNING, m.group(1), toInt(m.group(2)), 0);
                StringBuilder message = new StringBuilder(m.group(4).trim());
                int j = i + 1;
                while (j < lines.length && (lines[j].startsWith("\t") || lines[j].startsWith("    ")) && !lines[j].trim().isEmpty()) {
                    if (message.length() > 0) message.append('\n');
                    message.append(lines[j].trim());
                    j++;
                }
                e.message = message.toString();
                e.order = order++;
                out.add(e);
                i = j - 1;
                continue;
            }

            if ((m = AAPT.matcher(trimmed)).matches()) {
                String sev = m.group(4).toLowerCase(Locale.ROOT);
                BuildError e = newError(sev.startsWith("warn") ? Severity.WARNING : Severity.ERROR, m.group(1), toInt(m.group(2)), toInt(m.group(3)));
                e.message = m.group(5).trim();
                e.order = order++;
                out.add(e);
                continue;
            }

            if ((m = AAPT_NO_LINE.matcher(trimmed)).matches()) {
                BuildError e = newError(m.group(2).equals("warning") ? Severity.WARNING : Severity.ERROR, m.group(1), 0, 0);
                e.message = m.group(3).trim();
                e.order = order++;
                out.add(e);
                continue;
            }

            if (trimmed.equals("* What went wrong:")) {
                StringBuilder message = new StringBuilder();
                String file = null;
                int fileLine = 0;
                int j = i + 1;
                while (j < lines.length && !lines[j].startsWith("* Try:") && !lines[j].startsWith("* Exception is:")
                        && !lines[j].startsWith("* Get more help") && !lines[j].startsWith("BUILD FAILED")) {
                    String t = lines[j].trim();
                    Matcher fm = GRADLE_FILE.matcher(t);
                    if (fm.matches()) {
                        file = fm.group(1);
                        fileLine = toInt(fm.group(2));
                    }
                    if (!t.isEmpty() && !t.startsWith("> Run with") && !t.startsWith("> Get more")) {
                        if (message.length() > 0) message.append('\n');
                        message.append(t);
                    }
                    j++;
                }
                BuildError e = newError(Severity.ERROR, file, fileLine, 0);
                e.message = message.length() == 0 ? "Gradle build failed" : message.toString();
                e.order = order++;
                // javac errors are repeated in the summary: keep it only if it adds something
                out.add(e);
                i = j - 1;
                continue;
            }

            if ((m = GENERIC.matcher(trimmed)).matches() && !isNoise(trimmed)) {
                BuildError e = newError(Severity.ERROR, null, 0, 0);
                StringBuilder message = new StringBuilder(m.group(1).trim());
                int j = i + 1;
                while (j < lines.length && isContinuation(lines[j]) && j - i < 6) {
                    message.append('\n').append(lines[j].trim());
                    j++;
                }
                e.message = message.toString();
                e.order = order++;
                out.add(e);
                i = j - 1;
                continue;
            }

            // A Java exception (crash of the build tools): one general error with its first lines
            if (out.isEmpty() && i == firstNonEmpty(lines) && looksLikeException(trimmed)) {
                BuildError e = newError(Severity.ERROR, null, 0, 0);
                e.message = trimmed;
                StringBuilder detail = new StringBuilder();
                int j = i + 1;
                while (j < lines.length && j - i < 12) {
                    detail.append(lines[j]).append('\n');
                    j++;
                }
                e.detail = trimDetail(detail.toString());
                e.order = order++;
                out.add(e);
            }
        }
        return dedupe(out);
    }

    /** Removes duplicates (javac errors printed twice by Gradle) and summaries that only repeat file errors. */
    private static List<BuildError> dedupe(List<BuildError> errors) {
        Set<String> seen = new LinkedHashSet<>();
        List<BuildError> out = new ArrayList<>();
        boolean hasFileErrors = false;
        for (BuildError e : errors) if (e.hasFile()) hasFileErrors = true;
        for (BuildError e : errors) {
            if (!seen.add(e.key())) continue;
            if (!e.hasFile() && hasFileErrors && isRedundantSummary(e.message)) continue;
            out.add(e);
        }
        return out;
    }

    private static boolean isRedundantSummary(String message) {
        String m = message.toLowerCase(Locale.ROOT);
        return m.startsWith("execution failed for task ':app:compile")
                || m.startsWith("compilation failed; see the compiler error output")
                || m.startsWith("compilation error. see log for more details")
                || m.contains("android resource linking failed")
                || m.startsWith("failed linking file resources")
                || m.startsWith("failed to compile values file")
                || m.startsWith("process completed with exit code")
                || m.startsWith("execution failed for task ':app:processdebugresources'")
                || m.startsWith("execution failed for task ':app:mergedebugresources'")
                || m.startsWith("execution failed for task ':app:processdebugmainmanifest'")
                || m.matches("\\d+ errors?") || m.matches("\\d+ problems? \\(.*\\)");
    }

    private static boolean isNoise(String line) {
        String l = line.toLowerCase(Locale.ROOT);
        return l.startsWith("error: process completed with exit code")
                || l.equals("error:")
                || l.startsWith("e: warning:")
                || l.startsWith("failure: build failed with an exception");
    }

    private static boolean looksLikeException(String line) {
        return line.matches("^(?:[a-z][\\w$]*\\.)+[A-Z][\\w$]*(?:Exception|Error)(?::.*)?$");
    }

    private static int firstNonEmpty(String[] lines) {
        for (int i = 0; i < lines.length; i++) if (!lines[i].trim().isEmpty()) return i;
        return -1;
    }

    /** Lines that belong to the error above (javac code excerpt / caret / symbol / location). */
    private static boolean isContinuation(String line) {
        if (line.trim().isEmpty()) return false;
        if (JAVAC.matcher(line).matches() || ECJ.matcher(line).matches()) return false;
        if (line.startsWith(" ") || line.startsWith("\t")) return true;
        String t = line.trim();
        return t.startsWith("symbol:") || t.startsWith("location:") || t.matches("\\^+") || t.startsWith("required:")
                || t.startsWith("found:") || t.startsWith("reason:");
    }

    private static BuildError newError(Severity severity, String path, int line, int column) {
        BuildError e = new BuildError();
        e.severity = severity;
        if (path != null) {
            path = path.trim();
            if (path.startsWith("file://")) path = path.substring("file://".length());
            e.path = path;
            int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
            e.fileName = slash >= 0 ? path.substring(slash + 1) : path;
        }
        e.line = line;
        e.column = column;
        return e;
    }

    private static String trimDetail(String detail) {
        String d = detail.replaceAll("\\s+$", "");
        if (d.length() > 1500) d = d.substring(0, 1500) + "…";
        return d;
    }

    private static int toInt(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static int count(List<BuildError> errors, Severity severity) {
        int n = 0;
        for (BuildError e : errors) if (e.severity == severity) n++;
        return n;
    }
}
