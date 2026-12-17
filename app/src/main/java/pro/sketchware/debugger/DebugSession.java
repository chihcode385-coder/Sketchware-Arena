package pro.sketchware.debugger;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import pro.sketchware.R;
import pro.sketchware.core.debug.RemoteAdbCommands;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.debugger.jdwp.JdwpDebugger;

/**
 * The one debugging session: connects through Wireless debugging (ADB {@code jdwp:<pid>}), keeps the project's
 * breakpoints in sync with the app, and gives the UI the state, the call stack and the variables.
 * Listeners are called on the main thread.
 */
public final class DebugSession implements Breakpoints.Listener {

    public interface Listener {
        void onSessionChanged();
    }

    private static volatile DebugSession current;
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    public final String scId;
    public final String packageName;
    private volatile String disconnectReason;
    private final Context context;
    private volatile JdwpDebugger debugger;
    private volatile String status;
    private volatile boolean finished;
    private volatile int selectedFrame;
    private volatile boolean breakOnCaught;
    private final List<String> console = Collections.synchronizedList(new ArrayList<>());
    private boolean changePosted;

    private DebugSession(Context context, String scId, String packageName) {
        this.context = context.getApplicationContext();
        this.scId = scId;
        this.packageName = packageName;
        status = this.context.getString(R.string.debugger_connecting);
    }

    @Nullable
    public static DebugSession current() {
        return current;
    }

    public static void addListener(Listener l) {
        listeners.add(l);
    }

    public static void removeListener(Listener l) {
        listeners.remove(l);
    }

    /**
     * Starts debugging (apk = install it and start the app waiting for the debugger; null = attach to the running
     * app). An earlier session is detached first.
     *
     * @return false when Wireless debugging is busy with something else
     */
    public static boolean start(Context context, String scId, String packageName, RemoteDeviceTarget target, @Nullable File apk) {
        return start(context, scId, packageName, target, apk, null);
    }

    /**
     * @param notInstalled run (on the main thread) when debugging failed before the APK got onto the device, so the
     *                     caller can install it the normal way (Run debugs automatically and must still run the app)
     */
    public static boolean start(Context context, String scId, String packageName, RemoteDeviceTarget target, @Nullable File apk,
                                @Nullable Runnable notInstalled) {
        DebugSession old = current;
        if (old != null) old.detach();
        DebugSession session = new DebugSession(context, scId, packageName);
        boolean started = RemoteDebugManager.get(context).debug(target, apk, packageName, new RemoteDebugManager.DebugHandler() {
            @Override
            public void onJdwp(RemoteAdbCommands.Channel jdwp, int pid) throws Exception {
                session.connect(jdwp, pid);
            }

            @Override
            public void onStatus(String status) {
                session.status = status;
                session.changed();
            }

            @Override
            public void onFailed(String reason) {
                session.fail(reason);
                if (notInstalled != null && apk != null && !session.installed) main.post(notInstalled);
            }

            @Override
            public void onInstalled() {
                session.installed = true;
            }

            @Override
            public void onLog(String line) {
                session.log(line);
            }
        });
        if (!started) return false;
        current = session;
        session.startLogMirror();
        session.log(context.getString(apk != null ? R.string.debugger_log_debugging : R.string.debugger_log_attaching, packageName));
        Breakpoints.get(context).addListener(session);
        // keep Sketchware from being frozen in the background while the app is in front
        DebugService.start(context, scId, packageName);
        session.changed();
        return true;
    }

    // ------------------------------------------------------------------ state for the UI

    public boolean isFinished() {
        return finished;
    }

    public boolean isConnected() {
        JdwpDebugger d = debugger;
        return d != null && d.getState() != JdwpDebugger.State.DISCONNECTED;
    }

    public boolean isPaused() {
        JdwpDebugger d = debugger;
        return d != null && d.getState() == JdwpDebugger.State.PAUSED;
    }

    public boolean isRunning() {
        JdwpDebugger d = debugger;
        return d != null && d.getState() == JdwpDebugger.State.RUNNING;
    }

