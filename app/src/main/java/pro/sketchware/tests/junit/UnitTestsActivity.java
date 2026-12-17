package pro.sketchware.tests.junit;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import a.a.a.lC;
import mod.hey.studios.code.SrcCodeEditor;
import pro.sketchware.R;
import pro.sketchware.activities.debug.RemoteDebugActivity;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDebugSettings;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.tests.RecordedTests;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Run options → Tests: the project's JUnit tests (files/test/java), run on this phone in a separate process,
 * with a result per test (passed / failed with the stack trace and what the test printed); and its instrumented
 * Espresso tests (files/androidTest/java), run on a device over ADB / Wireless debugging with am instrument.
 */
public class UnitTestsActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_NAME = "name";

    private static final int MENU_RUN_ALL = 1;
    private static final int MENU_NEW = 2;
    private static final int MENU_FROM_RECORDING = 3;
    private static final int MENU_DEVICE = 4;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    /** "class#method" → result */
    private final Map<String, Bundle> results = new LinkedHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private String scId;
    private String projectName;
    private String packageName = "com.my.project";
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private TextView status;
    private MaterialButton stop;
    private LinearLayout content;
    private List<UnitTests.TestClass> classes = new ArrayList<>();
    private boolean busy;
    private volatile boolean canceled;
    private String running;
    private int pid;
    private ServiceConnection connection;
    private String summary;
    private UnitTests.Kind kind = UnitTests.Kind.UNIT;
    private MaterialButtonToggleGroup kinds;
    /** an instrumented run is on the device (stop = cancel the ADB operation) */
    private boolean remoteRunning;
    private final Map<String, Long> startedAt = new HashMap<>();
    private long runStartedAt;

    public static Intent intent(Context context, String scId, @Nullable String projectName) {
        return new Intent(context, UnitTestsActivity.class).putExtra(EXTRA_SC_ID, scId).putExtra(EXTRA_NAME, projectName);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        projectName = getIntent().getStringExtra(EXTRA_NAME);
        if (scId == null) {
            finish();
            return;
        }
        try {
            HashMap<String, Object> meta = lC.b(scId);
            Object pkg = meta == null ? null : meta.get("my_sc_pkg_name");
            if (pkg != null) packageName = pkg.toString();
        } catch (Throwable ignored) {
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.junit_title);
        toolbar.setSubtitle(projectName != null ? projectName : packageName);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> finish());
        Menu menu = toolbar.getMenu();
        menu.add(Menu.NONE, MENU_RUN_ALL, Menu.NONE, R.string.junit_run_all)
                .setIcon(R.drawable.ic_mtrl_circle_play).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, MENU_NEW, Menu.NONE, R.string.junit_new)
                .setIcon(R.drawable.ic_mtrl_add).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, MENU_FROM_RECORDING, Menu.NONE, R.string.junit_from_recording);
        menu.add(Menu.NONE, MENU_DEVICE, Menu.NONE, R.string.junit_device);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == MENU_RUN_ALL) run(null);
            else if (item.getItemId() == MENU_NEW) newTestDialog();
            else if (item.getItemId() == MENU_FROM_RECORDING) fromRecording();
            else if (item.getItemId() == MENU_DEVICE) openDeviceSetup();
            else return false;
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        kinds = new MaterialButtonToggleGroup(this);
        kinds.setSingleSelection(true);
        kinds.setSelectionRequired(true);
        MaterialButton unitButton = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        unitButton.setId(View.generateViewId());
        unitButton.setText(R.string.junit_kind_unit);
        MaterialButton espressoButton = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        espressoButton.setId(View.generateViewId());
        espressoButton.setText(R.string.junit_kind_instrumented);
        kinds.addView(unitButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        kinds.addView(espressoButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        kinds.check(unitButton.getId());
        kinds.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            UnitTests.Kind k = checkedId == espressoButton.getId() ? UnitTests.Kind.INSTRUMENTED : UnitTests.Kind.UNIT;
            if (k == kind) return;
            if (busy) {
                group.check(kind == UnitTests.Kind.UNIT ? unitButton.getId() : espressoButton.getId());
                return;
            }
            kind = k;
            results.clear();
            summary = null;
            status.setText(kind == UnitTests.Kind.UNIT ? R.string.junit_intro_short : R.string.junit_intro_instrumented);
            reload();
        });
        LinearLayout.LayoutParams kindsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kindsLp.setMargins(dp(12), 0, dp(12), 0);
        root.addView(kinds, kindsLp);
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(16), 0, dp(8), 0);
        status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stop = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        stop.setText(R.string.junit_stop);
        stop.setVisibility(View.GONE);
        stop.setOnClickListener(v -> stopRun());
        statusRow.addView(stop);
        root.addView(statusRow);
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        status.setText(R.string.junit_intro_short);
    }

    @Override
    public void onResume() {
        super.onResume();
        reload();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        canceled = true;
        if (remoteRunning) RemoteDebugManager.get(this).cancelOperation();
        disconnect();
        executor.shutdown();
    }

    private File sourceDir() {
        return UnitTests.sourceDir(SketchwarePaths.getRoot(), scId, kind);
    }

    private void reload() {
        executor.execute(() -> {
            List<UnitTests.TestClass> found = UnitTests.testClasses(sourceDir());
            List<File> all = UnitTests.sourceFiles(sourceDir());
            runOnUiThread(() -> {
                if (isFinishing()) return;
                classes = found;
                render(all.size());
            });
        });
    }

    // ------------------------------------------------------------------ rendering

    private void render(int sourceFiles) {
        content.removeAllViews();
        if (summary != null) {
            LinearLayout box = cardBox();
            box.addView(text(summary, 15, true));
            content.addView(card(box));
        }
        if (classes.isEmpty()) {
            LinearLayout box = cardBox();
            boolean unit = kind == UnitTests.Kind.UNIT;
            box.addView(text(getString(unit ? R.string.junit_empty_title : R.string.junit_empty_title_instrumented), 17, true));
            box.addView(text(getString(unit ? R.string.junit_empty : R.string.junit_empty_instrumented), 14, false));
            if (sourceFiles > 0) box.addView(text(getString(R.string.junit_no_test_methods, sourceFiles), 13, false));
            MaterialButton create = new MaterialButton(this);
            create.setText(R.string.junit_new);
            create.setOnClickListener(v -> newTestDialog());
            box.addView(create);
            if (!unit && RecordedTests.count(scId) > 0) {
                MaterialButton convert = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
                convert.setText(R.string.junit_from_recording);
                convert.setOnClickListener(v -> fromRecording());
                box.addView(convert);
            }
            content.addView(card(box));
            return;
        }
        content.addView(header(getString(kind == UnitTests.Kind.UNIT ? R.string.junit_junit_header : R.string.junit_espresso_header)));
        for (UnitTests.TestClass c : classes) {
            LinearLayout box = cardBox();
            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = text(c.simpleName(), 16, true);
            title.setOnClickListener(v -> openEditor(c.file));
            titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            MaterialButton runClass = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
            runClass.setText(R.string.junit_run);
            runClass.setOnClickListener(v -> run(Collections.singletonList(c.className)));
            titleRow.addView(runClass);
            MaterialButton more = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
            more.setText("⋮");
            more.setOnClickListener(v -> classActions(c));
            titleRow.addView(more);
            box.addView(titleRow);
            TextView pkg = text(c.className, 12, false);
            pkg.setOnClickListener(v -> openEditor(c.file));
            box.addView(pkg);
            List<String> shown = new ArrayList<>(c.methods);
            /* results the source scan didn't see (class setup failures, inherited / parameterized tests) */
            for (String key : results.keySet()) {
                if (key.startsWith(c.className + "#")) {
                    String m = key.substring(c.className.length() + 1);
                    if (!shown.contains(m)) shown.add(m);
                }
            }
            for (String method : shown) box.addView(methodRow(c.className, method));
            content.addView(card(box));
        }
        TextView hint = text(getString(kind == UnitTests.Kind.UNIT ? R.string.junit_hint : R.string.junit_hint_instrumented), 12, false);
        content.addView(hint);
    }

    private View methodRow(String className, String method) {
        String key = className + "#" + method;
        Bundle r = results.get(key);
        String icon;
        int color;
        String extra = "";
        if (key.equals(running)) {
            icon = "⏳";
            color = 0xFF1E88E5;
        } else if (r == null) {
            icon = "○";
            color = 0xFF9E9E9E;
        } else {
            String s = r.getString(UnitTestService.KEY_STATUS, "");
            switch (s) {
                case "passed" -> {
                    icon = "✔";
                    color = 0xFF43A047;
                }
                case "failed" -> {
                    icon = "✘";
                    color = 0xFFE53935;
                }
                case "skipped" -> {
                    icon = "⤼";
                    color = 0xFFFB8C00;
                }
                default -> {
                    icon = "–";
                    color = 0xFF9E9E9E;
                }
            }
            long ms = r.getLong(UnitTestService.KEY_MILLIS, 0);
            if (ms > 0) extra = "  " + ms + " ms";
        }
        TextView t = text(icon + "  " + method + extra, 14, false);
        t.setTextColor(color);
        t.setPadding(dp(8), dp(6), dp(4), dp(6));
        TypedValue ripple = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) t.setBackgroundResource(ripple.resourceId);
        t.setOnClickListener(v -> {
            if (r != null) showResult(method, r);
        });
        return t;
    }

    private void showResult(String method, Bundle r) {
        StringBuilder sb = new StringBuilder();
        String message = r.getString(UnitTestService.KEY_MESSAGE);
        String trace = r.getString(UnitTestService.KEY_TRACE);
        String output = r.getString(UnitTestService.KEY_OUTPUT);
        sb.append(getString(R.string.junit_status, r.getString(UnitTestService.KEY_STATUS, "?"))).append('\n');
        if (message != null && !message.isEmpty()) sb.append('\n').append(message).append('\n');
        if (trace != null && !trace.isEmpty()) sb.append('\n').append(shortTrace(trace)).append('\n');
        if (output != null && !output.trim().isEmpty()) {
            sb.append("\n").append(getString(R.string.junit_output)).append("\n").append(output);
        }
        TextView t = new TextView(this);
        t.setText(sb.toString().trim());
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextIsSelectable(true);
        t.setPadding(dp(20), dp(8), dp(20), dp(8));
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.addView(t);
        ScrollView v = new ScrollView(this);
        v.addView(h);
        new MaterialAlertDialogBuilder(this)
                .setTitle(method)
                .setView(v)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** The stack trace without JUnit's / reflection's frames. */
    static String shortTrace(String trace) {
        StringBuilder sb = new StringBuilder();
        int skipped = 0;
        for (String line : trace.split("\n")) {
            String l = line.trim();
            if (l.startsWith("at org.junit.") || l.startsWith("at junit.") || l.startsWith("at java.lang.reflect.")
                    || l.startsWith("at jdk.internal.") || l.startsWith("at sun.reflect.") || l.startsWith("at android.os.")
                    || l.startsWith("at pro.sketchware.tests.") || l.startsWith("at java.lang.Thread.run")
                    || l.startsWith("at org.hamcrest.") || l.startsWith("at dalvik.system.")) {
                skipped++;
                continue;
            }
            sb.append(line).append('\n');
        }
        if (skipped > 0) sb.append("  … ").append(skipped).append(" JUnit frames\n");
        return sb.toString().trim();
    }

    private void classActions(UnitTests.TestClass c) {
        String[] items = {getString(R.string.junit_edit), getString(R.string.junit_run), getString(R.string.junit_delete)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(c.simpleName())
                .setItems(items, (d, which) -> {
                    if (which == 0) openEditor(c.file);
                    else if (which == 1) run(Collections.singletonList(c.className));
                    else new MaterialAlertDialogBuilder(this)
                                .setTitle(R.string.junit_delete)
                                .setMessage(getString(R.string.junit_delete_confirm, c.file.getName()))
                                .setPositiveButton(R.string.junit_delete, (d2, w) -> {
                                    //noinspection ResultOfMethodCallIgnored
                                    c.file.delete();
                                    reload();
                                })
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                })
                .show();
    }

    private void openEditor(File file) {
        Intent intent = new Intent(this, SrcCodeEditor.class);
        intent.putExtra("title", file.getName());
        intent.putExtra("content", file.getAbsolutePath());
        startActivity(intent);
    }

    private void newTestDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        boolean unit = kind == UnitTests.Kind.UNIT;
        TextInputEditText name = input(form, getString(R.string.junit_class_name),
                classes.isEmpty() ? (unit ? "ExampleUnitTest" : "ExampleInstrumentedTest") : "");
        TextInputEditText pkg = input(form, getString(R.string.junit_package), packageName);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.junit_new)
                .setView(form)
                .setPositiveButton(R.string.junit_create, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = name.getText() == null ? "" : name.getText().toString().trim();
            String p = pkg.getText() == null ? "" : pkg.getText().toString().trim();
            if (!n.matches("[A-Za-z_$][A-Za-z0-9_$]*")) {
                name.setError(getString(R.string.junit_invalid_name));
                return;
            }
            if (!p.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")) {
                pkg.setError(getString(R.string.junit_invalid_name));
                return;
            }
            try {
                File file = UnitTests.create(SketchwarePaths.getRoot(), scId, kind, p, n,
                        unit ? UnitTests.TEMPLATE_UNIT : UnitTests.TEMPLATE_INSTRUMENTED);
                dialog.dismiss();
                openEditor(file);
            } catch (Exception e) {
                name.setError(e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------ running

    private void setBusy(boolean b) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.INVISIBLE);
        stop.setVisibility(b ? View.VISIBLE : View.GONE);
    }

    private void run(@Nullable List<String> only) {
        if (busy) return;
        if (classes.isEmpty()) {
            newTestDialog();
            return;
        }
        if (kind == UnitTests.Kind.INSTRUMENTED) {
            runInstrumented(only);
            return;
        }
        setBusy(true);
        canceled = false;
        summary = null;
        if (only == null) {
            results.clear();
        } else {
            for (String c : only) results.keySet().removeIf(k -> k.startsWith(c + "#"));
        }
        render(classes.size());
        status.setText(R.string.junit_building);
        executor.execute(() -> {
            UnitTestBuilder.Prepared prepared = null;
            Throwable error = null;
            try {
                prepared = UnitTestBuilder.prepare(this, scId, only, (message, step) -> {
                    if (canceled) throw new java.util.concurrent.CancellationException();
                    runOnUiThread(() -> status.setText(message));
                });
            } catch (Throwable t) {
                error = t;
            }
            UnitTestBuilder.Prepared p = prepared;
            Throwable e = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (canceled) {
                    setBusy(false);
                    status.setText(R.string.junit_stopped);
                    return;
                }
                if (e != null) {
                    setBusy(false);
                    status.setText(e instanceof UnitTestBuilder.CompileError ? getString(R.string.junit_compile_failed)
                            : getString(R.string.junit_build_failed));
                    showText(e instanceof UnitTestBuilder.CompileError ? getString(R.string.junit_compile_failed)
                            : getString(R.string.junit_build_failed), describe(e));
                    return;
                }
                startTests(p);
            });
        });
    }

    private static String describe(Throwable e) {
        if (e instanceof UnitTestBuilder.CompileError) return e.getMessage();
        String m = e.getMessage();
        return m == null || m.isEmpty() ? android.util.Log.getStackTraceString(e) : m;
    }

    private void startTests(UnitTestBuilder.Prepared prepared) {
        status.setText(R.string.junit_running);
        Messenger incoming = new Messenger(new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                onEvent(msg.what, msg.getData());
            }
        });
        connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                Message m = Message.obtain(null, UnitTestService.MSG_RUN);
                Bundle data = new Bundle();
                data.putStringArrayList(UnitTestService.KEY_DEX, prepared.dexFiles);
                data.putStringArrayList(UnitTestService.KEY_CLASSES, prepared.classes);
                data.putString(UnitTestService.KEY_NATIVE, prepared.nativeLibraryDir);
                m.setData(data);
                m.replyTo = incoming;
                try {
                    new Messenger(service).send(m);
                } catch (RemoteException e) {
                    finishRun(getString(R.string.junit_process_crashed));
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                // the test process died: System.exit, a native crash or an uncaught exception on another thread
                if (running != null) {
                    Bundle b = new Bundle();
                    b.putString(UnitTestService.KEY_STATUS, "failed");
                    b.putString(UnitTestService.KEY_MESSAGE, getString(R.string.junit_process_crashed));
                    results.put(running, b);
                }
                finishRun(canceled ? getString(R.string.junit_stopped) : getString(R.string.junit_process_crashed));
            }
        };
        if (!bindService(new Intent(this, UnitTestService.class), connection, Context.BIND_AUTO_CREATE)) {
            connection = null;
            finishRun(getString(R.string.junit_process_crashed));
        }
    }

    private void onEvent(int what, Bundle data) {
        if (isFinishing() || isDestroyed()) return;
        switch (what) {
            case UnitTestService.EV_PID -> pid = data.getInt(UnitTestService.KEY_PID);
            case UnitTestService.EV_STARTED -> {
                running = data.getString(UnitTestService.KEY_CLASS) + "#" + data.getString(UnitTestService.KEY_METHOD);
                status.setText(getString(R.string.junit_running_one, data.getString(UnitTestService.KEY_METHOD)));
                scheduleRender();
            }
            case UnitTestService.EV_FINISHED -> {
                String key = data.getString(UnitTestService.KEY_CLASS) + "#" + data.getString(UnitTestService.KEY_METHOD);
                results.put(key, data);
                if (key.equals(running)) running = null;
                scheduleRender();
            }
            case UnitTestService.EV_DONE -> {
                int run = data.getInt(UnitTestService.KEY_RUN);
                int failed = data.getInt(UnitTestService.KEY_FAILED);
                int ignored = data.getInt(UnitTestService.KEY_IGNORED);
                long ms = data.getLong(UnitTestService.KEY_MILLIS);
                summary = failed == 0 ? getString(R.string.junit_summary_ok, run - failed, ms)
                        : getString(R.string.junit_summary_failed, failed, run, ms);
                if (ignored > 0) summary += "  ·  " + getString(R.string.junit_summary_ignored, ignored);
                finishRun(summary);
            }
            case UnitTestService.EV_ERROR -> {
                finishRun(getString(R.string.junit_build_failed));
                showText(getString(R.string.junit_build_failed), data.getString(UnitTestService.KEY_MESSAGE, ""));
            }
            default -> {
            }
        }
    }

    private boolean renderScheduled;

    private void scheduleRender() {
        if (renderScheduled) return;
        renderScheduled = true;
        main.postDelayed(() -> {
            renderScheduled = false;
            if (!isFinishing()) render(classes.size());
        }, 120);
    }

    private void finishRun(String text) {
        running = null;
        remoteRunning = false;
        disconnect();
        setBusy(false);
        status.setText(text);
        render(classes.size());
    }

    private void disconnect() {
        if (connection != null) {
            try {
                unbindService(connection);
            } catch (Exception ignored) {
            }
            connection = null;
        }
    }

    private void stopRun() {
        canceled = true;
        if (remoteRunning) {
            RemoteDebugManager.get(this).cancelOperation();
            status.setText(R.string.junit_stopping);
            return;
        }
        if (connection != null) {
            if (pid > 0 && pid != Process.myPid()) Process.killProcess(pid);
            pid = 0;
            finishRun(getString(R.string.junit_stopped));
        } else {
            status.setText(R.string.junit_stopping);
        }
    }

    private void showText(String title, String body) {
        TextView t = new TextView(this);
        t.setText(body);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextIsSelectable(true);
        t.setPadding(dp(20), dp(8), dp(20), dp(8));
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.addView(t);
        ScrollView v = new ScrollView(this);
        v.addView(h);
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setView(v)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    // ------------------------------------------------------------------ instrumented (Espresso) tests

    @Nullable
    private RemoteDeviceTarget deviceTarget() {
        try {
            return new RemoteDebugSettings(this).getTarget();
        } catch (IllegalArgumentException missing) {
            return null;
        }
    }

    private void openDeviceSetup() {
        Intent intent = new Intent(this, RemoteDebugActivity.class);
        intent.putExtra("sc_id", scId);
        intent.putExtra("package_name", packageName);
        startActivity(intent);
    }

    private void runInstrumented(@Nullable List<String> only) {
        RemoteDeviceTarget target = deviceTarget();
        if (target == null) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.junit_device)
                    .setMessage(R.string.junit_device_needed)
                    .setPositiveButton(R.string.junit_device_setup, (d, w) -> openDeviceSetup())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        if (RemoteDebugManager.get(this).isBusy()) {
            status.setText(R.string.junit_device_busy);
            return;
        }
        setBusy(true);
        canceled = false;
        summary = null;
        if (only == null) {
            results.clear();
        } else {
            for (String c : only) results.keySet().removeIf(k -> k.startsWith(c + "#"));
        }
        render(classes.size());
        status.setText(R.string.junit_building);
        StringBuilder buildLog = new StringBuilder();
        executor.execute(() -> {
            EspressoBuilder.Built built = null;
            Throwable error = null;
            try {
                built = EspressoBuilder.build(this, scId, (message, step) -> {
                    if (canceled) throw new java.util.concurrent.CancellationException();
                    runOnUiThread(() -> status.setText(message));
                }, line -> {
                    synchronized (buildLog) {
                        if (buildLog.length() < 50_000) buildLog.append(line).append('\n');
                    }
                    if (line.startsWith("Downloading") || line.startsWith("Dexing")) runOnUiThread(() -> status.setText(line));
                });
            } catch (Throwable t) {
                error = t;
            }
            EspressoBuilder.Built b = built;
            Throwable e = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (canceled) {
                    setBusy(false);
                    status.setText(R.string.junit_stopped);
                    return;
                }
                if (e != null) {
                    setBusy(false);
                    boolean compile = e instanceof UnitTestBuilder.CompileError;
                    String title = getString(compile ? R.string.junit_compile_failed : R.string.junit_build_failed);
                    status.setText(title);
                    String details = describe(e);
                    synchronized (buildLog) {
                        if (!compile && buildLog.length() > 0) details += "\n\n" + buildLog;
                    }
                    showText(title, details);
                    return;
                }
                startInstrumentation(target, b, only);
            });
        });
    }

    private void startInstrumentation(RemoteDeviceTarget target, EspressoBuilder.Built built, @Nullable List<String> only) {
        remoteRunning = true;
        runStartedAt = System.currentTimeMillis();
        startedAt.clear();
        StringBuilder raw = new StringBuilder();
        InstrumentationParser parser = new InstrumentationParser(new InstrumentationParser.Listener() {
            @Override
            public void testStarted(String className, String method) {
                long now = System.currentTimeMillis();
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    running = className + "#" + method;
                    startedAt.put(running, now);
                    status.setText(getString(R.string.junit_running_one, method));
                    scheduleRender();
                });
            }

            @Override
            public void testFinished(String className, String method, String testStatus, String trace) {
                long now = System.currentTimeMillis();
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    String key = className + "#" + method;
                    Bundle b = new Bundle();
                    b.putString(UnitTestService.KEY_CLASS, className);
                    b.putString(UnitTestService.KEY_METHOD, method);
                    b.putString(UnitTestService.KEY_STATUS, testStatus);
                    if (!trace.isEmpty()) {
                        b.putString(UnitTestService.KEY_TRACE, trace);
                        b.putString(UnitTestService.KEY_MESSAGE, trace.split("\n", 2)[0]);
                    }
                    Long start = startedAt.get(key);
                    if (start != null) b.putLong(UnitTestService.KEY_MILLIS, now - start);
                    results.put(key, b);
                    if (key.equals(running)) running = null;
                    scheduleRender();
                });
            }

            @Override
            public void runFinished(int tests, String error, String output) {
                long ms = System.currentTimeMillis() - runStartedAt;
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (error != null) {
                        if (running != null) {
                            Bundle b = new Bundle();
                            b.putString(UnitTestService.KEY_STATUS, "failed");
                            b.putString(UnitTestService.KEY_MESSAGE, error);
                            results.put(running, b);
                        }
                        finishRun(getString(R.string.junit_instrument_failed));
                        String details;
                        synchronized (raw) {
                            details = error + (output.isEmpty() ? "" : "\n\n" + output);
                        }
                        showText(getString(R.string.junit_instrument_failed), details + "\n\n" + getString(R.string.junit_instrument_hint));
                        return;
                    }
                    finishRun(instrumentedSummary(ms));
                });
            }
        });
        boolean started = RemoteDebugManager.get(this).instrument(target, built.apk, built.packageName, EspressoBuilder.RUNNER,
                only == null ? null : String.join(",", only), new RemoteDebugManager.InstrumentHandler() {
                    @Override
                    public void onStatus(String s) {
                        main.post(() -> {
                            if (!isFinishing() && remoteRunning) status.setText(s);
                        });
                    }

                    @Override
                    public void onLine(String line) {
                        synchronized (raw) {
                            if (raw.length() < 200_000) raw.append(line).append('\n');
                        }
                        parser.line(line);
                    }

                    @Override
                    public void onFailed(String reason) {
                        main.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            boolean stopped = canceled;
                            finishRun(getString(stopped ? R.string.junit_stopped : R.string.junit_device_failed));
                            if (!stopped) showText(getString(R.string.junit_device_failed), reason);
                        });
                    }

                    @Override
                    public void onFinished() {
                        parser.end();
                    }
                });
        if (!started) finishRun(getString(R.string.junit_device_busy));
    }

    private String instrumentedSummary(long ms) {
        int passed = 0, failed = 0, ignored = 0;
        for (Bundle b : results.values()) {
            String s = b.getString(UnitTestService.KEY_STATUS, "");
            if (s.equals("passed")) passed++;
            else if (s.equals("failed")) failed++;
            else ignored++;
        }
        int run = passed + failed;
        String text = failed == 0 ? getString(R.string.junit_summary_ok, passed, ms)
                : getString(R.string.junit_summary_failed, failed, run, ms);
        if (ignored > 0) text += "  ·  " + getString(R.string.junit_summary_ignored, ignored);
        if (run == 0 && ignored == 0) text = getString(R.string.junit_no_results);
        summary = text;
        return text;
    }

    /** Converts a UI test recording (Run options → UI tests) into an Espresso test class. */
    private void fromRecording() {
        if (busy) return;
        List<File> recordings = RecordedTests.list(scId);
        if (recordings.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.junit_no_recordings));
            return;
        }
        String[] names = new String[recordings.size()];
        for (int i = 0; i < names.length; i++) names[i] = RecordedTests.nameOf(recordings.get(i));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.junit_from_recording)
                .setItems(names, (d, which) -> {
                    File file = recordings.get(which);
                    org.json.JSONObject test = RecordedTests.load(file);
                    if (test == null) {
                        SketchwareUtil.toastError(getString(R.string.junit_recording_unreadable));
                        return;
                    }
                    String base = EspressoRecording.className(names[which]);
                    File dir = new File(UnitTests.sourceDir(SketchwarePaths.getRoot(), scId, UnitTests.Kind.INSTRUMENTED),
                            packageName.replace('.', '/'));
                    String cls = base;
                    for (int n = 2; new File(dir, cls + ".java").exists(); n++) cls = base.replaceFirst("Test$", "") + n + "Test";
                    try {
                        String source = EspressoRecording.generate(test, packageName, cls);
                        File created = new File(dir, cls + ".java");
                        if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("Couldn't create " + dir);
                        java.nio.file.Files.write(created.toPath(), source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        if (kind != UnitTests.Kind.INSTRUMENTED && kinds.getChildCount() > 1) kinds.check(kinds.getChildAt(1).getId());
                        SketchwareUtil.toast(getString(R.string.junit_converted, created.getName()));
                        openEditor(created);
                    } catch (Exception e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ view helpers

    private TextInputEditText input(LinearLayout form, String hint, String value) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(hint);
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setText(value);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        layout.addView(edit);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        form.addView(layout, lp);
        return edit;
    }

    private TextView header(String title) {
        TextView t = text(title, 14, true);
        t.setPadding(dp(4), dp(14), dp(4), dp(6));
        TypedValue color = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.colorPrimary, color, true)) t.setTextColor(color.data);
        return t;
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setPadding(dp(4), dp(2), dp(4), dp(2));
        return t;
    }

    private LinearLayout cardBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(8), dp(8));
        return box;
    }

    private MaterialCardView card(LinearLayout box) {
        MaterialCardView card = new MaterialCardView(this);
        card.addView(box);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        lp.topMargin = dp(4);
        card.setLayoutParams(lp);
        return card;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
