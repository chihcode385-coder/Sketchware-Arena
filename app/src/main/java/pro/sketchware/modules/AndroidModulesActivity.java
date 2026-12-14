package pro.sketchware.modules;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.activities.filemanager.SketchwareFileManagerActivity;
import pro.sketchware.databinding.ActivityAndroidModulesBinding;
import pro.sketchware.databinding.ItemAndroidModuleBinding;
import pro.sketchware.utility.EdgeInsets;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Design drawer → Android modules: the Gradle modules of the project (kept when an Android Studio project is
 * imported). Each module opens in the file browser; the switch includes / excludes it from the builds.
 */
public class AndroidModulesActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<AndroidModules.Module> modules = new ArrayList<>();
    private final Map<String, String> details = new HashMap<>();
    private final ModulesAdapter adapter = new ModulesAdapter();
    private ActivityAndroidModulesBinding binding;
    private String scId;
    private File modulesDir;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ActivityAndroidModulesBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        EdgeInsets.apply(binding.appBarLayout, binding.modulesList, binding.fab);
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        binding.modulesList.setLayoutManager(new LinearLayoutManager(this));
        binding.modulesList.setAdapter(adapter);

        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        if (scId == null) {
            finish();
            return;
        }
        modulesDir = ModuleBuildMerger.modulesDir(scId);
        try {
            HashMap<String, Object> info = a.a.a.lC.b(scId);
            Object name = info == null ? null : info.get("my_ws_name");
            if (name != null) binding.toolbar.setSubtitle(name.toString());
        } catch (Exception ignored) {
        }
        /* Sketchware Arena: import a module folder + browse all module files */
        binding.fab.setOnClickListener(v -> pickModuleFolder());
        android.view.MenuItem files = binding.toolbar.getMenu().add(android.view.Menu.NONE, 1, android.view.Menu.NONE, R.string.t94_module_browse);
        files.setIcon(R.drawable.ic_mtrl_folder_code);
        files.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() != 1) return false;
            //noinspection ResultOfMethodCallIgnored
            modulesDir.mkdirs();
            Intent intent = new Intent(this, SketchwareFileManagerActivity.class);
            intent.putExtra(SketchwareFileManagerActivity.EXTRA_ROOT_DIR, modulesDir.getAbsolutePath());
            intent.putExtra(SketchwareFileManagerActivity.EXTRA_TITLE, getString(R.string.t94_module_browse));
            intent.putExtra(SketchwareFileManagerActivity.EXTRA_SUBTITLE, getString(R.string.android_modules_title));
            startActivity(intent);
            return true;
        });
        load();
    }

    private void pickModuleFolder() {
        dev.pranav.filepicker.FilePickerOptions options = new dev.pranav.filepicker.FilePickerOptions();
        options.setSelectionMode(dev.pranav.filepicker.SelectionMode.FOLDER);
        options.setMultipleSelection(false);
        options.setTitle(getString(R.string.t94_module_import_folder));
        dev.pranav.filepicker.FilePickerCallback callback = new dev.pranav.filepicker.FilePickerCallback() {
            @Override
            public void onFilesSelected(@NonNull List<? extends File> files) {
                if (!files.isEmpty()) importModule(files.get(0));
            }
        };
        new dev.pranav.filepicker.FilePickerDialogFragment(options, callback).show(getSupportFragmentManager(), "moduleImport");
    }

    private void importModule(File source) {
        if (!AndroidModules.looksLikeModule(source)) {
            SketchwareUtil.toastError(getString(R.string.t94_module_import_invalid));
            return;
        }
        executor.execute(() -> {
            try {
                AndroidModules.Module module = AndroidModules.importModule(source, modulesDir);
                handler.post(() -> {
                    if (isFinishing()) return;
                    SketchwareUtil.toast(getString(R.string.t94_module_imported, module.gradlePath));
                    load();
                });
            } catch (IOException e) {
                handler.post(() -> SketchwareUtil.toastError(String.valueOf(e.getMessage())));
            }
        });
    }

    private void showModuleOptions(AndroidModules.Module module) {
        new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(module.gradlePath)
                .setSubtitle(details.get(module.name) == null ? "" : details.get(module.name))
                .addOption(R.drawable.ic_mtrl_folder_code, R.string.t94_module_edit, R.string.t94_module_edit_desc, () -> open(module))
                .addOption(R.drawable.ic_mtrl_text_change, R.string.t94_module_rename, 0, () ->
                        pro.sketchware.utility.OptionsBottomSheet.showTextInputDialog(this, getString(R.string.t94_module_rename),
                                getString(R.string.t94_name_hint), module.name, false, text -> {
                                    String name = text.trim();
                                    if (name.equals(module.name)) return null;
                                    String error = AndroidModules.validateNewName(modulesDir, name);
                                    if ("exists".equals(error)) return getString(R.string.t94_module_exists);
                                    if (error != null) return getString(R.string.t94_name_invalid);
                                    try {
                                        AndroidModules.renameModule(modulesDir, new ArrayList<>(modules), module, name);
                                    } catch (IOException e) {
                                        return getString(R.string.t94_rename_failed);
                                    }
                                    SketchwareUtil.toast(getString(R.string.t94_renamed, module.gradlePath));
                                    load();
                                    return null;
                                }))
                .addOption(R.drawable.ic_mtrl_delete, R.string.t94_module_delete, 0, () -> confirmDelete(module))
                .show();
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        load();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private void load() {
        executor.execute(() -> {
            List<AndroidModules.Module> list = AndroidModules.list(modulesDir);
            Map<String, String> text = new HashMap<>();
            for (AndroidModules.Module m : list) {
                String ns = m.isAndroid() ? m.namespace() : "";
                text.put(m.name, typeLabel(m.type) + (ns.isEmpty() ? "" : " · " + ns) + " · "
                        + getString(R.string.android_modules_files, AndroidModules.countFiles(m.dir))
                        + (m.isBuildable() ? "" : "\n" + getString(R.string.android_modules_not_buildable)));
            }
            handler.post(() -> {
                if (isFinishing()) return;
                modules.clear();
                modules.addAll(list);
                details.clear();
                details.putAll(text);
                adapter.notifyDataSetChanged();
                binding.empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private String typeLabel(String type) {
        return switch (type) {
            case AndroidModules.TYPE_ANDROID_LIBRARY -> getString(R.string.android_modules_type_android);
            case AndroidModules.TYPE_JAVA_LIBRARY -> getString(R.string.android_modules_type_java);
            case AndroidModules.TYPE_KOTLIN_JVM -> getString(R.string.android_modules_type_kotlin);
            case AndroidModules.TYPE_ANDROID_APP -> getString(R.string.android_modules_type_app);
            case AndroidModules.TYPE_DYNAMIC_FEATURE -> getString(R.string.android_modules_type_feature);
            default -> getString(R.string.android_modules_type_other);
        };
    }

    private void open(AndroidModules.Module module) {
        Intent intent = new Intent(this, SketchwareFileManagerActivity.class);
        intent.putExtra(SketchwareFileManagerActivity.EXTRA_ROOT_DIR, module.dir.getAbsolutePath());
        intent.putExtra(SketchwareFileManagerActivity.EXTRA_TITLE, module.gradlePath);
        intent.putExtra(SketchwareFileManagerActivity.EXTRA_SUBTITLE, getString(R.string.android_modules_title));
        startActivity(intent);
    }

    private void setEnabled(AndroidModules.Module module, boolean enabled) {
        module.enabled = enabled;
        List<AndroidModules.Module> snapshot = new ArrayList<>(modules);
        executor.execute(() -> {
            try {
                AndroidModules.save(modulesDir, snapshot);
            } catch (IOException e) {
                handler.post(() -> SketchwareUtil.toastError(e.getMessage()));
            }
        });
    }

    private void confirmDelete(AndroidModules.Module module) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(module.gradlePath)
                .setMessage(R.string.android_modules_delete_message)
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    List<AndroidModules.Module> rest = new ArrayList<>(modules);
                    rest.remove(module);
                    executor.execute(() -> {
                        AndroidModules.deleteRecursively(module.dir);
                        try {
                            AndroidModules.save(modulesDir, rest);
                        } catch (IOException ignored) {
                        }
                        handler.post(this::load);
                    });
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private class ModulesAdapter extends RecyclerView.Adapter<ModulesAdapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemAndroidModuleBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            AndroidModules.Module module = modules.get(position);
            holder.binding.name.setText(module.gradlePath);
            holder.binding.details.setText(details.get(module.name));
            holder.binding.enabled.setOnCheckedChangeListener(null);
            holder.binding.enabled.setChecked(module.enabled && module.isBuildable());
            holder.binding.enabled.setEnabled(module.isBuildable());
            holder.binding.enabled.setOnCheckedChangeListener((b, checked) -> setEnabled(module, checked));
            holder.binding.getRoot().setOnClickListener(v -> open(module));
            holder.binding.getRoot().setOnLongClickListener(v -> {
                showModuleOptions(module);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return modules.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final ItemAndroidModuleBinding binding;

            Holder(ItemAndroidModuleBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
