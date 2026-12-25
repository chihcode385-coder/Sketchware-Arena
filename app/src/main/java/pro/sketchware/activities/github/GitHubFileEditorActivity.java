package pro.sketchware.activities.github;

import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.lifecycle.ViewModelProvider;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Locale;

import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.langs.java.JavaLanguage;
import mod.hey.studios.code.SrcCodeEditor;
import mod.jbk.code.CodeEditorLanguages;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivityGithubFileEditorBinding;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/** Remote text editor. Save is a real SHA-guarded commit, never a local-only success. */
public class GitHubFileEditorActivity extends BaseAppCompatActivity {
    public static final String EXTRA_PATH = "file_path";
    private static final int SAVE = 1, RELOAD = 2, UNDO = 3, REDO = 4;
    private ActivityGithubFileEditorBinding binding;
    private GitHubFileEditorModel model;
    private GitHubClient client;
    private MenuItem saveItem;
    private boolean rendering;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        String repo = getIntent().getStringExtra(GitHubBrowserActivity.EXTRA_REPO);
        String branch = getIntent().getStringExtra(GitHubBrowserActivity.EXTRA_BRANCH);
        String path = getIntent().getStringExtra(EXTRA_PATH);
        if (repo == null || repo.isEmpty() || branch == null || branch.isEmpty() || path == null || path.isEmpty()) {
            finish();
            return;
        }
        client = GitHubClient.get(this);
        model = new ViewModelProvider(this).get(GitHubFileEditorModel.class);
        binding = ActivityGithubFileEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setTitle(path.substring(path.lastIndexOf('/') + 1));
        binding.toolbar.setSubtitle(repo + " · " + branch + " : /" + path);
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        boolean readOnly = getIntent().getBooleanExtra(GitHubBrowserActivity.EXTRA_READ_ONLY, true);
        saveItem = binding.toolbar.getMenu().add(Menu.NONE, SAVE, Menu.NONE, R.string.github_editor_save);
        saveItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        saveItem.setVisible(!readOnly);
        binding.toolbar.getMenu().add(Menu.NONE, RELOAD, Menu.NONE, R.string.github_editor_reload);
        binding.toolbar.getMenu().add(Menu.NONE, UNDO, Menu.NONE, R.string.common_word_undo).setVisible(!readOnly);
        binding.toolbar.getMenu().add(Menu.NONE, REDO, Menu.NONE, R.string.common_word_redo).setVisible(!readOnly);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == SAVE) {
                save();
            } else if (item.getItemId() == RELOAD) {
                reload();
            } else if (!model.busy && model.loaded && !model.readOnly) {
                if (item.getItemId() == UNDO && binding.editor.canUndo()) binding.editor.undo();
                if (item.getItemId() == REDO && binding.editor.canRedo()) binding.editor.redo();
            }
            return true;
        });
        binding.editor.setTypefaceText(EditorUtils.getTypeface(this));
        SrcCodeEditor.loadCESettings(this, binding.editor, "act");
        configureLanguage(path);
        binding.editor.subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> {
            if (rendering || !model.loaded || model.readOnly || model.busy) return;
            model.draft = binding.editor.getText().toString();
            saveItem.setEnabled(model.dirty());
        });
        UI.addSystemWindowInsetToPadding(binding.appBarLayout, true, true, true, false);
        UI.addSystemWindowInsetToMargin(binding.editorContainer, true, false, true, true, true);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (model.busy) {
                    SketchwareUtil.toast(getString(R.string.github_editor_wait));
                } else if (model.dirty()) {
                    new MaterialAlertDialogBuilder(GitHubFileEditorActivity.this)
                            .setTitle(R.string.common_word_warning)
                            .setMessage(R.string.src_code_editor_unsaved_changes_dialog_warning_message)
                            .setNegativeButton(R.string.common_word_cancel, null)
                            .setPositiveButton(R.string.common_word_exit, (d, w) -> finish()).show();
                } else {
                    finish();
                }
            }
        });
        model.updates.observe(this, version -> render());
        model.init(client, repo, branch, path, readOnly);
    }

    private void configureLanguage(String path) {
        String name = path.toLowerCase(Locale.ROOT);
        String scope = null;
        if (name.endsWith(".java")) binding.editor.setEditorLanguage(new JavaLanguage());
        else if (name.endsWith(".kt") || name.endsWith(".kts")) scope = CodeEditorLanguages.SCOPE_NAME_KOTLIN;
        else if (name.endsWith(".xml") || name.endsWith(".svg")) scope = CodeEditorLanguages.SCOPE_NAME_XML;
        else if (name.endsWith(".dart")) scope = CodeEditorLanguages.SCOPE_NAME_DART;
        else if (EditorUtils.isWebFile(name)) scope = CodeEditorLanguages.webScope(name);
        if (scope != null) {
            binding.editor.setEditorLanguage(CodeEditorLanguages.loadTextMateLanguage(scope));
            SrcCodeEditor.selectTextMateTheme(binding.editor, SrcCodeEditor.defaultTextMateTheme(this));
        } else {
            SrcCodeEditor.selectTheme(binding.editor, getSharedPreferences("hsce", MODE_PRIVATE).getInt("act_theme", 1));
        }
    }

    private void render() {
        if (binding == null) return;
        rendering = true;
        if (model.loaded && !model.draft.equals(binding.editor.getText().toString())) binding.editor.setText(model.draft);
        binding.editor.setEditable(model.loaded && !model.busy && !model.readOnly);
        binding.progress.setVisibility(model.busy ? View.VISIBLE : View.GONE);
        saveItem.setVisible(!model.readOnly);
        saveItem.setEnabled(model.loaded && !model.busy && model.dirty());
        binding.toolbar.getMenu().findItem(RELOAD).setEnabled(!model.busy);
        String status = getString(model.readOnly ? R.string.github_editor_read_only : R.string.github_editor_hint);
        if (model.error != null) {
            Exception error = model.error;
            if (error instanceof GitHubTextFile.UnsupportedFileException unsupported) {
                status = getString(unsupported.tooLarge ? R.string.github_editor_too_large : R.string.github_editor_unsupported);
            } else if (error instanceof GitHubClient.ApiException api && (api.code == 409 || api.code == 422)) {
                status = getString(R.string.github_editor_conflict);
            } else if (error instanceof GitHubClient.ApiException api && api.code == 401) {
                status = getString(R.string.github_error_unauthorized);
            } else {
                status = getString(R.string.github_editor_error, error.getMessage() == null ? error.toString() : error.getMessage());
            }
        } else if (model.saves > 0) {
            status = getString(R.string.github_committed) + " · " + status;
        }
        binding.status.setText(status);
        if (model.saves > 0) setResult(RESULT_OK);
        rendering = false;
    }

    private void save() {
        if (model.busy || model.readOnly || !model.dirty()) return;
        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.github_editor_save),
                getString(R.string.github_editor_commit_message), "Update " + model.path, false, value -> {
                    String message = value.trim();
                    if (message.isEmpty()) return getString(R.string.github_editor_message_required);
                    model.save(client, message);
                    return null;
                });
    }

    private void reload() {
        if (model.busy) return;
        if (!model.dirty()) {
            model.reload(client);
            return;
        }
        new MaterialAlertDialogBuilder(this).setTitle(R.string.github_editor_reload)
                .setMessage(R.string.github_editor_reload_warning)
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.github_editor_reload, (d, w) -> model.reload(client)).show();
    }

    @Override
    public void onDestroy() {
        if (binding != null) binding.editor.release();
        super.onDestroy();
    }
}
