package pro.sketchware.profiler;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextUtils;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/**
 * The CPU recording as a chart: every method is a bar as wide as its time, the methods it called below it.
 * Tap: select, double-tap: zoom in on a method (again: zoom out), drag: scroll.
 */
public class FlameChartView extends View {

    public interface Listener {
        void onSelected(@Nullable CpuProfile.Node node);
    }

    private final Paint bar = new Paint();
    private final Paint border = new Paint();
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final List<Object[]> drawn = new ArrayList<>();
    private final GestureDetector gestures;
    private final float rowHeight;
    private final int onSurface;
    private final int selectedColor;
    @Nullable
    private CpuProfile.Node root;
    @Nullable
    private CpuProfile.Node focus;
    @Nullable
    private CpuProfile.Node selected;
    @Nullable
    private Listener listener;
    private String appPackage = "";
    private float scrollY;
    private int maxDepth;

    public FlameChartView(Context context) {
        super(context);
        rowHeight = dp(22);
        label.setTextSize(dp(11));
        onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.BLACK);
        selectedColor = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(dp(2));
        border.setColor(selectedColor);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                select(hit(e.getX(), e.getY()));
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                CpuProfile.Node node = hit(e.getX(), e.getY());
                if (node == null) return true;
                zoom(node == focus && node.parent != null ? node.parent : node);
                select(node);
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float dx, float dy) {
                float content = (maxDepth + 2) * rowHeight;
                scrollY = Math.max(0, Math.min(Math.max(0, content - getHeight()), scrollY + dy));
                invalidate();
                return true;
            }
        });
    }

    private float dp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void setProfile(CpuProfile.Node root, String appPackage) {
        this.root = root;
        this.appPackage = appPackage == null ? "" : appPackage;
        focus = root;
        selected = null;
        scrollY = 0;
        maxDepth = depth(root);
        invalidate();
    }

    private static int depth(CpuProfile.Node node) {
        int max = node.depth;
        for (CpuProfile.Node child : node.children) max = Math.max(max, depth(child));
        return max;
    }

    public void zoom(CpuProfile.Node node) {
        focus = node;
        invalidate();
    }

    public void resetZoom() {
        focus = root;
        invalidate();
    }

    public boolean isZoomed() {
        return focus != null && focus != root;
    }

    public void select(@Nullable CpuProfile.Node node) {
        selected = node;
        invalidate();
        if (listener != null) listener.onSelected(node);
    }

    @Nullable
    private CpuProfile.Node hit(float x, float y) {
        for (Object[] item : drawn) {
            if (((RectF) item[1]).contains(x, y)) return (CpuProfile.Node) item[0];
        }
        return null;
    }

    private int colorOf(CpuProfile.Node node) {
        String method = node.method;
        if (node.parent == null) return 0xFF90A4AE;
        if (!appPackage.isEmpty() && method.startsWith(appPackage + ".")) return 0xFFFFB74D;
        if (CpuProfile.isIdle(method)) return 0xFFCFD8DC;
        if (method.startsWith("android.") || method.startsWith("com.android.")) return 0xFF81C784;
        if (method.startsWith("java.") || method.startsWith("javax.") || method.startsWith("sun.")
                || method.startsWith("libcore.") || method.startsWith("dalvik.") || method.startsWith("jdk.")) return 0xFF64B5F6;
        if (method.startsWith("androidx.") || method.startsWith("com.google.")) return 0xFFA5D6A7;
        return 0xFFCE93D8;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        drawn.clear();
        if (root == null || focus == null) return;
        // the methods that led to the zoomed one: full width, above it
        List<CpuProfile.Node> ancestors = new ArrayList<>();
        for (CpuProfile.Node node = focus.parent; node != null; node = node.parent) ancestors.add(0, node);
        float y = -scrollY;
        for (CpuProfile.Node ancestor : ancestors) {
            drawBar(canvas, ancestor, 0, getWidth(), y, true);
            y += rowHeight;
        }
        drawNode(canvas, focus, 0, getWidth(), y);
    }

    private void drawNode(Canvas canvas, CpuProfile.Node node, float x, float width, float y) {
        if (width < 1 || y > getHeight()) return;
        drawBar(canvas, node, x, width, y, false);
        if (node.total <= 0) return;
        float childX = x;
        for (CpuProfile.Node child : node.children) {
            float childWidth = width * child.total / node.total;
            drawNode(canvas, child, childX, childWidth, y + rowHeight);
            childX += childWidth;
        }
    }

    private void drawBar(Canvas canvas, CpuProfile.Node node, float x, float width, float y, boolean dimmed) {
        if (y + rowHeight < 0) {
            // scrolled out above: still hit-testable children below
            return;
        }
        RectF rect = new RectF(x, y, x + width, y + rowHeight - 1);
        bar.setColor(colorOf(node));
        bar.setAlpha(dimmed ? 110 : 255);
        canvas.drawRect(rect.left, rect.top, Math.max(rect.left + 1, rect.right - 1), rect.bottom, bar);
        if (node == selected) canvas.drawRect(rect.left + 1, rect.top + 1, rect.right - 2, rect.bottom - 1, border);
        drawn.add(new Object[]{node, rect});
        if (width > dp(24)) {
            String text = node.parent == null ? node.method : node.shortName();
            CharSequence fitted = TextUtils.ellipsize(text, label, width - dp(6), TextUtils.TruncateAt.END);
            label.setColor(onSurface == Color.WHITE ? Color.BLACK : 0xFF212121);
            canvas.drawText(fitted, 0, fitted.length(), x + dp(3), y + rowHeight / 2 + dp(4), label);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        return gestures.onTouchEvent(event) || super.onTouchEvent(event);
    }
}
