package com.besome.sketch.design;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.util.Pair;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.EventBean;
import com.besome.sketch.beans.HistoryViewBean;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.MapUtils;
import a.a.a.Ox;
import a.a.a.cC;
import a.a.a.eC;
import a.a.a.jC;
import a.a.a.lC;
import a.a.a.yq;
import io.github.rosemoe.sora.widget.CodeEditor;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.editor.diagnostics.EditorDiagnostics;
import pro.sketchware.importer.CodeImportSheet;
import pro.sketchware.importer.JavaLogicConverter;
import pro.sketchware.importer.LayoutXmlConverter;
import pro.sketchware.importer.SourceActivityConverter;
import pro.sketchware.managers.inject.InjectRootLayoutManager;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.tools.ViewBeanParser;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;
import pro.sketchware.utility.relativelayout.CircularDependencyDetector;

/**
 * Sketchware Arena — "Code mode" (Run options → Code mode): the Design screen becomes two code editors.
 * <ul>
 *     <li>View tab → the screen's layout as XML (the Designer's own XML, edited like the XML editor);</li>
 *     <li>Logic tab → the screen's generated Java (or Kotlin) source, converted back into blocks;</li>
 *     <li>the Components tab is hidden (components come from the code: {@code new Intent()}, {@code SharedPreferences}…).</li>
 * </ul>
 * Choosing the option again (or Back) converts the edited code into views and blocks and shows the Designer again.
 * Only edited code is converted: untouched code never changes the project (no lossy round trip).
 * The Designer's tabs stay alive behind the editors (they are only hidden), so nothing else in DesignActivity changes.
 */
final class CodeModeController {

    interface Host {
        /** Called on the UI thread after views / blocks were replaced: the Designer must reload them. */
        void onCodeApplied(boolean viewsChanged, boolean logicChanged);

        /** The progress dialog of the Design screen. */
        void showProgress(boolean show);
    }

    private static final Pattern CLASS_NAME = Pattern.compile("\\bclass\\s+(\\w+)");

    private final Activity activity;
    private final String scId;
    private final Host host;
    private final TabLayout designTabs;
    private final View pager;
    private final ViewGroup coordinator;

    private boolean active;
    @Nullable
    private ProjectFileBean file;
    @Nullable
    private TabLayout codeTabs;
    @Nullable
    private FrameLayout overlay;
    @Nullable
    private CodeEditor xmlEditor;
    @Nullable
    private CodeEditor javaEditor;
    @Nullable
    private View xmlPanel;
    @Nullable
    private View javaPanel;
    /** The code as generated (or last applied): only a different text is converted. */
    private String xmlBaseline = "";
    private String javaBaseline = "";
    private boolean kotlin;
    private int selectedTab;

    CodeModeController(Activity activity, String scId, Host host, TabLayout designTabs, View pager, ViewGroup coordinator) {
        this.activity = activity;
        this.scId = scId;
        this.host = host;
        this.designTabs = designTabs;
        this.pager = pager;
        this.coordinator = coordinator;
    }

    boolean isActive() {
        return active;
    }

    /** The code differs from what was generated / last converted. */
    boolean hasEdits() {
        if (!active || file == null || xmlEditor == null || javaEditor == null) return false;
        if (!xmlEditor.getText().toString().equals(xmlBaseline)) return true;
        return isActivity(file) && !javaEditor.getText().toString().equals(javaBaseline);
    }

    /** 0 = View (XML), 1 = Logic (Java) */
    int selectedTab() {
        return selectedTab;
    }

    @Nullable
    String currentFileLabel() {
        if (!active || file == null) return null;
        if (selectedTab == 0) return file.getXmlName();
        return isActivity(file) ? ProjectLanguage.getSourceFileName(scId, file.getJavaName()) : file.getXmlName();
    }

    // ------------------------------------------------------------------ enter / leave

