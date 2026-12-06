package pro.sketchware.activities.logcat;

import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import rikka.shizuku.Shizuku;

/**
 * Streams the system log: through Shizuku (shell uid, full log of every app) or, when Sketchware has
 * {@code READ_LOGS} (e.g. granted with {@code pm grant}), with a local {@code logcat} process.
 */
final class LogcatReader {

    static final int SHIZUKU_REQUEST_CODE = 4712;
    private static final String TAG = "LogcatReader";

    /** {@code 12-06 10:20:30.123  u0_a85  1234  1300 E Tag     : message} (the uid column is optional) */
    private static final Pattern LINE = Pattern.compile(
            "^(\\d\\d-\\d\\d\\s+\\d\\d:\\d\\d:\\d\\d\\.\\d+)\\s+(?:(\\S+?):?\\s+)?(\\d+)\\s+(\\d+)\\s+([VDIWEFS])\\s+(.*?)\\s*: ?(.*)$");
    private static final Pattern APP_UID = Pattern.compile("u(\\d+)_a(\\d+)");
    private static final Pattern ISOLATED_UID = Pattern.compile("u(\\d+)_i(\\d+)");

    enum Source {NONE, SHIZUKU, READ_LOGS}

    enum State {
        /** Shizuku isn't installed / not running */
        SHIZUKU_NOT_RUNNING,
        /** Shizuku is running, permission not granted yet */
        SHIZUKU_NO_PERMISSION,
        /** Reading */
        ACTIVE
    }

    interface Callback {
        void onLine(Line line);

        void onStopped(@Nullable String error);
    }

    static final class Line {
        String time;
        int uid = -1;
        String uidName;
        int pid;
        char level;
        String tag;
        String message;
    }

    private volatile Process process;
    private volatile boolean stopped;
    private Thread thread;

    static boolean hasReadLogs(Context context) {
        return context.checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean shizukuRunning() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable e) {
            return false;
        }
    }

    static boolean shizukuGranted() {
        try {
            return shizukuRunning() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    static State state(Context context) {
        if (shizukuGranted() || hasReadLogs(context)) return State.ACTIVE;
        if (shizukuRunning()) return State.SHIZUKU_NO_PERMISSION;
        return State.SHIZUKU_NOT_RUNNING;
    }

    /** Runs {@code command} as the shell user through Shizuku (Shizuku.newProcess is private since API 12). */
    static Process shizukuProcess(String[] command) throws Exception {
        Method method = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        method.setAccessible(true);
        return (Process) method.invoke(null, command, null, null);
    }

    /** With Shizuku: also grants READ_LOGS to Sketchware, so the log keeps working when Shizuku stops. */
    static void grantReadLogsWithShizuku(Context context) {
        if (hasReadLogs(context) || !shizukuGranted()) return;
        try {
            Process p = shizukuProcess(new String[]{"pm", "grant", context.getPackageName(), android.Manifest.permission.READ_LOGS});
            p.waitFor();
        } catch (Throwable e) {
            Log.w(TAG, "pm grant READ_LOGS failed", e);
        }
    }

    static void grantReadLogsWithShizukuAsync(Context context) {
        Context app = context.getApplicationContext();
        new Thread(() -> grantReadLogsWithShizuku(app), "grant-read-logs").start();
    }

    Source start(Context context, boolean includeWarnings, Callback callback) {
        stop();
        stopped = false;
        String[] command = {"logcat", "-v", "threadtime", "-v", "uid", "-T", "3000", includeWarnings ? "*:W" : "*:E"};
        Source source;
        try {
            if (shizukuGranted()) {
                process = shizukuProcess(command);
                source = Source.SHIZUKU;
            } else if (hasReadLogs(context)) {
                process = Runtime.getRuntime().exec(command);
                source = Source.READ_LOGS;
            } else {
                return Source.NONE;
            }
        } catch (Throwable e) {
            callback.onStopped(e.getMessage());
            return Source.NONE;
        }
        Process running = process;
        thread = new Thread(() -> {
            String error = null;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
                String text;
                while (!stopped && (text = reader.readLine()) != null) {
                    Line line = parse(text);
                    if (line != null) callback.onLine(line);
                }
            } catch (Throwable e) {
                if (!stopped) error = e.getMessage();
            }
            if (!stopped) callback.onStopped(error);
        }, "logcat-reader");
        thread.start();
        return source;
    }

    void stop() {
        stopped = true;
        Process p = process;
        process = null;
        if (p != null) {
            try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
    }

    @Nullable
    static Line parse(String text) {
        Matcher m = LINE.matcher(text);
        if (!m.matches()) return null;
        Line line = new Line();
        line.time = m.group(1);
        line.uidName = m.group(2);
        line.pid = Integer.parseInt(m.group(3));
        line.level = m.group(5).charAt(0);
        line.tag = m.group(6);
        line.message = m.group(7);
        line.uid = toUid(line.uidName);
        return line;
    }

    static int toUid(@Nullable String name) {
        if (name == null || name.isEmpty()) return -1;
        Matcher app = APP_UID.matcher(name);
        if (app.matches()) return Integer.parseInt(app.group(1)) * 100000 + 10000 + Integer.parseInt(app.group(2));
        Matcher isolated = ISOLATED_UID.matcher(name);
        if (isolated.matches()) return Integer.parseInt(isolated.group(1)) * 100000 + 99000 + Integer.parseInt(isolated.group(2));
        try {
            return Integer.parseInt(name);
        } catch (NumberFormatException e) {
            return switch (name) {
                case "root" -> 0;
                case "system" -> 1000;
                case "radio" -> 1001;
                case "bluetooth" -> 1002;
                case "wifi" -> 1010;
                case "media" -> 1013;
                case "nfc" -> 1027;
                case "shell" -> 2000;
                default -> -1;
            };
        }
    }
}
