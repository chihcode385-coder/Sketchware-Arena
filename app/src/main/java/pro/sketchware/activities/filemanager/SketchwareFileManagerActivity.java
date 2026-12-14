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
 * <p>
 * With {@link #EXTRA_SC_ID} (Design drawer → File Manager) it shows the content of one project: generated source
 * code, project data (the encrypted files are shown decrypted), images, sounds, fonts, icons and the Gradle / Flutter
 * projects.
 */
public class SketchwareFileManagerActivity extends BaseAppCompatActivity {

    /** String extra: show the files of this project only. */
    public static final String EXTRA_SC_ID = "sc_id";
    /** String extra (absolute path): browse only this folder (e.g. one Android module). */
    public static final String EXTRA_ROOT_DIR = "root_dir";
    /** String extras: toolbar title / subtitle with {@link #EXTRA_ROOT_DIR}. */
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SUBTITLE = "subtitle";
    /**
     * Sketchware Arena: String[] extras – several folders shown as the top level (like project mode), with their
     * labels (e.g. the data / install folders of an app in the BlackBox emulator). {@link #EXTRA_TITLE} / subtitle apply.
     */
    public static final String EXTRA_ROOTS = "roots";
    public static final String EXTRA_ROOT_LABELS = "root_labels";
    /** Boolean extra: the files are in app-private storage (no "open with" in other apps). */
    public static final String EXTRA_PRIVATE = "private_files";
    /** Top level of project mode: the project's folders. */
    private static final File PROJECT_ROOT = new File("/:project");
    private static final List<String> ENCRYPTED_DATA = Arrays.asList("view", "logic", "file", "library", "resource", "project");
    private static final List<String> SQLITE_EXTENSIONS = Arrays.asList("db", "sqlite", "sqlite3", "db3", "database");
    private static final List<String> IMAGE_EXTENSIONS = Arrays.asList("png", "jpg", "jpeg", "webp", "gif", "bmp");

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
    @Nullable
    private String scId;
    /** project mode or {@link #EXTRA_ROOTS}: the top level lists {@link #projectRoots} */
    private boolean multiRoot;
    private boolean privateFiles;
    /** Project mode: folder → label */
    private final java.util.LinkedHashMap<File, String> projectRoots = new java.util.LinkedHashMap<>();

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

        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        privateFiles = getIntent().getBooleanExtra(EXTRA_PRIVATE, false);
        if (scId != null) {
            setupProjectRoots(scId);
            binding.rootSwitch.setVisibility(View.GONE);
            binding.toolbar.setTitle(R.string.file_manager_project_title);
            multiRoot = true;
        } else {
            String[] roots = getIntent().getStringArrayExtra(EXTRA_ROOTS);
            String[] labels = getIntent().getStringArrayExtra(EXTRA_ROOT_LABELS);
            if (roots != null && roots.length > 0) {
                for (int i = 0; i < roots.length; i++) {
                    String label = labels != null && i < labels.length ? labels[i] : new File(roots[i]).getName();
                    projectRoots.put(new File(roots[i]), label);
                }
                multiRoot = true;
                binding.rootSwitch.setVisibility(View.GONE);
                String title = getIntent().getStringExtra(EXTRA_TITLE);
                if (title != null) binding.toolbar.setTitle(title);
                String subtitle = getIntent().getStringExtra(EXTRA_SUBTITLE);
                if (subtitle != null) binding.toolbar.setSubtitle(subtitle);
            }
        }
        String rootExtra = getIntent().getStringExtra(EXTRA_ROOT_DIR);
        File customRoot = !multiRoot && rootExtra != null && !rootExtra.isEmpty() ? new File(rootExtra) : null;
        if (customRoot != null) {
            //noinspection ResultOfMethodCallIgnored
            customRoot.mkdirs();
            binding.rootSwitch.setVisibility(View.GONE);
            String title = getIntent().getStringExtra(EXTRA_TITLE);
            if (title != null) binding.toolbar.setTitle(title);
            String subtitle = getIntent().getStringExtra(EXTRA_SUBTITLE);
            if (subtitle != null) binding.toolbar.setSubtitle(subtitle);
        }
        showingAppData = !multiRoot && customRoot == null && savedInstanceState != null && savedInstanceState.getBoolean(STATE_APP_DATA);
        root = multiRoot ? PROJECT_ROOT : customRoot != null ? customRoot : getRootFor(showingAppData);
        currentDir = root;
        if (savedInstanceState != null) {
            String saved = savedInstanceState.getString(STATE_DIR);
            if (saved != null && !multiRoot && SketchwarePaths.isSameOrInside(new File(saved), root)) {
                currentDir = new File(saved);
            } else if (saved != null && multiRoot && projectRootOf(new File(saved)) != null) {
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

        /* Sketchware Arena: refresh (an app in the emulator may have changed its files) */
        binding.toolbar.getMenu().add(android.view.Menu.NONE, 1, android.view.Menu.NONE, R.string.file_manager_refresh)
                .setIcon(androidx.appcompat.content.res.AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_refresh))
                .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() != 1) return false;
            load();
            SketchwareUtil.toast(getString(R.string.file_manager_refreshed));
            return true;
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!query.isEmpty()) {
                    clearSearch();
                    load();
                } else if (multiRoot && !isProjectTop(currentDir)) {
                    currentDir = isProjectRoot(currentDir) || currentDir.getParentFile() == null ? PROJECT_ROOT : currentDir.getParentFile();
                    load();
                } else if (!multiRoot && !SketchwarePaths.samePath(currentDir.getAbsolutePath(), root.getAbsolutePath()) && currentDir.getParentFile() != null) {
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
    public void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------ project mode

    private void setupProjectRoots(String id) {
        projectRoots.put(new File(a.a.a.wq.d(id)), getString(R.string.file_manager_project_source));
        projectRoots.put(new File(a.a.a.wq.b(id)), getString(R.string.file_manager_project_data));
        projectRoots.put(new File(a.a.a.wq.g(), id), getString(R.string.file_manager_project_images));
        projectRoots.put(new File(a.a.a.wq.t(), id), getString(R.string.file_manager_project_sounds));
        projectRoots.put(new File(a.a.a.wq.d(), id), getString(R.string.file_manager_project_fonts));
        projectRoots.put(new File(a.a.a.wq.e(), id), getString(R.string.file_manager_project_icons));
        projectRoots.put(pro.sketchware.gradle.GradleBuildMode.getGradleProjectDir(id), getString(R.string.file_manager_project_gradle));
        projectRoots.put(new File(a.a.a.wq.d(id) + "-flutter"), getString(R.string.file_manager_project_flutter));
        try {
            java.util.HashMap<String, Object> info = a.a.a.lC.b(id);
            Object name = info == null ? null : info.get("my_ws_name");
            if (name != null) binding.toolbar.setSubtitle(name.toString());
        } catch (Exception ignored) {
        }
    }

    private static boolean isProjectTop(File dir) {
        return dir.getAbsolutePath().equals(PROJECT_ROOT.getAbsolutePath());
    }

    private boolean isProjectRoot(File dir) {
        for (File r : projectRoots.keySet()) {
            if (SketchwarePaths.samePath(r.getAbsolutePath(), dir.getAbsolutePath())) return true;
        }
        return false;
    }

    @Nullable
    private File projectRootOf(File file) {
        for (File r : projectRoots.keySet()) {
            if (SketchwarePaths.isSameOrInside(file, r)) return r;
        }
        return null;
    }

    /** The project's data files are encrypted: shows a decrypted, read-only copy. */
    private boolean isEncryptedData(File file) {
        return scId != null && ENCRYPTED_DATA.contains(file.getName()) && file.getParentFile() != null
                && SketchwarePaths.samePath(file.getParentFile().getAbsolutePath(), a.a.a.wq.b(scId));
    }

    private void openDecrypted(File file) {
        binding.progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            String text = null;
            try {
                text = pro.sketchware.history.ProjectHistory.decrypt(java.nio.file.Files.readAllBytes(file.toPath()));
            } catch (Exception ignored) {
            }
            File copy = new File(getCacheDir(), "project-files/" + scId + "/" + file.getName() + ".txt");
            boolean ok = text != null;
            if (ok) {
                //noinspection ResultOfMethodCallIgnored
                copy.getParentFile().mkdirs();
                FileUtil.writeFile(copy.getAbsolutePath(), text);
            }
            handler.post(() -> {
                if (isFinishing()) return;
                binding.progress.setVisibility(View.GONE);
                if (!ok) {
                    SketchwareUtil.toastError(getString(R.string.file_manager_decrypt_failed));
                    return;
                }
                SketchwareUtil.toast(getString(R.string.file_manager_decrypted_copy));
                openInEditor(copy);
            });
        });
    }

    private void showImage(File file) {
        android.widget.ImageView image = new android.widget.ImageView(this);
        image.setAdjustViewBounds(true);
        image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int pad = (int) SketchwareUtil.getDip(16);
        image.setPadding(pad, pad, pad, pad);
        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
        int sample = 1;
        while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2;
        opts.inSampleSize = sample;
        android.graphics.Bitmap bitmap = android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (bitmap == null) {
            openExternally(file, getExtension(file.getName()));
            return;
        }
        image.setImageBitmap(bitmap);
        new MaterialAlertDialogBuilder(this)
                .setTitle(file.getName())
                .setMessage(bounds.outWidth + " × " + bounds.outHeight + " · "
                        + Formatter.formatShortFileSize(this, file.length()))
                .setView(image)
                .setPositiveButton(R.string.common_word_close, null)
                .setNeutralButton(R.string.file_manager_open_with, (d, w) -> openExternally(file, getExtension(file.getName())))
                .show();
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
            if (multiRoot && isProjectTop(dir)) {
                for (File r : projectRoots.keySet()) {
                    if (!r.isDirectory()) continue;
                    if (search.isEmpty()) result.add(r);
                    else searchRecursive(r, search.toLowerCase(Locale.ROOT), result, generation);
                }
                if (!search.isEmpty()) sort(result);
            } else if (search.isEmpty()) {
                if (!dir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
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
                if (multiRoot) {
                    if (isProjectTop(dir)) binding.fab.hide();
                    else binding.fab.show();
                }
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
        if (multiRoot) {
            File r = projectRootOf(dir);
            String path = scId != null ? getString(R.string.file_manager_project_title)
                    : String.valueOf(binding.toolbar.getTitle());
            if (r != null) {
                String rel = relativePath(dir, r);
                path = projectRoots.get(r) + (rel.isEmpty() ? "" : "/" + rel);
            }
            binding.currentPath.setText(search.isEmpty() ? path : getString(R.string.file_manager_searching_in, path));
            return;
        }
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
        if (isEncryptedData(file)) {
            openDecrypted(file);
            return;
        }
        /* Sketchware Arena: SQLite databases (app databases often have no extension) */
        if ((SQLITE_EXTENSIONS.contains(extension) || extension.isEmpty()) && SqliteViewerActivity.isSqlite(file)) {
            startActivity(SqliteViewerActivity.intent(this, file));
            return;
        }
        if (IMAGE_EXTENSIONS.contains(extension) && !showingAppData) {
            showImage(file);
            return;
        }
        /* Sketchware Arena: library editors (JAR / DEX / SO) */
        switch (extension) {
            case "jar", "aar" -> {
                startActivity(pro.sketchware.libraries.editor.JarEditorActivity.intent(this, file));
                return;
            }
            case "dex" -> {
                startActivity(pro.sketchware.libraries.editor.DexEditorActivity.intent(this, file));
                return;
            }
            case "so" -> {
                startActivity(pro.sketchware.libraries.editor.SoEditorActivity.intent(this, file));
                return;
            }
            default -> {
            }
        }
        if (TEXT_EXTENSIONS.contains(extension) || extension.isEmpty() || file.length() == 0) {
            openInEditor(file);
            return;
        }
        if (showingAppData || privateFiles) {
            // Private app files can't be shared with other apps
            new MaterialAlertDialogBuilder(this)
                    .setTitle(file.getName())
                    .setMessage(R.string.file_manager_open_as_text_question)
                    .setPositiveButton(R.string.file_manager_open_as_text, (d, w) -> openInEditor(file))
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return;
        }
        openExternally(file, extension);
    }

    private void openExternally(File file, String extension) {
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
        OptionsBottomSheet sheet = new OptionsBottomSheet(this)
                .setTitle(file.getName())
                .setSubtitle(file.getAbsolutePath());
        /* Sketchware Arena: edit any file as text, SQLite viewer, copy out (e.g. from the emulator to the device) */
        if (file.isFile()) {
            sheet.addOption(R.drawable.ic_mtrl_code, R.string.file_manager_edit_text, R.string.file_manager_edit_text_desc, () -> openInEditor(file));
            if (SqliteViewerActivity.isSqlite(file)) {
                sheet.addOption(R.drawable.ic_mtrl_database_edit, R.string.file_manager_open_sqlite, R.string.file_manager_open_sqlite_desc,
                        () -> startActivity(SqliteViewerActivity.intent(this, file)));
            }
        }
        sheet.addOption(R.drawable.ic_mtrl_export, R.string.file_manager_copy_to, privateFiles ? R.string.file_manager_copy_to_desc_private
                : R.string.file_manager_copy_to_desc, () -> pickCopyTarget(file));
        if (!(multiRoot && isProjectRoot(file))) { // the project's folders themselves stay
            sheet.addOption(R.drawable.ic_mtrl_edit, R.string.file_manager_rename, R.string.file_manager_rename_desc, () -> showRenameDialog(file))
                    .addOption(R.drawable.ic_mtrl_delete, R.string.common_word_delete, R.string.file_manager_delete_desc, () -> confirmDelete(file));
        }
        sheet.show();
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
                .addOption(R.drawable.ic_mtrl_upload, R.string.t95_fm_extract_archive, R.string.t95_fm_extract_archive_desc, this::pickAndExtract)
                .show();
    }

    /* Sketchware Arena: import a ZIP / AAR / JAR by extracting its content into the current folder */
    private void pickAndExtract() {
        File destination = currentDir;
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(SelectionMode.FILE);
        options.setMultipleSelection(false);
        options.setExtensions(new String[]{"zip", "aar", "jar"});
        options.setTitle(getString(R.string.t95_fm_extract_archive));
        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFilesSelected(@NonNull List<? extends File> files) {
                if (!files.isEmpty()) extractInto(files.get(0), destination);
            }
        };
        new FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "fileManagerExtract");
    }

    private void extractInto(File archive, File destination) {
        binding.progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            int count;
            try {
                count = pro.sketchware.libraries.LocalLibraryImporter.extract(archive, destination);
            } catch (IOException e) {
                count = -1;
            }
            int extracted = count;
            handler.post(() -> {
                if (isFinishing()) return;
                if (extracted >= 0) {
                    SketchwareUtil.toast(getString(R.string.t95_fm_extracted, extracted, archive.getName()));
                } else {
                    SketchwareUtil.toastError(getString(R.string.t95_fm_extract_failed, archive.getName()));
                }
                load();
            });
        });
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

    /** Copies a file / folder to a folder chosen on the device (for the emulator: takes it out of the emulated app). */
    private void pickCopyTarget(File source) {
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(SelectionMode.FOLDER);
        options.setMultipleSelection(false);
        options.setTitle(getString(R.string.file_manager_copy_to_title, source.getName()));
        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFilesSelected(@NonNull List<? extends File> files) {
                if (files.isEmpty()) return;
                File destination = files.get(0);
                if (!destination.isDirectory()) destination = destination.getParentFile();
                if (destination == null) return;
                File target = destination;
                copyInto(source, target);
            }
        };
        new FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "fileManagerCopyTo");
    }

    private void copyInto(File source, File destination) {
        if (SketchwarePaths.isSameOrInside(destination, source)) {
            SketchwareUtil.toastError(getString(R.string.file_manager_copy_failed));
            return;
        }
        binding.progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            File target = uniqueTarget(destination, source.getName());
            boolean ok;
            try {
                FileUtil.copyDirectory(source, target);
                ok = true;
            } catch (IOException e) {
                ok = false;
            }
            boolean success = ok;
            handler.post(() -> {
                if (isFinishing()) return;
                binding.progress.setVisibility(View.GONE);
                if (success) {
                    SketchwareUtil.toast(getString(R.string.file_manager_copied_to, target.getAbsolutePath()));
                } else {
                    SketchwareUtil.toastError(getString(R.string.file_manager_copy_failed));
                }
                load();
            });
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
            String label = multiRoot && isProjectTop(currentDir) && !searchResults ? projectRoots.get(file) : null;
            holder.binding.name.setText(label != null ? label : file.getName());

            String info;
            if (searchResults && multiRoot) {
                File parent = file.getParentFile() == null ? file : file.getParentFile();
                File r = projectRootOf(parent);
                info = r == null ? parent.getAbsolutePath() : projectRoots.get(r) + "/" + relativePath(parent, r);
            } else if (label != null) {
                info = file.getAbsolutePath();
            } else if (searchResults) {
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
