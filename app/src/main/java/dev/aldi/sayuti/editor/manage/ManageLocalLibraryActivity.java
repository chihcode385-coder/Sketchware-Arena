package dev.aldi.sayuti.editor.manage;

import static dev.aldi.sayuti.editor.manage.LocalLibrariesUtil.createLibraryMap;
import static dev.aldi.sayuti.editor.manage.LocalLibrariesUtil.deleteSelectedLocalLibraries;
import static dev.aldi.sayuti.editor.manage.LocalLibrariesUtil.getAllLocalLibraries;
import static dev.aldi.sayuti.editor.manage.LocalLibrariesUtil.getLocalLibFile;
import static dev.aldi.sayuti.editor.manage.LocalLibrariesUtil.getLocalLibraries;
import static dev.aldi.sayuti.editor.manage.LocalLibrariesUtil.rewriteLocalLibFile;

import android.os.Bundle;
import android.os.Handler;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.Gson;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;

import a.a.a.MA;
import a.a.a.UiUtils;
import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.project.ProjectSettings;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.ManageLocallibrariesBinding;
import pro.sketchware.databinding.ViewItemLocalLibBinding;
import pro.sketchware.databinding.ViewItemLocalLibSearchBinding;
import pro.sketchware.utility.AnalyticsHelper;
import pro.sketchware.utility.SketchwareUtil;

public class ManageLocalLibraryActivity extends BaseAppCompatActivity {
    private final LibraryAdapter adapter = new LibraryAdapter();
    private final SearchAdapter searchAdapter = new SearchAdapter();
    private ArrayList<HashMap<String, Object>> projectUsedLibs;
    private boolean notAssociatedWithProject;
    private boolean searchBarExpanded;
    private BuildSettings buildSettings;
    private ManageLocallibrariesBinding binding;
    private String scId;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ManageLocallibrariesBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        {
            View view1 = binding.searchBar;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) view1.getLayoutParams();

            int end = lp.getMarginEnd();
            int start = lp.getMarginStart();