    public String status() {
        JdwpDebugger d = debugger;
        if (d == null || finished && d.getState() == JdwpDebugger.State.DISCONNECTED) return status;
        switch (d.getState()) {
            case PAUSED: {
                JdwpDebugger.Stop stop = d.getStop();
                List<JdwpDebugger.Frame> frames = d.getFrames();
                String where = frames.isEmpty() ? "" : place(frames.get(0));
                if (stop != null && stop.reason.equals("exception")) {
                    return context.getString(R.string.debugger_status_exception, stop.exceptionText == null ? "" : stop.exceptionText, where);
                }
                return context.getString(R.string.debugger_status_paused, where);
            }
            case RUNNING:
                return context.getString(R.string.debugger_status_running);
            default:
                return context.getString(R.string.debugger_status_disconnected);
        }
    }

    public static String place(JdwpDebugger.Frame f) {
        String file = f.sourcePath.substring(f.sourcePath.lastIndexOf('/') + 1);
        return file + (f.line > 0 ? ":" + f.line : "");
    }

    @Nullable
    public JdwpDebugger.Stop stop() {
        JdwpDebugger d = debugger;
        return d == null ? null : d.getStop();
    }

    public List<JdwpDebugger.Frame> frames() {
        JdwpDebugger d = debugger;
        return d == null ? Collections.emptyList() : d.getFrames();
    }

    public int selectedFrameIndex() {
        return selectedFrame;
    }

    @Nullable
    public JdwpDebugger.Frame selectedFrame() {
        List<JdwpDebugger.Frame> frames = frames();
        if (frames.isEmpty()) return null;
        return frames.get(Math.min(selectedFrame, frames.size() - 1));
    }

    public void selectFrame(int index) {
        selectedFrame = index;
        changed();
    }

    public Set<String> verified() {
        JdwpDebugger d = debugger;
        return d == null ? Collections.emptySet() : d.getVerified();
    }

    public List<String> console() {
        synchronized (console) {
            return new ArrayList<>(console);
        }
    }

    public boolean breaksOnCaughtExceptions() {
        return breakOnCaught;
    }

    // ------------------------------------------------------------------ actions

    public void resume() {
        run(JdwpDebugger::resume);
    }

    public void pause() {
        run(JdwpDebugger::pause);
    }

    public void stepOver() {
        run(JdwpDebugger::stepOver);
    }

    public void stepInto() {
        run(JdwpDebugger::stepInto);
    }

    public void stepOut() {
        run(JdwpDebugger::stepOut);
    }

    /** Ends the app. */
    public void stopApp() {
        finished = true;
        JdwpDebugger d = debugger;
        if (d != null) d.post(() -> {
            try {
                d.exit();
            } catch (IOException ignored) {
            }
        });
        end();
    }

    /** Leaves the app running without the debugger. */
    public void detach() {
        finished = true;
        JdwpDebugger d = debugger;
        if (d != null) d.post(d::detach);
        end();
    }

    public void setBreakOnCaughtExceptions(boolean caught) {
        breakOnCaught = caught;
        run(d -> d.setBreakOnExceptions(caught));
    }

    public void variables(JdwpDebugger.Frame frame, Consumer<List<JdwpDebugger.Variable>> result) {
        JdwpDebugger d = debugger;
        if (d == null) return;
        d.post(() -> {
            List<JdwpDebugger.Variable> list;
            try {
                list = d.variables(frame);
            } catch (IOException e) {
                list = Collections.emptyList();
                log("⚠ " + message(e));
            }
            List<JdwpDebugger.Variable> out = list;
            main.post(() -> result.accept(out));
        });
    }

    public void children(JdwpDebugger.Variable parent, Consumer<List<JdwpDebugger.Variable>> result) {
        JdwpDebugger d = debugger;
        if (d == null) return;
        d.post(() -> {
            List<JdwpDebugger.Variable> list;
            try {
                list = d.children(parent);
            } catch (IOException e) {
                list = Collections.emptyList();
                log("⚠ " + message(e));
            }
            List<JdwpDebugger.Variable> out = list;
            main.post(() -> result.accept(out));
        });
    }

