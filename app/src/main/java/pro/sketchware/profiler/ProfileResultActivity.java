package pro.sketchware.profiler;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/** A CPU recording, a heap dump or the threads of the app, saved by the {@link ProfilerActivity}. */
public class ProfileResultActivity extends AppCompatActivity {

    public static final String KIND_CPU = "cpu";
    public static final String KIND_HEAP = "heap";
    public static final String KIND_THREADS = "threads";
    private static final String EXTRA_KIND = "kind";
    private static final String EXTRA_FILE = "file";
    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_PACKAGE = "package";
    private static final int MENU_THREAD = 1;
    private static final int MENU_APP_HEAP = 2;
    private static final int MENU_SORT = 3;
    private static final int MENU_SHARE = 4;
    private static final int MENU_DELETE = 5;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final RowAdapter adapter = new RowAdapter();
    private String kind;
    private File file;
    private String scId;
    private String packageName;
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private TextView header;
    private TabLayout tabs;
    private EditText filter;
    private RecyclerView list;
    private LinearLayout flamePanel;
    private FlameChartView flame;
    private TextView flameDetail;
    private MaterialButton flameSource;
    private MaterialButton flameZoom;

    // CPU
    @Nullable
    private CpuProfile profile;
    private int threadIndex;
    private final Map<CpuProfile.Node, Boolean> expanded = new IdentityHashMap<>();
    @Nullable
    private CpuProfile.Node flameSelected;

    // heap
    @Nullable
    private HeapDump dump;
    private boolean appHeapOnly = true;
    private int sort;

    // threads
    private final List<ThreadInfo> threadInfos = new ArrayList<>();
    private final Map<ThreadInfo, Boolean> openThreads = new IdentityHashMap<>();
    private long processCpu;

    private static final class ThreadInfo {
        String name, state;
        long cpu;
        boolean daemon, main;
        final List<String[]> stack = new ArrayList<>();
    }

    public static Intent intent(Context context, String kind, File file, String scId, String packageName) {
        Intent intent = new Intent(context, ProfileResultActivity.class);
        intent.putExtra(EXTRA_KIND, kind);
        intent.putExtra(EXTRA_FILE, file.getAbsolutePath());
        intent.putExtra(EXTRA_SC_ID, scId);
        intent.putExtra(EXTRA_PACKAGE, packageName);
        return intent;
    }

