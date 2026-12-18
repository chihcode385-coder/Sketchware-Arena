package pro.sketchware.apk.module;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.devices.DeviceUi;
import pro.sketchware.utility.SketchwareUtil;

/**
 * The screen of a running APK → Module / ZIP job: the steps, the overall progress with elapsed / remaining time, the
 * part and class being decompiled, live counters (classes, failed methods, warnings, memory) and a log. When the job
 * ends it keeps everything on screen and shows the result (or the error) above it.
 */
final class ApkJobPanel {

    static final int STEP_INSPECT = 0;
    static final int STEP_RESOURCES = 1;
    static final int STEP_SOURCES = 2;
    static final int STEP_FIX = 3;
    /** Java → Kotlin (only shown for Kotlin output) */
    static final int STEP_KOTLIN = 4;
    static final int STEP_FINAL = 5;
    private static final int STEPS = 6;

    private static final int LOG_LIMIT = 60_000;

    private final Context context;
    final LinearLayout view;
    private final ScrollView scroll;

    private final MaterialCardView resultCard;
    private final TextView resultTitle;
    private final TextView resultText;

    private final TextView title;
    private final TextView stage;
    private final TextView part;
    private final LinearProgressIndicator bar;
    private final TextView percent;
    private final TextView time;
    private final TextView current;
    private final TextView[] stepIcons = new TextView[STEPS];
    private final TextView[] stepTexts = new TextView[STEPS];
    private final View[] stepRows = new View[STEPS];

    private final TextView statClasses;
    private final TextView statErrors;
    private final TextView statWarnings;
    private final TextView statMemory;
    private final TextView statEngine;
    private final TextView statApk;

    private final TextView log;
    private final ScrollView logScroll;

    final LinearLayout buttons;

    private long startedAt;
    /** the time of the event being shown (a replayed event keeps its own), 0 = now */
    private long eventTime;
    private long sourcesStartedAt;
    private int sourcesStartDone;
    /** the Kotlin step's own speed (for its remaining time) */
    private long kotlinStartedAt;
    private int kotlinDone;
    private int kotlinTotal;
    private int done;
    private int total;
    private int currentStep = -1;
    private boolean running;
    private int colorError;
    private int colorOk;

