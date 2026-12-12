package pro.sketchware.activities.editor.view;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;

import com.besome.sketch.beans.HistoryViewBean;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ProjectLibraryBean;
import com.besome.sketch.beans.ViewBean;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import a.a.a.cC;
import a.a.a.jC;
import io.github.rosemoe.sora.widget.CodeEditor;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.activities.appcompat.ManageAppCompatActivity;
import pro.sketchware.activities.preview.LayoutPreviewActivity;
import pro.sketchware.databinding.ViewCodeEditorBinding;
import pro.sketchware.managers.inject.InjectRootLayoutManager;
import pro.sketchware.tools.ViewBeanParser;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.relativelayout.CircularDependencyDetector;

public class ViewCodeEditorActivity extends BaseAppCompatActivity {
    private ViewCodeEditorBinding binding;
    private CodeEditor editor;

    private SharedPreferences prefs;

    private String sc_id;

    private String content;

    private boolean isEdited = false;

    private ProjectFileBean projectFile;
    private ProjectLibraryBean projectLibrary;

    private InjectRootLayoutManager rootLayoutManager;

    private final OnBackPressedCallback onBackPressedCallback =
            new OnBackPressedCallback(true) {
                @Override
                public void handleOnBackPressed() {
                    if (isContentModified()) {
                        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(ViewCodeEditorActivity.this);
                        dialog.setIcon(R.drawable.ic_warning_96dp);
                        dialog.setTitle(R.string.common_word_warning);
                        dialog.setMessage(Helper.getResString(
                                R.string
                                        .src_code_editor_unsaved_changes_dialog_warning_message));

                        dialog.setPositiveButton(R.string.common_word_exit, (v, which) -> {
                            v.dismiss();
                            exitWithEditedContent();
                            finish();
                        });

                        dialog.setNegativeButton(R.string.common_word_cancel,
                                null);
                        dialog.show();
                    } else {
                        if (isEdited) {
                            exitWithEditedContent();
                            finish();
                            return;
                        }
                        setEnabled(false);
                        getOnBackPressedDispatcher().onBackPressed();
                    }
                }
            };

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ViewCodeEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        prefs = getSharedPreferences("dce", Activity.MODE_PRIVATE);
        if (savedInstanceState == null) {
            sc_id = getIntent().getStringExtra("sc_id");
        } else {
            sc_id = savedInstanceState.getString("sc_id");
        }
        rootLayoutManager = new InjectRootLayoutManager(sc_id);
        String title = getIntent().getStringExtra("title");
        projectFile = jC.b(sc_id).b(title);
        projectLibrary = jC.c(sc_id).c();
        getOnBackPressedDispatcher().addCallback(this, onBackPressedCallback);
        setSupportActionBar(binding.toolbar);
        getSupportActionBar().setTitle(R.string.common_word_xml_editor);
        getSupportActionBar().setSubtitle(title);
        binding.toolbar.setNavigationOnClickListener(v -> {
            if (onBackPressedCallback.isEnabled()) {
                onBackPressedCallback.handleOnBackPressed();
            }
        });
        content = getIntent().getStringExtra("content");
        editor = binding.editor;
        editor.setTypefaceText(EditorUtils.getTypeface(this));
        EditorUtils.enableSoftKeyboard(editor);
        editor.setTextSize(14);
        editor.setText(content);
        EditorUtils.loadXmlConfig(editor, sc_id, null);
        if (projectFile.fileType == ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY
                && projectLibrary.isEnabled()) {
            setNote(getString(R.string.view_code_editor_use_appcompat_manager_note));
        }
        binding.close.setOnClickListener(v -> {
            prefs.edit().putInt("note_" + sc_id, 1).apply();
            setNote(null);
        });
        binding.noteCard.setOnClickListener(v -> toAppCompat());
        if (savedInstanceState == null && "1".equals(getIntent().getStringExtra(EXTRA_IMPORT_LAYOUT))) {
            editor.post(this::showLayoutImport);
        }
    }

    /** Opens the XML editor and asks for an Android Studio layout to import right away. */
    public static final String EXTRA_IMPORT_LAYOUT = "import_layout";

    // ---------------------------------------------------------------- Layout Import

    private void showLayoutImport() {
        String[] options = {getString(R.string.layout_import_from_file), getString(R.string.layout_import_from_clipboard)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.layout_import_title)
                .setItems(options, (d, which) -> {
                    if (which == 0) pickLayoutFile();
                    else importFromClipboard();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void pickLayoutFile() {
        dev.pranav.filepicker.FilePickerOptions options = new dev.pranav.filepicker.FilePickerOptions();
        options.setExtensions(new String[]{"xml"});
        options.setTitle(getString(R.string.layout_import_from_file));
        new dev.pranav.filepicker.FilePickerDialogFragment(options, new dev.pranav.filepicker.FilePickerCallback() {
            @Override
            public void onFileSelected(@NonNull java.io.File file) {
                try {
                    String xml = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                    importLayout(xml, file);
                } catch (Exception e) {
                    SketchwareUtil.toastError(e.toString());
                }
            }
        }).show(getSupportFragmentManager(), "layout_import");
    }

    private void importFromClipboard() {
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        CharSequence text = null;
        if (clipboard != null && clipboard.hasPrimaryClip() && clipboard.getPrimaryClip() != null
                && clipboard.getPrimaryClip().getItemCount() > 0) {
            text = clipboard.getPrimaryClip().getItemAt(0).coerceToText(this);
        }
        if (text == null || !text.toString().trim().startsWith("<")) {
            SketchwareUtil.toastError(getString(R.string.layout_import_clipboard_empty));
            return;
        }
        importLayout(text.toString(), null);
    }

    private void importLayout(String xml, @androidx.annotation.Nullable java.io.File file) {
        try {
            pro.sketchware.importer.LayoutXmlConverter converter = new pro.sketchware.importer.LayoutXmlConverter()
                    .withProjectDrawables(projectDrawables());
            if (file != null) converter.useResourcesOf(file);
            pro.sketchware.importer.LayoutXmlConverter.Result result = converter.convert(xml);
            /* Validate with the Designer's parser before replacing the editor content */
            var parser = new ViewBeanParser(result.xml);
            parser.setSkipRoot(true);
            int count = parser.parse().size();
            editor.setText(result.xml);
            StringBuilder message = new StringBuilder(getString(R.string.layout_import_done, count));
            for (String warning : result.warnings) message.append("\n\n• ").append(warning);
            message.append("\n\n").append(getString(R.string.layout_import_save_hint));
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.layout_import_title)
                    .setMessage(message.toString())
                    .setPositiveButton(R.string.common_word_save, (d, w) -> save())
                    .setNeutralButton(R.string.common_word_layout_preview, (d, w) -> toLayoutPreview())
                    .setNegativeButton(R.string.common_word_close, null)
                    .show();
        } catch (Exception e) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.layout_import_failed)
                    .setMessage(e.getMessage() == null ? e.toString() : e.getMessage())
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
        }
    }

    private java.util.Set<String> projectDrawables() {
        java.util.Set<String> names = new java.util.HashSet<>();
        try {
            for (String name : jC.d(sc_id).m()) names.add(name);
        } catch (Throwable ignored) {
        }
        return names;
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        outState.putString("sc_id", sc_id);
        super.onSaveInstanceState(outState);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, 0, Menu.NONE, R.string.common_word_undo)
                .setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_undo))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.common_word_redo)
                .setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_redo))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, 2, Menu.NONE, R.string.common_word_save)
                .setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_save))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        if (projectFile.fileType == ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY
                && projectLibrary.isEnabled()) {
            menu.add(Menu.NONE, 3, Menu.NONE, R.string.view_code_editor_edit_appcompat);
        }
        menu.add(Menu.NONE, 4, Menu.NONE, R.string.view_code_editor_reload_color_schemes);
        menu.add(Menu.NONE, 5, Menu.NONE, R.string.common_word_layout_preview);
        menu.add(Menu.NONE, 6, Menu.NONE, R.string.layout_import_title);
        menu.add(Menu.NONE, 7, Menu.NONE, R.string.ai_layout_title);
        menu.add(Menu.NONE, 8, Menu.NONE, R.string.ai_layout_image_title);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        switch (item.getItemId()) {
            case 0 -> {
                editor.undo();
                return true;
            }
            case 1 -> {
                editor.redo();
                return true;
            }
            case 2 -> {
                save();
                return true;
            }
            case 3 -> {
                toAppCompat();
                return true;
            }
            case 4 -> {
                EditorUtils.loadXmlConfig(binding.editor, sc_id, null);
                return true;
            }
            case 5 -> {
                toLayoutPreview();
                return true;
            }
            case 6 -> {
                showLayoutImport();
                return true;
            }
            case 7 -> {
                /* The AI writes Android XML, the layout importer converts it to Sketchware views */
                pro.sketchware.ai.AiAssistant.generateLayout(this, editor.getText().toString(),
                        new java.util.ArrayList<>(projectDrawables()), xml -> importLayout(xml, null));
                return true;
            }
            case 8 -> {
                /* Sketchware Arena: a screenshot / design picture → the AI writes the XML → Sketchware views */
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.setType("image/*");
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(Intent.createChooser(pick, getString(R.string.ai_layout_image_title)), REQUEST_AI_IMAGE);
                } catch (Exception e) {
                    SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                }
                return true;
            }
            default -> {
                return super.onOptionsItemSelected(item);
            }
        }
    }

    private static final int REQUEST_AI_IMAGE = 7301;

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_AI_IMAGE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        String[] image = pro.sketchware.ai.AiAssistant.imageForAi(this, data.getData());
        if (image == null) {
            SketchwareUtil.toastError(getString(R.string.ai_image_read_failed));
            return;
        }
        pro.sketchware.ai.AiAssistant.generateLayoutFromImage(this, image[0], image[1],
                new java.util.ArrayList<>(projectDrawables()), xml -> importLayout(xml, null));
    }

    private void toAppCompat() {
        var intent = new Intent(getApplicationContext(), ManageAppCompatActivity.class);
        intent.putExtra("sc_id", sc_id);
        intent.putExtra("file_name", getIntent().getStringExtra("title"));
        startActivity(intent);
    }

    private void toLayoutPreview() {
        var intent = new Intent(getApplicationContext(), LayoutPreviewActivity.class);
        intent.putExtras(getIntent());
        intent.putExtra("xml", editor.getText().toString());
        startActivity(intent);
    }

    private void setNote(String note) {
        if (prefs.getInt("note_" + sc_id, 0) < 1 && (note != null && !note.isEmpty())) {
            binding.noteCard.setVisibility(View.VISIBLE);
        } else {
            binding.noteCard.setVisibility(View.GONE);
            return;
        }
        binding.noteCard.setVisibility(View.VISIBLE);
        binding.note.setText(note);
        binding.note.setSelected(true);
    }

    private void save() {
        try {
            if (isContentModified()) {
                // Parse content to validate circular dependencies
                var parser = new ViewBeanParser(editor.getText().toString());
                parser.setSkipRoot(true);

                var parsedLayout = parser.parse();
                for (ViewBean viewBean : parsedLayout) {
                    CircularDependencyDetector detector = new CircularDependencyDetector(parsedLayout, viewBean);
                    for (String attr : viewBean.parentAttributes.keySet()) {
                        String targetId = viewBean.parentAttributes.get(attr);
                        if (!detector.isLegalAttribute(targetId, attr)) {
                            SketchwareUtil.toastError(Helper.getResString(R.string.view_code_editor_circular_dependency_found, viewBean.name));
                            return;
                        }
                    }
                }

                // Update content only after validation
                content = editor.getText().toString();
                if (!isEdited) {
                    isEdited = true;
                }
                SketchwareUtil.toast(Helper.getResString(R.string.common_word_saved));
            } else {
                SketchwareUtil.toast(Helper.getResString(R.string.view_code_editor_no_changes_to_save));
            }
        } catch (Exception e) {
            SketchwareUtil.toastError(e.toString());
        }

    }

    private boolean isContentModified() {
        return !content.equals(editor.getText().toString());
    }

    private void exitWithEditedContent() {
        String filename = getIntent().getStringExtra("title");
        try {
            var parser = new ViewBeanParser(content);
            parser.setSkipRoot(true);
            var parsedLayout = parser.parse();
            var root = parser.getRootAttributes();
            rootLayoutManager.set(filename, InjectRootLayoutManager.toRoot(root));
            HistoryViewBean bean = new HistoryViewBean();
            bean.actionOverride(parsedLayout, jC.a(sc_id).d(filename));
            var cc = cC.c(sc_id);
            if (!cc.c.containsKey(filename)) {
                cc.e(filename);
            }
            cc.a(filename);
            cc.a(filename, bean);
            // Replace the view beans with the parsed layout
            jC.a(sc_id).c.put(filename, parsedLayout);
            setResult(RESULT_OK);
        } catch (Exception e) {
            SketchwareUtil.toastError(e.toString());
        }
    }
}
