package com.besome.sketch.tools;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.PopupMenu;

import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.core.view.WindowInsetsCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

import mod.hey.studios.util.CompileLogHelper;
import mod.hey.studios.util.Helper;
import mod.jbk.diagnostic.CompileErrorSaver;
import mod.jbk.util.AddMarginOnApplyWindowInsetsListener;
import pro.sketchware.databinding.CompileLogBinding;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.R;
import pro.sketchware.errors.BuildErrorParser;
import pro.sketchware.errors.ErrorLocator;
import pro.sketchware.errors.ErrorNavigator;
import pro.sketchware.errors.ErrorTreeAdapter;

public class CompileLogActivity extends BaseAppCompatActivity {

    private static final String PREFERENCE_WRAPPED_TEXT = "wrapped_text";
    private static final String PREFERENCE_USE_MONOSPACED_FONT = "use_monospaced_font";
    private static final String PREFERENCE_FONT_SIZE = "font_size";
    private static final String PREFERENCE_RAW_LOG = "raw_log";
    private String scId;
    private ErrorTreeAdapter treeAdapter;
    private MenuItem viewModeItem;
    private CompileErrorSaver compileErrorSaver;
    private SharedPreferences logViewerPreferences;

    private CompileLogBinding binding;

    @SuppressLint("SetTextI18n")
    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = CompileLogBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.optionsLayout,
                new AddMarginOnApplyWindowInsetsListener(WindowInsetsCompat.Type.navigationBars(), WindowInsetsCompat.CONSUMED));

        logViewerPreferences = getPreferences(Context.MODE_PRIVATE);

        binding.topAppBar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        if (getIntent().getBooleanExtra("showingLastError", false)) {
            binding.topAppBar.setTitle(R.string.compile_log_last_compile_log);
        } else {
            binding.topAppBar.setTitle(R.string.common_word_compile_log);
        }

        String sc_id = getIntent().getStringExtra("sc_id");
        if (sc_id == null) {
            finish();
            return;
        }

        compileErrorSaver = new CompileErrorSaver(sc_id);
        scId = sc_id;
        treeAdapter = new ErrorTreeAdapter(new ErrorTreeAdapter.Listener() {
            @Override
            public void onOpen(ErrorTreeAdapter.Node node) {
                if (!ErrorNavigator.open(CompileLogActivity.this, scId, node.location, node.error)) {
                    showErrorDetails(node);
                }
            }

            @Override
            public void onLongPress(ErrorTreeAdapter.Node node) {
                if (node.isError()) showErrorDetails(node);
                else treeAdapter.setAllExpanded(!node.expanded);
            }
        });
        binding.errorTree.setLayoutManager(new LinearLayoutManager(this));
        binding.errorTree.setAdapter(treeAdapter);
        binding.aiFixButton.setOnClickListener(v -> startAiFix());

        if (compileErrorSaver.logFileExists()) {
            binding.clearButton.setOnClickListener(v -> {
                if (compileErrorSaver.logFileExists()) {
                    compileErrorSaver.deleteSavedLogs();
                    SketchwareUtil.toast(Helper.getResString(R.string.compile_log_compile_logs_cleared));
                } else {
                    SketchwareUtil.toast(Helper.getResString(R.string.compile_log_no_compile_logs_found));
                }

                setErrorText();
            });
        }

        final String wrapTextLabel = "Wrap text";
        final String monospacedFontLabel = "Monospaced font";
        final String fontSizeLabel = "Font size";

        PopupMenu options = new PopupMenu(this, binding.formatButton);
        options.getMenu().add(wrapTextLabel).setCheckable(true).setChecked(getWrappedTextPreference());
        options.getMenu().add(monospacedFontLabel).setCheckable(true).setChecked(getMonospacedFontPreference());
        options.getMenu().add(fontSizeLabel);

        options.setOnMenuItemClickListener(menuItem -> {
            switch (menuItem.getTitle().toString()) {
                case wrapTextLabel -> {
                    menuItem.setChecked(!menuItem.isChecked());
                    toggleWrapText(menuItem.isChecked());
                }
                case monospacedFontLabel -> {
                    menuItem.setChecked(!menuItem.isChecked());
                    toggleMonospacedText(menuItem.isChecked());
                }
                case fontSizeLabel -> changeFontSizeDialog();
                default -> {
                    return false;
                }
            }

            return true;
        });

        binding.formatButton.setOnClickListener(v -> options.show());

        MenuItem explainItem = binding.topAppBar.getMenu().add(Menu.NONE, 1, Menu.NONE, R.string.ai_explain_error)
                .setIcon(R.drawable.ic_mtrl_ai);
        explainItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        explainItem.setOnMenuItemClickListener(item -> {
                    String log = compileErrorSaver.getLogsFromFile();
                    if (log == null || log.trim().isEmpty()) {
                        SketchwareUtil.toast(Helper.getResString(R.string.compile_log_no_compile_logs_found));
                    } else {
                        pro.sketchware.ai.AiAssistant.explain(this, getString(R.string.ai_build_error), log, null);
                    }
                    return true;
                });

        /* Sketchware Arena: libraries for unresolved imports / duplicate classes between libraries */
        String buildLog = compileErrorSaver.getLogsFromFile();
        if (buildLog != null && scId != null && !pro.sketchware.libraries.LibraryTools.unresolvedNames(buildLog).isEmpty()) {
            binding.topAppBar.getMenu().add(Menu.NONE, 31, Menu.NONE, R.string.library_tools_missing)
                    .setOnMenuItemClickListener(item -> {
                        pro.sketchware.libraries.LibraryTools.findMissingLibraries(this, scId, buildLog);
                        return true;
                    });
        }
        if (buildLog != null && scId != null && pro.sketchware.libraries.LibraryTools.hasDuplicateClasses(buildLog)) {
            binding.topAppBar.getMenu().add(Menu.NONE, 32, Menu.NONE, R.string.library_tools_duplicates)
                    .setOnMenuItemClickListener(item -> {
                        pro.sketchware.libraries.LibraryTools.duplicates(this, scId, null);
                        return true;
                    });
        }

        viewModeItem = binding.topAppBar.getMenu().add(Menu.NONE, 2, Menu.NONE, R.string.error_tree_raw_log);
        viewModeItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        viewModeItem.setOnMenuItemClickListener(item -> {
            logViewerPreferences.edit().putBoolean(PREFERENCE_RAW_LOG, !isRawMode()).apply();
            setErrorText();
            return true;
        });
        binding.topAppBar.getMenu().add(Menu.NONE, 3, Menu.NONE, R.string.error_tree_expand_all).setOnMenuItemClickListener(item -> {
            treeAdapter.setAllExpanded(true);
            return true;
        });
        binding.topAppBar.getMenu().add(Menu.NONE, 4, Menu.NONE, R.string.error_tree_collapse_all).setOnMenuItemClickListener(item -> {
            treeAdapter.setAllExpanded(false);
            return true;
        });

        applyLogViewerPreferences();

        setErrorText();
    }

    private void setErrorText() {
        String error = compileErrorSaver.getLogsFromFile();
        if (error == null) {
            binding.noContentLayout.setVisibility(View.VISIBLE);
            binding.optionsLayout.setVisibility(View.GONE);
            return;
        }

        binding.optionsLayout.setVisibility(View.VISIBLE);
        binding.noContentLayout.setVisibility(View.GONE);

        binding.tvCompileLog.setText(CompileLogHelper.getColoredLogs(this, error));
        binding.tvCompileLog.setTextIsSelectable(true);

        boolean raw = isRawMode();
        binding.errVScroll.setVisibility(raw ? View.VISIBLE : View.GONE);
        binding.errorTree.setVisibility(raw ? View.GONE : View.VISIBLE);
        binding.formatButton.setVisibility(raw ? View.VISIBLE : View.GONE);
        if (viewModeItem != null) {
            viewModeItem.setTitle(raw ? R.string.error_tree_title : R.string.error_tree_raw_log);
            viewModeItem.setIcon(raw ? R.drawable.ic_mtrl_list : R.drawable.ic_mtrl_article);
        }
        if (binding.topAppBar.getMenu().findItem(3) != null) {
            binding.topAppBar.getMenu().findItem(3).setVisible(!raw);
            binding.topAppBar.getMenu().findItem(4).setVisible(!raw);
        }
        if (!raw) loadTree(error);
    }

    private boolean isRawMode() {
        return logViewerPreferences.getBoolean(PREFERENCE_RAW_LOG, false);
    }

    /** Parses the log and finds the block / file of every error (file reads: background thread). */
    private void loadTree(String log) {
        new Thread(() -> {
            List<BuildErrorParser.BuildError> errors = BuildErrorParser.parse(log);
            if (errors.isEmpty()) {
                BuildErrorParser.BuildError general = new BuildErrorParser.BuildError();
                String trimmed = log.trim();
                int nl = trimmed.indexOf('\n');
                general.message = nl < 0 ? trimmed : trimmed.substring(0, nl);
                general.detail = nl < 0 ? "" : trimmed.substring(nl + 1, Math.min(trimmed.length(), nl + 1500));
                errors.add(general);
            }
            ErrorLocator locator = new ErrorLocator(scId);
            List<BuildErrorParser.BuildError> finalErrors = errors;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                treeAdapter.setErrors(finalErrors, locator);
                int e = BuildErrorParser.count(finalErrors, BuildErrorParser.Severity.ERROR);
                int w = BuildErrorParser.count(finalErrors, BuildErrorParser.Severity.WARNING);
                binding.topAppBar.setSubtitle(getResources().getQuantityString(R.plurals.error_tree_errors, e, e)
                        + (w > 0 ? " · " + getResources().getQuantityString(R.plurals.error_tree_warnings, w, w) : ""));
            });
        }, "error-tree").start();
    }

    private void showErrorDetails(ErrorTreeAdapter.Node node) {
        BuildErrorParser.BuildError e = node.error;
        ErrorLocator.Location loc = node.location;
        StringBuilder text = new StringBuilder(e.message);
        if (e.path != null) text.append("\n\n").append(e.path).append(e.line > 0 ? ":" + e.line : "");
        if (loc != null && loc.kind == ErrorLocator.Kind.BLOCK) {
            text.append("\n\n").append(getString(R.string.error_tree_block_in, loc.blockText,
                    pro.sketchware.crash.CrashBlockResolver.describeEvent(loc.target, loc.event)));
        }
        if (loc != null && loc.codeLine != null) text.append("\n\n").append(loc.codeLine);
        if (!e.detail.isEmpty()) text.append("\n\n").append(e.detail);
        android.widget.TextView view = new android.widget.TextView(this);
        view.setText(text);
        view.setTextIsSelectable(true);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextSize(12);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        view.setPadding(pad, pad / 2, pad, 0);
        androidx.core.widget.NestedScrollView scroll = new androidx.core.widget.NestedScrollView(this);
        scroll.addView(view);
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(e.fileName != null ? e.fileName + (e.line > 0 ? ":" + e.line : "") : getString(R.string.ai_build_error))
                .setView(scroll)
                .setNegativeButton(R.string.ai_explain_error, (d, w) -> pro.sketchware.ai.AiAssistant.explain(this,
                        getString(R.string.ai_build_error), text.toString(), null))
                .setNeutralButton(R.string.ai_copy, (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("error", text.toString()));
                    SketchwareUtil.toast(getString(R.string.ai_copied));
                });
        if (loc != null && loc.canOpen()) {
            dialog.setPositiveButton(R.string.error_tree_open, (d, w) -> ErrorNavigator.open(this, scId, loc, e));
        } else {
            dialog.setPositiveButton(android.R.string.ok, null);
        }
        dialog.show();
    }

    /** "AI Fix": the AI agent fixes the cause in the project, Sketchware rebuilds, and so on until the build works. */
    private void startAiFix() {
        String log = compileErrorSaver.getLogsFromFile();
        if (log == null || log.trim().isEmpty()) {
            SketchwareUtil.toast(Helper.getResString(R.string.compile_log_no_compile_logs_found));
            return;
        }
        pro.sketchware.ai.AiAssistant.ensureConfigured(this, () -> startActivity(
                new android.content.Intent(this, com.besome.sketch.design.DesignActivity.class)
                        .putExtra("sc_id", scId)
                        .putExtra(com.besome.sketch.design.DesignActivity.EXTRA_AI_FIX, true)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)));
    }

    private void applyLogViewerPreferences() {
        toggleWrapText(getWrappedTextPreference());
        toggleMonospacedText(getMonospacedFontPreference());
        binding.tvCompileLog.setTextSize(getFontSizePreference());
    }

    private boolean getWrappedTextPreference() {
        return logViewerPreferences.getBoolean(PREFERENCE_WRAPPED_TEXT, false);
    }

    private boolean getMonospacedFontPreference() {
        return logViewerPreferences.getBoolean(PREFERENCE_USE_MONOSPACED_FONT, true);
    }

    private int getFontSizePreference() {
        return logViewerPreferences.getInt(PREFERENCE_FONT_SIZE, 11);
    }

    private void toggleWrapText(boolean isChecked) {
        logViewerPreferences.edit().putBoolean(PREFERENCE_WRAPPED_TEXT, isChecked).apply();

        if (isChecked) {
            binding.errVScroll.removeAllViews();
            if (binding.tvCompileLog.getParent() != null) {
                ((ViewGroup) binding.tvCompileLog.getParent()).removeView(binding.tvCompileLog);
            }
            binding.errVScroll.addView(binding.tvCompileLog);
        } else {
            binding.errVScroll.removeAllViews();
            if (binding.tvCompileLog.getParent() != null) {
                ((ViewGroup) binding.tvCompileLog.getParent()).removeView(binding.tvCompileLog);
            }
            binding.errHScroll.removeAllViews();
            binding.errHScroll.addView(binding.tvCompileLog);
            binding.errVScroll.addView(binding.errHScroll);
        }
    }

    private void toggleMonospacedText(boolean isChecked) {
        logViewerPreferences.edit().putBoolean(PREFERENCE_USE_MONOSPACED_FONT, isChecked).apply();

        if (isChecked) {
            binding.tvCompileLog.setTypeface(Typeface.MONOSPACE);
        } else {
            binding.tvCompileLog.setTypeface(Typeface.DEFAULT);
        }
    }

    private void changeFontSizeDialog() {
        NumberPicker picker = new NumberPicker(this);
        picker.setMinValue(10); //Must not be less than setValue(), which is currently 11 in compile_log.xml
        picker.setMaxValue(70);
        picker.setWrapSelectorWheel(false);
        picker.setValue(getFontSizePreference());

        LinearLayout layout = new LinearLayout(this);
        layout.addView(picker, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.compile_log_select_font_size)
                .setView(layout)
                .setPositiveButton(R.string.common_word_save, (dialog, which) -> {
                    logViewerPreferences.edit().putInt(PREFERENCE_FONT_SIZE, picker.getValue()).apply();

                    binding.tvCompileLog.setTextSize((float) picker.getValue());
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
