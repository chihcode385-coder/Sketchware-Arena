package pro.sketchware.activities.settings;

import android.content.Intent;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetSketchwareLocationBinding;
import pro.sketchware.databinding.ItemSketchwareLocationBinding;
import pro.sketchware.utility.SketchwareLocationMigrator;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Bottom sheet that lists Sketchware locations: the default {@code .sketchware} folder and the secondary
 * folders the user added. Tapping a location that isn't in use moves all Sketchware data there, makes it the
 * working directory and restarts the app.
 */
public class SketchwareLocationSheet {

    private final AppCompatActivity activity;
    private final BottomSheetDialog dialog;
    private final BottomSheetSketchwareLocationBinding binding;
    private final Handler main = new Handler(Looper.getMainLooper());
    @Nullable
    private final Runnable onChanged;
    private boolean moving;

    public SketchwareLocationSheet(@NonNull AppCompatActivity activity, @Nullable Runnable onChanged) {
        this.activity = activity;
        this.onChanged = onChanged;
        dialog = new BottomSheetDialog(activity);
        binding = BottomSheetSketchwareLocationBinding.inflate(LayoutInflater.from(activity));
        dialog.setContentView(binding.getRoot());
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        dialog.getBehavior().setSkipCollapsed(true);

        binding.addLocation.setOnClickListener(v -> pickNewLocation());
        binding.close.setOnClickListener(v -> {
            if (!moving) dialog.dismiss();
        });
        render();
    }

    public void show() {
        dialog.show();
    }

    // ------------------------------------------------------------------ list

    private void render() {
        binding.locations.removeAllViews();
        String active = SketchwarePaths.getRootPath();

        List<String> paths = new ArrayList<>();
        paths.add(SketchwarePaths.getDefaultRoot().getAbsolutePath());
        paths.addAll(SketchwarePaths.getExtraRoots());

        for (int i = 0; i < paths.size(); i++) {
            String path = paths.get(i);
            boolean isDefault = i == 0;
            boolean isActive = SketchwarePaths.samePath(path, active);
            ItemSketchwareLocationBinding item = ItemSketchwareLocationBinding.inflate(LayoutInflater.from(activity), binding.locations, false);
            // First row is the top of the group; the "Add location" row closes it
            item.getRoot().setBackgroundResource(i == 0 ? R.drawable.project_item_shape_top : R.drawable.project_item_shape_middle);
            if (i == 0) {
                ((android.view.ViewGroup.MarginLayoutParams) item.getRoot().getLayoutParams()).topMargin = 0;
            }

            File dir = new File(path);
            item.name.setText(isDefault ? SketchwarePaths.DEFAULT_DIR_NAME : dir.getName());
            item.path.setText(path);
            item.badge.setText(isDefault ? R.string.sketchware_location_default : R.string.sketchware_location_secondary);
            item.badge.setBackgroundResource(isDefault ? R.drawable.bg_location_badge_active : R.drawable.bg_location_badge);
            item.icon.setImageResource(isDefault ? R.drawable.ic_mtrl_folder_code : R.drawable.ic_mtrl_folder);

            if (isActive) {
                item.state.setText(R.string.sketchware_location_in_use);
            } else if (!isDefault && !dir.isDirectory()) {
                item.state.setText(R.string.sketchware_location_missing);
            } else {
                item.state.setText(R.string.sketchware_location_not_in_use);
            }
            item.activeCheck.setVisibility(isActive ? View.VISIBLE : View.INVISIBLE);
            item.remove.setVisibility(!isDefault && !isActive ? View.VISIBLE : View.GONE);
            item.remove.setOnClickListener(v -> confirmRemove(path));

            item.getRoot().setOnClickListener(v -> {
                if (moving) return;
                if (isActive) {
                    SketchwareUtil.toast(activity.getString(R.string.sketchware_location_already_active));
                } else {
                    confirmMove(new File(path));
                }
            });
            binding.locations.addView(item.getRoot());
        }
    }

