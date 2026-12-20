package pro.sketchware.deviceagent;

import android.content.Context;
import android.content.pm.PackageManager;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.core.debug.LocalAdb;
import pro.sketchware.core.debug.RemoteAdbCommands;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDebugSettings;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.core.debug.RemoteEndpoint;
import rikka.shizuku.Shizuku;

/**
 * Sketchware Arena — the project's app on THIS phone (the real one), for the AI Agent's {@code sk-device}.
 * Shell access comes from Shizuku (shell user) or, without it, from Wireless debugging of this phone (the ADB
 * connection of Run → debugging on this phone). Same tools as the emulators: {@code uiautomator dump} for the screen
 * elements, {@code screencap}, {@code input} for taps / swipes / text, {@code am} to (re)start, {@code pm install}.
 * <p>
 * The AI may only control the project's app (plus back and relaunch): {@link DeviceCommands} refuses taps / typing
 * when another app is on screen, and there's no home / recents key here.
 */
public final class PhoneAgentDevice implements AgentDevice {

    private static final int MAX_NODES = 300;
    private static final String DUMP = "/data/local/tmp/sk_agent_ui.xml";

    /** Runs shell commands as the shell user (also used by Dev Tools → Test conditions). */
    public interface Shell {
        String name();

        /** Text output; throws when the command fails. */
        String run(String command, int timeoutSeconds) throws IOException;

        /** Raw output (screencap). */
        byte[] bytes(String command, int timeoutSeconds) throws IOException;

        /** pm install of this APK, returns the installer's answer. */
        String install(File apk) throws IOException;
    }

    private final Context context;
    private final String packageName;
    private final Shell shell;
    /** Device time of the last {@link #clearCrashes} (logcat -T), null = everything. */
    @Nullable
    private String crashSince;

    private PhoneAgentDevice(Context context, String packageName, Shell shell) {
        this.context = context.getApplicationContext();
        this.packageName = packageName;
        this.shell = shell;
    }

    // ------------------------------------------------------------------ availability

