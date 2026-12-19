package pro.sketchware.activities.logcat;

import android.content.Context;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The "LogCat Android" page in the background: when the project is run, the system log (Shizuku or READ_LOGS) is
 * read and kept here, so the page shows what happened since the app started instead of starting when it opens.
 * Without Shizuku / READ_LOGS it does nothing (the page explains how to enable it).
 */
public final class LogcatRecorder {

    private static final int MAX = 8000;

    interface Listener {
        /** Reader thread. */
        void onLine(LogcatReader.Line line);

        void onStopped(@Nullable String error);
    }

    private static LogcatRecorder instance;

    static synchronized LogcatRecorder get() {
        if (instance == null) instance = new LogcatRecorder();
        return instance;
    }

    /** Run: starts recording if the log can be read (no permission prompt here). */
    public static void startForRun(Context context) {
        try {
            LogcatRecorder r = get();
            if (r.isRunning()) return;
            if (LogcatReader.state(context) != LogcatReader.State.ACTIVE) return;
            r.start(context, r.includeWarnings);
        } catch (Throwable ignored) {
        }
    }

    private final LogcatReader reader = new LogcatReader();
    private final ArrayList<LogcatReader.Line> lines = new ArrayList<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean running;
    volatile boolean includeWarnings;
    @Nullable
    private volatile LogcatReader.Source source;

    boolean isRunning() {
        return running;
    }

    @Nullable
    LogcatReader.Source source() {
        return source;
    }

    synchronized LogcatReader.Source start(Context context, boolean warnings) {
        reader.stop();
        includeWarnings = warnings;
        synchronized (lines) {
            lines.clear();
        }
        LogcatReader.grantReadLogsWithShizukuAsync(context);
        LogcatReader.Source s = reader.start(context.getApplicationContext(), warnings, new LogcatReader.Callback() {
            @Override
            public void onLine(LogcatReader.Line line) {
                synchronized (lines) {
                    lines.add(line);
                    if (lines.size() > MAX) lines.subList(0, lines.size() - MAX).clear();
                }
                for (Listener l : listeners) l.onLine(line);
            }

            @Override
            public void onStopped(@Nullable String error) {
                running = false;
                for (Listener l : listeners) l.onStopped(error);
            }
        });
        source = s;
        running = s != LogcatReader.Source.NONE;
        return s;
    }

    synchronized void stop() {
        running = false;
        reader.stop();
    }

    List<LogcatReader.Line> snapshot() {
        synchronized (lines) {
            return new ArrayList<>(lines);
        }
    }

    void clear() {
        synchronized (lines) {
            lines.clear();
        }
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }
}
