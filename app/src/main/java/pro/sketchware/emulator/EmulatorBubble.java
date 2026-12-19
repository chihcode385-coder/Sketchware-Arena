package pro.sketchware.emulator;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import pro.sketchware.R;
import pro.sketchware.activities.github.CloudEmulatorActivity;
import pro.sketchware.blackbox.EmbeddedBlackBox;
import pro.sketchware.blackbox.EmulatorAppsActivity;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;

/**
 * A round floating button on Sketchware's screens while an emulator runs (an app in BlackBox, or a Cloud Emulator
 * session in GitHub Actions) and the user left the emulator's page. Tap: a bottom sheet with BlackBox and Cloud.
 * Drag it anywhere (it sticks to the nearest side); long press hides it until the emulators stop.
 * Only inside Sketchware (no overlay permission).
 */
public final class EmulatorBubble implements Application.ActivityLifecycleCallbacks {

    private static final String TAG_VIEW = "sketchware_emulator_bubble";
    private static final long POLL_MS = 3000;

    /** Position (fractions of the screen), kept between screens. */
    private static float fx = 1f;
    private static float fy = 0.62f;
    /** Hidden by a long press, until nothing runs any more. */
    private static boolean dismissed;

    public static void install(Application application) {
        application.registerActivityLifecycleCallbacks(new EmulatorBubble());
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    @Nullable
    private Activity current;
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            Activity a = current;
            if (a == null) return;
            refresh(a);
            main.postDelayed(this, POLL_MS);
        }
    };

    private EmulatorBubble() {
    }

    // ------------------------------------------------------------------ state

    private static boolean cloudRunning() {
        try {
            return CloudEmulatorActivity.runningSession(null) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int blackBoxRunning(Activity a) {
        return EmbeddedBlackBox.runningGuestCount(a);
    }

    private static boolean excluded(Activity a) {
        // only on the Design screen (not the emulators' own pages or the other screens)
        return !(a instanceof com.besome.sketch.design.DesignActivity) || a.isFinishing();
    }

    private void refresh(Activity a) {
        boolean running = cloudRunning() || blackBoxRunning(a) > 0;
        if (!running) dismissed = false;
        boolean show = running && !dismissed && !excluded(a);
        ViewGroup content = a.findViewById(android.R.id.content);
        if (content == null) return;
        View existing = content.findViewWithTag(TAG_VIEW);
        if (show && existing == null) {
            content.addView(create(a, content));
        } else if (!show && existing != null) {
            content.removeView(existing);
        }
    }

    // ------------------------------------------------------------------ view

    private static int dp(Activity a, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
    }

    @SuppressLint("ClickableViewAccessibility")
    private View create(Activity a, ViewGroup content) {
        int size = dp(a, 56);
        FrameLayout bubble = new FrameLayout(a);
        bubble.setTag(TAG_VIEW);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(ThemeUtils.getColor(a, R.attr.colorPrimary));
        bubble.setBackground(circle);
        bubble.setElevation(dp(a, 8));
        bubble.setContentDescription(a.getString(R.string.emulator_bubble_title));
        ImageView icon = new ImageView(a);
        icon.setImageResource(R.drawable.ic_mtrl_devices);
        icon.setColorFilter(ThemeUtils.getColor(a, R.attr.colorOnPrimary));
        int pad = dp(a, 15);
        icon.setPadding(pad, pad, pad, pad);
        bubble.addView(icon, new FrameLayout.LayoutParams(size, size));
        // "live" dot
        View dot = new View(a);
        GradientDrawable green = new GradientDrawable();
        green.setShape(GradientDrawable.OVAL);
        green.setColor(0xFF25D366);
        green.setStroke(dp(a, 2), Color.WHITE);
        dot.setBackground(green);
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dp(a, 14), dp(a, 14), Gravity.TOP | Gravity.END);
        dotLp.topMargin = dp(a, 2);
        dotLp.rightMargin = dp(a, 2);
        bubble.addView(dot, dotLp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
        bubble.setLayoutParams(lp);
        bubble.post(() -> place(bubble, content));

        int slop = ViewConfiguration.get(a).getScaledTouchSlop();
        float[] start = new float[4];
        boolean[] dragging = {false};
        Runnable longPress = () -> {
            dragging[0] = true; // no tap after it
            dismissed = true;
            content.removeView(bubble);
            SketchwareUtil.toast(a.getString(R.string.emulator_bubble_hidden));
        };
        bubble.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    start[2] = v.getX();
                    start[3] = v.getY();
                    dragging[0] = false;
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start();
                    main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout() + 300);
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
                    if (!dragging[0] && Math.hypot(dx, dy) > slop) {
                        dragging[0] = true;
                        main.removeCallbacks(longPress);
                    }
                    if (dragging[0]) {
                        v.setX(clamp(start[2] + dx, 0, content.getWidth() - v.getWidth()));
                        v.setY(clamp(start[3] + dy, 0, content.getHeight() - v.getHeight()));
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress);
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80).start();
                    if (dragging[0]) {
                        snap(v, content);
                    } else if (e.getActionMasked() == MotionEvent.ACTION_UP && bubble.getParent() != null) {
                        showSheet(a);
                    }
                }
                default -> {
                }
            }
            return true;
        });
        return bubble;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static void place(View v, ViewGroup content) {
        int w = content.getWidth() - v.getWidth(), h = content.getHeight() - v.getHeight();
        int margin = (int) (v.getWidth() * 0.15f);
        v.setX(fx >= 0.5f ? w - margin : margin);
        v.setY(clamp(fy * h, margin, h - margin));
    }

    private static void snap(View v, ViewGroup content) {
        int w = content.getWidth() - v.getWidth(), h = content.getHeight() - v.getHeight();
        int margin = (int) (v.getWidth() * 0.15f);
        float target = v.getX() + v.getWidth() / 2f < content.getWidth() / 2f ? margin : w - margin;
        fx = target > w / 2f ? 1f : 0f;
        fy = h <= 0 ? 0.6f : clamp(v.getY(), margin, h - margin) / h;
        ValueAnimator anim = ValueAnimator.ofFloat(v.getX(), target);
        anim.setDuration(180);
        anim.addUpdateListener(x -> v.setX((float) x.getAnimatedValue()));
        anim.start();
        v.setY(clamp(v.getY(), margin, h - margin));
    }

    private void showSheet(Activity a) {
        int apps = blackBoxRunning(a);
        boolean cloud = cloudRunning();
        new OptionsBottomSheet(a)
                .setTitle(a.getString(R.string.emulator_bubble_title))
                .addOption(R.drawable.ic_mtrl_android, a.getString(R.string.emulator_bubble_blackbox),
                        apps > 0 ? a.getString(R.string.emulator_bubble_blackbox_running, apps)
                                : a.getString(R.string.emulator_bubble_not_running),
                        () -> openLastBlackBoxApp(a))
                .addOption(R.drawable.ic_mtrl_cloud_upload, a.getString(R.string.emulator_bubble_cloud),
                        a.getString(cloud ? R.string.emulator_bubble_cloud_running : R.string.emulator_bubble_not_running),
                        () -> {
                            if (cloudRunning()) CloudEmulatorActivity.reconnect(a);
                            else SketchwareUtil.toast(a.getString(R.string.emulator_bubble_cloud_none));
                        })
                .addOption(R.drawable.ic_mtrl_close, a.getString(R.string.emulator_bubble_hide), null, () -> {
                    dismissed = true;
                    refresh(a);
                })
                .show();
    }

    /** The last app launched in BlackBox comes back (the engine brings a running app to the front). */
    private static void openLastBlackBoxApp(Activity a) {
        String pkg = null;
        try {
            pkg = EmbeddedBlackBox.lastLaunched(a);
        } catch (Throwable ignored) {
        }
        if (pkg == null) {
            a.startActivity(new Intent(a, EmulatorAppsActivity.class));
            return;
        }
        String error = EmbeddedBlackBox.launch(a, pkg);
        if (error != null) {
            SketchwareUtil.toastError(error);
            a.startActivity(new Intent(a, EmulatorAppsActivity.class));
        }
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
        current = activity;
        main.removeCallbacks(poll);
        main.post(poll);
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {
        if (current == activity) {
            current = null;
            main.removeCallbacks(poll);
        }
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
    }

    @Override
    public void onActivityStarted(@NonNull Activity activity) {
    }

    @Override
    public void onActivityStopped(@NonNull Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
    }

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
        if (current == activity) current = null;
    }
}
