package com.besome.sketch.common;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.LinearLayout;
import android.widget.NumberPicker;

import com.besome.sketch.beans.SrcCodeBean;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.Map;

import a.a.a.ProjectBuilder;
import a.a.a.bB;
import a.a.a.jC;
import a.a.a.yq;
import a.a.a.yq.ExportType;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.SrcViewerBinding;
import pro.sketchware.flutter.FlutterProject;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * "Show Source Code": the generated files of the project in the CodeAssist editor (syntax
 * highlighting per file type, line numbers), one tab per file.
 */
public class SrcViewerActivity extends BaseAppCompatActivity {

    private static final int MENU_COPY = 1;
    private static final int MENU_FONT_SIZE = 2;
    private static final int MENU_WORD_WRAP = 3;
    /** Optional int extra: 1-based line of the "current" file to scroll to (build errors). */
    public static final String EXTRA_LINE = "line";
    private int pendingLine;

    private SrcViewerBinding binding;
    private String sc_id;
    private ArrayList<SrcCodeBean> sourceCodeBeans;

    private String currentFileName;
    private pro.sketchware.debugger.BreakpointGutter breakpointGutter;
    private int editorFontSize = 13;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = SrcViewerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        currentFileName = getIntent().hasExtra("current") ? getIntent().getStringExtra("current") : "";
        pendingLine = getIntent().getIntExtra(EXTRA_LINE, 0);
        if (currentFileName == null) currentFileName = "";
        sc_id = savedInstanceState != null ? savedInstanceState.getString("sc_id") : getIntent().getStringExtra("sc_id");

        binding.toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        setupMenu();
        UI.addSystemWindowInsetToPadding(binding.appBarLayout, true, true, true, false);
        UI.addSystemWindowInsetToMargin(binding.editor, true, false, true, true);

        configureEditor();

