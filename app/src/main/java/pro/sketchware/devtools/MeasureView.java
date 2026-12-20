package pro.sketchware.devtools;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import androidx.annotation.Nullable;

import java.util.Locale;

import pro.sketchware.inspector.LayoutInspector;

/**
 * Sketchware Arena — Dev Tools → Measure & colors: the screenshot of any app with
 * <ul>
 * <li>a ruler: tap a view (A), tap another (B): their sizes and the distances between them in dp; drag anywhere for a
 * free ruler;</li>
 * <li>a color picker: touch / drag a magnifier over the picture, the pixel under the cross is picked.</li>
 * </ul>
 * Two fingers zoom and move the picture. Coordinates are screen pixels (the snapshot's), shown in dp.
 */
public class MeasureView extends View {

    public enum Tool {MEASURE, COLOR}

    public interface Listener {
        /** The measure changed (selected views, free ruler): a text for the panel ("" = nothing). */
        void onMeasure(String text);

        /** A color was picked (final = finger lifted). */
        void onColor(int color, int x, int y, boolean last);
    }

    private final float d;
    private final ScaleGestureDetector scaleDetector;
    private final Paint paintA = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillA = new Paint();
    private final Paint paintB = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillB = new Paint();
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hoverPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pixelPaint = new Paint();
    private final Paint gridPaint = new Paint();
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    @Nullable
    private LayoutInspector.Snapshot snapshot;
    @Nullable
    private Listener listener;
    private Tool tool = Tool.MEASURE;

    // view = offset + screen px × scale
    private float scale = 1f, offsetX, offsetY;
    private boolean fitted;

    @Nullable
    private LayoutInspector.Node nodeA, nodeB;
    /** free ruler, screen px; null = none */
    @Nullable
    private float[] ruler;
    /** color picker point, screen px */
    private int pickX = -1, pickY = -1;
    private boolean picking;

    // gesture state
    private float downX, downY;
    private boolean dragging, multiTouch;
    private float lastFocusX, lastFocusY;

