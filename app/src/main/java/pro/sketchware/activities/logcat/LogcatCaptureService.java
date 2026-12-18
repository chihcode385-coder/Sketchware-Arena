package pro.sketchware.activities.logcat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;

/** User-controlled foreground reader for Android's system Logcat; it remains alive when the page closes. */
public final class LogcatCaptureService extends Service {
    public static final String ACTION_START = "pro.sketchware.logcat.START_CAPTURE";
    public static final String ACTION_STOP = "pro.sketchware.logcat.STOP_CAPTURE";
    private static final String CHANNEL = "android_logcat_capture";
    private static final int NOTIFICATION_ID = 0x4C4143;
    private static final int MAX_LINES = 6000;
    private static final Object LOCK = new Object();
    private static final ArrayDeque<SequencedLine> LOGS = new ArrayDeque<>();
    private static long sequence;
    private static long generation;
    private static volatile boolean running;
    private static volatile String lastError;

    private final LogcatReader reader = new LogcatReader();
    private volatile boolean includeWarnings;

    public record SequencedLine(long sequence, LogcatReader.Line line) { }
    public record Snapshot(long generation, long lastSequence, List<SequencedLine> lines) { }

    public static void start(Context context, boolean includeWarnings) {
        Intent intent = new Intent(context, LogcatCaptureService.class).setAction(ACTION_START)
                .putExtra("include_warnings", includeWarnings);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void stop(Context context) {
        context.startService(new Intent(context, LogcatCaptureService.class).setAction(ACTION_STOP));
    }

    public static boolean isRunning() { return running; }
    @Nullable public static String lastError() { return lastError; }

    public static Snapshot snapshot(long afterSequence, long knownGeneration) {
        synchronized (LOCK) {
            List<SequencedLine> fresh = new ArrayList<>();
            for (SequencedLine entry : LOGS) {
                if (knownGeneration != generation || entry.sequence() > afterSequence) fresh.add(entry);
            }
            return new Snapshot(generation, sequence, fresh);
        }
    }

    public static void clearLogs() {
        synchronized (LOCK) { LOGS.clear(); generation++; }
    }

    private static void append(LogcatReader.Line line) {
        synchronized (LOCK) {
            LOGS.addLast(new SequencedLine(++sequence, line));
            while (LOGS.size() > MAX_LINES) LOGS.removeFirst();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopCapture(startId);
            return START_NOT_STICKY;
        }
        boolean requestedWarnings = intent != null
                ? intent.getBooleanExtra("include_warnings", false)
                : getSharedPreferences(CHANNEL, MODE_PRIVATE).getBoolean("include_warnings", false);
        boolean explicitStart = intent != null && ACTION_START.equals(intent.getAction());
        if (explicitStart) lastError = null;
        getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("running", true)
                .putBoolean("include_warnings", requestedWarnings).apply();
        ensureForeground();
        if (running && explicitStart && includeWarnings != requestedWarnings) {
            reader.stop();
            running = false;
        }
        includeWarnings = requestedWarnings;
        if (!running) {
            LogcatReader.grantReadLogsWithShizukuAsync(this);
            LogcatReader.Source source = reader.start(this, includeWarnings, new LogcatReader.Callback() {
                @Override public void onLine(LogcatReader.Line line) { append(line); }
                @Override public void onStopped(@Nullable String error) {
                    lastError = error == null ? getString(R.string.logcat_stopped) : error;
                    running = false;
                    getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("running", false).apply();
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                }
            });
            running = source != LogcatReader.Source.NONE;
            if (!running) {
                lastError = getString(R.string.logcat_stopped);
                getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("running", false).apply();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf(startId);
                return START_NOT_STICKY;
            }
        }
        return START_STICKY;
    }

    private void ensureForeground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null
                && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    getString(R.string.logcat_title), NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, LogcatActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, NOTIFICATION_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, NOTIFICATION_ID + 1,
                new Intent(this, LogcatCaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_article)
                .setContentTitle(getString(R.string.logcat_capture_notification_title))
                .setContentText(getString(R.string.logcat_capture_notification_text))
                .setContentIntent(content)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(R.drawable.ic_mtrl_clear_all, getString(R.string.logcat_stop), stop)
                .build();
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0);
    }

    private void stopCapture(int startId) {
        running = false;
        getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("running", false).apply();
        reader.stop();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf(startId);
    }

    @Override public void onDestroy() {
        running = false;
        reader.stop();
        getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("running", false).apply();
        super.onDestroy();
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }
}