        binding.fileTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                showFile(tab.getPosition());
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });

        k(); // show loading

        new Thread(() -> {
            if (ProjectLanguage.isWeb(sc_id)) {
                /* Sketchware Arena: web project — the page, CSS and JavaScript of every screen */
                ArrayList<SrcCodeBean> beans = new ArrayList<>();
                try {
                    for (Map.Entry<String, String> file : pro.sketchware.web.WebProject.sources(sc_id).entrySet()) {
                        beans.add(new SrcCodeBean(file.getKey(), file.getValue()));
                    }
                } catch (Exception e) {
                    beans.add(new SrcCodeBean("main.html", "<!-- Couldn't generate the website: " + e + " -->"));
                }
                sourceCodeBeans = beans;
            } else if (ProjectLanguage.isFlutter(sc_id)) {
                /* Flutter project: the design converted to Dart (lib/main.dart) + pubspec.yaml */
                ArrayList<SrcCodeBean> beans = new ArrayList<>();
                try {
                    for (Map.Entry<String, String> file : FlutterProject.generateSources(sc_id).entrySet()) {
                        beans.add(new SrcCodeBean(file.getKey(), file.getValue()));
                    }
                } catch (Exception e) {
                    beans.add(new SrcCodeBean("main.dart", "// Couldn't generate the Flutter code:\n// " + e));
                }
                sourceCodeBeans = beans;
            } else {
                var yq = new yq(getBaseContext(), sc_id);
                var fileManager = jC.b(sc_id);
                var dataManager = jC.a(sc_id);
                var libraryManager = jC.c(sc_id);
                yq.a(libraryManager, fileManager, dataManager, ExportType.SOURCE_CODE_VIEWING);
                ProjectBuilder builder = new ProjectBuilder(this, yq);
                builder.buildBuiltInLibraryInformation();
                sourceCodeBeans = yq.a(fileManager, dataManager, builder.getBuiltInLibraryManager());
            }

            try {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    h(); // hide loading
                    if (sourceCodeBeans == null || sourceCodeBeans.isEmpty()) {
                        bB.b(getApplicationContext(), Helper.getResString(R.string.common_error_unknown), bB.TOAST_NORMAL).show();
                        return;
                    }
                    int selected = 0;
                    for (int i = 0; i < sourceCodeBeans.size(); i++) {
                        SrcCodeBean src = sourceCodeBeans.get(i);
                        binding.fileTabs.addTab(binding.fileTabs.newTab().setText(src.srcFileName), false);
                        if (src.srcFileName.equals(currentFileName)) selected = i;
                    }
                    TabLayout.Tab tab = binding.fileTabs.getTabAt(selected);
                    if (tab != null) tab.select();
                    showFile(selected);
                    int finalSelected = selected;
                    binding.fileTabs.post(() -> binding.fileTabs.setScrollPosition(finalSelected, 0f, true));
                });
            } catch (Exception ignored) {
                // May occur if the activity is killed
            }
        }).start();
    }

    private void setupMenu() {
        Menu menu = binding.toolbar.getMenu();
        menu.add(Menu.NONE, MENU_COPY, Menu.NONE, R.string.common_word_copy);
        menu.add(Menu.NONE, MENU_FONT_SIZE, Menu.NONE, R.string.compile_log_select_font_size)
                .setIcon(R.drawable.ic_mtrl_formattext)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_WORD_WRAP, Menu.NONE, R.string.common_word_word_wrap).setCheckable(true);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_COPY) {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText(currentFileName, binding.editor.getText().toString()));
                    SketchwareUtil.toast(getString(R.string.common_word_copy) + ": " + currentFileName);
                }
                return true;
            } else if (id == MENU_FONT_SIZE) {
                showChangeFontSizeDialog();
                return true;
            } else if (id == MENU_WORD_WRAP) {
                item.setChecked(!item.isChecked());
                binding.editor.setWordwrap(item.isChecked());
                return true;
            }
            return false;
        });
    }

    private void showFile(int position) {
        if (sourceCodeBeans == null || position < 0 || position >= sourceCodeBeans.size()) return;
        SrcCodeBean bean = sourceCodeBeans.get(position);
        currentFileName = bean.srcFileName;
        binding.toolbar.setSubtitle(currentFileName);
        loadLanguage();
        binding.editor.setText(bean.source);
        // debugger breakpoints in the generated code: tap a line number
        if (currentFileName.endsWith(".java") && sc_id != null) {
            if (breakpointGutter == null) {
                breakpointGutter = pro.sketchware.debugger.BreakpointGutter.attach(binding.editor, sc_id, currentFileName, false);
            } else {
                breakpointGutter.setFileName(currentFileName);
            }
        } else if (breakpointGutter != null) {
            breakpointGutter.setFileName("");
        }
        if (pendingLine > 0) {
            int line = pendingLine;
            pendingLine = 0;
            binding.editor.post(() -> {
                try {
                    int target = Math.min(line, binding.editor.getText().getLineCount()) - 1;
                    binding.editor.setSelection(Math.max(0, target), 0);
                } catch (Exception ignored) {
                }
            });
        }
    }

    private void configureEditor() {
        binding.editor.setTypefaceText(EditorUtils.getTypeface(this));
        binding.editor.setEditable(false);
        binding.editor.setTextSize(editorFontSize);
        binding.editor.setPinLineNumber(true);
        binding.editor.setLineNumberEnabled(true);
        loadLanguage();
    }

    /** CodeAssist language of the current file (highlighting; the viewer is read-only). */
    private void loadLanguage() {
        if (currentFileName.endsWith(".dart")) {
            EditorUtils.loadDartConfig(binding.editor);
        } else if (EditorUtils.isWebFile(currentFileName)) {
            EditorUtils.loadWebConfig(binding.editor, currentFileName);
        } else if (currentFileName.endsWith(".yaml")) {
            EditorUtils.loadPlainConfig(binding.editor);
        } else if (currentFileName.endsWith(".xml")) {
            EditorUtils.loadXmlConfig(binding.editor, sc_id, null);
        } else if (currentFileName.endsWith(".kt")) {
            EditorUtils.loadKotlinConfig(binding.editor, sc_id, null);
        } else {
            EditorUtils.loadJavaConfig(binding.editor, sc_id, null, false);
        }
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        outState.putString("sc_id", sc_id);
        super.onSaveInstanceState(outState);
    }

    private void showChangeFontSizeDialog() {
        NumberPicker picker = new NumberPicker(this);
        picker.setMinValue(8);
        picker.setMaxValue(30);
        picker.setWrapSelectorWheel(false);
        picker.setValue(editorFontSize);

        LinearLayout layout = new LinearLayout(this);
        layout.addView(picker, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.compile_log_select_font_size)
                .setIcon(R.drawable.ic_mtrl_formattext)
                .setView(layout)
                .setPositiveButton(R.string.src_viewer_apply, (dialog, which) -> {
                    editorFontSize = picker.getValue();
                    binding.editor.setTextSize(editorFontSize);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
