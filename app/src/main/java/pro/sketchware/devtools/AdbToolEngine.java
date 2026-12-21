package pro.sketchware.devtools;

import android.content.Context;
import android.os.Environment;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import pro.sketchware.R;
import pro.sketchware.core.debug.LocalAdb;
import pro.sketchware.core.debug.RemoteAdbCommands;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDebugSettings;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.core.debug.RemoteEndpoint;

/**
 * Sketchware Arena — Dev Tools → ADB Tool: runs {@code adb …} command lines over the real ADB protocol (libadb,
 * the same connection as Run / the debugger: Wireless debugging of this phone or of another device). Every command
 * goes to the adbd service the desktop adb client uses for it — {@code shell,v2,raw:} (stdout, stderr and the exit
 * code apart), {@code exec:}, {@code sync:} (push / pull / ls), the streamed package install, {@code reboot:},
 * {@code root:}, {@code tcpip:}, {@code jdwp:}, {@code abb_exec:}… Host commands (connect, pair, devices…) work on
 * Sketchware's connection, which plays the adb server here.
 */
final class AdbToolEngine {

    interface Output {
        void stdout(String text);

        void stderr(String text);

        /** Lines from the tool itself (what runs, saved files…). */
        void info(String text);

        /** A one-line progress (push / pull / install), null clears it. */
        void progress(@Nullable String text);

        /** Binary output saved as a PNG (e.g. exec-out screencap -p). */
        void image(File file);
    }

    /** Thrown when no device is connected / chosen: the UI offers the connection sheet. */
    static final class NoDeviceException extends IOException {
        NoDeviceException(String message) {
            super(message);
        }
    }

    private static final int TIMEOUT = 1800;
    private static final int SYNC_DATA_MAX = 64 * 1024;

    private final Context context;
    private final Output out;
    private final RemoteDebugManager manager;
    private volatile boolean stopped;
    private volatile boolean inDeviceCall;
    private final AtomicReference<RemoteAdbCommands.Channel> channel = new AtomicReference<>();
    /** Set when the last run failed because nothing is connected. */
    volatile boolean needsConnection;

    AdbToolEngine(Context context, Output out) {
        this.context = context.getApplicationContext();
        this.out = out;
        manager = RemoteDebugManager.get(this.context);
    }

    boolean isStopped() {
        return stopped;
    }

    /** Stops the running command (any thread). */
    void stop() {
        if (stopped) return;
        stopped = true;
        RemoteAdbCommands.Channel c = channel.getAndSet(null);
        if (c != null) {
            new Thread(() -> {
                try {
                    c.close();
                } catch (Exception ignored) {
                }
            }, "adb-tool-stop").start();
        } else if (inDeviceCall) {
            manager.cancelOperation(); // still connecting ("Allow debugging?", finding the device…)
        }
    }

    // ------------------------------------------------------------------ script

    /** Runs every line of a saved command (background thread). Returns the exit code of the last line. */
    int run(String script) {
        stopped = false;
        needsConnection = false;
        List<String> lines = new ArrayList<>();
        for (String line : script.split("\\r?\\n")) {
            String l = line.trim();
            if (!l.isEmpty() && !l.startsWith("#")) lines.add(l);
        }
        int code = 0;
        for (String line : lines) {
            if (stopped) break;
            if (lines.size() > 1) out.info("$ " + line + "\n");
            try {
                code = runLine(line);
            } catch (NoDeviceException e) {
                needsConnection = true;
                out.stderr("adb: error: " + e.getMessage() + "\n");
                return 1;
            } catch (Exception e) {
                if (stopped) break;
                printError(e);
                code = 1;
            } finally {
                service = null;
                out.progress(null);
            }
        }
        return stopped ? 130 : code;
    }

    /** A failure inside the device task: keeps the original exception (class, cause, stack) for the details. */
    static final class DeviceException extends IOException {
        DeviceException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }

    /** A failure of the connection itself (connecting, timeout, lost connection), reported by RemoteDebugManager. */
    static final class ConnectionException extends IOException {
        ConnectionException(String message) {
            super(message);
        }
    }

    /** The ADB service of the running command (for the error details). */
    private volatile String service;

    private static String message(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m.trim();
    }

    /** What an error from libadb / adbd means. */
    @Nullable
    private static String hint(Throwable root) {
        String m = root.getMessage() == null ? "" : root.getMessage();
        if (m.startsWith("Stream closed")) {
            return "adbd closed this stream before Sketchware finished with it: the command ended early, adbd refused it, "
                    + "or the connection dropped.";
        }
        if (m.contains("actively rejected")) {
            return "adbd refused this service: this Android version doesn't have it, or it needs root (adb root) "
                    + "or a debuggable build.";
        }
        if (m.contains("connection closed")) return "The device closed the stream before the answer was complete.";
        if (root instanceof java.net.SocketException || root instanceof java.io.EOFException) {
            return "The connection to the device dropped. Check Wireless debugging is still on and try again.";
        }
        if (root instanceof SecurityException) return "Android refused the request (permission).";
        return null;
    }

