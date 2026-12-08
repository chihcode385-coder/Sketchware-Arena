package pro.sketchware.blackbox;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * "Run in VPhoneGaGa": VPhoneGaGa (com.vphonegaga.titan) is a separate virtual-phone app that runs a
 * whole Android system (7.1 / 10) offline. It can't be embedded and accepts no APK from other apps,
 * so the built APK is copied to {@code Download/Sketchware-VM/} and VPhoneGaGa is opened: the user
 * installs it inside the virtual phone from there.
 */
public final class VPhoneGaGaBridge {

    public static final String PACKAGE = "com.vphonegaga.titan";
    public static final String FOLDER = "Sketchware-VM";
    private static final String WEBSITE = "https://www.vphonegaga.com/";

    private VPhoneGaGaBridge() {
    }

    public static boolean isInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** @return true if VPhoneGaGa is installed; otherwise explains how to get it and returns false. */
    public static boolean checkInstalled(Activity activity) {
        if (isInstalled(activity)) return true;
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.vphone_title)
                .setMessage(R.string.vphone_not_installed)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.vphone_website, (d, w) -> {
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(WEBSITE)));
                    } catch (Exception ignored) {
                    }
                })
                .show();
        return false;
    }

    public static File folder() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER);
    }

    /** Copies {@code apk} to Download/Sketchware-VM/&lt;appName&gt;.apk, shows where it is and opens VPhoneGaGa. */
    public static void open(Activity activity, File apk, String appName) {
        if (!checkInstalled(activity)) return;
        if (apk == null || !apk.isFile()) {
            SketchwareUtil.toastError(activity.getString(R.string.vphone_no_apk));
            return;
        }
        if (!EmbeddedBlackBox.checkAllFilesAccess(activity)) return;
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            File target;
            String error = null;
            try {
                target = copy(apk, appName);
            } catch (IOException e) {
                target = null;
                error = e.getMessage();
            }
            File copied = target;
            String failure = error;
            main.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (copied == null) {
                    SketchwareUtil.toastError(activity.getString(R.string.vphone_copy_failed, String.valueOf(failure)));
                    return;
                }
                showInstructions(activity, copied);
            });
        }, "vphone-copy").start();
    }

    private static File copy(File apk, String appName) throws IOException {
        File dir = folder();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Can't create " + dir.getAbsolutePath());
        }
        String name = appName == null ? "" : appName.replaceAll("[^\\p{L}\\p{N}._-]+", "_");
        if (name.isEmpty() || name.replace("_", "").isEmpty()) name = "app";
        File out = new File(dir, name + ".apk");
        File tmp = new File(dir, name + ".apk.part");
        try (InputStream in = new FileInputStream(apk); OutputStream os = new FileOutputStream(tmp)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                os.write(buffer, 0, read);
            }
        }
        if (out.exists() && !out.delete()) {
            tmp.delete();
            throw new IOException("Can't replace " + out.getAbsolutePath());
        }
        if (!tmp.renameTo(out)) {
            tmp.delete();
            throw new IOException("Can't write " + out.getAbsolutePath());
        }
        return out;
    }

    private static void showInstructions(Activity activity, File copied) {
        String path = "Download/" + FOLDER + "/" + copied.getName();
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.vphone_title)
                .setMessage(activity.getString(R.string.vphone_instructions, path))
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.vphone_copy_path, (d, w) -> {
                    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("path", copied.getAbsolutePath()));
                        SketchwareUtil.toast(activity.getString(R.string.vphone_path_copied));
                    }
                    launch(activity);
                })
                .setPositiveButton(R.string.vphone_open, (d, w) -> launch(activity))
                .show();
    }

    public static void launch(Activity activity) {
        Intent intent = activity.getPackageManager().getLaunchIntentForPackage(PACKAGE);
        if (intent == null) {
            checkInstalled(activity);
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            activity.startActivity(intent);
        } catch (Exception e) {
            SketchwareUtil.toastError(activity.getString(R.string.vphone_open_failed, String.valueOf(e.getMessage())));
        }
    }
}
