package pro.sketchware.devtools;

import android.app.assist.AssistContent;
import android.app.assist.AssistStructure;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionSession;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.inspector.LayoutInspector;
import pro.sketchware.inspector.LayoutInspectorActivity;

/**
 * Sketchware Arena — one "inspect this screen": collects the assist structure(s) of the app on screen and the
 * screenshot, then opens the Layout Inspector on them.
 */
final class AssistInspectorSession extends VoiceInteractionSession {

    static final String ARG_FROM_SKETCHWARE = "sketchware_inspect";
    /** Structure and screenshot come separately; after the first one, wait at most this long for the rest. */
    private static final long WAIT_REST_MS = 1500;
    private static final long WAIT_ANY_MS = 5000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<AssistStructure> structures = new ArrayList<>();
    @Nullable
    private Bitmap screenshot;
    private boolean gotScreenshot;
    private boolean gotStructure;
    private boolean done;
    private final Runnable finish = this::open;

    AssistInspectorSession(Context context) {
        super(context);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            // no dim / background: the app stays visible while the screen is read
            android.view.Window w = getWindow().getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public View onCreateContentView() {
        Context c = getContext();
        float d = c.getResources().getDisplayMetrics().density;
        FrameLayout root = new FrameLayout(c);
        TextView chip = new TextView(c);
        chip.setText(R.string.devtools_reading_screen);
        chip.setTextColor(Color.WHITE);
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        chip.setPadding((int) (16 * d), (int) (10 * d), (int) (16 * d), (int) (10 * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xDD202124);
        bg.setCornerRadius(24 * d);
        chip.setBackground(bg);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = (int) (96 * d);
        root.addView(chip, lp);
        return root;
    }

    @Override
    public void onShow(@Nullable Bundle args, int showFlags) {
        super.onShow(args, showFlags);
        structures.clear();
        screenshot = null;
        gotScreenshot = false;
        gotStructure = false;
        done = false;
        main.removeCallbacks(finish);
        main.postDelayed(finish, WAIT_ANY_MS);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onHandleAssist(@Nullable Bundle data, @Nullable AssistStructure structure, @Nullable AssistContent content) {
        add(structure);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onHandleAssistSecondary(@Nullable Bundle data, @Nullable AssistStructure structure,
                                        @Nullable AssistContent content, int index, int count) {
        add(structure);
    }

    private void add(@Nullable AssistStructure structure) {
        main.post(() -> {
            if (done) return;
            if (structure != null) structures.add(structure);
            gotStructure = true;
            progress();
        });
    }

    @Override
    public void onHandleScreenshot(@Nullable Bitmap screenshot) {
        main.post(() -> {
            if (done) return;
            this.screenshot = screenshot;
            gotScreenshot = true;
            progress();
        });
    }

    private void progress() {
        main.removeCallbacks(finish);
        // both arrived: a moment for the other activities' structures (split screen), else wait for the missing one
        main.postDelayed(finish, gotStructure && gotScreenshot ? 250 : WAIT_REST_MS);
    }

    private void open() {
        if (done) return;
        done = true;
        Context c = getContext();
        if (structures.isEmpty()) {
            Toast.makeText(c, R.string.devtools_no_structure, Toast.LENGTH_LONG).show();
            finishSession();
            return;
        }
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(metrics);
        else metrics = c.getResources().getDisplayMetrics();
        LayoutInspector.Snapshot snapshot;
        try {
            snapshot = AssistSnapshot.build(structures, screenshot, metrics);
            // Sketchware Arena: views without an id in the assist structure get it from the accessibility service
            LayoutInspector.Snapshot withIds = InspectorAccessibilityService.readTree();
            if (withIds != null) AccessibilitySnapshot.addMissingIds(snapshot, withIds);
        } catch (Throwable e) {
            Toast.makeText(c, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
            finishSession();
            return;
        }
        // the tool chosen in Dev Tools: Layout Inspector, or Measure & colors
        String tool = DevToolsActivity.bubbleTool(c);
        Intent intent = tool.equals(DevToolsActivity.TOOL_INSPECTOR) ? LayoutInspectorActivity.systemIntent(c, snapshot)
                : MeasureActivity.intent(c, snapshot, tool.equals(DevToolsActivity.TOOL_COLOR));
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startAssistantActivity(intent);
            } else {
                c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (Throwable e) {
            try {
                c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable e2) {
                Toast.makeText(c, String.valueOf(e2.getMessage()), Toast.LENGTH_LONG).show();
            }
        }
        // the session window goes once the inspector is up
        main.postDelayed(this::finishSession, 400);
    }

    private void finishSession() {
        try {
            finish();
        } catch (Throwable ignored) {
        }
        InspectorBubbleService.showAgain(getContext());
    }

    @Override
    public void onHide() {
        super.onHide();
        main.removeCallbacks(finish);
        // hidden before everything arrived (the user left): show what came, if anything
        if (!done && gotStructure && !structures.isEmpty()) open();
        else done = true;
        InspectorBubbleService.showAgain(getContext());
    }
}
