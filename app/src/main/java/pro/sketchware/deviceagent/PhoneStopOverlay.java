package pro.sketchware.deviceagent;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.annotation.Nullable;

/**
 * Sketchware Arena — while the AI controls the project's app on this phone, a red floating "Stop AI" button stays on
 * top of every app (needs "Display over other apps"; without it the notification of the running agent has Stop).
 * Tap: the agent stops at once. Drag: move it out of the way.
 */
public final class PhoneStopOverlay {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    @Nullable
    private static View view;

    private PhoneStopOverlay() {
    }

    public static boolean canShow(Context context) {
        return Settings.canDrawOverlays(context);
    }

    /** Any thread. */
    public static void show(Context context, String label, Runnable onStop) {
        Context app = context.getApplicationContext();
        MAIN.post(() -> {
            if (view != null || !canShow(app)) return;
            WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            float density = app.getResources().getDisplayMetrics().density;
            TextView button = new TextView(app);
            button.setText("■  " + label);
            button.setTextColor(Color.WHITE);
            button.setTypeface(Typeface.DEFAULT_BOLD);
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            int padH = (int) (14 * density), padV = (int) (9 * density);
            button.setPadding(padH, padV, padH, padV);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE6D32F2F);
            bg.setCornerRadius(24 * density);
            bg.setStroke((int) (1.5f * density), 0x66FFFFFF);
            button.setBackground(bg);
            button.setElevation(8 * density);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.x = (int) (12 * density);
            lp.y = (int) (90 * density);
            attachDrag(button, wm, lp, () -> {
                hide();
                onStop.run();
            });
            try {
                wm.addView(button, lp);
                view = button;
            } catch (Throwable ignored) {
            }
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private static void attachDrag(View v, WindowManager wm, WindowManager.LayoutParams lp, Runnable onTap) {
        float[] start = new float[4];
        boolean[] moved = {false};
        int slop = (int) (8 * v.getResources().getDisplayMetrics().density);
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    start[2] = lp.x;
                    start[3] = lp.y;
                    moved[0] = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved[0] = true;
                    if (moved[0]) {
                        lp.x = (int) (start[2] - dx); // gravity END: x grows to the left
                        lp.y = (int) Math.max(0, start[3] + dy);
                        try {
                            wm.updateViewLayout(view, lp);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                case MotionEvent.ACTION_UP -> {
                    if (!moved[0]) onTap.run();
                }
                default -> {
                }
            }
            return true;
        });
    }

    /** Any thread. */
    public static void hide() {
        MAIN.post(() -> {
            View v = view;
            view = null;
            if (v == null) return;
            try {
                WindowManager wm = (WindowManager) v.getContext().getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) wm.removeView(v);
            } catch (Throwable ignored) {
            }
        });
    }
}
