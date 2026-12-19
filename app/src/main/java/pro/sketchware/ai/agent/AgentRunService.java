package pro.sketchware.ai.agent;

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

import java.util.LinkedHashMap;
import java.util.Map;

import pro.sketchware.R;

/**
 * Sketchware Arena: keeps Sketchware alive while an AI Agent chat works with its screen in the background (the
 * agent's own screen keeps running, this only shows "AI Agent is working" and keeps the process in the foreground).
 * Tapping the notification brings the chat back. Several projects can run at the same time.
 */
public class AgentRunService extends Service {

    private static final String CHANNEL = "ai_agent_running";
    private static final int NOTIFICATION_ID = 0xA6E7;
    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_STATUS = "status";

    /** Running projects → their last status line. */
    private static final Map<String, String> running = new LinkedHashMap<>();

    /** The agent of {@code scId} started (or its status changed). */
    public static void update(Context context, String scId, @Nullable String status) {
        synchronized (running) {
            running.put(scId, status == null ? "" : status);
        }
        try {
            Intent intent = new Intent(context, AgentRunService.class).putExtra(EXTRA_SC_ID, scId).putExtra(EXTRA_STATUS, status);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (Throwable ignored) {
            // not allowed right now (e.g. Sketchware is in the background on Android 12+): the screen still runs
        }
    }

    /** Status line only (no restart of the service when it isn't running). */
    public static void status(Context context, String scId, String status) {
        boolean known;
        synchronized (running) {
            known = running.containsKey(scId);
            if (known) running.put(scId, status);
        }
        if (!known) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) return;
        try {
            manager.notify(NOTIFICATION_ID, build(context, scId));
        } catch (Throwable ignored) {
        }
    }

    /** The agent of {@code scId} finished or was stopped. */
    public static void finished(Context context, String scId) {
        boolean empty;
        synchronized (running) {
            if (running.remove(scId) == null) return;
            empty = running.isEmpty();
        }
        try {
            if (empty) {
                context.stopService(new Intent(context, AgentRunService.class));
            } else {
                String next, line;
                synchronized (running) {
                    next = running.keySet().iterator().next();
                    line = running.get(next);
                }
                status(context, next, line);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isRunning(String scId) {
        synchronized (running) {
            return running.containsKey(scId);
        }
    }

    private static NotificationCompat.Builder base(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
        if (manager != null && Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.ai_agent_bg_channel),
                    NotificationManager.IMPORTANCE_LOW));
        }
        return new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_ai)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setProgress(0, 0, true);
    }

    private static android.app.Notification build(Context context, String scId) {
        int count;
        String status;
        synchronized (running) {
            count = running.size();
            status = running.get(scId);
        }
        PendingIntent open = PendingIntent.getActivity(context, scId.hashCode(),
                AiAgentActivity.intent(context, scId, false),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String title = count > 1 ? context.getString(R.string.ai_agent_bg_title_many, count)
                : context.getString(R.string.ai_agent_bg_title, scId);
        return base(context)
                .setContentTitle(title)
                .setContentText(status == null || status.isEmpty() ? context.getString(R.string.ai_agent_bg_text) : status)
                .setContentIntent(open)
                .build();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String scId = intent == null ? null : intent.getStringExtra(EXTRA_SC_ID);
        if (scId == null) {
            synchronized (running) {
                scId = running.isEmpty() ? null : running.keySet().iterator().next();
            }
        }
        // started with startForegroundService(): in the foreground first, whatever comes next
        android.app.Notification notification = scId == null
                ? base(this).setContentTitle(getString(R.string.ai_agent_bg_text)).build() : build(this, scId);
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                    Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0);
        } catch (Throwable t) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (scId == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        stopSelf();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
