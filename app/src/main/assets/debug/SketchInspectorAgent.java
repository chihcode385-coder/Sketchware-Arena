package <?package_name?>;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Picture;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Sketchware "Layout Inspector" agent. It is only added to debug builds of the built-in builder.
 * Sketchware asks for a snapshot of the screen on display (views, their attributes, a picture) and can change
 * some attributes of a view while the app runs. Nothing runs until Sketchware asks, except the optional
 * inspector bubble inside the app ({@code Overlay}).
 */
public class SketchInspectorAgent extends ContentProvider {

    public static final String ACTION = "pro.sketchware.action.INSPECT_LAYOUT";
    private static final String HOST_AUTHORITY = "<?host_authority?>";
    private static final String TAG = "SketchInspector";
    private static final int RESULT_OK = 1;
    private static final int RESULT_NO_SCREEN = 2;
    private static final int RESULT_FAILED = 3;
    private static final int MAX_NODES = 4000;
    private static final int MAX_IMAGE_SIDE = 1600;

    private static WeakReference<Activity> current;

    @Override
    public boolean onCreate() {
        try {
            Context app = getContext().getApplicationContext();
            if (app instanceof Application) {
                ((Application) app).registerActivityLifecycleCallbacks(new Tracker());
            }
        } catch (Throwable t) {
            Log.e(TAG, "Layout Inspector agent failed to start", t);
        }
        return true;
    }

