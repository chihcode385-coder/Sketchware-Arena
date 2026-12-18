package pro.sketchware.ai.agent;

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

import pro.sketchware.R;

/** Keeps the AI Agent process important while a task continues with the app in the background. */
public final class AiAgentKeepAliveService extends Service {
    public static final String ACTION_START = "pro.sketchware.ai.agent.KEEP_ALIVE";
    public static final String ACTION_STOP = "pro.sketchware.ai.agent.STOP_KEEP_ALIVE";
    private static final String CHANNEL = "ai_agent_running";
    private static final int NOTIFICATION_ID = 0x414941;
    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_FIX = "fix";

    public static void start(Context context, String scId, boolean fixMode) {
        Intent intent = new Intent(context, AiAgentKeepAliveService.class)
                .setAction(ACTION_START).putExtra(EXTRA_SC_ID, scId).putExtra(EXTRA_FIX, fixMode);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, AiAgentKeepAliveService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        ensureChannel();
        String scId = intent == null ? "" : intent.getStringExtra(EXTRA_SC_ID);
        boolean fix = intent != null && intent.getBooleanExtra(EXTRA_FIX, false);
        Intent open = AiAgentActivity.intent(this, scId, fix).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, NOTIFICATION_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_ai)
                .setContentTitle(getString(R.string.ai_agent_notification_title))
                .setContentText(getString(R.string.ai_agent_notification_text))
                .setContentIntent(pending)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
        int type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
        return START_NOT_STICKY;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    getString(R.string.ai_agent_notification_title), NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
