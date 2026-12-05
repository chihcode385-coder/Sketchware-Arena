package pro.sketchware.activities.filemanager;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import mod.hey.studios.code.SrcCodeEditor;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivitySketchwareFileManagerBinding;
import pro.sketchware.databinding.ItemFileManagerBinding;
import pro.sketchware.utility.EdgeInsets;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;

/**
 * "File Manager Sketchware": browse, search and manage the Sketchware folder (.sketchware or the
 * location chosen in settings) and the app's own private data folder.
 */
public class SketchwareFileManagerActivity extends BaseAppCompatActivity {

    private static final String STATE_DIR = "current_dir";
    private static final String STATE_APP_DATA = "app_data";
    private static final int MAX_SEARCH_RESULTS = 500;
    private static final List<String> TEXT_EXTENSIONS = Arrays.asList(
            "txt", "json", "xml", "java", "kt", "gradle", "properties", "md", "log", "csv", "html", "htm",
            "css", "js", "pro", "cfg", "conf", "ini", "yml", "yaml", "sh", "list", "logic", "view", "project",
            "resource", "library", "file");

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicInteger loadGeneration = new AtomicInteger();
    private final FilesAdapter adapter = new FilesAdapter();

    private ActivitySketchwareFileManagerBinding binding;
    private File root;
    private File currentDir;
    private boolean showingAppData;
    private String query = "";
    private Runnable pendingSearch;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ActivitySketchwareFileManagerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        EdgeInsets.apply(binding.appBarLayout, binding.filesList, binding.fab);

        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        binding.filesList.setLayoutManager(new LinearLayoutManager(this));
        binding.filesList.setAdapter(adapter);

        showingAppData = savedInstanceState != null && savedInstanceState.getBoolean(STATE_APP_DATA);
        root = getRootFor(showingAppData);
        currentDir = root;
        if (savedInstanceState != null) {
            String saved = savedInstanceState.getString(STATE_DIR);
            if (saved != null && SketchwarePaths.isSameOrInside(new File(saved), root)) {
                currentDir = new File(saved);
            }
        }