    private void confirmRemove(String path) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.sketchware_location_remove_title)
                .setMessage(activity.getString(R.string.sketchware_location_remove_message, path))
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    SketchwarePaths.removeExtraRoot(path);
                    render();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ adding

    private void pickNewLocation() {
        if (moving) return;
        FilePickerOptions options = new FilePickerOptions();
        options.setSelectionMode(SelectionMode.FOLDER);
        options.setTitle(activity.getString(R.string.sketchware_location_pick_title));
        options.setInitialDirectory(Environment.getExternalStorageDirectory().getAbsolutePath());

        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFileSelected(@NonNull File file) {
                addLocation(file);
            }

            @Override
            public void onFilesSelected(@NonNull List<? extends File> files) {
                if (!files.isEmpty()) addLocation(files.get(0));
            }
        };
        new FilePickerDialogFragment(options, callback).show(activity.getSupportFragmentManager(), "sketchware_location_picker");
    }

    private void addLocation(File folder) {
        File storage = Environment.getExternalStorageDirectory();
        File current = SketchwarePaths.getRoot();
        File defaultRoot = SketchwarePaths.getDefaultRoot();

        if (!SketchwarePaths.isSameOrInside(folder, storage)) {
            SketchwareUtil.toastError(activity.getString(R.string.sketchware_location_not_internal));
            return;
        }
        if (SketchwarePaths.samePath(folder.getAbsolutePath(), storage.getAbsolutePath())) {
            SketchwareUtil.toastError(activity.getString(R.string.sketchware_location_storage_root));
            return;
        }
        if (SketchwarePaths.samePath(folder.getAbsolutePath(), defaultRoot.getAbsolutePath())
                || SketchwarePaths.getExtraRoots().stream().anyMatch(p -> SketchwarePaths.samePath(p, folder.getAbsolutePath()))) {
            SketchwareUtil.toastError(activity.getString(R.string.sketchware_location_exists));
            return;
        }
        if (SketchwarePaths.isSameOrInside(folder, current) || SketchwarePaths.isSameOrInside(current, folder)
                || SketchwarePaths.isSameOrInside(folder, defaultRoot) || SketchwarePaths.isSameOrInside(defaultRoot, folder)) {
            SketchwareUtil.toastError(activity.getString(R.string.sketchware_location_inside_current));
            return;
        }
        SketchwarePaths.addExtraRoot(folder);
        render();
        SketchwareUtil.toast(activity.getString(R.string.sketchware_location_added));
    }

    // ------------------------------------------------------------------ moving

    private void confirmMove(File target) {
        File source = SketchwarePaths.getRoot();
        String message = activity.getString(R.string.sketchware_location_move_message,
                source.getAbsolutePath(), target.getAbsolutePath());
        if (!SketchwareLocationMigrator.isEmptyDir(target)) {
            message += activity.getString(R.string.sketchware_location_move_merge_warning);
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.sketchware_location_move_title)
                .setMessage(message)
                .setPositiveButton(R.string.sketchware_location_move, (d, w) -> startMove(source, target))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void startMove(File source, File target) {
        String error = SketchwareLocationMigrator.validate(source, target);
        if (error != null) {
            SketchwareUtil.toastError(activity.getString(R.string.sketchware_location_failed, error), Toast.LENGTH_LONG);
            return;
        }

        setMoving(true);
        binding.progressTitle.setText(R.string.sketchware_location_preparing);
        binding.progress.setIndeterminate(true);
        binding.progressFile.setText("");

        SketchwareLocationMigrator migrator = new SketchwareLocationMigrator(source, target, (done, total, current) ->
                main.post(() -> {
                    int percent = total <= 0 ? 0 : (int) Math.min(100, done * 100L / total);
                    binding.progress.setIndeterminate(false);
                    binding.progress.setProgressCompat(percent, true);
                    binding.progressTitle.setText(activity.getString(R.string.sketchware_location_moving, percent));
                    binding.progressFile.setText(current);
                }));

        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                int failed = migrator.run();
                SketchwarePaths.setActiveRoot(target);
                main.post(() -> onMoved(failed));
            } catch (Throwable t) {
                main.post(() -> {
                    setMoving(false);
                    render();
                    String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.sketchware_location_title)
                            .setMessage(activity.getString(R.string.sketchware_location_failed, msg))
                            .setPositiveButton(R.string.common_word_ok, null)
                            .show();
                });
            }
        });
    }

    private void onMoved(int failed) {
        binding.progress.setIndeterminate(false);
        binding.progress.setProgressCompat(100, true);
        binding.progressTitle.setText(R.string.sketchware_location_done_restarting);
        if (onChanged != null) onChanged.run();
        if (failed > 0) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.common_word_warning)
                    .setMessage(activity.getString(R.string.sketchware_location_partial, failed))
                    .setCancelable(false)
                    .setPositiveButton(R.string.common_word_ok, (d, w) -> restartApp())
                    .show();
        } else {
            main.postDelayed(this::restartApp, 600);
        }
    }

    private void setMoving(boolean moving) {
        this.moving = moving;
        dialog.setCancelable(!moving);
        binding.progressContainer.setVisibility(moving ? View.VISIBLE : View.GONE);
        binding.addLocation.setEnabled(!moving);
        binding.addLocation.setAlpha(moving ? 0.5f : 1f);
        binding.close.setEnabled(!moving);
        binding.locations.setAlpha(moving ? 0.5f : 1f);
    }

    /**
     * Many classes cache Sketchware paths in static fields, so the process is restarted to pick up the new location.
     */
    private void restartApp() {
        Intent launch = activity.getPackageManager().getLaunchIntentForPackage(activity.getPackageName());
        if (launch != null && launch.getComponent() != null) {
            Intent restart = Intent.makeRestartActivityTask(launch.getComponent());
            activity.startActivity(restart);
        }
        activity.finishAffinity();
        Runtime.getRuntime().exit(0);
    }
}