    void enter(ProjectFileBean projectFile, yq project, int startTab) {
        if (active) return;
        if (ProjectLanguage.isFlutter(scId)) {
            SketchwareUtil.toast(activity.getString(R.string.code_mode_flutter));
            return;
        }
        if (ProjectLanguage.isWeb(scId)) {
            // Sketchware Arena: the code of a web screen is its JavaScript file
            pro.sketchware.web.WebFilesSheet.openJs(activity, scId,
                    projectFile == null || projectFile.fileName == null ? "main" : projectFile.fileName);
            return;
        }
        active = true;
        selectedTab = startTab == 1 ? 1 : 0;
        buildUi();
        load(projectFile, project);
    }

    /** Converts the edited code; on success the Designer comes back. */
    void leave(Runnable afterLeft) {
        if (!active) return;
        apply(() -> {
            tearDown();
            afterLeft.run();
        });
    }

    /** Leaves without converting (after a failed conversion the user chose to discard the edits). */
    void discard() {
        if (!active) return;
        tearDown();
        host.onCodeApplied(false, false);
    }

    /** The open screen changed (file selector): the edits of the previous one are converted first. */
    void switchFile(ProjectFileBean newFile, yq project) {
        if (!active || file == null || sameFile(file, newFile)) return;
        apply(() -> load(newFile, project));
    }

    private static boolean sameFile(ProjectFileBean a, ProjectFileBean b) {
        return a.getXmlName().equals(b.getXmlName()) && a.getJavaName().equals(b.getJavaName());
    }

    private static boolean isActivity(ProjectFileBean f) {
        return f.fileType == ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY;
    }

