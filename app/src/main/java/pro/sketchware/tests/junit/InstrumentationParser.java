package pro.sketchware.tests.junit;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parses the output of {@code am instrument -w -r} line by line (the format Android Studio's
 * InstrumentationResultParser reads): status blocks of {@code INSTRUMENTATION_STATUS: key=value} lines (values can
 * span several lines, e.g. stack traces) ended by {@code INSTRUMENTATION_STATUS_CODE: n}, then the run's result.
 * Pure Java so it can be tested on the JVM.
 */
public final class InstrumentationParser {

    public interface Listener {
        void testStarted(String className, String method);

        /** status: passed / failed / ignored / skipped */
        void testFinished(String className, String method, String status, String trace);

        /** The run is over. {@code error}: why it didn't run / crashed (null if it finished normally). */
        void runFinished(int tests, String error, String output);
    }

    private static final String STATUS = "INSTRUMENTATION_STATUS: ";
    private static final String STATUS_CODE = "INSTRUMENTATION_STATUS_CODE: ";
    private static final String RESULT = "INSTRUMENTATION_RESULT: ";
    private static final String CODE = "INSTRUMENTATION_CODE: ";
    private static final String FAILED = "INSTRUMENTATION_FAILED: ";

    private final Listener listener;
    private final Map<String, StringBuilder> status = new LinkedHashMap<>();
    private final Map<String, StringBuilder> result = new LinkedHashMap<>();
    private StringBuilder last;
    private boolean inResult;
    private boolean finished;
    private int tests;
    private String failedRunner;
    private final StringBuilder other = new StringBuilder();

    public InstrumentationParser(Listener listener) {
        this.listener = listener;
    }

    public void line(String raw) {
        String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
        if (line.startsWith(STATUS_CODE)) {
            statusCode(parseInt(line.substring(STATUS_CODE.length()).trim()));
        } else if (line.startsWith(STATUS)) {
            last = put(status, line.substring(STATUS.length()));
        } else if (line.startsWith(RESULT)) {
            inResult = true;
            last = put(result, line.substring(RESULT.length()));
        } else if (line.startsWith(CODE)) {
            finish();
        } else if (line.startsWith(FAILED)) {
            failedRunner = line.substring(FAILED.length()).trim();
            last = null;
        } else if (last != null) {
            last.append('\n').append(line);
        } else if (!line.trim().isEmpty() && other.length() < 20_000) {
            other.append(line).append('\n');
        }
    }

    /** The output ended (the connection closed). */
    public void end() {
        finish();
    }

    private static StringBuilder put(Map<String, StringBuilder> map, String keyValue) {
        int eq = keyValue.indexOf('=');
        String key = eq < 0 ? keyValue.trim() : keyValue.substring(0, eq).trim();
        StringBuilder value = new StringBuilder(eq < 0 ? "" : keyValue.substring(eq + 1));
        map.put(key, value);
        return value;
    }

    private String get(String key) {
        StringBuilder v = status.get(key);
        return v == null ? "" : v.toString();
    }

    private void statusCode(int code) {
        String className = get("class");
        String method = get("test");
        String numTests = get("numtests");
        if (!numTests.isEmpty()) tests = parseInt(numTests.trim());
        if (!get("Error").isEmpty() && other.length() < 20_000) other.append(get("Error")).append('\n');
        if (!className.isEmpty() && !method.isEmpty()) {
            switch (code) {
                case 1 -> listener.testStarted(className, method);
                case 0 -> listener.testFinished(className, method, "passed", "");
                case -1, -2 -> listener.testFinished(className, method, "failed", get("stack"));
                case -3 -> listener.testFinished(className, method, "ignored", "");
                case -4 -> listener.testFinished(className, method, "skipped", get("stack"));
                default -> {
                }
            }
        }
        status.clear();
        last = null;
    }

    private void finish() {
        if (finished) return;
        finished = true;
        String error = null;
        String shortMsg = result.containsKey("shortMsg") ? result.get("shortMsg").toString() : null;
        String longMsg = result.containsKey("longMsg") ? result.get("longMsg").toString() : null;
        if (failedRunner != null) {
            error = "INSTRUMENTATION_FAILED: " + failedRunner + (other.length() > 0 ? "\n" + other.toString().trim() : "");
        } else if (shortMsg != null || longMsg != null) {
            error = (shortMsg != null ? shortMsg : "") + (longMsg != null ? "\n" + longMsg : "");
        } else if (!inResult) {
            error = other.length() > 0 ? other.toString().trim() : "No result: the connection to the device ended";
        }
        String stream = result.containsKey("stream") ? result.get("stream").toString().trim() : "";
        listener.runFinished(tests, error == null ? null : error.trim(), stream);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return Integer.MIN_VALUE;
        }
    }
}
