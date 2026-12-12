package mod.hey.studios.activity.managers.assets;

import android.annotation.SuppressLint;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.PopupMenu;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.bumptech.glide.Glide;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import mod.hey.studios.code.SrcCodeEditor;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.DialogCreateNewFileLayoutBinding;
import pro.sketchware.databinding.DialogInputLayoutBinding;
import pro.sketchware.databinding.ManageFileBinding;
import pro.sketchware.databinding.ManageJavaItemHsBinding;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

public class ManageAssetsActivity extends BaseAppCompatActivity {

    private final ArrayList<String> currentTree = new ArrayList<>();
    private String current_path;
    private FilePathUtil fpu;
    private AssetsAdapter assetsAdapter;
    private String sc_id;

    private ManageFileBinding binding;
    private pro.sketchware.utility.PhoneImporter phoneImporter;
    /** Sketchware Arena: multi-selection (long press) with move and delete */
    private pro.sketchware.utility.ManagerFileTools.Selection selection;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ManageFileBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        sc_id = getIntent().getStringExtra("sc_id");
        Helper.fixFileprovider();
        phoneImporter = new pro.sketchware.utility.PhoneImporter(this, () -> this, () -> new File(current_path), null,
                (files, errors) -> {
                    refresh();
                    SketchwareUtil.toast(getString(R.string.manager_imported_files, files.size()));
                    if (!errors.isEmpty()) SketchwareUtil.toastError(String.join("\n", errors));
                });
        setupUI();

