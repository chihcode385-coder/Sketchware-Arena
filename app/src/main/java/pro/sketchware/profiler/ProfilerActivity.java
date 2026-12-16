package pro.sketchware.profiler;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Profiler (like Android Studio's): the running debug app's CPU, memory, network and frames, live, plus CPU
 * recordings (which methods take the time), heap dumps (what fills the memory, leaked Activities) and threads.
 */
public class ProfilerActivity extends AppCompatActivity {

    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_PACKAGE = "package";
    private static final int MENU_LIVE = 1;
    private static final int MENU_SAVED = 2;
    private static final int MENU_OPEN_APP = 3;
    private static final int MENU_CLEAR = 4;
    private static final long INTERVAL = 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ProfilerSession session = new ProfilerSession();
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private final List<ProfilerChartView> charts = new ArrayList<>();
    private String scId;
    private String packageName;
    private File directory;
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private TextView status;
    private MaterialButton openApp;
    private MaterialButton record;
    private MaterialButton heap;
    private boolean attached;
    private boolean probe = true;
    private boolean paused;
    private boolean inFlight;
    private boolean destroyed;
    private int timeouts;
    private boolean recording;
    private long recordStart;
    private long heapJob;
    @Nullable
    private File heapFile;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!inFlight) {
                Runnable next = queue.poll();
                if (next != null) {
                    next.run();
                } else if (!paused && (attached || probe)) {
                    probe = false;
                    sample();
                }
            }
            if (recording) updateRecordButton();
            handler.postDelayed(this, INTERVAL);
        }
    };

    public static Intent intent(Context context, String scId, String packageName) {
        Intent intent = new Intent(context, ProfilerActivity.class);
        intent.putExtra(EXTRA_SC_ID, scId);
        intent.putExtra(EXTRA_PACKAGE, packageName);
        return intent;
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        packageName = getIntent().getStringExtra(EXTRA_PACKAGE);
        directory = AppProfiler.directory(this, packageName);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.profiler_title);
        toolbar.setSubtitle(packageName);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        setSupportActionBar(toolbar);

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(16), dp(4), dp(8), dp(4));
        status = new TextView(this);
        status.setTextSize(13);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        openApp = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        openApp.setText(R.string.profiler_open_app);
        openApp.setOnClickListener(v -> openApp());
        statusRow.addView(openApp);
        root.addView(statusRow);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), 0, dp(12), dp(16));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        HorizontalScrollView actionsScroll = new HorizontalScrollView(this);
        actionsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(0, dp(4), 0, dp(4));
        actionsScroll.addView(actions);
        record = action(actions, R.string.profiler_record_cpu, v -> toggleRecording());
        heap = action(actions, R.string.profiler_heap_dump, v -> heapDump());
        action(actions, R.string.profiler_threads, v -> threads());
        action(actions, R.string.profiler_gc, v -> gc());
        content.addView(actionsScroll);

        ProfilerChartView cpu = new ProfilerChartView(this)
                .setup(getString(R.string.profiler_cpu), "%", ProfilerChartView.Mode.LINE, 10)
                .add(getString(R.string.profiler_cpu_app), 0xFF42A5F5, s -> s.cpu)
                .markers(s -> {
                    for (String[] event : s.events) {
                        if (event[1].equals("resumed")) return event[0];
                    }
                    return null;
                });
        ProfilerChartView memory = new ProfilerChartView(this)
                .setup(getString(R.string.profiler_memory), "MB", ProfilerChartView.Mode.STACKED, 16)
                .add("Java", 0xFFEF5350, s -> s.java)
                .add("Native", 0xFF42A5F5, s -> s.nativeHeap)
                .add(getString(R.string.profiler_graphics), 0xFFAB47BC, s -> s.graphics)
                .add("Stack", 0xFF26A69A, s -> s.stack)
                .add(getString(R.string.profiler_code), 0xFFFFA726, s -> s.code)
                .add(getString(R.string.profiler_other), 0xFF90A4AE, s -> s.other)
                .markers(s -> s.gc ? "GC" : null);
        ProfilerChartView network = new ProfilerChartView(this)
                .setup(getString(R.string.profiler_network), "KB/s", ProfilerChartView.Mode.LINE, 1)
                .add(getString(R.string.profiler_received), 0xFF66BB6A, s -> s.rx)
                .add(getString(R.string.profiler_sent), 0xFFFFA726, s -> s.tx);
        ProfilerChartView frames = new ProfilerChartView(this)
                .setup(getString(R.string.profiler_frames), getString(R.string.profiler_fps), ProfilerChartView.Mode.BARS, 10)
                .add(getString(R.string.profiler_frames_drawn), 0xFF78909C, s -> s.frames)
                .add(getString(R.string.profiler_janky), 0xFFEF5350, s -> s.janky);
        for (ProfilerChartView chart : Arrays.asList(cpu, memory, network, frames)) {
            MaterialCardView card = new MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewOutlinedStyle);
            card.addView(chart);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(8);
            content.addView(card, params);
            chart.setSamples(session.samples);
            charts.add(chart);
        }
        TextView hint = new TextView(this);
        hint.setTextSize(12);
        hint.setPadding(dp(4), dp(12), dp(4), 0);
        hint.setText(R.string.profiler_hint);
        content.addView(hint);
        setContentView(root);

        showStatus(getString(R.string.profiler_connecting), false);
        handler.post(tick);
    }

    private MaterialButton action(LinearLayout parent, int text, View.OnClickListener listener) {
        MaterialButton button = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(text);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.rightMargin = dp(8);
        parent.addView(button, params);
        return button;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!attached) probe = true;
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_LIVE, Menu.NONE, R.string.profiler_live).setCheckable(true).setChecked(!paused);
        menu.add(Menu.NONE, MENU_SAVED, Menu.NONE, R.string.profiler_saved)
                .setIcon(R.drawable.ic_mtrl_history)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_OPEN_APP, Menu.NONE, R.string.profiler_open_app);
        menu.add(Menu.NONE, MENU_CLEAR, Menu.NONE, R.string.profiler_clear);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        switch (item.getItemId()) {
            case MENU_LIVE -> {
                item.setChecked(!item.isChecked());
                paused = !item.isChecked();
                if (!paused && !attached) probe = true;
                return true;
            }
            case MENU_SAVED -> {
                showSaved();
                return true;
            }
            case MENU_OPEN_APP -> {
                openApp();
                return true;
            }
            case MENU_CLEAR -> {
                session.clear();
                for (ProfilerChartView chart : charts) chart.invalidate();
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    private void openApp() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) {
            SketchwareUtil.toastError(getString(R.string.profiler_not_installed));
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
        handler.postDelayed(() -> {
            if (!attached) probe = true;
        }, 1500);
    }

    // ------------------------------------------------------------------ talking to the app

    private void showStatus(String text, boolean showOpenApp) {
        status.setText(text);
        openApp.setVisibility(showOpenApp ? View.VISIBLE : View.GONE);
    }

    private void sample() {
        inFlight = true;
        // a heap dump stops the app's threads: a background request may wait longer without an ANR
        boolean slow = heapJob != 0;
        AppProfiler.send(this, packageName, "sample", null, new File(directory, ".sample"), slow ? 20000 : 4000, !slow, (code, data) -> {
            inFlight = false;
            if (destroyed) return;
            switch (code) {
                case AppProfiler.RESULT_OK -> {
                    timeouts = 0;
                    attached = true;
                    try {
                        onSample(session.add(data));
                    } catch (Exception e) {
                        showStatus(getString(R.string.profiler_error, String.valueOf(e)), false);
                    }
                }
                case AppProfiler.RESULT_NOT_RUNNING -> detach(getString(R.string.profiler_not_running));
                case AppProfiler.RESULT_NO_AGENT -> detach(getString(
                        getPackageManager().getLaunchIntentForPackage(packageName) == null
                                ? R.string.profiler_not_installed : R.string.profiler_no_agent));
                case AppProfiler.RESULT_TIMEOUT -> {
                    // a heap dump stops the app for a while
                    if (heapJob == 0 && ++timeouts >= 5) detach(getString(R.string.profiler_not_answering));
                }
                default -> showStatus(getString(R.string.profiler_error, data), false);
            }
        });
    }

    private void detach(String message) {
        boolean was = attached;
        attached = false;
        timeouts = 0;
        showStatus(message, true);
        if (recording) {
            recording = false;
            updateRecordButton();
        }
        if (heapJob != 0) {
            heapJob = 0;
            if (heapFile != null) heapFile.delete();
            progress.setVisibility(View.INVISIBLE);
            heap.setEnabled(true);
        }
        if (was) toolbar.setSubtitle(packageName);
    }

    private void onSample(ProfilerSession.Sample sample) {
        for (ProfilerChartView chart : charts) chart.invalidate();
        if (!sample.activity.isEmpty()) toolbar.setSubtitle(sample.activity + (sample.foreground ? "" : " ⏸"));
        String text = getString(R.string.profiler_status, session.pid, sample.threads,
                String.format(Locale.US, "%.1f", sample.heapUsed), String.format(Locale.US, "%.0f", sample.heapMax));
        ProfilerSession.Job job = session.job;
        if (heapJob != 0 && job != null && job.id == heapJob) {
            switch (job.state) {
                case "done" -> {
                    heapJob = 0;
                    progress.setVisibility(View.INVISIBLE);
                    heap.setEnabled(true);
                    if (heapFile != null) open(ProfileResultActivity.KIND_HEAP, heapFile);
                }
                case "failed" -> {
                    heapJob = 0;
                    progress.setVisibility(View.INVISIBLE);
                    heap.setEnabled(true);
                    if (heapFile != null) heapFile.delete();
                    SketchwareUtil.toastError(getString(R.string.profiler_error, job.error));
                }
                default -> text = getString(R.string.profiler_heap_writing, Formatter.formatShortFileSize(this, job.bytes));
            }
        }
        showStatus(text, false);
        if (recording && !session.recording) record.setText(R.string.profiler_record_limit);
    }

    /** Runs a command after the request on its way (one at a time). */
    private void command(String command, @Nullable Bundle extras, File target, long timeout, boolean foreground,
                         AppProfiler.Callback callback) {
        Runnable run = () -> {
            inFlight = true;
            progress.setVisibility(View.VISIBLE);
            AppProfiler.send(this, packageName, command, extras, target, timeout, foreground, (code, data) -> {
                inFlight = false;
                if (destroyed) return;
                if (heapJob == 0) progress.setVisibility(View.INVISIBLE);
                callback.onResult(code, data);
            });
        };
        if (inFlight) queue.add(run);
        else run.run();
    }

    private boolean ensureAttached() {
        if (attached) return true;
        SketchwareUtil.toastError(getString(R.string.profiler_not_running));
        probe = true;
        return false;
    }

    private void showError(int code, @Nullable String data) {
        if (code == AppProfiler.RESULT_TIMEOUT) {
            SketchwareUtil.toastError(getString(R.string.profiler_not_answering));
        } else if (code == AppProfiler.RESULT_NOT_RUNNING || code == AppProfiler.RESULT_NO_AGENT) {
            detach(getString(code == AppProfiler.RESULT_NO_AGENT ? R.string.profiler_no_agent : R.string.profiler_not_running));
        } else {
            SketchwareUtil.toastError(getString(R.string.profiler_error, data));
        }
    }

    private String stamp() {
        return DateFormat.format("yyyyMMdd-HHmmss", System.currentTimeMillis()).toString();
    }

    private void open(String kind, File file) {
        startActivity(ProfileResultActivity.intent(this, kind, file, scId, packageName));
    }

    // ------------------------------------------------------------------ actions

    private void toggleRecording() {
        if (!ensureAttached()) return;
        if (!recording) {
            String[] modes = {getString(R.string.profiler_mode_main), getString(R.string.profiler_mode_all)};
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.profiler_record_cpu)
                    .setItems(modes, (d, which) -> {
                        Bundle extras = new Bundle();
                        extras.putInt("interval", which == 0 ? 5 : 20);
                        extras.putBoolean("all", which == 1);
                        command("cpu_start", extras, new File(directory, ".request"), 8000, true, (code, data) -> {
                            if (code != AppProfiler.RESULT_OK) {
                                showError(code, data);
                                return;
                            }
                            recording = true;
                            recordStart = SystemClock.elapsedRealtime();
                            updateRecordButton();
                            SketchwareUtil.toast(getString(R.string.profiler_recording_hint));
                        });
                    })
                    .show();
        } else {
            File out = new File(directory, "cpu-" + stamp() + ".json");
            command("cpu_stop", null, out, 60000, false, (code, data) -> {
                recording = false;
                updateRecordButton();
                if (code == AppProfiler.RESULT_OK && out.length() > 0) {
                    open(ProfileResultActivity.KIND_CPU, out);
                } else {
                    out.delete();
                    showError(code, data);
                }
            });
        }
    }

    private void updateRecordButton() {
        if (!recording) {
            record.setText(R.string.profiler_record_cpu);
            return;
        }
        if (attached && !session.recording && session.last() != null && SystemClock.elapsedRealtime() - recordStart > 3000) {
            record.setText(R.string.profiler_record_limit);
            return;
        }
        long seconds = (SystemClock.elapsedRealtime() - recordStart) / 1000;
        record.setText(getString(R.string.profiler_record_stop, String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)));
    }

    private void heapDump() {
        if (!ensureAttached() || heapJob != 0) return;
        File out = new File(directory, "heap-" + stamp() + ".hprof");
        long job = System.currentTimeMillis();
        Bundle extras = new Bundle();
        extras.putLong("job", job);
        heap.setEnabled(false);
        command("heap_dump", extras, out, 15000, true, (code, data) -> {
            if (code != AppProfiler.RESULT_OK) {
                heap.setEnabled(true);
                out.delete();
                showError(code, data);
                return;
            }
            heapJob = job;
            heapFile = out;
            progress.setVisibility(View.VISIBLE);
            showStatus(getString(R.string.profiler_heap_writing, "0 B"), false);
        });
    }

    private void threads() {
        if (!ensureAttached()) return;
        File out = new File(directory, "threads-" + stamp() + ".json");
        command("threads", null, out, 15000, true, (code, data) -> {
            if (code == AppProfiler.RESULT_OK && out.length() > 0) {
                open(ProfileResultActivity.KIND_THREADS, out);
            } else {
                out.delete();
                showError(code, data);
            }
        });
    }

    private void gc() {
        if (!ensureAttached()) return;
        command("gc", null, new File(directory, ".request"), 15000, true, (code, data) -> {
            if (code == AppProfiler.RESULT_OK) SketchwareUtil.toast(getString(R.string.profiler_gc_done));
            else showError(code, data);
        });
    }

    // ------------------------------------------------------------------ saved recordings

    private void showSaved() {
        File[] files = directory.listFiles(file -> file.isFile() && !file.getName().startsWith(".") && file.length() > 0);
        if (files == null || files.length == 0) {
            SketchwareUtil.toast(getString(R.string.profiler_saved_none));
            return;
        }
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String[] labels = new String[files.length];
        for (int i = 0; i < files.length; i++) {
            File file = files[i];
            String kind = ProfileResultActivity.kindOf(file);
            int type = switch (kind) {
                case ProfileResultActivity.KIND_CPU -> R.string.profiler_saved_cpu;
                case ProfileResultActivity.KIND_HEAP -> R.string.profiler_saved_heap;
                default -> R.string.profiler_saved_threads;
            };
            labels[i] = getString(type) + " • " + DateFormat.format("yyyy-MM-dd HH:mm:ss", file.lastModified())
                    + " • " + Formatter.formatShortFileSize(this, file.length());
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.profiler_saved)
                .setItems(labels, (d, which) -> open(ProfileResultActivity.kindOf(files[which]), files[which]))
                .setNeutralButton(R.string.profiler_delete_all, (d, w) -> new MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.profiler_delete_all_confirm)
                        .setPositiveButton(R.string.profiler_delete, (d2, w2) -> {
                            for (File file : files) file.delete();
                        })
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show())
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }
}
