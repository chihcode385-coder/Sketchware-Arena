package pro.sketchware.sideapps;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Side apps bundled with Sketchware Arena (built from /sideprojects by CI and packed into
 * assets/sideapps): Ubuntu terminal ("Terminal Android") and the BlackBox virtual engine
 * ("Run As Emulator").
 * <p>
 * Both are separate apps on purpose: they need targetSdk 28 behaviors (executing PRoot binaries,
 * hosting other apps' components) and their own process / manifest stubs.
 */
public final class SideApps {

    public static final SideApp TERMINAL = new SideApp(
            "com.example.ubuntuterminal", "sideapps/UbuntuTerminal.apk", R.string.side_app_terminal_name);
    public static final SideApp BLACKBOX = new SideApp(
            "top.niunaijun.blackbox", "sideapps/BlackBox.apk", R.string.side_app_blackbox_name);

    private static final String BLACKBOX_RUN_ACTION = "top.niunaijun.blackbox.action.RUN_APK";
    private static final String BLACKBOX_RUN_ACTIVITY = "top.niunaijun.blackboxa.view.main.RunApkActivity";

    private SideApps() {
    }

    public record SideApp(String packageName, String assetPath, int nameRes) {
    }

    public static boolean isInstalled(Context context, SideApp app) {
        try {
            context.getPackageManager().getPackageInfo(app.packageName(), 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    public static boolean isBundled(Context context, SideApp app) {
        try {
            int slash = app.assetPath().lastIndexOf('/');
            String[] files = context.getAssets().list(app.assetPath().substring(0, slash));
            return files != null && Arrays.asList(files).contains(app.assetPath().substring(slash + 1));
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ Terminal Android

    public static void openTerminal(Activity activity) {
        if (isInstalled(activity, TERMINAL)) {
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage(TERMINAL.packageName());
            if (launch != null) {
                try {
                    activity.startActivity(launch);
                    return;
                } catch (ActivityNotFoundException ignored) {
                }
            }
        }
        askToInstall(activity, TERMINAL, R.string.side_app_terminal_install_message);
    }

    // ------------------------------------------------------------------ Run As Emulator

    /**
     * @return Whether an installed BlackBox can receive "run APK" requests (the BlackBox build from
     * Sketchware Arena's side projects, the upstream app doesn't have that entry point).
     */
    public static boolean canRunInBlackBox(Context context) {
        Intent intent = new Intent(BLACKBOX_RUN_ACTION);
        intent.setComponent(new ComponentName(BLACKBOX.packageName(), BLACKBOX_RUN_ACTIVITY));
        return context.getPackageManager().resolveActivity(intent, 0) != null;
    }

    /**
     * Asks to install the bundled BlackBox if it's missing / an incompatible version.
     *
     * @return true if BlackBox is ready to run APKs
     */
    public static boolean ensureBlackBox(Activity activity) {
        if (canRunInBlackBox(activity)) return true;
        askToInstall(activity, BLACKBOX, isInstalled(activity, BLACKBOX)
                ? R.string.side_app_blackbox_update_message
                : R.string.side_app_blackbox_install_message);
        return false;
    }

    public static void runInBlackBox(Activity activity, File apk) {
        if (!ensureBlackBox(activity)) return;
        try {
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", apk);
            Intent intent = new Intent(BLACKBOX_RUN_ACTION);
            intent.setComponent(new ComponentName(BLACKBOX.packageName(), BLACKBOX_RUN_ACTIVITY));
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.putExtra("apk_path", apk.getAbsolutePath());
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.grantUriPermission(BLACKBOX.packageName(), uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Exception e) {
            SketchwareUtil.toastError(activity.getString(R.string.side_app_run_failed, e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ installing

    private static void askToInstall(Activity activity, SideApp app, int messageRes) {
        String name = activity.getString(app.nameRes());
        if (!isBundled(activity, app)) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(name)
                    .setMessage(activity.getString(R.string.side_app_not_bundled, name))
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(name)
                .setMessage(activity.getString(messageRes, name))
                .setPositiveButton(R.string.side_app_install, (d, w) -> installBundled(activity, app))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /**
     * Extracts the bundled APK and opens the system package installer.
     */
    public static void installBundled(Activity activity, SideApp app) {
        SketchwareUtil.toast(activity.getString(R.string.side_app_preparing, activity.getString(app.nameRes())));
        Handler handler = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            File apk = extractBundled(activity, app);
            handler.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (apk == null) {
                    SketchwareUtil.toastError(activity.getString(R.string.side_app_extract_failed));
                    return;
                }
                try {
                    Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", apk);
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(uri, "application/vnd.android.package-archive");
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.startActivity(intent);
                    if (isInstalled(activity, app) && !isSameSigner(activity, app, apk)) {
                        SketchwareUtil.toast(activity.getString(R.string.side_app_signature_conflict,
                                activity.getString(app.nameRes())));
                    }
                } catch (Exception e) {
                    SketchwareUtil.toastError(e.getMessage());
                }
            });
        }).start();
    }

    @Nullable
    private static File extractBundled(Context context, SideApp app) {
        File base = context.getExternalCacheDir();
        if (base == null) base = context.getCacheDir();
        File dir = new File(base, "sideapps");
        if (!dir.exists() && !dir.mkdirs()) return null;
        File out = new File(dir, app.assetPath().substring(app.assetPath().lastIndexOf('/') + 1));
        try (InputStream in = context.getAssets().open(app.assetPath());
             OutputStream os = new FileOutputStream(out)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                os.write(buffer, 0, read);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isSameSigner(Context context, SideApp app, File apk) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo installed = pm.getPackageInfo(app.packageName(), PackageManager.GET_SIGNATURES);
            PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (installed == null || archive == null || installed.signatures == null || archive.signatures == null) {
                return true;
            }
            return Arrays.equals(installed.signatures, archive.signatures);
        } catch (Exception e) {
            return true;
        }
    }
}
