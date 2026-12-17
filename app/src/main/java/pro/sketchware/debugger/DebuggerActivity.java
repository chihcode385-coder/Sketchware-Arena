package pro.sketchware.debugger;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import pro.sketchware.R;
import pro.sketchware.activities.debug.RemoteDebugActivity;
import pro.sketchware.databinding.ActivityDebuggerBinding;
import pro.sketchware.debugger.jdwp.JdwpDebugger;
import pro.sketchware.editor.codeassist.CodeAssistProject;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * The debugger: where the app is paused (source with the line marked), resume / pause / step buttons, and the
 * Variables, Frames (call stack), Breakpoints and Console tabs.
 */
public class DebuggerActivity extends BaseAppCompatActivity implements DebugSession.Listener {

    private static final int TAB_VARIABLES = 0, TAB_FRAMES = 1, TAB_BREAKPOINTS = 2, TAB_CONSOLE = 3;

    private ActivityDebuggerBinding binding;
    private String scId;
    private BreakpointGutter gutter;
    private final RowAdapter adapter = new RowAdapter();
    private int tab = TAB_VARIABLES;
    private String shownSource;
    private long defaultSourceTried = -10000;
    private Object variablesKey;
    private final List<VarNode> variables = new ArrayList<>();
    private boolean variablesLoading;
    private MenuItem caughtItem;

    private static final class VarNode {
        JdwpDebugger.Variable v;
        List<VarNode> children;
        boolean expanded;
        boolean loading;

        VarNode(JdwpDebugger.Variable v) {
            this.v = v;
        }
    }

    private static final class Row {
        CharSequence text;
        int indent;
        boolean selected;
        boolean mono;
        Runnable click;
        Runnable longClick;
    }

    @Override
    public void onCreate(Bundle state) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(state);
        binding = ActivityDebuggerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UI.addSystemWindowInsetToPadding(binding.debugToolbar, false, true, false, false);
        UI.addSystemWindowInsetToPadding(binding.debugPanel, true, false, true, true);
        binding.debugToolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        scId = getIntent().getStringExtra("sc_id");
        if (scId == null) {
            DebugSession s = DebugSession.current();
            if (s == null) {
                finish();
                return;
            }
            scId = s.scId;
        }

        binding.debugSource.setEditable(false);
        binding.debugSource.setTypefaceText(EditorUtils.getTypeface(this));
        binding.debugSource.setTextSize(12);
        binding.debugSource.setLineNumberEnabled(true);
        binding.debugSource.setPinLineNumber(true);
        binding.debugSource.setWordwrap(false);
        EditorUtils.loadJavaConfig(binding.debugSource, scId, null, false);
        gutter = BreakpointGutter.attach(binding.debugSource, scId, null, false);
        // Sketchware Arena: the code is there before the app stops (to put breakpoints), any file of the project
        binding.debugSourceTitle.setOnClickListener(v -> pickSource());
        binding.debugSourceTitle.setBackgroundResource(selectableBackground());

        binding.debugResume.setOnClickListener(v -> withSession(DebugSession::resume));
        binding.debugPause.setOnClickListener(v -> withSession(DebugSession::pause));
        binding.debugStepOver.setOnClickListener(v -> withSession(DebugSession::stepOver));
        binding.debugStepInto.setOnClickListener(v -> withSession(DebugSession::stepInto));
        binding.debugStepOut.setOnClickListener(v -> withSession(DebugSession::stepOut));
        binding.debugStop.setOnClickListener(v -> withSession(DebugSession::stopApp));

