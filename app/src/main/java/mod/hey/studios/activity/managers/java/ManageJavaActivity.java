package mod.hey.studios.activity.managers.java;

import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.PopupMenu;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.Gson;

import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import mod.hey.studios.code.SrcCodeEditor;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.DialogCreateNewFileLayoutBinding;
import pro.sketchware.databinding.DialogInputLayoutBinding;
import pro.sketchware.databinding.ManageFileBinding;
import pro.sketchware.databinding.ManageJavaItemHsBinding;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.FileResConfig;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

public class ManageJavaActivity extends BaseAppCompatActivity {

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        super.attachBaseContext(pro.sketchware.translation.TranslationOverrides.wrap(newBase));
    }

    // works for both Java & Kotlin files
    private static final String PACKAGE_DECL_REGEX = "package (.*?);?\\n";

    private static final String ACTIVITY_TEMPLATE = """
            package %s;
            
            import android.app.Activity;
            import android.os.Bundle;
            
            public class %s extends Activity {
            
                @Override
                protected void onCreate(Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                }
            }
            """;

    private static final String CLASS_TEMPLATE = """
            package %s;
            
            public class %s {
               \s
            }
            """;

    private static final String KT_ACTIVITY_TEMPLATE = """
            package %s
            
            import android.app.Activity
            import android.os.Bundle
            
            class %s : Activity() {
            
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                }
            }
            """;

    private static final String KT_CLASS_TEMPLATE = """
            package %s
            
            class %s {
               \s
            }
            """;

    /** Sketchware Arena: a @Composable function with a @Preview (projects using Jetpack Compose) */
    private static final String KT_COMPOSE_TEMPLATE = """
            package %1$s
            
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.tooling.preview.Preview
            import androidx.compose.ui.unit.dp
            
            @Composable
            fun %2$s(modifier: Modifier = Modifier) {
                Column(modifier.padding(16.dp)) {
                    Text("%2$s", style = MaterialTheme.typography.titleLarge)
                }
            }
            
            @Preview(showBackground = true)
            @Composable
            fun %2$sPreview() {
                MaterialTheme {
                    %2$s()
                }
            }
            """;

    private final ArrayList<String> currentTree = new ArrayList<>();
    private pro.sketchware.utility.PhoneImporter phoneImporter;
    /** Sketchware Arena: multi-selection (long press) with move and delete */
    private pro.sketchware.utility.ManagerFileTools.Selection selection;
    ManageFileBinding binding;
    private String current_path;
    private FilePathUtil fpu;
    private FileResConfig frc;
    private String sc_id;
    private FilesAdapter filesAdapter;
    /** Flutter project: this is the Dart manager (files/dart → lib/ of the Flutter project) */
    private boolean flutter;

    private String rootPath() {
        return flutter ? pro.sketchware.flutter.FlutterExtras.dartDir(sc_id).getAbsolutePath() : fpu.getPathJava(sc_id);
    }

    /** Dart class name of a new file ("my_utils" → "MyUtils"). */
    private static String dartClassName(String fileName) {
        StringBuilder sb = new StringBuilder();
        boolean upper = true;
        for (char c : fileName.toCharArray()) {
            if (c == '_' || c == '-' || c == ' ' || c == '.') {
                upper = true;
            } else if (Character.isLetterOrDigit(c) && c < 128) {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        if (sb.length() == 0 || Character.isDigit(sb.charAt(0))) sb.insert(0, "My");
        return sb.toString();
    }

    private static final String DART_TEMPLATE = """
            // %1$s.dart: copied to lib/ of the Flutter project and imported in main.dart,
            // so its classes and functions can be used from the blocks (ASD / add source directly).
            import 'package:flutter/material.dart';

            class %2$s {
              %2$s();
            }
            """;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ManageFileBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        sc_id = getIntent().getStringExtra("sc_id");
        flutter = pro.sketchware.project.ProjectLanguage.isFlutter(sc_id);
        Helper.fixFileprovider();
        phoneImporter = new pro.sketchware.utility.PhoneImporter(this, () -> this, () -> new File(current_path),
                (target, content) -> {
                    String name = target.getName();
                    if (!name.endsWith(".java") && !name.endsWith(".kt")) return content;
                    String text = new String(content, java.nio.charset.StandardCharsets.UTF_8);
                    if (!text.contains("package ")) return content;
                    text = text.replaceFirst(PACKAGE_DECL_REGEX, "package " + packageOfDirectory(target.getParent())
                            + (name.endsWith(".java") ? ";" : "") + "\n");
                    return text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                },
                (files, errors) -> {
                    refresh();
                    SketchwareUtil.toast(getString(R.string.manager_imported_files, files.size()));
                    if (!errors.isEmpty()) SketchwareUtil.toastError(String.join("\n", errors));
                });
        setupUI();
        frc = new FileResConfig(sc_id);
        fpu = new FilePathUtil();
        current_path = Uri.parse(rootPath()).getPath();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (selection.isActive()) {
                    selection.clear();
                    return;
                }
                if (Objects.equals(Uri.parse(current_path).getPath(), Uri.parse(rootPath()).getPath())) {
                    finish();
                } else {
                    current_path = current_path.substring(0, current_path.lastIndexOf("/"));
                    refresh();
                }
            }
        });

        refresh();
    }

    private void setupUI() {
        binding.topAppBar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        selection = new pro.sketchware.utility.ManagerFileTools.Selection(this, binding.topAppBar,
                new pro.sketchware.utility.ManagerFileTools.Selection.Actions() {
                    @Override
                    public List<String> allPaths() {
                        return new ArrayList<>(currentTree);
                    }

                    @Override
                    public void move(List<File> files) {
                        moveFiles(files);
                    }

                    @Override
                    public void delete(List<File> files) {
                        deleteFiles(files);
                    }

                    @Override
                    public void changed() {
                        if (filesAdapter != null) filesAdapter.notifyDataSetChanged();
                        if (selection.isActive()) binding.showOptionsButton.hide();
                        else binding.showOptionsButton.show();
                    }
                });
        binding.topAppBar.setTitle(flutter ? R.string.flutter_dart_manager_title : R.string.text_title_menu_java);
        if (flutter) binding.topAppBar.setSubtitle("lib/");
        binding.optionsLayout.setVisibility(View.GONE);
        binding.showOptionsButton.setOnClickListener(view -> showAddSheet());
        binding.closeButton.setOnClickListener(view -> hideShowOptionsButton(true));
        binding.createNewButton.setOnClickListener(v -> {
            showCreateDialog();
            hideShowOptionsButton(true);
        });
        binding.importNewButton.setOnClickListener(v -> {
            showImportDialog();
            hideShowOptionsButton(true);
        });

    }

    private void hideShowOptionsButton(boolean isHide) {
        binding.optionsLayout.animate().translationY(isHide ? 300 : 0).alpha(isHide ? 0 : 1).setInterpolator(new OvershootInterpolator());

        binding.showOptionsButton.animate().translationY(isHide ? 0 : 300).alpha(isHide ? 1 : 0).setInterpolator(new OvershootInterpolator());
    }

    /** FAB: create folder / create file / import files or a folder from the phone. */
    private void showAddSheet() {
        new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(getString(R.string.text_title_menu_java))
                .addOption(R.drawable.ic_mtrl_folder, R.string.manager_create_folder, 0, () ->
                        pro.sketchware.utility.OptionsBottomSheet.showTextInputDialog(this, getString(R.string.manager_create_folder),
                                getString(R.string.manager_folder_name), null, false, name -> {
                                    String trimmed = name.trim();
                                    if (trimmed.isEmpty() || trimmed.contains("/")) return getString(R.string.manage_java_invalid_file_name);
                                    File folder = new File(current_path, trimmed);
                                    if (folder.exists()) return getString(R.string.manage_java_folder_already_exists);
                                    if (!folder.mkdirs()) return getString(R.string.manage_java_failed_to_create_folder);
                                    refresh();
                                    return null;
                                }))
                .addOption(R.drawable.ic_mtrl_file, R.string.manager_create_file, R.string.manager_create_file_java_desc, this::showCreateDialog)
                .addOption(R.drawable.ic_mtrl_upload, R.string.manager_import_files_phone, R.string.manager_import_files_phone_desc,
                        () -> phoneImporter.pickFiles())
                .addOption(R.drawable.ic_mtrl_folder_code, R.string.manager_import_folder_phone, R.string.manager_import_folder_phone_desc,
                        () -> phoneImporter.pickFolder())
                .addOption(R.drawable.ic_mtrl_file_present, R.string.manager_import_sketchware_picker, 0, this::showImportDialog)
                .show();
    }

    private String getCurrentPkgName() {
        return packageOfDirectory(current_path);
    }

    /** Package name of a folder inside the project's java folder. */
    private String packageOfDirectory(String directory) {
        String pkgName = getIntent().getStringExtra("pkgName");

        try {
            String trimmedPath = Helper.trimPath(rootPath());
            String substring = directory.substring(directory.indexOf(trimmedPath) + trimmedPath.length());

            if (substring.endsWith("/")) {
                substring = substring.substring(0, substring.length() - 1);
            }

            if (substring.startsWith("/")) {
                substring = substring.substring(1);
            }

            String replace = substring.replace("/", ".");
            return replace.isEmpty() ? pkgName : pkgName + "." + replace;
        } catch (Exception e) {
            return pkgName;
        }
    }

    private void showCreateDialog() {
        DialogCreateNewFileLayoutBinding dialogBinding = DialogCreateNewFileLayoutBinding.inflate(getLayoutInflater());
        var inputText = dialogBinding.inputText;

        var dialog = new MaterialAlertDialogBuilder(this)
                .setView(dialogBinding.getRoot())
                .setTitle(R.string.assets_manager_add_new)
                .setMessage(R.string.manage_java_file_extension_auto_added)
                .setNegativeButton(R.string.common_word_cancel, (dialogInterface, i) -> dialogInterface.dismiss())
                .setPositiveButton(R.string.common_word_create, null)
                .create();

        dialog.setOnShowListener(dialogInterface -> {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            inputText.requestFocus();

            Button positiveButton = ((androidx.appcompat.app.AlertDialog) dialogInterface).getButton(DialogInterface.BUTTON_POSITIVE);
            positiveButton.setOnClickListener(view -> {
                String name = Helper.getText(inputText);
                if (name.isEmpty()) {
                    SketchwareUtil.toastError(Helper.getResString(R.string.manage_java_invalid_file_name));
                    return;
                }

                String packageName = getCurrentPkgName();
                String extension;
                String newFileContent;
                boolean isFolder = false;

                int checkedChipId = dialogBinding.chipGroupTypes.getCheckedChipId();
                if (flutter && checkedChipId == R.id.chip_file) {
                    newFileContent = String.format(DART_TEMPLATE, name, dartClassName(name));
                    extension = name.endsWith(".dart") ? "" : ".dart";
                } else if (checkedChipId == R.id.chip_java_class) {
                    newFileContent = String.format(CLASS_TEMPLATE, packageName, name);
                    extension = ".java";
                } else if (checkedChipId == R.id.chip_java_activity) {
                    newFileContent = String.format(ACTIVITY_TEMPLATE, packageName, name);
                    extension = ".java";
                } else if (checkedChipId == R.id.chip_kotlin_class) {
                    newFileContent = String.format(KT_CLASS_TEMPLATE, packageName, name);
                    extension = ".kt";
                } else if (checkedChipId == R.id.chip_kotlin_activity) {
                    newFileContent = String.format(KT_ACTIVITY_TEMPLATE, packageName, name);
                    extension = ".kt";
                } else if (checkedChipId == R.id.chip_compose_screen) {
                    newFileContent = String.format(KT_COMPOSE_TEMPLATE, packageName, name);
                    extension = ".kt";
                } else if (checkedChipId == R.id.chip_folder) {
                    isFolder = true;
                    extension = "";
                    newFileContent = "";
                } else {
                    SketchwareUtil.toast(Helper.getResString(R.string.manage_assets_select_file_type));
                    return;
                }
                String targetPath = new File(current_path, name + extension).getAbsolutePath();
                if (FileUtil.isExistFile(targetPath)) {
                    SketchwareUtil.toastError(Helper.getResString(isFolder ? R.string.manage_java_folder_already_exists : R.string.manage_java_file_already_exists));
                    return;
                }

                if (isFolder) {
                    FileUtil.makeDir(targetPath);
                } else {
                    FileUtil.writeFile(targetPath, newFileContent);
                }

                if (FileUtil.isExistFile(targetPath)) {
                    refresh();
                    SketchwareUtil.toast(Helper.getResString(isFolder ? R.string.manage_java_folder_created_successfully : R.string.manage_assets_file_created_successfully));
                    dialog.dismiss();
                } else {
                    SketchwareUtil.toastError(Helper.getResString(isFolder ? R.string.manage_java_failed_to_create_folder : R.string.manage_java_failed_to_create_file));
                }
            });

            dialog.show();

            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            inputText.requestFocus();

            dialogBinding.chipFolder.setVisibility(View.VISIBLE);
            if (flutter) {
                /* Dart manager: Dart files and folders */
                dialogBinding.chipFile.setText(R.string.flutter_dart_file);
                dialogBinding.chipFile.setVisibility(View.VISIBLE);
                dialogBinding.chipFile.setChecked(true);
                dialog.setMessage(getString(R.string.flutter_dart_file_hint));
            } else {
                dialogBinding.chipJavaClass.setVisibility(View.VISIBLE);
                dialogBinding.chipJavaActivity.setVisibility(View.VISIBLE);
                dialogBinding.chipKotlinClass.setVisibility(View.VISIBLE);
                dialogBinding.chipKotlinActivity.setVisibility(View.VISIBLE);
                if (pro.sketchware.compose.ComposeSupport.projectUsesCompose(sc_id)) {
                    dialogBinding.chipComposeScreen.setVisibility(View.VISIBLE);
                }
            }
        });

        dialog.show();
    }

    private void showImportDialog() {
        FilePickerOptions options = new FilePickerOptions();
        options.setMultipleSelection(true);
        options.setExtensions(new String[]{"java", "kt"});
        options.setTitle(Helper.getResString(R.string.manage_java_select_java_kotlin_files));

        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFilesSelected(@NotNull List<? extends File> files) {
                ExecutorService executor = Executors.newSingleThreadExecutor();
                executor.execute(() -> {
                    for (File file : files) {
                        String fileContent = FileUtil.readFile(file.getAbsolutePath());

                        if (fileContent.contains("package ")) {
                            fileContent = fileContent.replaceFirst(PACKAGE_DECL_REGEX, "package " + getCurrentPkgName() + (file.getName().endsWith(".java") ? ";" : "") + "\n");
                        }

                        FileUtil.writeFile(new File(current_path, file.getName()).getAbsolutePath(), fileContent);
                    }
                    runOnUiThread(ManageJavaActivity.this::refresh);
                    executor.shutdown();
                });
            }
        };

        new FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "filePicker");
    }

    private void showRenameDialog(int position) {
        DialogInputLayoutBinding dialogBinding = DialogInputLayoutBinding.inflate(getLayoutInflater());

        var inputText = dialogBinding.inputText;
        var renameOccurrencesCheckBox = dialogBinding.renameOccurrencesCheckBox;

        var dialog = new MaterialAlertDialogBuilder(this).setTitle(Helper.getResString(R.string.manage_assets_rename_item_title, filesAdapter.getFileName(position))).setView(dialogBinding.getRoot()).setNegativeButton(R.string.common_word_cancel, (dialogInterface, i) -> dialogInterface.dismiss()).setPositiveButton(R.string.assets_manager_rename, (dialogInterface, i) -> {
            if (!Helper.getText(inputText).isEmpty()) {
                if (!filesAdapter.isFolder(position)) {
                    if (frc.getJavaManifestList().contains(filesAdapter.getFullName(position))) {
                        frc.getJavaManifestList().remove(filesAdapter.getFullName(position));
                        FileUtil.writeFile(fpu.getManifestJava(sc_id), new Gson().toJson(frc.listJavaManifest));
                        SketchwareUtil.toast(Helper.getResString(R.string.manage_java_note_removed_activity_from_manifest));
                    }

                    if (renameOccurrencesCheckBox.isChecked()) {
                        String fileContent = FileUtil.readFile(filesAdapter.getItem(position));
                        FileUtil.writeFile(filesAdapter.getItem(position), fileContent.replaceAll(filesAdapter.getFileNameWoExt(position), FileUtil.getFileNameNoExtension(Helper.getText(inputText))));
                    }
                }

                FileUtil.renameFile(filesAdapter.getItem(position), new File(current_path, Helper.getText(inputText)).getAbsolutePath());
                refresh();
                SketchwareUtil.toast(Helper.getResString(R.string.common_word_renamed_successfully));
            }
            dialogInterface.dismiss();
        }).create();

        inputText.setText(filesAdapter.getFileName(position));
        boolean isFolder = filesAdapter.isFolder(position);

        inputText.setText(filesAdapter.getFileName(position));

        if (!isFolder) {
            renameOccurrencesCheckBox.setVisibility(View.VISIBLE);
            renameOccurrencesCheckBox.setText(Helper.getResString(R.string.manage_java_rename_occurrences_in_file, filesAdapter.getFileNameWoExt(position)));
        }
        dialog.show();

        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        inputText.requestFocus();
    }

    private void showDeleteDialog(int position) {
        boolean isInManifest = frc.getJavaManifestList().contains(filesAdapter.getFullName(position));

        new MaterialAlertDialogBuilder(this).setTitle(Helper.getResString(R.string.common_delete_item_title, filesAdapter.getFileName(position))).setMessage((Helper.getResString(filesAdapter.isFolder(position) ? R.string.common_delete_folder_question : R.string.common_delete_file_question) + " " + (isInManifest ? Helper.getResString(R.string.manage_java_delete_removes_from_manifest) + " " : "") + Helper.getResString(R.string.common_action_cannot_be_undone))).setPositiveButton(R.string.common_word_delete, (dialog, which) -> {
            if (!filesAdapter.isFolder(position) && isInManifest) {
                frc.getJavaManifestList().remove(filesAdapter.getFullName(position));
                FileUtil.writeFile(fpu.getManifestJava(sc_id), new Gson().toJson(frc.listJavaManifest));
            }

            FileUtil.deleteFile(filesAdapter.getItem(position));
            refresh();
            SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
        }).setNegativeButton(R.string.common_word_cancel, null).create().show();
    }

    // ------------------------------------------------------------------ Sketchware Arena: move / delete / select

    private File javaRoot() {
        return new File(Uri.parse(rootPath()).getPath());
    }

    /** "package x.y" of a source file, or null. */
    private static String declaredPackage(String content) {
        Matcher m = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)").matcher(content);
        return m.find() ? m.group(1) : null;
    }

    private static String classNameOf(File file) {
        return FileUtil.getFileNameNoExtension(file.getAbsolutePath());
    }

    /** Full class name (package.Class) of a Java/Kotlin file. */
    private static String fullNameOf(File file) {
        String pkg = declaredPackage(FileUtil.readFile(file.getAbsolutePath()));
        return pkg == null ? classNameOf(file) : pkg + "." + classNameOf(file);
    }

    private static boolean isSource(File file) {
        String n = file.getName();
        return n.endsWith(".java") || n.endsWith(".kt");
    }

    private void saveManifestLists() {
        FileUtil.writeFile(fpu.getManifestJava(sc_id), new Gson().toJson(frc.listJavaManifest));
        FileUtil.writeFile(fpu.getManifestService(sc_id), new Gson().toJson(frc.listServiceManifest));
    }

    private void moveFiles(List<File> files) {
        // full names before the move, to update the manifest entries
        java.util.Map<String, String> oldNames = new java.util.HashMap<>();
        if (!flutter) for (File item : files) {
            for (File f : pro.sketchware.utility.ManagerFileTools.filesIn(item)) {
                if (isSource(f)) oldNames.put(f.getAbsolutePath(), fullNameOf(f));
            }
        }
        pro.sketchware.utility.ManagerFileTools.pickFolder(this, javaRoot(), new File(current_path), files,
                getString(R.string.manager_move_title, files.size()), target -> {
                    int[] manifestChanges = new int[1];
                    List<String> errors = pro.sketchware.utility.ManagerFileTools.move(files, target, (from, to) -> {
                        if (flutter) return;
                        String fromRoot = from.getAbsolutePath();
                        for (File moved : pro.sketchware.utility.ManagerFileTools.filesIn(to)) {
                            if (!isSource(moved)) continue;
                            String oldPath = fromRoot + moved.getAbsolutePath().substring(to.getAbsolutePath().length());
                            String oldName = oldNames.get(oldPath);
                            // the package follows the folder (as when files are imported)
                            String content = FileUtil.readFile(moved.getAbsolutePath());
                            String newPackage = packageOfDirectory(moved.getParent());
                            if (declaredPackage(content) != null && newPackage != null) {
                                content = content.replaceFirst("(?m)^(\\s*)package\\s+[\\w.]+\\s*;?",
                                        "$1package " + newPackage + (moved.getName().endsWith(".java") ? ";" : ""));
                                FileUtil.writeFile(moved.getAbsolutePath(), content);
                            }
                            String newName = fullNameOf(moved);
                            if (oldName != null && !oldName.equals(newName)) {
                                int i = frc.getJavaManifestList().indexOf(oldName);
                                if (i >= 0) {
                                    frc.getJavaManifestList().set(i, newName);
                                    manifestChanges[0]++;
                                }
                                int j = frc.getServiceManifestList().indexOf(oldName);
                                if (j >= 0) {
                                    frc.getServiceManifestList().set(j, newName);
                                    manifestChanges[0]++;
                                }
                            }
                        }
                    });
                    if (manifestChanges[0] > 0) saveManifestLists();
                    selection.clear();
                    refresh();
                    SketchwareUtil.toast(getString(R.string.manager_moved, files.size() - errors.size())
                            + (flutter ? "" : "\n" + getString(R.string.manager_java_package_updated)));
                    if (!errors.isEmpty()) SketchwareUtil.toastError(String.join("\n", errors));
                });
    }

    private void deleteFiles(List<File> files) {
        List<String> inManifest = new ArrayList<>();
        if (!flutter) for (File item : files) {
            for (File f : pro.sketchware.utility.ManagerFileTools.filesIn(item)) {
                if (!isSource(f)) continue;
                String name = fullNameOf(f);
                if (frc.getJavaManifestList().contains(name) || frc.getServiceManifestList().contains(name)) inManifest.add(name);
            }
        }
        pro.sketchware.utility.ManagerFileTools.confirmDelete(this, files,
                inManifest.isEmpty() ? null : getString(R.string.manage_java_delete_removes_from_manifest), () -> {
                    if (!inManifest.isEmpty()) {
                        frc.getJavaManifestList().removeAll(inManifest);
                        frc.getServiceManifestList().removeAll(inManifest);
                        saveManifestLists();
                    }
                    for (File f : files) FileUtil.deleteFile(f.getAbsolutePath());
                    selection.clear();
                    refresh();
                    SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
                });
    }

    private void showSelectionSheet() {
        new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(getString(R.string.manager_selected_count, selection.count()))
                .setSubtitle(selection.summary())
                .addOption(R.drawable.ic_mtrl_drive_file_move, getString(R.string.manager_move), null, () -> moveFiles(selection.files()))
                .addOption(R.drawable.ic_mtrl_delete, getString(R.string.common_word_delete), null, () -> deleteFiles(selection.files()))
                .show();
    }

    private void refresh() {
        if (!FileUtil.isExistFile(rootPath())) {
            FileUtil.makeDir(rootPath());
        }

        if (!flutter && !FileUtil.isExistFile(fpu.getManifestJava(sc_id))) {
            FileUtil.writeFile(fpu.getManifestJava(sc_id), "");
        }

        currentTree.clear();
        FileUtil.listDir(current_path, currentTree);
        Helper.sortPaths(currentTree);

        filesAdapter = new FilesAdapter(currentTree);

        binding.filesListRecyclerView.setAdapter(filesAdapter);
        if (selection != null) selection.prune();

        binding.noContentLayout.setVisibility(currentTree.isEmpty() ? View.VISIBLE : View.GONE);
    }

    public class FilesAdapter extends RecyclerView.Adapter<FilesAdapter.ViewHolder> {
        private final List<String> currentTree;

        public FilesAdapter(List<String> currentTree) {
            this.currentTree = currentTree;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ManageJavaItemHsBinding binding = ManageJavaItemHsBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
            return new ViewHolder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            var binding = holder.binding;
            String fileName = getFileName(position);

            holder.binding.title.setText(fileName);
            String path = getItem(position);
            selection.bind(binding.getRoot(), path);
            binding.more.setVisibility(selection.isActive() ? View.GONE : View.VISIBLE);

            binding.getRoot().setOnClickListener(view -> {
                if (selection.isActive()) {
                    selection.toggle(path);
                    return;
                }
                if (isFolder(position)) {
                    current_path = filesAdapter.getItem(position);
                    refresh();
                    return;
                }
                goEditFile(position);
            });
            binding.getRoot().setOnLongClickListener(view -> {
                if (selection.isActive()) {
                    if (!selection.contains(path)) selection.toggle(path);
                    showSelectionSheet();
                } else {
                    showItemSheet(position);
                }
                return true;
            });

            if (isFolder(position)) {
                holder.binding.icon.setImageResource(R.drawable.ic_mtrl_folder);
            } else if (fileName.endsWith(".java")) {
                holder.binding.icon.setImageResource(R.drawable.ic_mtrl_java);
            } else if (fileName.endsWith(".kt")) {
                holder.binding.icon.setImageResource(R.drawable.ic_mtrl_kotlin);
            } else {
                holder.binding.icon.setImageResource(R.drawable.ic_mtrl_code);
            }

            Helper.applyRipple(ManageJavaActivity.this, holder.binding.more);

            holder.binding.more.setOnClickListener(v -> itemContextMenu(v, position, Gravity.RIGHT));
        }

        @Override
        public int getItemCount() {
            return currentTree.size();
        }

        public String getItem(int position) {
            return currentTree.get(position);
        }

        /**
         * Gets the full package name of the Java/Kotlin file.
         *
         * @param position The Java/Kotlin file's position in this adapter's {@code ArrayList}
         * @return The full package name of the Java/Kotlin file
         */
        public String getFullName(int position) {
            String readFile = FileUtil.readFile(getItem(position));

            if (!readFile.contains("package ")) {
                return getFileNameWoExt(position);
            }

            Matcher m = Pattern.compile(PACKAGE_DECL_REGEX).matcher(readFile);
            if (m.find()) {
                return m.group(1) + "." + getFileNameWoExt(position);
            }

            return getFileNameWoExt(position);
        }

        /**
         * @param position The Java file's position in this adapter's {@code ArrayList}
         * @return The file's filename with extension
         * @see ManageJavaActivity.FilesAdapter#getFileNameWoExt(int)
         */
        public String getFileName(int position) {
            String item = getItem(position);
            return item.substring(item.lastIndexOf("/") + 1);
        }

        /**
         * @param position The Java file's position in this adapter's {@code ArrayList}
         * @return The file's filename without extension
         * @see ManageJavaActivity.FilesAdapter#getFileName(int)
         */
        public String getFileNameWoExt(int position) {
            return FileUtil.getFileNameNoExtension(getItem(position));
        }

        public boolean isFolder(int position) {
            return FileUtil.isDirectory(getItem(position));
        }

        public void goEditFile(int position) {
            Intent intent = new Intent();
            intent.setClass(getApplicationContext(), SrcCodeEditor.class);
            if (!flutter) intent.putExtra("java", "");
            intent.putExtra("title", getFileName(position));
            intent.putExtra("content", getItem(position));
            // project for CodeAssist completion (its sources, libraries, resources)
            intent.putExtra("sc_id", sc_id);

            startActivity(intent);
        }

        /** Sketchware Arena: long press: the actions of one file or folder in a bottom sheet. */
        private void showItemSheet(int position) {
            String path = getItem(position);
            File file = new File(path);
            boolean folder = isFolder(position);
            pro.sketchware.utility.OptionsBottomSheet sheet = new pro.sketchware.utility.OptionsBottomSheet(ManageJavaActivity.this)
                    .setTitle(file.getName())
                    .setSubtitle(folder ? packageOfDirectory(path) : getFullName(position));
            if (!folder) {
                sheet.addOption(R.drawable.ic_mtrl_edit, getString(R.string.common_word_edit), null, () -> goEditFile(position));
            } else {
                sheet.addOption(R.drawable.ic_mtrl_folder, getString(R.string.manager_open_folder), null, () -> {
                    current_path = path;
                    refresh();
                });
            }
            sheet.addOption(R.drawable.ic_mtrl_drive_file_move, getString(R.string.manager_move),
                    getString(flutter ? R.string.manager_move_desc : R.string.manager_move_java_desc),
                    () -> moveFiles(java.util.Collections.singletonList(file)));
            if (!folder && !flutter && isSource(file)) {
                String fullName = getFullName(position);
                String simple = getFileNameWoExt(position);
                boolean activity = frc.getJavaManifestList().contains(fullName);
                boolean service = frc.getServiceManifestList().contains(fullName);
                if (activity) {
                    sheet.addOption(R.drawable.ic_mtrl_android, getString(R.string.manage_java_remove_activity_from_manifest), null, () -> {
                        frc.getJavaManifestList().remove(fullName);
                        saveManifestLists();
                        SketchwareUtil.toast(Helper.getResString(R.string.manage_java_removed_activity_from_manifest, simple));
                    });
                } else {
                    sheet.addOption(R.drawable.ic_mtrl_android, getString(R.string.manage_java_add_as_activity_to_manifest),
                            getString(R.string.manager_add_activity_desc), () -> {
                                frc.getServiceManifestList().remove(fullName);
                                frc.getJavaManifestList().add(fullName);
                                saveManifestLists();
                                SketchwareUtil.toast(Helper.getResString(R.string.manage_java_added_as_activity_to_manifest, simple));
                            });
                }
                if (service) {
                    sheet.addOption(R.drawable.ic_mtrl_build, getString(R.string.manage_java_remove_service_from_manifest), null, () -> {
                        frc.getServiceManifestList().remove(fullName);
                        saveManifestLists();
                        SketchwareUtil.toast(Helper.getResString(R.string.manage_java_removed_service_from_manifest, simple));
                    });
                } else {
                    sheet.addOption(R.drawable.ic_mtrl_build, getString(R.string.manage_java_add_as_service_to_manifest),
                            getString(R.string.manager_add_service_desc), () -> {
                                frc.getJavaManifestList().remove(fullName);
                                frc.getServiceManifestList().add(fullName);
                                saveManifestLists();
                                SketchwareUtil.toast(Helper.getResString(R.string.manage_java_added_as_service_to_manifest, simple));
                            });
                }
            }
            sheet.addOption(R.drawable.ic_mtrl_edit, getString(R.string.assets_manager_rename), null, () -> showRenameDialog(position))
                    .addOption(R.drawable.ic_mtrl_checklist, getString(R.string.manager_select), getString(R.string.manager_select_desc),
                            () -> selection.start(path, Helper.getBackPressedClickListener(ManageJavaActivity.this)))
                    .addOption(R.drawable.ic_mtrl_delete, getString(R.string.common_word_delete), null, () -> showDeleteDialog(position))
                    .show();
        }

        private void itemContextMenu(View v, int position, int gravity) {
            PopupMenu popupMenu = new PopupMenu(ManageJavaActivity.this, v, gravity);
            popupMenu.inflate(R.menu.popup_menu_double);

            Menu popupMenuMenu = popupMenu.getMenu();
            popupMenuMenu.clear();

            boolean isActivityInManifest = frc.getJavaManifestList().contains(getFullName(position));
            boolean isServiceInManifest = frc.getServiceManifestList().contains(getFullName(position));

            if (!isFolder(position)) {
                if (flutter) {
                    /* Dart files have no manifest entries */
                } else if (isActivityInManifest) {
                    popupMenuMenu.add(Menu.NONE, 0, Menu.NONE, R.string.manage_java_remove_activity_from_manifest);
                } else if (!isServiceInManifest) {
                    popupMenuMenu.add(Menu.NONE, 1, Menu.NONE, R.string.manage_java_add_as_activity_to_manifest);
                }

                if (flutter) {
                    /* no services either */
                } else if (isServiceInManifest) {
                    popupMenuMenu.add(Menu.NONE, 2, Menu.NONE, R.string.manage_java_remove_service_from_manifest);
                } else if (!isActivityInManifest) {
                    popupMenuMenu.add(Menu.NONE, 3, Menu.NONE, R.string.manage_java_add_as_service_to_manifest);
                }

                popupMenuMenu.add(Menu.NONE, 4, Menu.NONE, R.string.common_word_edit);
                popupMenuMenu.add(Menu.NONE, 5, Menu.NONE, R.string.msg_edit_with);
            }

            popupMenuMenu.add(Menu.NONE, 6, Menu.NONE, R.string.assets_manager_rename);
            popupMenuMenu.add(Menu.NONE, 7, Menu.NONE, R.string.common_word_delete);

            popupMenu.setOnMenuItemClickListener(item -> {
                switch (item.getItemId()) {
                    case 1 -> {
                        frc.getJavaManifestList().add(getFullName(position));
                        FileUtil.writeFile(fpu.getManifestJava(sc_id), new Gson().toJson(frc.listJavaManifest));
                        SketchwareUtil.toast(Helper.getResString(R.string.manage_java_added_as_activity_to_manifest, getFileNameWoExt(position)));
                    }
                    case 0 -> {
                        if (frc.getJavaManifestList().remove(getFullName(position))) {
                            FileUtil.writeFile(fpu.getManifestJava(sc_id), new Gson().toJson(frc.listJavaManifest));
                            SketchwareUtil.toast(Helper.getResString(R.string.manage_java_removed_activity_from_manifest, getFileNameWoExt(position)));
                        } else {
                            SketchwareUtil.toast(Helper.getResString(R.string.manage_java_activity_not_in_manifest));
                        }
                    }
                    case 3 -> {
                        frc.getServiceManifestList().add(getFullName(position));
                        FileUtil.writeFile(fpu.getManifestService(sc_id), new Gson().toJson(frc.listServiceManifest));
                        SketchwareUtil.toast(Helper.getResString(R.string.manage_java_added_as_service_to_manifest, getFileNameWoExt(position)));
                    }
                    case 2 -> {
                        if (frc.getServiceManifestList().remove(getFullName(position))) {
                            FileUtil.writeFile(fpu.getManifestService(sc_id), new Gson().toJson(frc.listServiceManifest));
                            SketchwareUtil.toast(Helper.getResString(R.string.manage_java_removed_service_from_manifest, getFileNameWoExt(position)));
                        } else {
                            SketchwareUtil.toast(Helper.getResString(R.string.manage_java_service_not_in_manifest));
                        }
                    }
                    case 4 -> goEditFile(position);
                    case 5 -> {
                        Intent launchIntent = new Intent(Intent.ACTION_VIEW);
                        launchIntent.setDataAndType(Uri.fromFile(new File(getItem(position))), "text/plain");
                        startActivity(launchIntent);
                    }
                    case 6 -> showRenameDialog(position);
                    case 7 -> showDeleteDialog(position);
                    default -> {
                        return false;
                    }
                }

                return true;
            });

            popupMenu.show();
        }

        public class ViewHolder extends RecyclerView.ViewHolder {
            ManageJavaItemHsBinding binding;

            public ViewHolder(ManageJavaItemHsBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
