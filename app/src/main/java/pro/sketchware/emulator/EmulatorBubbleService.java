package pro.sketchware.emulator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import pro.sketchware.R;
import pro.sketchware.activities.github.CloudEmulatorActivity;
import pro.sketchware.blackbox.EmulatorAppsActivity;
import pro.sketchware.utility.ThemeUtils;

/** Floating quick switcher for a running BlackBox guest or cloud Android emulator. */
public final class EmulatorBubbleService extends Service {
    public static final String ACTION_ACTIVE = "pro.sketchware.emulator.BUBBLE_ACTIVE";
    public static final String ACTION_SHOW = "pro.sketchware.emulator.BUBBLE_SHOW";
    public static final String ACTION_HIDE = "pro.sketchware.emulator.BUBBLE_HIDE";
    public static final String ACTION_STOP = "pro.sketchware.emulator.BUBBLE_STOP";
    private static final String CHANNEL = "emulator_bubble";
    private static final int NOTIFICATION_ID = 0x454D55;

    private WindowManager windowManager;
    @Nullable private View bubble;
    @Nullable private View panel;
    @Nullable private WindowManager.LayoutParams bubbleParams;
    @Nullable private WindowManager.LayoutParams panelParams;
    private int startX, startY;
    private float downX, downY;
    private boolean foregroundStarted;
    private boolean dragged;

    public static void activate(Context context) {
        ContextCompat.startForegroundService(context, new Intent(context, EmulatorBubbleService.class).setAction(ACTION_ACTIVE));
    }

