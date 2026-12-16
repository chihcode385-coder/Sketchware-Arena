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

    static void start(Context context, String scId, String packageName) {
        Intent intent = new Intent(context, DebugService.class).putExtra("sc_id", scId).putExtra("package_name", packageName);
        try {
            ContextCompat.startForegroundService(context.getApplicationContext(), intent);
        } catch (Exception e) {
            LogUtil.e("DebugService", "Cannot start the debugger service", e);
        }
    }

    static void stop(Context context) {
        try {
            context.getApplicationContext().stopService(new Intent(context, DebugService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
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
            stopSelf();
            return START_NOT_STICKY;
        }
        if (wakeLock == null) {
            PowerManager power = getSystemService(PowerManager.class);
            if (power != null) {
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sketchware:Debugger");
                wakeLock.acquire(2 * 60 * 60 * 1000L);
            }
        }
        DebugSession session = DebugSession.current();
        if (session == null || session.isFinished()) stopSelf();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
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