    public static String kindOf(File file) {
        String name = file.getName();
        if (name.endsWith(".hprof")) return KIND_HEAP;
        if (name.startsWith("cpu-")) return KIND_CPU;
        return KIND_THREADS;
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        kind = getIntent().getStringExtra(EXTRA_KIND);
        file = new File(getIntent().getStringExtra(EXTRA_FILE));
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        packageName = getIntent().getStringExtra(EXTRA_PACKAGE);
        if (packageName == null) packageName = "";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(switch (kind) {
            case KIND_CPU -> R.string.profiler_saved_cpu;
            case KIND_HEAP -> R.string.profiler_saved_heap;
            default -> R.string.profiler_saved_threads;
        });
        toolbar.setSubtitle(file.getName());
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        setSupportActionBar(toolbar);

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        root.addView(progress);

        header = new TextView(this);
        header.setTextSize(13);
        header.setPadding(dp(16), dp(6), dp(16), dp(6));
        root.addView(header);

        tabs = new TabLayout(this);
        tabs.setTabMode(TabLayout.MODE_SCROLLABLE);
        tabs.setVisibility(View.GONE);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                showTab();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });
        root.addView(tabs);

        filter = new EditText(this);
        filter.setHint(R.string.profiler_filter);
        filter.setSingleLine(true);
        filter.setTextSize(14);
        filter.setVisibility(View.GONE);
        filter.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (dump != null) showTab();
            }
        });
        LinearLayout.LayoutParams filterParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        filterParams.leftMargin = dp(12);
        filterParams.rightMargin = dp(12);
        root.addView(filter, filterParams);

        FrameLayout container = new FrameLayout(this);
        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);
        container.addView(list);

        flamePanel = new LinearLayout(this);
        flamePanel.setOrientation(LinearLayout.VERTICAL);
        flamePanel.setVisibility(View.GONE);
        flame = new FlameChartView(this);
        flame.setListener(this::onFlameSelected);
        flamePanel.addView(flame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        flameDetail = new TextView(this);
        flameDetail.setTextSize(13);
        flameDetail.setPadding(dp(16), dp(8), dp(16), dp(2));
        flameDetail.setText(R.string.profiler_flame_hint);
        flamePanel.addView(flameDetail);
        LinearLayout flameButtons = new LinearLayout(this);
        flameButtons.setPadding(dp(12), 0, dp(12), dp(8));
        flameButtons.setGravity(Gravity.END);
        flameZoom = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        flameZoom.setText(R.string.profiler_reset_zoom);
        flameZoom.setOnClickListener(v -> {
            flame.resetZoom();
            flameZoom.setEnabled(false);
        });
        flameZoom.setEnabled(false);
        flameButtons.addView(flameZoom);
        flameSource = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        flameSource.setText(R.string.profiler_open_source);
        flameSource.setEnabled(false);
        flameSource.setOnClickListener(v -> {
            if (flameSelected != null) openSource(flameSelected.className(), flameSelected.file, flameSelected.line);
        });
        flameButtons.addView(flameSource);
        flamePanel.addView(flameButtons);
        container.addView(flamePanel);
        root.addView(container, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        load();
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        header.setText(R.string.profiler_loading);
        new Thread(() -> {
            try {
                switch (kind) {
                    case KIND_CPU -> {
                        CpuProfile result = CpuProfile.read(file);
                        handler.post(() -> showCpu(result));
                    }
                    case KIND_HEAP -> {
                        HeapDump result = HeapDump.read(file, percent -> handler.post(() -> {
                            if (dump == null) header.setText(getString(R.string.profiler_reading_heap, percent));
                        }));
                        handler.post(() -> showHeap(result));
                    }
                    default -> {
                        String text;
                        try (InputStream in = new FileInputStream(file)) {
                            text = new String(AppProfiler.readAll(in), StandardCharsets.UTF_8);
                        }
                        JSONObject o = new JSONObject(text);
                        handler.post(() -> showThreads(o));
                    }
                }
            } catch (Throwable e) {
                handler.post(() -> {
                    if (isDestroyed()) return;
                    progress.setVisibility(View.GONE);
                    header.setText(getString(R.string.profiler_error, String.valueOf(e)));
                });
            }
        }, "ProfileResult").start();
    }

    private void addTabs(int... titles) {
        tabs.removeAllTabs();
        for (int title : titles) tabs.addTab(tabs.newTab().setText(title));
        tabs.setVisibility(View.VISIBLE);
    }

    private void showTab() {
        int tab = Math.max(0, tabs.getSelectedTabPosition());
        boolean flameTab = profile != null && tab == 0;
        flamePanel.setVisibility(flameTab ? View.VISIBLE : View.GONE);
        list.setVisibility(flameTab ? View.GONE : View.VISIBLE);
        filter.setVisibility(dump != null && tab == 0 ? View.VISIBLE : View.GONE);
        if (profile != null) {
            if (tab == 1) topDown();
            else if (tab == 2) bottomUp();
        } else if (dump != null) {
            if (tab == 0) heapClasses();
            else if (tab == 1) heapActivities();
            else heapBitmaps();
        }
    }

    // ------------------------------------------------------------------ CPU

    private void showCpu(CpuProfile result) {
        if (isDestroyed()) return;
        progress.setVisibility(View.GONE);
        profile = result;
        if (result.threads.isEmpty()) {
            header.setText(R.string.profiler_no_samples);
            return;
        }
        addTabs(R.string.profiler_flame_chart, R.string.profiler_top_down, R.string.profiler_bottom_up);
        selectThread(0);
        invalidateOptionsMenu();
    }

    private CpuProfile.ThreadProfile thread() {
        return profile.threads.get(threadIndex);
    }

    private void selectThread(int index) {
        threadIndex = index;
        CpuProfile.ThreadProfile thread = thread();
        expanded.clear();
        expanded.put(thread.root, true);
        for (CpuProfile.Node node : CpuProfile.hotPath(thread.root)) expanded.put(node, true);
        header.setText(getString(R.string.profiler_cpu_header, thread.name, thread.root.total,
                ms(thread.root.total), profile.interval) + (profile.truncated ? " " + getString(R.string.profiler_truncated) : ""));
        flame.setProfile(thread.root, packageName);
        flameZoom.setEnabled(false);
        onFlameSelected(null);
        showTab();
    }

    private String ms(int samples) {
        float ms = samples * profile.msPerSample();
        return ms >= 1000 ? String.format(Locale.US, "%.2f s", ms / 1000f) : String.format(Locale.US, "%.0f ms", ms);
    }

    private String percent(int samples) {
        int total = Math.max(1, thread().root.total);
        return String.format(Locale.US, "%.1f%%", samples * 100f / total);
    }

    private boolean isApp(String className) {
        return !packageName.isEmpty() && (className.equals(packageName) || className.startsWith(packageName + "."));
    }

    private void onFlameSelected(@Nullable CpuProfile.Node node) {
        flameSelected = node;
        flameZoom.setEnabled(flame.isZoomed());
        if (node == null) {
            flameDetail.setText(R.string.profiler_flame_hint);
            flameSource.setEnabled(false);
            return;
        }
        String place = node.file != null ? "\n" + node.file + (node.line > 0 ? ":" + node.line : "") : "";
        flameDetail.setText(node.method + "\n" + getString(R.string.profiler_times, percent(node.total), ms(node.total),
                percent(node.self), ms(node.self)) + place);
        flameSource.setEnabled(node.parent != null && isApp(node.className()) && node.file != null);
    }

    private void topDown() {
        List<Row> rows = new ArrayList<>();
        CpuProfile.Node root = thread().root;
        for (CpuProfile.Node child : root.children) addTree(rows, child);
        adapter.setRows(rows);
    }

    private void addTree(List<Row> rows, CpuProfile.Node node) {
        boolean open = Boolean.TRUE.equals(expanded.get(node));
        Row row = new Row();
        row.indent = node.depth - 1;
        row.title = (node.children.isEmpty() ? "   " : open ? "▾ " : "▸ ") + node.shortName();
        row.subtitle = getString(R.string.profiler_times, percent(node.total), ms(node.total), percent(node.self), ms(node.self))
                + (node.file != null ? "  •  " + node.file + (node.line > 0 ? ":" + node.line : "") : "");
        row.highlight = isApp(node.className());
        row.dimmed = CpuProfile.isIdle(node.method);
        row.click = () -> {
            if (node.children.isEmpty()) {
                methodActions(node.method, node.file, node.line, node);
                return;
            }
            if (open) expanded.remove(node);
            else expanded.put(node, true);
            topDown();
        };
        row.longClick = () -> methodActions(node.method, node.file, node.line, node);
        rows.add(row);
        if (open) for (CpuProfile.Node child : node.children) addTree(rows, child);
    }

    private void bottomUp() {
        List<Row> rows = new ArrayList<>();
        for (CpuProfile.MethodStat stat : CpuProfile.bottomUp(thread().root)) {
            Row row = new Row();
            row.title = CpuProfile.Node.shortName(stat.method);
            row.subtitle = getString(R.string.profiler_times_self_first, percent(stat.self), ms(stat.self),
                    percent(stat.total), ms(stat.total)) + "  •  " + stat.method;
            int dot = stat.method.lastIndexOf('.');
            String className = dot > 0 ? stat.method.substring(0, dot) : stat.method;
            row.highlight = isApp(className);
            row.dimmed = CpuProfile.isIdle(stat.method);
            row.click = () -> methodActions(stat.method, stat.file, stat.line, null);
            row.longClick = row.click;
            rows.add(row);
        }
        adapter.setRows(rows);
    }

    private void methodActions(String method, @Nullable String fileName, int line, @Nullable CpuProfile.Node node) {
        int dot = method.lastIndexOf('.');
        String className = dot > 0 ? method.substring(0, dot) : method;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (isApp(className) && fileName != null) {
            labels.add(getString(R.string.profiler_open_source));
            actions.add(() -> openSource(className, fileName, line));
        }
        if (node != null) {
            labels.add(getString(R.string.profiler_show_in_flame));
            actions.add(() -> {
                TabLayout.Tab tab = tabs.getTabAt(0);
                if (tab != null) tab.select();
                flame.zoom(node);
                flame.select(node);
            });
        }
        labels.add(getString(R.string.profiler_copy_name));
        actions.add(() -> copy(method));
        new MaterialAlertDialogBuilder(this)
                .setTitle(CpuProfile.Node.shortName(method))
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void openSource(String className, @Nullable String fileName, int line) {
        if (!isApp(className) || fileName == null) {
            SketchwareUtil.toast(getString(R.string.profiler_not_project_code));
            return;
        }
        Intent intent = new Intent(this, com.besome.sketch.common.SrcViewerActivity.class);
        intent.putExtra("sc_id", scId);
        intent.putExtra("current", fileName);
        intent.putExtra(com.besome.sketch.common.SrcViewerActivity.EXTRA_LINE, line);
        startActivity(intent);
    }

    // ------------------------------------------------------------------ heap

    private void showHeap(HeapDump result) {
        if (isDestroyed()) return;
        progress.setVisibility(View.GONE);
        dump = result;
        appHeapOnly = result.hasHeaps;
        updateHeapHeader();
        addTabs(R.string.profiler_classes, R.string.profiler_activities, R.string.profiler_bitmaps);
        int leaks = 0;
        for (HeapDump.ActivityStat activity : result.activities) leaks += activity.destroyed;
        if (leaks > 0) {
            TabLayout.Tab tab = tabs.getTabAt(1);
            if (tab != null) tab.setText(getString(R.string.profiler_activities) + " ⚠" + leaks);
        }
        invalidateOptionsMenu();
        showTab();
    }

    private void updateHeapHeader() {
        HeapDump d = dump;
        if (d == null) return;
        int leaks = 0;
        for (HeapDump.ActivityStat activity : d.activities) leaks += activity.destroyed;
        String text = getString(appHeapOnly ? R.string.profiler_heap_header_app : R.string.profiler_heap_header_all,
                Formatter.formatFileSize(this, appHeapOnly ? d.appSize : d.totalSize),
                String.format(Locale.US, "%,d", appHeapOnly ? d.appObjects : d.totalObjects),
                Formatter.formatShortFileSize(this, file.length()));
        if (leaks > 0) text += "\n⚠ " + getString(R.string.profiler_leaks_found, leaks);
        header.setText(text);
    }

    private void heapClasses() {
        HeapDump d = dump;
        if (d == null) return;
        String query = filter.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<HeapDump.ClassStat> classes = new ArrayList<>();
        for (HeapDump.ClassStat stat : d.classes) {
            if (stat.count(appHeapOnly) == 0) continue;
            if (!query.isEmpty() && !stat.name.toLowerCase(Locale.ROOT).contains(query)) continue;
            classes.add(stat);
        }
        switch (sort) {
            case 1 -> Collections.sort(classes, (a, b) -> Long.compare(b.count(appHeapOnly), a.count(appHeapOnly)));
            case 2 -> Collections.sort(classes, (a, b) -> a.name.compareToIgnoreCase(b.name));
            default -> Collections.sort(classes, (a, b) -> Long.compare(b.size(appHeapOnly), a.size(appHeapOnly)));
        }
        long total = Math.max(1, appHeapOnly ? d.appSize : d.totalSize);
        List<Row> rows = new ArrayList<>();
        for (HeapDump.ClassStat stat : classes) {
            Row row = new Row();
            String name = stat.name;
            int dot = name.lastIndexOf('.');
            row.title = dot >= 0 ? name.substring(dot + 1) : name;
            long size = stat.size(appHeapOnly);
            row.subtitle = getString(R.string.profiler_class_row, String.format(Locale.US, "%,d", stat.count(appHeapOnly)),
                    Formatter.formatShortFileSize(this, size), String.format(Locale.US, "%.1f%%", size * 100f / total))
                    + (dot >= 0 ? "  •  " + name.substring(0, dot) : "");
            row.highlight = isApp(name);
            row.longClick = () -> copy(name);
            rows.add(row);
        }
        adapter.setRows(rows);
    }

    private void heapActivities() {
        HeapDump d = dump;
        if (d == null) return;
        List<Row> rows = new ArrayList<>();
        Row hint = new Row();
        hint.title = getString(R.string.profiler_leaks_hint);
        hint.dimmed = true;
        rows.add(hint);
        if (d.activities.isEmpty()) {
            Row none = new Row();
            none.title = getString(R.string.profiler_no_activities);
            rows.add(none);
        }
        for (HeapDump.ActivityStat activity : d.activities) {
            Row row = new Row();
            int dot = activity.name.lastIndexOf('.');
            row.title = (activity.destroyed > 0 ? "⚠ " : "") + (dot >= 0 ? activity.name.substring(dot + 1) : activity.name);
            row.subtitle = getString(R.string.profiler_activity_row, activity.instances, activity.destroyed)
                    + (activity.destroyed > 0 ? "  •  " + getString(R.string.profiler_leak) : "");
            row.warning = activity.destroyed > 0;
            row.highlight = isApp(activity.name);
            row.longClick = () -> copy(activity.name);
            rows.add(row);
        }
        adapter.setRows(rows);
    }

    private void heapBitmaps() {
        HeapDump d = dump;
        if (d == null) return;
        List<Row> rows = new ArrayList<>();
        long total = 0;
        for (HeapDump.BitmapStat bitmap : d.bitmaps) total += bitmap.bytes;
        Row summary = new Row();
        summary.title = getString(R.string.profiler_bitmaps_summary, d.bitmaps.size(), Formatter.formatShortFileSize(this, total));
        summary.dimmed = true;
        rows.add(summary);
        for (HeapDump.BitmapStat bitmap : d.bitmaps) {
            Row row = new Row();
            row.title = bitmap.width + " × " + bitmap.height;
            row.subtitle = "≈ " + Formatter.formatShortFileSize(this, bitmap.bytes);
            row.warning = bitmap.bytes >= 8L * 1024 * 1024;
            rows.add(row);
        }
        adapter.setRows(rows);
    }

    // ------------------------------------------------------------------ threads

    private void showThreads(JSONObject o) {
        if (isDestroyed()) return;
        progress.setVisibility(View.GONE);
        processCpu = o.optLong("processCpu");
        JSONArray array = o.optJSONArray("threads");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject t = array.optJSONObject(i);
                if (t == null) continue;
                ThreadInfo info = new ThreadInfo();
                info.name = t.optString("name");
                info.state = t.optString("state");
                info.cpu = t.optLong("cpu", -1);
                info.daemon = t.optBoolean("daemon");
                info.main = t.optBoolean("main");
                JSONArray stack = t.optJSONArray("stack");
                if (stack != null) {
                    for (int j = 0; j < stack.length(); j++) {
                        JSONArray frame = stack.optJSONArray(j);
                        if (frame != null) {
                            info.stack.add(new String[]{frame.optString(0), frame.optString(1), frame.optString(2),
                                    String.valueOf(frame.optInt(3))});
                        }
                    }
                }
                threadInfos.add(info);
            }
        }
        Collections.sort(threadInfos, (a, b) -> a.main != b.main ? (a.main ? -1 : 1) : Long.compare(b.cpu, a.cpu));
        for (ThreadInfo info : threadInfos) if (info.main) openThreads.put(info, true);
        header.setText(getString(R.string.profiler_threads_header, threadInfos.size(),
                String.format(Locale.US, "%.2f", processCpu / 1000f)));
        threadRows();
    }

    private void threadRows() {
        List<Row> rows = new ArrayList<>();
        for (ThreadInfo info : threadInfos) {
            boolean open = Boolean.TRUE.equals(openThreads.get(info));
            Row row = new Row();
            row.title = (info.stack.isEmpty() ? "   " : open ? "▾ " : "▸ ") + info.name + (info.main ? "  (main)" : "");
            row.subtitle = info.state + (info.cpu >= 0 ? "  •  CPU " + String.format(Locale.US, "%.2f s", info.cpu / 1000f) : "")
                    + (info.daemon ? "  •  daemon" : "");
            row.bold = true;
            row.click = () -> {
                if (open) openThreads.remove(info);
                else openThreads.put(info, true);
                threadRows();
            };
            row.longClick = () -> copy(stackText(info));
            rows.add(row);
            if (!open) continue;
            for (String[] frame : info.stack) {
                Row f = new Row();
                f.indent = 1;
                int line = Integer.parseInt(frame[3]);
                String className = frame[0];
                int dot = className.lastIndexOf('.');
                f.title = (dot >= 0 ? className.substring(dot + 1) : className) + "." + frame[1];
                f.subtitle = (frame[2].isEmpty() ? "?" : frame[2]) + (line > 0 ? ":" + line : "")
                        + (dot >= 0 ? "  •  " + className.substring(0, dot) : "");
                f.highlight = isApp(className);
                f.dimmed = !f.highlight;
                if (f.highlight && !frame[2].isEmpty()) f.click = () -> openSource(className, frame[2], line);
                f.longClick = () -> copy(className + "." + frame[1] + "(" + frame[2] + ":" + line + ")");
                rows.add(f);
            }
        }
        adapter.setRows(rows);
    }

    private static String stackText(ThreadInfo info) {
        StringBuilder builder = new StringBuilder("\"").append(info.name).append("\" ").append(info.state).append('\n');
        for (String[] frame : info.stack) {
            builder.append("    at ").append(frame[0]).append('.').append(frame[1]).append('(').append(frame[2])
                    .append(':').append(frame[3]).append(")\n");
        }
        return builder.toString();
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (profile != null && profile.threads.size() > 1) {
            menu.add(Menu.NONE, MENU_THREAD, Menu.NONE, R.string.profiler_choose_thread)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        }
        if (dump != null) {
            if (dump.hasHeaps) {
                menu.add(Menu.NONE, MENU_APP_HEAP, Menu.NONE, R.string.profiler_app_heap_only)
                        .setCheckable(true).setChecked(appHeapOnly);
            }
            menu.add(Menu.NONE, MENU_SORT, Menu.NONE, R.string.profiler_sort)
                    .setIcon(R.drawable.ic_mtrl_sort)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        }
        menu.add(Menu.NONE, MENU_SHARE, Menu.NONE, R.string.profiler_share).setIcon(R.drawable.ic_mtrl_share)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_DELETE, Menu.NONE, R.string.profiler_delete);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        switch (item.getItemId()) {
            case MENU_THREAD -> {
                if (profile == null) return true;
                String[] names = new String[profile.threads.size()];
                for (int i = 0; i < names.length; i++) {
                    CpuProfile.ThreadProfile thread = profile.threads.get(i);
                    names[i] = thread.name + "  (" + thread.root.total + ")";
                }
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.profiler_choose_thread)
                        .setSingleChoiceItems(names, threadIndex, (d, which) -> {
                            d.dismiss();
                            selectThread(which);
                        })
                        .show();
                return true;
            }
            case MENU_APP_HEAP -> {
                item.setChecked(!item.isChecked());
                appHeapOnly = item.isChecked();
                updateHeapHeader();
                showTab();
                return true;
            }
            case MENU_SORT -> {
                String[] sorts = {getString(R.string.profiler_sort_size), getString(R.string.profiler_sort_count),
                        getString(R.string.profiler_sort_name)};
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.profiler_sort)
                        .setSingleChoiceItems(sorts, sort, (d, which) -> {
                            d.dismiss();
                            sort = which;
                            TabLayout.Tab tab = tabs.getTabAt(0);
                            if (tab != null && !tab.isSelected()) tab.select();
                            else showTab();
                        })
                        .show();
                return true;
            }
            case MENU_SHARE -> {
                share();
                return true;
            }
            case MENU_DELETE -> {
                new MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.profiler_delete_confirm)
                        .setPositiveButton(R.string.profiler_delete, (d, w) -> {
                            file.delete();
                            finish();
                        })
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show();
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    private void share() {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", file);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType(file.getName().endsWith(".json") ? "application/json" : "application/octet-stream")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.profiler_share)));
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e));
        }
    }

    private void copy(String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("profiler", text));
        SketchwareUtil.toast(getString(R.string.profiler_copied));
    }

    // ------------------------------------------------------------------ list

    private static final class Row {
        CharSequence title = "";
        @Nullable
        CharSequence subtitle;
        int indent;
        boolean highlight, dimmed, warning, bold;
        @Nullable
        Runnable click, longClick;
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView subtitle;

        Holder(LinearLayout view, TextView title, TextView subtitle) {
            super(view);
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    private final class RowAdapter extends RecyclerView.Adapter<Holder> {
        private List<Row> rows = new ArrayList<>();

        void setRows(List<Row> rows) {
            this.rows = rows;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout layout = new LinearLayout(parent.getContext());
            layout.setOrientation(LinearLayout.VERTICAL);
            layout.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            TypedValue ripple = new TypedValue();
            parent.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            layout.setBackgroundResource(ripple.resourceId);
            TextView title = new TextView(parent.getContext());
            title.setTextSize(14);
            TextView subtitle = new TextView(parent.getContext());
            subtitle.setTextSize(12);
            layout.addView(title);
            layout.addView(subtitle);
            return new Holder(layout, title, subtitle);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Row row = rows.get(position);
            View item = holder.itemView;
            item.setPadding(dp(16) + dp(12) * Math.min(row.indent, 40), dp(6), dp(16), dp(6));
            holder.title.setText(row.title);
            int color = MaterialColors.getColor(item, com.google.android.material.R.attr.colorOnSurface);
            if (row.warning) color = MaterialColors.getColor(item, androidx.appcompat.R.attr.colorError);
            else if (row.highlight) color = MaterialColors.getColor(item, androidx.appcompat.R.attr.colorPrimary);
            holder.title.setTextColor(color);
            holder.title.setTypeface(row.bold || row.highlight ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            holder.title.setAlpha(row.dimmed ? 0.6f : 1f);
            holder.subtitle.setVisibility(row.subtitle == null ? View.GONE : View.VISIBLE);
            holder.subtitle.setText(row.subtitle);
            item.setOnClickListener(row.click == null ? null : v -> row.click.run());
            item.setOnLongClickListener(row.longClick == null ? null : v -> {
                row.longClick.run();
                return true;
            });
            item.setClickable(row.click != null || row.longClick != null);
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }
    }
}
