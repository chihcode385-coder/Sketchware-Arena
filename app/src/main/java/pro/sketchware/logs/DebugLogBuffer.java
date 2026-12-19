package pro.sketchware.logs;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Sketchware's "Log Reader" in the background: the logs the debugged app broadcasts
 * ({@code pro.sketchware.ACTION_NEW_DEBUG_LOG}) are kept from the moment the project is run, not only while the
 * Log Reader page is open, so the page shows everything since the app started.
 */
public final class DebugLogBuffer {

    public static final String ACTION = "pro.sketchware.ACTION_NEW_DEBUG_LOG";
    private static final int MAX = 5000;

    public interface Listener {
        /** Main thread. */
        void onLog(String line, @Nullable String packageName);
    }

    public static final class Entry {
        public final String line;
        @Nullable
        public final String packageName;

        Entry(String line, @Nullable String packageName) {
            this.line = line;
            this.packageName = packageName;
        }
    }

    private static DebugLogBuffer instance;

    public static synchronized DebugLogBuffer get(Context context) {
        if (instance == null) instance = new DebugLogBuffer(context.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final ArrayList<Entry> entries = new ArrayList<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private boolean started;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String line = intent.getStringExtra("log");
            if (line == null) return;
            String pkg = intent.getStringExtra("packageName");
            synchronized (entries) {
                entries.add(new Entry(line, pkg));
                if (entries.size() > MAX) entries.subList(0, entries.size() - MAX).clear();
            }
            for (Listener l : listeners) l.onLog(line, pkg);
        }
    };

    private DebugLogBuffer(Context app) {
        this.app = app;
    }

    /** Starts recording (once; it goes on while Sketchware runs). */
    public synchronized void start() {
        if (started) return;
        started = true;
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            app.registerReceiver(receiver, filter);
        }
    }

    public boolean isStarted() {
        return started;
    }

    public List<Entry> snapshot() {
        synchronized (entries) {
            return new ArrayList<>(entries);
        }
    }

    public void clear() {
        synchronized (entries) {
            entries.clear();
        }
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }
}
