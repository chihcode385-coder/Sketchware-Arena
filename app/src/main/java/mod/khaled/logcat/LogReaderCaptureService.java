package mod.khaled.logcat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import java.util.concurrent.atomic.AtomicBoolean;

import pro.sketchware.R;
import pro.sketchware.core.debug.RemoteLogBuffer;

/** Captures Sketchware debug broadcasts only after the user starts it, and keeps running off-screen. */
public final class LogReaderCaptureService extends Service {
    public static final String ACTION_START = "mod.khaled.logcat.START_CAPTURE";
    public static final String ACTION_STOP = "mod.khaled.logcat.STOP_CAPTURE";
    private static final String ACTION_DEBUG_LOG = "pro.sketchware.ACTION_NEW_DEBUG_LOG";
    private static final String CHANNEL = "log_reader_capture";
    private static final int NOTIFICATION_ID = 0x4C5243;
    private static final RemoteLogBuffer LOGS = new RemoteLogBuffer();
    private static volatile boolean running;

    private final AtomicBoolean receiverRegistered = new AtomicBoolean();
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_DEBUG_LOG.equals(intent.getAction())) return;
            String line = intent.getStringExtra("log");
            if (line == null) return;
            LOGS.append(intent.getStringExtra("packageName"), line);
        }
    };

    public static void start(Context context) {
        Intent intent = new Intent(context, LogReaderCaptureService.class).setAction(ACTION_START);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void stop(Context context) {
        context.startService(new Intent(context, LogReaderCaptureService.class).setAction(ACTION_STOP));
    }

    public static boolean isRunning() { return running; }
    public static RemoteLogBuffer.Snapshot getLogs(long afterSequence, long generation) {
        return LOGS.snapshot(afterSequence, generation);
    }
    public static void clearLogs() { LOGS.clear(); }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopCapture(startId);
            return START_NOT_STICKY;
        }
        startForegroundNotification();
        if (receiverRegistered.compareAndSet(false, true)) {
            IntentFilter filter = new IntentFilter(ACTION_DEBUG_LOG);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(receiver, filter);
            }
        }
        running = true;
        getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("running", true).apply();
        return START_STICKY;
    }

    private void startForegroundNotification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null
                && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    getString(R.string.log_reader_capture_title), NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, LogReaderActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, NOTIFICATION_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, NOTIFICATION_ID + 1,
                new Intent(this, LogReaderCaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_article)
                .setContentTitle(getString(R.string.log_reader_capture_title))
                .setContentText(getString(R.string.log_reader_capture_text))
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
        if (receiverRegistered.compareAndSet(true, false)) {
            try { unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) { }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf(startId);
    }

    @Override public void onDestroy() {
        running = false;
        getSharedPreferences(CHANNEL, MODE_PRIVATE).edit().putBoolean("running", false).apply();
        if (receiverRegistered.compareAndSet(true, false)) {
            try { unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) { }
        }
        super.onDestroy();
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }
}
