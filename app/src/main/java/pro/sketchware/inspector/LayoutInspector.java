package pro.sketchware.inspector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import a.a.a.yq;
import pro.sketchware.utility.FileUtil;

/**
 * Layout Inspector: the agent added to debug builds ({@code assets/debug/SketchInspectorAgent.java}) and the
 * snapshots it sends (views with their attributes and a picture of the screen).
 */
public final class LayoutInspector {

    public static final String AGENT = "SketchInspectorAgent";
    public static final String ACTION = "pro.sketchware.action.INSPECT_LAYOUT";
    static final int RESULT_OK = 1;
    static final int RESULT_NO_SCREEN = 2;

    private LayoutInspector() {
    }

    // ------------------------------------------------------------------ build

    /** Adds the agent to a debug build: its source and its provider / receiver in the manifest. */
    public static void injectAgent(Context context, yq q) throws IOException {
        String source;
        try (InputStream in = context.getAssets().open("debug/" + AGENT + ".java")) {
            source = new String(readAll(in), StandardCharsets.UTF_8);
        }
        source = source.replace("<?package_name?>", q.packageName)
                .replace("<?host_authority?>", context.getPackageName() + ".provider")
                .replace("<?in_app_overlay?>", String.valueOf(isInAppEnabled(context, q.sc_id)));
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
                + "            android:authorities=\"" + q.packageName + ".sketchinspector\"\n"
                + "            android:exported=\"false\" />\n"
                + "        <receiver android:name=\"" + q.packageName + "." + AGENT + "$Receiver\"\n"
                + "            android:exported=\"true\" />\n    ";
        FileUtil.writeFile(q.androidManifestPath, manifest.substring(0, end) + entries + manifest.substring(end));
    }

    /** The inspector bubble inside the app (debug builds), per project; on unless turned off. */
    public static boolean isInAppEnabled(Context context, @Nullable String scId) {
        return context.getSharedPreferences("layout_inspector", Context.MODE_PRIVATE).getBoolean("in_app:" + scId, true);
    }

    public static void setInAppEnabled(Context context, @Nullable String scId, boolean enabled) {
        context.getSharedPreferences("layout_inspector", Context.MODE_PRIVATE).edit()
                .putBoolean("in_app:" + scId, enabled).apply();
    }

    /** Code Inspector: debug builds record which blocks ran (per project; on unless turned off). */
    public static boolean isTraceEnabled(@Nullable Context context, @Nullable String scId) {
        if (context == null) return true;
        return context.getSharedPreferences("layout_inspector", Context.MODE_PRIVATE).getBoolean("trace:" + scId, true);
    }

    public static void setTraceEnabled(Context context, @Nullable String scId, boolean enabled) {
        context.getSharedPreferences("layout_inspector", Context.MODE_PRIVATE).edit()
                .putBoolean("trace:" + scId, enabled).apply();
    }

    /** {@link #capture} with this "property" shows ("true") or hides the bubble in the running app. */
    public static final String IN_APP_PROPERTY = "@in_app_overlay";

    /** Removes the agent's source from a release build's generated sources (left from a debug build). */
    public static void removeAgent(yq q) {
        File out = new File(q.javaFilesPath + File.separator + q.packageNameAsFolders, AGENT + ".java");
        if (out.exists()) out.delete();
    }

    // ------------------------------------------------------------------ talking to the app

    public interface Callback {
        void onSnapshot(Snapshot snapshot, @Nullable String message);

        /** {@code noScreen}: the app runs without an open screen (or isn't running). */
        void onError(String message, boolean noScreen, boolean noAgent);
    }