    /** "adb: error: …" and, under it, what failed: the service, the exception chain and where it was thrown. */
    private void printError(Exception e) {
        Throwable root = e instanceof DeviceException && e.getCause() != null ? e.getCause() : e;
        out.stderr("adb: error: " + message(root) + "\n");
        StringBuilder d = new StringBuilder();
        String h = hint(root);
        if (h != null) d.append("  ").append(h).append('\n');
        String s = service;
        if (s != null) d.append("  ADB service: ").append(s.replace('\u0000', ' ')).append('\n');
        if (e instanceof ConnectionException) {
            RemoteDeviceTarget t = target();
            if (t != null) d.append("  device: ").append(t.displayName()).append(" (").append(t.host).append(':').append(t.port).append(")\n");
            String status = manager.getStatus();
            if (status != null && !status.isEmpty()) d.append("  connection: ").append(status).append('\n');
        }
        StackTraceElement[] stack = root.getStackTrace();
        boolean ours = root instanceof IOException && stack.length > 0
                && stack[0].getClassName().startsWith(AdbToolEngine.class.getName());
        if (!ours && !(e instanceof ConnectionException)) {
            int depth = 0;
            for (Throwable t = root; t != null && depth < 4; t = t.getCause(), depth++) {
                d.append(depth == 0 ? "  " : "  caused by: ").append(t.getClass().getName()).append(": ")
                        .append(t.getMessage()).append('\n');
            }
            for (int i = 0; i < Math.min(5, stack.length); i++) d.append("    at ").append(stack[i]).append('\n');
        }
        if (d.length() > 0) out.info(d.toString());
    }

    // ------------------------------------------------------------------ tokens

    /** A token and where its raw text started in the line. */
    private record Token(String value, int start) {
    }

    static List<String> split(String line) {
        List<String> values = new ArrayList<>();
        for (Token t : tokens(line)) values.add(t.value);
        return values;
    }

