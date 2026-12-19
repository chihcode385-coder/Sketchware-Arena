package pro.sketchware.deviceagent;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.Selection;
import android.text.method.PasswordTransformationMethod;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Checkable;
import android.widget.TextView;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;

/**
 * Runs inside the processes of the apps in the embedded BlackBox engine (Sketchware's own stub processes, so our
 * code is there): when the app's main process starts, it opens a local socket the AI's {@link BlackBoxAgentDevice}
 * talks to. It reads the views directly (no accessibility service, no permission), taps / types by sending the events
 * to the views, draws screenshots, and writes the app's crashes to a file Sketchware reads.
 */
public final class GuestInspector extends AppLifecycleCallback {

    private static final String TAG = "GuestInspector";
    private static final int MAX_NODES = 1500;
    /** The error when the app isn't the one on screen. */
    public static final String BACKGROUND = "the app is in the background (another app, Sketchware or a system dialog is on "
            + "screen): run `sk-device launch` to bring it back";

    /** Abstract socket name of an app's inspector. */
    public static String socketName(String packageName) {
        return "sketchware.deviceagent." + packageName;
    }

    /** The crash log of a guest app, in Sketchware's own files (same in every process). */
    public static File crashFile(File hostFilesDir, String packageName) {
        return new File(hostFilesDir, "deviceagent/crash-" + packageName + ".txt");
    }

    /** Called in every engine process (guest apps) before the app is attached. */
    public static void install(File hostFilesDir) {
        try {
            BlackBoxCore.get().addAppLifecycleCallback(new GuestInspector(hostFilesDir));
        } catch (Throwable t) {
            Log.w(TAG, "can't install", t);
        }
    }

    private final File hostFilesDir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String packageName = "";
    @Nullable
    private volatile Activity resumed;
    @Nullable
    private volatile Activity last;

    private GuestInspector(File hostFilesDir) {
        this.hostFilesDir = hostFilesDir;
    }

    @Override
    public void afterApplicationOnCreate(String packageName, String processName, Application application, int userId) {
        if (packageName == null || (processName != null && !processName.equals(packageName))) return;
        this.packageName = packageName;
        try {
            application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity a, Bundle b) {
                    last = a;
                }

                @Override
                public void onActivityStarted(Activity a) {
                    last = a;
                }

                @Override
                public void onActivityResumed(Activity a) {
                    resumed = a;
                    last = a;
                }

                @Override
                public void onActivityPaused(Activity a) {
                    if (resumed == a) resumed = null;
                }

                @Override
                public void onActivityStopped(Activity a) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity a, Bundle b) {
                }

