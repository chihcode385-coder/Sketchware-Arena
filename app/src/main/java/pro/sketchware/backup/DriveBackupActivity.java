package pro.sketchware.backup;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.chip.Chip;

import java.text.DateFormat;
import java.util.Date;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityDriveBackupBinding;
import pro.sketchware.utility.SketchwareUtil;

/** Drawer → "Drive auto-backup": Google sign-in (device flow), auto-backup switch, interval, back up now. */
public class DriveBackupActivity extends BaseAppCompatActivity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private ActivityDriveBackupBinding binding;
    private DriveBackup drive;
    private volatile boolean signingIn;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityDriveBackupBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        drive = DriveBackup.get(this);

        binding.clientId.setText(drive.getClientId());
        binding.clientSecret.setText(drive.getClientSecret());
        binding.enabled.setChecked(drive.isEnabled());
        binding.enabled.setOnCheckedChangeListener((button, checked) -> {
            if (checked && !drive.isSignedIn()) {
                SketchwareUtil.toast(getString(R.string.drive_backup_sign_in_first));
                button.setChecked(false);
                return;
            }
            drive.setEnabled(checked);
        });

        String[] labels = {
                getString(R.string.drive_backup_every_save),
                getString(R.string.drive_backup_hourly),
                getString(R.string.drive_backup_every_6h),
                getString(R.string.drive_backup_daily)
        };
        for (int i = 0; i < DriveBackup.INTERVALS.length; i++) {
            Chip chip = new Chip(this);
            chip.setText(labels[i]);
            chip.setCheckable(true);
            chip.setId(View.generateViewId());
            int hours = DriveBackup.INTERVALS[i];
            chip.setChecked(hours == drive.getIntervalHours());
            chip.setOnCheckedChangeListener((button, checked) -> {
                if (checked) drive.setIntervalHours(hours);
            });
            binding.interval.addView(chip);
        }

        binding.signIn.setOnClickListener(v -> signIn());
        binding.signOut.setOnClickListener(v -> {
            drive.signOut();
            drive.setEnabled(false);
            binding.enabled.setChecked(false);
            refresh();
        });
        binding.backupNow.setOnClickListener(v -> backupNow());
        refresh();
    }

    @Override
    public void onPause() {
        super.onPause();
        saveClient();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        signingIn = false;
    }

    private void saveClient() {
        drive.setClient(text(binding.clientId.getText()), text(binding.clientSecret.getText()));
    }

    private static String text(@Nullable CharSequence text) {
        return text == null ? "" : text.toString().trim();
    }

    private void refresh() {
        boolean signedIn = drive.isSignedIn();
        binding.account.setText(signedIn
                ? getString(R.string.drive_backup_signed_in, drive.getAccount().isEmpty() ? "Google Drive" : drive.getAccount())
                : getString(R.string.drive_backup_signed_out));
        String status = drive.getLastStatus();
        binding.status.setText(status.isEmpty() ? getString(R.string.drive_backup_status_none) : status);
        binding.signIn.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        binding.signOut.setVisibility(signedIn ? View.VISIBLE : View.GONE);
        binding.backupNow.setEnabled(signedIn);
    }

    private void signIn() {
        saveClient();
        if (drive.getClientId().isEmpty() || drive.getClientSecret().isEmpty()) {
            SketchwareUtil.toastError(getString(R.string.drive_backup_client_missing));
            return;
        }
        signingIn = true;
        binding.progress.setVisibility(View.VISIBLE);
        binding.signIn.setEnabled(false);
        new Thread(() -> {
            String error = null;
            try {
                DriveBackup.DeviceCode code = drive.requestDeviceCode();
                main.post(() -> showCode(code));
                while (signingIn && System.currentTimeMillis() < code.expiresAt) {
                    Thread.sleep(code.interval * 1000L);
                    if (drive.pollDeviceToken(code)) break;
                }
                if (!drive.isSignedIn() && signingIn) error = getString(R.string.drive_backup_code_expired);
            } catch (Exception e) {
                error = e.getMessage();
            }
            String finalError = error;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                binding.progress.setVisibility(View.GONE);
                binding.signIn.setEnabled(true);
                binding.userCode.setVisibility(View.GONE);
                if (finalError != null) {
                    SketchwareUtil.toastError(finalError);
                } else if (drive.isSignedIn()) {
                    drive.setEnabled(true);
                    binding.enabled.setChecked(true);
                    SketchwareUtil.toast(getString(R.string.drive_backup_sign_in_done));
                }
                refresh();
            });
        }, "drive-sign-in").start();
    }

    private void showCode(DriveBackup.DeviceCode code) {
        if (isFinishing() || isDestroyed()) return;
        binding.userCode.setText(code.userCode);
        binding.userCode.setVisibility(View.VISIBLE);
        binding.status.setText(getString(R.string.drive_backup_enter_code, code.verificationUrl));
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("code", code.userCode));
        SketchwareUtil.toast(getString(R.string.drive_backup_code_copied));
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(code.verificationUrl)));
        } catch (Exception ignored) {
        }
    }

    private void backupNow() {
        binding.progress.setVisibility(View.VISIBLE);
        binding.backupNow.setEnabled(false);
        new Thread(() -> {
            String result;
            try {
                int count = drive.backupAll(message -> main.post(() -> binding.status.setText(message)));
                result = getString(R.string.drive_backup_done, count, DateFormat.getDateTimeInstance().format(new Date()));
            } catch (Exception e) {
                result = getString(R.string.drive_backup_failed, String.valueOf(e.getMessage()));
            }
            String finalResult = result;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                binding.progress.setVisibility(View.GONE);
                refresh();
                binding.status.setText(finalResult);
            });
        }, "drive-backup").start();
    }
}
