package pro.sketchware.devtools;

import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import pro.sketchware.R;

/**
 * Sketchware Arena — Dev Tools: a floating bubble over every app ("Display over other apps"). Tap: the Layout
 * Inspector reads the screen of the app under it (through the assistant, {@link AssistInspectorService}). Drag: move
 * it. Long press: remove it. Stays while its notification is shown.
 */
public class InspectorBubbleService extends Service {

    private static final String CHANNEL = "devtools_bubble";
    private static final int NOTIFICATION_ID = 0x5D7001;
    private static final String ACTION_STOP = "pro.sketchware.devtools.STOP_BUBBLE";
    private static final String ACTION_SHOW = "pro.sketchware.devtools.SHOW_BUBBLE";

    private static volatile boolean running;
    private final Handler main = new Handler(Looper.getMainLooper());
    @Nullable
    private View bubble;
    @Nullable
    private WindowManager.LayoutParams params;

    public static boolean isRunning() {
        return running;
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, InspectorBubbleService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, InspectorBubbleService.class));
    }

    /** After an inspection: the bubble comes back. */
    static void showAgain(Context context) {
        if (!running) return;
        try {
            context.startService(new Intent(context, InspectorBubbleService.class).setAction(ACTION_SHOW));
        } catch (Throwable ignored) {
            // not allowed from the background on some versions: it shows again by itself (timeout)
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        startInForeground();
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.devtools_need_overlay, Toast.LENGTH_LONG).show();
            stopSelf();
            return;
        }
        addBubble();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSelf();
        } else if (ACTION_SHOW.equals(action)) {
            setBubbleVisible(true);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacksAndMessages(null);
        View v = bubble;
        bubble = null;
        if (v != null) {
            try {
                ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(v);
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    private void startInForeground() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null && Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.devtools_bubble_channel),
                    NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, InspectorBubbleService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 2, new Intent(this, DevToolsActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        android.app.Notification notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_search)
                .setContentTitle(getString(R.string.devtools_bubble_title))
                .setContentText(getString(R.string.devtools_bubble_text))
                .setContentIntent(open)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(0, getString(R.string.devtools_bubble_stop), stop)
                .build();
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification,
                    Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0);
        } catch (Throwable e) {
            stopSelf();
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void addBubble() {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        float d = getResources().getDisplayMetrics().density;
        int size = (int) (52 * d);
        ImageView view = new ImageView(this);
        view.setImageResource(R.drawable.ic_mtrl_search);
        view.setColorFilter(0xFFFFFFFF);
        int pad = (int) (14 * d);
        view.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xE63F51B5);
        bg.setStroke((int) (2 * d), 0x88FFFFFF);
        view.setBackground(bg);
        view.setElevation(6 * d);
        view.setContentDescription(getString(R.string.devtools_inspector_title));

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = (int) (8 * d);
        lp.y = getResources().getDisplayMetrics().heightPixels / 3;

        float[] start = new float[4];
        boolean[] moved = {false};
        boolean[] longPressed = {false};
        int slop = (int) (8 * d);
        Runnable longPress = () -> {
            longPressed[0] = true;
            Toast.makeText(this, R.string.devtools_bubble_removed, Toast.LENGTH_SHORT).show();
            stopSelf();
        };
        view.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    start[2] = lp.x;
                    start[3] = lp.y;
                    moved[0] = false;
                    longPressed[0] = false;
                    main.postDelayed(longPress, 700);
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) {
                        moved[0] = true;
                        main.removeCallbacks(longPress);
                    }
                    if (moved[0]) {
                        lp.x = (int) (start[2] + dx);
                        lp.y = (int) Math.max(0, start[3] + dy);
                        try {
                            wm.updateViewLayout(v, lp);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                case MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress);
                    if (!moved[0] && !longPressed[0]) inspect();
                }
                case MotionEvent.ACTION_CANCEL -> main.removeCallbacks(longPress);
                default -> {
                }
            }
            return true;
        });
        try {
            wm.addView(view, lp);
            bubble = view;
            params = lp;
        } catch (Throwable e) {
            Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    private void setBubbleVisible(boolean visible) {
        View v = bubble;
        if (v != null) v.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** Hides itself (so it isn't in the screenshot), then asks the assistant to read the screen. */
    private void inspect() {
        // Sketchware Arena: the accessibility service reads the screen with the views' ids (no assistant needed)
        if (InspectorAccessibilityService.isRunning()) {
            setBubbleVisible(false);
            main.postDelayed(() -> {
                if (!InspectorAccessibilityService.inspect(opened -> setBubbleVisible(true))) setBubbleVisible(true);
            }, 250);
            main.postDelayed(() -> setBubbleVisible(true), 8000);
            return;
        }
        if (!AssistInspectorService.isActive(this)) {
            Toast.makeText(this, R.string.devtools_need_assistant, Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, DevToolsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        setBubbleVisible(false);
        main.postDelayed(() -> {
            if (!AssistInspectorService.inspect()) {
                Toast.makeText(this, R.string.devtools_assistant_not_ready, Toast.LENGTH_LONG).show();
                setBubbleVisible(true);
                return;
            }
            // back in any case after a while (the session may end without telling)
            main.postDelayed(() -> setBubbleVisible(true), 8000);
        }, 180);
    }
}