    ApkJobPanel(Context c) {
        context = c;
        colorError = resolve(c, androidx.appcompat.R.attr.colorError, 0xFFB3261E);
        colorOk = resolve(c, androidx.appcompat.R.attr.colorPrimary, 0xFF2E7D32);

        view = new LinearLayout(c);
        view.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(c);
        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(DeviceUi.dp(c, 12), DeviceUi.dp(c, 4), DeviceUi.dp(c, 12), DeviceUi.dp(c, 16));
        scroll.addView(content);
        view.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        /* result (hidden while running) */
        LinearLayout rbox = DeviceUi.box(c);
        resultTitle = DeviceUi.text(c, "", 17, true);
        rbox.addView(resultTitle);
        resultText = DeviceUi.text(c, "", 14, false);
        resultText.setTextIsSelectable(true);
        rbox.addView(resultText);
        resultCard = DeviceUi.card(c, rbox);
        resultCard.setVisibility(View.GONE);
        content.addView(resultCard);

        /* progress */
        LinearLayout pbox = DeviceUi.box(c);
        title = DeviceUi.text(c, "", 16, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        pbox.addView(title);
        stage = DeviceUi.text(c, c.getString(R.string.apkmod_stage_inspect), 14, false);
        pbox.addView(stage);
        part = DeviceUi.secondary(c, "");
        part.setVisibility(View.GONE);
        pbox.addView(part);
        bar = new LinearProgressIndicator(c);
        bar.setIndeterminate(true);
        bar.setMax(1000);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = DeviceUi.dp(c, 10);
        bp.bottomMargin = DeviceUi.dp(c, 4);
        pbox.addView(bar, bp);
        LinearLayout line = new LinearLayout(c);
        percent = DeviceUi.text(c, "", 13, true);
        line.addView(percent, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        time = DeviceUi.secondary(c, "");
        time.setGravity(Gravity.END);
        line.addView(time, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        pbox.addView(line);
        current = DeviceUi.secondary(c, "");
        current.setTypeface(Typeface.MONOSPACE);
        current.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        current.setSingleLine(true);
        current.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        current.setVisibility(View.GONE);
        pbox.addView(current);
        pbox.addView(DeviceUi.secondary(c, c.getString(R.string.apkmod_keep_open)));
        content.addView(DeviceUi.card(c, pbox));

        /* steps */
        content.addView(DeviceUi.header(c, c.getString(R.string.apkmod_steps)));
        LinearLayout sbox = DeviceUi.box(c);
        int[] labels = {R.string.apkmod_step_inspect, R.string.apkmod_step_resources, R.string.apkmod_step_sources,
                R.string.apkmod_step_fix, R.string.apkmod_step_kotlin, R.string.apkmod_step_module};
        for (int i = 0; i < STEPS; i++) {
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, DeviceUi.dp(c, 3), 0, DeviceUi.dp(c, 3));
            TextView icon = DeviceUi.text(c, "○", 15, true);
            icon.setGravity(Gravity.CENTER);
            row.addView(icon, new LinearLayout.LayoutParams(DeviceUi.dp(c, 28), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView text = DeviceUi.text(c, c.getString(labels[i]), 14, false);
            text.setAlpha(0.6f);
            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            stepIcons[i] = icon;
            stepTexts[i] = text;
            stepRows[i] = row;
            if (i == STEP_KOTLIN) row.setVisibility(View.GONE);
            sbox.addView(row);
        }
        content.addView(DeviceUi.card(c, sbox));

        /* counters */
        content.addView(DeviceUi.header(c, c.getString(R.string.apkmod_stats)));
        LinearLayout tbox = DeviceUi.box(c);
        statClasses = stat(tbox, R.string.apkmod_stat_classes);
        statErrors = stat(tbox, R.string.apkmod_stat_errors);
        statWarnings = stat(tbox, R.string.apkmod_stat_warnings);
        statMemory = stat(tbox, R.string.apkmod_stat_memory);
        statEngine = stat(tbox, R.string.apkmod_stat_engine);
        statApk = stat(tbox, R.string.apkmod_stat_apk);
        content.addView(DeviceUi.card(c, tbox));

        /* log */
        content.addView(DeviceUi.header(c, c.getString(R.string.apkmod_log)));
        log = new TextView(c);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        log.setTextIsSelectable(true);
        log.setPadding(DeviceUi.dp(c, 10), DeviceUi.dp(c, 8), DeviceUi.dp(c, 10), DeviceUi.dp(c, 8));
        HorizontalScrollView logH = new HorizontalScrollView(c);
        logH.addView(log);
        logScroll = new ScrollView(c);
        logScroll.addView(logH);
        /* the log scrolls by itself inside the page */
        logScroll.setOnTouchListener((v, e) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            return false;
        });
        MaterialCardView logCard = DeviceUi.card(c, logScroll);
        logCard.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeviceUi.dp(c, 260)));
        content.addView(logCard);

        buttons = DeviceUi.buttons(c);
        buttons.setPadding(DeviceUi.dp(c, 8), DeviceUi.dp(c, 4), DeviceUi.dp(c, 8), DeviceUi.dp(c, 8));
        view.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView stat(LinearLayout box, int label) {
        LinearLayout row = DeviceUi.pair(context, context.getString(label), "–");
        box.addView(row);
        return (TextView) row.getChildAt(1);
    }

    private static int resolve(Context c, int attr, int fallback) {
        TypedValue v = new TypedValue();
        return c.getTheme().resolveAttribute(attr, v, true) ? v.data : fallback;
    }

    // ------------------------------------------------------------------ state

    /** A new job: everything back to the start. */
    void reset(String label) {
        running = true;
        startedAt = now();
        sourcesStartedAt = 0;
        kotlinStartedAt = 0;
        kotlinDone = kotlinTotal = 0;
        done = total = 0;
        currentStep = -1;
        resultCard.setVisibility(View.GONE);
        title.setText(label);
        stage.setText(R.string.apkmod_stage_inspect);
        part.setVisibility(View.GONE);
        current.setVisibility(View.GONE);
        indeterminate(true);
        percent.setText("");
        time.setText("");
        for (int i = 0; i < STEPS; i++) {
            stepIcons[i].setText("○");
            stepIcons[i].setTextColor(stepTexts[i].getCurrentTextColor());
            stepTexts[i].setAlpha(0.6f);
            stepTexts[i].setTypeface(null, Typeface.NORMAL);
        }
        statClasses.setText("–");
        statErrors.setText("0");
        statWarnings.setText("0");
        statMemory.setText("–");
        statEngine.setText("–");
        statApk.setText("–");
        log.setText("");
        buttons.removeAllViews();
        scroll.scrollTo(0, 0);
    }

    private long now() {
        return eventTime > 0 ? eventTime : android.os.SystemClock.elapsedRealtime();
    }

    void setEventTime(long at) {
        eventTime = at;
    }

    /** The job started earlier (in the service): elapsed time and log stamps from then. */
    void setStartedAt(long at) {
        startedAt = at;
    }

    boolean isRunning() {
        return running;
    }

    void setFinalStep(boolean module) {
        stepTexts[STEP_FINAL].setText(module ? R.string.apkmod_step_module : R.string.apkmod_step_zip);
    }

    /** Shows the Java → Kotlin step (Kotlin output). */
    void setKotlinStep(boolean shown) {
        stepRows[STEP_KOTLIN].setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    /** Progress of the Java → Kotlin step: first what the project declares ("scan"), then the files ("convert"). */
    void kotlin(String phase, int doneFiles, int totalFiles, int converted, int keptJava) {
        if (totalFiles <= 0) return;
        boolean scan = "scan".equals(phase);
        if (!scan && kotlinStartedAt == 0) kotlinStartedAt = now();
        if (!scan) {
            kotlinDone = doneFiles;
            kotlinTotal = totalFiles;
        }
        indeterminate(false);
        /* the scan is quick: the first 15% of the bar */
        int permille = scan ? (int) (doneFiles * 150L / totalFiles) : 150 + (int) (doneFiles * 850L / totalFiles);
        bar.setProgressCompat(permille, true);
        percent.setText(String.format(Locale.US, "%d%%", permille / 10));
        stage.setText(scan ? context.getString(R.string.apkmod_stage_kotlin_scan, doneFiles, totalFiles)
                : context.getString(R.string.apkmod_stage_kotlin_n, doneFiles, totalFiles, converted, keptJava));
        tick();
    }

    void step(int step) {
        for (int i = 0; i < STEPS; i++) {
            if (i < step) {
                stepIcons[i].setText("✓");
                stepIcons[i].setTextColor(colorOk);
                stepTexts[i].setAlpha(1f);
                stepTexts[i].setTypeface(null, Typeface.NORMAL);
            } else if (i == step) {
                stepIcons[i].setText("●");
                stepIcons[i].setTextColor(colorOk);
                stepTexts[i].setAlpha(1f);
                stepTexts[i].setTypeface(null, Typeface.BOLD);
            }
        }
        if (step != currentStep) {
            currentStep = step;
            if (step != STEP_SOURCES) {
                part.setVisibility(View.GONE);
                current.setVisibility(View.GONE);
                indeterminate(true);
            }
            if (step == STEP_KOTLIN) stepRows[STEP_KOTLIN].setVisibility(View.VISIBLE);
        }
    }

    void stage(int text) {
        stage.setText(text);
        log(context.getString(text));
    }

    void info(int threads, int chunk, long maxHeap, long apkSize, int dex, int nativeLibs, String engine) {
        if (engine != null && !engine.isEmpty()) log(context.getString(R.string.apkmod_engine_used, engine));
        statEngine.setText(context.getString(R.string.apkmod_engine_value, threads, chunk, maxHeap >> 20));
        statApk.setText(context.getString(R.string.apkmod_apk_value, ApkToModuleActivity.ApkSizes.format(apkSize), dex, nativeLibs));
        log("heap " + (maxHeap >> 20) + " MB, " + threads + (threads == 1 ? " thread" : " threads")
                + ", " + chunk + " classes per part");
    }

    void part(int index, int count, int classes) {
        part.setVisibility(View.VISIBLE);
        part.setText(context.getString(R.string.apkmod_part, index, count, classes));
        log(context.getString(R.string.apkmod_part, index, count, classes));
    }

    void progress(int done, int total, int errors, int warnings) {
        if (sourcesStartedAt == 0) {
            sourcesStartedAt = now();
            sourcesStartDone = done;
        }
        this.done = done;
        this.total = total;
        statClasses.setText(context.getString(R.string.apkmod_classes_n, done, total));
        statErrors.setText(String.valueOf(errors));
        statErrors.setTextColor(errors > 0 ? colorError : statWarnings.getTextColors().getDefaultColor());
        statWarnings.setText(String.valueOf(warnings));
        if (total > 0) {
            indeterminate(false);
            int permille = (int) (done * 1000L / total);
            bar.setProgressCompat(permille, true);
            percent.setText(String.format(Locale.US, "%d%%", permille / 10));
            stage.setText(context.getString(R.string.apkmod_stage_sources_n, done, total));
        }
        tick();
    }

    void current(String className) {
        current.setVisibility(View.VISIBLE);
        current.setText(className);
    }

    void memory(long used, long max) {
        if (max <= 0) return;
        statMemory.setText(String.format(Locale.US, "%d / %d MB (%d%%)", used >> 20, max >> 20, used * 100 / max));
    }

    /** Elapsed time, and the remaining time while the code is decompiled (from the speed so far). */
    void tick() {
        if (!running) return;
        long now = now();
        String text = context.getString(R.string.apkmod_elapsed, duration(now - startedAt));
        int doneHere = done - sourcesStartDone;
        long spent = now - sourcesStartedAt;
        if (currentStep == STEP_SOURCES && sourcesStartedAt > 0 && doneHere >= 30 && spent > 8000 && total > done) {
            long left = spent * (total - done) / doneHere;
            text += " · " + context.getString(R.string.apkmod_remaining, duration(left));
        }
        long kotlinSpent = now - kotlinStartedAt;
        if (currentStep == STEP_KOTLIN && kotlinStartedAt > 0 && kotlinDone >= 30 && kotlinSpent > 5000 && kotlinTotal > kotlinDone) {
            long left = kotlinSpent * (kotlinTotal - kotlinDone) / kotlinDone;
            text += " · " + context.getString(R.string.apkmod_remaining, duration(left));
        }
        time.setText(text);
    }

    private void indeterminate(boolean on) {
        if (bar.isIndeterminate() == on) return;
        /* switching modes on a visible indicator is ignored by Material: hide it for the switch */
        bar.setVisibility(View.INVISIBLE);
        bar.setIndeterminate(on);
        bar.setVisibility(View.VISIBLE);
        if (on) percent.setText("");
    }

    static String duration(long millis) {
        long s = Math.max(0, millis / 1000);
        if (s >= 3600) return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    void log(String line) {
        String stamp = duration(now() - startedAt);
        boolean atBottom = !logScroll.canScrollVertically(1);
        log.append("[" + stamp + "] " + line + "\n");
        CharSequence text = log.getText();
        if (text.length() > LOG_LIMIT) {
            CharSequence tail = text.subSequence(text.length() - LOG_LIMIT * 2 / 3, text.length());
            log.setText("…\n" + tail);
        }
        if (atBottom) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    String logText() {
        return log.getText().toString();
    }

    void copyLog() {
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("log", logText()));
            SketchwareUtil.toast(context.getString(R.string.apkmod_log_copied));
        }
    }

    // ------------------------------------------------------------------ the end

    /** Done: every step ticked, the summary on top. */
    void success(String summary) {
        running = false;
        step(STEPS);
        indeterminate(false);
        bar.setProgressCompat(1000, true);
        percent.setText("100%");
        current.setVisibility(View.GONE);
        stage.setText(R.string.apkmod_done);
        time.setText(context.getString(R.string.apkmod_elapsed, duration(now() - startedAt)));
        showResult("✓ " + context.getString(R.string.apkmod_done), summary, colorOk);
        log(context.getString(R.string.apkmod_done));
    }

    /** Failed or cancelled: the step it stopped at is crossed out, the reason on top. */
    void failure(String heading, String message, @Nullable String trace) {
        running = false;
        if (currentStep >= 0 && currentStep < STEPS) {
            stepIcons[currentStep].setText("✗");
            stepIcons[currentStep].setTextColor(colorError);
        }
        indeterminate(false);
        current.setVisibility(View.GONE);
        stage.setText(heading);
        time.setText(context.getString(R.string.apkmod_elapsed, duration(now() - startedAt)));
        showResult("✗ " + heading, message, colorError);
        log("✗ " + message);
        if (trace != null) {
            String[] lines = trace.split("\n");
            for (int i = 0; i < Math.min(lines.length, 40); i++) log("  " + lines[i].trim());
        }
    }

    private void showResult(String heading, String text, int color) {
        resultTitle.setText(heading);
        resultTitle.setTextColor(color);
        resultText.setText(text);
        resultCard.setVisibility(View.VISIBLE);
        scroll.post(() -> scroll.smoothScrollTo(0, 0));
    }

    MaterialButton addButton(int text, boolean primary, View.OnClickListener click) {
        MaterialButton b = primary ? new MaterialButton(context) : DeviceUi.textButton(context, text, click);
        if (primary) {
            b.setText(text);
            b.setOnClickListener(click);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(DeviceUi.dp(context, 4));
        buttons.addView(b, lp);
        return b;
    }
}
