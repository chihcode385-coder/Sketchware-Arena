package pro.sketchware.devtools;

import android.accessibilityservice.AccessibilityButtonController;
import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import pro.sketchware.R;
import pro.sketchware.inspector.LayoutInspector;
import pro.sketchware.inspector.LayoutInspectorActivity;

/**
 * Sketchware Arena — Dev Tools: Sketchware's accessibility service ("view the screen and its content"). It only
 * reads: the Layout Inspector / Measure tools get the views of the app on screen WITH their resource ids
 * ({@code com.example:id/button1}), and on Android 11+ a screenshot, without being the digital assistant. The
 * accessibility button (or shortcut) inspects the current screen.
 */
public class InspectorAccessibilityService extends AccessibilityService {

    @Nullable
    private static volatile InspectorAccessibilityService instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    @Nullable
    private AccessibilityButtonController.AccessibilityButtonCallback buttonCallback;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                buttonCallback = new AccessibilityButtonController.AccessibilityButtonCallback() {
                    @Override
                    public void onClicked(AccessibilityButtonController controller) {
                        inspectNow(InspectorAccessibilityService.this, null);
                    }
                };
                getAccessibilityButtonController().registerAccessibilityButtonCallback(buttonCallback, main);
            } catch (Throwable ignored) {
            }
        }
    }

    // Only component names are remembered in RAM, not screen contents or an event history.
    private static final java.util.Map<String, String> activities = new java.util.LinkedHashMap<>();

    @Nullable
    static synchronized String activityOf(String pkg) {
        return activities.get(pkg);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || event.getPackageName() == null || event.getClassName() == null) return;
        String pkg = event.getPackageName().toString();
        String cls = event.getClassName().toString();
        if (cls.startsWith(".")) cls = pkg + cls;
        try {
            android.content.pm.ActivityInfo info = getPackageManager().getActivityInfo(new ComponentName(pkg, cls), 0);
            synchronized (InspectorAccessibilityService.class) {
                if (activities.size() >= 32 && !activities.containsKey(pkg)) {
                    activities.remove(activities.keySet().iterator().next());
                }
                activities.put(pkg, info.targetActivity == null ? info.name : info.targetActivity);
            }
        } catch (Exception ignored) {
            // Dialogs and view class names are not activities. Never replace a known activity with one.
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        release();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        release();
        super.onDestroy();
    }

    private void release() {
        if (instance == this) {
            instance = null;
            synchronized (InspectorAccessibilityService.class) { activities.clear(); }
        }
        if (Build.VERSION.SDK_INT >= 26 && buttonCallback != null) {
            try {
                getAccessibilityButtonController().unregisterAccessibilityButtonCallback(buttonCallback);
            } catch (Throwable ignored) {
            }
            buttonCallback = null;
        }
    }

    // ------------------------------------------------------------------ state

    /** The service is connected now (turned on in the accessibility settings). */
    public static boolean isRunning() {
        return instance != null;
    }

    /** Turned on in Settings → Accessibility (it may be connecting). */
    public static boolean isEnabled(Context context) {
        if (instance != null) return true;
        try {
            String enabled = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            ComponentName me = new ComponentName(context, InspectorAccessibilityService.class);
            for (String s : enabled.split(":")) {
                ComponentName c = ComponentName.unflattenFromString(s);
                if (me.equals(c)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Settings → Accessibility (Sketchware → Layout Inspector). */
    public static void openSettings(Context context) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            if (!(context instanceof android.app.Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // jumps to the service on some phones (Pixel / Android 11+)
            String name = new ComponentName(context, InspectorAccessibilityService.class).flattenToString();
            android.os.Bundle args = new android.os.Bundle();
            args.putString(":settings:fragment_args_key", name);
            intent.putExtra(":settings:fragment_args_key", name);
            intent.putExtra(":settings:show_fragment_args", args);
            context.startActivity(intent);
        } catch (Throwable e) {
            Toast.makeText(context, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ reading the screen

    private DisplayMetrics metrics() {
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(metrics);
        else metrics = getResources().getDisplayMetrics();
        return metrics;
    }

    /** The views of the screen now (no picture), e.g. to add the ids to an assist snapshot. Null when off. */
    @Nullable
    static LayoutInspector.Snapshot readTree() {
        InspectorAccessibilityService service = instance;
        if (service == null) return null;
        try {
            return AccessibilitySnapshot.build(service, null, service.metrics());
        } catch (Throwable e) {
            return null;
        }
    }

    public interface Done {
        void onDone(boolean opened);
    }

    /**
     * Reads the app on screen (views with ids + a screenshot on Android 11+) and opens the tool chosen in Dev Tools
     * (Layout Inspector / Measure / Colors). False when the service isn't on.
     */
    public static boolean inspect(@Nullable Done done) {
        InspectorAccessibilityService service = instance;
        if (service == null) return false;
        inspectNow(service, done);
        return true;
    }

    private static void inspectNow(InspectorAccessibilityService service, @Nullable Done done) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                service.takeScreenshot(Display.DEFAULT_DISPLAY, service.getMainExecutor(), new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(@NonNull ScreenshotResult result) {
                        Bitmap picture = null;
                        try {
                            android.hardware.HardwareBuffer buffer = result.getHardwareBuffer();
                            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                            // a normal bitmap: the color picker reads its pixels
                            if (hardware != null) picture = hardware.copy(Bitmap.Config.ARGB_8888, false);
                            buffer.close();
                        } catch (Throwable ignored) {
                        }
                        service.finish(picture, done);
                    }

                    @Override
                    public void onFailure(int errorCode) {
                        // a secure screen (FLAG_SECURE) or too soon after the last one: the views alone
                        service.finish(null, done);
                    }
                });
                return;
            } catch (Throwable ignored) {
            }
        }
        service.finish(null, done);
    }

    private void finish(@Nullable Bitmap picture, @Nullable Done done) {
        new Thread(() -> {
            LayoutInspector.Snapshot snapshot = null;
            String error = null;
            try {
                snapshot = AccessibilitySnapshot.build(this, picture, metrics());
            } catch (Throwable e) {
                error = String.valueOf(e.getMessage());
            }
            LayoutInspector.Snapshot s = snapshot;
            String err = error;
            main.post(() -> {
                boolean opened = false;
                if (s == null || s.all.isEmpty()) {
                    Toast.makeText(this, err != null ? err : getString(R.string.devtools_a11y_nothing), Toast.LENGTH_LONG).show();
                } else {
                    opened = open(this, s);
                }
                if (done != null) done.onDone(opened);
                InspectorBubbleService.showAgain(this);
            });
        }, "a11y-inspect").start();
    }

    /** Opens the tool chosen in Dev Tools with the snapshot. */
    static boolean open(Context c, LayoutInspector.Snapshot snapshot) {
        String tool = DevToolsActivity.bubbleTool(c);
        Intent intent = tool.equals(DevToolsActivity.TOOL_INSPECTOR) ? LayoutInspectorActivity.systemIntent(c, snapshot)
                : MeasureActivity.intent(c, snapshot, tool.equals(DevToolsActivity.TOOL_COLOR));
        try {
            c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Throwable e) {
            Toast.makeText(c, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
