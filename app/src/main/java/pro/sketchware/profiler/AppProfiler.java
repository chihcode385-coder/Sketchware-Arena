package pro.sketchware.profiler;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import a.a.a.yq;
import pro.sketchware.utility.FileUtil;

/**
 * Profiler: the agent added to debug builds ({@code assets/debug/SketchProfilerAgent.java}) and the requests
 * Sketchware sends it (live samples, CPU recordings, threads, heap dumps).
 */
public final class AppProfiler {

    public static final String AGENT = "SketchProfilerAgent";
    public static final String ACTION = "pro.sketchware.action.PROFILE";
    public static final int RESULT_NO_AGENT = 0;
    public static final int RESULT_OK = 1;
    public static final int RESULT_FAILED = 3;
    public static final int RESULT_NOT_RUNNING = 4;
    /** no answer in time */
    public static final int RESULT_TIMEOUT = -1;

    private AppProfiler() {
    }

    // ------------------------------------------------------------------ build

    /** Adds the agent to a debug build: its source and its provider / receiver in the manifest. */
    public static void injectAgent(Context context, yq q) throws IOException {
        String source;
        try (InputStream in = context.getAssets().open("debug/" + AGENT + ".java")) {
            source = new String(readAll(in), StandardCharsets.UTF_8);
        }
        source = source.replace("<?package_name?>", q.packageName)
                .replace("<?host_authority?>", context.getPackageName() + ".provider");
        File out = new File(q.javaFilesPath + File.separator + q.packageNameAsFolders, AGENT + ".java");
        File parent = out.getParentFile();
        if (parent != null) parent.mkdirs();
        if (!out.isFile() || !source.equals(FileUtil.readFile(out.getAbsolutePath()))) {
            FileUtil.writeFile(out.getAbsolutePath(), source);
        }

        String manifest = FileUtil.readFile(q.androidManifestPath);
        int end = manifest.lastIndexOf("</application>");
        if (end < 0 || manifest.contains(q.packageName + "." + AGENT)) return;
        String entries = "        <provider android:name=\"" + q.packageName + "." + AGENT + "\"\n"
                + "            android:authorities=\"" + q.packageName + ".sketchprofiler\"\n"
                + "            android:exported=\"false\" />\n"
                + "        <receiver android:name=\"" + q.packageName + "." + AGENT + "$Receiver\"\n"
                + "            android:exported=\"true\" />\n    ";
        FileUtil.writeFile(q.androidManifestPath, manifest.substring(0, end) + entries + manifest.substring(end));
    }

    /** Removes the agent's source from a release build's generated sources (left from a debug build). */
    public static void removeAgent(yq q) {
        File out = new File(q.javaFilesPath + File.separator + q.packageNameAsFolders, AGENT + ".java");
        if (out.exists()) out.delete();
    }

    // ------------------------------------------------------------------ talking to the app

    public interface Callback {
        /** {@code code}: one of the RESULT_ constants; {@code data}: the answer (or an error) */
        void onResult(int code, @Nullable String data);
    }

    /** Where recordings and heap dumps of an app are kept. */
    public static File directory(Context context, String packageName) {
        File base = context.getExternalFilesDir("profiler");
        if (base == null) base = new File(context.getFilesDir(), "profiler");
        File dir = new File(base, packageName);
        dir.mkdirs();
        return dir;
    }

    /**
     * Sends {@code command} to the app's agent. Its long answers are written into {@code target} (which also proves
     * to the agent that Sketchware asks).
     */
    public static void send(Activity activity, String packageName, String command, @Nullable Bundle extras,
                            File target, long timeout, boolean foreground, Callback callback) {
        sendTo(activity, packageName, AGENT, ACTION, command, extras, target, timeout, foreground, callback);
    }

    /** Sends {@code command} to one of the agents of debug builds (its class name and action). */
    public static void sendTo(Activity activity, String packageName, String agent, String action, String command,
                              @Nullable Bundle extras, File target, long timeout, boolean foreground, Callback callback) {
        Handler handler = new Handler(Looper.getMainLooper());
        Uri uri;
        try {
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            FileUtil.writeFile(target.getAbsolutePath(), "");
            uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", target);
            activity.grantUriPermission(packageName, uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            callback.onResult(RESULT_FAILED, String.valueOf(e));
            return;
        }
        boolean[] answered = {false};
        Runnable onTimeout = () -> {
            if (answered[0]) return;
            answered[0] = true;
            callback.onResult(RESULT_TIMEOUT, null);
        };
        int flags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_INCLUDE_STOPPED_PACKAGES;
        if (foreground) flags |= Intent.FLAG_RECEIVER_FOREGROUND;
        Intent intent = new Intent(action)
                .setComponent(new ComponentName(packageName, packageName + "." + agent + "$Receiver"))
                .setData(uri)
                .addFlags(flags)
                .putExtra("command", command);
        if (extras != null) intent.putExtras(extras);
        try {
            activity.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent result) {
                    if (answered[0]) return;
                    answered[0] = true;
                    handler.removeCallbacks(onTimeout);
                    callback.onResult(getResultCode(), getResultData());
                }
            }, handler, RESULT_NO_AGENT, null, null);
        } catch (Exception e) {
            answered[0] = true;
            callback.onResult(RESULT_FAILED, String.valueOf(e));
            return;
        }
        handler.postDelayed(onTimeout, timeout);
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
