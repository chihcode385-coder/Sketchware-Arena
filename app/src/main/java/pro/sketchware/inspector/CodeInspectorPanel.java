package pro.sketchware.inspector;

import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ProjectFileBean;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import pro.sketchware.R;
import pro.sketchware.crash.CrashBlockResolver;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Code Inspector, the "Code" tab of the Layout Inspector:
 * <ul>
 *     <li>Element code: the events of the selected view as blocks, and the blocks of other events that use it;</li>
 *     <li>Live trace: the events that ran while you used the app, in order, with the blocks that ran or were skipped
 *     (debug builds record them, see {@link pro.sketchware.crash.BlockLineMap#enableTrace});</li>
 *     <li>a jump to the block in the logic editor, then Apply Changes sends the edit to the running app.</li>
 * </ul>
 */
final class CodeInspectorPanel {

    private static final long POLL_INTERVAL = 1500;
    private static final int MAX_SHOWN_RUNS = 120;

    private final AppCompatActivity activity;
    @Nullable
    private final String scId;
    private final String packageName;
    private final boolean system;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final NestedScrollView scroll;
    private final LinearLayout content;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private boolean destroyed;
    private boolean apkLoading;
    private String apkKey;
    private String apkApprovedClass;
    private boolean apkKotlin;
    private String apkError;
    private InstalledAppCode.Result apkCode;
    private List<CodeReferences.Match> apkMatches = new ArrayList<>();
    private int apkResource;

    private boolean visible;
    private boolean resumed;
    /** 0: element code, 1: live trace */
    private int mode;
    @Nullable
    private LayoutInspector.Snapshot snapshot;
    @Nullable
    private LayoutInspector.Node node;
    /** a block was opened in the editor: offer Apply Changes */
    private boolean edited;

    @Nullable
    private BlockTrace trace;
    private boolean recording;
    private boolean fetching;
    private long since = -1;
    private long recordStart;
    @Nullable
    private String traceStatus;
    private boolean onlySelected;
    private final List<BlockTrace.Run> runs = new ArrayList<>();
    private final BlockTrace.Grouper grouper = new BlockTrace.Grouper();
    private final Set<BlockTrace.Run> expanded = new HashSet<>();
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!recording) return;
            if (resumed) fetch();
            handler.postDelayed(this, POLL_INTERVAL);
        }
    };

    CodeInspectorPanel(AppCompatActivity activity, @Nullable String scId, @Nullable String packageName, boolean system) {
        this.activity = activity;
        this.scId = scId;
        this.packageName = packageName == null ? "" : packageName;
        this.system = system;
        scroll = new NestedScrollView(activity);
        scroll.setFillViewport(true);
        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(8), dp(12), dp(24));
        scroll.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.setVisibility(View.GONE);
    }

    View view() {
        return scroll;
    }

    private boolean projectMode() {
        return !system && scId != null;
    }

    void setVisible(boolean show) {
        visible = show;
        scroll.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) rebuild();
    }

    void update(@Nullable LayoutInspector.Snapshot snapshot, @Nullable LayoutInspector.Node node) {
        boolean sameNode = node != null && this.node != null && node.hash == this.node.hash
                && snapshot != null && this.snapshot != null && snapshot.activity.equals(this.snapshot.activity);
        this.snapshot = snapshot;
        this.node = node;
        if (!visible) return;
        if (mode == 0 && !sameNode || mode == 1 && onlySelected || mode == 0 && node == null) rebuild();
    }

    void onResume() {
        resumed = true;
        if (recording) fetch();
        // back from the logic editor: the blocks may have changed
        if (visible) rebuild();
    }

    void onPause() {
        resumed = false;
    }

    void destroy() {
        destroyed = true;
        recording = false;
        handler.removeCallbacksAndMessages(null);
    }

    // ------------------------------------------------------------------ building

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, activity.getResources().getDisplayMetrics());
    }

    private int color(int attr) {
        return MaterialColors.getColor(content, attr);
    }

    private TextView text(CharSequence value, float size, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        return view;
    }

    private TextView note(CharSequence value) {
        TextView view = text(value, 13, false);
        view.setAlpha(0.75f);
        view.setPadding(dp(4), dp(8), dp(4), dp(8));
        return view;
    }

    private TextView header(CharSequence value) {
        TextView view = text(value, 14, true);
        view.setPadding(dp(4), dp(16), dp(4), dp(6));
        view.setTextColor(color(androidx.appcompat.R.attr.colorPrimary));
        return view;
    }

    private MaterialButton textButton(CharSequence label, View.OnClickListener click) {
        MaterialButton button = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(click);
        return button;
    }

    private MaterialButton outlinedButton(CharSequence label, View.OnClickListener click) {
        MaterialButton button = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(click);
        return button;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(6), dp(10), dp(8));
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(12));
        background.setColor(color(com.google.android.material.R.attr.colorSurfaceContainer));
        card.setBackground(background);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        card.setLayoutParams(lp);
        return card;
    }

    private void rebuild() {
        int y = scroll.getScrollY();
        content.removeAllViews();
        if (projectMode()) addModeSwitch();
        else mode = 0;
        if (edited && projectMode()) addApplyCard();
        if (mode == 0) {
            buildElementCode();
        } else {
            buildTrace();
        }
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void addModeSwitch() {
        MaterialButtonToggleGroup group = new MaterialButtonToggleGroup(activity);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        MaterialButton element = outlinedButton(activity.getString(R.string.code_inspector_element), null);
        MaterialButton live = outlinedButton(activity.getString(R.string.code_inspector_trace)
                + (recording ? "  ●" : ""), null);
        element.setId(View.generateViewId());
        live.setId(View.generateViewId());
        group.addView(element, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        group.addView(live, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        group.check(mode == 0 ? element.getId() : live.getId());
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            int wanted = id == element.getId() ? 0 : 1;
            if (wanted == mode) return;
            mode = wanted;
            handler.post(this::rebuild);
        });
        content.addView(group, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addApplyCard() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        TextView hint = text(activity.getString(R.string.code_inspector_apply_hint), 13, false);
        card.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton apply = new MaterialButton(activity);
        apply.setText(R.string.code_inspector_apply);
        apply.setAllCaps(false);
        apply.setOnClickListener(v -> applyChanges());
        card.addView(apply);
        content.addView(card);
    }

    // ------------------------------------------------------------------ element code

    private void buildElementCode() {
        if (!projectMode()) {
            buildInstalledCode();
            return;
        }
        if (node == null) {
            content.addView(note(activity.getString(R.string.code_inspector_pick)));
            return;
        }
        content.addView(header(node.simpleName() + (node.id != null ? "  #" + node.id : "")));
        if (node.id == null) {
            content.addView(note(activity.getString(R.string.code_inspector_no_id)));
            return;
        }
        ProjectFileBean screen = snapshot == null ? null : CodeIndex.screenOf(scId, snapshot.activity);
        if (screen == null) {
            content.addView(note(activity.getString(R.string.code_inspector_no_screen,
                    snapshot == null ? "?" : snapshot.activity)));
            return;
        }
        content.addView(note(pro.sketchware.project.ProjectLanguage.getSourceFileName(scId, screen.getJavaName())));
        CodeIndex.Result result;
        try {
            result = CodeIndex.find(scId, screen, node.id);
        } catch (Throwable t) {
            content.addView(note(String.valueOf(t)));
            return;
        }
        content.addView(note(pro.sketchware.project.ProjectLanguage.getSourceFileName(scId, screen.getJavaName())));
        if (trace == null) trace = BlockTrace.load(scId);
        if (result.events.isEmpty()) {
            content.addView(note(activity.getString(R.string.code_inspector_no_events, node.id)));
        }
        for (CodeIndex.EventCode event : result.events) addEventCard(event);
        if (!result.usages.isEmpty()) {
            content.addView(header(activity.getString(R.string.code_inspector_used_in, node.id, result.usages.size())));
            for (CodeIndex.Usage usage : result.usages) addUsageCard(usage);
        }
    }

    private void buildInstalledCode() {
        String component = snapshot == null ? "" : snapshot.activity;
        int slash = component.indexOf('/');
        String pkg = slash > 0 ? component.substring(0, slash) : packageName;
        int title = pkg.indexOf(" · ");
        if (title > 0) pkg = pkg.substring(0, title);
        String cls = slash > 0 ? component.substring(slash + 1) : "";
        if (cls.startsWith(".")) cls = pkg + cls;
        // Project-agent snapshots already supply a fully-qualified activity; accessibility titles do not.
        if (cls.isEmpty() && !system && component.startsWith(pkg + ".")) cls = component;
        content.addView(header(activity.getString(R.string.code_apk_activity, cls.isEmpty() ? "?" : cls)));
        if (node != null) {
            content.addView(note(activity.getString(R.string.code_inspector_class, node.className)));
            content.addView(note("id: " + (node.attribute("id") == null ? String.valueOf(node.id) : node.attribute("id"))));
        }
        content.addView(note(activity.getString(R.string.code_apk_disclaimer)));
        if (cls.isEmpty()) {
            content.addView(note(activity.getString(R.string.code_apk_unknown)));
            return;
        }
        MaterialButtonToggleGroup language = new MaterialButtonToggleGroup(activity);
        language.setSingleSelection(true);
        language.setSelectionRequired(true);
        MaterialButton javaOption = outlinedButton("Java", null);
        MaterialButton kotlin = outlinedButton(activity.getString(R.string.code_apk_kotlin), null);
        javaOption.setId(View.generateViewId());
        kotlin.setId(View.generateViewId());
        language.addView(javaOption, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        language.addView(kotlin, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        language.check(apkKotlin ? kotlin.getId() : javaOption.getId());
        language.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            boolean selected = id == kotlin.getId();
            if (selected == apkKotlin) return;
            apkKotlin = selected;
            handler.post(this::rebuild);
        });
        content.addView(language);
        if (apkKotlin) content.addView(note(activity.getString(R.string.code_apk_kotlin_note)));
        content.addView(note(activity.getString(R.string.code_apk_binding_note)));
        String approved = pkg + "/" + cls;
        if (!approved.equals(apkApprovedClass)) {
            content.addView(note(activity.getString(R.string.code_apk_memory_note)));
            content.addView(textButton(activity.getString(R.string.code_apk_load), v -> {
                apkApprovedClass = approved;
                rebuild();
            }));
            return;
        }
        String key = pkg + "/" + cls + "|" + apkKotlin + "|" + (node == null ? "" : node.attribute("id")) + "|" + (node == null ? "" : node.id);
        if (!key.equals(apkKey) && !apkLoading) {
            apkKey = key;
            apkCode = null;
            apkError = null;
            apkMatches = new ArrayList<>();
            apkLoading = true;
            android.content.Context app = activity.getApplicationContext();
            String selectedPkg = pkg;
            String selectedClass = cls;
            boolean selectedKotlin = apkKotlin;
            LayoutInspector.Node selectedNode = node;
            InstalledAppCode.WORKER.execute(() -> {
                InstalledAppCode.Result result = null;
                String error = null;
                int resource = 0;
                List<CodeReferences.Match> matches = new ArrayList<>();
                try {
                    resource = selectedNode == null ? 0 : InstalledAppCode.resourceId(app, selectedPkg, selectedNode);
                    result = InstalledAppCode.load(app, selectedPkg, selectedClass, selectedKotlin);
                    if (selectedNode != null) matches = CodeReferences.find(result.code, selectedNode.id, resource);
                } catch (Exception | LinkageError | OutOfMemoryError t) {
                    error = t instanceof OutOfMemoryError ? "Not enough memory to index this APK" : String.valueOf(t.getMessage());
                }
                final InstalledAppCode.Result loaded = result;
                final String failure = error;
                final int resolved = resource;
                final List<CodeReferences.Match> found = matches;
                handler.post(() -> {
                    if (destroyed || activity.isDestroyed()) return;
                    apkLoading = false;
                    apkCode = loaded;
                    apkError = failure;
                    apkResource = resolved;
                    apkMatches = found;
                    if (visible) rebuild(); // If selection changed while loading, request that selection now.
                });
            });
        }
        if (apkLoading || !key.equals(apkKey)) {
            content.addView(note(activity.getString(R.string.code_apk_loading)));
            return;
        }
        if (apkError != null) {
            content.addView(note(activity.getString(R.string.code_apk_failed, apkError)));
            content.addView(textButton(activity.getString(R.string.code_apk_retry), v -> { apkKey = null; rebuild(); }));
            return;
        }
        if (apkCode == null) return;
        String className = cls;
        String query = CodeReferences.query(apkCode.code, node == null ? null : node.id, apkResource);
        java.io.File file = apkCode.file;
        content.addView(textButton(activity.getString(R.string.code_apk_full), v -> openClass(file, className, query, 1)));
        String simple = cls.substring(cls.lastIndexOf('.') + 1);
        if (simple.length() <= 2) content.addView(note(activity.getString(R.string.code_apk_obfuscated)));
        if (node != null && apkResource == 0 && node.id != null
                && node.id.matches("[a-zA-Z_][a-zA-Z_0-9]*"))
            content.addView(note(activity.getString(R.string.code_apk_no_id)));
        if (node == null) {
            content.addView(note(activity.getString(R.string.code_apk_pick)));
        } else if (node.id == null || apkResource == 0 && !node.id.matches("[a-zA-Z_][a-zA-Z_0-9]*")) {
            content.addView(note(activity.getString(R.string.code_apk_no_id)));
        } else if (apkMatches.isEmpty()) {
            content.addView(note(activity.getString(R.string.code_apk_no_refs)));
        } else {
            content.addView(header(activity.getString(R.string.code_apk_refs)));
            for (CodeReferences.Match match : apkMatches) {
                LinearLayout card = card();
                TextView code = text(match.excerpt, 12, false);
                code.setTypeface(Typeface.MONOSPACE);
                code.setTextIsSelectable(true);
                // Highlight exact id occurrences. The arrow also marks related listener registrations.
                android.text.SpannableString highlighted = new android.text.SpannableString(match.excerpt);
                java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(query).matcher(match.excerpt);
                while (matcher.find()) highlighted.setSpan(new android.text.style.BackgroundColorSpan(0x4466bbff),
                        matcher.start(), matcher.end(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                code.setText(highlighted);
                card.addView(code);
                card.addView(textButton(activity.getString(R.string.code_apk_at_line, match.line),
                        v -> openClass(file, className, query, match.line)));
                content.addView(card);
            }
        }
    }

    private void openClass(java.io.File file, String cls, String query, int line) {
        Intent intent = new Intent(activity, DecompiledClassActivity.class);
        intent.putExtra("path", file.getAbsolutePath());
        intent.putExtra("class", cls);
        intent.putExtra("query", query);
        intent.putExtra("line", line);
        String component = snapshot == null ? "" : snapshot.activity;
        int slash = component.indexOf('/');
        intent.putExtra("package", slash > 0 ? component.substring(0, slash) : packageName);
        intent.putExtra("resource_name", node == null ? null : node.id);
        intent.putExtra("resource_id", apkResource);
        activity.startActivity(intent);
    }

    @Nullable
    private BlockTrace.Run lastRun(String javaName, String target, String event) {
        for (int i = runs.size() - 1; i >= 0; i--) {
            BlockTrace.Run run = runs.get(i);
            if (run.javaName().equals(javaName) && run.target().equals(target) && run.event().equals(event)) return run;
        }
        return null;
    }

    private void addEventCard(CodeIndex.EventCode event) {
        LinearLayout card = card();
        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(CodeIndex.eventLabel(event.target, event.event), 15, true);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        String firstBlock = event.blocks.isEmpty() ? null : event.blocks.get(0).id;
        top.addView(textButton(activity.getString(R.string.code_inspector_open),
                v -> jump(event.screen.getJavaName(), event.target, event.event, firstBlock, null)));
        card.addView(top);
        card.addView(note(pro.sketchware.project.ProjectLanguage.getSourceFileName(scId, event.screen.getJavaName())
                + " · " + CodeIndex.eventLabel(event.target, event.event)));
        BlockTrace.Run run = lastRun(event.screen.getJavaName(), event.target, event.event);
        Set<String> skipped = null;
        if (run != null && trace != null) {
            skipped = trace.skipped(run);
            TextView info = text(activity.getString(R.string.code_inspector_last_run, clock.format(new Date(run.start())),
                    run.ran.size(), skipped.size()), 12, false);
            info.setAlpha(0.8f);
            card.addView(info);
        }
        if (event.blocks.isEmpty()) {
            card.addView(note(activity.getString(R.string.code_inspector_empty_event)));
        } else {
            card.addView(BlockCanvas.chain(activity, event.blocks, skipped));
        }
        content.addView(card);
    }

    private void addUsageCard(CodeIndex.Usage usage) {
        LinearLayout card = card();
        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(activity.getString(R.string.code_inspector_in_event,
                CodeIndex.eventLabel(usage.event.target, usage.event.event)), 13, true);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(textButton(activity.getString(R.string.code_inspector_open), v -> jump(usage.event.screen.getJavaName(),
                usage.event.target, usage.event.event, usage.block.id, null)));
        card.addView(top);
        card.addView(BlockCanvas.single(activity, usage.event.blocks, usage.block.id));
        content.addView(card);
    }

    // ------------------------------------------------------------------ live trace

    private void buildTrace() {
        if (!projectMode()) {
            content.addView(note(activity.getString(R.string.code_inspector_other_apps)));
            return;
        }
        trace = BlockTrace.load(scId);
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        MaterialButton record = new MaterialButton(activity);
        record.setAllCaps(false);
        record.setText(recording ? R.string.code_trace_stop : R.string.code_trace_record);
        record.setOnClickListener(v -> {
            if (recording) stopRecording();
            else startRecording();
        });
        buttons.addView(record);
        buttons.addView(textButton(activity.getString(R.string.code_trace_clear), v -> {
            runs.clear();
            expanded.clear();
            grouper.reset();
            recordStart = System.currentTimeMillis();
            rebuild();
        }));
        buttons.addView(textButton(activity.getString(R.string.code_trace_open_app), v -> openApp()));
        content.addView(buttons);

        MaterialSwitch enabled = new MaterialSwitch(activity);
        enabled.setText(R.string.code_trace_switch);
        enabled.setChecked(LayoutInspector.isTraceEnabled(activity, scId));
        enabled.setOnCheckedChangeListener((b, checked) -> {
            LayoutInspector.setTraceEnabled(activity, scId, checked);
            SketchwareUtil.toast(activity.getString(R.string.code_trace_switch_note));
        });
        content.addView(enabled);

        if (trace == null) {
            content.addView(note(activity.getString(LayoutInspector.isTraceEnabled(activity, scId)
                    ? R.string.code_trace_no_map : R.string.code_trace_off)));
            return;
        }
        if (traceStatus != null) {
            TextView status = note(traceStatus);
            status.setTextColor(color(androidx.appcompat.R.attr.colorError));
            status.setAlpha(1f);
            content.addView(status);
        }
        if (recording) {
            content.addView(note(activity.getString(R.string.code_trace_recording, runs.size())));
        } else if (runs.isEmpty()) {
            content.addView(note(activity.getString(R.string.code_trace_idle)));
        }
        String filter = node != null ? node.id : null;
        if (filter != null) {
            MaterialCheckBox only = new MaterialCheckBox(activity);
            only.setText(activity.getString(R.string.code_trace_only, filter));
            only.setChecked(onlySelected);
            only.setOnCheckedChangeListener((b, checked) -> {
                onlySelected = checked;
                handler.post(this::rebuild);
            });
            content.addView(only);
        }
        int shown = 0;
        for (int i = runs.size() - 1; i >= 0 && shown < MAX_SHOWN_RUNS; i--) {
            BlockTrace.Run run = runs.get(i);
            if (onlySelected && filter != null && !CodeIndex.isOwnTarget(run.target(), filter) && !mentions(run, filter)) continue;
            addRunCard(run);
            shown++;
        }
        if (shown == 0 && !runs.isEmpty()) content.addView(note(activity.getString(R.string.code_trace_none)));
        if (shown == 0 && runs.isEmpty() && recording) content.addView(note(activity.getString(R.string.code_trace_none)));
    }

    private static boolean mentions(BlockTrace.Run run, String id) {
        java.util.regex.Pattern word = java.util.regex.Pattern.compile("(?<![A-Za-z0-9_$])"
                + java.util.regex.Pattern.quote(id) + "(?![A-Za-z0-9_$])");
        for (BlockTrace.Entry e : run.entries) if (word.matcher(e.text).find()) return true;
        return false;
    }

    private void addRunCard(BlockTrace.Run run) {
        LinearLayout card = card();
        boolean open = expanded.contains(run);
        Set<String> skipped = trace != null ? trace.skipped(run) : new HashSet<>();
        long offset = run.start() - recordStart;
        String when = clock.format(new Date(run.start())) + (recordStart > 0 && offset >= 0
                ? String.format(Locale.US, "   +%.2fs", offset / 1000f) : "");
        TextView time = text(when, 11, false);
        time.setAlpha(0.7f);
        card.addView(time);
        String screen = run.javaName().replace(".java", "");
        TextView title = text((open ? "▾ " : "▸ ") + CodeIndex.eventLabel(run.target(), run.event()) + "   · " + screen, 15, true);
        card.addView(title);
        TextView summary = text(activity.getString(R.string.code_trace_run_summary, run.ran.size(), skipped.size()), 12, false);
        summary.setAlpha(0.8f);
        card.addView(summary);
        card.setOnClickListener(v -> {
            if (!expanded.remove(run)) expanded.add(run);
            rebuild();
        });
        if (open) {
            ArrayList<BlockBean> blocks = CodeIndex.blocks(scId, run.javaName(), run.target(), run.event());
            if (!blocks.isEmpty()) card.addView(BlockCanvas.chain(activity, blocks, skipped));
            StringBuilder order = new StringBuilder(activity.getString(R.string.code_trace_ran_order));
            int n = 0;
            for (BlockTrace.Entry e : run.entries) {
                if (++n > 40) {
                    order.append("\n…");
                    break;
                }
                order.append('\n').append(n).append(". ").append(e.text);
            }
            TextView list = text(order, 12, false);
            list.setTypeface(Typeface.MONOSPACE);
            list.setPadding(0, dp(6), 0, 0);
            card.addView(list);
            BlockTrace.Entry last = run.last();
            card.addView(textButton(activity.getString(R.string.code_inspector_open), v -> jump(run.javaName(), run.target(),
                    run.event(), last.blockId, activity.getString(R.string.code_trace_ran_last, last.text))));
        }
        content.addView(card);
    }

    private void startRecording() {
        if (fetching) return;
        fetching = true;
        traceStatus = null;
        LayoutInspector.trace(activity, packageName, -1, new LayoutInspector.TraceCallback() {
            @Override
            public void onTrace(JSONObject answer) {
                fetching = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (!checkBuild(answer)) {
                    rebuild();
                    return;
                }
                since = answer.optLong("count");
                recordStart = System.currentTimeMillis();
                runs.clear();
                expanded.clear();
                grouper.reset();
                recording = true;
                handler.removeCallbacks(poll);
                handler.postDelayed(poll, POLL_INTERVAL);
                SketchwareUtil.toast(activity.getString(R.string.code_trace_started));
                rebuild();
            }

            @Override
            public void onError(@Nullable String message, boolean noAgent) {
                fetching = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                traceStatus = noAgent ? activity.getString(R.string.code_trace_no_agent)
                        : activity.getString(R.string.code_trace_error, message);
                rebuild();
            }
        });
    }

    private void stopRecording() {
        fetch();
        recording = false;
        handler.removeCallbacks(poll);
        rebuild();
    }

    /** @return false (and a status) if the running app has no trace or is from another build */
    private boolean checkBuild(JSONObject answer) {
        trace = BlockTrace.load(scId);
        if (answer.optBoolean("missing")) {
            traceStatus = activity.getString(R.string.code_trace_missing);
            return false;
        }
        if (trace == null || answer.optLong("token") != trace.token) {
            traceStatus = activity.getString(R.string.code_trace_other_build);
            return false;
        }
        traceStatus = null;
        return true;
    }

    private void fetch() {
        if (fetching || since < 0) return;
        fetching = true;
        LayoutInspector.trace(activity, packageName, since, new LayoutInspector.TraceCallback() {
            @Override
            public void onTrace(JSONObject answer) {
                fetching = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (!checkBuild(answer)) {
                    // the app was built again / replaced: start over with the new build
                    since = -1;
                    recording = false;
                    handler.removeCallbacks(poll);
                    if (visible) rebuild();
                    return;
                }
                long first = answer.optLong("first");
                if (since < first) traceStatus = activity.getString(R.string.code_trace_lost);
                JSONArray entries = answer.optJSONArray("entries");
                int added = 0;
                if (entries != null && trace != null) {
                    for (int i = 0; i < entries.length(); i++) {
                        JSONArray e = entries.optJSONArray(i);
                        if (e == null) continue;
                        BlockTrace.Entry entry = trace.decode(e.optInt(1), e.optLong(0), e.optLong(2));
                        if (entry == null) continue;
                        grouper.add(entry, runs);
                        added++;
                    }
                }
                since = Math.max(since, answer.optLong("count"));
                if (added > 0 && visible && resumed) rebuild();
            }

            @Override
            public void onError(@Nullable String message, boolean noAgent) {
                fetching = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                // the app was closed: keep what was recorded
                traceStatus = noAgent ? activity.getString(R.string.code_trace_no_agent)
                        : activity.getString(R.string.code_trace_error, message);
                if (visible && resumed) rebuild();
            }
        });
    }

    // ------------------------------------------------------------------ jump & apply

    private void jump(String javaName, String target, String event, @Nullable String blockId, @Nullable String message) {
        ProjectFileBean file = CodeIndex.screenByJava(scId, javaName);
        if (file == null) {
            SketchwareUtil.toastError(activity.getString(R.string.code_inspector_no_screen, javaName));
            return;
        }
        Intent intent = new Intent(activity, com.besome.sketch.editor.LogicEditorActivity.class);
        intent.putExtra("sc_id", scId);
        intent.putExtra("id", target);
        intent.putExtra("event", event);
        intent.putExtra("project_file", file);
        intent.putExtra("event_text", CrashBlockResolver.describeEvent(target, event));
        if (blockId != null) {
            intent.putExtra(com.besome.sketch.editor.LogicEditorActivity.EXTRA_HIGHLIGHT_BLOCK, blockId);
            intent.putExtra(com.besome.sketch.editor.LogicEditorActivity.EXTRA_HIGHLIGHT_MESSAGE,
                    message != null ? message : activity.getString(R.string.code_inspector_from));
        }
        edited = true;
        activity.startActivity(intent);
    }

    private void applyChanges() {
        edited = false;
        Intent intent = new Intent(activity, com.besome.sketch.design.DesignActivity.class)
                .putExtra("sc_id", scId)
                .putExtra(com.besome.sketch.design.DesignActivity.EXTRA_APPLY_CHANGES, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        activity.startActivity(intent);
    }

    private void openApp() {
        Intent launch = activity.getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) {
            SketchwareUtil.toastError(activity.getString(R.string.inspector_not_installed));
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(launch);
    }
}