    /** result: the changed variable, or null with the error in {@code error} */
    public void setValue(JdwpDebugger.Variable v, String text, Consumer<JdwpDebugger.Variable> result, Consumer<String> error) {
        JdwpDebugger d = debugger;
        if (d == null) return;
        d.post(() -> {
            try {
                JdwpDebugger.Variable changed = d.setValue(v, text);
                main.post(() -> result.accept(changed));
            } catch (IOException e) {
                main.post(() -> error.accept(message(e)));
            }
        });
    }

    // ------------------------------------------------------------------ internals

    private interface Action {
        void run(JdwpDebugger d) throws IOException;
    }

    private void run(Action action) {
        JdwpDebugger d = debugger;
        if (d == null) return;
        d.post(() -> {
            try {
                action.run(d);
            } catch (IOException e) {
                log("⚠ " + message(e));
            }
            changed();
        });
    }

    private void connect(RemoteAdbCommands.Channel jdwp, int pid) throws IOException {
        JdwpDebugger d;
        // while connecting, a dropped connection is retried by RemoteDebugManager: don't end the session for it
        connecting = true;
        try {
            d = JdwpDebugger.connect(jdwp.input(), jdwp.output(), jdwp::close, new JdwpDebugger.Listener() {
                @Override
                public void onStateChanged(JdwpDebugger debugger) {
                    if (debugger.getState() == JdwpDebugger.State.PAUSED) {
                        selectedFrame = 0;
                        // Sketchware is behind the app: say where it stopped (and bring the Debugger up if Android allows)
                        if (DebugSession.this.debugger == debugger && !DebuggerActivity.visible) {
                            main.post(() -> DebugService.stopped(context, scId, packageName, status()));
                        }
                    } else {
                        DebugService.clearStopped(context);
                    }
                    if (debugger.getState() == JdwpDebugger.State.DISCONNECTED) {
                        if (connecting || DebugSession.this.debugger != debugger) return;
                        finished = true;
                        status = disconnectReason == null ? context.getString(R.string.debugger_status_disconnected)
                                : context.getString(R.string.debugger_status_disconnected_reason, disconnectReason);
                        stopForegroundService();
                        stopLogMirror();
                    }
                    changed();
                }

                @Override
                public void onBreakpointsChanged(JdwpDebugger debugger) {
                    changed();
                }

                @Override
                public void onMessage(JdwpDebugger debugger, String message) {
                    if (message.startsWith("Debugger disconnected: ")) {
                        disconnectReason = message.substring("Debugger disconnected: ".length());
                    }
                    log(message);
                }
            });
        } catch (EOFException e) {
            connecting = false;
            throw new IOException(context.getString(R.string.debugger_not_debuggable));
        } catch (IOException e) {
            connecting = false;
            throw e;
        }
        if (finished) {
            d.post(d::detach);
            return;
        }
        debugger = d;
        connecting = false;
        if (d.getState() == JdwpDebugger.State.DISCONNECTED && !finished) {
            // it dropped between connecting and here: let the caller retry
            debugger = null;
            throw new IOException("Debugger disconnected");
        }
        log(context.getString(R.string.debugger_log_connected, pid, d.getVmDescription()));
        // breakpoints and exception stops before the app goes on
        d.post(() -> {
            try {
                d.setBreakOnExceptions(breakOnCaught);
            } catch (IOException e) {
                log("⚠ " + message(e));
            }
            for (Map.Entry<String, Set<Integer>> e : Breakpoints.get(context).of(scId).entrySet()) {
                try {
                    d.setBreakpoints(e.getKey(), e.getValue());
                } catch (IOException ex) {
                    log("⚠ " + message(ex));
                }
            }
            d.ready();
            changed();
        });
    }