    public static void show(Context context) {
        Intent intent = new Intent(context, EmulatorBubbleService.class).setAction(ACTION_SHOW);
        if (Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(context, intent);
        else context.startService(intent);
    }

    public static void hide(Context context) {
        context.startService(new Intent(context, EmulatorBubbleService.class).setAction(ACTION_HIDE));
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, EmulatorBubbleService.class));
    }

    /** Offers the system overlay permission so the bubble can appear after the user leaves the emulator. */
    public static void requestPermissionIfNeeded(android.app.Activity activity) {
        if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(activity)) return;
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.emulator_bubble_permission_title)
                .setMessage(R.string.emulator_bubble_permission_message)
                .setPositiveButton(R.string.emulator_bubble_permission_allow, (dialog, which) -> {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:" + activity.getPackageName()));
                    try { activity.startActivity(intent); }
                    catch (Exception ignored) {
                        try { activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); }
                        catch (Exception e) { android.widget.Toast.makeText(activity, R.string.emulator_bubble_permission_open_failed, android.widget.Toast.LENGTH_LONG).show(); }
                    }
                })
                .setNegativeButton(R.string.emulator_bubble_permission_skip, null)
                .show();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        ensureChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_ACTIVE : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            removeOverlay();
            stopForeground(STOP_FOREGROUND_REMOVE);
            foregroundStarted = false;
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_ACTIVE.equals(action)) {
            startForegroundNow();
        } else if (ACTION_SHOW.equals(action)) {
            // ACTION_SHOW may be the first start after Android reclaimed the service while
            // the app was backgrounded. Enter foreground before adding the overlay.
            if (!foregroundStarted) startForegroundNow();
            showBubble();
        } else if (ACTION_HIDE.equals(action)) {
            hideBubble();
            if (!foregroundStarted) stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    private void startForegroundNow() {
        Intent open = new Intent(this, EmulatorAppsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pending = PendingIntent.getActivity(this, NOTIFICATION_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_android)
                .setContentTitle(getString(R.string.emulator_bubble_notification_title))
                .setContentText(getString(R.string.emulator_bubble_notification_text))
                .setContentIntent(pending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build();
        int type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type);
        foregroundStarted = true;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    getString(R.string.emulator_bubble_notification_title), NotificationManager.IMPORTANCE_LOW));
        }
    }

    private void showBubble() {
        if (!Settings.canDrawOverlays(this) || windowManager == null) return;
        if (bubble == null) createBubble();
        if (bubble == null || bubble.getParent() != null) return;
        try {
            windowManager.addView(bubble, bubbleParams);
        } catch (Exception ignored) {
        }
    }

    private void hideBubble() {
        removeView(bubble);
        removeView(panel);
        bubble = null;
        panel = null;
        bubbleParams = null;
        panelParams = null;
    }

    private void removeOverlay() {
        hideBubble();
    }

    private void removeView(@Nullable View view) {
        if (view == null || windowManager == null || view.getParent() == null) return;
        try {
            windowManager.removeView(view);
        } catch (Exception ignored) {
        }
    }

    private void createBubble() {
        android.view.ContextThemeWrapper themed = new android.view.ContextThemeWrapper(this, R.style.Theme_SketchwarePro);
        int size = dp(58);
        FrameLayout circle = new FrameLayout(themed);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(ThemeUtils.getColor(themed, androidx.appcompat.R.attr.colorPrimary));
        circle.setBackground(bg);
        circle.setElevation(dp(8));
        ImageView icon = new ImageView(themed);
        icon.setImageResource(R.drawable.ic_mtrl_android);
        icon.setColorFilter(ThemeUtils.getColor(themed, com.google.android.material.R.attr.colorOnPrimary));
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER);
        circle.addView(icon, iconLp);
        bubbleParams = overlayParams(size, size, Gravity.END | Gravity.CENTER_VERTICAL);
        bubbleParams.x = dp(8);
        bubbleParams.y = 0;
        circle.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN -> {
                    dragged = false;
                    startX = bubbleParams.x;
                    startY = bubbleParams.y;
                    downX = event.getRawX();
                    downY = event.getRawY();
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    int dx = (int) (event.getRawX() - downX);
                    int dy = (int) (event.getRawY() - downY);
                    if (Math.abs(dx) + Math.abs(dy) > dp(6)) dragged = true;
                    bubbleParams.x = Math.max(0, startX + dx);
                    bubbleParams.y = startY + dy;
                    try { windowManager.updateViewLayout(circle, bubbleParams); } catch (Exception ignored) {}
                    return true;
                }
                case MotionEvent.ACTION_UP -> {
                    if (!dragged) showPanel();
                    return true;
                }
                default -> { return false; }
            }
        });
        bubble = circle;
    }

    private WindowManager.LayoutParams overlayParams(int width, int height, int gravity) {
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = gravity;
        return params;
    }

    private void showPanel() {
        if (!Settings.canDrawOverlays(this) || windowManager == null) return;
        removeView(panel);
        android.view.ContextThemeWrapper themed = new android.view.ContextThemeWrapper(this, R.style.Theme_SketchwarePro);
        LinearLayout content = new LinearLayout(themed);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(16), dp(20), dp(18));
        content.setBackgroundColor(ThemeUtils.getColor(themed, com.google.android.material.R.attr.colorSurface));

        LinearLayout heading = new LinearLayout(themed);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(themed);
        title.setText(R.string.emulator_bubble_title);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton close = new MaterialButton(themed, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        close.setText(R.string.common_word_close);
        close.setOnClickListener(v -> removeView(panel));
        heading.addView(close);
        content.addView(heading);

        MaterialButton blackBox = new MaterialButton(themed);
        blackBox.setText(R.string.emulator_bubble_blackbox);
        blackBox.setIconResource(R.drawable.ic_mtrl_android);
        blackBox.setOnClickListener(v -> {
            hideBubble();
            startActivity(new Intent(this, EmulatorAppsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        });
        content.addView(blackBox, buttonParams());

        MaterialButton cloud = new MaterialButton(themed, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        cloud.setText(R.string.emulator_bubble_cloud);
        cloud.setIconResource(R.drawable.ic_mtrl_cloud_upload);
        cloud.setOnClickListener(v -> {
            if (CloudEmulatorActivity.runningSession(null) == null) {
                android.widget.Toast.makeText(this, R.string.emulator_bubble_no_cloud, android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            hideBubble();
            CloudEmulatorActivity.reconnect(this);
        });
        content.addView(cloud, buttonParams());

        MaterialCardView card = new MaterialCardView(themed);
        card.setRadius(dp(24));
        card.setCardElevation(dp(14));
        card.setCardBackgroundColor(ThemeUtils.getColor(themed, com.google.android.material.R.attr.colorSurface));
        card.addView(content);
        panel = card;
        panelParams = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        panelParams.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        try { windowManager.addView(panel, panelParams); } catch (Exception ignored) { panel = null; }
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        return lp;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onDestroy() {
        removeOverlay();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
