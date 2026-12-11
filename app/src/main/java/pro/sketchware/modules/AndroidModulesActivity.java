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
        EdgeInsets.apply(binding.appBarLayout, binding.modulesList, null);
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
        load();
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
                confirmDelete(module);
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
