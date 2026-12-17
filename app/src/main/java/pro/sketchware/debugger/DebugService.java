package pro.sketchware.debugger;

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
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import mod.jbk.util.LogUtil;
import pro.sketchware.R;

/**
 * Keeps Sketchware running while it debugs an app. The app being debugged comes to the front, so Sketchware is in
 * the background holding the debugger connection — and many phones (ColorOS, MIUI, One UI…) freeze background apps
 * after a few seconds, which leaves the app on "Waiting For Debugger" forever. A foreground service is not frozen.
 */
public class DebugService extends Service {

    private static final String CHANNEL = "debugger";
    private static final int NOTIFICATION_ID = 0x5D3B;
    private PowerManager.WakeLock wakeLock;

    /*
     * Android crashes the app ("did not then call Service.startForeground()") when a service started with
     * startForegroundService() is stopped before its onStartCommand() called startForeground() — which happened when
     * debugging failed right away. So stop() never calls stopService(): it asks the running service to stop itself
     * once it is in the foreground (or marks the stop for onStartCommand()).
     */
    private static volatile DebugService instance;
    private static volatile boolean stopRequested;
    private volatile boolean inForeground;
    private volatile int lastStartId;

    static void start(Context context, String scId, String packageName) {
        stopRequested = false;
        Intent intent = new Intent(context, DebugService.class).putExtra("sc_id", scId).putExtra("package_name", packageName);
        try {
            ContextCompat.startForegroundService(context.getApplicationContext(), intent);
        } catch (Exception e) {
            LogUtil.e("DebugService", "Cannot start the debugger service", e);
        }
    }

    static void stop(Context context) {
        stopRequested = true;
        DebugService service = instance;
        if (service != null && service.inForeground) service.finish();
    }

    /** Leaves the foreground and stops — unless a newer start() is already on its way (stopSelf(startId)). */
    private void finish() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        } catch (Exception ignored) {
        }
        stopSelf(lastStartId);
    }

    private static final String STOP_CHANNEL = "debugger_stops";
    private static final int STOP_NOTIFICATION_ID = 0x5D3C;

    /**
     * The app stopped at a breakpoint / exception while it is in front: a heads-up notification that opens the
     * Debugger, and the Debugger itself when Android lets Sketchware start it (it is in front, or may draw overlays).
     */
    static void stopped(Context context, String scId, String packageName, String where) {
        Context app = context.getApplicationContext();
        Intent open = new Intent(app, DebuggerActivity.class).putExtra("sc_id", scId).putExtra("package_name", packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            NotificationManager manager = app.getSystemService(NotificationManager.class);
            if (manager != null) {
                if (Build.VERSION.SDK_INT >= 26) {
                    manager.createNotificationChannel(new NotificationChannel(STOP_CHANNEL,
                            app.getString(R.string.debugger_stop_channel), NotificationManager.IMPORTANCE_HIGH));
                }
                PendingIntent content = PendingIntent.getActivity(app, 1, open,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                Notification notification = new NotificationCompat.Builder(app, STOP_CHANNEL)
                        .setSmallIcon(R.drawable.ic_mtrl_bug_report)
                        .setContentTitle(app.getString(R.string.debugger_stop_title, packageName))
                        .setContentText(where)
                        .setStyle(new NotificationCompat.BigTextStyle().bigText(where))
                        .setContentIntent(content)
                        .setAutoCancel(true)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setCategory(NotificationCompat.CATEGORY_STATUS)
                        .build();
                manager.notify(STOP_NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            LogUtil.e("DebugService", "stop notification", e);
        }
        try {
            app.startActivity(open);
        } catch (Exception ignored) {
            // started from the background: Android may block it, the notification is there
        }
    }

    static void clearStopped(Context context) {
        try {
            NotificationManager manager = context.getApplicationContext().getSystemService(NotificationManager.class);
            if (manager != null) manager.cancel(STOP_NOTIFICATION_ID);
        } catch (Exception ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        String scId = intent == null ? null : intent.getStringExtra("sc_id");
        String packageName = intent == null ? "" : intent.getStringExtra("package_name");
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && manager != null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.debugger_title),
                    NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, DebuggerActivity.class).putExtra("sc_id", scId).putExtra("package_name", packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_code)
                .setContentTitle(getString(R.string.debugger_notification_title, packageName))
                .setContentText(getString(R.string.debugger_notification_text))
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                    Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0);
        } catch (Exception e) {
            LogUtil.e("DebugService", "startForeground", e);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        instance = this;
        inForeground = true;
        if (wakeLock == null) {
            PowerManager power = getSystemService(PowerManager.class);
            if (power != null) {
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sketchware:Debugger");
                wakeLock.acquire(2 * 60 * 60 * 1000L);
            }
        }
        DebugSession session = DebugSession.current();
        if (stopRequested || session == null || session.isFinished()) finish();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        inForeground = false;
        clearStopped(this);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
