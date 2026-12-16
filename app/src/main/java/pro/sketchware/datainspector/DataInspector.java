package pro.sketchware.datainspector;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import a.a.a.yq;
import pro.sketchware.profiler.AppProfiler;
import pro.sketchware.utility.FileUtil;

/**
 * Database &amp; Network Inspector: the agent added to debug builds ({@code assets/debug/SketchDataAgent.java}),
 * the interceptor that records RequestNetwork's requests ({@code assets/debug/SketchNetworkInterceptor.java}) and
 * the requests Sketchware sends them.
 */
public final class DataInspector {

    public static final String AGENT = "SketchDataAgent";
    public static final String INTERCEPTOR = "SketchNetworkInterceptor";
    public static final String ACTION = "pro.sketchware.action.INSPECT_DATA";
    private static final String CONTROLLER = "RequestNetworkController.java";
    private static final String CLIENT_BUILDER = "OkHttpClient.Builder builder = new OkHttpClient.Builder();";
    private static final String HOOK = " builder.addInterceptor(new " + INTERCEPTOR + "()); /* Sketchware debug build */";
    private static int requests;

    private DataInspector() {
    }

    // ------------------------------------------------------------------ build

    private static String template(Context context, String name, yq q) throws IOException {
        String source;
        try (InputStream in = context.getAssets().open("debug/" + name + ".java")) {
            source = new String(readAll(in), StandardCharsets.UTF_8);
        }
        return source.replace("<?package_name?>", q.packageName)
                .replace("<?host_authority?>", context.getPackageName() + ".provider");
    }

    private static File source(yq q, String name) {
        return new File(q.javaFilesPath + File.separator + q.packageNameAsFolders, name + ".java");
    }

    private static void write(File file, String content) {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        if (!file.isFile() || !content.equals(FileUtil.readFile(file.getAbsolutePath()))) {
            FileUtil.writeFile(file.getAbsolutePath(), content);
        }
    }

    /** Adds the agent to a debug build, and the network recorder to RequestNetwork when the app uses it. */
    public static void injectAgent(Context context, yq q) throws IOException {
        write(source(q, AGENT), template(context, AGENT, q));

        File controller = new File(q.javaFilesPath + File.separator + q.packageNameAsFolders, CONTROLLER);
        File interceptor = source(q, INTERCEPTOR);
        String code = controller.isFile() ? FileUtil.readFile(controller.getAbsolutePath()) : "";
        if (code.contains(CLIENT_BUILDER)) {
            write(interceptor, template(context, INTERCEPTOR, q));
            if (!code.contains(HOOK)) {
                FileUtil.writeFile(controller.getAbsolutePath(), code.replace(CLIENT_BUILDER, CLIENT_BUILDER + HOOK));
            }
        } else if (interceptor.exists()) {
            interceptor.delete();
        }

        String manifest = FileUtil.readFile(q.androidManifestPath);
        int end = manifest.lastIndexOf("</application>");
        if (end < 0 || manifest.contains(q.packageName + "." + AGENT)) return;
        String entries = "        <provider android:name=\"" + q.packageName + "." + AGENT + "\"\n"
                + "            android:authorities=\"" + q.packageName + ".sketchdata\"\n"
                + "            android:exported=\"false\" />\n"
                + "        <receiver android:name=\"" + q.packageName + "." + AGENT + "$Receiver\"\n"
                + "            android:exported=\"true\" />\n    ";
        FileUtil.writeFile(q.androidManifestPath, manifest.substring(0, end) + entries + manifest.substring(end));
    }

    /** Removes the agent (and the network recorder) from a release build's generated sources. */
    public static void removeAgent(yq q) {
        File agent = source(q, AGENT);
        if (agent.exists()) agent.delete();
        File interceptor = source(q, INTERCEPTOR);
        if (interceptor.exists()) interceptor.delete();
        File controller = new File(q.javaFilesPath + File.separator + q.packageNameAsFolders, CONTROLLER);
        if (controller.isFile()) {
            String code = FileUtil.readFile(controller.getAbsolutePath());
            if (code.contains(HOOK)) FileUtil.writeFile(controller.getAbsolutePath(), code.replace(HOOK, ""));
        }
    }

    // ------------------------------------------------------------------ talking to the app

    public interface Callback {
        /** {@code json}: the answer (null when it failed); {@code code}: AppProfiler.RESULT_… */
        void onResult(int code, @Nullable String json, @Nullable String error);
    }

    /** Sends {@code command} to the app's agent; the answer is read back from the file the agent writes. */
    public static void request(Activity activity, String packageName, String command, @Nullable Bundle extras,
                               long timeout, Callback callback) {
        File dir = activity.getExternalFilesDir("datainspector");
        if (dir == null) dir = new File(activity.getCacheDir(), "datainspector");
        dir.mkdirs();
        File target = new File(dir, "response-" + (requests++ % 8) + ".json");
        Bundle all = extras == null ? new Bundle() : extras;
        AppProfiler.sendTo(activity, packageName, AGENT, ACTION, command, all, target, timeout, true, (code, data) -> {
            if (code != AppProfiler.RESULT_OK) {
                target.delete();
                callback.onResult(code, null, data);
                return;
            }
            try (InputStream in = new FileInputStream(target)) {
                String json = new String(readAll(in), StandardCharsets.UTF_8);
                callback.onResult(code, json, null);
            } catch (IOException e) {
                callback.onResult(AppProfiler.RESULT_FAILED, null, String.valueOf(e));
            } finally {
                target.delete();
            }
        });
    }

    /** Copies a file of the app into {@code target}. */
    public static void readFile(Activity activity, String packageName, String path, File target, Callback callback) {
        Bundle extras = new Bundle();
        extras.putString("path", path);
        AppProfiler.sendTo(activity, packageName, AGENT, ACTION, "file_read", extras, target, 60000, false,
                (code, data) -> callback.onResult(code, code == AppProfiler.RESULT_OK ? "" : null, data));
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