                @Override
                public void onActivityDestroyed(Activity a) {
                    if (last == a) last = null;
                    if (resumed == a) resumed = null;
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "activity callbacks", t);
        }
        installCrashRecorder();
        Thread server = new Thread(this::serve, "sketchware-inspector");
        server.setDaemon(true);
        server.start();
    }

    private void installCrashRecorder() {
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter trace = new StringWriter();
                error.printStackTrace(new PrintWriter(trace));
                File file = crashFile(hostFilesDir, packageName);
                File dir = file.getParentFile();
                if (dir != null) //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                try (OutputStream out = new FileOutputStream(file, true)) {
                    out.write(("FATAL EXCEPTION: " + thread.getName() + "\nProcess: " + packageName + ", PID: "
                            + android.os.Process.myPid() + "\n" + trace + "\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    // ------------------------------------------------------------------ socket

    private void serve() {
        LocalServerSocket server;
        try {
            server = new LocalServerSocket(socketName(packageName));
        } catch (Exception e) {
            Log.w(TAG, "can't open the inspector socket", e);
            return;
        }
        while (true) {
            try {
                LocalSocket socket = server.accept();
                Thread t = new Thread(() -> handle(socket), "sketchware-inspector-call");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                Log.w(TAG, "accept", e);
                return;
            }
        }
    }

    private void handle(LocalSocket socket) {
        try (LocalSocket s = socket) {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) return;
            JSONObject reply;
            try {
                reply = execute(new JSONObject(line));
                reply.put("ok", true);
            } catch (Throwable t) {
                reply = new JSONObject().put("ok", false).put("error", t.getMessage() == null ? t.toString() : t.getMessage());
            }
            Activity r = resumed;
            reply.put("resumed", r != null);
            Activity task = r != null ? r : last;
            if (task != null) {
                reply.put("taskId", task.getTaskId());
                reply.put("activity", task.getClass().getName());
            }
            OutputStream out = s.getOutputStream();
            out.write((reply + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable t) {
            Log.w(TAG, "call", t);
        }
    }

    private JSONObject execute(JSONObject request) throws Exception {
        String cmd = request.optString("cmd");
        if (resumed == null && !cmd.equals("info") && !cmd.equals("size") && !cmd.equals("ui")) {
            // its windows are hidden: touches would go to a screen nobody sees
            throw new IllegalStateException(BACKGROUND);
        }
        switch (cmd) {
            case "info":
                return new JSONObject();
            case "size": {
                DisplayMetrics m = new DisplayMetrics();
                View root = onMain(this::activeRoot);
                WindowManager wm = root == null ? null : (WindowManager) root.getContext().getSystemService(android.content.Context.WINDOW_SERVICE);
                if (wm != null) wm.getDefaultDisplay().getRealMetrics(m);
                else m = android.content.res.Resources.getSystem().getDisplayMetrics();
                return new JSONObject().put("width", m.widthPixels).put("height", m.heightPixels);
            }
            case "ui":
                return new JSONObject().put("xml", onMain(this::dump));
            case "screenshot":
                return new JSONObject().put("jpeg", Base64.encodeToString(screenshot(), Base64.NO_WRAP));
            case "tap":
                touch(request.getInt("x"), request.getInt("y"), request.getInt("x"), request.getInt("y"), 60, 1);
                return new JSONObject();
            case "longpress":
                touch(request.getInt("x"), request.getInt("y"), request.getInt("x"), request.getInt("y"), 800, 1);
                return new JSONObject();
            case "swipe": {
                int ms = Math.max(50, request.optInt("ms", 300));
                touch(request.getInt("x1"), request.getInt("y1"), request.getInt("x2"), request.getInt("y2"), ms, Math.max(2, ms / 16));
                return new JSONObject();
            }
            case "type":
                onMain(() -> {
                    type(request.getString("text"), request.optBoolean("clear"));
                    return null;
                });
                return new JSONObject();
            case "key": {
                String key = request.getString("key");
                if (injectWorks) {
                    try {
                        instrumentation.sendKeyDownUpSync(keyCode(key));
                        return new JSONObject();
                    } catch (RuntimeException e) {
                        Log.w(TAG, "key inject failed, sending to the views", e);
                    }
                }
                onMain(() -> {
                    key(key);
                    return null;
                });
                return new JSONObject();
            }
            default:
                throw new IllegalArgumentException("unknown command " + cmd);
        }
    }

    private <T> T onMain(Callable<T> work) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return work.call();
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            try {
                result.set(work.call());
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        if (!done.await(20, TimeUnit.SECONDS)) {
            throw new IllegalStateException("the app's main thread doesn't answer (busy or frozen: an ANR?)");
        }
        if (error.get() != null) {
            Throwable t = error.get();
            if (t instanceof Exception) throw (Exception) t;
            throw new RuntimeException(t);
        }
        return result.get();
    }

    // ------------------------------------------------------------------ windows

    private static final class Root {
        final View view;
        final WindowManager.LayoutParams params;

        Root(View view, @Nullable WindowManager.LayoutParams params) {
            this.view = view;
            this.params = params;
        }
    }

    /** The windows of this process, bottom to top. */
    @SuppressWarnings("unchecked")
    private List<Root> roots() {
        List<Root> out = new ArrayList<>();
        try {
            Class<?> global = Class.forName("android.view.WindowManagerGlobal");
            Object instance = global.getMethod("getInstance").invoke(null);
            Field viewsField = global.getDeclaredField("mViews");
            Field paramsField = global.getDeclaredField("mParams");
            viewsField.setAccessible(true);
            paramsField.setAccessible(true);
            List<View> views = new ArrayList<>((List<View>) viewsField.get(instance));
            List<WindowManager.LayoutParams> params = new ArrayList<>((List<WindowManager.LayoutParams>) paramsField.get(instance));
            for (int i = 0; i < views.size(); i++) {
                View v = views.get(i);
                if (v == null || v.getWindowToken() == null || v.getVisibility() != View.VISIBLE) continue;
                out.add(new Root(v, i < params.size() ? params.get(i) : null));
            }
        } catch (Throwable t) {
            Log.w(TAG, "WindowManagerGlobal", t);
        }
        if (out.isEmpty()) {
            Activity a = resumed != null ? resumed : last;
            if (a != null && a.getWindow() != null) out.add(new Root(a.getWindow().getDecorView(), a.getWindow().getAttributes()));
        }
        return out;
    }

    /** The window the user interacts with: the top one that takes touches (dialog, menu, or the activity). */
    @Nullable
    private View activeRoot() {
        List<Root> roots = roots();
        for (int i = roots.size() - 1; i >= 0; i--) {
            Root r = roots.get(i);
            WindowManager.LayoutParams p = r.params;
            if (p != null && (p.type == WindowManager.LayoutParams.TYPE_TOAST
                    || (p.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)) continue;
            return r.view;
        }
        return null;
    }

    private View requireRoot() {
        View root = activeRoot();
        if (root == null) throw new IllegalStateException("the app has no window on screen");
        return root;
    }

    // ------------------------------------------------------------------ UI tree (uiautomator format)

    private String dump() {
        View root = requireRoot();
        StringBuilder sb = new StringBuilder("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">");
        int[] count = {0};
        dumpView(root, sb, count);
        return sb.append("</hierarchy>").toString();
    }

    private void dumpView(View v, StringBuilder sb, int[] count) {
        if (v.getVisibility() != View.VISIBLE || count[0] >= MAX_NODES) return;
        count[0]++;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        String cls = v.getAccessibilityClassName() != null ? v.getAccessibilityClassName().toString() : v.getClass().getName();
        String text = "";
        String desc = v.getContentDescription() == null ? "" : v.getContentDescription().toString();
        boolean editable = false, password = false;
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            text = tv.getText() == null ? "" : tv.getText().toString();
            editable = tv.onCheckIsTextEditor() && tv.isEnabled();
            password = tv.getTransformationMethod() instanceof PasswordTransformationMethod;
            if (editable && text.isEmpty() && tv.getHint() != null && desc.isEmpty()) desc = "hint: " + tv.getHint();
        }
        if (editable && !cls.contains("EditText")) cls = "android.widget.EditText";
        sb.append("<node class=\"").append(esc(cls)).append('"')
                .append(" package=\"").append(esc(packageName)).append('"')
                .append(" resource-id=\"").append(esc(idName(v))).append('"')
                .append(" text=\"").append(esc(text)).append('"')
                .append(" content-desc=\"").append(esc(desc)).append('"')
                .append(" clickable=\"").append(v.isClickable() && v.isEnabled()).append('"')
                .append(" long-clickable=\"").append(v.isLongClickable()).append('"')
                .append(" checkable=\"").append(v instanceof Checkable).append('"')
                .append(" checked=\"").append(v instanceof Checkable && ((Checkable) v).isChecked()).append('"')
                .append(" scrollable=\"").append(v.canScrollVertically(1) || v.canScrollVertically(-1)
                        || v.canScrollHorizontally(1) || v.canScrollHorizontally(-1)).append('"')
                .append(" enabled=\"").append(v.isEnabled()).append('"')
                .append(" focused=\"").append(v.isFocused()).append('"')
                .append(" selected=\"").append(v.isSelected()).append('"')
                .append(" password=\"").append(password).append('"')
                .append(" bounds=\"[").append(loc[0]).append(',').append(loc[1]).append("][").append(loc[0] + v.getWidth())
                .append(',').append(loc[1] + v.getHeight()).append("]\">");
        AccessibilityNodeProvider provider = null;
        try {
            provider = v.getAccessibilityNodeProvider();
        } catch (Throwable ignored) {
        }
        int before = count[0];
        if (provider != null) {
            // Compose, WebView, Flutter, custom views: their content only exists as virtual accessibility nodes
            try {
                AccessibilityNodeInfo info = provider.createAccessibilityNodeInfo(AccessibilityNodeProvider.HOST_VIEW_ID);
                if (info != null) dumpVirtualChildren(provider, info, sb, count, 0);
            } catch (Throwable t) {
                Log.w(TAG, "virtual nodes of " + cls, t);
            }
        }
        if (count[0] == before && v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dumpView(g.getChildAt(i), sb, count);
        }
        sb.append("</node>");
    }

    @Nullable
    private static Method childIdMethod;
    private static boolean childIdLooked;

    /** The virtual id of a child of a virtual node (AccessibilityNodeInfo#getChildId is hidden). */
    private static int childVirtualId(AccessibilityNodeInfo info, int index) throws Exception {
        if (!childIdLooked) {
            childIdLooked = true;
            childIdMethod = AccessibilityNodeInfo.class.getDeclaredMethod("getChildId", int.class);
            childIdMethod.setAccessible(true);
        }
        if (childIdMethod == null) throw new NoSuchMethodException("getChildId");
        long id = (Long) childIdMethod.invoke(info, index);
        return (int) (id >> 32);
    }

    private void dumpVirtualChildren(AccessibilityNodeProvider provider, AccessibilityNodeInfo parent, StringBuilder sb,
                                     int[] count, int depth) throws Exception {
        if (depth > 40) return;
        for (int i = 0; i < parent.getChildCount() && count[0] < MAX_NODES; i++) {
            AccessibilityNodeInfo n = provider.createAccessibilityNodeInfo(childVirtualId(parent, i));
            if (n == null || !n.isVisibleToUser()) continue;
            count[0]++;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            String id = n.getViewIdResourceName();
            sb.append("<node class=\"").append(esc(n.getClassName() == null ? "android.view.View" : n.getClassName().toString())).append('"')
                    .append(" package=\"").append(esc(packageName)).append('"')
                    .append(" resource-id=\"").append(esc(id == null ? "" : id)).append('"')
                    .append(" text=\"").append(esc(n.getText() == null ? "" : n.getText().toString())).append('"')
                    .append(" content-desc=\"").append(esc(n.getContentDescription() == null ? "" : n.getContentDescription().toString())).append('"')
                    .append(" clickable=\"").append(n.isClickable() && n.isEnabled()).append('"')
                    .append(" long-clickable=\"").append(n.isLongClickable()).append('"')
                    .append(" checkable=\"").append(n.isCheckable()).append('"')
                    .append(" checked=\"").append(n.isChecked()).append('"')
                    .append(" scrollable=\"").append(n.isScrollable()).append('"')
                    .append(" enabled=\"").append(n.isEnabled()).append('"')
                    .append(" focused=\"").append(n.isFocused()).append('"')
                    .append(" selected=\"").append(n.isSelected()).append('"')
                    .append(" password=\"").append(n.isPassword()).append('"')
                    .append(n.isEditable() ? " editable=\"true\"" : "")
                    .append(" bounds=\"[").append(r.left).append(',').append(r.top).append("][").append(r.right).append(',')
                    .append(r.bottom).append("]\">");
            dumpVirtualChildren(provider, n, sb, count, depth + 1);
            sb.append("</node>");
        }
    }

    private static String idName(View v) {
        int id = v.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) return "";
        try {
            return v.getResources().getResourceName(id);
        } catch (Exception e) {
            return "";
        }
    }

    private static String esc(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\n' -> sb.append("&#10;");
                default -> {
                    if (c >= 0x20 || c == '\t') sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ input

    private final android.app.Instrumentation instrumentation = new android.app.Instrumentation();
    /** False once Android refused injecting events (then they're sent to the views directly). */
    private volatile boolean injectWorks = true;
    private volatile boolean injectWorked;

    /**
     * A touch from (x1, y1) to (x2, y2) over {@code ms}, with {@code moves} move events. Real input events first
     * (Android lets an app inject into its own windows, and the guest apps' windows are Sketchware's), so the
     * keyboard, ripples, Compose gestures and predictive back behave like a finger; else straight to the views.
     */
    private void touch(int x1, int y1, int x2, int y2, int ms, int moves) throws Exception {
        if (injectWorks) {
            try {
                long down = SystemClock.uptimeMillis();
                inject(down, down, MotionEvent.ACTION_DOWN, x1, y1);
                try {
                    if (x1 == x2 && y1 == y2) {
                        Thread.sleep(ms);
                    } else {
                        for (int i = 1; i <= moves; i++) {
                            Thread.sleep(Math.max(1, ms / moves));
                            float f = i / (float) moves;
                            inject(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f);
                        }
                    }
                } finally {
                    inject(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2, y2);
                }
                injectWorked = true;
                return;
            } catch (RuntimeException e) {
                if (injectWorked) {
                    // it works, but not there: the point is on a window of another app
                    throw new IllegalStateException("that point is covered by another window (the keyboard or a system "
                            + "dialog): close it with `sk-device key back`, or tap elsewhere");
                }
                Log.w(TAG, "inject refused, sending to the views", e);
                injectWorks = false;
            }
        }
        dispatchTouch(x1, y1, x2, y2, ms, moves);
    }

    private void inject(long downTime, long time, int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(downTime, time, action, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            instrumentation.sendPointerSync(e);
        } finally {
            e.recycle();
        }
    }

    private void dispatchTouch(int x1, int y1, int x2, int y2, int ms, int moves) throws Exception {
        View root = onMain(this::requireRoot);
        int[] loc = onMain(() -> {
            int[] l = new int[2];
            root.getLocationOnScreen(l);
            return l;
        });
        long down = SystemClock.uptimeMillis();
        send(root, loc, down, down, MotionEvent.ACTION_DOWN, x1, y1);
        if (x1 == x2 && y1 == y2) {
            Thread.sleep(ms);
        } else {
            for (int i = 1; i <= moves; i++) {
                Thread.sleep(Math.max(1, ms / moves));
                float f = i / (float) moves;
                send(root, loc, down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f);
            }
        }
        send(root, loc, down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2, y2);
    }

    private void send(View root, int[] loc, long downTime, long time, int action, float x, float y) throws Exception {
        onMain(() -> {
            MotionEvent e = MotionEvent.obtain(downTime, time, action, x, y, 0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            e.offsetLocation(-loc[0], -loc[1]);
            try {
                root.dispatchTouchEvent(e);
            } finally {
                e.recycle();
            }
            return null;
        });
    }

    private void type(String text, boolean clear) {
        View root = requireRoot();
        View focus = root.findFocus();
        if (focus instanceof TextView && ((TextView) focus).onCheckIsTextEditor()) {
            TextView tv = (TextView) focus;
            Editable editable = tv.getEditableText();
            if (editable != null) {
                if (clear) editable.clear();
                editable.append(text);
                Selection.setSelection(editable, editable.length());
            } else {
                tv.setText(clear ? text : tv.getText() + text);
            }
            return;
        }
        if (focus == null) throw new IllegalStateException("no text field has the focus: tap one first");
        InputConnection ic = focus.onCreateInputConnection(new EditorInfo());
        if (ic == null) throw new IllegalStateException("the focused element doesn't take text: tap a text field first");
        if (clear) {
            ic.performContextMenuAction(android.R.id.selectAll);
            ic.commitText("", 1);
        }
        ic.commitText(text, 1);
    }

    private static int keyCode(String key) {
        return switch (key) {
            case "enter" -> KeyEvent.KEYCODE_ENTER;
            case "tab" -> KeyEvent.KEYCODE_TAB;
            case "delete" -> KeyEvent.KEYCODE_DEL;
            default -> KeyEvent.KEYCODE_BACK;
        };
    }

    private void key(String key) {
        int code = keyCode(key);
        View root = requireRoot();
        long now = SystemClock.uptimeMillis();
        boolean handled = root.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        handled |= root.dispatchKeyEvent(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0));
        if (!handled && code == KeyEvent.KEYCODE_BACK) {
            Activity a = resumed;
            if (a != null && a.getWindow() != null && a.getWindow().getDecorView() == root) a.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ screenshot

    private byte[] screenshot() throws Exception {
        List<Root> roots = onMain(this::roots);
        if (roots.isEmpty()) throw new IllegalStateException("the app has no window on screen");
        DisplayMetrics m = new DisplayMetrics();
        WindowManager wm = (WindowManager) roots.get(0).view.getContext().getSystemService(android.content.Context.WINDOW_SERVICE);
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(m);
        int width = Math.max(1, m.widthPixels), height = Math.max(1, m.heightPixels);
        Bitmap screen = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(screen);
        canvas.drawColor(Color.BLACK);
        Activity activity = resumed != null ? resumed : last;
        Window window = activity == null ? null : activity.getWindow();
        for (Root r : roots) {
            WindowManager.LayoutParams p = r.params;
            if (p != null && (p.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
                canvas.drawColor(Color.argb(Math.round(255 * Math.max(0f, Math.min(1f, p.dimAmount))), 0, 0, 0));
            }
            int[] loc = onMain(() -> {
                int[] l = new int[2];
                r.view.getLocationOnScreen(l);
                return l;
            });
            Bitmap copy = null;
            if (window != null && r.view == window.getDecorView() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                copy = pixelCopy(window, r.view.getWidth(), r.view.getHeight());
            }
            if (copy != null) {
                canvas.drawBitmap(copy, loc[0], loc[1], null);
                copy.recycle();
                continue;
            }
            onMain(() -> {
                int save = canvas.save();
                try {
                    canvas.translate(loc[0], loc[1]);
                    r.view.draw(canvas);
                } catch (Throwable t) {
                    Log.w(TAG, "draw", t); // e.g. hardware bitmaps can't be drawn in software
                } finally {
                    canvas.restoreToCount(save);
                }
                return null;
            });
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        screen.compress(Bitmap.CompressFormat.JPEG, 90, out);
        screen.recycle();
        return out.toByteArray();
    }

    /** What the window really shows (GPU content too), or null. */
    @Nullable
    private Bitmap pixelCopy(Window window, int width, int height) {
        if (width <= 0 || height <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null;
        try {
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            CountDownLatch done = new CountDownLatch(1);
            int[] result = {-1};
            main.post(() -> {
                try {
                    PixelCopy.request(window, bitmap, r -> {
                        result[0] = r;
                        done.countDown();
                    }, main);
                } catch (Throwable t) {
                    done.countDown();
                }
            });
            if (done.await(5, TimeUnit.SECONDS) && result[0] == PixelCopy.SUCCESS) return bitmap;
            bitmap.recycle();
        } catch (Throwable t) {
            Log.w(TAG, "PixelCopy", t);
        }
        return null;
    }
}
