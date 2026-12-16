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
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
 * some attributes of a view while the app runs. Nothing runs until Sketchware asks.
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
                if ("set".equals(intent.getStringExtra("command"))) {
                    message = edit(roots, intent.getIntExtra("view", 0), intent.getStringExtra("property"),
                            intent.getStringExtra("value"));
                    for (View root : roots) relayout(root);
                }
                Capture capture = new Capture(activity);
                json = capture.json(roots).toString().getBytes("UTF-8");
                picture = capture.picture(roots);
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