    /**
     * Asks the app's agent for a snapshot; {@code view}/{@code property}/{@code value} (optional) change an
     * attribute first.
     */
    public static void capture(Activity activity, String packageName, int view, @Nullable String property,
                               @Nullable String value, Callback callback) {
        Handler handler = new Handler(Looper.getMainLooper());
        File dir = activity.getExternalFilesDir("inspector");
        if (dir == null) dir = new File(activity.getCacheDir(), "inspector");
        dir.mkdirs();
        File file = new File(dir, "snapshot.zip");
        Uri uri;
        try {
            FileUtil.writeFile(file.getAbsolutePath(), "");
            uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", file);
            activity.grantUriPermission(packageName, uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            callback.onError(String.valueOf(e), false, false);
            return;
        }
        boolean[] answered = {false};
        Runnable timeout = () -> {
            if (answered[0]) return;
            answered[0] = true;
            callback.onError("The app did not answer", false, false);
        };
        Intent intent = new Intent(ACTION)
                .setComponent(new ComponentName(packageName, packageName + "." + AGENT + "$Receiver"))
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_INCLUDE_STOPPED_PACKAGES | Intent.FLAG_RECEIVER_FOREGROUND);
        if (IN_APP_PROPERTY.equals(property)) {
            intent.putExtra("command", "overlay");
            intent.putExtra("show", "true".equals(value));
        } else if (property != null) {
            intent.putExtra("command", "set");
            intent.putExtra("view", view);
            intent.putExtra("property", property);
            intent.putExtra("value", value);
        }
        try {
            activity.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent result) {
                    if (answered[0]) return;
                    answered[0] = true;
                    handler.removeCallbacks(timeout);
                    int code = getResultCode();
                    String data = getResultData();
                    if (code == RESULT_OK) {
                        new Thread(() -> {
                            try {
                                Snapshot snapshot = Snapshot.read(file);
                                handler.post(() -> callback.onSnapshot(snapshot, data));
                            } catch (Exception e) {
                                handler.post(() -> callback.onError(String.valueOf(e), false, false));
                            }
                        }, "LayoutInspector").start();
                    } else if (code == RESULT_NO_SCREEN) {
                        callback.onError(null, true, false);
                    } else if (code == 0) {
                        callback.onError(null, false, true);
                    } else {
                        callback.onError(data != null ? data : "error " + code, false, false);
                    }
                }
            }, handler, 0, null, null);
        } catch (Exception e) {
            answered[0] = true;
            callback.onError(String.valueOf(e), false, false);
            return;
        }
        handler.postDelayed(timeout, 15000);
    }

    public interface TraceCallback {
        /** the JSON of the app's recorder ({"token", "count", "first", "entries": [[seq, id, time]…]}, or {"missing": true}) */
        void onTrace(JSONObject trace);

        void onError(@Nullable String message, boolean noAgent);
    }

    /**
     * Code Inspector: asks the app's agent which blocks ran from {@code since} on (a sequence number of the
     * recorder; -1 only returns the current count).
     */
    public static void trace(Activity activity, String packageName, long since, TraceCallback callback) {
        Handler handler = new Handler(Looper.getMainLooper());
        File dir = activity.getExternalFilesDir("inspector");
        if (dir == null) dir = new File(activity.getCacheDir(), "inspector");
        dir.mkdirs();
        File file = new File(dir, "trace.zip");
        Uri uri;
        try {
            FileUtil.writeFile(file.getAbsolutePath(), "");
            uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", file);
            activity.grantUriPermission(packageName, uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            callback.onError(String.valueOf(e), false);
            return;
        }
        boolean[] answered = {false};
        Runnable timeout = () -> {
            if (answered[0]) return;
            answered[0] = true;
            callback.onError("The app did not answer", false);
        };
        Intent intent = new Intent(ACTION)
                .setComponent(new ComponentName(packageName, packageName + "." + AGENT + "$Receiver"))
                .setData(uri)
                .putExtra("command", "trace")
                .putExtra("since", since)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_INCLUDE_STOPPED_PACKAGES | Intent.FLAG_RECEIVER_FOREGROUND);
        try {
            activity.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent result) {
                    if (answered[0]) return;
                    answered[0] = true;
                    handler.removeCallbacks(timeout);
                    int code = getResultCode();
                    String data = getResultData();
                    if (code == RESULT_OK) {
                        new Thread(() -> {
                            JSONObject trace = null;
                            try (ZipInputStream zip = new ZipInputStream(new FileInputStream(file))) {
                                ZipEntry entry;
                                while ((entry = zip.getNextEntry()) != null) {
                                    if (entry.getName().equals("trace.json")) {
                                        trace = new JSONObject(new String(readAll(zip), StandardCharsets.UTF_8));
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                            // an agent from before the Code Inspector answers with a snapshot
                            JSONObject answer = trace;
                            handler.post(() -> {
                                if (answer != null) {
                                    callback.onTrace(answer);
                                } else {
                                    try {
                                        callback.onTrace(new JSONObject().put("missing", true));
                                    } catch (Exception ignored) {
                                    }
                                }
                            });
                        }, "LayoutInspector").start();
                    } else if (code == 0) {
                        callback.onError(null, true);
                    } else {
                        callback.onError(data != null ? data : "error " + code, false);
                    }
                }
            }, handler, 0, null, null);
        } catch (Exception e) {
            answered[0] = true;
            callback.onError(String.valueOf(e), false);
            return;
        }
        handler.postDelayed(timeout, 15000);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ model

    public static final class Snapshot {
        public String activity = "";
        public int width, height;
        public float density = 1f;
        /** size of the picture / size of the screen */
        public float scale = 1f;
        public boolean truncated;
        @Nullable
        public Bitmap picture;
        public final List<Node> roots = new ArrayList<>();
        /** every node, parents before children (drawing order) */
        public final List<Node> all = new ArrayList<>();

        static Snapshot read(File file) throws Exception {
            byte[] json = null;
            Bitmap picture = null;
            try (ZipInputStream zip = new ZipInputStream(new FileInputStream(file))) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.getName().equals("snapshot.json")) json = readAll(zip);
                    else if (entry.getName().startsWith("screen.")) {
                        byte[] bytes = readAll(zip);
                        picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    }
                }
            }
            if (json == null) throw new IOException("Empty snapshot");
            JSONObject o = new JSONObject(new String(json, StandardCharsets.UTF_8));
            Snapshot s = new Snapshot();
            s.activity = o.optString("activity");
            s.width = o.optInt("width");
            s.height = o.optInt("height");
            s.density = (float) o.optDouble("density", 1);
            s.scale = (float) o.optDouble("scale", 1);
            s.truncated = o.optBoolean("truncated");
            s.picture = picture;
            JSONArray windows = o.optJSONArray("windows");
            if (windows != null) {
                for (int i = 0; i < windows.length(); i++) {
                    JSONObject window = windows.getJSONObject(i);
                    Node root = Node.read(window.getJSONObject("root"), null, 0, s.all);
                    root.windowTitle = window.optString("title");
                    s.roots.add(root);
                }
            }
            return s;
        }

        @Nullable
        public Node find(int hash) {
            for (Node node : all) if (node.hash == hash) return node;
            return null;
        }

        /** The top-most shown node at a point of the screen (px). */
        @Nullable
        public Node at(float x, float y) {
            for (int i = all.size() - 1; i >= 0; i--) {
                Node node = all.get(i);
                if (node.shown && node.width() > 0 && node.height() > 0
                        && x >= node.left && x < node.right && y >= node.top && y < node.bottom) {
                    return node;
                }
            }
            return null;
        }
    }

    public static final class Node {
        public int hash;
        public String className = "";
        @Nullable
        public String id;
        @Nullable
        public String text;
        public int left, top, right, bottom;
        public int visibility;
        public float alpha = 1f;
        /** it and all its parents are VISIBLE */
        public boolean shown;
        public boolean compose;
        public int depth;
        @Nullable
        public Node parent;
        @Nullable
        public String windowTitle;
        public final List<Node> children = new ArrayList<>();
        /** group, name, value, editable property ("" = read-only) */
        public final List<String[]> attributes = new ArrayList<>();

        static Node read(JSONObject o, @Nullable Node parent, int depth, List<Node> all) throws Exception {
            Node n = new Node();
            n.hash = o.optInt("h");
            n.className = o.optString("c");
            n.id = o.has("id") ? o.optString("id") : null;
            n.text = o.has("text") ? o.optString("text") : null;
            n.left = o.optInt("l");
            n.top = o.optInt("t");
            n.right = o.optInt("r");
            n.bottom = o.optInt("b");
            n.visibility = o.optInt("v");
            n.alpha = (float) o.optDouble("a", 1);
            n.shown = o.optBoolean("s", true);
            n.compose = o.optBoolean("compose");
            n.depth = depth;
            n.parent = parent;
            JSONArray attrs = o.optJSONArray("attrs");
            if (attrs != null) {
                for (int i = 0; i < attrs.length(); i++) {
                    JSONArray row = attrs.getJSONArray(i);
                    n.attributes.add(new String[]{row.optString(0), row.optString(1), row.optString(2), row.optString(3)});
                }
            }
            all.add(n);
            JSONArray children = o.optJSONArray("ch");
            if (children != null) {
                for (int i = 0; i < children.length(); i++) {
                    n.children.add(read(children.getJSONObject(i), n, depth + 1, all));
                }
            }
            return n;
        }

        public int width() {
            return right - left;
        }

        public int height() {
            return bottom - top;
        }

        public String simpleName() {
            if (compose) return className;
            int dot = className.lastIndexOf('.');
            String name = dot >= 0 ? className.substring(dot + 1) : className;
            return name.replace('$', '.');
        }

        @Nullable
        public String attribute(String name) {
            for (String[] row : attributes) if (row[1].equals(name)) return row[2];
            return null;
        }
    }
}
