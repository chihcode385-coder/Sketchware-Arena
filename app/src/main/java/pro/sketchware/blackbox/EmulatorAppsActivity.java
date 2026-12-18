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
        binding.toolbar.getMenu().add(android.view.Menu.NONE, 2, android.view.Menu.NONE, R.string.emulator_bubble_permission_menu)
                .setIcon(R.drawable.ic_mtrl_settings).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) { showLogcat(); return true; }
            if (item.getItemId() == 2) {
                pro.sketchware.emulator.EmulatorBubbleService.requestPermissionIfNeeded(this);
                return true;
            }
            return false;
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
        pro.sketchware.emulator.EmulatorBubbleService.hide(this);
        android.view.MenuItem bubblePermission = binding.toolbar.getMenu().findItem(2);
        if (bubblePermission != null) bubblePermission.setVisible(android.os.Build.VERSION.SDK_INT >= 23
                && !android.provider.Settings.canDrawOverlays(this));
        refresh();
    }

    @Override
    protected void onStop() {
        super.onStop();
        String guest = EmbeddedBlackBox.activeGuestPackage(getApplicationContext());
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            boolean cloudVisible = pro.sketchware.activities.github.CloudEmulatorActivity.isVisible();
            if (!cloudVisible && EmbeddedBlackBox.isGuestRunning(guest)) {
                pro.sketchware.emulator.EmulatorBubbleService.show(getApplicationContext());
            } else if (!cloudVisible) {
                pro.sketchware.emulator.EmulatorBubbleService.stop(getApplicationContext());
            }
        }, 700);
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

    // ------------------------------------------------------------------ Sketchware Arena: app files

    private void showAppOptions(AppEntry entry) {
        new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(entry.label())
                .setSubtitle(entry.packageName())
                .addOption(R.drawable.ic_mtrl_android, R.string.emulator_open_app, 0, () -> {
                    String error = EmbeddedBlackBox.launch(this, entry.packageName());
                    if (error != null) SketchwareUtil.toastError(error);
                })
                .addOption(R.drawable.ic_mtrl_folder_open, R.string.emulator_files, R.string.emulator_files_desc, () -> openFiles(entry))
                .addOption(R.drawable.ic_mtrl_refresh, R.string.emulator_stop, R.string.emulator_stop_desc, () -> new Thread(() -> {
                    EmbeddedBlackBox.stop(entry.packageName());
                    runOnUiThread(() -> SketchwareUtil.toast(getString(R.string.emulator_stopped, entry.label())));
                }, "EmulatorStop").start())
                .addOption(R.drawable.ic_mtrl_delete, R.string.emulator_clear_data, R.string.emulator_clear_data_desc, () -> confirmClearData(entry))
                .addOption(R.drawable.ic_mtrl_delete, R.string.emulator_uninstall, 0, () -> confirmUninstall(entry))
                .show();
    }

    /**
     * The file manager on the guest app's folders (data: shared_prefs / databases / files / cache, device-protected
     * data, external Android/data, install folder: base.apk / lib). The app is stopped first so it doesn't overwrite
     * edited files.
     */
    private void openFiles(AppEntry entry) {
        binding.progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            EmbeddedBlackBox.stop(entry.packageName());
            java.util.LinkedHashMap<String, File> folders = EmbeddedBlackBox.appFolders(this, entry.packageName());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                binding.progress.setVisibility(View.GONE);
                if (folders.isEmpty()) {
                    SketchwareUtil.toastError(getString(R.string.emulator_engine_failed));
                    return;
                }
                List<String> paths = new ArrayList<>();
                List<String> labels = new ArrayList<>();
                for (java.util.Map.Entry<String, File> e : folders.entrySet()) {
                    labels.add(e.getKey());
                    paths.add(e.getValue().getAbsolutePath());
                }
                android.content.Intent intent = new android.content.Intent(this,
                        pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.class);
                intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_ROOTS, paths.toArray(new String[0]));
                intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_ROOT_LABELS, labels.toArray(new String[0]));
                intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_TITLE, entry.label());
                intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_SUBTITLE, entry.packageName());
                intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_PRIVATE, true);
                startActivity(intent);
            });
        }, "EmulatorFiles").start();
    }

    private void confirmClearData(AppEntry entry) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(entry.label())
                .setMessage(getString(R.string.emulator_clear_data_confirm, entry.label()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.emulator_clear_data, (d, w) -> new Thread(() -> {
                    EmbeddedBlackBox.stop(entry.packageName());
                    EmbeddedBlackBox.clearData(entry.packageName());
                    runOnUiThread(() -> SketchwareUtil.toast(getString(R.string.emulator_data_cleared, entry.label())));
                }, "EmulatorClear").start())
                .show();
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
            holder.item.files.setOnClickListener(v -> openFiles(entry));
            holder.item.getRoot().setOnLongClickListener(v -> {
                showAppOptions(entry);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return apps.size();
        }
    }
}