            ViewCompat.setOnApplyWindowInsetsListener(view1, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.displayCutout());
                lp.setMarginEnd(end + insets.right);
                lp.setMarginStart(start + insets.left);
                v.setLayoutParams(lp);
                return i;
            });
        }

        {
            View view1 = binding.contextualToolbarContainer;
            int left = view1.getPaddingLeft();
            int top = view1.getPaddingTop();
            int right = view1.getPaddingRight();
            int bottom = view1.getPaddingBottom();

            ViewCompat.setOnApplyWindowInsetsListener(view1, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(left + insets.left, top + insets.top, right + insets.right, bottom);
                return i;
            });
        }

        {
            View view1 = binding.librariesList;
            int left = view1.getPaddingLeft();
            int top = view1.getPaddingTop();
            int right = view1.getPaddingRight();
            int bottom = view1.getPaddingBottom();

            ViewCompat.setOnApplyWindowInsetsListener(view1, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(left + insets.left, top, right + insets.right, bottom + insets.bottom);
                return i;
            });
        }

        {
            View view1 = binding.searchList;
            int left = view1.getPaddingLeft();
            int top = view1.getPaddingTop();
            int right = view1.getPaddingRight();
            int bottom = view1.getPaddingBottom();

            ViewCompat.setOnApplyWindowInsetsListener(view1, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(left + insets.left, top, right + insets.right, bottom + insets.bottom);
                return i;
            });
        }

        {
            View view1 = binding.downloadLibraryButton;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) view1.getLayoutParams();
            int bottom = lp.bottomMargin;

            ViewCompat.setOnApplyWindowInsetsListener(view1, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars());
                lp.bottomMargin = bottom + insets.bottom;
                v.setLayoutParams(lp);
                return i;
            });
        }

        if (getIntent().hasExtra("sc_id")) {
            scId = Objects.requireNonNull(getIntent().getStringExtra("sc_id"));
            buildSettings = new BuildSettings(scId);
            notAssociatedWithProject = scId.equals("system");
        }
        if (scId != null && !notAssociatedWithProject) {
            /* Sketchware Arena: paste build.gradle, updates, duplicate classes, annotation processors, AI */
            pro.sketchware.libraries.LibraryTools.addMenu(this, binding.searchBar, scId, this::runLoadLocalLibrariesTask);
        }

        adapter.setOnLocalLibrarySelectedStateChangedListener(item -> {
            long selectedItemCount = getSelectedLocalLibrariesCount();
            if (selectedItemCount > 0 && adapter.isSelectionModeEnabled) {
                binding.contextualToolbar.setTitle(String.valueOf(selectedItemCount));
                expandContextualToolbar();
            } else {
                adapter.isSelectionModeEnabled = false;
                collapseContextualToolbar();
            }
        });

        binding.librariesList.setAdapter(adapter);
        binding.searchList.setAdapter(searchAdapter);

        binding.searchBar.setNavigationOnClickListener(v -> {
            if (!UiUtils.a()) {
                getOnBackPressedDispatcher().onBackPressed();
            }
        });

        binding.contextualToolbar.setNavigationOnClickListener(v -> hideContextualToolbarAndClearSelection());
        binding.contextualToolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_select_all) {
                setLocalLibrariesSelected(true);
                binding.contextualToolbar.setTitle(String.valueOf(getSelectedLocalLibrariesCount()));
                return true;
            } else if (id == R.id.action_delete_selected_local_libraries) {
                k();
                Executors.newSingleThreadExecutor().execute(() -> {
                    deleteSelectedLocalLibraries(scId, adapter.getLocalLibraries(), projectUsedLibs);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        h();
                        SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
                        adapter.isSelectionModeEnabled = false;
                        adapter.notifyDataSetChanged();
                        collapseContextualToolbar();
                    });
                });

                return true;
            }
            return false;
        });

        /* Sketchware Arena: the FAB opens download / import / create */
        binding.downloadLibraryButton.setText(R.string.t95_lib_fab);
        binding.downloadLibraryButton.setIconResource(R.drawable.ic_mtrl_add);
        binding.downloadLibraryButton.setOnClickListener(v -> showAddLibrarySheet());

        binding.searchView.getEditText().addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String value = s.toString().trim();
                searchAdapter.filter(getAdapterLocalLibraries(), value);
                if (value.length() > 2) {
                    AnalyticsHelper.logFeatureSearch(ManageLocalLibraryActivity.this, value, "local_libraries");
                }
            }

            @Override
            public void onTextChanged(CharSequence newText, int start, int before, int count) {
            }
        });

        runLoadLocalLibrariesTask();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (searchBarExpanded) {
                    hideContextualToolbarAndClearSelection();
                } else if (binding.searchView.isShowing()) {
                    binding.searchView.hide();
                } else {
                    finish();
                }
            }
        });
    }

    private final androidx.activity.result.ActivityResultLauncher<android.content.Intent> mavenSearchLauncher =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                android.content.Intent data = result.getData();
                String dependency = data.getStringExtra(pro.sketchware.libraries.MavenSearchActivity.RESULT_DEPENDENCY);
                if (dependency != null || data.getBooleanExtra(pro.sketchware.libraries.MavenSearchActivity.RESULT_MANUAL, false)) {
                    openLibraryDownloader(dependency, data.getBooleanExtra(pro.sketchware.libraries.MavenSearchActivity.RESULT_SKIP_DEPENDENCIES, false));
                }
            });

    private void openLibraryDownloader(@Nullable String dependency, boolean skipDependencies) {
        if (getSupportFragmentManager().findFragmentByTag("library_downloader_dialog") != null) {
            return;
        }

        Bundle bundle = new Bundle();
        bundle.putBoolean("notAssociatedWithProject", notAssociatedWithProject);
        bundle.putSerializable("buildSettings", buildSettings);
        bundle.putString("localLibFile", getLocalLibFile(scId).getAbsolutePath());
        bundle.putInt("minSdk", new ProjectSettings(scId).getMinSdkVersion());
        bundle.putString("scId", scId);
        if (dependency != null) {
            bundle.putString("dependency", dependency);
            bundle.putBoolean("skipDependencies", skipDependencies);
        }

        LibraryDownloaderDialogFragment fragment = new LibraryDownloaderDialogFragment();
        fragment.setArguments(bundle);
        fragment.setOnLibraryDownloadedTask(this::runLoadLocalLibrariesTask);
        fragment.show(getSupportFragmentManager(), "library_downloader_dialog");
    }

    private void runLoadLocalLibrariesTask() {
        k();
        new Handler().postDelayed(() -> new LoadLocalLibrariesTask(this).execute(), 500L);
    }

    private List<LocalLibrary> getAdapterLocalLibraries() {
        return adapter.getLocalLibraries();
    }

    private void hideContextualToolbarAndClearSelection() {
        adapter.isSelectionModeEnabled = false;
        if (collapseContextualToolbar()) {
            setLocalLibrariesSelected(false);
        }
    }

    public void setLocalLibrariesSelected(boolean selected) {
        for (LocalLibrary library : getAdapterLocalLibraries()) {
            library.setSelected(selected);
        }
        adapter.notifyDataSetChanged();
    }

    private void expandContextualToolbar() {
        searchBarExpanded = true;
        binding.searchBar.expand(binding.contextualToolbarContainer, binding.appBarLayout);
    }

    private boolean collapseContextualToolbar() {
        searchBarExpanded = false;
        return binding.searchBar.collapse(binding.contextualToolbarContainer, binding.appBarLayout);
    }

    private long getSelectedLocalLibrariesCount() {
        long count = 0;
        for (LocalLibrary library : getAdapterLocalLibraries()) {
            if (library.isSelected()) {
                count++;
            }
        }
        return count;
    }

    // This method is running from the background thread.
    // So, every UI operation must be called inside `runOnUiThread`.
    private void loadLibraries() {
        var localLibraries = getAllLocalLibraries();
        if (!notAssociatedWithProject) {
            projectUsedLibs = getLocalLibraries(scId);
        }

        //This code helps in sorting the list of local libraries to display enabled libraries first.
        localLibraries.sort((lib1, lib2) -> {
            boolean isEnabled1 = isUsedLibrary(lib1.getName());
            boolean isEnabled2 = isUsedLibrary(lib2.getName());
            return Boolean.compare(isEnabled2, isEnabled1);
        });

        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            adapter.setLocalLibraries(localLibraries);
            binding.noContentLayout.setVisibility(localLibraries.isEmpty() ? View.VISIBLE : View.GONE);
        });
    }

    // ------------------------------------------------------------------ Sketchware Arena: add / import / create

    /** Library whose files are being edited in the file manager / JAR / DEX editor (checked when it returns). */
    @Nullable
    private String editedLibrary;

    private final androidx.activity.result.ActivityResultLauncher<android.content.Intent> libraryEditLauncher =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> {
                String name = editedLibrary;
                editedLibrary = null;
                if (name != null) afterLibraryEdited(name, false);
            });

    private int libraryMinSdk() {
        if (scId == null || notAssociatedWithProject) return com.besome.sketch.Config.MIN_SUPPORTED_SDK_VERSION;
        return new ProjectSettings(scId).getMinSdkVersion();
    }

    private void showAddLibrarySheet() {
        new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(getString(R.string.t95_lib_fab))
                .addOption(R.drawable.ic_mtrl_download, R.string.t95_lib_download, R.string.t95_lib_download_desc, () -> {
                    ArrayList<String> installed = new ArrayList<>();
                    for (LocalLibrary library : getAdapterLocalLibraries()) installed.add(library.getName());
                    mavenSearchLauncher.launch(pro.sketchware.libraries.MavenSearchActivity.intent(this, installed));
                })
                .addOption(R.drawable.ic_mtrl_upload, R.string.t95_lib_import, R.string.t95_lib_import_desc, this::pickLibraryToImport)
                .addOption(R.drawable.ic_mtrl_folder_code, R.string.t95_lib_create, R.string.t95_lib_create_desc, this::showCreateLibraryDialog)
                .show();
    }

    private void pickLibraryToImport() {
        dev.pranav.filepicker.FilePickerOptions options = new dev.pranav.filepicker.FilePickerOptions();
        options.setSelectionMode(dev.pranav.filepicker.SelectionMode.BOTH);
        options.setMultipleSelection(false);
        options.setTitle(getString(R.string.t95_lib_import_pick));
        dev.pranav.filepicker.FilePickerCallback callback = new dev.pranav.filepicker.FilePickerCallback() {
            @Override
            public void onFilesSelected(@NonNull List<? extends java.io.File> files) {
                if (files.isEmpty()) return;
                java.io.File source = files.get(0);
                if (!pro.sketchware.libraries.LocalLibraryImporter.isSupported(source)) {
                    SketchwareUtil.toastError(getString(R.string.t95_lib_import_unsupported));
                    return;
                }
                askNameAndImport(source);
            }
        };
        new dev.pranav.filepicker.FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "importLibraryPicker");
    }

    private void askNameAndImport(java.io.File source) {
        String suggested = pro.sketchware.libraries.LocalLibraryImporter.suggestName(source.getName());
        pro.sketchware.utility.OptionsBottomSheet.showTextInputDialog(this, getString(R.string.t95_lib_import),
                getString(R.string.t94_name_hint), suggested, false, text -> {
                    String name = text.trim();
                    String error = LocalLibrariesUtil.validateLibraryName(name);
                    if (error != null) return error;
                    runLibraryTask(getString(R.string.t95_lib_importing, source.getName()), log -> {
                        pro.sketchware.libraries.LocalLibraryImporter.importLibrary(source,
                                LocalLibrariesUtil.getLibraryDir(name), libraryMinSdk(), log);
                        LocalLibrariesUtil.refreshLibraryInProjects(name);
                    }, () -> SketchwareUtil.toast(getString(R.string.t95_lib_imported, name)));
                    return null;
                });
    }

    private void showCreateLibraryDialog() {
        pro.sketchware.utility.OptionsBottomSheet.showTextInputDialog(this, getString(R.string.t95_lib_create),
                getString(R.string.t94_name_hint), null, false, text -> {
                    String name = text.trim();
                    String error = LocalLibrariesUtil.validateLibraryName(name);
                    if (error != null) return error;
                    try {
                        pro.sketchware.libraries.LocalLibraryImporter.createEmpty(LocalLibrariesUtil.getLibraryDir(name));
                    } catch (java.io.IOException e) {
                        return String.valueOf(e.getMessage());
                    }
                    runLoadLocalLibrariesTask();
                    SketchwareUtil.toast(getString(R.string.t95_lib_created, name));
                    openLibraryFiles(name);
                    return null;
                });
    }

    /** The file manager on the library's folder (create / import files and folders, extract ZIP / AAR). */
    private void openLibraryFiles(String name) {
        android.content.Intent intent = new android.content.Intent(this,
                pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.class);
        intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_ROOT_DIR,
                LocalLibrariesUtil.getLibraryDir(name).getAbsolutePath());
        intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_TITLE, name);
        intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_SUBTITLE,
                getString(R.string.t94_lib_editor));
        editedLibrary = name;
        libraryEditLauncher.launch(intent);
    }

    private void editLibraryFile(String name, String fileName) {
        java.io.File file = new java.io.File(LocalLibrariesUtil.getLibraryDir(name), fileName);
        editedLibrary = name;
        libraryEditLauncher.launch(fileName.endsWith(".dex")
                ? pro.sketchware.libraries.editor.DexEditorActivity.intent(this, file)
                : pro.sketchware.libraries.editor.JarEditorActivity.intent(this, file));
    }

    /**
     * After the library's files were edited: config from the manifest, a new classes.dex if classes.jar changed
     * (or {@code forceDex}), and the projects' entries of the library updated.
     */
    private void afterLibraryEdited(String name, boolean forceDex) {
        java.io.File dir = LocalLibrariesUtil.getLibraryDir(name);
        if (!dir.isDirectory()) {
            runLoadLocalLibrariesTask();
            return;
        }
        boolean dex = forceDex || pro.sketchware.libraries.LocalLibraryImporter.needsDex(dir);
        if (!dex) {
            pro.sketchware.libraries.LocalLibraryImporter.writeConfig(dir);
            Executors.newSingleThreadExecutor().execute(() -> LocalLibrariesUtil.refreshLibraryInProjects(name));
            runLoadLocalLibrariesTask();
            return;
        }
        runLibraryTask(getString(R.string.t95_lib_dexing, name), log -> {
            pro.sketchware.libraries.LocalLibraryImporter.writeConfig(dir);
            pro.sketchware.libraries.LocalLibraryImporter.dex(dir, libraryMinSdk(), log);
            LocalLibrariesUtil.refreshLibraryInProjects(name);
        }, () -> SketchwareUtil.toast(getString(R.string.t95_lib_dexed, name)));
    }

    private interface LibraryTask {
        void run(pro.sketchware.libraries.LocalLibraryImporter.Log log) throws Exception;
    }

    /** Runs file / D8 work with a progress dialog that shows its log; errors are shown with the log. */
    private void runLibraryTask(String title, LibraryTask task, Runnable onSuccess) {
        android.widget.TextView logView = new android.widget.TextView(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        logView.setPadding(pad, pad / 2, pad, 0);
        logView.setTextIsSelectable(true);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextSize(12);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(logView);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setView(scroll)
                .setCancelable(false)
                .show();
        StringBuilder text = new StringBuilder();
        pro.sketchware.libraries.LocalLibraryImporter.Log log = line -> runOnUiThread(() -> {
            text.append(line).append('\n');
            logView.setText(text);
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        });
        Executors.newSingleThreadExecutor().execute(() -> {
            Throwable error = null;
            try {
                task.run(log);
            } catch (Throwable t) {
                error = t;
            }
            Throwable failure = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                dialog.dismiss();
                runLoadLocalLibrariesTask();
                if (failure == null) {
                    onSuccess.run();
                } else {
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.t95_lib_task_failed)
                            .setMessage(text + "\n" + failure)
                            .setPositiveButton(R.string.common_word_close, null)
                            .show();
                }
            });
        });
    }

    /* Sketchware Arena: long-press sheet of a local library */
    private void showLibraryOptions(LocalLibrary library, Runnable startSelection) {
        String name = library.getName();
        java.io.File dir = LocalLibrariesUtil.getLibraryDir(name);
        pro.sketchware.utility.OptionsBottomSheet sheet = new pro.sketchware.utility.OptionsBottomSheet(this);
        if (new java.io.File(dir, "classes.jar").isFile()) {
            sheet.addOption(R.drawable.ic_mtrl_code, R.string.t95_lib_edit_jar, R.string.t95_lib_edit_jar_desc,
                    () -> editLibraryFile(name, "classes.jar"));
        }
        if (new java.io.File(dir, "classes.dex").isFile()) {
            sheet.addOption(R.drawable.ic_mtrl_code, R.string.t95_lib_edit_dex, R.string.t95_lib_edit_dex_desc,
                    () -> editLibraryFile(name, "classes.dex"));
        }
        if (new java.io.File(dir, "classes.jar").isFile()) {
            sheet.addOption(R.drawable.ic_mtrl_build, R.string.t95_lib_rebuild_dex, R.string.t95_lib_rebuild_dex_desc,
                    () -> afterLibraryEdited(name, true));
        }
        sheet
                .setTitle(name)
                .setSubtitle(library.getSize())
                .addOption(R.drawable.ic_mtrl_folder_code, R.string.t94_lib_editor, R.string.t94_lib_editor_desc, () -> openLibraryFiles(name))
                .addOption(R.drawable.ic_mtrl_edit, R.string.t94_lib_rename, 0, () ->
                        pro.sketchware.utility.OptionsBottomSheet.showTextInputDialog(this, getString(R.string.t94_lib_rename),
                                getString(R.string.t94_name_hint), name, false, text -> {
                                    String newName = text.trim();
                                    if (newName.equals(name)) return null;
                                    String error = LocalLibrariesUtil.validateLibraryName(newName);
                                    if (error != null) return error;
                                    if (!LocalLibrariesUtil.renameLibrary(name, newName)) {
                                        return getString(R.string.t94_rename_failed);
                                    }
                                    SketchwareUtil.toast(getString(R.string.t94_renamed, newName));
                                    runLoadLocalLibrariesTask();
                                    return null;
                                }))
                .addOption(R.drawable.ic_mtrl_delete, R.string.t94_lib_delete, 0, () -> {
                    String message = getString(R.string.t94_delete_confirm, name);
                    if (isUsedLibrary(name)) {
                        message += "\n\n" + Helper.getResString(R.string.local_library_library_in_use_warning, name);
                    }
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.t94_lib_delete)
                            .setMessage(message)
                            .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                                k();
                                Executors.newSingleThreadExecutor().execute(() -> {
                                    LocalLibrariesUtil.deleteLibrary(name, notAssociatedWithProject ? null : scId,
                                            notAssociatedWithProject ? null : projectUsedLibs);
                                    runOnUiThread(() -> {
                                        if (isFinishing() || isDestroyed()) return;
                                        h();
                                        SketchwareUtil.toast(Helper.getResString(R.string.common_word_deleted_successfully));
                                        runLoadLocalLibrariesTask();
                                    });
                                });
                            })
                            .setNegativeButton(R.string.common_word_cancel, null)
                            .show();
                })
                .addOption(R.drawable.ic_mtrl_check, R.string.t94_lib_select, R.string.t94_lib_select_desc, startSelection)
                .show();
    }

    private boolean isUsedLibrary(String libraryName) {
        if (!notAssociatedWithProject) {
            for (Map<String, Object> libraryMap : projectUsedLibs) {
                if (libraryName.equals(libraryMap.get("name").toString())) {
                    return true;
                }
            }
        }
        return false;
    }

    public interface OnLocalLibrarySelectedStateChangedListener {
        void invoke(LocalLibrary library);
    }

    private static class LoadLocalLibrariesTask extends MA {
        private final WeakReference<ManageLocalLibraryActivity> activity;

        public LoadLocalLibrariesTask(ManageLocalLibraryActivity activity) {
            super(activity);
            this.activity = new WeakReference<>(activity);
            activity.addTask(this);
        }

        @Override
        public void a() {
            activity.get().h();
        }

        @Override
        public void a(String idk) {
            activity.get().h();
        }

        @Override
        public void b() {
            try {
                activity.get().loadLibraries();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    public class LibraryAdapter extends RecyclerView.Adapter<LibraryAdapter.ViewHolder> {
        private final List<LocalLibrary> localLibraries = new ArrayList<>();
        public boolean isSelectionModeEnabled;
        private @Nullable OnLocalLibrarySelectedStateChangedListener onLocalLibrarySelectedStateChangedListener;

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new ViewHolder(ViewItemLocalLibBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(ViewHolder holder, int position) {
            var binding = holder.binding;
            var library = localLibraries.get(position);

            binding.libraryName.setText(library.getName());
            binding.librarySize.setText(library.getSize());
            binding.libraryName.setSelected(true);
            bindSelectedState(binding.card, library);

            binding.card.setOnClickListener(v -> {
                if (isSelectionModeEnabled) {
                    toggleLocalLibrary(binding.card, library, onLocalLibrarySelectedStateChangedListener);
                } else if (!notAssociatedWithProject) {
                    binding.materialSwitch.performClick();
                }
            });

            binding.card.setOnLongClickListener(v -> {
                if (isSelectionModeEnabled) {
                    return false;
                }
                /* Sketchware Arena: library actions (editor, rename, delete, select) */
                showLibraryOptions(library, () -> {
                    isSelectionModeEnabled = true;
                    toggleLocalLibrary(binding.card, library, onLocalLibrarySelectedStateChangedListener);
                });
                return true;
            });

            binding.materialSwitch.setChecked(false);
            if (!notAssociatedWithProject) {

                binding.materialSwitch.setOnClickListener(v -> onItemClicked(binding, library.getName()));

                for (Map<String, Object> libraryMap : projectUsedLibs) {
                    if (library.getName().equals(libraryMap.get("name").toString())) {
                        binding.materialSwitch.setChecked(true);
                    }
                }
            } else {
                binding.materialSwitch.setEnabled(false);
            }
        }

        @Override
        public int getItemCount() {
            return localLibraries.isEmpty() ? 0 : localLibraries.size();
        }

        public void setOnLocalLibrarySelectedStateChangedListener(
                @Nullable OnLocalLibrarySelectedStateChangedListener onLocalLibrarySelectedStateChangedListener) {
            this.onLocalLibrarySelectedStateChangedListener = onLocalLibrarySelectedStateChangedListener;
        }

        private void toggleLocalLibrary(MaterialCardView card, LocalLibrary library,
                                        @Nullable OnLocalLibrarySelectedStateChangedListener onLocalLibrarySelectedStateChangedListener) {
            library.setSelected(!library.isSelected());
            bindSelectedState(card, library);
            if (onLocalLibrarySelectedStateChangedListener != null) {
                onLocalLibrarySelectedStateChangedListener.invoke(library);
            }
            if (library.isSelected() && isUsedLibrary(library.getName())) {
                new MaterialAlertDialogBuilder(ManageLocalLibraryActivity.this)
                        .setTitle(R.string.common_word_warning)
                        .setMessage(Helper.getResString(R.string.local_library_library_in_use_warning, library.getName()))
                        .setPositiveButton(R.string.common_word_yes, (dialog, which) -> dialog.dismiss())
                        .setNegativeButton(R.string.common_word_cancel, (dialog, which) -> {
                            toggleLocalLibrary(card, library, onLocalLibrarySelectedStateChangedListener);
                            dialog.dismiss();
                        })
                        .show();
            }
        }

        private void bindSelectedState(MaterialCardView card, LocalLibrary library) {
            card.setChecked(library.isSelected());
        }

        private void onItemClicked(ViewItemLocalLibBinding binding, String name) {
            HashMap<String, Object> localLibrary;
            if (!binding.materialSwitch.isChecked()) {
                // Remove the library from the list
                int indexToRemove = -1;
                for (int i = 0; i < projectUsedLibs.size(); i++) {
                    Map<String, Object> libraryMap = projectUsedLibs.get(i);
                    if (name.equals(libraryMap.get("name").toString())) {
                        indexToRemove = i;
                        break;
                    }
                }
                if (indexToRemove != -1) {
                    projectUsedLibs.remove(indexToRemove);
                }
            } else {
                // Add the library to the list
                // Here, we need to find the dependency string if it exists
                String dependency = null;
                for (Map<String, Object> libraryMap : projectUsedLibs) {
                    if (name.equals(libraryMap.get("name").toString())) {
                        dependency = (String) libraryMap.get("dependency");
                        break;
                    }
                }
                localLibrary = createLibraryMap(name, dependency);
                projectUsedLibs.add(localLibrary);
                AnalyticsHelper.logAddLibrary(ManageLocalLibraryActivity.this, name, "local_library");
            }
            rewriteLocalLibFile(scId, new Gson().toJson(projectUsedLibs));
        }

        public List<LocalLibrary> getLocalLibraries() {
            return localLibraries;
        }

        public void setLocalLibraries(List<LocalLibrary> localLibraries) {
            this.localLibraries.clear();
            this.localLibraries.addAll(localLibraries);
            notifyDataSetChanged();
        }

        public static class ViewHolder extends RecyclerView.ViewHolder {
            private final ViewItemLocalLibBinding binding;

            public ViewHolder(@NonNull ViewItemLocalLibBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }

    public class SearchAdapter extends RecyclerView.Adapter<SearchAdapter.ViewHolder> {
        private final List<LocalLibrary> filteredLocalLibraries = new ArrayList<>();

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            var binding = ViewItemLocalLibSearchBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
            return new ViewHolder(binding);
        }

        @Override
        public void onBindViewHolder(ViewHolder holder, int position) {
            var binding = holder.binding;
            var library = filteredLocalLibraries.get(position);

            binding.libraryName.setText(library.getName());
            binding.librarySize.setText(library.getSize());
            binding.libraryName.setSelected(true);

            binding.materialSwitch.setChecked(false);
            if (!notAssociatedWithProject) {

                binding.getRoot().setOnClickListener(v -> binding.materialSwitch.performClick());

                binding.materialSwitch.setOnClickListener(v -> {
                    onItemClicked(binding, library.getName());
                    adapter.notifyItemChanged(position);
                });

                for (Map<String, Object> libraryMap : projectUsedLibs) {
                    if (library.getName().equals(libraryMap.get("name").toString())) {
                        binding.materialSwitch.setChecked(true);
                    }
                }
            } else {
                binding.materialSwitch.setEnabled(false);
            }
        }

        @Override
        public int getItemCount() {
            return filteredLocalLibraries.isEmpty() ? 0 : filteredLocalLibraries.size();
        }

        private void onItemClicked(ViewItemLocalLibSearchBinding binding, String name) {
            HashMap<String, Object> localLibrary;
            if (!binding.materialSwitch.isChecked()) {
                // Remove the library from the list
                int indexToRemove = -1;
                for (int i = 0; i < projectUsedLibs.size(); i++) {
                    Map<String, Object> libraryMap = projectUsedLibs.get(i);
                    if (name.equals(libraryMap.get("name").toString())) {
                        indexToRemove = i;
                        break;
                    }
                }
                if (indexToRemove != -1) {
                    projectUsedLibs.remove(indexToRemove);
                }
            } else {
                // Add the library to the list
                // Here, we need to find the dependency string if it exists
                String dependency = null;
                for (Map<String, Object> libraryMap : projectUsedLibs) {
                    if (name.equals(libraryMap.get("name").toString())) {
                        dependency = (String) libraryMap.get("dependency");
                        break;
                    }
                }
                localLibrary = createLibraryMap(name, dependency);
                projectUsedLibs.add(localLibrary);
                AnalyticsHelper.logAddLibrary(ManageLocalLibraryActivity.this, name, "local_library");
            }
            rewriteLocalLibFile(scId, new Gson().toJson(projectUsedLibs));
        }

        public void filter(List<LocalLibrary> localLibraries, String query) {
            filteredLocalLibraries.clear();
            if (query.isEmpty()) {
                filteredLocalLibraries.addAll(localLibraries);
            } else {
                for (LocalLibrary library : localLibraries) {
                    if (library.getName().toLowerCase().contains(query.toLowerCase())) {
                        filteredLocalLibraries.add(library);
                    }
                }
            }
            // Sorts the filtered search results to ensure enabled libraries still appear at the top.
            filteredLocalLibraries.sort((lib1, lib2) -> {
                boolean isEnabled1 = isUsedLibrary(lib1.getName());
                boolean isEnabled2 = isUsedLibrary(lib2.getName());
                return Boolean.compare(isEnabled2, isEnabled1);
            });

            notifyDataSetChanged();
        }

        public static class ViewHolder extends RecyclerView.ViewHolder {
            private final ViewItemLocalLibSearchBinding binding;

            public ViewHolder(@NonNull ViewItemLocalLibSearchBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
