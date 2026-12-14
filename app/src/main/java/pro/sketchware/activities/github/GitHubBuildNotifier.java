package pro.sketchware.activities.github;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.FileProvider;

import java.io.File;

import pro.sketchware.R;

/**
 * Notifications shown when a GitHub Actions build finishes while Sketchware is in the background:
 * "APK ready, install?" (tap installs) or "build failed" (tap opens the project).
 */
public final class GitHubBuildNotifier {

    private static final String CHANNEL_ID = "github_build_result";
    private static final int NOTIFICATION_ID = 0x6b17;

    private GitHubBuildNotifier() {
    }

    private static NotificationManager manager(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                context.getString(R.string.github_build_notification_channel), NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(context.getString(R.string.github_build_notification_channel_desc));
        manager.createNotificationChannel(channel);
        return manager;
    }

    /**
     * @param openApp intent that brings the project back to the front (the pending install / emulator run
     *                is done there), may be null
     */
    public static void apkReady(@NonNull Context context, @NonNull String appName, @NonNull File apk,
                                @Nullable Intent openApp) {
        try {
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".provider", apk);
            Intent install = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent installIntent = PendingIntent.getActivity(context, 1, install,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_mtrl_code)
                    .setContentTitle(context.getString(R.string.github_build_notification_ready, appName))
                    .setContentText(context.getString(R.string.github_build_notification_ready_text))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setAutoCancel(true)
                    .setContentIntent(openApp != null ? openAppIntent(context, openApp) : installIntent)
                    .addAction(R.drawable.ic_mtrl_download, context.getString(R.string.github_build_notification_install), installIntent);
            manager(context).notify(NOTIFICATION_ID, builder.build());
        } catch (Exception ignored) {
            // e.g. notifications disabled
        }
    }

    public static void failed(@NonNull Context context, @NonNull String appName, @Nullable Intent openApp) {
        try {
            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_mtrl_code)
                    .setContentTitle(context.getString(R.string.github_build_notification_failed, appName))
                    .setContentText(context.getString(R.string.github_build_notification_failed_text))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true);
            if (openApp != null) builder.setContentIntent(openAppIntent(context, openApp));
            manager(context).notify(NOTIFICATION_ID, builder.build());
        } catch (Exception ignored) {
        }
    }

    /** A non-APK build (iOS / Windows / Linux) was downloaded: tap opens the project, which shows the file. */
    public static void fileReady(@NonNull Context context, @NonNull String appName, @NonNull File file,
                                 @Nullable Intent openApp) {
        try {
            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_mtrl_code)
                    .setContentTitle(context.getString(R.string.build_target_notification_ready, appName))
                    .setContentText(file.getName())
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setAutoCancel(true);
            if (openApp != null) builder.setContentIntent(openAppIntent(context, openApp));
            manager(context).notify(NOTIFICATION_ID, builder.build());
        } catch (Exception ignored) {
        }
    }

    public static void cancel(@NonNull Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        manager.cancel(NOTIFICATION_ID);
    }

    private static PendingIntent openAppIntent(Context context, Intent openApp) {
        Intent intent = new Intent(openApp).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, 2, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
