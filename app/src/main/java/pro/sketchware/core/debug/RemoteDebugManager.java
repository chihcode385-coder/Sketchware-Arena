package pro.sketchware.core.debug;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.muntashirakon.adb.AdbStream;
import pro.sketchware.R;

/** One explicit remote device, with serialized operations and a bounded, in-memory log buffer. */
public final class RemoteDebugManager {
    private static RemoteDebugManager instance;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final RemoteLogBuffer logs = new RemoteLogBuffer();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AtomicBoolean notificationPending = new AtomicBoolean();
    private final RemoteDebugSettings settings;
    private final AdbDiscovery discovery;
    private int discoveryScreens;
    private volatile boolean allowAutoReconnect = true;
    private volatile long nextAutoAttempt;
    private volatile AdbSocketBridge bridge;
    private volatile AdbStream logStream;
    private volatile String status;
    private volatile boolean connected;
    private volatile boolean failed;
    private volatile boolean cancelled;
    private volatile boolean timedOut;
    private volatile String logPackage = "";
    // Accessed only by worker; the UI never waits on libadb's internal locks.
    private RemoteAdbClient client;
    private RemoteEndpoint endpoint;
    private RemoteDeviceTarget activeTarget;
    private volatile String connectedName = "";
    private final Runnable healthCheck = new Runnable() {
        @Override public void run() {
            if (discoveryScreens == 0) return;
            if (connected && !busy.get()) worker.execute(() -> {
                if (busy.get() || client == null || activeTarget == null) return;
                DiscoveredAdbService current = AdbServiceSelector.connectionFor(discovery.snapshot(), activeTarget);
                if (!client.isConnected() || current != null && !current.endpoint.equals(endpoint)
                        && !LocalAdb.isLocal(endpoint)) {
                    closeConnection();
                    setStatus(text(R.string.remote_debug_finding_connection));
                    main.post(RemoteDebugManager.this::maybeReconnect);
                }
            });
            maybeReconnect();
            main.postDelayed(this, 5000);
        }
    };

    private RemoteDebugManager(Context context) {
        this.context = context.getApplicationContext();
        settings = new RemoteDebugSettings(this.context);
        discovery = new AdbDiscovery(this.context, this::onDiscoveryChanged);
        status = text(R.string.remote_debug_disconnected);
    }

    public static synchronized RemoteDebugManager get(Context context) {
        if (instance == null) instance = new RemoteDebugManager(context);
        return instance;
    }

    public boolean isBusy() { return busy.get(); }
    public boolean isConnected() { return connected; }
    /** Connected to this phone through 127.0.0.1:5555 (works without Wi-Fi). */
    public boolean isLocalConnection() { return connected && LocalAdb.isLocal(endpoint); }
    public boolean hasFailed() { return failed; }
    public boolean isLogging() { return logStream != null; }
    public String getStatus() { return status; }
    public String getLogPackage() { return logPackage; }
    public String getConnectedName() { return connectedName; }
    public List<DiscoveredAdbService> getDiscoveredServices() { return discovery.snapshot(); }
    public boolean hasDiscoveryFailed() { return discovery.hasFailed(); }
    public void restartDiscovery() { discovery.restart(); }

