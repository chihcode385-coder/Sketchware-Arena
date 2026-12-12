package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.text.InputType;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Locks a project with a password (and the fingerprint, when the device has one). A locked project asks before it's
 * opened, its options are shown, or it's opened from a home screen shortcut. Unlocking lasts 5 minutes.
 */
public final class ProjectLock {

    private static final long UNLOCK_MS = 5 * 60_000L;
    private static final Map<String, Long> unlockedAt = new HashMap<>();

    private ProjectLock() {
    }

    public static boolean isLocked(String scId) {
        return !ProjectMeta.getString(scId, "lockHash", "").isEmpty();
    }

    private static boolean isUnlockedNow(String scId) {
        Long t = unlockedAt.get(scId);
        return t != null && System.currentTimeMillis() - t < UNLOCK_MS;
    }

    private static String hash(String salt, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest((salt + ":" + password).getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 20000; i++) h = md.digest(h);
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean check(String scId, String password) {
        String salt = ProjectMeta.getString(scId, "lockSalt", "");
        return hash(salt, password).equals(ProjectMeta.getString(scId, "lockHash", ""));
    }

    public static boolean hasBiometrics(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false;
        PackageManager pm = activity.getPackageManager();
        return pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && (pm.hasSystemFeature(PackageManager.FEATURE_FACE)
                || pm.hasSystemFeature(PackageManager.FEATURE_IRIS)));
    }

    /** Runs {@code onUnlocked} right away for an unlocked project, otherwise after the fingerprint / password. */
    public static void runUnlocked(@NonNull Activity activity, @NonNull String scId, @NonNull Runnable onUnlocked) {
        if (!isLocked(scId) || isUnlockedNow(scId)) {
            onUnlocked.run();
            return;
        }
        Runnable success = () -> {
            unlockedAt.put(scId, System.currentTimeMillis());
            onUnlocked.run();
        };
        if (ProjectMeta.getBool(scId, "lockBiometric") && hasBiometrics(activity)) {
            showBiometric(activity, scId, success);
        } else {
            askPassword(activity, scId, success);
        }
    }

    private static void showBiometric(Activity activity, String scId, Runnable success) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            askPassword(activity, scId, success);
            return;
        }
        try {
            android.hardware.biometrics.BiometricPrompt prompt = new android.hardware.biometrics.BiometricPrompt.Builder(activity)
                    .setTitle(activity.getString(R.string.pm_lock_unlock_title))
                    .setSubtitle(activity.getString(R.string.pm_lock_unlock_subtitle))
                    .setNegativeButton(activity.getString(R.string.pm_lock_use_password), activity.getMainExecutor(),
                            (d, w) -> askPassword(activity, scId, success))
                    .build();
            prompt.authenticate(new CancellationSignal(), activity.getMainExecutor(),
                    new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult result) {
                            success.run();
                        }

                        @Override
                        public void onAuthenticationError(int errorCode, CharSequence errString) {
                            // 13 = negative button (handled above), 10 = user canceled, 5 = canceled
                            if (errorCode != 13 && errorCode != 10 && errorCode != 5) {
                                askPassword(activity, scId, success);
                            }
                        }
                    });
        } catch (Exception e) {
            askPassword(activity, scId, success);
        }
    }

    private static void askPassword(Activity activity, String scId, Runnable success) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout input = PmUi.input(activity, activity.getString(R.string.pm_lock_password), null, false);
        input.getEditText().setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        box.addView(input);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_lock_unlock_title)
                .setIcon(R.drawable.ic_mtrl_shield_lock)
                .setView(box)
                .setPositiveButton(R.string.pm_lock_unlock, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (check(scId, PmUi.value(input))) {
                dialog.dismiss();
                success.run();
            } else {
                input.setError(activity.getString(R.string.pm_lock_wrong));
            }
        });
    }

    /** Lock settings of a project: set / change the password, fingerprint on/off, remove the lock. */
    public static void showSettings(@NonNull Activity activity, @NonNull String scId, @NonNull Runnable onChanged) {
        if (isLocked(scId)) {
            runUnlocked(activity, scId, () -> showLockedSettings(activity, scId, onChanged));
        } else {
            showSetPassword(activity, scId, onChanged);
        }
    }

    private static void showLockedSettings(Activity activity, String scId, Runnable onChanged) {
        String[] items = {activity.getString(R.string.pm_lock_change_password), activity.getString(R.string.pm_lock_remove)};
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_lock_title)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        showSetPassword(activity, scId, onChanged);
                    } else {
                        ProjectMeta.setString(scId, "lockHash", null);
                        ProjectMeta.setString(scId, "lockSalt", null);
                        ProjectMeta.setBool(scId, "lockBiometric", false);
                        SketchwareUtil.toast(activity.getString(R.string.pm_lock_removed));
                        onChanged.run();
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void showSetPassword(Activity activity, String scId, Runnable onChanged) {
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_lock_description)));
        TextInputLayout pass = PmUi.input(activity, activity.getString(R.string.pm_lock_password), null, false);
        pass.getEditText().setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        TextInputLayout repeat = PmUi.input(activity, activity.getString(R.string.pm_lock_repeat), null, false);
        repeat.getEditText().setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(pass);
        box.addView(repeat);
        MaterialSwitch bio = new MaterialSwitch(activity);
        bio.setText(R.string.pm_lock_fingerprint);
        bio.setChecked(hasBiometrics(activity));
        bio.setEnabled(hasBiometrics(activity));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = PmUi.dp(activity, 12);
        box.addView(bio, lp);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_lock_title)
                .setIcon(R.drawable.ic_mtrl_shield_lock)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.pm_lock_set, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String p = PmUi.value(pass);
            if (p.length() < 4) {
                pass.setError(activity.getString(R.string.pm_lock_too_short));
                return;
            }
            if (!p.equals(PmUi.value(repeat))) {
                repeat.setError(activity.getString(R.string.pm_lock_mismatch));
                return;
            }
            byte[] saltBytes = new byte[16];
            new SecureRandom().nextBytes(saltBytes);
            StringBuilder salt = new StringBuilder();
            for (byte b : saltBytes) salt.append(String.format("%02x", b));
            ProjectMeta.setString(scId, "lockSalt", salt.toString());
            ProjectMeta.setString(scId, "lockHash", hash(salt.toString(), p));
            ProjectMeta.setBool(scId, "lockBiometric", bio.isChecked());
            unlockedAt.put(scId, System.currentTimeMillis());
            dialog.dismiss();
            SketchwareUtil.toast(activity.getString(R.string.pm_lock_done));
            onChanged.run();
        });
    }
}