    // ------------------------------------------------------------------ requests from Sketchware

    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(final Context context, Intent intent) {
            if (!ACTION.equals(intent.getAction())) return;
            final Uri uri = intent.getData();
            if (uri == null || !HOST_AUTHORITY.equals(uri.getAuthority())) {
                setResultCode(RESULT_FAILED);
                setResultData("Untrusted sender");
                return;
            }
            final OutputStream out;
            try {
                // only Sketchware can let us write there: proves who asks before anything is changed
                out = context.getContentResolver().openOutputStream(uri, "w");
                if (out == null) throw new java.io.IOException("Cannot write " + uri);
            } catch (Throwable t) {
                setResultCode(RESULT_FAILED);
                setResultData(String.valueOf(t));
                return;
            }
            if ("trace".equals(intent.getStringExtra("command"))) {
                // Code Inspector: which blocks ran (no screen needed)
                int code = RESULT_OK;
                String data = null;
                try {
                    ZipOutputStream zip = new ZipOutputStream(out);
                    zip.putNextEntry(new ZipEntry("trace.json"));
                    zip.write(readTrace(intent.getLongExtra("since", -1)).getBytes("UTF-8"));
                    zip.closeEntry();
                    zip.finish();
                } catch (Throwable t) {
                    code = RESULT_FAILED;
                    data = String.valueOf(t);
                } finally {
                    closeQuietly(out);
                }
                setResultCode(code);
                setResultData(data);
                return;
            }
            Activity activity = current == null ? null : current.get();
            if (activity == null || activity.isFinishing()) {
                closeQuietly(out);
                setResultCode(RESULT_NO_SCREEN);
                setResultData(null);
                return;
            }
            String message = null;
            final byte[] json;
            final Bitmap picture;
            try {
                List<View> roots = roots(activity);
                if ("overlay".equals(intent.getStringExtra("command"))) {
                    overlayEnabled = intent.getBooleanExtra("show", true);
                    overlayHidden = false;
                    updateOverlay(activity);
                } else if ("set".equals(intent.getStringExtra("command"))) {
                    message = edit(roots, intent.getIntExtra("view", 0), intent.getStringExtra("property"),
                            intent.getStringExtra("value"));
                    for (View root : roots) relayout(root);
                }
                Capture capture = new Capture(activity);
                json = capture.json(roots).toString().getBytes("UTF-8");
                hideOverlays(roots, true);
                try {
                    picture = capture.picture(roots);
                } finally {
                    hideOverlays(roots, false);
                }
            } catch (Throwable t) {
                Log.e(TAG, "Snapshot failed", t);
                closeQuietly(out);
                setResultCode(RESULT_FAILED);
                setResultData(String.valueOf(t));
                return;
            }
            final String resultMessage = message;
            final PendingResult pending = goAsync();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    int code = RESULT_OK;
                    String data = resultMessage;
                    try {
                        ZipOutputStream zip = new ZipOutputStream(out);
                        zip.putNextEntry(new ZipEntry("snapshot.json"));
                        zip.write(json);
                        zip.closeEntry();
                        if (picture != null) {
                            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                            picture.compress(Bitmap.CompressFormat.JPEG, 90, bytes);
                            zip.putNextEntry(new ZipEntry("screen.jpg"));
                            zip.write(bytes.toByteArray());
                            zip.closeEntry();
                        }
                        zip.finish();
                    } catch (Throwable t) {
                        code = RESULT_FAILED;
                        data = String.valueOf(t);
                    } finally {
                        closeQuietly(out);
                        if (picture != null) picture.recycle();
                    }
                    pending.setResultCode(code);
                    pending.setResultData(data);
                    pending.finish();
                }
            }, TAG).start();
        }
    }

    // ------------------------------------------------------------------ Code Inspector

    private static final String BLOCK_MAP_ASSET = "sketchware/blockmap.json";
    private static final String ACTION_OPEN_BLOCK = "pro.sketchware.action.OPEN_BLOCK";
    private static JSONObject blockMap;
    private static boolean blockMapRead;
    /** "Clear" in the bubble: counts start here */
    private static long traceBase;

    /** The recorder added by the generator to debug builds (SketchTrace), as JSON; {"missing":true} without it. */
    static String readTrace(long since) {
        try {
            Class<?> recorder = Class.forName("<?package_name?>.SketchTrace");
            return (String) recorder.getMethod("read", long.class).invoke(null, since);
        } catch (Throwable t) {
            return "{\"missing\":true}";
        }
    }

    /** generated line → block map of this build (also names the blocks of the trace) */
    static JSONObject blockMap(Context context) {
        if (blockMapRead) return blockMap;
        blockMapRead = true;
        try {
            java.io.InputStream in = context.getAssets().open(BLOCK_MAP_ASSET);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) bytes.write(buffer, 0, n);
            in.close();
            blockMap = new JSONObject(new String(bytes.toByteArray(), "UTF-8"));
        } catch (Throwable t) {
            blockMap = null;
        }
        return blockMap;
    }

    private static void closeQuietly(OutputStream out) {
        try {
            out.close();
        } catch (Throwable ignored) {
        }
    }

    /** The windows of the Activity on screen (with its dialogs and popups), bottom to top. */
    private static List<View> roots(Activity activity) {
        List<View> roots = new ArrayList<View>();
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                    if (!root.isAttachedToWindow() || root.getWidth() <= 0 || root.getHeight() <= 0) continue;
                    if (root.getVisibility() != View.VISIBLE) continue;
                    Activity owner = activityOf(root.getContext());
                    if (owner != null && owner != activity) continue;
                    roots.add(root);
                }
            } catch (Throwable t) {
                Log.w(TAG, "WindowInspector: " + t);
                roots.clear();
            }
        }
        View decor = activity.getWindow().getDecorView();
        if (!roots.contains(decor)) roots.add(0, decor);
        return roots;
    }

    private static Activity activityOf(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    private static void relayout(View root) {
        int width = root.getWidth();
        int height = root.getHeight();
        if (width <= 0 || height <= 0) return;
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(root.getLeft(), root.getTop(), root.getRight(), root.getBottom());
    }

    // ------------------------------------------------------------------ live edits

    private static View find(View view, int hash) {
        if (System.identityHashCode(view) == hash) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), hash);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String edit(List<View> roots, int hash, String property, String value) {
        View view = null;
        for (View root : roots) {
            view = find(root, hash);
            if (view != null) break;
        }
        if (view == null) return "The view isn't on screen anymore";
        if (property == null || value == null) return "Nothing to change";
        float density = view.getResources().getDisplayMetrics().density;
        String v = value.trim();
        try {
            if (property.equals("visibility")) {
                String lower = v.toLowerCase(Locale.ROOT);
                view.setVisibility(lower.startsWith("g") ? View.GONE : lower.startsWith("i") ? View.INVISIBLE : View.VISIBLE);
            } else if (property.equals("alpha")) {
                view.setAlpha(Float.parseFloat(v));
            } else if (property.equals("enabled")) {
                view.setEnabled(Boolean.parseBoolean(v));
            } else if (property.equals("text") && view instanceof TextView) {
                ((TextView) view).setText(value);
            } else if (property.equals("hint") && view instanceof TextView) {
                ((TextView) view).setHint(value);
            } else if (property.equals("textSize") && view instanceof TextView) {
                ((TextView) view).setTextSize(TypedValue.COMPLEX_UNIT_SP, Float.parseFloat(stripUnit(v)));
            } else if (property.equals("textColor") && view instanceof TextView) {
                ((TextView) view).setTextColor(Color.parseColor(v));
            } else if (property.equals("backgroundColor")) {
                view.setBackgroundColor(Color.parseColor(v));
            } else if (property.equals("padding")) {
                int[] p = sides(v, density);
                view.setPadding(p[0], p[1], p[2], p[3]);
            } else if (property.equals("margin")) {
                ViewGroup.LayoutParams lp = view.getLayoutParams();
                if (!(lp instanceof ViewGroup.MarginLayoutParams)) return "This view has no margins";
                int[] m = sides(v, density);
                ((ViewGroup.MarginLayoutParams) lp).setMargins(m[0], m[1], m[2], m[3]);
                view.setLayoutParams(lp);
            } else if (property.equals("width") || property.equals("height")) {
                ViewGroup.LayoutParams lp = view.getLayoutParams();
                if (lp == null) return "This view has no layout params";
                String lower = v.toLowerCase(Locale.ROOT);
                int size = lower.startsWith("match") || lower.startsWith("fill") ? ViewGroup.LayoutParams.MATCH_PARENT
                        : lower.startsWith("wrap") ? ViewGroup.LayoutParams.WRAP_CONTENT
                        : Math.round(Float.parseFloat(stripUnit(v)) * density);
                if (property.equals("width")) lp.width = size;
                else lp.height = size;
                view.setLayoutParams(lp);
            } else if (property.equals("weight")) {
                ViewGroup.LayoutParams lp = view.getLayoutParams();
                if (!(lp instanceof LinearLayout.LayoutParams)) return "Only children of a LinearLayout have a weight";
                ((LinearLayout.LayoutParams) lp).weight = Float.parseFloat(v);
                view.setLayoutParams(lp);
            } else if (property.equals("translationX")) {
                view.setTranslationX(Float.parseFloat(stripUnit(v)) * density);
            } else if (property.equals("translationY")) {
                view.setTranslationY(Float.parseFloat(stripUnit(v)) * density);
            } else if (property.equals("elevation")) {
                view.setElevation(Float.parseFloat(stripUnit(v)) * density);
            } else if (property.equals("rotation")) {
                view.setRotation(Float.parseFloat(v));
            } else if (property.equals("scaleX")) {
                view.setScaleX(Float.parseFloat(v));
            } else if (property.equals("scaleY")) {
                view.setScaleY(Float.parseFloat(v));
            } else if (property.equals("checked") && view instanceof CompoundButton) {
                ((CompoundButton) view).setChecked(Boolean.parseBoolean(v));
            } else if (property.equals("progress") && view instanceof ProgressBar) {
                ((ProgressBar) view).setProgress(Integer.parseInt(v));
            } else {
                return "Can't change " + property;
            }
        } catch (RuntimeException e) {
            return "Invalid value for " + property + ": " + value;
        }
        view.requestLayout();
        view.invalidate();
        return null;
    }

    private static String stripUnit(String value) {
        return value.replace("dp", "").replace("dip", "").replace("sp", "").replace("px", "").trim();
    }

    /** "8" or "8, 4" or "8 4 8 4" (dp) → left, top, right, bottom in px */
    private static int[] sides(String value, float density) {
        String[] parts = stripUnit(value).split("[,\\s]+");
        int[] px = new int[parts.length];
        for (int i = 0; i < parts.length; i++) px[i] = Math.round(Float.parseFloat(parts[i]) * density);
        if (px.length == 1) return new int[]{px[0], px[0], px[0], px[0]};
        if (px.length == 2) return new int[]{px[0], px[1], px[0], px[1]};
        if (px.length == 4) return px;
        throw new IllegalArgumentException(value);
    }

    // ------------------------------------------------------------------ snapshot

    private static final class Capture {
        private final Activity activity;
        private final Resources resources;
        private final float density;
        private final float scaledDensity;
        private int count;
        private final int[] location = new int[2];

        Capture(Activity activity) {
            this.activity = activity;
            resources = activity.getResources();
            DisplayMetrics metrics = resources.getDisplayMetrics();
            density = metrics.density;
            scaledDensity = metrics.scaledDensity;
        }

        JSONObject json(List<View> roots) throws Exception {
            JSONObject snapshot = new JSONObject();
            snapshot.put("activity", activity.getClass().getName());
            snapshot.put("package", activity.getPackageName());
            snapshot.put("density", density);
            int[] screen = screenSize(roots);
            snapshot.put("width", screen[0]);
            snapshot.put("height", screen[1]);
            snapshot.put("scale", imageScale(screen));
            JSONArray windows = new JSONArray();
            for (View root : roots) {
                JSONObject window = new JSONObject();
                CharSequence title = null;
                try {
                    ViewGroup.LayoutParams lp = root.getLayoutParams();
                    if (lp instanceof android.view.WindowManager.LayoutParams) {
                        title = ((android.view.WindowManager.LayoutParams) lp).getTitle();
                    }
                } catch (Throwable ignored) {
                }
                window.put("title", title == null ? root.getClass().getSimpleName() : title.toString());
                window.put("root", node(root, true));
                windows.put(window);
            }
            snapshot.put("windows", windows);
            snapshot.put("truncated", count >= MAX_NODES);
            return snapshot;
        }

        private int[] screenSize(List<View> roots) {
            int width = 0;
            int height = 0;
            for (View root : roots) {
                root.getLocationOnScreen(location);
                width = Math.max(width, location[0] + root.getWidth());
                height = Math.max(height, location[1] + root.getHeight());
            }
            return new int[]{Math.max(width, 1), Math.max(height, 1)};
        }

        private float imageScale(int[] screen) {
            int side = Math.max(screen[0], screen[1]);
            return side > MAX_IMAGE_SIDE ? MAX_IMAGE_SIDE / (float) side : 1f;
        }

        /** The windows drawn at their place on the screen (no SurfaceView / video content). */
        Bitmap picture(List<View> roots) {
            int[] screen = screenSize(roots);
            float scale = imageScale(screen);
            Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(screen[0] * scale)),
                    Math.max(1, Math.round(screen[1] * scale)), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.BLACK);
            for (View root : roots) {
                Bitmap window = draw(root);
                if (window == null) continue;
                root.getLocationOnScreen(location);
                canvas.save();
                canvas.scale(scale, scale);
                canvas.drawBitmap(window, location[0], location[1], null);
                canvas.restore();
                window.recycle();
            }
            return bitmap;
        }

        private Bitmap draw(View root) {
            int width = root.getWidth();
            int height = root.getHeight();
            if (Build.VERSION.SDK_INT >= 28) {
                try {
                    // a Picture can hold hardware bitmaps (Glide, Coil…): rendered by the GPU, then read back
                    Picture picture = new Picture();
                    Canvas canvas = picture.beginRecording(width, height);
                    root.draw(canvas);
                    picture.endRecording();
                    Bitmap hardware = Bitmap.createBitmap(picture, width, height, Bitmap.Config.HARDWARE);
                    Bitmap software = hardware.copy(Bitmap.Config.ARGB_8888, false);
                    hardware.recycle();
                    if (software != null) return software;
                } catch (Throwable t) {
                    Log.w(TAG, "Picture capture failed: " + t);
                }
            }
            try {
                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                root.draw(new Canvas(bitmap));
                return bitmap;
            } catch (Throwable t) {
                Log.w(TAG, "Software capture failed: " + t);
                return null;
            }
        }

        private String dp(float px) {
            float value = px / density;
            if (Math.abs(value - Math.round(value)) < 0.05f) return Math.round(value) + "dp";
            return String.format(Locale.US, "%.1fdp", value);
        }

        private String size(int value) {
            if (value == ViewGroup.LayoutParams.MATCH_PARENT) return "match_parent";
            if (value == ViewGroup.LayoutParams.WRAP_CONTENT) return "wrap_content";
            return dp(value);
        }

        private String color(int color) {
            return String.format(Locale.US, "#%08X", color);
        }

        private String idName(int id) {
            if (id == View.NO_ID || (id >>> 24) == 0) return null;
            try {
                String pkg = resources.getResourcePackageName(id);
                String name = resources.getResourceEntryName(id);
                return "android".equals(pkg) ? "android:" + name : name;
            } catch (Throwable t) {
                return null;
            }
        }

        private void attr(JSONArray attrs, String group, String name, Object value, String editable) {
            if (value == null) return;
            JSONArray row = new JSONArray();
            row.put(group);
            row.put(name);
            row.put(String.valueOf(value));
            row.put(editable == null ? "" : editable);
            attrs.put(row);
        }

        private JSONObject node(View view, boolean visibleParents) throws Exception {
            count++;
            JSONObject node = new JSONObject();
            node.put("h", System.identityHashCode(view));
            node.put("c", view.getClass().getName());
            String id = idName(view.getId());
            if (id != null) node.put("id", id);
            view.getLocationOnScreen(location);
            node.put("l", location[0]);
            node.put("t", location[1]);
            node.put("r", location[0] + view.getWidth());
            node.put("b", location[1] + view.getHeight());
            node.put("v", view.getVisibility());
            node.put("a", view.getAlpha());
            boolean shown = visibleParents && view.getVisibility() == View.VISIBLE;
            node.put("s", shown);
            if (view instanceof TextView) {
                CharSequence text = ((TextView) view).getText();
                if (text != null && text.length() > 0) node.put("text", ellipsize(text.toString(), 60));
            }
            node.put("attrs", attributes(view, id));

            JSONArray children = new JSONArray();
            if (view instanceof ViewGroup && count < MAX_NODES) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount() && count < MAX_NODES; i++) {
                    if (isOverlay(group.getChildAt(i))) continue;
                    children.put(node(group.getChildAt(i), shown));
                }
            }
            if (view.getClass().getName().endsWith("AndroidComposeView")) {
                compose(view, children, shown);
            }
            if (children.length() > 0) node.put("ch", children);
            return node;
        }

        private JSONArray attributes(View view, String id) {
            JSONArray a = new JSONArray();
            String v = "View";
            attr(a, v, "class", view.getClass().getName(), null);
            attr(a, v, "id", id == null ? "—" : id, null);
            attr(a, v, "visibility", view.getVisibility() == View.VISIBLE ? "visible"
                    : view.getVisibility() == View.INVISIBLE ? "invisible" : "gone", "visibility");
            attr(a, v, "size", dp(view.getWidth()) + " × " + dp(view.getHeight())
                    + "  (" + view.getWidth() + " × " + view.getHeight() + " px)", null);
            attr(a, v, "position on screen", location[0] + ", " + location[1] + " px", null);
            attr(a, v, "alpha", view.getAlpha(), "alpha");
            attr(a, v, "enabled", view.isEnabled(), "enabled");
            attr(a, v, "clickable", view.isClickable(), null);
            attr(a, v, "focusable", view.isFocusable(), null);
            if (view.isFocused()) attr(a, v, "focused", true, null);
            if (view.isSelected()) attr(a, v, "selected", true, null);
            attr(a, v, "padding", dp(view.getPaddingLeft()) + ", " + dp(view.getPaddingTop()) + ", "
                    + dp(view.getPaddingRight()) + ", " + dp(view.getPaddingBottom()), "padding");
            Drawable background = view.getBackground();
            if (background instanceof ColorDrawable) {
                attr(a, v, "background", color(((ColorDrawable) background).getColor()), "backgroundColor");
            } else {
                attr(a, v, "background", background == null ? "none" : background.getClass().getSimpleName(), "backgroundColor");
            }
            attr(a, v, "elevation", dp(view.getElevation()), "elevation");
            attr(a, v, "translationX", dp(view.getTranslationX()), "translationX");
            attr(a, v, "translationY", dp(view.getTranslationY()), "translationY");
            attr(a, v, "rotation", view.getRotation(), "rotation");
            attr(a, v, "scaleX", view.getScaleX(), "scaleX");
            attr(a, v, "scaleY", view.getScaleY(), "scaleY");
            if (view.getContentDescription() != null) attr(a, v, "contentDescription", view.getContentDescription(), null);
            if (view.getTag() != null) attr(a, v, "tag", ellipsize(String.valueOf(view.getTag()), 80), null);
            if (view.getScrollX() != 0 || view.getScrollY() != 0) {
                attr(a, v, "scroll", view.getScrollX() + ", " + view.getScrollY() + " px", null);
            }

            ViewGroup.LayoutParams lp = view.getLayoutParams();
            if (lp != null) {
                String l = "Layout";
                attr(a, l, "layout_width", size(lp.width), "width");
                attr(a, l, "layout_height", size(lp.height), "height");
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
                    attr(a, l, "layout_margin", dp(m.leftMargin) + ", " + dp(m.topMargin) + ", "
                            + dp(m.rightMargin) + ", " + dp(m.bottomMargin), "margin");
                }
                if (lp instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
                    attr(a, l, "layout_weight", ll.weight, "weight");
                    if (ll.gravity != -1) attr(a, l, "layout_gravity", gravity(ll.gravity), null);
                } else if (lp instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams fl = (FrameLayout.LayoutParams) lp;
                    if (fl.gravity != -1) attr(a, l, "layout_gravity", gravity(fl.gravity), null);
                }
                attr(a, l, "params", lp.getClass().getName().replace('$', '.'), null);
            }

            if (view instanceof TextView) {
                TextView t = (TextView) view;
                String g = "Text";
                attr(a, g, "text", t.getText() == null ? "" : ellipsize(t.getText().toString(), 300), "text");
                if (t.getHint() != null) attr(a, g, "hint", t.getHint(), "hint");
                attr(a, g, "textSize", String.format(Locale.US, "%.1fsp", t.getTextSize() / scaledDensity), "textSize");
                attr(a, g, "textColor", color(t.getCurrentTextColor()), "textColor");
                attr(a, g, "gravity", gravity(t.getGravity()), null);
                if (t.getTypeface() != null) {
                    attr(a, g, "textStyle", t.getTypeface().isBold() ? (t.getTypeface().isItalic() ? "bold|italic" : "bold")
                            : t.getTypeface().isItalic() ? "italic" : "normal", null);
                }
                if (t.getMaxLines() != Integer.MAX_VALUE && t.getMaxLines() > 0) attr(a, g, "maxLines", t.getMaxLines(), null);
                attr(a, g, "lineCount", t.getLineCount(), null);
                if (t.getEllipsize() != null) attr(a, g, "ellipsize", t.getEllipsize(), null);
            }
            if (view instanceof CompoundButton) {
                attr(a, "Button", "checked", ((CompoundButton) view).isChecked(), "checked");
            }
            if (view instanceof ImageView) {
                ImageView i = (ImageView) view;
                attr(a, "Image", "scaleType", i.getScaleType(), null);
                Drawable d = i.getDrawable();
                attr(a, "Image", "drawable", d == null ? "none" : d.getClass().getSimpleName()
                        + " (" + d.getIntrinsicWidth() + " × " + d.getIntrinsicHeight() + " px)", null);
            }
            if (view instanceof ProgressBar) {
                ProgressBar p = (ProgressBar) view;
                attr(a, "Progress", "progress", p.getProgress(), "progress");
                attr(a, "Progress", "max", p.getMax(), null);
                attr(a, "Progress", "indeterminate", p.isIndeterminate(), null);
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                attr(a, "Group", "childCount", group.getChildCount(), null);
                if (view instanceof LinearLayout) {
                    LinearLayout linear = (LinearLayout) view;
                    attr(a, "Group", "orientation", linear.getOrientation() == LinearLayout.VERTICAL ? "vertical" : "horizontal", null);
                }
            }
            return a;
        }

        private String gravity(int gravity) {
            List<String> parts = new ArrayList<String>();
            int h = gravity & Gravity.HORIZONTAL_GRAVITY_MASK;
            int v = gravity & Gravity.VERTICAL_GRAVITY_MASK;
            if (h == Gravity.CENTER_HORIZONTAL && v == Gravity.CENTER_VERTICAL) return "center";
            if (h == Gravity.CENTER_HORIZONTAL) parts.add("center_horizontal");
            else if (h == Gravity.RIGHT || (gravity & Gravity.END) == Gravity.END && h != Gravity.LEFT) parts.add("end");
            else if (h == Gravity.LEFT || h == Gravity.START) parts.add("start");
            if (v == Gravity.CENTER_VERTICAL) parts.add("center_vertical");
            else if (v == Gravity.BOTTOM) parts.add("bottom");
            else if (v == Gravity.TOP) parts.add("top");
            if (parts.isEmpty()) return String.valueOf(gravity);
            StringBuilder sb = new StringBuilder();
            for (String part : parts) {
                if (sb.length() > 0) sb.append('|');
                sb.append(part);
            }
            return sb.toString();
        }

        // -------------------------------------------------------------- Jetpack Compose (semantics tree)

        private void compose(View view, JSONArray children, boolean shown) {
            try {
                Object owner = view.getClass().getMethod("getSemanticsOwner").invoke(view);
                Object root = owner.getClass().getMethod("getUnmergedRootSemanticsNode").invoke(owner);
                view.getLocationInWindow(location);
                int[] window = {location[0], location[1]};
                view.getLocationOnScreen(location);
                int dx = location[0] - window[0];
                int dy = location[1] - window[1];
                for (Object child : semanticsChildren(root)) {
                    if (count >= MAX_NODES) break;
                    children.put(semantics(child, dx, dy, shown));
                }
            } catch (Throwable t) {
                Log.w(TAG, "Compose semantics: " + t);
            }
        }

        private List<?> semanticsChildren(Object node) throws Exception {
            Object list = node.getClass().getMethod("getChildren").invoke(node);
            return list instanceof List ? (List<?>) list : new ArrayList<Object>();
        }

        private JSONObject semantics(Object node, int dx, int dy, boolean shown) throws Exception {
            count++;
            Class<?> type = node.getClass();
            Object bounds = type.getMethod("getBoundsInWindow").invoke(node);
            Class<?> rect = bounds.getClass();
            int left = Math.round((Float) rect.getMethod("getLeft").invoke(bounds)) + dx;
            int top = Math.round((Float) rect.getMethod("getTop").invoke(bounds)) + dy;
            int right = Math.round((Float) rect.getMethod("getRight").invoke(bounds)) + dx;
            int bottom = Math.round((Float) rect.getMethod("getBottom").invoke(bounds)) + dy;
            int id = (Integer) type.getMethod("getId").invoke(node);

            JSONObject json = new JSONObject();
            json.put("h", 0x40000000 | id);
            json.put("compose", true);
            json.put("l", left);
            json.put("t", top);
            json.put("r", right);
            json.put("b", bottom);
            json.put("v", View.VISIBLE);
            json.put("a", 1);
            json.put("s", shown);
            JSONArray attrs = new JSONArray();
            String label = null;
            String role = null;
            String tag = null;
            String text = null;
            Object config = type.getMethod("getConfig").invoke(node);
            if (config instanceof Iterable) {
                Iterator<?> it = ((Iterable<?>) config).iterator();
                while (it.hasNext()) {
                    Object entry = it.next();
                    if (!(entry instanceof Map.Entry)) continue;
                    Object key = ((Map.Entry<?, ?>) entry).getKey();
                    Object value = ((Map.Entry<?, ?>) entry).getValue();
                    String name;
                    try {
                        name = (String) key.getClass().getMethod("getName").invoke(key);
                    } catch (Throwable t) {
                        name = String.valueOf(key);
                    }
                    String shownValue = semanticsValue(value);
                    if (name.equals("Role")) role = shownValue;
                    else if (name.equals("TestTag")) tag = shownValue;
                    else if (name.equals("Text") || name.equals("EditableText")) text = shownValue;
                    else if (name.equals("ContentDescription") && label == null) label = shownValue;
                    if (shownValue.length() > 0 && !shownValue.startsWith("androidx.compose.ui.semantics.AccessibilityAction")) {
                        attr(attrs, "Semantics", name, ellipsize(shownValue, 200), null);
                    }
                }
            }
            String kind = role != null ? role : text != null ? "Text" : "Node";
            json.put("c", "Compose · " + kind);
            if (tag != null) json.put("id", tag);
            if (text != null) json.put("text", ellipsize(text, 60));
            else if (label != null) json.put("text", ellipsize(label, 60));
            JSONArray head = new JSONArray();
            attr(head, "Compose", "semantics id", id, null);
            attr(head, "Compose", "size", dp(right - left) + " × " + dp(bottom - top)
                    + "  (" + (right - left) + " × " + (bottom - top) + " px)", null);
            attr(head, "Compose", "position on screen", left + ", " + top + " px", null);
            for (int i = 0; i < attrs.length(); i++) head.put(attrs.get(i));
            json.put("attrs", head);
            JSONArray children = new JSONArray();
            for (Object child : semanticsChildren(node)) {
                if (count >= MAX_NODES) break;
                children.put(semantics(child, dx, dy, shown));
            }
            if (children.length() > 0) json.put("ch", children);
            return json;
        }

        private String semanticsValue(Object value) {
            if (value == null) return "";
            if (value instanceof List) {
                StringBuilder sb = new StringBuilder();
                for (Object item : (List<?>) value) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(semanticsValue(item));
                }
                return sb.toString();
            }
            if (value instanceof CharSequence) return value.toString();
            String text = String.valueOf(value);
            return text.equals("kotlin.Unit") ? "true" : text;
        }
    }

    private static String ellipsize(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    // ------------------------------------------------------------------ the inspector inside the app

    /** Tag of the inspector's own views: never inspected, never captured. */
    static final String OVERLAY_TAG = "sketchware.inspector.overlay";
    /** Set when the app is built (Layout Inspector ▸ "Inspector bubble in the app"); Sketchware can change it live. */
    private static boolean overlayEnabled = <?in_app_overlay?>;
    /** The bubble was long-pressed: hidden until the app starts again. */
    private static boolean overlayHidden;
    private static float bubbleX = -1;
    private static float bubbleY = -1;

    static boolean isOverlay(View view) {
        return OVERLAY_TAG.equals(view.getTag());
    }

    private static String tr(String en, String ar) {
        return "ar".equals(Locale.getDefault().getLanguage()) ? ar : en;
    }

    /** Adds the bubble to the Activity on screen (or removes it). */
    static void updateOverlay(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) return;
        View existing = decor.findViewWithTag(OVERLAY_TAG);
        if (!overlayEnabled || overlayHidden) {
            if (existing != null && existing.getParent() instanceof ViewGroup) {
                ((ViewGroup) existing.getParent()).removeView(existing);
            }
            return;
        }
        if (existing == null) {
            ((ViewGroup) decor).addView(new Overlay(activity), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            existing.bringToFront();
        }
    }

    /** Hides the inspector while Sketchware takes a picture of the screen. */
    static void hideOverlays(List<View> roots, boolean hide) {
        for (View root : roots) {
            View overlay = root.findViewWithTag(OVERLAY_TAG);
            if (overlay != null) overlay.setVisibility(hide ? View.INVISIBLE : View.VISIBLE);
        }
    }

    private static final class Row {
        String name;
        String value;
        String property;
        int depth;
        boolean header;
        boolean dim;
        boolean current;
        /** Code tab: white text, and what a tap does */
        boolean bright;
        Runnable click;
        WeakReference<View> view;
    }

    /**
     * A bubble over the app. Tap it, then tap any view: it is outlined with its padding (green) and margins (orange),
     * and a panel shows its attributes (tap a blue one to change it while the app runs) or the view tree.
     * Long-press a second view to measure the distance to it.
     */
    private static final class Overlay extends FrameLayout {
        private static final int BLUE = 0xFF4C8DF6;
        private static final int ORANGE = 0x66F6B26B;
        private static final int GREEN = 0x6693C47D;
        private static final int PURPLE = 0xFFC158DC;
        private static final int PANEL = 0xF2202124;

        private final Activity activity;
        private final float dp;
        private final Layer layer;
        private final TextView bubble;
        private final LinearLayout panel;
        private final TextView title;
        private final TextView subtitle;
        private final TextView propsTab;
        private final TextView treeTab;
        private final TextView codeTab;
        private final TextView boundsButton;
        private final ListView list;
        private final RowAdapter adapter = new RowAdapter();
        private final int[] location = new int[2];
        private boolean inspecting;
        private boolean showBounds;
        private boolean panelTop;
        private boolean treeMode;
        private boolean codeMode;
        private WeakReference<View> selected = new WeakReference<View>(null);
        private WeakReference<View> measured = new WeakReference<View>(null);

        private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (!inspecting) return;
                layer.invalidate();
                updateTitle();
            }
        };
        private final ViewTreeObserver.OnScrollChangedListener scrollListener = new ViewTreeObserver.OnScrollChangedListener() {
            @Override
            public void onScrollChanged() {
                if (inspecting) layer.invalidate();
            }
        };

        Overlay(Activity activity) {
            super(activity);
            this.activity = activity;
            setTag(OVERLAY_TAG);
            setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            dp = getResources().getDisplayMetrics().density;
            setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets insets) {
                    setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                    return insets;
                }
            });

            layer = new Layer(activity);
            layer.setTag(OVERLAY_TAG);
            addView(layer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // ---- panel
            panel = new LinearLayout(activity);
            panel.setTag(OVERLAY_TAG);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setClickable(true);
            GradientDrawable panelBackground = new GradientDrawable();
            panelBackground.setColor(PANEL);
            panelBackground.setCornerRadius(14 * dp);
            panel.setBackground(panelBackground);
            panel.setElevation(12 * dp);
            int pad = (int) (10 * dp);
            panel.setPadding(pad, (int) (8 * dp), pad, (int) (6 * dp));
            panel.setVisibility(GONE);

            title = text(15, Color.WHITE);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            panel.addView(title);
            subtitle = text(12, 0xFFBDC1C6);
            subtitle.setMaxLines(2);
            panel.addView(subtitle);

            LinearLayout buttons = new LinearLayout(activity);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            propsTab = button(tr("Attributes", "الخصائص"));
            treeTab = button(tr("Tree", "الشجرة"));
            codeTab = button(tr("Code", "الكود"));
            TextView parent = button(tr("Parent ↑", "الأب ↑"));
            boundsButton = button(tr("Bounds", "الحدود"));
            TextView move = button("⇅");
            TextView close = button("✕");
            buttons.addView(propsTab);
            buttons.addView(treeTab);
            buttons.addView(codeTab);
            buttons.addView(parent);
            buttons.addView(boundsButton);
            View space = new View(activity);
            buttons.addView(space, new LinearLayout.LayoutParams(0, 1, 1));
            buttons.addView(move);
            buttons.addView(close);
            HorizontalScrollView buttonScroll = new HorizontalScrollView(activity);
            buttonScroll.setHorizontalScrollBarEnabled(false);
            buttonScroll.setFillViewport(true);
            buttonScroll.addView(buttons, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams buttonsParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            buttonsParams.topMargin = (int) (4 * dp);
            panel.addView(buttonScroll, buttonsParams);

            list = new ListView(activity);
            list.setTag(OVERLAY_TAG);
            list.setDivider(null);
            list.setCacheColorHint(Color.TRANSPARENT);
            list.setSelector(new ColorDrawable(0x22FFFFFF));
            list.setAdapter(adapter);
            panel.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (220 * dp)));

            propsTab.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    treeMode = false;
                    codeMode = false;
                    refreshPanel(false);
                }
            });
            treeTab.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    treeMode = true;
                    codeMode = false;
                    refreshPanel(true);
                }
            });
            codeTab.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    codeMode = true;
                    treeMode = false;
                    refreshPanel(false);
                }
            });
            parent.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    View view = selected.get();
                    if (view != null && view.getParent() instanceof View) select((View) view.getParent());
                }
            });
            boundsButton.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    showBounds = !showBounds;
                    updateButtons();
                    layer.invalidate();
                }
            });
            move.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    panelTop = !panelTop;
                    placePanel();
                }
            });
            close.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    setInspecting(false);
                }
            });
            list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
                @Override
                public void onItemClick(android.widget.AdapterView<?> parent, View row, int position, long id) {
                    Row item = adapter.getItem(position);
                    if (item.click != null) {
                        item.click.run();
                    } else if (item.view != null && item.view.get() != null) {
                        select(item.view.get());
                    } else if (item.property != null) {
                        editValue(item);
                    }
                }
            });
            list.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
                @Override
                public boolean onItemLongClick(android.widget.AdapterView<?> parent, View row, int position, long id) {
                    Row item = adapter.getItem(position);
                    String text = item.value != null ? item.value : item.name;
                    android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                            getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                    if (clipboard != null && text != null) {
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("value", text));
                        toast(tr("Copied", "اتنسخ"));
                    }
                    return true;
                }
            });
            LayoutParams panelParams = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM);
            int margin = (int) (8 * dp);
            panelParams.setMargins(margin, margin, margin, margin);
            addView(panel, panelParams);

            // ---- bubble
            bubble = new TextView(activity);
            bubble.setTag(OVERLAY_TAG);
            bubble.setGravity(Gravity.CENTER);
            bubble.setTextColor(Color.WHITE);
            bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            bubble.setElevation(8 * dp);
            bubble.setContentDescription(tr("Layout Inspector", "فاحص الواجهة"));
            int size = (int) (46 * dp);
            addView(bubble, new LayoutParams(size, size, Gravity.TOP | Gravity.LEFT));
            bubble.setOnTouchListener(new BubbleTouch());
            updateBubble();
            updateButtons();
        }

        private TextView text(int sp, int color) {
            TextView view = new TextView(getContext());
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            view.setTextColor(color);
            return view;
        }

        private TextView button(String label) {
            TextView view = text(13, Color.WHITE);
            view.setText(label);
            view.setSingleLine(true);
            view.setGravity(Gravity.CENTER);
            view.setMinHeight((int) (34 * dp));
            view.setPadding((int) (10 * dp), 0, (int) (10 * dp), 0);
            view.setClickable(true);
            return view;
        }

        private void toast(String text) {
            android.widget.Toast.makeText(getContext(), text, android.widget.Toast.LENGTH_SHORT).show();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
            getViewTreeObserver().addOnScrollChangedListener(scrollListener);
        }

        @Override
        protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnGlobalLayoutListener(layoutListener);
            getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (Build.VERSION.SDK_INT >= 23) {
                // the content may have used the insets up already: read the window's own
                android.view.WindowInsets insets = getRootWindowInsets();
                if (insets != null && (insets.getSystemWindowInsetTop() != getPaddingTop()
                        || insets.getSystemWindowInsetBottom() != getPaddingBottom()
                        || insets.getSystemWindowInsetLeft() != getPaddingLeft()
                        || insets.getSystemWindowInsetRight() != getPaddingRight())) {
                    final android.view.WindowInsets update = insets;
                    post(new Runnable() {
                        @Override
                        public void run() {
                            setPadding(update.getSystemWindowInsetLeft(), update.getSystemWindowInsetTop(),
                                    update.getSystemWindowInsetRight(), update.getSystemWindowInsetBottom());
                        }
                    });
                }
            }
            int width = right - left - getPaddingLeft() - getPaddingRight();
            int height = bottom - top - getPaddingTop() - getPaddingBottom();
            if (width <= 0 || height <= 0) return;
            if (bubbleX < 0) {
                bubbleX = width - bubble.getWidth() - 6 * dp;
                bubbleY = height * 0.62f;
            }
            bubble.setTranslationX(clamp(bubbleX, 0, width - bubble.getWidth()));
            bubble.setTranslationY(clamp(bubbleY, 0, height - bubble.getHeight()));
            int listHeight = (int) (height * 0.34f);
            ViewGroup.LayoutParams lp = list.getLayoutParams();
            if (Math.abs(lp.height - listHeight) > dp) {
                lp.height = listHeight;
                final ViewGroup.LayoutParams update = lp;
                post(new Runnable() {
                    @Override
                    public void run() {
                        list.setLayoutParams(update);
                    }
                });
            }
        }

        private static float clamp(float value, float min, float max) {
            return Math.max(min, Math.min(value, Math.max(min, max)));
        }

        private void updateBubble() {
            GradientDrawable background = new GradientDrawable();
            background.setShape(GradientDrawable.OVAL);
            background.setColor(inspecting ? 0xEEE8710A : 0xDD1A73E8);
            background.setStroke((int) (2 * dp), 0x99FFFFFF);
            bubble.setBackground(background);
            bubble.setText(inspecting ? "✕" : "⌖");
        }

        private void updateButtons() {
            propsTab.setTextColor(treeMode || codeMode ? 0xFFBDC1C6 : 0xFF8AB4F8);
            treeTab.setTextColor(treeMode ? 0xFF8AB4F8 : 0xFFBDC1C6);
            codeTab.setTextColor(codeMode ? 0xFF8AB4F8 : 0xFFBDC1C6);
            boundsButton.setTextColor(showBounds ? 0xFF8AB4F8 : 0xFFBDC1C6);
        }

        void setInspecting(boolean on) {
            inspecting = on;
            if (!on) {
                selected = new WeakReference<View>(null);
                measured = new WeakReference<View>(null);
            }
            panel.setVisibility(on ? VISIBLE : GONE);
            updateBubble();
            refreshPanel(true);
            layer.invalidate();
            if (on) toast(tr("Tap a view. Long-press another view to measure the distance.",
                    "اضغط على أي View. ضغطة طويلة على View تاني لقياس المسافة."));
        }

        private void placePanel() {
            LayoutParams lp = (LayoutParams) panel.getLayoutParams();
            lp.gravity = panelTop ? Gravity.TOP : Gravity.BOTTOM;
            panel.setLayoutParams(lp);
        }

        // ---------------------------------------------------------- picking

        private View content() {
            return activity.getWindow().getDecorView();
        }

        private View hit(View view, int x, int y) {
            if (view.getVisibility() != VISIBLE || isOverlay(view)) return null;
            view.getLocationOnScreen(location);
            if (x < location[0] || y < location[1] || x >= location[0] + view.getWidth()
                    || y >= location[1] + view.getHeight()) return null;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = group.getChildCount() - 1; i >= 0; i--) {
                    View found = hit(group.getChildAt(i), x, y);
                    if (found != null) return found;
                }
            }
            return view;
        }

        void pick(float rawX, float rawY, boolean measure) {
            View found = hit(content(), Math.round(rawX), Math.round(rawY));
            if (found == null) return;
            if (measure && selected.get() != null && found != selected.get()) {
                measured = new WeakReference<View>(found);
                updateTitle();
                layer.invalidate();
            } else {
                select(found);
            }
        }

        void select(View view) {
            selected = new WeakReference<View>(view);
            measured = new WeakReference<View>(null);
            // keep the panel away from the view
            view.getLocationOnScreen(location);
            getLocationOnScreen(tmp);
            float middle = location[1] - tmp[1] + view.getHeight() / 2f;
            boolean top = middle > getHeight() * 0.55f;
            if (view.getHeight() < getHeight() * 0.6f && top != panelTop) {
                panelTop = top;
                placePanel();
            }
            refreshPanel(true);
            layer.invalidate();
        }

        private final int[] tmp = new int[2];

        private String dpText(float px) {
            float value = px / dp;
            if (Math.abs(value - Math.round(value)) < 0.05f) return Math.round(value) + "dp";
            return String.format(Locale.US, "%.1fdp", value);
        }

        private String idOf(View view) {
            int id = view.getId();
            if (id == View.NO_ID || (id >>> 24) == 0) return null;
            try {
                return getResources().getResourceEntryName(id);
            } catch (Throwable t) {
                return null;
            }
        }

        private String label(View view) {
            String id = idOf(view);
            return view.getClass().getSimpleName() + (id == null ? "" : "  #" + id);
        }

        private void updateTitle() {
            View view = selected.get();
            if (view == null) {
                title.setText(tr("Layout Inspector", "فاحص الواجهة"));
                subtitle.setText(tr("Tap any view on the screen. Long-press a second one to measure the distance.",
                        "اضغط على أي View في الشاشة. ضغطة طويلة على View تاني لقياس المسافة."));
                return;
            }
            title.setText(label(view));
            StringBuilder info = new StringBuilder();
            info.append(dpText(view.getWidth())).append(" × ").append(dpText(view.getHeight()));
            if (view.getParent() instanceof View) {
                info.append("  ·  ").append(tr("in ", "جوه ")).append(label((View) view.getParent()));
            }
            View other = measured.get();
            if (other != null) {
                RectF a = rect(view);
                RectF b = rect(other);
                info.append("\n").append(tr("to ", "لـ ")).append(label(other)).append(":  ↔ ")
                        .append(dpText(gap(a.left, a.right, b.left, b.right))).append("  ↕ ")
                        .append(dpText(gap(a.top, a.bottom, b.top, b.bottom)));
            }
            subtitle.setText(info);
        }

        /** The empty space between two ranges (0 when they overlap). */
        private float gap(float start1, float end1, float start2, float end2) {
            if (start2 >= end1) return start2 - end1;
            if (start1 >= end2) return start1 - end2;
            return 0;
        }

        // ---------------------------------------------------------- the panel

        void refreshPanel(boolean scrollToCurrent) {
            updateButtons();
            updateTitle();
            List<Row> rows = new ArrayList<Row>();
            View view = selected.get();
            int current = -1;
            if (codeMode) {
                codeRows(view, rows);
            } else if (treeMode) {
                current = tree(content(), 0, rows, view);
            } else if (view != null) {
                try {
                    Capture capture = new Capture(activity);
                    view.getLocationOnScreen(capture.location);
                    JSONArray attrs = capture.attributes(view, capture.idName(view.getId()));
                    String group = null;
                    for (int i = 0; i < attrs.length(); i++) {
                        JSONArray a = attrs.getJSONArray(i);
                        if (!a.getString(0).equals(group)) {
                            group = a.getString(0);
                            Row header = new Row();
                            header.name = group;
                            header.header = true;
                            rows.add(header);
                        }
                        Row row = new Row();
                        row.name = a.getString(1);
                        row.value = a.getString(2);
                        String editable = a.optString(3);
                        row.property = editable.isEmpty() ? null : editable;
                        rows.add(row);
                    }
                    ViewGroup.LayoutParams lp = view.getLayoutParams();
                    if (lp != null) {
                        Row header = new Row();
                        header.name = "Layout";
                        header.header = true;
                        rows.add(header);
                        rows.add(attrRow("layout_width", capture.size(lp.width), "width"));
                        rows.add(attrRow("layout_height", capture.size(lp.height), "height"));
                        if (lp instanceof ViewGroup.MarginLayoutParams) {
                            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
                            rows.add(attrRow("margin", dpText(m.leftMargin) + ", " + dpText(m.topMargin) + ", "
                                    + dpText(m.rightMargin) + ", " + dpText(m.bottomMargin), "margin"));
                        }
                        if (lp instanceof LinearLayout.LayoutParams) {
                            rows.add(attrRow("layout_weight", String.valueOf(((LinearLayout.LayoutParams) lp).weight), "weight"));
                        }
                    }
                } catch (Throwable t) {
                    Row row = new Row();
                    row.name = String.valueOf(t);
                    rows.add(row);
                }
            }
            adapter.set(rows);
            if (scrollToCurrent && current >= 0) list.setSelection(Math.max(0, current - 3));
        }

        // ---------------------------------------------------------- the Code tab

        private Row header(String name) {
            Row row = new Row();
            row.name = name;
            row.header = true;
            return row;
        }

        private Row info(String name) {
            Row row = new Row();
            row.name = name;
            return row;
        }

        private Row blockRow(final String scId, final String file, final String target, final String event,
                             final String blockId, final String text, String value) {
            Row row = new Row();
            row.name = text;
            row.value = value;
            row.bright = true;
            row.click = new Runnable() {
                @Override
                public void run() {
                    openBlock(scId, file, target, event, blockId, text);
                }
            };
            return row;
        }

        private void openBlock(String scId, String file, String target, String event, String blockId, String text) {
            Intent open = new Intent(ACTION_OPEN_BLOCK);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            open.putExtra("sc_id", scId);
            open.putExtra("java", file);
            open.putExtra("target", target);
            open.putExtra("event", event);
            open.putExtra("block", blockId);
            open.putExtra("block_text", text);
            open.putExtra("error", tr("Code Inspector", "فاحص الكود"));
            try {
                getContext().startActivity(open);
            } catch (Throwable t) {
                toast(tr("Sketchware isn't installed on this device", "Sketchware مش متثبت على الجهاز ده"));
            }
        }

        private String eventLabel(String target, String event) {
            if ("moreBlock".equals(event)) return "More Block " + target;
            if ("initializeLogic".equals(event)) return "onCreate";
            return target.equals(event) ? event : target + " · " + event;
        }

        private boolean mentions(String text, String word) {
            int at = text.indexOf(word);
            while (at >= 0) {
                boolean before = at == 0 || !Character.isJavaIdentifierPart(text.charAt(at - 1));
                int end = at + word.length();
                boolean after = end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
                if (before && after) return true;
                at = text.indexOf(word, at + 1);
            }
            return false;
        }

        /** The selected view's events with their blocks, the other blocks using it, and the blocks that ran last. */
        private void codeRows(View view, List<Row> rows) {
            JSONObject map = blockMap(getContext());
            JSONObject files = map == null ? null : map.optJSONObject("files");
            if (files == null) {
                rows.add(info(tr("This build has no block map: Run the project from Sketchware (Java, debug build).",
                        "البيلد ده ملوش خريطة بلوكات: اعمل Run للمشروع من Sketchware (Java، بيلد debug).")));
                return;
            }
            String scId = map.optString("sc_id");
            // recorder: how often each block ran (since "Clear") and the last ones
            JSONArray traceIds = map.optJSONArray("trace");
            JSONArray entries = null;
            boolean traceOk = false;
            try {
                JSONObject trace = new JSONObject(readTrace(Math.max(0, traceBase)));
                traceOk = !trace.optBoolean("missing") && traceIds != null
                        && trace.optLong("token") == map.optLong("trace_token", -1);
                entries = trace.optJSONArray("entries");
            } catch (Throwable ignored) {
            }
            java.util.HashMap<String, Integer> counts = new java.util.HashMap<String, Integer>();
            if (traceOk && entries != null) {
                for (int i = 0; i < entries.length(); i++) {
                    JSONArray e = entries.optJSONArray(i);
                    JSONArray t = e == null ? null : traceIds.optJSONArray(e.optInt(1));
                    if (t == null) continue;
                    String key = t.optString(0) + "|" + t.optString(1) + "|" + t.optString(2) + "|" + t.optString(3);
                    Integer old = counts.get(key);
                    counts.put(key, old == null ? 1 : old + 1);
                }
            }
            String screen = activity.getClass().getSimpleName() + ".java";
            List<String> names = new ArrayList<String>();
            if (files.has(screen)) names.add(screen);
            Iterator<String> keys = files.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                if (!name.equals(screen)) names.add(name);
            }
            String id = view == null ? null : idOf(view);
            if (view != null && id == null) {
                rows.add(info(tr("This view has no id, so no blocks use it.", "الـ View ده ملوش id، فمفيش بلوكات بتستخدمه.")));
            }
            if (id != null) {
                rows.add(header(tr("Blocks of #", "بلوكات #") + id));
                int found = 0;
                List<Row> usages = new ArrayList<Row>();
                for (String name : names) {
                    JSONObject file = files.optJSONObject(name);
                    JSONArray events = file == null ? null : file.optJSONArray("events");
                    JSONArray blocks = file == null ? null : file.optJSONArray("blocks");
                    if (events == null || blocks == null) continue;
                    for (int e = 0; e < events.length(); e++) {
                        JSONArray ev = events.optJSONArray(e);
                        if (ev == null) continue;
                        String target = ev.optString(2);
                        String event = ev.optString(3);
                        boolean own = target.equals(id) || target.equals("_drawer_" + id);
                        boolean headerAdded = false;
                        for (int b = 0; b < blocks.length(); b++) {
                            JSONArray block = blocks.optJSONArray(b);
                            if (block == null || block.optInt(1) != e) continue;
                            String blockId = block.optString(2);
                            String text = block.optString(3);
                            Integer ran = counts.get(name + "|" + target + "|" + event + "|" + blockId);
                            String value = ran == null ? null : "✓ ×" + ran;
                            if (own) {
                                if (!headerAdded) {
                                    Row h = info("▸ " + event + (name.equals(screen) ? "" : "  (" + name.replace(".java", "") + ")"));
                                    h.bright = true;
                                    rows.add(h);
                                    headerAdded = true;
                                }
                                Row row = blockRow(scId, name, target, event, blockId, "    " + text, value);
                                rows.add(row);
                                found++;
                            } else if (mentions(text, id)) {
                                usages.add(blockRow(scId, name, target, event, blockId, text,
                                        eventLabel(target, event) + (value == null ? "" : "  " + value)));
                            }
                        }
                    }
                }
                if (found == 0) rows.add(info(tr("No event of this view has blocks.", "مفيش حدث للـ View ده فيه بلوكات.")));
                if (!usages.isEmpty()) {
                    rows.add(header(tr("Other blocks using #", "بلوكات تانية بتستخدم #") + id + "  (" + usages.size() + ")"));
                    rows.addAll(usages);
                }
            }
            rows.add(header(tr("Last blocks that ran", "آخر بلوكات اتنفذت")));
            if (traceIds == null) {
                rows.add(info(tr("The trace is off for this build (Layout Inspector ▸ Code ▸ Live trace).",
                        "التتبع مقفول في البيلد ده (فاحص الواجهة ▸ الكود ▸ التتبع المباشر).")));
                return;
            }
            if (!traceOk) {
                rows.add(info(tr("The app changed since it was built (Apply Changes): Run it again to trace.",
                        "التطبيق اتغير من ساعة ما اتبنى (Apply Changes): اعمل Run تاني عشان التتبع.")));
                return;
            }
            Row clear = info(tr("⟲ Clear", "⟲ مسح"));
            clear.bright = true;
            clear.click = new Runnable() {
                @Override
                public void run() {
                    try {
                        traceBase = new JSONObject(readTrace(-1)).optLong("count");
                    } catch (Throwable ignored) {
                    }
                    refreshPanel(false);
                }
            };
            rows.add(clear);
            int shown = 0;
            java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
            for (int i = entries == null ? -1 : entries.length() - 1; i >= 0 && shown < 60; i--, shown++) {
                JSONArray e = entries.optJSONArray(i);
                JSONArray t = e == null ? null : traceIds.optJSONArray(e.optInt(1));
                if (t == null) continue;
                String target = t.optString(1);
                String event = t.optString(2);
                rows.add(blockRow(scId, t.optString(0), target, event, t.optString(3), t.optString(4),
                        format.format(new java.util.Date(e.optLong(2))) + "  " + eventLabel(target, event)));
            }
            if (shown == 0) rows.add(info(tr("Nothing ran yet: use the app, then look here again.",
                    "لسه مفيش حاجة اتنفذت: استخدم التطبيق وبعدين ارجع هنا.")));
        }

        private Row attrRow(String name, String value, String property) {
            Row row = new Row();
            row.name = name;
            row.value = value;
            row.property = property;
            return row;
        }

        private int tree(View view, int depth, List<Row> rows, View current) {
            if (isOverlay(view) || rows.size() > 3000) return -1;
            int found = -1;
            Row row = new Row();
            row.name = label(view);
            if (view instanceof TextView) {
                CharSequence text = ((TextView) view).getText();
                if (text != null && text.length() > 0) row.value = "\"" + ellipsize(text.toString().replace('\n', ' '), 30) + "\"";
            }
            row.depth = depth;
            row.dim = view.getVisibility() != VISIBLE;
            row.current = view == current;
            row.view = new WeakReference<View>(view);
            if (row.current) found = rows.size();
            rows.add(row);
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    int child = tree(group.getChildAt(i), depth + 1, rows, current);
                    if (child >= 0) found = child;
                }
            }
            return found;
        }

        private void editValue(final Row row) {
            final View view = selected.get();
            if (view == null) return;
            android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(activity);
            builder.setTitle(row.name);
            final String[] choices = row.property.equals("visibility") ? new String[]{"visible", "invisible", "gone"}
                    : row.property.equals("enabled") || row.property.equals("checked") ? new String[]{"true", "false"}
                    : row.property.equals("width") || row.property.equals("height")
                    ? new String[]{"match_parent", "wrap_content", tr("Number (dp)…", "رقم (dp)…")} : null;
            if (choices != null) {
                builder.setItems(choices, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (which == 2 && choices.length == 3 && (row.property.equals("width") || row.property.equals("height"))) {
                            textDialog(row, view, "");
                        } else {
                            apply(view, row.property, choices[which]);
                        }
                    }
                });
                builder.show();
            } else {
                textDialog(row, view, row.value);
            }
        }

        private void textDialog(final Row row, final View view, String value) {
            final EditText input = new EditText(activity);
            String start = value == null ? "" : value;
            if (row.property.equals("backgroundColor") && !start.startsWith("#")) start = "#";
            input.setText(start);
            input.setSelection(input.getText().length());
            input.setSingleLine(!row.property.equals("text"));
            FrameLayout box = new FrameLayout(activity);
            int pad = (int) (20 * dp);
            box.setPadding(pad, (int) (8 * dp), pad, 0);
            box.addView(input);
            String hint = row.property.equals("padding") || row.property.equals("margin")
                    ? tr("8  or  8, 4  or  left, top, right, bottom (dp)", "8 أو 8, 4 أو يسار, فوق, يمين, تحت (dp)")
                    : row.property.endsWith("Color") ? "#RRGGBB / #AARRGGBB" : null;
            new android.app.AlertDialog.Builder(activity)
                    .setTitle(row.name)
                    .setMessage(hint)
                    .setView(box)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            apply(view, row.property, input.getText().toString());
                        }
                    })
                    .show();
        }

        private void apply(View view, String property, String value) {
            String message = edit(java.util.Collections.singletonList(content()), System.identityHashCode(view), property, value);
            if (message != null) toast(message);
            post(new Runnable() {
                @Override
                public void run() {
                    refreshPanel(false);
                    layer.invalidate();
                }
            });
        }

        private final class RowAdapter extends android.widget.BaseAdapter {
            private List<Row> rows = new ArrayList<Row>();

            void set(List<Row> rows) {
                this.rows = rows;
                notifyDataSetChanged();
            }

            @Override
            public int getCount() {
                return rows.size();
            }

            @Override
            public Row getItem(int position) {
                return rows.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = convertView instanceof TextView ? (TextView) convertView : text(13, Color.WHITE);
                view.setTag(OVERLAY_TAG);
                Row row = rows.get(position);
                android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder();
                if (row.header) {
                    text.append(row.name);
                    text.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, text.length(), 0);
                    view.setTextColor(0xFF8AB4F8);
                    view.setPadding((int) (4 * dp), (int) (8 * dp), (int) (4 * dp), (int) (2 * dp));
                    view.setBackground(null);
                } else {
                    view.setTextColor(row.dim ? 0xFF80868B : Color.WHITE);
                    view.setPadding((int) ((4 + row.depth * 10) * dp), (int) (5 * dp), (int) (4 * dp), (int) (5 * dp));
                    text.append(row.name);
                    if (row.view == null && !row.bright) {
                        text.setSpan(new android.text.style.ForegroundColorSpan(0xFFBDC1C6), 0, text.length(), 0);
                    }
                    if (row.value != null) {
                        text.append(row.view == null ? "   " : "  ");
                        int start = text.length();
                        text.append(row.value);
                        int color = row.property != null ? 0xFF8AB4F8 : row.view != null ? 0xFF9AA0A6 : Color.WHITE;
                        text.setSpan(new android.text.style.ForegroundColorSpan(color), start, text.length(), 0);
                    }
                    view.setBackground(row.current ? new ColorDrawable(0x553C78D8) : null);
                }
                view.setText(text);
                return view;
            }
        }

        // ---------------------------------------------------------- the bubble

        private final class BubbleTouch implements View.OnTouchListener {
            private float downX;
            private float downY;
            private float startX;
            private float startY;
            private boolean dragging;
            private boolean longPressed;
            private final Runnable longPress = new Runnable() {
                @Override
                public void run() {
                    longPressed = true;
                    overlayHidden = true;
                    toast(tr("Inspector bubble hidden until the app starts again",
                            "فقاعة الفحص اتخفت لحد ما التطبيق يفتح تاني"));
                    updateOverlay(activity);
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        startX = bubble.getTranslationX();
                        startY = bubble.getTranslationY();
                        dragging = false;
                        longPressed = false;
                        bubble.postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout() + 300);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;
                        if (!dragging && Math.hypot(dx, dy) > android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                            dragging = true;
                            bubble.removeCallbacks(longPress);
                        }
                        if (dragging) {
                            int width = getWidth() - getPaddingLeft() - getPaddingRight();
                            int height = getHeight() - getPaddingTop() - getPaddingBottom();
                            bubbleX = clamp(startX + dx, 0, width - bubble.getWidth());
                            bubbleY = clamp(startY + dy, 0, height - bubble.getHeight());
                            bubble.setTranslationX(bubbleX);
                            bubble.setTranslationY(bubbleY);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        bubble.removeCallbacks(longPress);
                        if (dragging) {
                            // stick to the nearest side
                            int width = getWidth() - getPaddingLeft() - getPaddingRight();
                            bubbleX = bubbleX + bubble.getWidth() / 2f < width / 2f ? 6 * dp : width - bubble.getWidth() - 6 * dp;
                            bubble.animate().translationX(bubbleX).setDuration(150).start();
                        } else if (!longPressed) {
                            setInspecting(!inspecting);
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        bubble.removeCallbacks(longPress);
                        return true;
                }
                return false;
            }
        }

        // ---------------------------------------------------------- drawing over the app

        private RectF rect(View view) {
            view.getLocationOnScreen(location);
            layer.getLocationOnScreen(tmp);
            float left = location[0] - tmp[0];
            float top = location[1] - tmp[1];
            return new RectF(left, top, left + view.getWidth(), top + view.getHeight());
        }

        private final class Layer extends View {
            private final Paint fill = new Paint();
            private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint thin = new Paint();
            private final Paint dashed = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint labelBackground = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final android.view.GestureDetector detector;

            Layer(Context context) {
                super(context);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2 * dp);
                thin.setStyle(Paint.Style.STROKE);
                thin.setStrokeWidth(Math.max(1, dp));
                thin.setColor(0xB3FF4081);
                dashed.setStyle(Paint.Style.STROKE);
                dashed.setStrokeWidth(1.5f * dp);
                dashed.setColor(0xCCBDC1C6);
                dashed.setPathEffect(new android.graphics.DashPathEffect(new float[]{6 * dp, 4 * dp}, 0));
                label.setColor(Color.WHITE);
                label.setTextSize(11 * getResources().getDisplayMetrics().scaledDensity);
                label.setTypeface(Typeface.DEFAULT_BOLD);
                detector = new android.view.GestureDetector(context, new android.view.GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapUp(MotionEvent e) {
                        pick(e.getRawX(), e.getRawY(), false);
                        return true;
                    }

                    @Override
                    public void onLongPress(MotionEvent e) {
                        pick(e.getRawX(), e.getRawY(), true);
                    }
                });
            }

            @Override
            public boolean onTouchEvent(MotionEvent event) {
                if (!inspecting) return false;
                detector.onTouchEvent(event);
                return true;
            }

            @Override
            protected void onDraw(Canvas canvas) {
                if (!inspecting) return;
                canvas.drawColor(0x14000000);
                if (showBounds) bounds(canvas, content(), 0);
                View view = selected.get();
                if (view == null || view.getWindowToken() == null) return;
                if (view.getParent() instanceof View) canvas.drawRect(rect((View) view.getParent()), dashed);
                RectF r = rect(view);
                ViewGroup.LayoutParams lp = view.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
                    fill.setColor(ORANGE);
                    ring(canvas, new RectF(r.left - m.leftMargin, r.top - m.topMargin, r.right + m.rightMargin,
                            r.bottom + m.bottomMargin), r);
                }
                RectF inner = new RectF(r.left + view.getPaddingLeft(), r.top + view.getPaddingTop(),
                        r.right - view.getPaddingRight(), r.bottom - view.getPaddingBottom());
                if (inner.width() > 0 && inner.height() > 0) {
                    fill.setColor(GREEN);
                    ring(canvas, r, inner);
                    fill.setColor(0x338AB4F8);
                    canvas.drawRect(inner, fill);
                }
                stroke.setColor(BLUE);
                canvas.drawRect(r, stroke);
                String size = dpText(view.getWidth()) + " × " + dpText(view.getHeight());
                pill(canvas, size, r.centerX(), r.top >= 22 * dp ? r.top - 12 * dp : r.bottom + 12 * dp, BLUE);

                View other = measured.get();
                if (other != null && other.getWindowToken() != null) {
                    RectF b = rect(other);
                    stroke.setColor(PURPLE);
                    canvas.drawRect(b, stroke);
                    distances(canvas, r, b);
                }
            }

            private void bounds(Canvas canvas, View view, int depth) {
                if (view.getVisibility() != VISIBLE || isOverlay(view) || depth > 60) return;
                canvas.drawRect(rect(view), thin);
                if (view instanceof ViewGroup) {
                    ViewGroup group = (ViewGroup) view;
                    for (int i = 0; i < group.getChildCount(); i++) bounds(canvas, group.getChildAt(i), depth + 1);
                }
            }

            /** Fills outer minus inner. */
            private void ring(Canvas canvas, RectF outer, RectF inner) {
                canvas.drawRect(outer.left, outer.top, outer.right, inner.top, fill);
                canvas.drawRect(outer.left, inner.bottom, outer.right, outer.bottom, fill);
                canvas.drawRect(outer.left, inner.top, inner.left, inner.bottom, fill);
                canvas.drawRect(inner.right, inner.top, outer.right, inner.bottom, fill);
            }

            private void pill(Canvas canvas, String text, float centerX, float centerY, int color) {
                float width = label.measureText(text) + 10 * dp;
                float height = 18 * dp;
                float left = Math.max(2 * dp, Math.min(centerX - width / 2, getWidth() - width - 2 * dp));
                float top = centerY - height / 2;
                labelBackground.setColor(color);
                canvas.drawRoundRect(new RectF(left, top, left + width, top + height), 4 * dp, 4 * dp, labelBackground);
                Paint.FontMetrics metrics = label.getFontMetrics();
                canvas.drawText(text, left + 5 * dp, top + height / 2 - (metrics.ascent + metrics.descent) / 2, label);
            }

            private void hLine(Canvas canvas, float x1, float x2, float y) {
                if (Math.abs(x2 - x1) < 1) return;
                stroke.setColor(PURPLE);
                canvas.drawLine(x1, y, x2, y, stroke);
                canvas.drawLine(x1, y - 4 * dp, x1, y + 4 * dp, stroke);
                canvas.drawLine(x2, y - 4 * dp, x2, y + 4 * dp, stroke);
                pill(canvas, dpText(Math.abs(x2 - x1)), (x1 + x2) / 2, y - 12 * dp, PURPLE);
            }

            private void vLine(Canvas canvas, float x, float y1, float y2) {
                if (Math.abs(y2 - y1) < 1) return;
                stroke.setColor(PURPLE);
                canvas.drawLine(x, y1, x, y2, stroke);
                canvas.drawLine(x - 4 * dp, y1, x + 4 * dp, y1, stroke);
                canvas.drawLine(x - 4 * dp, y2, x + 4 * dp, y2, stroke);
                pill(canvas, dpText(Math.abs(y2 - y1)), x + 26 * dp, (y1 + y2) / 2, PURPLE);
            }

            private void distances(Canvas canvas, RectF a, RectF b) {
                if (b.contains(a) || a.contains(b)) {
                    RectF in = b.contains(a) ? a : b;
                    RectF out = in == a ? b : a;
                    hLine(canvas, out.left, in.left, in.centerY());
                    hLine(canvas, in.right, out.right, in.centerY());
                    vLine(canvas, in.centerX(), out.top, in.top);
                    vLine(canvas, in.centerX(), in.bottom, out.bottom);
                    return;
                }
                float y = Math.max(a.top, b.top) < Math.min(a.bottom, b.bottom)
                        ? (Math.max(a.top, b.top) + Math.min(a.bottom, b.bottom)) / 2 : a.centerY();
                float x = Math.max(a.left, b.left) < Math.min(a.right, b.right)
                        ? (Math.max(a.left, b.left) + Math.min(a.right, b.right)) / 2 : a.centerX();
                if (b.left >= a.right) hLine(canvas, a.right, b.left, y);
                else if (a.left >= b.right) hLine(canvas, b.right, a.left, y);
                if (b.top >= a.bottom) vLine(canvas, x, a.bottom, b.top);
                else if (a.top >= b.bottom) vLine(canvas, x, b.bottom, a.top);
                if (b.left < a.right && a.left < b.right && b.top < a.bottom && a.top < b.bottom) {
                    // overlapping: how far apart the edges are
                    hLine(canvas, Math.min(a.left, b.left), Math.max(a.left, b.left), Math.max(a.top, b.top) + 10 * dp);
                    vLine(canvas, Math.max(a.left, b.left) + 10 * dp, Math.min(a.top, b.top), Math.max(a.top, b.top));
                }
            }
        }
    }

    // ------------------------------------------------------------------ the Activity on screen

    private static class Tracker implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        }

        @Override
        public void onActivityStarted(Activity activity) {
        }

        @Override
        public void onActivityResumed(Activity activity) {
            current = new WeakReference<Activity>(activity);
            try {
                updateOverlay(activity);
            } catch (Throwable t) {
                Log.w(TAG, "Inspector bubble: " + t);
            }
        }

        @Override
        public void onActivityPaused(Activity activity) {
        }

        @Override
        public void onActivityStopped(Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
            if (current != null && current.get() == activity) current = null;
        }
    }

    // ------------------------------------------------------------------ unused ContentProvider API

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