    public AutoCloseable discover() {
        if (discoveryScreens++ == 0) main.postDelayed(healthCheck, 5000);
        AdbDiscovery.Scan scan = discovery.acquire();
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (!closed.compareAndSet(false, true)) return;
            discoveryScreens--;
            if (discoveryScreens == 0) main.removeCallbacks(healthCheck);
            scan.close();
        };
    }
    public void addListener(Runnable listener) { listeners.add(listener); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }

    public RemoteLogBuffer.Snapshot getLogs(long afterSequence, long generation) { return logs.snapshot(afterSequence, generation); }
    public void clearLogs() { logs.clear(); notifyChanged(); }

    public boolean pair(RemoteEndpoint pairingEndpoint, String code) {
        return pairAndConnect(new DiscoveredAdbService("", DiscoveredAdbService.PAIRING, pairingEndpoint), code, null);
    }

    public boolean pairAndConnect(DiscoveredAdbService service, String code, String projectId) {
        if (code == null || !code.matches("[0-9]{6}")) throw new IllegalArgumentException("Invalid pairing code");
        allowAutoReconnect = true;
        return execute(150, () -> {
            closeConnection();
            setStatus(text(R.string.remote_debug_pairing));
            try (AdbDiscovery.Scan ignored = discovery.acquire()) {
                RemoteAdbClient pairingClient = new RemoteAdbClient(context);
                try {
                    openBridge(service.endpoint);
                    pairingClient.pair("127.0.0.1", bridge.getPort(), code);
                    checkCancelled();
                } finally {
                    if (bridge != null) bridge.close();
                    bridge = null;
                }
                RemoteDeviceTarget pending = new RemoteDeviceTarget(service.endpoint.host, 0, "", "", "", "", true);
                settings.remember(pending, null, true);
                setStatus(text(R.string.remote_debug_finding_connection));
                DiscoveredAdbService connection = awaitConnection(pending, 10000);
                checkCancelled();
                if (connection == null) {
                    setStatus(text(R.string.remote_debug_paired));
                    return;
                }
                connectResolved(new RemoteDeviceTarget(connection.endpoint.host, connection.endpoint.port,
                        connection.name, "", "", "", true), connection, true);
                settings.setRemote(projectId, true);
                setStatus(context.getString(R.string.remote_debug_connected, connectedName));
            }
        });
    }

    public boolean connect(RemoteEndpoint target) {
        return connectTarget(RemoteDeviceTarget.manual(target), null, true);
    }

    public boolean connect(RemoteEndpoint target, String projectId) {
        return connectTarget(RemoteDeviceTarget.manual(target), projectId, true);
    }

    public boolean connectService(DiscoveredAdbService service, String projectId) {
        return connectTarget(new RemoteDeviceTarget(service.endpoint.host, service.endpoint.port,
                service.name, "", "", "", true), projectId, true);
    }

    public boolean reconnect(String projectId) {
        return connectTarget(settings.getTarget(), projectId, false);
    }

    private boolean connectTarget(RemoteDeviceTarget target, String projectId, boolean select) {
        allowAutoReconnect = true;
        return connectTargetInternal(target, projectId, select);
    }

    private boolean connectTargetInternal(RemoteDeviceTarget target, String projectId, boolean select) {
        return execute(100, () -> {
            ensureConnected(target, select);
            allowAutoReconnect = true;
            settings.setRemote(projectId, true);
            setStatus(context.getString(R.string.remote_debug_connected, connectedName));
        });
    }

    public boolean deploy(RemoteDeviceTarget target, File apk, String packageName) {
        return deploy(target, apk, packageName, false);
    }

    /** @param restoreActivity Apply Changes: reopen the Activity that was on screen after installing */
    public boolean deploy(RemoteDeviceTarget target, File apk, String packageName, boolean restoreActivity) {
        RemoteAdbCommands.validatePackage(packageName);
        allowAutoReconnect = true;
        return execute(240, () -> {
            stopLogsInternal();
            clearLogs();
            logPackage = packageName;
            ensureConnected(target, false);
            RemoteAdbCommands commands = commands();
            int user = commands.currentUser();
            append(context.getString(R.string.remote_debug_deploying, packageName, connectedName));
            commands.install(apk, user, percent -> setStatus(context.getString(R.string.remote_debug_installing, percent)));
            checkCancelled();
            append(text(R.string.remote_debug_installed));
            int uid = commands.uid(packageName, user);
            // Use the DEVICE clock before launch so an immediate startup crash stays in the buffer,
            // even if logcat's subprocess is not scheduled until after am start.
            startLogs(commands.logService(uid, commands.shell("date +%s").trim() + ".000"));
            setStatus(text(R.string.remote_debug_starting));
            commands.launch(packageName, user, restoreActivity);
            checkCancelled();
            setStatus(context.getString(R.string.remote_debug_running, packageName));
        });
    }

    /** Receives the progress and output of {@link #instrument}. */
    public interface InstrumentHandler {
        void onStatus(String status);

        /** A line of am instrument's output (on the remote worker thread). */
        void onLine(String line);

        void onFailed(String reason);

        /** am instrument ended (its output is complete). */
        void onFinished();
    }

    /**
     * Instrumented tests (Espresso): installs the test build of the app (the app with its androidTest classes and
     * an {@code <instrumentation>} for itself) and runs {@code am instrument -w -r}, streaming the raw output.
     *
     * @param testClass null: every test; else a class or {@code Class#method}
     */
    public boolean instrument(RemoteDeviceTarget target, File apk, String packageName, String runner,
                              @androidx.annotation.Nullable String testClass, InstrumentHandler handler) {
        RemoteAdbCommands.validatePackage(packageName);
        if (!runner.matches("[A-Za-z0-9_.$]+")) throw new IllegalArgumentException("Invalid runner");
        if (testClass != null && !testClass.matches("[A-Za-z0-9_.$#,]+")) throw new IllegalArgumentException("Invalid test");
        allowAutoReconnect = true;
        return execute(1800, () -> {
            try {
                stopLogsInternal();
                clearLogs();
                logPackage = packageName;
                handler.onStatus(text(R.string.remote_debug_finding_connection));
                ensureConnected(target, false);
                RemoteAdbCommands commands = commands();
                int user = commands.currentUser();
                append(context.getString(R.string.remote_debug_deploying, packageName, connectedName));
                commands.install(apk, user, percent -> {
                    String s = context.getString(R.string.remote_debug_installing, percent);
                    setStatus(s);
                    handler.onStatus(s);
                });
                checkCancelled();
                append(text(R.string.remote_debug_installed));
                int uid = commands.uid(packageName, user);
                startLogs(commands.logService(uid, commands.shell("date +%s").trim() + ".000"));
                handler.onStatus(text(R.string.remote_debug_starting));
                String command = "am instrument -w -r --user " + user
                        + (testClass == null ? "" : " -e class '" + testClass + "'")
                        + " " + packageName + "/" + runner;
                append("$ " + command);
                commands.shellLines(command, handler::onLine);
                checkCancelled();
                setStatus(context.getString(R.string.remote_debug_running, packageName));
                handler.onFinished();
            } catch (Exception e) {
                String reason = timedOut ? text(R.string.remote_debug_timeout)
                        : cancelled ? text(R.string.remote_debug_cancelled)
                        : e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
                handler.onFailed(reason);
                throw e;
            }
        });
    }

    /** Work on the device for {@link #run}: on the remote worker thread, with the connected device. */
    public interface DeviceTask<T> {
        T run(RemoteAdbCommands commands, int user) throws Exception;
    }

    /** The result of {@link #run}, on the main thread. */
    public interface DeviceCallback<T> {
        void onResult(T result);

        void onError(String reason);
    }

    /**
     * Device Manager tools: connects to the device (if needed) and runs {@code task}. A failing command (e.g. a
     * permission error) is reported to the callback and keeps the connection; a lost connection fails like the
     * other operations. Returns false when another operation is running.
     */
    public <T> boolean run(RemoteDeviceTarget target, int timeoutSeconds, DeviceTask<T> task, DeviceCallback<T> callback) {
        allowAutoReconnect = true;
        return execute(timeoutSeconds, () -> {
            T result;
            try {
                ensureConnected(target, false);
                RemoteAdbCommands commands = commands();
                int user = commands.currentUser();
                result = task.run(commands, user);
            } catch (Exception e) {
                String reason = timedOut ? text(R.string.remote_debug_timeout)
                        : cancelled ? text(R.string.remote_debug_cancelled)
                        : e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
                main.post(() -> callback.onError(reason));
                if (cancelled || timedOut || client == null || !client.isConnected()) throw e;
                return;
            }
            main.post(() -> callback.onResult(result));
        });
    }

    /** The device the manager is connected to (null when not connected). */
    @androidx.annotation.Nullable
    public RemoteDeviceTarget getActiveTarget() {
        return connected ? activeTarget : null;
    }

    /** Stops the running operation (e.g. tests) without forgetting the device. */
    public void cancelOperation() {
        if (!busy.get()) return;
        cancelled = true;
        AdbSocketBridge active = bridge;
        if (active != null) active.close();
    }

    /** Receives the debugger connection of {@link #debug}. */
    public interface DebugHandler {
        /** The app's JDWP stream (on the remote worker thread); it stays open after this returns. */
        void onJdwp(RemoteAdbCommands.Channel jdwp, int pid) throws Exception;

        void onStatus(String status);

        void onFailed(String reason);

        /** A line for the debugger's console (retries, why the app closed the connection). */
        default void onLog(String line) {
        }

        /** The APK is on the device (before the app is started). */
        default void onInstalled() {
        }
    }

    /**
     * Debug: install the APK (unless null), start the app waiting for the debugger, and hand its JDWP stream over.
     * With a null APK the debugger attaches to the app that is already running.
     */
    public boolean debug(RemoteDeviceTarget target, File apk, String packageName, DebugHandler handler) {
        RemoteAdbCommands.validatePackage(packageName);
        allowAutoReconnect = true;
        return execute(240, () -> {
            try {
                logPackage = packageName;
                ensureConnected(target, false);
                RemoteAdbCommands commands = commands();
                int user = commands.currentUser();
                int pid;
                int uid = -1;
                if (apk != null) {
                    stopLogsInternal();
                    clearLogs();
                    append(context.getString(R.string.remote_debug_deploying, packageName, connectedName));
                    handler.onStatus(context.getString(R.string.remote_debug_installing, 0));
                    commands.install(apk, user, percent -> {
                        String s = context.getString(R.string.remote_debug_installing, percent);
                        setStatus(s);
                        handler.onStatus(s);
                    });
                    checkCancelled();
                    append(text(R.string.remote_debug_installed));
                    handler.onInstalled();
                    uid = commands.uid(packageName, user);
                    startLogs(commands.logService(uid, commands.shell("date +%s").trim() + ".000"));
                    handler.onStatus(text(R.string.debugger_starting_app));
                    // an old process of the app may still be dying after "am start -S": never attach to it
                    int oldPid = commands.pid(packageName, 0);
                    commands.launch(packageName, user, false, true);
                    pid = newPid(commands, packageName, oldPid, 15000);
                    if (pid < 0) throw new IOException(text(R.string.debugger_app_not_started));
                } else {
                    pid = commands.pid(packageName, 0);
                    if (pid < 0) throw new IOException(text(R.string.debugger_app_not_running));
                    uid = commands.uid(packageName, user);
                    if (logStream == null) {
                        startLogs(commands.logService(uid, commands.shell("date +%s").trim() + ".000"));
                    }
                }
                checkCancelled();
                handler.onStatus(text(R.string.debugger_connecting));
                // Sketchware Arena: the app's runtime can drop the first connection (loading its debugger agent, an
                // old process that was still dying...), so try a few times before giving up
                Exception last = null;
                final int attempts = 4;
                for (int attempt = 1; attempt <= attempts; attempt++) {
                    checkCancelled();
                    if (attempt > 1) {
                        Thread.sleep(attempt == 2 ? 800 : 1500);
                        int now = commands.pid(packageName, 3000);
                        if (now < 0) {
                            handler.onLog(text(R.string.debugger_log_app_gone));
                            break;
                        }
                        if (now != pid) handler.onLog(context.getString(R.string.debugger_log_new_pid, pid, now));
                        pid = now;
                        handler.onStatus(context.getString(R.string.debugger_retrying, attempt, attempts));
                        handler.onLog(context.getString(R.string.debugger_retrying, attempt, attempts));
                    }
                    AdbStream stream = client.openStream("jdwp:" + pid);
                    RemoteAdbCommands.Channel channel = new RemoteAdbCommands.Channel() {
                        private final java.io.InputStream input = new UnsignedInputStream(stream.openInputStream());
                        private final java.io.OutputStream output = stream.openOutputStream();
                        @Override public java.io.InputStream input() { return input; }
                        @Override public java.io.OutputStream output() { return output; }
                        @Override public void close() throws IOException { stream.close(); }
                    };
                    try {
                        handler.onJdwp(channel, pid);
                        last = null;
                        break;
                    } catch (IOException e) {
                        last = e;
                        try {
                            stream.close();
                        } catch (Exception ignored) {
                        }
                        handler.onLog("⚠ " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
                                + (e.getCause() != null && e.getCause().getMessage() != null ? " (" + e.getCause().getMessage() + ")" : ""));
                    }
                }
                if (last != null) {
                    explainDebugFailure(commands, packageName, uid, pid, handler);
                    if (apk != null) {
                        // don't leave the app stuck on "Waiting For Debugger"
                        try {
                            commands.launch(packageName, user, false, false);
                            handler.onLog(text(R.string.debugger_log_started_without));
                        } catch (Exception ignored) {
                        }
                    }
                    throw last;
                }
                setStatus(context.getString(R.string.debugger_attached, packageName));
            } catch (Exception e) {
                String reason = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
                handler.onFailed(reason);
                throw e;
            }
        });
    }

    /** A process of the app that isn't {@code oldPid} (which may still be dying), waiting up to {@code waitMillis}. */
    private int newPid(RemoteAdbCommands commands, String packageName, int oldPid, long waitMillis) throws Exception {
        long end = SystemClock.uptimeMillis() + waitMillis;
        while (true) {
            checkCancelled();
            int pid = commands.pid(packageName, 0);
            if (pid >= 0 && pid != oldPid) return pid;
            if (SystemClock.uptimeMillis() >= end) return pid == oldPid ? -1 : pid;
            Thread.sleep(250);
        }
    }

    /** Puts the app's own log lines about the debugger connection (ART adbconnection, the JDWP agent, crashes) in the console. */
    private void explainDebugFailure(RemoteAdbCommands commands, String packageName, int uid, int pid, DebugHandler handler) {
        try {
            int now = commands.pid(packageName, 0);
            handler.onLog(now < 0 ? text(R.string.debugger_log_app_gone)
                    : context.getString(R.string.debugger_log_app_alive, now));
            String filter = uid >= 0 ? " --uid=" + uid : " --pid=" + pid;
            String out = commands.shell("logcat -d -b main -b system -b crash -v brief -t 400" + filter);
            int shown = 0;
            for (String line : out.split("\\r?\\n")) {
                String l = line.toLowerCase(Locale.ROOT);
                if (l.contains("adbconnection") || l.contains("jdwp") || l.contains("jvmti") || l.contains("debugger")
                        || l.contains("handshake") || l.contains("connection") || l.contains("socket") || l.contains("fatal") || l.contains("androidruntime") || l.contains("libc ") || l.contains("agent")) {
                    handler.onLog("  " + line.trim());
                    if (++shown >= 40) break;
                }
            }
            if (shown == 0) handler.onLog(text(R.string.debugger_log_no_device_lines));
        } catch (Exception e) {
            handler.onLog("⚠ logcat: " + e.getMessage());
        }
    }

    public boolean readLogs(RemoteDeviceTarget target, String packageName) {
        RemoteAdbCommands.validatePackage(packageName);
        allowAutoReconnect = true;
        return execute(100, () -> {
            stopLogsInternal();
            if (!packageName.equals(logPackage)) clearLogs();
            logPackage = packageName;
            ensureConnected(target, false);
            RemoteAdbCommands commands = commands();
            int uid = commands.uid(packageName, commands.currentUser());
            startLogs(commands.logService(uid, commands.shell("date +%s").trim() + ".000"));
            setStatus(context.getString(R.string.remote_debug_running, packageName));
        });
    }

    public boolean stopLogs() {
        return execute(10, () -> {
            stopLogsInternal();
            setStatus(connected ? text(R.string.remote_debug_logs_stopped) : text(R.string.remote_debug_disconnected));
        });
    }

    public void disconnect() {
        allowAutoReconnect = false;
        if (busy.get()) {
            cancelled = true;
            AdbSocketBridge active = bridge;
            if (active != null) active.close();
            return;
        }
        execute(10, () -> { closeConnection(); setStatus(text(R.string.remote_debug_disconnected)); });
    }

    private boolean execute(int timeoutSeconds, Work work) {
        if (!busy.compareAndSet(false, true)) return false;
        cancelled = false;
        timedOut = false;
        failed = false;
        notifyChanged();
        worker.execute(() -> {
            var timeout = timer.schedule(() -> {
                timedOut = true;
                AdbSocketBridge active = bridge;
                if (active != null) active.close();
            }, timeoutSeconds, TimeUnit.SECONDS);
            try {
                work.run();
                checkCancelled();
            } catch (Exception error) {
                failed = true;
                closeConnection();
                nextAutoAttempt = SystemClock.elapsedRealtime() + 15000;
                String reason = timedOut ? text(R.string.remote_debug_timeout)
                        : cancelled ? text(R.string.remote_debug_cancelled)
                        : error.getMessage() == null || error.getMessage().isBlank()
                        ? error.getClass().getSimpleName() : error.getMessage();
                if (isNonRetryableFailure(error, reason)) allowAutoReconnect = false;
                setStatus(context.getString(R.string.remote_debug_error, reason));
                append(status);
            } finally {
                timeout.cancel(false);
                busy.set(false);
                notifyChanged();
                main.post(this::maybeReconnect);
            }
        });
        return true;
    }

    private void openBridge(RemoteEndpoint target) throws Exception {
        bridge = new AdbSocketBridge();
        checkCancelled();
        bridge.connect(target);
        checkCancelled();
    }

    private void ensureConnected(RemoteDeviceTarget target, boolean select) throws Exception {
        if (client != null && client.isConnected() && activeTarget != null
                && (target.automatic ? activeTarget.sameDevice(target) : endpoint.equals(target.lastEndpoint()))) {
            AdbSocketBridge probeBridge = bridge;
            var probeTimeout = timer.schedule(probeBridge::close, 5, TimeUnit.SECONDS);
            try {
                commands().shell("echo connected");
                checkCancelled();
                if (select) settings.remember(activeTarget, target, true);
                return;
            } catch (Exception staleConnection) {
                closeConnection();
                checkCancelled();
            } finally {
                probeTimeout.cancel(false);
            }
        }
        boolean self = LocalAdb.isSelf(context, target);
        if (self && LocalAdb.isEnabled(context) && tryLocal(target, select)) return;
        DiscoveredAdbService found = null;
        if (target.automatic || self) {
            long wait = 8000;
            if (self && LocalAdb.enableWifiDebugging(context)) {
                setStatus(text(R.string.local_adb_enabling_wifi));
                wait = 15000;
            } else {
                setStatus(text(R.string.remote_debug_finding_connection));
            }
            try (AdbDiscovery.Scan ignored = discovery.acquire()) { found = awaitConnection(target, wait); }
            checkCancelled();
        }
        if (found == null && self && (LocalAdb.isLocal(target.lastEndpoint()) || !LocalAdb.isWifiConnected(context))) {
            throw new IOException(text(R.string.local_adb_no_wifi));
        }
        if (found == null && target.lastEndpoint() == null) throw new IOException(text(R.string.remote_debug_no_device));
        connectResolved(target, found, select);
    }

    /** Connects to adbd inside this phone (127.0.0.1:5555) when it listens there. */
    private boolean tryLocal(RemoteDeviceTarget target, boolean select) throws Exception {
        if (LocalAdb.recentlyFailed(context) || !LocalAdb.isPortOpen()) return false;
        checkCancelled();
        try {
            connectResolved(new RemoteDeviceTarget(LocalAdb.HOST, LocalAdb.PORT, target.serviceName, target.serial,
                    target.guid, target.label, true), null, select);
            return true;
        } catch (Exception error) {
            checkCancelled();
            closeConnection();
            if (text(R.string.remote_debug_wrong_device).equals(error.getMessage())) throw error;
            LocalAdb.markFailed(context); // e.g. "Allow debugging?" refused: don't wait for it on every connection
            android.util.Log.w("RemoteDebugManager", "No ADB inside the phone", error);
            return false;
        }
    }

    /**
     * Connected to this phone over Wireless debugging: grant WRITE_SECURE_SETTINGS (so Wireless debugging can be
     * switched on automatically later), keep USB debugging on (adbd keeps running when Wi-Fi goes) and make adbd
     * listen on port 5555 too, then move to 127.0.0.1:5555, which needs no Wi-Fi until the phone restarts.
     */
    private void setUpLocal(RemoteDeviceTarget target, boolean select) throws Exception {
        RemoteAdbCommands commands = commands();
        String pkg = context.getPackageName();
        if (!LocalAdb.hasSecureSettings(context)) {
            try { commands.shell("pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS"); }
            catch (Exception e) { android.util.Log.w("RemoteDebugManager", "pm grant", e); }
        }
        if (!LocalAdb.isEnabled(context) || LocalAdb.recentlyFailed(context) || LocalAdb.isPortOpen()) return;
        setStatus(text(R.string.local_adb_starting));
        try { commands.shell("settings put global adb_enabled 1"); }
        catch (Exception e) { android.util.Log.w("RemoteDebugManager", "adb_enabled", e); }
        LocalAdb.markFailed(context); // cleared below once 127.0.0.1:5555 answers
        try {
            AdbStream stream = client.openStream("tcpip:" + LocalAdb.PORT);
            try {
                byte[] reply = new byte[256];
                stream.openInputStream().read(reply);
            } catch (IOException ignored) {
                // adbd restarts and drops the connection
            } finally {
                try { stream.close(); } catch (IOException ignored) { }
            }
        } catch (Exception e) {
            android.util.Log.w("RemoteDebugManager", "tcpip", e);
        }
        closeConnection();
        RemoteDeviceTarget wifi = target;
        boolean open = false;
        for (int i = 0; i < 24 && !(open = LocalAdb.isPortOpen()); i++) {
            checkCancelled();
            Thread.sleep(250);
        }
        if (open) {
            setStatus(text(R.string.local_adb_connecting));
            try {
                connectResolved(new RemoteDeviceTarget(LocalAdb.HOST, LocalAdb.PORT, wifi.serviceName, wifi.serial,
                        wifi.guid, wifi.label, true), null, select);
                LocalAdb.clearFailed(context);
                return;
            } catch (Exception error) {
                checkCancelled();
                closeConnection();
                if (text(R.string.remote_debug_wrong_device).equals(error.getMessage())) throw error;
                android.util.Log.w("RemoteDebugManager", "No ADB inside the phone", error);
            }
        }
        // Back to Wireless debugging (adbd restarted, so its port changed)
        setStatus(text(R.string.remote_debug_finding_connection));
        DiscoveredAdbService found;
        try (AdbDiscovery.Scan ignored = discovery.acquire()) { found = awaitConnection(wifi, 15000); }
        checkCancelled();
        if (found == null) throw new IOException(text(R.string.remote_debug_no_device));
        connectResolved(wifi, found, select);
    }

    private void connectResolved(RemoteDeviceTarget target, DiscoveredAdbService service, boolean select) throws Exception {
        RemoteEndpoint address = service == null ? target.lastEndpoint() : service.endpoint;
        setStatus(context.getString(R.string.remote_debug_connecting, address.toString()));
        closeConnection();
        client = new RemoteAdbClient(context);
        boolean local = LocalAdb.isLocal(address);
        if (local) {
            client.allowConfirmation(35);
            setStatus(text(R.string.local_adb_connecting));
        }
        openBridge(address);
        if (!client.connect("127.0.0.1", bridge.getPort())) throw new IOException(text(R.string.remote_debug_timeout));
        checkCancelled();
        String sdk = commands().shell("getprop ro.build.version.sdk").trim();
        if (!sdk.matches("[0-9]+") || Integer.parseInt(sdk) < 30) {
            throw new IOException(text(R.string.remote_debug_requires_android11));
        }
        String guid = commands().shell("getprop persist.adb.wifi.guid").trim();
        String serial = commands().shell("getprop ro.serialno").trim();
        if (!target.acceptsIdentity(guid, serial)) throw new IOException(text(R.string.remote_debug_wrong_device));
        String label = commands().shell("getprop ro.product.model").trim();
        connectedName = label.isEmpty() ? address.toString() : label;
        endpoint = address;
        activeTarget = new RemoteDeviceTarget(address.host, address.port,
                service == null ? target.serviceName : service.name, serial, guid, connectedName, true);
        settings.remember(activeTarget, target, select);
        connected = true;
        if (!local && LocalAdb.isLocalAddress(address.host)) {
            LocalAdb.rememberSelf(context, guid);
            setUpLocal(activeTarget, select);
        }
    }

    /** Turns the connection inside the phone off now (adbd goes back to USB/Wireless debugging only). */
    public boolean closeLocal() {
        return execute(30, () -> {
            if (client != null && client.isConnected()) {
                try {
                    AdbStream stream = client.openStream("usb:");
                    try { stream.openInputStream().read(new byte[256]); }
                    catch (IOException ignored) { }
                    finally { try { stream.close(); } catch (IOException ignored) { } }
                } catch (Exception e) {
                    android.util.Log.w("RemoteDebugManager", "usb", e);
                }
            }
            closeConnection();
            setStatus(text(R.string.local_adb_closed));
        });
    }

    private DiscoveredAdbService awaitConnection(RemoteDeviceTarget target, long timeout) throws InterruptedException {
        return discovery.await(service -> {
            DiscoveredAdbService selected = AdbServiceSelector.connectionFor(discovery.snapshot(), target);
            return selected != null && selected.key().equals(service.key());
        }, timeout, () -> cancelled || timedOut);
    }

    private void onDiscoveryChanged() {
        notifyChanged();
        maybeReconnect();
    }

    private void maybeReconnect() {
        if (discoveryScreens == 0 || busy.get() || connected || !allowAutoReconnect
                || SystemClock.elapsedRealtime() < nextAutoAttempt) return;
        try {
            RemoteDeviceTarget target = settings.getTarget();
            if (AdbServiceSelector.connectionFor(discovery.snapshot(), target) == null) {
                // This phone: switch Wireless debugging on, or reach adbd inside the phone (no Wi-Fi needed)
                if (!LocalAdb.isSelf(context, target)) return;
                LocalAdb.enableWifiDebugging(context);
                if (!LocalAdb.isEnabled(context)) return;
                nextAutoAttempt = SystemClock.elapsedRealtime() + 15000;
                timer.execute(() -> {
                    if (LocalAdb.isPortOpen()) main.post(() -> {
                        if (discoveryScreens > 0 && !busy.get() && !connected && allowAutoReconnect) {
                            connectTargetInternal(target, null, false);
                        }
                    });
                });
                return;
            }
            nextAutoAttempt = SystemClock.elapsedRealtime() + 15000;
            connectTargetInternal(target, null, false);
        } catch (IllegalArgumentException ignored) { }
    }

    private boolean isNonRetryableFailure(Exception error, String reason) {
        if (cancelled || error instanceof SecurityException) return true;
        if (reason.equals(text(R.string.remote_debug_requires_android11))
                || reason.equals(text(R.string.remote_debug_wrong_device))) return true;
        String lower = reason.toLowerCase(Locale.ROOT);
        return lower.contains("unauthori") || lower.contains("pair");
    }

    /**
     * libadb's AdbInputStream.read() returns the byte signed (-128..127), so a byte of 0x80 or more looks like
     * the end of the stream (-1 is not the only negative it gives). JDWP replies start with the flag 0x80, which
     * made every debugger connection "disconnect" right after the handshake.
     */
    static final class UnsignedInputStream extends java.io.FilterInputStream {
        UnsignedInputStream(java.io.InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            while (true) {
                int n = read(one, 0, 1);
                if (n < 0) return -1;
                if (n == 1) return one[0] & 0xFF;
            }
        }

        /**
         * libadb throws IOException("Stream closed.") when the device closes the stream while a read waits for
         * data, instead of returning -1: that is the normal end of a command (exec:, abb_exec:…), not an error.
         * A lost connection closes the streams the same way; callers that need a complete answer check for it.
         */
        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            try {
                return in.read(b, off, len);
            } catch (IOException e) {
                if (isEndOfStream(e)) return -1;
                throw e;
            }
        }
    }

    /** The "Stream closed." libadb throws for the end of a stream. */
    public static boolean isEndOfStream(Throwable e) {
        String message = e == null ? null : e.getMessage();
        return message != null && message.startsWith("Stream closed") && e.getCause() == null;
    }

    private RemoteAdbCommands commands() {
        return new RemoteAdbCommands(service -> {
            checkCancelled();
            AdbStream stream = client.openStream(service);
            return new RemoteAdbCommands.Channel() {
                private final java.io.InputStream input = new UnsignedInputStream(stream.openInputStream());
                private final java.io.OutputStream output = stream.openOutputStream();
                @Override public java.io.InputStream input() { return input; }
                @Override public java.io.OutputStream output() { return output; }
                @Override public void close() throws IOException { stream.close(); }
            };
        });
    }

    private void startLogs(String service) throws Exception {
        stopLogsInternal();
        AdbStream stream = client.openStream(service);
        logStream = stream;
        String sourcePackage = logPackage;
        Thread reader = new Thread(() -> {
            try {
                BufferedReader input = RemoteAdbCommands.reader(stream.openInputStream());
                String line;
                while (logStream == stream && (line = input.readLine()) != null) {
                    if (logStream == stream) {
                        logs.append(sourcePackage, line);
                        notifyChanged();
                    }
                }
            } catch (IOException error) {
                if (logStream == stream) append(text(R.string.remote_debug_logs_stopped));
            } finally {
                try { stream.close(); } catch (IOException ignored) { }
                if (logStream == stream) {
                    logStream = null;
                    setStatus(text(R.string.remote_debug_logs_stopped));
                }
            }
        }, "Sketchware-Remote-Logcat");
        reader.setDaemon(true);
        reader.start();
    }

    private void stopLogsInternal() {
        AdbStream stream = logStream;
        logStream = null;
        if (stream != null) try { stream.close(); } catch (IOException ignored) { }
    }

    private void closeConnection() {
        connected = false;
        connectedName = "";
        activeTarget = null;
        endpoint = null;
        AdbSocketBridge active = bridge;
        bridge = null;
        if (active != null) active.close();
        stopLogsInternal();
        if (client != null) try { client.disconnect(); } catch (IOException ignored) { }
        client = null;
    }

    private void checkCancelled() throws IOException {
        if (cancelled || timedOut) throw new IOException("Operation interrupted");
    }

    private void append(String line) {
        logs.append(logPackage, line);
        notifyChanged();
    }

    private String text(int id) { return context.getString(id); }
    private void setStatus(String value) { status = value; notifyChanged(); }

    private void notifyChanged() {
        if (notificationPending.compareAndSet(false, true)) {
            main.postDelayed(() -> {
                notificationPending.set(false);
                for (Runnable listener : listeners) listener.run();
            }, 200);
        }
    }

    private interface Work { void run() throws Exception; }
}