        binding.rootSwitch.setChecked(showingAppData);
        binding.rootSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            showingAppData = isChecked;
            root = getRootFor(isChecked);
            currentDir = root;
            clearSearch();
            load();
        });

        binding.searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim();
                if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
                pendingSearch = SketchwareFileManagerActivity.this::load;
                handler.postDelayed(pendingSearch, 250);
            }
        });

        binding.fab.setOnClickListener(v -> showCreateSheet());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!query.isEmpty()) {
                    clearSearch();
                    load();
                } else if (!SketchwarePaths.samePath(currentDir.getAbsolutePath(), root.getAbsolutePath()) && currentDir.getParentFile() != null) {
                    currentDir = currentDir.getParentFile();
                    load();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        load();
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        load();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_DIR, currentDir.getAbsolutePath());
        outState.putBoolean(STATE_APP_DATA, showingAppData);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    @NonNull
    private File getRootFor(boolean appData) {
        if (appData) {
            File dataDir = getDataDir();
            return dataDir != null ? dataDir : getFilesDir().getParentFile();
        }
        return SketchwarePaths.getRoot();
    }

    private void clearSearch() {
        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        query = "";
        if (binding.searchInput.getText() != null && binding.searchInput.getText().length() > 0) {
            binding.searchInput.setText("");
            if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        }
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        int generation = loadGeneration.incrementAndGet();
        File dir = currentDir;
        File rootDir = root;
        String search = query;
        updatePathLabel(dir, rootDir, search);
        binding.progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            List<File> result = new ArrayList<>();
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            if (search.isEmpty()) {
                File[] files = dir.listFiles();
                if (files != null) Collections.addAll(result, files);
                sort(result);
            } else {
                searchRecursive(dir, search.toLowerCase(Locale.ROOT), result, generation);
                sort(result);
            }
            handler.post(() -> {
                if (generation != loadGeneration.get() || isFinishing()) return;
                binding.progress.setVisibility(View.GONE);
                adapter.setFiles(result, !search.isEmpty());
                binding.emptyView.setText(search.isEmpty() ? R.string.file_manager_empty : R.string.file_manager_no_results);
                binding.emptyView.setVisibility(result.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private void searchRecursive(File dir, String needle, List<File> out, int generation) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (out.size() >= MAX_SEARCH_RESULTS || generation != loadGeneration.get()) return;
            if (file.getName().toLowerCase(Locale.ROOT).contains(needle)) out.add(file);
            if (file.isDirectory()) searchRecursive(file, needle, out, generation);
        }
    }

    private static void sort(List<File> files) {
        files.sort((a, b) -> {
            boolean aDir = a.isDirectory();
            boolean bDir = b.isDirectory();
            if (aDir != bDir) return aDir ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
    }

    private void updatePathLabel(File dir, File rootDir, String search) {
        String rootLabel = showingAppData ? getString(R.string.file_manager_root_app_data) : rootDir.getName();
        String rel = relativePath(dir, rootDir);
        String path = rel.isEmpty() ? rootLabel : rootLabel + "/" + rel;
        binding.currentPath.setText(search.isEmpty() ? path : getString(R.string.file_manager_searching_in, path));
        binding.toolbar.setSubtitle(showingAppData ? R.string.file_manager_root_app_data : R.string.file_manager_root_sketchware);
    }

    @NonNull
    private static String relativePath(File file, File rootDir) {
        String rootPath = rootDir.getAbsolutePath();
        String path = file.getAbsolutePath();
        if (path.equals(rootPath)) return "";
        if (path.startsWith(rootPath + File.separator)) return path.substring(rootPath.length() + 1);
        return path;
    }

    // ------------------------------------------------------------------ opening

    private void open(File file) {
        if (file.isDirectory()) {
            currentDir = file;
            clearSearch();
            load();
            return;
        }
        String extension = getExtension(file.getName());
        if (TEXT_EXTENSIONS.contains(extension) || file.length() == 0) {
            openInEditor(file);
            return;
        }
        if (showingAppData) {
            // Private app files can't be shared with other apps
            new MaterialAlertDialogBuilder(this)
                    .setTitle(file.getName())
                    .setMessage(R.string.file_manager_open_as_text_question)
                    .setPositiveButton(R.string.file_manager_open_as_text, (d, w) -> openInEditor(file))
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", file);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, mime == null ? "*/*" : mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, file.getName()));
        } catch (ActivityNotFoundException | IllegalArgumentException e) {
            openInEditor(file);
        }
    }

    private void openInEditor(File file) {
        Intent intent = new Intent(this, SrcCodeEditor.class);
        intent.putExtra("title", file.getName());
        intent.putExtra("content", file.getAbsolutePath());
        startActivity(intent);
    }

    @NonNull
    private static String getExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ item options

    private void showItemOptions(File file) {
        new OptionsBottomSheet(this)
                .setTitle(file.getName())
                .setSubtitle(file.getAbsolutePath())
                .addOption(R.drawable.ic_mtrl_edit, R.string.file_manager_rename, R.string.file_manager_rename_desc, () -> showRenameDialog(file))
                .addOption(R.drawable.ic_mtrl_delete, R.string.common_word_delete, R.string.file_manager_delete_desc, () -> confirmDelete(file))
                .show();
    }

    private void showRenameDialog(File file) {
        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.file_manager_rename), getString(R.string.file_manager_new_name),
                file.getName(), false, text -> {
                    String error = validateName(text);
                    if (error != null) return error;
                    if (text.equals(file.getName())) return null;
                    File target = new File(file.getParentFile(), text);
                    if (target.exists()) return getString(R.string.file_manager_name_exists);
                    if (!file.renameTo(target)) return getString(R.string.file_manager_rename_failed);
                    load();
                    return null;
                });
    }

    private void confirmDelete(File file) {
        boolean dangerous = !showingAppData && SketchwarePaths.samePath(file.getParent(), root.getAbsolutePath());
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.icon_delete)
                .setTitle(R.string.common_word_delete)
                .setMessage(getString(dangerous ? R.string.file_manager_delete_message_important : R.string.file_manager_delete_message, file.getName()))
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    binding.progress.setVisibility(View.VISIBLE);
                    executor.execute(() -> {
                        FileUtil.deleteFile(file.getAbsolutePath());
                        boolean deleted = !file.exists();
                        handler.post(() -> {
                            if (isFinishing()) return;
                            SketchwareUtil.toast(getString(deleted ? R.string.file_manager_deleted : R.string.file_manager_delete_failed, file.getName()));
                            load();
                        });
                    });
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    @Nullable
    private String validateName(String name) {
        if (name.isEmpty()) return getString(R.string.file_manager_name_empty);
        if (name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\0")) {
            return getString(R.string.file_manager_name_invalid);
        }
        return null;
    }

    // ------------------------------------------------------------------ create / import

    private void showCreateSheet() {
        new OptionsBottomSheet(this)
                .setTitle(getString(R.string.file_manager_fab))
                .setSubtitle(currentDir.getAbsolutePath())
                .addOption(R.drawable.ic_mtrl_folder, R.string.file_manager_create_folder, R.string.file_manager_create_folder_desc, () -> showCreateDialog(true))
                .addOption(R.drawable.ic_mtrl_file, R.string.file_manager_create_file, R.string.file_manager_create_file_desc, () -> showCreateDialog(false))
                .addOption(R.drawable.ic_mtrl_folder_code, R.string.file_manager_import_folder, R.string.file_manager_import_folder_desc, () -> pickAndImport(true))
                .addOption(R.drawable.ic_mtrl_download, R.string.file_manager_import_file, R.string.file_manager_import_file_desc, () -> pickAndImport(false))
                .show();
    }

    private void showCreateDialog(boolean folder) {
        File dir = currentDir;
        OptionsBottomSheet.showTextInputDialog(this,
                getString(folder ? R.string.file_manager_create_folder : R.string.file_manager_create_file),
                getString(folder ? R.string.file_manager_folder_name : R.string.file_manager_file_name),
                null, false, text -> {
                    String error = validateName(text);
                    if (error != null) return error;
                    File target = new File(dir, text);
                    if (target.exists()) return getString(R.string.file_manager_name_exists);
                    boolean created;
                    try {
                        created = folder ? target.mkdirs() : target.createNewFile();
                    } catch (IOException e) {
                        created = false;
                    }
                    if (!created) return getString(R.string.file_manager_create_failed);
                    load();
                    return null;
                });
    }

    private void pickAndImport(boolean folder) {
        File destination = currentDir;
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(folder ? SelectionMode.FOLDER : SelectionMode.FILE);
        options.setMultipleSelection(!folder);
        options.setTitle(getString(folder ? R.string.file_manager_import_folder : R.string.file_manager_import_file));

        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFilesSelected(@NonNull List<? extends File> files) {
                importFiles(new ArrayList<>(files), destination);
            }
        };
        new FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "fileManagerPicker");
    }

    private void importFiles(List<File> files, File destination) {
        if (files.isEmpty()) return;
        binding.progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            int failed = 0;
            for (File source : files) {
                if (SketchwarePaths.isSameOrInside(destination, source)) {
                    failed++; // can't copy a folder into itself
                    continue;
                }
                File target = uniqueTarget(destination, source.getName());
                try {
                    FileUtil.copyDirectory(source, target);
                } catch (IOException e) {
                    failed++;
                }
            }
            int failures = failed;
            handler.post(() -> {
                if (isFinishing()) return;
                if (failures == 0) {
                    SketchwareUtil.toast(getString(R.string.file_manager_imported, files.size()));
                } else {
                    SketchwareUtil.toastError(getString(R.string.file_manager_import_failed, failures));
                }
                load();
            });
        });
    }

    @NonNull
    private static File uniqueTarget(File dir, String name) {
        File target = new File(dir, name);
        if (!target.exists()) return target;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; ; i++) {
            target = new File(dir, base + " (" + i + ")" + ext);
            if (!target.exists()) return target;
        }
    }

    // ------------------------------------------------------------------ adapter

    private class FilesAdapter extends RecyclerView.Adapter<FilesAdapter.Holder> {

        private final List<File> files = new ArrayList<>();
        private boolean searchResults;

        @SuppressWarnings("NotifyDataSetChanged")
        void setFiles(List<File> newFiles, boolean isSearch) {
            files.clear();
            files.addAll(newFiles);
            searchResults = isSearch;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemFileManagerBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            File file = files.get(position);
            boolean dir = file.isDirectory();
            holder.binding.icon.setImageResource(dir ? R.drawable.ic_mtrl_folder : iconFor(file.getName()));
            holder.binding.name.setText(file.getName());

            String info;
            if (searchResults) {
                String rel = relativePath(file.getParentFile() == null ? file : file.getParentFile(), root);
                info = rel.isEmpty() ? "/" : rel;
            } else if (dir) {
                String[] children = file.list();
                int count = children == null ? 0 : children.length;
                info = getResources().getQuantityString(R.plurals.file_manager_items, count, count);
            } else {
                info = Formatter.formatShortFileSize(holder.itemView.getContext(), file.length())
                        + " · " + DateFormat.format("yyyy-MM-dd HH:mm", file.lastModified());
            }
            holder.binding.info.setText(info);

            int background;
            int count = files.size();
            if (count == 1) {
                background = R.drawable.project_item_shape_alone;
            } else if (position == 0) {
                background = R.drawable.project_item_shape_top;
            } else if (position == count - 1) {
                background = R.drawable.project_item_shape_bottom;
            } else {
                background = R.drawable.project_item_shape_middle;
            }
            holder.itemView.setBackgroundResource(background);
            holder.itemView.setOnClickListener(v -> open(file));
            holder.itemView.setOnLongClickListener(v -> {
                showItemOptions(file);
                return true;
            });
        }

        private int iconFor(String name) {
            String ext = getExtension(name);
            return switch (ext) {
                case "png", "jpg", "jpeg", "webp", "gif", "bmp" -> R.drawable.ic_mtrl_image;
                case "java", "kt", "xml", "json", "gradle", "js", "html", "css" -> R.drawable.ic_mtrl_code;
                default -> R.drawable.ic_mtrl_file;
            };
        }

        @Override
        public int getItemCount() {
            return files.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final ItemFileManagerBinding binding;

            Holder(ItemFileManagerBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