        fpu = new FilePathUtil();
        current_path = Uri.parse(fpu.getPathAssets(sc_id)).getPath();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (selection.isActive()) {
                    selection.clear();
                    return;
                }
                if (Objects.equals(
                        Uri.parse(current_path).getPath(),
                        Uri.parse(fpu.getPathAssets(sc_id)).getPath()
                )) {
                    finish();
                } else {
                    current_path = current_path.substring(0, current_path.lastIndexOf(File.separator));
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
                        if (assetsAdapter != null) assetsAdapter.notifyDataSetChanged();
                        if (selection.isActive()) binding.showOptionsButton.hide();
                        else binding.showOptionsButton.show();
                    }
                });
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
        binding.optionsLayout.animate()
                .translationY(isHide ? 300 : 0)
                .alpha(isHide ? 0 : 1)
                .setInterpolator(new OvershootInterpolator());

        binding.showOptionsButton.animate()
                .translationY(isHide ? 0 : 300)
                .alpha(isHide ? 1 : 0)
                .setInterpolator(new OvershootInterpolator());
    }

    /** FAB: create folder / create file / import files or a folder from the phone. */
    private void showAddSheet() {
        new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(getString(R.string.text_title_menu_assets))
                .addOption(R.drawable.ic_mtrl_folder, R.string.manager_create_folder, 0, () ->
                        pro.sketchware.utility.OptionsBottomSheet.showTextInputDialog(this, getString(R.string.manager_create_folder),
                                getString(R.string.manager_folder_name), null, false, name -> {
                                    String trimmed = name.trim();
                                    if (trimmed.isEmpty() || trimmed.contains("/")) return getString(R.string.manage_assets_invalid_name);
                                    File folder = new File(current_path, trimmed);
                                    if (folder.exists() || !folder.mkdirs()) return getString(R.string.manage_assets_invalid_name);
                                    refresh();
                                    return null;
                                }))
                .addOption(R.drawable.ic_mtrl_file, R.string.manager_create_file, 0, this::showCreateDialog)
                .addOption(R.drawable.ic_mtrl_upload, R.string.manager_import_files_phone, R.string.manager_import_files_phone_desc,
                        () -> phoneImporter.pickFiles())
                .addOption(R.drawable.ic_mtrl_folder_code, R.string.manager_import_folder_phone, R.string.manager_import_folder_phone_desc,
                        () -> phoneImporter.pickFolder())
                .addOption(R.drawable.ic_mtrl_file_present, R.string.manager_import_sketchware_picker, 0, this::showImportDialog)
                .show();
    }

    @SuppressLint("SetTextI18n")
    private void showCreateDialog() {
        DialogCreateNewFileLayoutBinding dialogBinding = DialogCreateNewFileLayoutBinding.inflate(getLayoutInflater());
        var inputText = dialogBinding.inputText;

        var dialog = new MaterialAlertDialogBuilder(this)
                .setView(dialogBinding.getRoot())
                .setTitle(R.string.assets_manager_add_new)
                .setMessage(R.string.manage_assets_create_file_add_extension)
                .setNegativeButton(R.string.common_word_cancel, (dialogInterface, i) -> dialogInterface.dismiss())
                .setPositiveButton(R.string.common_word_create, null)
                .create();

        dialog.setOnShowListener(dialogInterface -> {
            Button positiveButton = ((AlertDialog) dialogInterface).getButton(DialogInterface.BUTTON_POSITIVE);
            positiveButton.setOnClickListener(view -> {
                String editable = Helper.getText(inputText).trim();

                if (editable.isEmpty()) {
                    SketchwareUtil.toastError(Helper.getResString(R.string.manage_assets_invalid_name));
                    return;
                }

                int checkedChipId = dialogBinding.chipGroupTypes.getCheckedChipId();
                if (checkedChipId == R.id.chip_file) {
                    FileUtil.writeFile(new File(current_path, editable).getAbsolutePath(), "");
                } else if (checkedChipId == R.id.chip_folder) {
                    FileUtil.makeDir(new File(current_path, editable).getAbsolutePath());
                } else {
                    SketchwareUtil.toast(Helper.getResString(R.string.manage_assets_select_file_type));
                    return;
                }

                refresh();
                SketchwareUtil.toast(Helper.getResString(R.string.manage_assets_file_created_successfully));
                dialogInterface.dismiss();
            });
        });

        dialogBinding.chipFile.setVisibility(View.VISIBLE);
        dialogBinding.chipFolder.setVisibility(View.VISIBLE);

        dialog.setView(dialogBinding.getRoot());
        dialog.show();

        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        inputText.requestFocus();
    }

    private void showImportDialog() {
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(SelectionMode.BOTH);
        options.setMultipleSelection(true);
        options.setTitle(Helper.getResString(R.string.manage_assets_select_asset_file));

        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFilesSelected(@NotNull List<? extends File> files) {
                ExecutorService executor = Executors.newSingleThreadExecutor();
                executor.execute(() -> {
                    for (File file : files) {
                        try {
                            FileUtil.copyDirectory(file, new File(current_path, file.getName()));
                        } catch (IOException e) {
                            runOnUiThread(() -> SketchwareUtil.toastError(Helper.getResString(R.string.manage_assets_import_file_failed, e.getMessage())));
                        }
                    }
                    runOnUiThread(ManageAssetsActivity.this::refresh);
                    executor.shutdown();
                });
            }
        };

        new FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "filePicker");
    }

    private void showRenameDialog(int position) {
        DialogInputLayoutBinding dialogBinding = DialogInputLayoutBinding.inflate(getLayoutInflater());

        var inputText = dialogBinding.inputText;

        var dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.manage_assets_rename_item_title, assetsAdapter.getFileName(position)))
                .setView(dialogBinding.getRoot())
                .setNegativeButton(R.string.common_word_cancel, (dialogInterface, i) -> dialogInterface.dismiss())
                .setPositiveButton(R.string.assets_manager_rename, (dialogInterface, i) -> {
                    if (!Helper.getText(inputText).isEmpty()) {
                        FileUtil.renameFile(assetsAdapter.getItem(position), new File(current_path, Helper.getText(inputText)).getAbsolutePath());
                        refresh();
                        SketchwareUtil.toast(Helper.getResString(R.string.common_word_renamed_successfully));
                    }
                    dialogInterface.dismiss();
                })
                .create();

        inputText.setText(assetsAdapter.getFileName(position));

        dialog.show();

        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        inputText.requestFocus();
    }

    private void showDeleteDialog(int position) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(Helper.getResString(R.string.common_delete_item_title, assetsAdapter.getFileName(position)))
                .setMessage((Helper.getResString(assetsAdapter.isFolder(position) ? R.string.common_delete_folder_question : R.string.common_delete_file_question) + " " + Helper.getResString(R.string.common_action_cannot_be_undone)))
                .setPositiveButton(R.string.common_word_delete, (dialog, which) -> {
                    FileUtil.deleteFile(assetsAdapter.getItem(position));
                    refresh();
                    SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .create()
                .show();
    }

    // ------------------------------------------------------------------ Sketchware Arena: move / delete / select

    private File assetsRoot() {
        return new File(Uri.parse(fpu.getPathAssets(sc_id)).getPath());
    }

    private void moveFiles(List<File> files) {
        pro.sketchware.utility.ManagerFileTools.pickFolder(this, assetsRoot(), new File(current_path), files,
                getString(R.string.manager_move_title, files.size()), target -> {
                    List<String> errors = pro.sketchware.utility.ManagerFileTools.move(files, target, null);
                    selection.clear();
                    refresh();
                    SketchwareUtil.toast(getString(R.string.manager_moved, files.size() - errors.size()));
                    if (!errors.isEmpty()) SketchwareUtil.toastError(String.join("\n", errors));
                });
    }

    private void deleteFiles(List<File> files) {
        pro.sketchware.utility.ManagerFileTools.confirmDelete(this, files, null, () -> {
            for (File f : files) FileUtil.deleteFile(f.getAbsolutePath());
            selection.clear();
            refresh();
            SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
        });
    }

    /** Long press: the actions of one file or folder in a bottom sheet. */
    private void showItemSheet(int position) {
        String path = assetsAdapter.getItem(position);
        File file = new File(path);
        boolean folder = assetsAdapter.isFolder(position);
        pro.sketchware.utility.OptionsBottomSheet sheet = new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(file.getName())
                .setSubtitle("assets/" + pro.sketchware.utility.ManagerFileTools.relativePath(assetsRoot(), file));
        if (!folder) {
            sheet.addOption(R.drawable.ic_mtrl_edit, getString(R.string.common_word_edit), null, () -> assetsAdapter.goEditFile(position));
        } else {
            sheet.addOption(R.drawable.ic_mtrl_folder, getString(R.string.manager_open_folder), null, () -> {
                current_path = path;
                refresh();
            });
        }
        sheet.addOption(R.drawable.ic_mtrl_drive_file_move, getString(R.string.manager_move), getString(R.string.manager_move_desc),
                        () -> moveFiles(java.util.Collections.singletonList(file)))
                .addOption(R.drawable.ic_mtrl_edit, getString(R.string.assets_manager_rename), null, () -> showRenameDialog(position))
                .addOption(R.drawable.ic_mtrl_checklist, getString(R.string.manager_select), getString(R.string.manager_select_desc),
                        () -> selection.start(path, Helper.getBackPressedClickListener(this)))
                .addOption(R.drawable.ic_mtrl_delete, getString(R.string.common_word_delete), null, () -> showDeleteDialog(position))
                .show();
    }

    private void refresh() {
        if (!FileUtil.isExistFile(fpu.getPathAssets(sc_id))) {
            FileUtil.makeDir(fpu.getPathAssets(sc_id));
        }

        currentTree.clear();
        FileUtil.listDir(current_path, currentTree);
        Helper.sortPaths(currentTree);

        assetsAdapter = new AssetsAdapter();
        binding.filesListRecyclerView.setAdapter(assetsAdapter);
        if (selection != null) selection.prune();
        if (currentTree.isEmpty()) {
            binding.noContentLayout.setVisibility(View.VISIBLE);
        } else {
            binding.noContentLayout.setVisibility(View.GONE);
        }
    }

    public class AssetsAdapter extends RecyclerView.Adapter<AssetsAdapter.AssetsViewHolder> {

        private static final String[] textExtensions = {
                ".txt", ".xml", ".java", ".json", ".csv", ".html", ".css", ".js",
                ".md", ".rtf", ".log", ".sql", ".yml", ".yaml", ".properties", ".ini",
                ".kt", ".toml", ".kts", ".php", ".py", ".ts", ".md", ".sh", ".c", ".h",
                ".hpp", ".cpp"
        };

        @NonNull
        @Override
        public AssetsViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            ManageJavaItemHsBinding binding = ManageJavaItemHsBinding.inflate(inflater, parent, false);
            var layoutParams = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            binding.getRoot().setLayoutParams(layoutParams);
            return new AssetsViewHolder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull AssetsViewHolder holder, int position) {
            var item = getItem(position);
            var binding = holder.binding;

            binding.title.setText(getFileName(position));
            selection.bind(binding.getRoot(), item);
            binding.more.setVisibility(selection.isActive() ? View.GONE : View.VISIBLE);
            binding.getRoot().setOnClickListener(view -> {
                if (selection.isActive()) {
                    selection.toggle(item);
                    return;
                }
                if (isFolder(position)) {
                    current_path = getItem(position);
                    refresh();
                } else {
                    goEditFile(position);
                }
            });

            binding.getRoot().setOnLongClickListener(view -> {
                if (selection.isActive()) {
                    if (!selection.contains(item)) selection.toggle(item);
                    new pro.sketchware.utility.OptionsBottomSheet(ManageAssetsActivity.this)
                            .setTitle(getString(R.string.manager_selected_count, selection.count()))
                            .setSubtitle(selection.summary())
                            .addOption(R.drawable.ic_mtrl_drive_file_move, getString(R.string.manager_move), null, () -> moveFiles(selection.files()))
                            .addOption(R.drawable.ic_mtrl_delete, getString(R.string.common_word_delete), null, () -> deleteFiles(selection.files()))
                            .show();
                } else {
                    showItemSheet(position);
                }
                return true;
            });
            if (isFolder(position)) {
                holder.binding.icon.setImageResource(R.drawable.ic_mtrl_folder);
            } else {
                try {
                    if (FileUtil.isImageFile(item)) {
                        Glide.with(holder.binding.icon.getContext()).load(new File(item)).into(holder.binding.icon);
                    } else {
                        holder.binding.icon.setImageResource(R.drawable.ic_mtrl_file);
                    }
                } catch (Exception ignored) {
                    holder.binding.icon.setImageResource(R.drawable.ic_mtrl_file);
                }
            }
            Helper.applyRipple(holder.itemView.getContext(), holder.binding.more);
            holder.binding.more.setOnClickListener(v -> {
                PopupMenu popupMenu = new PopupMenu(holder.itemView.getContext(), v);

                if (!isFolder(position)) {
                    popupMenu.getMenu().add(0, 0, 0, R.string.common_word_edit);
                }

                popupMenu.getMenu().add(0, 1, 0, R.string.assets_manager_rename);
                popupMenu.getMenu().add(0, 2, 0, R.string.common_word_delete);

                popupMenu.setOnMenuItemClickListener(itemMenu -> {
                    switch (itemMenu.getItemId()) {
                        case 0 -> goEditFile(position);
                        case 1 -> showRenameDialog(position);
                        case 2 -> showDeleteDialog(position);
                        default -> {
                            return false;
                        }
                    }

                    return true;
                });
                popupMenu.show();
            });
        }

        @Override
        public int getItemCount() {
            return currentTree.size();
        }

        public String getItem(int position) {
            return currentTree.get(position);
        }

        public String getFileName(int position) {
            String item = getItem(position);
            return item.substring(item.lastIndexOf(File.separator) + 1);
        }

        public boolean isFolder(int position) {
            return FileUtil.isDirectory(getItem(position));
        }

        public void goEditFile(int position) {
            if (Arrays.stream(textExtensions).anyMatch(getItem(position)::endsWith)) {
                Intent launchIntent = new Intent();

                launchIntent.setClass(getApplicationContext(), SrcCodeEditor.class);
                launchIntent.putExtra("title", getFileName(position));
                launchIntent.putExtra("content", getItem(position));

                startActivity(launchIntent);
            } else {
                Intent viewIntent = new Intent(Intent.ACTION_VIEW);

                viewIntent.setDataAndType(Uri.fromFile(new File(getItem(position))), "*/*");
                viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

                startActivity(viewIntent);
            }
        }

        public static class AssetsViewHolder extends RecyclerView.ViewHolder {
            ManageJavaItemHsBinding binding;

            public AssetsViewHolder(ManageJavaItemHsBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