    @Override
    public void onBreakpointsChanged(String changedScId, String fqcn) {
        JdwpDebugger d = debugger;
        if (d == null || !scId.equals(changedScId) || finished) return;
        Map<String, Set<Integer>> all = Breakpoints.get(context).of(scId);
        if (fqcn != null) {
            Set<Integer> lines = all.containsKey(fqcn) ? all.get(fqcn) : Collections.emptySet();
            d.post(() -> {
                try {
                    d.setBreakpoints(fqcn, lines);
                } catch (IOException e) {
                    log("⚠ " + message(e));
                }
            });
        } else {
            // all removed (or reloaded)
            d.post(() -> {
                try {
                    for (String cls : new ArrayList<>(all.keySet())) d.setBreakpoints(cls, all.get(cls));
                } catch (IOException e) {
                    log("⚠ " + message(e));
                }
            });
        }
    }

    /** "Remove all breakpoints": the debugger has to forget the classes it knew too. */
    public void forgetBreakpoints(Set<String> classes) {
        JdwpDebugger d = debugger;
        if (d == null) return;
        d.post(() -> {
            for (String cls : classes) {
                try {
                    d.setBreakpoints(cls, Collections.emptySet());
                } catch (IOException ignored) {
                }
            }
        });
    }

    private volatile boolean connecting;
    /** RemoteDebugManager installed the APK (a failure after that must not install it again). */
    private volatile boolean installed;

    private void fail(String reason) {
        finished = true;
        status = context.getString(R.string.debugger_status_failed, reason);
        log("⚠ " + reason);
        end();
    }

    /** Only the current session owns the service (an old one disconnecting late must not stop the new one's). */
    private void stopForegroundService() {
        DebugSession now = current;
        if (now == null || now == this) DebugService.stop(context);
    }

    private void end() {
        stopLogMirror();
        stopForegroundService();
        Breakpoints.get(context).removeListener(this);
        changed();
    }

    // ------------------------------------------------------------------ the app's own log in the Console

    private Runnable logMirror;
    private long logSequence = -1, logGeneration = -1;
    private static final java.util.regex.Pattern LOG_PREFIX =
            java.util.regex.Pattern.compile("^\\d\\d-\\d\\d\\s+\\d\\d:\\d\\d:\\d\\d\\.\\d+\\s+\\d+\\s+\\d+\\s+");

    /** Sketchware Arena: the app's logcat (System.out, Log.d, crashes) shows in the debugger's Console too. */
    private void startLogMirror() {
        RemoteDebugManager manager = RemoteDebugManager.get(context);
        var first = manager.getLogs(Long.MAX_VALUE, -1);
        logSequence = first.lastSequence();
        logGeneration = first.generation();
        logMirror = () -> {
            if (finished) return;
            var snapshot = manager.getLogs(logSequence, logGeneration);
            logSequence = snapshot.lastSequence();
            logGeneration = snapshot.generation();
            for (var entry : snapshot.entries()) {
                if (!packageName.equals(entry.packageName())) continue;
                String line = LOG_PREFIX.matcher(entry.line()).replaceFirst("");
                if (!line.trim().isEmpty()) log("› " + line);
            }
        };
        manager.addListener(logMirror);
    }

    private void stopLogMirror() {
        Runnable mirror = logMirror;
        logMirror = null;
        if (mirror != null) RemoteDebugManager.get(context).removeListener(mirror);
    }

    private void log(String line) {
        synchronized (console) {
            console.add(line);
            if (console.size() > 500) console.remove(0);
        }
        changed();
    }

    private void changed() {
        synchronized (this) {
            if (changePosted) return;
            changePosted = true;
        }
        main.post(() -> {
            synchronized (this) {
                changePosted = false;
            }
            for (Listener l : listeners) l.onSessionChanged();
        });
    }

    private static String message(Throwable t) {
        return t.getMessage() == null || t.getMessage().isEmpty() ? t.getClass().getSimpleName() : t.getMessage();
    }
}
