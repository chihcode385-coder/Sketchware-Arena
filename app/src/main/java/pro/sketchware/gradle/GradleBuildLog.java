package pro.sketchware.gradle;

import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-memory log of the current / last "Gradle Android" build, shown by {@link GradleBuildLogActivity}.
 */
public final class GradleBuildLog {

    public interface Listener {
        void onLogChanged(String fullLog, State state);
    }

    public enum State {IDLE, RUNNING, SUCCESS, FAILED, CANCELED}

    private static final StringBuilder log = new StringBuilder();
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static volatile State state = State.IDLE;
    private static long startedAt;

    private GradleBuildLog() {
    }

    public static synchronized void start(String title) {
        log.setLength(0);
        startedAt = System.currentTimeMillis();
        state = State.RUNNING;
        log.append("> ").append(title).append('\n');
        notifyListeners();
    }

    public static synchronized void append(String line) {
        log.append(TIME.format(new Date())).append("  ").append(line).append('\n');
        notifyListeners();
    }

    public static synchronized void finish(State result, String message) {
        if (state != State.RUNNING) return;
        state = result;
        long seconds = (System.currentTimeMillis() - startedAt) / 1000;
        if (message != null && !message.isEmpty()) {
            log.append('\n').append(message).append('\n');
        }
        log.append('\n').append(switch (result) {
            case SUCCESS -> "BUILD SUCCESSFUL";
            case CANCELED -> "BUILD CANCELED";
            default -> "BUILD FAILED";
        }).append(" in ").append(seconds).append("s\n");
        notifyListeners();
    }

    public static synchronized String getLog() {
        return log.toString();
    }

    public static State getState() {
        return state;
    }

    public static void addListener(Listener listener) {
        listeners.add(listener);
        String current = getLog();
        handler.post(() -> listener.onLogChanged(current, state));
    }

    public static void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private static void notifyListeners() {
        if (listeners.isEmpty()) return;
        String current = log.toString();
        State currentState = state;
        handler.post(() -> {
            for (Listener listener : listeners) listener.onLogChanged(current, currentState);
        });
    }
}