    public MeasureView(Context context) {
        super(context);
        d = getResources().getDisplayMetrics().density;
        paintA.setStyle(Paint.Style.STROKE);
        paintA.setStrokeWidth(2 * d);
        paintA.setColor(0xFF2979FF);
        fillA.setColor(0x332979FF);
        paintB.setStyle(Paint.Style.STROKE);
        paintB.setStrokeWidth(2 * d);
        paintB.setColor(0xFFFF4081);
        fillB.setColor(0x33FF4081);
        linePaint.setColor(0xFFFFC400);
        linePaint.setStrokeWidth(1.6f * d);
        labelBg.setColor(0xE6202124);
        labelText.setColor(Color.WHITE);
        labelText.setTextSize(12 * d);
        labelText.setFakeBoldText(true);
        hoverPaint.setStyle(Paint.Style.STROKE);
        hoverPaint.setStrokeWidth(1 * d);
        hoverPaint.setColor(0x88FFFFFF);
        hoverPaint.setPathEffect(new DashPathEffect(new float[]{4 * d, 4 * d}, 0));
        pixelPaint.setFilterBitmap(false);
        gridPaint.setColor(0x40000000);
        gridPaint.setStrokeWidth(1);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(3 * d);
        ringPaint.setColor(Color.WHITE);
        crossPaint.setStyle(Paint.Style.STROKE);
        crossPaint.setStrokeWidth(1.5f * d);
        crossPaint.setColor(Color.WHITE);
        setBackgroundColor(0xFF101010);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                float min = fitScale() * 0.8f, max = fitScale() * 24f;
                float next = Math.max(min, Math.min(max, scale * factor));
                factor = next / scale;
                offsetX = detector.getFocusX() - (detector.getFocusX() - offsetX) * factor;
                offsetY = detector.getFocusY() - (detector.getFocusY() - offsetY) * factor;
                scale = next;
                invalidate();
                return true;
            }
        });
    }

    public void setSnapshot(@Nullable LayoutInspector.Snapshot snapshot) {
        this.snapshot = snapshot;
        nodeA = nodeB = null;
        ruler = null;
        pickX = pickY = -1;
        fitted = false;
        requestLayout();
        invalidate();
        report();
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void setTool(Tool tool) {
        this.tool = tool;
        picking = false;
        invalidate();
    }

    public void clearMeasure() {
        nodeA = nodeB = null;
        ruler = null;
        invalidate();
        report();
    }

    /** Selects a node as A (from the Inspector, or "parent"). */
    public void selectParentOfLast() {
        LayoutInspector.Node last = nodeB != null ? nodeB : nodeA;
        if (last == null || last.parent == null) return;
        if (nodeB != null) nodeB = last.parent;
        else nodeA = last.parent;
        invalidate();
        report();
    }

    public void resetZoom() {
        fitted = false;
        invalidate();
    }

    private int screenW() {
        return snapshot == null ? 1 : Math.max(1, snapshot.width);
    }

    private int screenH() {
        return snapshot == null ? 1 : Math.max(1, snapshot.height);
    }

    private float fitScale() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return 1f;
        return Math.min(w / (float) screenW(), h / (float) screenH());
    }

    private void fit() {
        scale = fitScale();
        offsetX = (getWidth() - screenW() * scale) / 2f;
        offsetY = (getHeight() - screenH() * scale) / 2f;
        fitted = true;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fitted = false;
    }

    private float vx(float x) {
        return offsetX + x * scale;
    }

    private float vy(float y) {
        return offsetY + y * scale;
    }

    private float sx(float viewX) {
        return (viewX - offsetX) / scale;
    }

    private float sy(float viewY) {
        return (viewY - offsetY) / scale;
    }

    private float density() {
        return snapshot == null || snapshot.density <= 0 ? d : snapshot.density;
    }

    private String dp(float px) {
        float v = px / density();
        return (Math.abs(v - Math.round(v)) < 0.05f ? String.valueOf(Math.round(v)) : String.format(Locale.ROOT, "%.1f", v)) + "dp";
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (snapshot == null) return;
        if (!fitted) fit();
        Bitmap picture = snapshot.picture;
        RectF screenRect = new RectF(vx(0), vy(0), vx(screenW()), vy(screenH()));
        if (picture != null) {
            pixelPaint.setFilterBitmap(scale < fitScale() * 3); // sharp pixels when zoomed in
            canvas.drawBitmap(picture, null, screenRect, pixelPaint);
        } else {
            Paint empty = new Paint();
            empty.setColor(0xFF2A2A2A);
            canvas.drawRect(screenRect, empty);
        }
        if (tool == Tool.MEASURE) drawMeasure(canvas);
        else drawPicker(canvas, picture);
    }

    private RectF rect(LayoutInspector.Node n) {
        return new RectF(vx(n.left), vy(n.top), vx(n.right), vy(n.bottom));
    }

    private void drawMeasure(Canvas canvas) {
        if (nodeA != null) {
            RectF a = rect(nodeA);
            canvas.drawRect(a, fillA);
            canvas.drawRect(a, paintA);
        }
        if (nodeB != null) {
            RectF b = rect(nodeB);
            canvas.drawRect(b, fillB);
            canvas.drawRect(b, paintB);
        }
        if (nodeA != null && nodeB != null) drawDistances(canvas, nodeA, nodeB);
        if (nodeA != null) {
            RectF a = rect(nodeA);
            label(canvas, dp(nodeA.width()) + " × " + dp(nodeA.height()), a.centerX(), a.top - 12 * d, 0xE62979FF);
        }
        if (nodeB != null) {
            RectF b = rect(nodeB);
            label(canvas, dp(nodeB.width()) + " × " + dp(nodeB.height()), b.centerX(), b.bottom + 14 * d, 0xE6FF4081);
        }
        float[] r = ruler;
        if (r != null) {
            float x1 = vx(r[0]), y1 = vy(r[1]), x2 = vx(r[2]), y2 = vy(r[3]);
            canvas.drawLine(x1, y1, x2, y2, linePaint);
            canvas.drawCircle(x1, y1, 4 * d, linePaint);
            canvas.drawCircle(x2, y2, 4 * d, linePaint);
            float len = (float) Math.hypot(r[2] - r[0], r[3] - r[1]);
            label(canvas, dp(len) + "  (Δx " + dp(Math.abs(r[2] - r[0])) + ", Δy " + dp(Math.abs(r[3] - r[1])) + ")",
                    (x1 + x2) / 2, (y1 + y2) / 2 - 14 * d, 0xE6202124);
        }
    }

    /** Gaps between two views, or the insets of one inside the other. */
    private void drawDistances(Canvas canvas, LayoutInspector.Node a, LayoutInspector.Node b) {
        boolean bInA = b.left >= a.left && b.right <= a.right && b.top >= a.top && b.bottom <= a.bottom;
        boolean aInB = a.left >= b.left && a.right <= b.right && a.top >= b.top && a.bottom <= b.bottom;
        if (bInA || aInB) {
            LayoutInspector.Node outer = bInA ? a : b, inner = bInA ? b : a;
            float cy = (inner.top + inner.bottom) / 2f, cx = (inner.left + inner.right) / 2f;
            hLine(canvas, outer.left, inner.left, cy);
            hLine(canvas, inner.right, outer.right, cy);
            vLine(canvas, outer.top, inner.top, cx);
            vLine(canvas, inner.bottom, outer.bottom, cx);
            return;
        }
        // horizontal gap
        if (b.left >= a.right || a.left >= b.right) {
            LayoutInspector.Node l = b.left >= a.right ? a : b, r = l == a ? b : a;
            int top = Math.max(a.top, b.top), bottom = Math.min(a.bottom, b.bottom);
            float y = top < bottom ? (top + bottom) / 2f : (l.top + l.bottom) / 2f;
            hLine(canvas, l.right, r.left, y);
            if (top >= bottom) guideV(canvas, r.left, y, r);
        }
        // vertical gap
        if (b.top >= a.bottom || a.top >= b.bottom) {
            LayoutInspector.Node t = b.top >= a.bottom ? a : b, bt = t == a ? b : a;
            int left = Math.max(a.left, b.left), right = Math.min(a.right, b.right);
            float x = left < right ? (left + right) / 2f : (t.left + t.right) / 2f;
            vLine(canvas, t.bottom, bt.top, x);
            if (left >= right) guideH(canvas, bt.top, x, bt);
        }
        // overlapping (not inside): edge differences
        if (!(b.left >= a.right || a.left >= b.right) && !(b.top >= a.bottom || a.top >= b.bottom)) {
            if (a.left != b.left) hLine(canvas, Math.min(a.left, b.left), Math.max(a.left, b.left), Math.max(a.top, b.top) + 6 * density());
            if (a.top != b.top) vLine(canvas, Math.min(a.top, b.top), Math.max(a.top, b.top), Math.max(a.left, b.left) + 6 * density());
        }
    }

    /** A dashed guide from the gap line to the view it doesn't reach (not aligned). */
    private void guideV(Canvas canvas, float x, float y, LayoutInspector.Node to) {
        float target = y < to.top ? to.top : to.bottom;
        canvas.drawLine(vx(x), vy(y), vx(x), vy(target), hoverPaint);
    }

    private void guideH(Canvas canvas, float y, float x, LayoutInspector.Node to) {
        float target = x < to.left ? to.left : to.right;
        canvas.drawLine(vx(x), vy(y), vx(target), vy(y), hoverPaint);
    }

    private void hLine(Canvas canvas, float x1, float x2, float y) {
        if (x2 - x1 < 0.5f) return;
        float vy = vy(y);
        canvas.drawLine(vx(x1), vy, vx(x2), vy, linePaint);
        canvas.drawLine(vx(x1), vy - 5 * d, vx(x1), vy + 5 * d, linePaint);
        canvas.drawLine(vx(x2), vy - 5 * d, vx(x2), vy + 5 * d, linePaint);
        label(canvas, dp(x2 - x1), (vx(x1) + vx(x2)) / 2, vy - 12 * d, 0xE6B38600);
    }

    private void vLine(Canvas canvas, float y1, float y2, float x) {
        if (y2 - y1 < 0.5f) return;
        float vx = vx(x);
        canvas.drawLine(vx, vy(y1), vx, vy(y2), linePaint);
        canvas.drawLine(vx - 5 * d, vy(y1), vx + 5 * d, vy(y1), linePaint);
        canvas.drawLine(vx - 5 * d, vy(y2), vx + 5 * d, vy(y2), linePaint);
        label(canvas, dp(y2 - y1), vx + 6 * d + labelText.measureText(dp(y2 - y1)) / 2 + 6 * d, (vy(y1) + vy(y2)) / 2, 0xE6B38600);
    }

    private void label(Canvas canvas, String text, float cx, float cy, int color) {
        float w = labelText.measureText(text) + 12 * d, h = 20 * d;
        float left = Math.max(2 * d, Math.min(getWidth() - w - 2 * d, cx - w / 2));
        float top = Math.max(2 * d, Math.min(getHeight() - h - 2 * d, cy - h / 2));
        labelBg.setColor(color);
        canvas.drawRoundRect(left, top, left + w, top + h, 6 * d, 6 * d, labelBg);
        canvas.drawText(text, left + 6 * d, top + h / 2 - (labelText.descent() + labelText.ascent()) / 2, labelText);
    }

    private void drawPicker(Canvas canvas, @Nullable Bitmap picture) {
        if (picture == null || pickX < 0) return;
        float px = vx(pickX + 0.5f), py = vy(pickY + 0.5f);
        // the cross on the picture
        canvas.drawLine(px - 14 * d, py, px - 4 * d, py, crossPaint);
        canvas.drawLine(px + 4 * d, py, px + 14 * d, py, crossPaint);
        canvas.drawLine(px, py - 14 * d, px, py - 4 * d, crossPaint);
        canvas.drawLine(px, py + 4 * d, px, py + 14 * d, crossPaint);
        if (!picking) return;
        // the magnifier: 15 × 15 pixels around it, above the finger (below near the top)
        int cells = 15;
        float radius = 64 * d;
        float cx = px, cy = py - radius - 36 * d;
        if (cy - radius < 0) cy = py + radius + 36 * d;
        cx = Math.max(radius + 4 * d, Math.min(getWidth() - radius - 4 * d, cx));
        float s = snapshot == null ? 1f : snapshot.scale;
        int bx = Math.round(pickX * s), by = Math.round(pickY * s);
        Rect src = new Rect(bx - cells / 2, by - cells / 2, bx + cells / 2 + 1, by + cells / 2 + 1);
        float cell = radius * 2 / cells;
        RectF dst = new RectF(cx - radius, cy - radius, cx + radius, cy + radius);
        int save = canvas.save();
        Path clip = new Path();
        clip.addCircle(cx, cy, radius, Path.Direction.CW);
        canvas.clipPath(clip);
        canvas.drawColor(Color.BLACK);
        pixelPaint.setFilterBitmap(false);
        canvas.drawBitmap(picture, src, dst, pixelPaint);
        for (int i = 1; i < cells; i++) {
            canvas.drawLine(dst.left + i * cell, dst.top, dst.left + i * cell, dst.bottom, gridPaint);
            canvas.drawLine(dst.left, dst.top + i * cell, dst.right, dst.top + i * cell, gridPaint);
        }
        Paint center = new Paint();
        center.setStyle(Paint.Style.STROKE);
        center.setStrokeWidth(2 * d);
        int color = colorAt(pickX, pickY);
        center.setColor(luminance(color) > 0.5 ? Color.BLACK : Color.WHITE);
        float c0 = dst.left + (cells / 2) * cell;
        float r0 = dst.top + (cells / 2) * cell;
        canvas.drawRect(c0, r0, c0 + cell, r0 + cell, center);
        canvas.restoreToCount(save);
        ringPaint.setColor(color | 0xFF000000);
        ringPaint.setStrokeWidth(6 * d);
        canvas.drawCircle(cx, cy, radius + 3 * d, ringPaint);
        ringPaint.setColor(Color.WHITE);
        ringPaint.setStrokeWidth(1.5f * d);
        canvas.drawCircle(cx, cy, radius + 6.5f * d, ringPaint);
        label(canvas, ColorInfo.hex(color), cx, cy + radius + 18 * d, 0xE6202124);
    }

    static double luminance(int c) {
        return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
    }

    /** The color at a screen pixel (0 = none). */
    public int colorAt(int x, int y) {
        LayoutInspector.Snapshot s = snapshot;
        if (s == null || s.picture == null) return 0;
        int bx = Math.round(x * s.scale), by = Math.round(y * s.scale);
        if (bx < 0 || by < 0 || bx >= s.picture.getWidth() || by >= s.picture.getHeight()) return 0;
        return s.picture.getPixel(bx, by);
    }

    // ------------------------------------------------------------------ touch

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (snapshot == null) return false;
        scaleDetector.onTouchEvent(e);
        int action = e.getActionMasked();
        if (e.getPointerCount() > 1 || action == MotionEvent.ACTION_POINTER_DOWN) {
            // two fingers: zoom (detector) and move
            float fx = (e.getX(0) + e.getX(1)) / 2f, fy = (e.getY(0) + e.getY(1)) / 2f;
            if (!multiTouch || action == MotionEvent.ACTION_POINTER_DOWN) {
                multiTouch = true;
                picking = false;
                dragging = false;
            } else if (action == MotionEvent.ACTION_MOVE) {
                offsetX += fx - lastFocusX;
                offsetY += fy - lastFocusY;
                invalidate();
            }
            lastFocusX = fx;
            lastFocusY = fy;
            return true;
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN -> {
                multiTouch = false;
                downX = e.getX();
                downY = e.getY();
                dragging = false;
                if (tool == Tool.COLOR) pick(e.getX(), e.getY(), false);
            }
            case MotionEvent.ACTION_MOVE -> {
                if (multiTouch) return true;
                if (tool == Tool.COLOR) {
                    pick(e.getX(), e.getY(), false);
                } else {
                    if (!dragging && Math.hypot(e.getX() - downX, e.getY() - downY) > 10 * d) dragging = true;
                    if (dragging) {
                        ruler = new float[]{sx(downX), sy(downY), sx(e.getX()), sy(e.getY())};
                        invalidate();
                    }
                }
            }
            case MotionEvent.ACTION_UP -> {
                if (multiTouch) {
                    multiTouch = false;
                    return true;
                }
                if (tool == Tool.COLOR) {
                    pick(e.getX(), e.getY(), true);
                } else if (dragging) {
                    report();
                } else {
                    tap(sx(e.getX()), sy(e.getY()));
                }
            }
            case MotionEvent.ACTION_CANCEL -> {
                picking = false;
                invalidate();
            }
            default -> {
            }
        }
        return true;
    }

    private void pick(float viewX, float viewY, boolean last) {
        int x = (int) Math.floor(sx(viewX)), y = (int) Math.floor(sy(viewY));
        x = Math.max(0, Math.min(screenW() - 1, x));
        y = Math.max(0, Math.min(screenH() - 1, y));
        pickX = x;
        pickY = y;
        picking = !last;
        invalidate();
        if (listener != null) listener.onColor(colorAt(x, y), x, y, last);
    }

    private void tap(float x, float y) {
        LayoutInspector.Node node = snapshot == null ? null : snapshot.at(x, y);
        ruler = null;
        if (node == null) {
            nodeA = nodeB = null;
        } else if (nodeA == null || nodeB != null) {
            nodeA = node;
            nodeB = null;
        } else if (node == nodeA) {
            // the same view again: its parent (to reach containers)
            nodeA = node.parent != null ? node.parent : node;
        } else {
            nodeB = node;
        }
        invalidate();
        report();
    }

    private String describe(String tag, LayoutInspector.Node n) {
        return tag + " " + n.simpleName() + (n.id != null ? " #" + n.id : "") + "  " + dp(n.width()) + " × " + dp(n.height())
                + "  @ " + dp(n.left) + ", " + dp(n.top);
    }

    private void report() {
        if (listener == null) return;
        StringBuilder sb = new StringBuilder();
        if (nodeA != null) sb.append(describe("🟦", nodeA));
        if (nodeB != null) {
            sb.append('\n').append(describe("🟥", nodeB));
            LayoutInspector.Node a = nodeA, b = nodeB;
            boolean bInA = b.left >= a.left && b.right <= a.right && b.top >= a.top && b.bottom <= a.bottom;
            boolean aInB = a.left >= b.left && a.right <= b.right && a.top >= b.top && a.bottom <= b.bottom;
            if (bInA || aInB) {
                LayoutInspector.Node outer = bInA ? a : b, inner = bInA ? b : a;
                sb.append("\n↔ ").append(dp(inner.left - outer.left)).append(" | ").append(dp(outer.right - inner.right))
                        .append("   ↕ ").append(dp(inner.top - outer.top)).append(" | ").append(dp(outer.bottom - inner.bottom));
            } else {
                int gapX = Math.max(b.left - a.right, a.left - b.right);
                int gapY = Math.max(b.top - a.bottom, a.top - b.bottom);
                sb.append('\n');
                if (gapX > 0) sb.append("↔ ").append(dp(gapX)).append("   ");
                if (gapY > 0) sb.append("↕ ").append(dp(gapY)).append("   ");
                if (gapX <= 0 && gapY <= 0) sb.append("overlap   ");
                sb.append("Δleft ").append(dp(b.left - a.left)).append("  Δtop ").append(dp(b.top - a.top));
            }
        }
        float[] r = ruler;
        if (r != null) {
            if (sb.length() > 0) sb.append('\n');
            sb.append("📏 ").append(dp((float) Math.hypot(r[2] - r[0], r[3] - r[1])))
                    .append("  Δx ").append(dp(Math.abs(r[2] - r[0]))).append("  Δy ").append(dp(Math.abs(r[3] - r[1])));
        }
        listener.onMeasure(sb.toString());
    }
}
