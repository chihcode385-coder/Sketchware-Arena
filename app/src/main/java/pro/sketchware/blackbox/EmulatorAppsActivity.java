package pro.sketchware.blackbox;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityEmulatorAppsBinding;
import pro.sketchware.databinding.ItemEmulatorAppBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Apps installed inside the embedded BlackBox engine: open, uninstall, or install another APK.
 */
public class EmulatorAppsActivity extends BaseAppCompatActivity {

    private ActivityEmulatorAppsBinding binding;
    private final List<AppEntry> apps = new ArrayList<>();
    private final Adapter adapter = new Adapter();

    private record AppEntry(String packageName, CharSequence label, @Nullable Drawable icon) {
    }

    private final ActivityResultLauncher<String> pickApk = registerForActivityResult(
            new ActivityResultContracts.GetContent(), this::onApkPicked);

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityEmulatorAppsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        binding.list.setLayoutManager(new LinearLayoutManager(this));
        binding.list.setAdapter(adapter);
        binding.fab.setOnClickListener(v -> {
            if (EmbeddedBlackBox.checkAllFilesAccess(this)) {
                pickApk.launch("application/vnd.android.package-archive");
            }
        });
        // Sketchware Arena: logcat + crash capture of the guest apps
        BlackBoxLogcat.get(this).start();
        binding.toolbar.getMenu().add(android.view.Menu.NONE, 1, android.view.Menu.NONE, R.string.emulator_logcat)
                .setIcon(R.drawable.ic_mtrl_bug_report).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() != 1) return false;
            showLogcat();
            return true;
        });
        if (savedInstanceState == null) handleCrashIntent(getIntent());
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        handleCrashIntent(intent);
    }

    private void handleCrashIntent(@Nullable android.content.Intent intent) {
        if (intent == null || !intent.getBooleanExtra(BlackBoxLogcat.EXTRA_SHOW_CRASH, false)) return;
        intent.removeExtra(BlackBoxLogcat.EXTRA_SHOW_CRASH);
        String crash = BlackBoxLogcat.get(this).lastCrash();
        if (crash == null) {
            showLogcat();
            return;
        }
        analyzeCrash(crash);
    }

    private void analyzeCrash(String crash) {
        String pkg = BlackBoxLogcat.get(this).lastCrashPackage();
        String scId = pkg == null ? null : pro.sketchware.ai.AiCrash.projectOfPackage(pkg);
        pro.sketchware.ai.AiCrash.analyze(this, scId, crash);
    }

    private void showLogcat() {
        com.google.android.material.bottomsheet.BottomSheetDialog sheet = new com.google.android.material.bottomsheet.BottomSheetDialog(this);
        pro.sketchware.emulator.LogcatView view = new pro.sketchware.emulator.LogcatView(this);
        view.setSource(BlackBoxLogcat.get(this).source());
        view.setCrashListener(crash -> {
            if (!sheet.isShowing()) return;
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.emulator_crash_dialog)
                    .setMessage(BlackBoxLogcat.firstException(crash))
                    .setPositiveButton(R.string.logcat_analyze, (d, w) -> analyzeCrash(crash))
                    .setNegativeButton(R.string.common_word_close, null)
                    .show();
        });
        view.setAnalyzeListener(log -> {
            if (pro.sketchware.ai.AiCrash.looksLikeCrash(log)) analyzeCrash(log);
            else pro.sketchware.ai.AiAssistant.explain(this, getString(R.string.emulator_logcat), log, null);
        });
        view.setCloseListener(sheet::dismiss);
        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.75f);
        sheet.setContentView(view, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        sheet.getBehavior().setPeekHeight(height);
        sheet.getBehavior().setDraggable(false);
        sheet.show();
    }

    @Override
    public void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        if (!EmbeddedBlackBox.ensureMainInitialized()) {
            binding.empty.setText(R.string.emulator_engine_failed);
            binding.empty.setVisibility(View.VISIBLE);
            return;
        }
        binding.progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            List<AppEntry> loaded = new ArrayList<>();
            for (ApplicationInfo info : EmbeddedBlackBox.installedApps()) {
                CharSequence label = info.packageName;
                Drawable icon = null;
                try {
                    // the engine's ApplicationInfo points at its own copy of the APK
                    if (info.publicSourceDir == null) info.publicSourceDir = info.sourceDir;
                    label = info.loadLabel(pm);
                    icon = info.loadIcon(pm);
                } catch (Throwable ignored) {
                }
                loaded.add(new AppEntry(info.packageName, label, icon));
            }
            runOnUiThread(() -> {
                if (isFinishing()) return;
                apps.clear();
                apps.addAll(loaded);
                adapter.notifyDataSetChanged();
                binding.progress.setVisibility(View.GONE);
                binding.empty.setText(R.string.emulator_empty);
                binding.empty.setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
            });
        }, "EmulatorApps").start();
    }

    private void onApkPicked(@Nullable Uri uri) {
        if (uri == null) return;
        binding.progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            File apk = new File(getCacheDir(), "emulator/picked.apk");
            String error = null;
            try {
                File parent = apk.getParentFile();
                if (parent != null) parent.mkdirs();
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(apk)) {
                    if (in == null) throw new IllegalStateException("Can't read " + uri);
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                }
            } catch (Exception e) {
                error = e.toString();
            }
            String finalError = error;
            runOnUiThread(() -> {
                binding.progress.setVisibility(View.GONE);
                if (finalError != null) {
                    SketchwareUtil.toastError(finalError);
                } else {
                    EmbeddedBlackBox.runApk(this, apk);
                }
            });
        }, "EmulatorPick").start();
    }

    private void confirmUninstall(AppEntry entry) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(entry.label())
                .setMessage(getString(R.string.emulator_uninstall_confirm, entry.label()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    binding.progress.setVisibility(View.VISIBLE);
                    new Thread(() -> {
                        EmbeddedBlackBox.uninstall(entry.packageName());
                        runOnUiThread(this::refresh);
                    }, "EmulatorUninstall").start();
                })
                .show();
    }

    private class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        class Holder extends RecyclerView.ViewHolder {
            final ItemEmulatorAppBinding item;

            Holder(ItemEmulatorAppBinding item) {
                super(item.getRoot());
                this.item = item;
            }
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemEmulatorAppBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            AppEntry entry = apps.get(position);
            holder.item.label.setText(entry.label());
            holder.item.packageName.setText(entry.packageName());
            if (entry.icon() != null) {
                holder.item.icon.setImageDrawable(entry.icon());
            } else {
                holder.item.icon.setImageResource(R.drawable.ic_mtrl_android);
            }
            holder.item.getRoot().setOnClickListener(v -> {
                String error = EmbeddedBlackBox.launch(EmulatorAppsActivity.this, entry.packageName());
                if (error != null) SketchwareUtil.toastError(error);
            });
            holder.item.delete.setOnClickListener(v -> confirmUninstall(entry));
        }

        @Override
        public int getItemCount() {
            return apps.size();
        }
    }
}