    private static List<Token> tokens(String s) {
        List<Token> list = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(s.charAt(i))) i++;
            if (i >= n) break;
            int start = i;
            StringBuilder b = new StringBuilder();
            while (i < n && !Character.isWhitespace(s.charAt(i))) {
                char c = s.charAt(i);
                if (c == '\'') {
                    int end = s.indexOf('\'', i + 1);
                    if (end < 0) end = n;
                    b.append(s, i + 1, end);
                    i = Math.min(n, end + 1);
                } else if (c == '"') {
                    i++;
                    while (i < n && s.charAt(i) != '"') {
                        if (s.charAt(i) == '\\' && i + 1 < n) i++;
                        b.append(s.charAt(i++));
                    }
                    i++;
                } else if (c == '\\' && i + 1 < n) {
                    b.append(s.charAt(i + 1));
                    i += 2;
                } else {
                    b.append(c);
                    i++;
                }
            }
            list.add(new Token(b.toString(), start));
        }
        return list;
    }

    /** The command for the device shell: the raw rest of the line (its quotes go to the device shell). */
    private static String rest(String line, List<Token> tokens, int from) {
        if (from >= tokens.size()) return "";
        String raw = line.substring(tokens.get(from).start).trim();
        if (from == tokens.size() - 1 && raw.length() >= 2) {
            char q = raw.charAt(0);
            if ((q == '"' || q == '\'') && raw.charAt(raw.length() - 1) == q) return tokens.get(from).value;
        }
        return raw;
    }

    // ------------------------------------------------------------------ commands

    private int runLine(String line) throws Exception {
        List<Token> tokens = tokens(line);
        if (tokens.isEmpty()) return 0;
        if (!tokens.get(0).value.equals("adb")) {
            throw new IOException(context.getString(R.string.adbtool_starts_with_adb));
        }
        int i = 1;
        // global options of the desktop client: one device is used here
        while (i < tokens.size() && tokens.get(i).value.startsWith("-")) {
            String o = tokens.get(i).value;
            i += (o.equals("-s") || o.equals("-t") || o.equals("-H") || o.equals("-P") || o.equals("-L")) ? 2 : 1;
        }
        if (i >= tokens.size()) {
            out.stdout(help());
            return 0;
        }
        String cmd = tokens.get(i).value;
        List<String> args = new ArrayList<>();
        for (int k = i + 1; k < tokens.size(); k++) args.add(tokens.get(k).value);
        switch (cmd) {
            case "help", "--help", "-h" -> {
                out.stdout(help());
                return 0;
            }
            case "version", "--version" -> {
                out.stdout("Android Debug Bridge — Sketchware Arena ADB Tool\n"
                        + "ADB protocol client: libadb-android 3.1.1 (no adb server: Sketchware talks to adbd directly)\n");
                return 0;
            }
            case "start-server" -> {
                out.stdout("* Sketchware Arena has no adb server: it connects to adbd directly *\n");
                return 0;
            }
            case "kill-server", "disconnect" -> {
                manager.disconnect();
                out.stdout(manager.isConnected() || manager.isBusy() ? "disconnecting…\n" : "disconnected everything\n");
                return 0;
            }
            case "connect" -> {
                return connect(args);
            }
            case "pair" -> {
                return pair(args);
            }
            case "devices" -> {
                return devices(args.contains("-l"));
            }
            case "get-state" -> {
                if (manager.getActiveTarget() == null) throw new NoDeviceException(context.getString(R.string.adbtool_no_device));
                out.stdout("device\n");
                return 0;
            }
            case "get-serialno" -> {
                RemoteDeviceTarget t = manager.getActiveTarget();
                if (t == null) throw new NoDeviceException(context.getString(R.string.adbtool_no_device));
                out.stdout(t.host + ":" + t.port + "\n");
                return 0;
            }
            case "wait-for-device", "wait-for-any-device", "wait-for-local-device" -> {
                device((c, user) -> null);
                return 0;
            }
            case "shell" -> {
                int k = i + 1;
                while (k < tokens.size() && tokens.get(k).value.matches("-[tTxn]+")) k++;
                String command = rest(line, tokens, k);
                if (command.isEmpty()) throw new IOException(context.getString(R.string.adbtool_no_interactive));
                return device((c, user) -> shellV2(c, command));
            }
            case "exec-out" -> {
                String command = rest(line, tokens, i + 1);
                if (command.isEmpty()) throw new IOException("exec-out needs a command");
                return device((c, user) -> raw(c, "exec:" + command, true));
            }
            case "logcat" -> {
                String extra = rest(line, tokens, i + 1);
                return device((c, user) -> shellV2(c, "exec logcat" + (extra.isEmpty() ? "" : " " + extra)));
            }
            case "install" -> {
                return device((c, user) -> install(c, args, user));
            }
            case "uninstall" -> {
                if (args.isEmpty()) throw new IOException("uninstall needs a package name");
                StringBuilder b = new StringBuilder("exec:cmd package uninstall");
                for (String a : args) b.append(' ').append(quote(a));
                return device((c, user) -> raw(c, b.toString(), false));
            }
            case "push" -> {
                return device((c, user) -> push(c, args));
            }
            case "pull" -> {
                return device((c, user) -> pull(c, args));
            }
            case "ls" -> {
                if (args.isEmpty()) throw new IOException("ls needs a device path");
                return device((c, user) -> ls(c, args.get(0)));
            }
            case "reboot" -> {
                String target = args.isEmpty() ? "" : args.get(0);
                return device((c, user) -> reply(c, "reboot:" + target, "rebooting" + (target.isEmpty() ? "" : " into " + target)));
            }
            case "root", "unroot", "remount", "disable-verity", "enable-verity", "usb" -> {
                return device((c, user) -> reply(c, cmd + ":", null));
            }
            case "tcpip" -> {
                if (args.isEmpty() || !args.get(0).matches("[0-9]{1,5}")) throw new IOException("tcpip needs a port, e.g. adb tcpip 5555");
                return device((c, user) -> reply(c, "tcpip:" + args.get(0), null));
            }
            case "jdwp" -> {
                return device((c, user) -> jdwp(c));
            }
            case "abb", "abb_exec" -> {
                if (args.isEmpty()) throw new IOException("abb needs a service, e.g. adb abb package list packages");
                return device((c, user) -> raw(c, "abb_exec:" + String.join("\u0000", args), false));
            }
            case "forward", "reverse", "emu", "sideload", "backup", "restore", "bugreport", "mdns", "install-multiple",
                 "install-multi-package", "sync", "keygen", "track-devices", "attach", "detach" ->
                    throw new IOException(context.getString(R.string.adbtool_unsupported, cmd));
            default -> throw new IOException(context.getString(R.string.adbtool_unknown, cmd));
        }
    }

    private static String quote(String a) {
        return a.matches("[A-Za-z0-9_./:=@%+,-]+") ? a : "'" + a.replace("'", "'\\''") + "'";
    }

    private String help() {
        return "Sketchware Arena — ADB Tool (real ADB protocol)\n\n"
                + "device commands:\n"
                + " adb shell COMMAND           shell,v2 service: stdout, stderr and the exit code\n"
                + " adb exec-out COMMAND        exec: raw output (binary output is saved, PNG is shown)\n"
                + " adb logcat [ARGS]           e.g. adb logcat -d -t 200   (without -d: Stop ends it)\n"
                + " adb install [-r -t -d -g] APK    streamed install (path on this phone)\n"
                + " adb uninstall [-k] PACKAGE\n"
                + " adb push LOCAL... REMOTE    sync: (LOCAL = path on this phone, folders too)\n"
                + " adb pull REMOTE... [LOCAL]  sync: (default: Download/Sketchware Arena/ADB)\n"
                + " adb ls REMOTE               sync: list a folder\n"
                + " adb reboot [bootloader|recovery|sideload|fastboot]\n"
                + " adb root | unroot | remount | disable-verity | enable-verity\n"
                + " adb tcpip PORT | usb        restart adbd on a port / USB only\n"
                + " adb jdwp                    debuggable processes (Stop ends it)\n"
                + " adb abb SERVICE ARGS...     abb_exec: binder commands, e.g. adb abb package list packages\n"
                + " adb get-state | get-serialno | wait-for-device\n\n"
                + "connection (Sketchware plays the adb server):\n"
                + " adb devices [-l]\n"
                + " adb connect HOST[:PORT]\n"
                + " adb pair HOST:PORT CODE\n"
                + " adb disconnect\n\n"
                + "A saved command can have several lines: they run one after another. Lines starting with # are skipped.\n";
    }

    // ------------------------------------------------------------------ device

    /** Runs {@code task} on the connected device (or the saved one / this phone, connecting first). */
    private <T> T device(RemoteDebugManager.DeviceTask<T> task) throws Exception {
        RemoteDeviceTarget target = target();
        if (target == null) throw new NoDeviceException(context.getString(R.string.adbtool_no_device));
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        RemoteDebugManager.DeviceTask<T> wrapped = (c, user) -> {
            try {
                return task.run(c, user);
            } catch (Exception e) {
                thrown.set(e);
                throw e;
            }
        };
        boolean started = false;
        inDeviceCall = true;
        try {
            for (int i = 0; i < 20 && !started && !stopped; i++) {
                started = manager.run(target, TIMEOUT, wrapped, new RemoteDebugManager.DeviceCallback<T>() {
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
                    if (i == 0) out.progress(context.getString(R.string.adbtool_busy_wait));
                    Thread.sleep(500);
                }
            }
            if (stopped) return null;
            if (!started) throw new IOException(context.getString(R.string.adbtool_busy));
            out.progress(null);
            while (!done.await(200, TimeUnit.MILLISECONDS)) {
                // wait; stop() closes the channel or cancels the connection
            }
        } finally {
            inDeviceCall = false;
            channel.set(null);
        }
        if (error.get() != null && !stopped) {
            Throwable t = thrown.get();
            if (t != null) throw new DeviceException(t);
            throw new ConnectionException(error.get());
        }
        return result.get();
    }

    @Nullable
    private RemoteDeviceTarget target() {
        RemoteDeviceTarget active = manager.getActiveTarget();
        if (active != null) return active;
        try {
            return new RemoteDebugSettings(context).getTarget();
        } catch (Exception ignored) {
        }
        try {
            if (LocalAdb.isPortOpen()) return RemoteDeviceTarget.manual(new RemoteEndpoint(LocalAdb.HOST, LocalAdb.PORT));
        } catch (Throwable ignored) {
        }
        return null;
    }

    private RemoteAdbCommands.Channel open(RemoteAdbCommands c, String service) throws Exception {
        if (stopped) throw new IOException("stopped");
        this.service = service;
        RemoteAdbCommands.Channel ch = c.open(service);
        channel.set(ch);
        if (stopped) {
            channel.set(null);
            try {
                ch.close();
            } catch (Exception ignored) {
            }
            throw new IOException("stopped");
        }
        return ch;
    }

    private void close(RemoteAdbCommands.Channel ch) {
        channel.compareAndSet(ch, null);
        try {
            ch.close();
        } catch (Exception ignored) {
        }
    }

    private static void readFully(InputStream in, byte[] b, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(b, off, len - off);
            if (n < 0) throw new IOException("connection closed");
            off += n;
        }
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8 | (b[off + 2] & 0xFF) << 16 | (b[off + 3] & 0xFF) << 24;
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    /** UTF-8 text arriving in chunks (a character can be cut between two). */
    private static final class Text {
        private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
        private ByteBuffer pending = ByteBuffer.allocate(0);

        String decode(byte[] data, int off, int len) {
            ByteBuffer in = ByteBuffer.allocate(pending.remaining() + len);
            in.put(pending).put(data, off, len).flip();
            CharBuffer chars = CharBuffer.allocate(in.remaining() + 4);
            decoder.decode(in, chars, false);
            pending = in.slice();
            chars.flip();
            return chars.toString();
        }
    }

    private static boolean isPng(byte[] b, int off, int len) {
        return len >= 8 && (b[off] & 0xFF) == 0x89 && b[off + 1] == 'P' && b[off + 2] == 'N' && b[off + 3] == 'G';
    }

    private static boolean isBinary(byte[] b, int off, int len) {
        if (isPng(b, off, len)) return true;
        for (int i = off; i < off + Math.min(len, 1024); i++) if (b[i] == 0) return true;
        return false;
    }

    /** Binary stdout goes to a file (screencap, gzip…): opened on the first chunk. */
    private final class BinarySink {
        File file;
        OutputStream stream;
        long size;
        boolean png;

        void start(byte[] b, int off, int len) throws IOException {
            png = isPng(b, off, len);
            File dir = outputDir();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            file = new File(dir, "adb-" + stamp + (png ? ".png" : ".bin"));
            stream = new FileOutputStream(file);
        }

        void write(byte[] b, int off, int len) throws IOException {
            stream.write(b, off, len);
            size += len;
            if ((size & 0xFFFFF) < len) out.progress(formatSize(size));
        }

        void finish() {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
            out.progress(null);
            out.info(context.getString(R.string.adbtool_saved_binary, formatSize(size), file.getAbsolutePath()) + "\n");
            if (png) out.image(file);
        }
    }

    /** shell,v2,raw: — packets [id][len LE][data]: 1 stdout, 2 stderr, 3 exit code, 4 close stdin. */
    private int shellV2(RemoteAdbCommands c, String command) throws Exception {
        RemoteAdbCommands.Channel ch = open(c, "shell,v2,raw:" + command);
        try {
            try {
                ch.output().write(new byte[]{4, 0, 0, 0, 0}); // no stdin: commands reading it see EOF
                ch.output().flush();
            } catch (IOException finishedAlready) {
                // a quick command can end (and adbd close the stream) before this: its output is still queued
            }
            InputStream in = ch.input();
            Text stdout = new Text(), stderr = new Text();
            BinarySink binary = null;
            boolean first = true, sawStdout = false;
            byte[] header = new byte[1];
            byte[] lenBytes = new byte[4];
            byte[] buffer = new byte[64 * 1024];
            while (true) {
                int n = in.read(header, 0, 1);
                if (n < 0) break;
                if (n == 0) continue;
                readFully(in, lenBytes, 4);
                int id = header[0];
                int len = le32(lenBytes, 0);
                if (first && (id < 0 || id > 5 || len < 0 || len > (16 << 20))) {
                    // not the shell protocol: print raw
                    out.stdout(new String(header, 0, 1, StandardCharsets.ISO_8859_1) + new String(lenBytes, StandardCharsets.UTF_8));
                    return rawRest(in);
                }
                first = false;
                if (id == 3) {
                    byte[] code = new byte[Math.max(len, 1)];
                    readFully(in, code, len);
                    if (binary != null) binary.finish();
                    return len > 0 ? code[0] & 0xFF : 0;
                }
                int remaining = len;
                while (remaining > 0) {
                    int r = in.read(buffer, 0, Math.min(buffer.length, remaining));
                    if (r < 0) throw new IOException("connection closed");
                    remaining -= r;
                    if (id == 1) {
                        if (!sawStdout) {
                            sawStdout = true;
                            if (isBinary(buffer, 0, r)) {
                                binary = new BinarySink();
                                binary.start(buffer, 0, r);
                            }
                        }
                        if (binary != null) binary.write(buffer, 0, r);
                        else out.stdout(stdout.decode(buffer, 0, r));
                    } else if (id == 2) {
                        out.stderr(stderr.decode(buffer, 0, r));
                    }
                }
            }
            if (binary != null) binary.finish();
            if (stopped) return 130;
            out.info("(adbd closed the stream without sending the exit code)\n");
            return 255;
        } catch (IOException e) {
            if (stopped) return 130;
            throw e;
        } finally {
            close(ch);
        }
    }

    private static String readRest(InputStream in) {
        ByteArrayOutputStream answer = new ByteArrayOutputStream();
        try {
            byte[] r = new byte[4096];
            int n;
            while ((n = in.read(r)) >= 0 && answer.size() < 65536) answer.write(r, 0, n);
        } catch (IOException ignored) {
        }
        return new String(answer.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    private int rawRest(InputStream in) throws IOException {
        Text text = new Text();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) >= 0) out.stdout(text.decode(buffer, 0, n));
        return 0;
    }

    /** exec: / abb_exec: / any raw service: the output as it comes (binary → a file). */
    private int raw(RemoteAdbCommands c, String service, boolean allowBinary) throws Exception {
        RemoteAdbCommands.Channel ch = open(c, service);
        try {
            InputStream in = ch.input();
            Text text = new Text();
            BinarySink binary = null;
            boolean first = true;
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) >= 0) {
                if (n == 0) continue;
                if (first && allowBinary && isBinary(buffer, 0, n)) {
                    binary = new BinarySink();
                    binary.start(buffer, 0, n);
                }
                first = false;
                if (binary != null) binary.write(buffer, 0, n);
                else out.stdout(text.decode(buffer, 0, n));
            }
            if (binary != null) binary.finish();
            return 0;
        } catch (IOException e) {
            if (stopped) return 130;
            throw e;
        } finally {
            close(ch);
        }
    }

    /** reboot: / root: / tcpip: …: prints what adbd answers (the connection may drop: adbd restarts). */
    private int reply(RemoteAdbCommands c, String service, @Nullable String fallback) throws Exception {
        RemoteAdbCommands.Channel ch = open(c, service);
        ByteArrayOutputStream answer = new ByteArrayOutputStream();
        try {
            byte[] buffer = new byte[1024];
            int n;
            while ((n = ch.input().read(buffer)) >= 0 && answer.size() < 65536) answer.write(buffer, 0, n);
        } catch (IOException dropped) {
            // adbd restarts / the phone reboots
        } finally {
            close(ch);
        }
        String text = new String(answer.toByteArray(), StandardCharsets.UTF_8);
        if (text.isEmpty() && fallback != null) text = fallback + "\n";
        if (!text.isEmpty() && !text.endsWith("\n")) text += "\n";
        out.stdout(text);
        return 0;
    }

    /** jdwp: — every message is a 4 hex digit length and the pids of debuggable processes. */
    private int jdwp(RemoteAdbCommands c) throws Exception {
        RemoteAdbCommands.Channel ch = open(c, "jdwp:");
        try {
            InputStream in = ch.input();
            byte[] head = new byte[4];
            byte[] buffer = new byte[65536];
            while (true) {
                int first = in.read(head, 0, 1);
                if (first < 0) break;
                if (first == 0) continue;
                byte[] restHead = new byte[3];
                readFully(in, restHead, 3);
                System.arraycopy(restHead, 0, head, 1, 3);
                String hex = new String(head, StandardCharsets.US_ASCII);
                int len;
                try {
                    len = Integer.parseInt(hex, 16);
                } catch (NumberFormatException e) {
                    out.stdout(hex);
                    return rawRest(in);
                }
                readFully(in, buffer, Math.min(len, buffer.length));
                out.stdout(new String(buffer, 0, Math.min(len, buffer.length), StandardCharsets.UTF_8));
            }
            return 0;
        } catch (IOException e) {
            if (stopped) return 130;
            throw e;
        } finally {
            close(ch);
        }
    }

    // ------------------------------------------------------------------ install

    private File local(String path) {
        File f = new File(path);
        if (path.startsWith("~/")) f = new File(Environment.getExternalStorageDirectory(), path.substring(2));
        else if (!f.isAbsolute()) f = new File(Environment.getExternalStorageDirectory(), path);
        return f;
    }

    private int install(RemoteAdbCommands c, List<String> args, int user) throws Exception {
        StringBuilder flags = new StringBuilder();
        String apkPath = null;
        boolean userGiven = false;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.startsWith("-")) {
                if (a.equals("-l") || a.equals("-s") || a.equals("--streaming") || a.equals("--no-streaming")
                        || a.equals("--fastdeploy") || a.equals("--no-incremental") || a.equals("--incremental")) continue;
                flags.append(' ').append(quote(a));
                if ((a.equals("--user") || a.equals("-i") || a.equals("--install-reason") || a.equals("-p")
                        || a.equals("--abi") || a.equals("--originating-uri") || a.equals("--referrer")) && k + 1 < args.size()) {
                    if (a.equals("--user")) userGiven = true;
                    flags.append(' ').append(quote(args.get(++k)));
                }
            } else {
                apkPath = a;
            }
        }
        if (apkPath == null) throw new IOException("install needs an APK path on this phone");
        File apk = local(apkPath);
        long size = apk.length();
        if (!apk.isFile() || size == 0) throw new IOException("cannot read '" + apk.getAbsolutePath() + "'");
        String service = "exec:cmd package install" + (userGiven ? "" : " --user " + user) + flags + " -S " + size;
        out.info("Performing Streamed Install\n");
        RemoteAdbCommands.Channel ch = open(c, service);
        try (InputStream file = new FileInputStream(apk)) {
            byte[] buffer = new byte[SYNC_DATA_MAX];
            long sent = 0;
            int lastPercent = -1;
            while (sent < size) {
                int n = file.read(buffer, 0, (int) Math.min(buffer.length, size - sent));
                if (n < 0) throw new IOException("the APK changed while uploading");
                try {
                    ch.output().write(buffer, 0, n);
                    ch.output().flush();
                } catch (IOException closed) {
                    // the package manager stopped reading (bad flag, no space…): show its answer
                    String answer = readRest(ch.input());
                    if (answer.isEmpty()) throw closed;
                    out.progress(null);
                    out.stderr(answer + "\n");
                    return 1;
                }
                sent += n;
                int percent = (int) (sent * 100 / size);
                if (percent != lastPercent) {
                    out.progress(apk.getName() + ": " + percent + "%");
                    lastPercent = percent;
                }
            }
            out.progress(null);
            ByteArrayOutputStream answer = new ByteArrayOutputStream();
            byte[] r = new byte[4096];
            int n;
            while ((n = ch.input().read(r)) >= 0) answer.write(r, 0, n);
            String text = new String(answer.toByteArray(), StandardCharsets.UTF_8).trim();
            if (text.contains("Success")) {
                out.stdout(text + "\n");
                return 0;
            }
            out.stderr((text.isEmpty() ? "Failure" : text) + "\n");
            return 1;
        } catch (IOException e) {
            if (stopped) return 130;
            throw e;
        } finally {
            close(ch);
        }
    }

    // ------------------------------------------------------------------ sync: (push / pull / ls)

    private static final int S_IFMT = 0170000, S_IFDIR = 0040000, S_IFREG = 0100000, S_IFLNK = 0120000;

    private static void request(OutputStream o, String id, byte[] payload) throws IOException {
        byte[] head = new byte[8];
        byte[] idb = id.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(idb, 0, head, 0, 4);
        putLe32(head, 4, payload.length);
        o.write(head);
        if (payload.length > 0) o.write(payload);
    }

    private static String readId(byte[] h) {
        return new String(h, 0, 4, StandardCharsets.US_ASCII);
    }

    private static String failure(InputStream in, int len) throws IOException {
        byte[] msg = new byte[Math.max(0, Math.min(len, 65536))];
        readFully(in, msg, msg.length);
        return new String(msg, StandardCharsets.UTF_8);
    }

    /** STAT: {mode, size, mtime}; mode 0 = no such file. */
    private static int[] stat(RemoteAdbCommands.Channel ch, String path) throws IOException {
        request(ch.output(), "STAT", path.getBytes(StandardCharsets.UTF_8));
        ch.output().flush();
        byte[] h = new byte[16];
        readFully(ch.input(), h, 16);
        if (!readId(h).equals("STAT")) throw new IOException("sync: unexpected answer " + readId(h));
        return new int[]{le32(h, 4), le32(h, 8), le32(h, 12)};
    }

    private record Entry(String name, int mode, long size, long mtime) {
    }

    private static List<Entry> list(RemoteAdbCommands.Channel ch, String path) throws IOException {
        request(ch.output(), "LIST", path.getBytes(StandardCharsets.UTF_8));
        ch.output().flush();
        List<Entry> entries = new ArrayList<>();
        byte[] h = new byte[20];
        while (true) {
            readFully(ch.input(), h, 20);
            String id = readId(h);
            if (id.equals("DONE")) break;
            if (id.equals("FAIL")) {
                String head = new String(h, 8, 12, StandardCharsets.UTF_8);
                throw new IOException(head + failure(ch.input(), le32(h, 4) - 12));
            }
            if (!id.equals("DENT")) throw new IOException("sync: unexpected answer " + id);
            int nameLen = le32(h, 16);
            byte[] name = new byte[nameLen];
            readFully(ch.input(), name, nameLen);
            String n = new String(name, StandardCharsets.UTF_8);
            if (n.equals(".") || n.equals("..")) continue;
            entries.add(new Entry(n, le32(h, 4), le32(h, 8) & 0xFFFFFFFFL, le32(h, 12) & 0xFFFFFFFFL));
        }
        return entries;
    }

    private static void quit(RemoteAdbCommands.Channel ch) {
        try {
            request(ch.output(), "QUIT", new byte[0]);
            ch.output().flush();
        } catch (IOException ignored) {
        }
    }

    private int ls(RemoteAdbCommands c, String path) throws Exception {
        RemoteAdbCommands.Channel ch = open(c, "sync:");
        try {
            List<Entry> entries = list(ch, path);
            SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
            StringBuilder b = new StringBuilder();
            entries.sort((a, z) -> {
                boolean da = (a.mode & S_IFMT) == S_IFDIR, dz = (z.mode & S_IFMT) == S_IFDIR;
                return da != dz ? (da ? -1 : 1) : a.name.compareToIgnoreCase(z.name);
            });
            for (Entry e : entries) {
                int type = e.mode & S_IFMT;
                char t = type == S_IFDIR ? 'd' : type == S_IFLNK ? 'l' : type == S_IFREG ? '-' : '?';
                b.append(t).append(String.format(Locale.ROOT, " %10s  ", type == S_IFDIR ? "" : formatSize(e.size)))
                        .append(date.format(new Date(e.mtime * 1000))).append("  ").append(e.name)
                        .append(type == S_IFDIR ? "/" : "").append('\n');
            }
            if (entries.isEmpty()) b.append("(empty or not readable)\n");
            out.stdout(b.toString());
            quit(ch);
            return 0;
        } catch (IOException e) {
            if (stopped) return 130;
            throw e;
        } finally {
            close(ch);
        }
    }

    private int push(RemoteAdbCommands c, List<String> args) throws Exception {
        List<String> paths = new ArrayList<>();
        for (String a : args) if (!a.startsWith("-")) paths.add(a);
        if (paths.size() < 2) throw new IOException("push needs LOCAL... REMOTE");
        String remote = paths.remove(paths.size() - 1);
        RemoteAdbCommands.Channel ch = open(c, "sync:");
        long start = System.currentTimeMillis();
        long[] total = {0, 0};
        try {
            int[] st = stat(ch, remote);
            boolean remoteDir = (st[0] & S_IFMT) == S_IFDIR || remote.endsWith("/");
            if (paths.size() > 1 && !remoteDir) throw new IOException("target '" + remote + "' is not a directory");
            for (String p : paths) {
                File f = local(p);
                if (!f.exists()) throw new IOException("cannot stat '" + f.getAbsolutePath() + "': No such file or directory");
                String dest = remoteDir ? join(remote, f.getName()) : remote;
                if (f.isDirectory()) pushDir(ch, f, dest, total);
                else pushFile(ch, f, dest, total);
            }
            quit(ch);
            out.stdout(summary(total, start, "pushed"));
            return 0;
        } catch (IOException e) {
            if (stopped) return 130;
            throw e;
        } finally {
            close(ch);
        }
    }

    private static String join(String dir, String name) {
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    private void pushDir(RemoteAdbCommands.Channel ch, File dir, String remote, long[] total) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (stopped) throw new IOException("stopped");
            String dest = join(remote, child.getName());
            if (child.isDirectory()) pushDir(ch, child, dest, total);
            else pushFile(ch, child, dest, total);
        }
    }

    private void pushFile(RemoteAdbCommands.Channel ch, File file, String remote, long[] total) throws IOException {
        OutputStream o = ch.output();
        int mode = S_IFREG | (file.canExecute() ? 0755 : 0644);
        request(o, "SEND", (remote + "," + mode).getBytes(StandardCharsets.UTF_8));
        long size = file.length(), sent = 0;
        byte[] head = new byte[8];
        byte[] buffer = new byte[SYNC_DATA_MAX];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            int lastPercent = -1;
            while ((n = in.read(buffer)) > 0) {
                System.arraycopy("DATA".getBytes(StandardCharsets.US_ASCII), 0, head, 0, 4);
                putLe32(head, 4, n);
                o.write(head);
                o.write(buffer, 0, n);
                o.flush();
                sent += n;
                int percent = size == 0 ? 100 : (int) (sent * 100 / size);
                if (percent != lastPercent) {
                    out.progress(file.getName() + ": " + percent + "%");
                    lastPercent = percent;
                }
            }
        }
        System.arraycopy("DONE".getBytes(StandardCharsets.US_ASCII), 0, head, 0, 4);
        putLe32(head, 4, (int) (file.lastModified() / 1000));
        o.write(head);
        o.flush();
        byte[] h = new byte[8];
        readFully(ch.input(), h, 8);
        String id = readId(h);
        if (id.equals("FAIL")) throw new IOException("failed to copy '" + file.getPath() + "' to '" + remote + "': " + failure(ch.input(), le32(h, 4)));
        if (!id.equals("OKAY")) throw new IOException("sync: unexpected answer " + id);
        out.info(file.getPath() + " → " + remote + " (" + formatSize(sent) + ")\n");
        total[0]++;
        total[1] += sent;
    }

    static File outputDir() throws IOException {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Sketchware Arena/ADB");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir.getAbsolutePath());
        return dir;
    }

    private int pull(RemoteAdbCommands c, List<String> args) throws Exception {
        List<String> paths = new ArrayList<>();
        for (String a : args) if (!a.startsWith("-")) paths.add(a);
        if (paths.isEmpty()) throw new IOException("pull needs REMOTE... [LOCAL]");
        File localTarget;
        if (paths.size() >= 2) {
            localTarget = local(paths.remove(paths.size() - 1));
        } else {
            localTarget = outputDir();
        }
        RemoteAdbCommands.Channel ch = open(c, "sync:");
        long start = System.currentTimeMillis();
        long[] total = {0, 0};
        try {
            boolean localDir = localTarget.isDirectory() || paths.size() > 1;
            if (localDir && !localTarget.isDirectory() && !localTarget.mkdirs()) {
                throw new IOException("cannot create '" + localTarget.getAbsolutePath() + "'");
            }
            for (String remote : paths) {
                int[] st = stat(ch, remote);
                if (st[0] == 0) throw new IOException("remote object '" + remote + "' does not exist");
                String name = remote.replaceAll("/+$", "");
                name = name.substring(name.lastIndexOf('/') + 1);
                if (name.isEmpty()) name = "root";
                File dest = localDir ? new File(localTarget, name) : localTarget;
                if ((st[0] & S_IFMT) == S_IFDIR) pullDir(ch, remote, dest, total);
                else pullFile(ch, remote, dest, st[1] & 0xFFFFFFFFL, st[2], total);
            }
            quit(ch);
            out.stdout(summary(total, start, "pulled"));
            return 0;
        } catch (IOException e) {
            if (stopped) return 130;
            throw e;
        } finally {
            close(ch);
        }
    }

    private void pullDir(RemoteAdbCommands.Channel ch, String remote, File dest, long[] total) throws IOException {
        if (!dest.isDirectory() && !dest.mkdirs()) throw new IOException("cannot create '" + dest.getAbsolutePath() + "'");
        for (Entry e : list(ch, remote)) {
            if (stopped) throw new IOException("stopped");
            String child = join(remote, e.name);
            int type = e.mode & S_IFMT;
            if (type == S_IFDIR) pullDir(ch, child, new File(dest, e.name), total);
            else if (type == S_IFREG || type == S_IFLNK) pullFile(ch, child, new File(dest, e.name), e.size, (int) e.mtime, total);
        }
    }

    private void pullFile(RemoteAdbCommands.Channel ch, String remote, File dest, long size, int mtime, long[] total) throws IOException {
        request(ch.output(), "RECV", remote.getBytes(StandardCharsets.UTF_8));
        ch.output().flush();
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        byte[] h = new byte[8];
        byte[] buffer = new byte[SYNC_DATA_MAX];
        long got = 0;
        int lastPercent = -1;
        try (OutputStream file = new FileOutputStream(dest)) {
            while (true) {
                readFully(ch.input(), h, 8);
                String id = readId(h);
                int len = le32(h, 4);
                if (id.equals("DONE")) break;
                if (id.equals("FAIL")) {
                    String message = failure(ch.input(), len);
                    file.close();
                    dest.delete();
                    throw new IOException("failed to pull '" + remote + "': " + message);
                }
                if (!id.equals("DATA") || len < 0 || len > buffer.length) throw new IOException("sync: unexpected answer " + id);
                readFully(ch.input(), buffer, len);
                file.write(buffer, 0, len);
                got += len;
                int percent = size <= 0 ? -1 : (int) Math.min(100, got * 100 / size);
                if (percent != lastPercent) {
                    out.progress(dest.getName() + ": " + (percent < 0 ? formatSize(got) : percent + "%"));
                    lastPercent = percent;
                }
            }
        }
        if (mtime > 0) dest.setLastModified(mtime * 1000L);
        out.info(remote + " → " + dest.getAbsolutePath() + " (" + formatSize(got) + ")\n");
        total[0]++;
        total[1] += got;
    }

    private static String summary(long[] total, long start, String verb) {
        double seconds = Math.max(0.001, (System.currentTimeMillis() - start) / 1000.0);
        return String.format(Locale.ROOT, "%d file%s %s. %.1f MB/s (%d bytes in %.3fs)\n", total[0], total[0] == 1 ? "" : "s",
                verb, total[1] / seconds / 1048576.0, total[1], seconds);
    }

    static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0);
    }

    // ------------------------------------------------------------------ host commands

    private int devices(boolean long_) throws Exception {
        StringBuilder b = new StringBuilder("List of devices attached\n");
        RemoteDeviceTarget t = manager.getActiveTarget();
        if (t != null) {
            String line = t.host + ":" + t.port + "\tdevice";
            if (long_) {
                String props = device((c, user) -> c.shell("echo \"$(getprop ro.product.name) $(getprop ro.product.model) $(getprop ro.product.device)\""));
                String[] p = props == null ? new String[0] : props.trim().split(" ");
                if (p.length >= 3) line += " product:" + p[0] + " model:" + p[1].replace(' ', '_') + " device:" + p[2];
            }
            b.append(line).append('\n');
        }
        out.stdout(b.append('\n').toString());
        return 0;
    }

    private boolean waitIdle(int seconds) throws InterruptedException {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (manager.isBusy()) {
            if (stopped) {
                manager.cancelOperation();
                return false;
            }
            if (System.currentTimeMillis() > end) return false;
            String status = manager.getStatus();
            if (status != null) out.progress(status);
            Thread.sleep(250);
        }
        out.progress(null);
        return true;
    }

    private static RemoteEndpoint endpoint(String text, int defaultPort) throws IOException {
        String host = text;
        int port = defaultPort;
        int colon = text.lastIndexOf(':');
        if (colon > 0 && text.indexOf(':') == colon) {
            host = text.substring(0, colon);
            try {
                port = Integer.parseInt(text.substring(colon + 1));
            } catch (NumberFormatException e) {
                throw new IOException("bad port in '" + text + "'");
            }
        }
        if (port <= 0) throw new IOException("'" + text + "' needs a port (HOST:PORT)");
        try {
            return new RemoteEndpoint(host, port);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage());
        }
    }

    private int connect(List<String> args) throws Exception {
        if (args.isEmpty()) throw new IOException("usage: adb connect HOST[:PORT]");
        RemoteEndpoint e = endpoint(args.get(0), 5555);
        if (!waitIdle(30) || !manager.connect(e)) throw new IOException(context.getString(R.string.adbtool_busy));
        waitIdle(160);
        if (manager.isConnected()) {
            out.stdout("connected to " + e + " (" + manager.getConnectedName() + ")\n");
            return 0;
        }
        out.stderr("failed to connect to " + e + ": " + manager.getStatus() + "\n");
        return 1;
    }

    private int pair(List<String> args) throws Exception {
        if (args.size() < 2) throw new IOException("usage: adb pair HOST:PORT CODE  (the code from Wireless debugging → Pair device with pairing code)");
        RemoteEndpoint e = endpoint(args.get(0), 0);
        String code = args.get(1).trim();
        if (!code.matches("[0-9]{6}")) throw new IOException("the pairing code has 6 digits");
        if (!waitIdle(30) || !manager.pair(e, code)) throw new IOException(context.getString(R.string.adbtool_busy));
        waitIdle(160);
        String status = manager.getStatus();
        if (manager.isConnected()) {
            out.stdout("Successfully paired to " + e + "\nconnected to " + manager.getConnectedName() + "\n");
            return 0;
        }
        out.stdout(status == null ? "" : status + "\n");
        return status != null && status.toLowerCase(Locale.ROOT).contains("error") ? 1 : 0;
    }
}