    // ------------------------------------------------------------------ UI

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.getResources().getDisplayMetrics());
    }

    private void buildUi() {
        ViewGroup tabsParent = (ViewGroup) designTabs.getParent();
        TabLayout tabs = new TabLayout(activity);
        tabs.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        tabs.addTab(tabs.newTab().setText(R.string.code_mode_tab_view));
        tabs.addTab(tabs.newTab().setText(ProjectLanguage.isKotlin(scId) ? R.string.code_mode_tab_logic_kotlin : R.string.code_mode_tab_logic));
        tabsParent.addView(tabs, tabsParent.indexOfChild(designTabs) + 1, designTabs.getLayoutParams());
        designTabs.setVisibility(View.GONE);
        codeTabs = tabs;

        FrameLayout box = new FrameLayout(activity);
        box.setBackgroundColor(ThemeUtils.getColor(activity, R.attr.colorSurface));
        box.setClickable(true);
        xmlEditor = newEditor();
        javaEditor = newEditor();
        TextView xmlStatus = newStatus();
        TextView javaStatus = newStatus();
        xmlPanel = panel(xmlEditor, xmlStatus);
        javaPanel = panel(javaEditor, javaStatus);
        box.addView(xmlPanel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        box.addView(javaPanel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        coordinator.addView(box, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = box;
        pager.setVisibility(View.INVISIBLE);
        box.getViewTreeObserver().addOnGlobalLayoutListener(keyboardWatcher);

        EditorUtils.loadXmlConfig(xmlEditor, scId, null);
        try {
            pro.sketchware.editor.diagnostics.XmlDiagnostics.attach(xmlEditor, xmlStatus);
        } catch (Throwable ignored) {
        }
        kotlin = ProjectLanguage.isKotlin(scId);
        if (kotlin) {
            EditorUtils.loadKotlinConfig(javaEditor, scId, null);
        } else {
            EditorUtils.loadJavaConfig(javaEditor, scId, null, false);
            try {
                pro.sketchware.editor.codeassist.java.JavaDiagnostics.attach(javaEditor, scId, null, false, javaStatus);
            } catch (Throwable ignored) {
            }
        }
        try {
            pro.sketchware.editor.codeassist.CodeAssistCompletion.attach(javaEditor);
        } catch (Throwable ignored) {
        }

        TabLayout.Tab tab = tabs.getTabAt(selectedTab);
        if (tab != null) tab.select();
        showTab(selectedTab);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab t) {
                showTab(t.getPosition());
            }

            @Override
            public void onTabUnselected(TabLayout.Tab t) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab t) {
            }
        });
    }

    private CodeEditor newEditor() {
        CodeEditor editor = new CodeEditor(activity);
        editor.setTypefaceText(EditorUtils.getTypeface(activity));
        EditorUtils.enableSoftKeyboard(editor);
        editor.setTextSize(14);
        return editor;
    }

    private TextView newStatus() {
        TextView status = new TextView(activity);
        status.setTextSize(12);
        status.setSingleLine(true);
        status.setPadding(dp(12), dp(4), dp(12), dp(4));
        return status;
    }

    private View panel(CodeEditor editor, TextView status) {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), 0, dp(4), 0);
        bar.setBackgroundColor(ThemeUtils.getColor(activity, R.attr.colorSurfaceContainer));
        TextView hint = new TextView(activity);
        hint.setText(R.string.code_mode_hint);
        hint.setTextSize(12);
        hint.setMaxLines(2);
        hint.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
        bar.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(iconButton(R.drawable.ic_mtrl_undo, R.string.common_word_undo, v -> editor.undo()));
        bar.addView(iconButton(R.drawable.ic_mtrl_redo, R.string.common_word_redo, v -> editor.redo()));
        bar.addView(iconButton(R.drawable.ic_mtrl_save, R.string.code_mode_apply, v -> apply(() ->
                SketchwareUtil.toast(activity.getString(R.string.code_mode_applied)))));
        column.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        column.addView(editor, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        column.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return column;
    }

    private ImageButton iconButton(int icon, int description, View.OnClickListener click) {
        ImageButton button = new ImageButton(activity);
        button.setImageResource(icon);
        button.setContentDescription(activity.getString(description));
        button.setImageTintList(ColorStateList.valueOf(ThemeUtils.getColor(activity, R.attr.colorOnSurfaceVariant)));
        TypedValue ripple = new TypedValue();
        activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        button.setBackgroundResource(ripple.resourceId);
        button.setOnClickListener(click);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return button;
    }

    private void showTab(int position) {
        selectedTab = position;
        if (xmlPanel != null) xmlPanel.setVisibility(position == 0 ? View.VISIBLE : View.GONE);
        if (javaPanel != null) javaPanel.setVisibility(position == 1 ? View.VISIBLE : View.GONE);
        if (activity instanceof DesignActivity design) design.onCodeModeTabChanged();
    }

    /**
     * The Design screen is edge-to-edge and doesn't resize for the keyboard: the editors get a bottom padding as tall
     * as the part of the keyboard that covers them, so the line being typed stays visible.
     */
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener keyboardWatcher = () -> {
        FrameLayout box = overlay;
        if (box == null) return;
        androidx.core.view.WindowInsetsCompat insets = androidx.core.view.ViewCompat.getRootWindowInsets(box);
        int ime = insets == null ? 0 : insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom;
        int pad = 0;
        if (ime > 0) {
            int[] location = new int[2];
            box.getLocationInWindow(location);
            int windowHeight = box.getRootView().getHeight();
            pad = Math.max(0, location[1] + box.getHeight() - (windowHeight - ime));
        }
        if (box.getPaddingBottom() != pad) box.setPadding(0, 0, 0, pad);
    };

    private void tearDown() {
        active = false;
        if (overlay != null) overlay.getViewTreeObserver().removeOnGlobalLayoutListener(keyboardWatcher);
        if (xmlEditor != null) EditorDiagnostics.detach(xmlEditor);
        if (javaEditor != null) EditorDiagnostics.detach(javaEditor);
        if (codeTabs != null && codeTabs.getParent() instanceof ViewGroup parent) parent.removeView(codeTabs);
        if (overlay != null && overlay.getParent() instanceof ViewGroup parent) parent.removeView(overlay);
        codeTabs = null;
        overlay = null;
        xmlEditor = null;
        javaEditor = null;
        xmlPanel = null;
        javaPanel = null;
        file = null;
        designTabs.setVisibility(View.VISIBLE);
        pager.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ load

    private void load(ProjectFileBean projectFile, yq project) {
        file = projectFile;
        host.showProgress(true);
        boolean screen = isActivity(projectFile);
        new Thread(() -> {
            String xml = "";
            String java = "";
            String error = null;
            try {
                eC dm = jC.a(scId);
                String xmlName = projectFile.getXmlName();
                Ox generator = new Ox(project.N, projectFile);
                generator.setExcludeAppCompat(true);
                ArrayList<ViewBean> views = dm.d(xmlName);
                generator.a(eC.a(views == null ? new ArrayList<>() : views), dm.h(xmlName));
                xml = generator.b();
                if (screen) {
                    String sourceName = ProjectLanguage.getSourceFileName(scId, projectFile.getJavaName());
                    java = new yq(activity.getApplicationContext(), scId).getFileSrc(sourceName, jC.b(scId), dm, jC.c(scId));
                }
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            String finalXml = xml == null ? "" : xml;
            String finalJava = java == null ? "" : java;
            String finalError = error;
            activity.runOnUiThread(() -> {
                host.showProgress(false);
                if (!active || activity.isFinishing() || file != projectFile) return;
                if (finalError != null) SketchwareUtil.toastError(activity.getString(R.string.code_mode_load_failed, finalError));
                xmlBaseline = finalXml;
                javaBaseline = screen ? finalJava : "";
                if (xmlEditor != null) xmlEditor.setText(finalXml);
                if (javaEditor != null) {
                    javaEditor.setText(screen ? finalJava : activity.getString(R.string.code_mode_no_logic));
                    javaEditor.setEditable(screen);
                }
                if (activity instanceof DesignActivity design) design.onCodeModeTabChanged();
            });
        }, "code-mode-load").start();
    }

    // ------------------------------------------------------------------ apply (code → views / blocks)

    /** The edits as a pending conversion (null fields = unchanged). */
    private static final class Pending {
        String xmlName;
        String javaName;
        ArrayList<ViewBean> views;
        Pair<String, Map<String, String>> root;
        JavaLogicConverter.Result logic;
        /** The unedited code converted the same way: what it has and the edited code hasn't was deleted by the user. */
        @Nullable
        JavaLogicConverter.Result baselineLogic;
        String xmlText;
        String javaText;
    }

    /** Converts the edited code into the project; {@code then} runs on success (or when nothing was edited). */
    void apply(Runnable then) {
        if (!active || file == null || xmlEditor == null || javaEditor == null) {
            then.run();
            return;
        }
        ProjectFileBean target = file;
        String xmlText = xmlEditor.getText().toString();
        String javaText = isActivity(target) ? javaEditor.getText().toString() : javaBaseline;
        boolean xmlEdited = !xmlText.equals(xmlBaseline);
        boolean javaEdited = isActivity(target) && !javaText.equals(javaBaseline);
        if (!xmlEdited && !javaEdited) {
            then.run();
            return;
        }
        host.showProgress(true);
        new Thread(() -> {
            Pending pending = new Pending();
            pending.xmlName = target.getXmlName();
            pending.javaName = target.getJavaName();
            String error = null;
            int errorTab = 0;
            try {
                if (xmlEdited) {
                    parseLayout(xmlText, pending);
                    pending.xmlText = xmlText;
                }
            } catch (Throwable t) {
                error = activity.getString(R.string.code_mode_xml_failed, message(t));
            }
            if (error == null && javaEdited) {
                try {
                    pending.logic = convertLogic(target, javaText, pending.views);
                    pending.javaText = javaText;
                    try {
                        pending.baselineLogic = convertLogic(target, javaBaseline, null);
                    } catch (Throwable ignored) {
                        // nothing is deleted then
                    }
                } catch (Throwable t) {
                    error = activity.getString(R.string.code_mode_java_failed, message(t));
                    errorTab = 1;
                }
            }
            String finalError = error;
            int finalErrorTab = errorTab;
            activity.runOnUiThread(() -> {
                host.showProgress(false);
                if (!active || activity.isFinishing()) return;
                if (finalError != null) {
                    showFailure(finalError, finalErrorTab);
                    return;
                }
                List<String> warnings = commit(pending);
                host.onCodeApplied(pending.views != null, pending.logic != null);
                if (!warnings.isEmpty()) showWarnings(warnings);
                then.run();
            });
        }, "code-mode-apply").start();
    }

    private static String message(Throwable t) {
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    /** Android XML → Designer views, validated like the XML editor's Save (ids, RelativeLayout cycles). */
    private void parseLayout(String xml, Pending pending) throws Exception {
        String source = xml;
        if (xml.contains("ConstraintLayout") || xml.contains("MotionLayout") || xml.contains("<layout")
                || xml.contains("<merge") || xml.contains("<fragment") || xml.contains("FragmentContainerView")
                || xml.contains("tools:")) {
            Set<String> drawables = new HashSet<>();
            try {
                for (String name : jC.d(scId).m()) drawables.add(name);
            } catch (Throwable ignored) {
            }
            source = new LayoutXmlConverter().withProjectDrawables(drawables).keepStringReferences().convert(xml).xml;
        }
        ViewBeanParser parser = new ViewBeanParser(source);
        parser.setSkipRoot(true);
        ArrayList<ViewBean> views = parser.parse();
        Pair<String, Map<String, String>> root = parser.getRootAttributes();
        if (root == null) throw new IllegalArgumentException(activity.getString(R.string.code_mode_no_root));
        Set<String> ids = new HashSet<>();
        for (ViewBean view : views) {
            if (!ids.add(view.id)) throw new IllegalArgumentException("duplicate android:id \"" + view.id + "\"");
        }
        for (ViewBean viewBean : views) {
            CircularDependencyDetector detector = new CircularDependencyDetector(views, viewBean);
            for (String attr : viewBean.parentAttributes.keySet()) {
                if (!detector.isLegalAttribute(viewBean.parentAttributes.get(attr), attr)) {
                    throw new IllegalArgumentException(Helper.getResString(R.string.view_code_editor_circular_dependency_found, viewBean.name));
                }
            }
        }
        pending.views = views;
        pending.root = root;
    }

    /** Java (or Kotlin) of the screen → blocks, the same converters as Code import. */
    private JavaLogicConverter.Result convertLogic(ProjectFileBean target, String source, @Nullable ArrayList<ViewBean> newViews) throws Exception {
        JavaLogicConverter.Context ctx = new JavaLogicConverter.Context();
        String javaName = target.getJavaName();
        ctx.activityName = javaName.endsWith(".java") ? javaName.substring(0, javaName.length() - 5) : javaName;
        String packageName = null;
        try {
            HashMap<String, Object> metadata = lC.b(scId);
            if (metadata != null) packageName = MapUtils.c(metadata, "my_sc_pkg_name");
        } catch (Throwable ignored) {
        }
        ctx.targetPackage = packageName == null || packageName.isEmpty() ? "com.my.newproject" : packageName;
        ctx.convertBlocks = true;
        ArrayList<ViewBean> views = newViews != null ? newViews : jC.a(scId).d(target.getXmlName());
        if (views != null) for (ViewBean view : views) ctx.views.put(view.id, view.type);
        try {
            for (ProjectFileBean f : jC.b(scId).b()) {
                String name = f.getJavaName();
                ctx.screenNames.add(name.endsWith(".java") ? name.substring(0, name.length() - 5) : name);
            }
        } catch (Throwable ignored) {
        }
        Matcher m = CLASS_NAME.matcher(source);
        String simpleName = m.find() ? m.group(1) : ctx.activityName;
        ctx.classRenames.put(simpleName, ctx.activityName);
        if (kotlin) {
            return new SourceActivityConverter(ctx, true).convert(source, simpleName);
        }
        try {
            return new JavaLogicConverter(ctx).convert(source, simpleName);
        } catch (JavaLogicConverter.ConversionException e) {
            // code the parser doesn't accept: keep it as source blocks instead of failing
            JavaLogicConverter.Result kept = new SourceActivityConverter(ctx, false).convert(source, simpleName);
            kept.warnings.add(0, activity.getString(R.string.code_mode_kept_as_source, String.valueOf(e.getMessage())));
            return kept;
        }
    }

    /** Writes the converted views / blocks into the project (UI thread). @return warnings to show */
    private List<String> commit(Pending p) {
        List<String> warnings = new ArrayList<>();
        eC dm = jC.a(scId);
        if (p.views != null) {
            new InjectRootLayoutManager(scId).set(p.xmlName, InjectRootLayoutManager.toRoot(p.root));
            HistoryViewBean bean = new HistoryViewBean();
            bean.actionOverride(p.views, dm.d(p.xmlName));
            var history = cC.c(scId);
            if (!history.c.containsKey(p.xmlName)) history.e(p.xmlName);
            history.a(p.xmlName);
            history.a(p.xmlName, bean);
            dm.c.put(p.xmlName, p.views);
            xmlBaseline = p.xmlText;
        }
        if (p.logic != null) {
            String jn = p.javaName;
            JavaLogicConverter.Result r = p.logic;
            /* Events / More Blocks the user deleted from the code are deleted from the blocks too. Only what the
             * converter found in the unedited code and not in the edited one: an event it can't read at all is
             * never touched. */
            Set<String> keptEvents = new HashSet<>();
            for (JavaLogicConverter.EventDef e : r.events) keptEvents.add(e.key());
            Set<String> deletedEvents = new HashSet<>();
            Set<String> deletedBlocks = new HashSet<>();
            if (p.baselineLogic != null) {
                for (JavaLogicConverter.EventDef e : p.baselineLogic.events) {
                    if (!keptEvents.contains(e.key())) deletedEvents.add(e.key());
                }
                Set<String> edited = new HashSet<>();
                for (JavaLogicConverter.MoreBlockDef mb : r.moreBlocks) edited.add(baseName(mb.name));
                for (JavaLogicConverter.MoreBlockDef mb : p.baselineLogic.moreBlocks) {
                    if (!edited.contains(baseName(mb.name))) deletedBlocks.add(baseName(mb.name));
                }
            }
            ArrayList<EventBean> events = dm.g(jn);
            if (events != null) {
                for (EventBean event : new ArrayList<>(events)) {
                    if (deletedEvents.contains(event.targetId + "_" + event.eventName)) {
                        dm.d(jn, event.targetId, event.eventName);
                        dm.k(jn, event.targetId + "_" + event.eventName);
                        warnings.add(activity.getString(R.string.code_mode_event_removed, event.targetId + " · " + event.eventName));
                    }
                }
            }
            ArrayList<Pair<String, String>> moreBlocks = dm.i(jn);
            if (moreBlocks != null) {
                for (Pair<String, String> mb : new ArrayList<>(moreBlocks)) {
                    if (deletedBlocks.contains(baseName(mb.first))) {
                        dm.n(jn, mb.first);
                        warnings.add(activity.getString(R.string.code_mode_moreblock_removed, baseName(mb.first)));
                    }
                }
            }
            CodeImportSheet.applyResult(dm, jn, onlyChanged(r, p.baselineLogic), true);
            if (r.initializeLogic.isEmpty() && p.baselineLogic != null && !p.baselineLogic.initializeLogic.isEmpty()) {
                dm.a(jn, "onCreate_initializeLogic", new ArrayList<>()); // the user emptied onCreate's logic
            }
            warnings.addAll(0, r.warnings);
            javaBaseline = p.javaText;
        }
        return warnings;
    }

    /**
     * Only the events / More Blocks / onCreate logic whose code was edited: the blocks of untouched ones stay exactly
     * as they are (a round trip through Java could change their shape).
     */
    private static JavaLogicConverter.Result onlyChanged(JavaLogicConverter.Result edited, @Nullable JavaLogicConverter.Result baseline) {
        if (baseline == null) return edited;
        Map<String, String> before = new HashMap<>();
        for (JavaLogicConverter.EventDef e : baseline.events) before.put("e:" + e.key(), signature(e.blocks));
        for (JavaLogicConverter.MoreBlockDef mb : baseline.moreBlocks) before.put("m:" + baseName(mb.name), mb.spec + "\n" + signature(mb.blocks));
        JavaLogicConverter.Result out = new JavaLogicConverter.Result();
        out.variables.addAll(edited.variables);
        out.lists.addAll(edited.lists);
        out.components.addAll(edited.components);
        out.warnings.addAll(edited.warnings);
        for (JavaLogicConverter.EventDef e : edited.events) {
            if (!signature(e.blocks).equals(before.get("e:" + e.key()))) out.events.add(e);
        }
        for (JavaLogicConverter.MoreBlockDef mb : edited.moreBlocks) {
            if (!(mb.spec + "\n" + signature(mb.blocks)).equals(before.get("m:" + baseName(mb.name)))) out.moreBlocks.add(mb);
        }
        if (!signature(edited.initializeLogic).equals(signature(baseline.initializeLogic))) {
            out.initializeLogic = edited.initializeLogic;
        }
        return out;
    }

    /** The shape of a block list without its ids (the converter numbers blocks in order, so ids shift). */
    private static String signature(@Nullable List<com.besome.sketch.beans.BlockBean> blocks) {
        if (blocks == null) return "";
        Map<String, Integer> index = new HashMap<>();
        int i = 0;
        for (com.besome.sketch.beans.BlockBean b : blocks) index.put(b.id, i++);
        StringBuilder sb = new StringBuilder();
        for (com.besome.sketch.beans.BlockBean b : blocks) {
            sb.append(b.opCode).append('|').append(b.spec).append('|').append(b.type).append('|').append(b.typeName)
                    .append('|').append(ref(index, b.nextBlock)).append('|').append(ref(index, b.subStack1))
                    .append('|').append(ref(index, b.subStack2));
            if (b.parameters != null) for (String param : b.parameters) {
                sb.append('|');
                if (param != null && param.startsWith("@") && index.containsKey(param.substring(1))) {
                    sb.append("@#").append(index.get(param.substring(1)));
                } else {
                    sb.append(param);
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String ref(Map<String, Integer> index, int id) {
        if (id < 0) return "-";
        Integer at = index.get(String.valueOf(id));
        return at == null ? "?" : String.valueOf(at);
    }

    private static String baseName(String moreBlockName) {
        int bracket = moreBlockName.indexOf('[');
        return bracket > 0 ? moreBlockName.substring(0, bracket) : moreBlockName;
    }

    private void showFailure(String error, int tab) {
        if (codeTabs != null) {
            TabLayout.Tab t = codeTabs.getTabAt(tab);
            if (t != null) t.select();
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.code_mode_failed_title)
                .setMessage(error)
                .setPositiveButton(R.string.code_mode_keep_editing, null)
                .setNegativeButton(R.string.code_mode_discard, (d, w) -> discard())
                .show();
    }

    private void showWarnings(List<String> warnings) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String w : warnings) {
            if (shown++ == 12) {
                sb.append("\n…");
                break;
            }
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("• ").append(w);
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.code_mode_applied)
                .setMessage(sb.toString())
                .setPositiveButton(R.string.common_word_ok, null)
                .show();
    }
}