    /** Shizuku is running and Sketchware may use it. */
    public static boolean shizukuReady() {
        try {
            return Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Wireless debugging is set up for this phone (no network I/O). */
    public static boolean adbConfigured(Context context) {
        return selfTarget(context, false) != null;
    }

    @Nullable
    private static RemoteDeviceTarget selfTarget(Context context, boolean probePort) {
        try {
            RemoteDeviceTarget target = new RemoteDebugSettings(context).getTarget();
            if (LocalAdb.isSelf(context, target)) return target;
        } catch (Throwable ignored) {
        }
        try {
            RemoteDeviceTarget active = RemoteDebugManager.get(context).getActiveTarget();
            if (active != null && LocalAdb.isSelf(context, active)) return active;
        } catch (Throwable ignored) {
        }
        if (probePort) {
            try {
                if (LocalAdb.isPortOpen()) return RemoteDeviceTarget.manual(new RemoteEndpoint(LocalAdb.HOST, LocalAdb.PORT));
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Shizuku runs, but Sketchware wasn't allowed to use it yet. */
    public static boolean shizukuNeedsPermission() {
        try {
            return Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    /** A shell as the shell user (Shizuku first, else Wireless debugging of this phone), or null. Background thread. */
    @Nullable
    public static Shell openShell(Context context) {
        if (shizukuReady()) return new ShizukuShell();
        RemoteDeviceTarget target = selfTarget(context, true);
        return target != null ? new AdbShell(context, target) : null;
    }

    /** The phone as a test device, or null when neither Shizuku nor Wireless debugging is available. Background thread. */
    @Nullable
    public static PhoneAgentDevice create(Context context, String packageName) {
        if (shizukuReady()) return new PhoneAgentDevice(context, packageName, new ShizukuShell());
        RemoteDeviceTarget target = selfTarget(context, true);
        if (target != null) return new PhoneAgentDevice(context, packageName, new AdbShell(context, target));
        return null;
    }

    // ------------------------------------------------------------------ AgentDevice

    @Override
    public String label() {
        return "This phone (" + shell.name() + ")";
    }

    @Override
    public String packageName() {
        return packageName;
    }

    private static final Pattern SIZE = Pattern.compile("(\\d+)x(\\d+)");

    @Override
    public int[] screenSize() throws IOException {
        String out = shell.run("wm size", 10);
        // "Physical size: 1080x2400" and maybe "Override size: …" (the last one applies)
        int[] size = null;
        Matcher m = SIZE.matcher(out);
        while (m.find()) size = new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        if (size == null) {
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            return new int[]{dm.widthPixels, dm.heightPixels};
        }
        // portrait/landscape: wm size is the natural orientation
        String rotation = "";
        try {
            rotation = shell.run("dumpsys input | grep -m1 -E 'SurfaceOrientation|orientation=' || true", 10);
        } catch (IOException ignored) {
        }
        if (rotation.matches("(?s).*(SurfaceOrientation: [13]|orientation=[13]).*")) return new int[]{size[1], size[0]};
        return size;
    }

    @Override
    public UiTree ui() throws IOException {
        String xml = shell.run("uiautomator dump " + DUMP + " >/dev/null 2>&1; cat " + DUMP + "; rm -f " + DUMP, 30);
        int start = xml.indexOf("<?xml");
        if (start < 0) start = xml.indexOf("<hierarchy");
        if (start < 0) {
            throw new IOException("couldn't read the screen (uiautomator dump: " + shorten(xml.trim(), 200)
                    + "). An animation or a secure screen can block it: wait a second and try again");
        }
        return UiTree.parseUiAutomator(xml.substring(start), MAX_NODES);
    }

    @Nullable
    @Override
    public byte[] screenshot() throws IOException {
        byte[] png = shell.bytes("screencap -p", 30);
        return png.length < 100 ? null : png;
    }

    @Override
    public void tap(int x, int y) throws IOException {
        shell.run("input tap " + x + " " + y, 15);
    }

    @Override
    public void longPress(int x, int y) throws IOException {
        shell.run("input swipe " + x + " " + y + " " + x + " " + y + " 800", 15);
    }

    @Override
    public void swipe(int x1, int y1, int x2, int y2, int durationMs) throws IOException {
        shell.run("input swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + Math.max(50, durationMs), 20);
    }

    @Override
    public void type(String text, boolean clear) throws IOException {
        if (clear) {
            StringBuilder dels = new StringBuilder("input keyevent KEYCODE_MOVE_END; input keyevent");
            for (int i = 0; i < 80; i++) dels.append(" 67");
            shell.run(dels.toString(), 20);
        }
        if (text.isEmpty()) return;
        // `input text`: a space is %s; the text is one single-quoted shell word
        String escaped = text.replace(" ", "%s").replace("'", "'\\''");
        shell.run("input text '" + escaped + "'", 20);
    }

    @Override
    public boolean canType(String text) {
        // `input text` only types ASCII (and "%s" means a space)
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7E) return false;
        }
        return !text.contains("%");
    }

    @Override
    public void key(String key) throws IOException {
        String code = switch (key) {
            case "back" -> "KEYCODE_BACK";
            case "enter" -> "KEYCODE_ENTER";
            case "tab" -> "KEYCODE_TAB";
            case "delete" -> "KEYCODE_DEL";
            default -> throw new IOException("only back, enter, tab and delete on this phone (the AI may only use the project's app)");
        };
        shell.run("input keyevent " + code, 10);
    }

    @Override
    public void launch() throws IOException {
        RemoteAdbCommands.validatePackage(packageName);
        String activity = shell.run("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER " + packageName
                + " | tail -n 1", 15).trim();
        if (!activity.contains("/")) {
            throw new IOException(packageName + " isn't installed on this phone: run `sk-device install`");
        }
        shell.run("am force-stop " + packageName + "; am start -W -n " + activity + " >/dev/null", 30);
        // wait until it's on screen (or crashed)
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            if (packageName.equals(foreground())) return;
            if (!crashes().isEmpty()) return;
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new IOException("the app didn't come to the screen in 15 s");
    }

    /** The package of the activity on top ("" when unknown). */
    String foreground() {
        try {
            String out = shell.run("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity|ResumedActivity' || true", 15);
            Matcher m = Pattern.compile("\\s([a-zA-Z0-9_.]+)/").matcher(out);
            return m.find() ? m.group(1) : "";
        } catch (IOException e) {
            return "";
        }
    }

    @Override
    public String install(File apk) throws IOException {
        if (apk == null || !apk.isFile()) throw new IOException("no APK to install (build the project first)");
        String answer = shell.install(apk);
        launch();
        return answer;
    }

    @Override
    public void clearCrashes() {
        try {
            crashSince = shell.run("date '+%m-%d %H:%M:%S.000'", 10).trim();
        } catch (IOException e) {
            crashSince = null;
        }
    }

    @Override
    public String crashes() throws IOException {
        String since = crashSince;
        String cmd = "logcat -d -b crash -v brief" + (since != null && since.matches("[0-9: .-]+") ? " -T '" + since + "'" : "") + " || true";
        String log = shell.run(cmd, 20);
        // only the crashes of the app under test
        StringBuilder out = new StringBuilder();
        boolean inApp = false;
        for (String line : log.split("\n")) {
            if (line.contains("FATAL EXCEPTION") || line.contains("Process: ")) {
                if (line.contains("Process: ")) inApp = line.contains("Process: " + packageName);
                else inApp = false;
            }
            if (inApp || line.contains("Process: " + packageName)) out.append(line).append('\n');
        }
        return out.toString().trim();
    }

    @Override
    public String logcat(int lines) {
        try {
            int n = Math.max(10, Math.min(lines, 2000));
            String pid = shell.run("pidof " + packageName + " || true", 10).trim();
            String cmd = pid.matches("\\d+( \\d+)*") ? "logcat -d -v brief -t " + n + " --pid=" + pid.split(" ")[0]
                    : "logcat -d -v brief -t " + n + " | grep -F '" + packageName + "' || true";
            return shell.run(cmd, 20);
        } catch (IOException e) {
            return "";
        }
    }

    /** The end of a test: the app is closed (force-stop). Background thread. */
    public void closeApp() {
        try {
            shell.run("am force-stop " + packageName, 10);
        } catch (Throwable ignored) {
        }
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    // ------------------------------------------------------------------ Shizuku

    private static final class ShizukuShell implements Shell {

        @Override
        public String name() {
            return "Shizuku";
        }

        private static Process start(String command) throws IOException {
            try {
                Method method = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
                method.setAccessible(true);
                return (Process) method.invoke(null, new String[]{"sh", "-c", command}, null, null);
            } catch (Throwable e) {
                throw new IOException("Shizuku: " + (e.getCause() != null ? e.getCause() : e));
            }
        }

        private static byte[] readAll(InputStream in, long max) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > max) throw new IOException("too much output");
            }
            return out.toByteArray();
        }

        private static byte[] exec(String command, int timeoutSeconds, long max, boolean failOnExit) throws IOException {
            Process p = start(command);
            AtomicReference<byte[]> result = new AtomicReference<>();
            AtomicReference<IOException> error = new AtomicReference<>();
            Thread reader = new Thread(() -> {
                try {
                    result.set(readAll(p.getInputStream(), max));
                } catch (IOException e) {
                    error.set(e);
                }
            }, "shizuku-read");
            reader.start();
            Thread errReader = new Thread(() -> {
                try {
                    readAll(p.getErrorStream(), 1 << 20);
                } catch (IOException ignored) {
                }
            }, "shizuku-err");
            errReader.start();
            try {
                if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    p.destroy();
                    throw new IOException("timed out after " + timeoutSeconds + " s: " + command);
                }
                reader.join(5000);
            } catch (InterruptedException e) {
                p.destroy();
                Thread.currentThread().interrupt();
                throw new IOException("stopped");
            }
            if (error.get() != null) throw error.get();
            byte[] out = result.get() == null ? new byte[0] : result.get();
            if (failOnExit && p.exitValue() != 0) {
                throw new IOException(new String(out, StandardCharsets.UTF_8).trim() + " (exit " + p.exitValue() + ")");
            }
            return out;
        }

        @Override
        public String run(String command, int timeoutSeconds) throws IOException {
            return new String(exec(command, timeoutSeconds, 4 << 20, true), StandardCharsets.UTF_8);
        }

        @Override
        public byte[] bytes(String command, int timeoutSeconds) throws IOException {
            return exec(command, timeoutSeconds, 40 << 20, false);
        }

        @Override
        public String install(File apk) throws IOException {
            Process p = start("pm install -r -t -S " + apk.length());
            try (InputStream in = new FileInputStream(apk); OutputStream out = p.getOutputStream()) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            try {
                if (!p.waitFor(180, TimeUnit.SECONDS)) {
                    p.destroy();
                    throw new IOException("pm install timed out");
                }
            } catch (InterruptedException e) {
                p.destroy();
                Thread.currentThread().interrupt();
                throw new IOException("stopped");
            }
            String answer = new String(readAll(p.getInputStream(), 1 << 20), StandardCharsets.UTF_8).trim();
            String err = new String(readAll(p.getErrorStream(), 1 << 20), StandardCharsets.UTF_8).trim();
            if (!answer.contains("Success")) throw new IOException("pm install: " + (answer + " " + err).trim());
            return "installed on this phone";
        }
    }

    // ------------------------------------------------------------------ Wireless debugging (ADB to this phone)

    private static final class AdbShell implements Shell {
        private final Context context;
        private final RemoteDeviceTarget target;

        AdbShell(Context context, RemoteDeviceTarget target) {
            this.context = context.getApplicationContext();
            this.target = target;
        }

        @Override
        public String name() {
            return "Wireless debugging";
        }

        private <T> T call(int timeoutSeconds, RemoteDebugManager.DeviceTask<T> task) throws IOException {
            RemoteDebugManager manager = RemoteDebugManager.get(context);
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<T> result = new AtomicReference<>();
            AtomicReference<String> error = new AtomicReference<>();
            boolean started = false;
            // another ADB job (a debugger session, tests…) may be running: wait a little for it
            for (int i = 0; i < 20 && !started; i++) {
                started = manager.run(target, timeoutSeconds, task, new RemoteDebugManager.DeviceCallback<T>() {
                    @Override
                    public void onResult(T r) {
                        result.set(r);
                        done.countDown();
                    }

                    @Override
                    public void onError(String reason) {
                        error.set(reason);
                        done.countDown();
                    }
                });
                if (!started) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("stopped");
                    }
                }
            }
            if (!started) throw new IOException("ADB is busy with another job (debugger, tests…): stop it and try again");
            try {
                if (!done.await(timeoutSeconds + 20L, TimeUnit.SECONDS)) throw new IOException("ADB timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("stopped");
            }
            if (error.get() != null) throw new IOException(error.get());
            return result.get();
        }

        @Override
        public String run(String command, int timeoutSeconds) throws IOException {
            String r = call(timeoutSeconds, (commands, user) -> commands.shell(command));
            return r == null ? "" : r;
        }

        @Override
        public byte[] bytes(String command, int timeoutSeconds) throws IOException {
            byte[] r = call(timeoutSeconds, (commands, user) -> commands.exec(command, 40L << 20));
            return r == null ? new byte[0] : r;
        }

        @Override
        public String install(File apk) throws IOException {
            call(240, (commands, user) -> {
                commands.install(apk, user, percent -> {
                });
                return Boolean.TRUE;
            });
            return "installed on this phone";
        }
    }

    /** For the hint in the agent settings: how the phone would be controlled now. */
    public static String availability(Context context) {
        if (shizukuReady()) return "Shizuku";
        if (adbConfigured(context)) return "Wireless debugging";
        return "";
    }
}