        for (int title : new int[]{R.string.debugger_tab_variables, R.string.debugger_tab_frames,
                R.string.debugger_tab_breakpoints, R.string.debugger_tab_console}) {
            binding.debugTabs.addTab(binding.debugTabs.newTab().setText(title));
        }
        binding.debugTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab t) {
                tab = t.getPosition();
                rebuildRows();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab t) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab t) {
            }
        });
        binding.debugList.setAdapter(adapter);
        binding.debugList.setOnItemClickListener((parent, view, position, id) -> {
            Row row = adapter.rows.get(position);
            if (row.click != null) row.click.run();
        });
        binding.debugList.setOnItemLongClickListener((parent, view, position, id) -> {
            Row row = adapter.rows.get(position);
            if (row.longClick == null) return false;
            row.longClick.run();
            return true;
        });
        setupMenu();
    }

    private void setupMenu() {
        Menu menu = binding.debugToolbar.getMenu();
        caughtItem = menu.add(R.string.debugger_break_on_caught).setCheckable(true);
        caughtItem.setOnMenuItemClickListener(item -> {
            DebugSession s = session();
            if (s == null) return true;
            item.setChecked(!item.isChecked());
            s.setBreakOnCaughtExceptions(item.isChecked());
            return true;
        });
        menu.add(R.string.debugger_remove_all_breakpoints).setOnMenuItemClickListener(item -> {
            Set<String> classes = Breakpoints.get(this).of(scId).keySet();
            DebugSession s = session();
            if (s != null) s.forgetBreakpoints(classes);
            Breakpoints.get(this).clear(scId);
            return true;
        });
        menu.add(R.string.debugger_logcat).setOnMenuItemClickListener(item -> {
            Intent intent = new Intent(this, RemoteDebugActivity.class);
            intent.putExtra("sc_id", scId);
            DebugSession s = DebugSession.current();
            intent.putExtra("package_name", s != null ? s.packageName : getIntent().getStringExtra("package_name"));
            startActivity(intent);
            return true;
        });
        menu.add(R.string.debugger_detach).setOnMenuItemClickListener(item -> {
            withSession(DebugSession::detach);
            return true;
        });
    }

    /** On screen: a stop needs no notification. */
    static volatile boolean visible;

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        DebugService.clearStopped(this);
        DebugSession.addListener(this);
        onSessionChanged();
    }

    @Override
    protected void onStop() {
        visible = false;
        DebugSession.removeListener(this);
        super.onStop();
    }

    private DebugSession session() {
        DebugSession s = DebugSession.current();
        return s != null && scId.equals(s.scId) ? s : null;
    }

    private interface SessionAction {
        void run(DebugSession s);
    }

    private void withSession(SessionAction action) {
        DebugSession s = session();
        if (s != null) action.run(s);
    }

    @Override
    public void onSessionChanged() {
        if (binding == null) return;
        DebugSession s = session();
        boolean paused = s != null && s.isPaused();
        boolean running = s != null && s.isRunning();
        boolean connected = s != null && s.isConnected();
        binding.debugStatus.setText(s == null ? getString(R.string.debugger_no_session)
                : paused ? s.status() + "\n" + getString(R.string.debugger_paused_hint) : s.status());
        binding.debugResume.setEnabled(paused);
        binding.debugStepOver.setEnabled(paused);
        binding.debugStepInto.setEnabled(paused);
        binding.debugStepOut.setEnabled(paused);
        binding.debugPause.setEnabled(running);
        binding.debugStop.setEnabled(connected);
        if (caughtItem != null) caughtItem.setChecked(s != null && s.breaksOnCaughtExceptions());

        JdwpDebugger.Frame frame = s == null ? null : s.selectedFrame();
        if (frame != null) showSource(frame.sourcePath, frame.line, frame.methodName);
        else if (shownSource == null && android.os.SystemClock.uptimeMillis() - defaultSourceTried > 3000) {
            defaultSourceTried = android.os.SystemClock.uptimeMillis();
            showDefaultSource();
        }
        else gutter.refresh();

        // variables of the selected frame of this stop
        Object key = paused ? new Object[]{s.stop(), s.selectedFrameIndex()} : null;
        if (!sameKey(key, variablesKey)) {
            variablesKey = key;
            variables.clear();
            if (paused && frame != null) {
                variablesLoading = true;
                Object requested = key;
                s.variables(frame, list -> {
                    if (requested != variablesKey) return;
                    variablesLoading = false;
                    variables.clear();
                    for (JdwpDebugger.Variable v : list) variables.add(new VarNode(v));
                    if (tab == TAB_VARIABLES) rebuildRows();
                });
            }
        }
        rebuildRows();
    }

    private static boolean sameKey(Object a, Object b) {
        if (a == b) return true;
        if (!(a instanceof Object[]) || !(b instanceof Object[])) return false;
        Object[] x = (Object[]) a, y = (Object[]) b;
        return x[0] == y[0] && x[1].equals(y[1]);
    }

    // ------------------------------------------------------------------ source

    private void showSource(String sourcePath, int line, String method) {
        if (!sourcePath.equals(shownSource)) {
            shownSource = sourcePath;
            File file = findSource(sourcePath);
            String text;
            try {
                text = file != null ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                        : "// " + getString(R.string.debugger_no_source, sourcePath);
            } catch (Exception e) {
                text = "// " + e.getMessage();
            }
            binding.debugSource.setText(text);
            gutter.setFileName(sourcePath.substring(sourcePath.lastIndexOf('/') + 1));
        }
        binding.debugSourceTitle.setText("▾  " + sourcePath + (line > 0 ? ":" + line : "") + (method != null ? "  ·  " + method + "()" : ""));
        gutter.refresh();
        if (line > 0) {
            int target = Math.min(line - 1, binding.debugSource.getText().getLineCount() - 1);
            binding.debugSource.post(() -> {
                try {
                    binding.debugSource.jumpToLine(Math.max(0, target));
                } catch (Exception ignored) {
                }
            });
        }
    }

    /** Before the app stops anywhere: the main Activity (or the first Activity) of the project. */
    private void showDefaultSource() {
        List<String> sources = projectSources();
        if (sources.isEmpty()) {
            binding.debugSourceTitle.setText(R.string.debugger_pick_file);
            binding.debugSource.setText("// " + getString(R.string.debugger_no_project_source));
            return;
        }
        String pkg = packageName().replace('.', '/') + "/";
        String chosen = null;
        for (String s : sources) {
            if (s.equals(pkg + "MainActivity.java")) chosen = s;
        }
        if (chosen == null) chosen = sources.get(0);
        showSource(chosen, 0, null);
    }

    private String packageName() {
        DebugSession s = DebugSession.current();
        String pkg = s != null ? s.packageName : getIntent().getStringExtra("package_name");
        return pkg == null ? "" : pkg;
    }

    /** The project's Java files (relative paths), Activities of the app's package first. */
    private List<String> projectSources() {
        java.util.TreeSet<String> all = new java.util.TreeSet<>();
        for (File root : sourceRoots()) collectSources(root, root, all, 0);
        String pkg = packageName().replace('.', '/') + "/";
        List<String> result = new ArrayList<>(all);
        result.sort((a, b) -> {
            int ra = rank(a, pkg), rb = rank(b, pkg);
            if (ra != rb) return Integer.compare(ra, rb);
            return a.compareToIgnoreCase(b);
        });
        return result;
    }

    private static int rank(String path, String pkg) {
        boolean own = path.startsWith(pkg);
        boolean activity = path.endsWith("Activity.java");
        return own ? (activity ? 0 : 1) : (activity ? 2 : 3);
    }

    private static void collectSources(File root, File dir, java.util.Set<String> out, int depth) {
        File[] files = dir.listFiles();
        if (files == null || depth > 12) return;
        for (File f : files) {
            if (f.isDirectory()) {
                collectSources(root, f, out, depth + 1);
                continue;
            }
            String name = f.getName();
            if (!name.endsWith(".java") || name.equals("R.java") || name.equals("BuildConfig.java")
                    || name.startsWith("Sketch") && (name.contains("Agent") || name.contains("Interceptor"))) {
                continue;
            }
            out.add(root.toURI().relativize(f.toURI()).getPath());
        }
    }

    private void pickSource() {
        List<String> sources = projectSources();
        if (sources.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.debugger_no_project_source));
            return;
        }
        CharSequence[] items = new CharSequence[sources.size()];
        int checked = -1;
        for (int i = 0; i < sources.size(); i++) {
            String path = sources.get(i);
            int slash = path.lastIndexOf('/');
            SpannableStringBuilder sb = new SpannableStringBuilder(path.substring(slash + 1));
            if (slash > 0) {
                int start = sb.length();
                sb.append("\n").append(path.substring(0, slash).replace('/', '.'));
                sb.setSpan(new RelativeSizeSpan(0.8f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(secondary()), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            items[i] = sb;
            if (path.equals(shownSource)) checked = i;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.debugger_pick_file)
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    d.dismiss();
                    showSource(sources.get(which), 0, null);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private int selectableBackground() {
        TypedValue value = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return value.resourceId;
    }

    private File findSource(String sourcePath) {
        for (File root : sourceRoots()) {
            File f = new File(root, sourcePath);
            if (f.isFile()) return f;
        }
        return null;
    }

    /**
     * Where the project's Java code is. Not only CodeAssistProject's (cached) roots: those leave out folders that
     * didn't exist yet when it was first made, e.g. the generated code before the first build.
     */
    private List<File> sourceRoots() {
        java.util.LinkedHashSet<File> roots = new java.util.LinkedHashSet<>();
        try {
            String mysc = a.a.a.wq.d(scId);
            roots.add(new File(mysc, "app/src/main/java"));
            roots.add(new File(pro.sketchware.utility.SketchwarePaths.getRootPath(), "data/" + scId + "/files/java"));
            roots.add(new File(mysc, "gen"));
        } catch (Throwable ignored) {
        }
        try {
            roots.addAll(CodeAssistProject.get(scId, null).sourceRoots);
        } catch (Throwable ignored) {
        }
        List<File> result = new ArrayList<>();
        for (File root : roots) if (root.isDirectory()) result.add(root);
        return result;
    }

    // ------------------------------------------------------------------ the tabs

    private void rebuildRows() {
        List<Row> rows = new ArrayList<>();
        DebugSession s = session();
        String empty = null;
        switch (tab) {
            case TAB_VARIABLES:
                if (s == null || !s.isPaused()) empty = getString(R.string.debugger_variables_when_paused);
                else if (variablesLoading && variables.isEmpty()) empty = getString(R.string.debugger_loading);
                else {
                    JdwpDebugger.Frame f = s.selectedFrame();
                    if (f != null && "<init>".equals(f.methodName)) {
                        // stopped in the constructor: the fields only get their values as its lines run
                        Row note = new Row();
                        SpannableStringBuilder sb = new SpannableStringBuilder(getString(R.string.debugger_init_note));
                        sb.setSpan(new ForegroundColorSpan(secondary()), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        note.text = sb;
                        rows.add(note);
                    }
                    for (VarNode n : variables) addVariableRows(rows, n);
                }
                break;
            case TAB_FRAMES:
                if (s == null || !s.isPaused()) {
                    empty = getString(R.string.debugger_variables_when_paused);
                } else {
                    List<JdwpDebugger.Frame> frames = s.frames();
                    for (int i = 0; i < frames.size(); i++) {
                        JdwpDebugger.Frame f = frames.get(i);
                        Row r = new Row();
                        boolean own = findSource(f.sourcePath) != null;
                        SpannableStringBuilder sb = new SpannableStringBuilder();
                        int start = sb.length();
                        sb.append(f.methodName).append("()");
                        if (own) sb.setSpan(new StyleSpan(Typeface.BOLD), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.append("  ").append(DebugSession.place(f));
                        start = sb.length();
                        sb.append("\n").append(f.className);
                        sb.setSpan(new RelativeSizeSpan(0.8f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.setSpan(new ForegroundColorSpan(secondary()), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        r.text = sb;
                        r.selected = i == s.selectedFrameIndex();
                        int index = i;
                        r.click = () -> s.selectFrame(index);
                        rows.add(r);
                    }
                }
                break;
            case TAB_BREAKPOINTS: {
                Map<String, Set<Integer>> all = Breakpoints.get(this).of(scId);
                Set<String> verified = s != null && s.isConnected() ? s.verified() : null;
                for (Map.Entry<String, Set<Integer>> e : all.entrySet()) {
                    for (int line : e.getValue()) {
                        Row r = new Row();
                        SpannableStringBuilder sb = new SpannableStringBuilder();
                        String mark = verified == null ? "●" : verified.contains(e.getKey() + ":" + line) ? "●" : "○";
                        int start = sb.length();
                        sb.append(mark).append("  ");
                        sb.setSpan(new ForegroundColorSpan(0xFFE53935), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.append(BreakpointGutter.label(e.getKey(), line));
                        start = sb.length();
                        sb.append("\n").append(e.getKey());
                        sb.setSpan(new RelativeSizeSpan(0.8f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.setSpan(new ForegroundColorSpan(secondary()), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        r.text = sb;
                        String path = e.getKey().replace('.', '/') + ".java";
                        r.click = () -> showSource(path, line, null);
                        r.longClick = () -> Breakpoints.get(this).toggle(scId, e.getKey(), line);
                        rows.add(r);
                    }
                }
                if (rows.isEmpty()) empty = getString(R.string.debugger_no_breakpoints);
                break;
            }
            default: {
                List<String> lines = s == null ? new ArrayList<>() : s.console();
                for (String line : lines) {
                    Row r = new Row();
                    r.text = line;
                    r.mono = true;
                    r.longClick = () -> copy(line);
                    rows.add(r);
                }
                if (rows.isEmpty()) empty = getString(R.string.debugger_console_empty);
            }
        }
        adapter.rows = rows;
        adapter.notifyDataSetChanged();
        if (tab == TAB_CONSOLE && !rows.isEmpty()) binding.debugList.setSelection(rows.size() - 1);
        binding.debugEmpty.setVisibility(empty != null ? View.VISIBLE : View.GONE);
        binding.debugEmpty.setText(empty);
    }

    private void addVariableRows(List<Row> rows, VarNode n) {
        JdwpDebugger.Variable v = n.v;
        Row r = new Row();
        r.indent = v.depth;
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (v.kind == JdwpDebugger.Variable.NOTE) {
            sb.append(v.display);
            sb.setSpan(new ForegroundColorSpan(secondary()), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else {
            sb.append(v.expandable ? (n.expanded ? "▾ " : "▸ ") : "   ");
            int start = sb.length();
            sb.append(v.name);
            int color = v.kind == JdwpDebugger.Variable.EXCEPTION ? 0xFFE53935
                    : MaterialColors.getColor(binding.getRoot(), androidx.appcompat.R.attr.colorPrimary);
            sb.setSpan(new ForegroundColorSpan(color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(" = ").append(v.display);
            if (!v.type.isEmpty()) {
                start = sb.length();
                sb.append("   ").append(v.type);
                sb.setSpan(new RelativeSizeSpan(0.8f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(secondary()), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (n.loading) sb.append("  …");
            r.click = () -> toggle(n);
            r.longClick = () -> variableMenu(n);
        }
        r.text = sb;
        rows.add(r);
        if (n.expanded && n.children != null) for (VarNode c : n.children) addVariableRows(rows, c);
    }

    private void toggle(VarNode n) {
        if (!n.v.expandable) return;
        if (n.expanded) {
            n.expanded = false;
            rebuildRows();
            return;
        }
        n.expanded = true;
        if (n.children != null) {
            rebuildRows();
            return;
        }
        DebugSession s = session();
        if (s == null) return;
        n.loading = true;
        rebuildRows();
        Object key = variablesKey;
        s.children(n.v, list -> {
            n.loading = false;
            if (key != variablesKey) return;
            n.children = new ArrayList<>();
            for (JdwpDebugger.Variable c : list) n.children.add(new VarNode(c));
            rebuildRows();
        });
    }

    private void variableMenu(VarNode n) {
        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        options.add(getString(R.string.debugger_copy_value));
        actions.add(() -> copy(n.v.display));
        DebugSession s = session();
        if (s != null && s.isPaused() && n.v.isEditable()) {
            options.add(getString(R.string.debugger_set_value));
            actions.add(() -> setValueDialog(n));
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(n.v.name + " : " + n.v.type)
                .setItems(options.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void setValueDialog(VarNode n) {
        EditText input = new EditText(this);
        input.setSingleLine(!n.v.type.equals("String"));
        input.setText(n.v.display);
        input.setSelectAllOnFocus(true);
        FrameLayout box = new FrameLayout(this);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);
        box.addView(input);
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.debugger_set_value_title, n.v.name))
                .setView(box)
                .setPositiveButton(R.string.common_word_ok, (d, w) -> {
                    DebugSession s = session();
                    if (s == null) return;
                    s.setValue(n.v, input.getText().toString(), changed -> {
                        n.v = changed;
                        n.children = null;
                        n.expanded = false;
                        rebuildRows();
                    }, error -> SketchwareUtil.toastError(error));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("value", text));
        SketchwareUtil.toast(getString(R.string.debugger_copied));
    }

    private int secondary() {
        return MaterialColors.getColor(binding.getRoot(), com.google.android.material.R.attr.colorOnSurfaceVariant);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private final class RowAdapter extends BaseAdapter {
        List<Row> rows = new ArrayList<>();

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv = convertView instanceof TextView ? (TextView) convertView : new TextView(DebuggerActivity.this);
            Row r = rows.get(position);
            tv.setText(r.text);
            tv.setTextColor(MaterialColors.getColor(tv, com.google.android.material.R.attr.colorOnSurface));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, r.mono ? 12 : 14);
            tv.setTypeface(r.mono || tab == TAB_VARIABLES ? Typeface.MONOSPACE : Typeface.DEFAULT);
            tv.setPadding(dp(16) + dp(14) * r.indent, dp(r.mono ? 3 : 8), dp(16), dp(r.mono ? 3 : 8));
            tv.setBackgroundColor(r.selected
                    ? MaterialColors.getColor(tv, com.google.android.material.R.attr.colorSecondaryContainer)
                    : 0);
            tv.setTextIsSelectable(false);
            return tv;
        }
    }
}
