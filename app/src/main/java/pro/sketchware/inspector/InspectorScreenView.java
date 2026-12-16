package pro.sketchware.inspector;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * The screen of a {@link LayoutInspector.Snapshot}: the picture with the views' bounds (2D), or the views as
 * layers seen from the side (3D, drag to turn). Tap selects the view under the finger.
 */
public class InspectorScreenView extends View {

    public interface Listener {
        void onSelected(@Nullable LayoutInspector.Node node);
    }

    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint boundsPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint layerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectedFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectedStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBackground = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Camera camera = new Camera();
    private final Matrix base = new Matrix();
    private final Matrix layer = new Matrix();
    private final Matrix full = new Matrix();
    private final Matrix inverse = new Matrix();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaleGestures;

    @Nullable
    private LayoutInspector.Snapshot snapshot;
    @Nullable
    private LayoutInspector.Node selected;
    @Nullable
    private Listener listener;
    private boolean threeD;
    private boolean showBounds = true;
    private float zoom = 1f;
    private float panX, panY;
    private float rotationX = 12f, rotationY = -35f;
    private float spacing;

    public InspectorScreenView(Context context) {
        super(context);
        float density = getResources().getDisplayMetrics().density;
        spacing = 14 * density;
        boundsPaint.setStyle(Paint.Style.STROKE);
        boundsPaint.setColor(0x66FF4081);
        layerPaint.setStyle(Paint.Style.STROKE);
        layerPaint.setColor(0x99607D8B);
        selectedFill.setColor(0x332196F3);
        selectedStroke.setStyle(Paint.Style.STROKE);
        selectedStroke.setColor(0xFF2196F3);
        labelPaint.setColor(Color.WHITE);
        labelPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11, getResources().getDisplayMetrics()));
        labelBackground.setColor(0xDD1565C0);
        camera.setLocation(0, 0, -40);

        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapUp(@NonNull MotionEvent e) {
                select(hit(e.getX(), e.getY()), true);
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                zoom = 1f;
                panX = panY = 0;
                rotationX = 12f;
                rotationY = -35f;
                invalidate();
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float dx, float dy) {
                if (threeD) {
                    rotationY = clamp(rotationY - dx * 0.3f, -85, 85);
                    rotationX = clamp(rotationX + dy * 0.3f, -70, 70);
                } else {
                    panX -= dx;
                    panY -= dy;
                }
                invalidate();
                return true;
            }
        });
        scaleGestures = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                zoom = clamp(zoom * detector.getScaleFactor(), 0.4f, 8f);
                invalidate();
                return true;
            }
        });
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void setSnapshot(@Nullable LayoutInspector.Snapshot snapshot) {
        this.snapshot = snapshot;
        invalidate();
    }

    public void setThreeD(boolean threeD) {
        this.threeD = threeD;
        invalidate();
    }

    public boolean isThreeD() {
        return threeD;
    }

    public void setShowBounds(boolean showBounds) {
        this.showBounds = showBounds;
        invalidate();
    }

    public void select(@Nullable LayoutInspector.Node node, boolean notify) {
        selected = node;
        invalidate();
        if (notify && listener != null) listener.onSelected(node);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleGestures.onTouchEvent(event);
        if (!scaleGestures.isInProgress()) gestures.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        return true;
    }

    // ------------------------------------------------------------------ geometry

    /** screen px → view px (2D, and the plane of every 3D layer) */
    private boolean computeBase() {
        if (snapshot == null || snapshot.width <= 0 || snapshot.height <= 0 || getWidth() == 0) return false;
        float padding = 12 * getResources().getDisplayMetrics().density;
        float available = threeD ? 0.72f : 1f;
        float scale = Math.min((getWidth() - 2 * padding) / snapshot.width, (getHeight() - 2 * padding) / snapshot.height)
                * available * zoom;
        base.reset();
        base.postScale(scale, scale);
        base.postTranslate((getWidth() - snapshot.width * scale) / 2f + panX,
                (getHeight() - snapshot.height * scale) / 2f + panY);
        return true;
    }

    /** The 3D transformation of the layers at a depth (in view px). */
    private void computeLayer(int depth) {
        camera.save();
        camera.rotateX(rotationX);
        camera.rotateY(rotationY);
        camera.translate(0, 0, -depth * spacing * zoom);
        camera.getMatrix(layer);
        camera.restore();
        float cx = getWidth() / 2f + panX;
        float cy = getHeight() / 2f + panY;
        layer.preTranslate(-cx, -cy);
        layer.postTranslate(cx, cy);
    }

    @Nullable
    private LayoutInspector.Node hit(float x, float y) {
        if (!computeBase()) return null;
        float[] point = new float[2];
        if (!threeD) {
            if (!base.invert(inverse)) return null;
            point[0] = x;
            point[1] = y;
            inverse.mapPoints(point);
            return snapshot.at(point[0], point[1]);
        }
        for (int i = snapshot.all.size() - 1; i >= 0; i--) {
            LayoutInspector.Node node = snapshot.all.get(i);
            if (!drawable(node)) continue;
            computeLayer(node.depth);
            full.set(base);
            full.postConcat(layer);
            if (!full.invert(inverse)) continue;
            point[0] = x;
            point[1] = y;
            inverse.mapPoints(point);
            if (point[0] >= node.left && point[0] < node.right && point[1] >= node.top && point[1] < node.bottom) {
                return node;
            }
        }
        return null;
    }

    private static boolean drawable(LayoutInspector.Node node) {
        return node.shown && node.width() > 0 && node.height() > 0;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (!computeBase()) return;
        float[] values = new float[9];
        base.getValues(values);
        float scale = values[Matrix.MSCALE_X];
        float hairline = 1f / scale;
        boundsPaint.setStrokeWidth(hairline);
        layerPaint.setStrokeWidth(hairline);
        selectedStroke.setStrokeWidth(2.5f / scale);
        Bitmap picture = snapshot.picture;

        if (!threeD) {
            canvas.save();
            canvas.concat(base);
            if (picture != null) {
                dst.set(0, 0, snapshot.width, snapshot.height);
                canvas.drawBitmap(picture, null, dst, bitmapPaint);
            }
            if (showBounds) {
                for (LayoutInspector.Node node : snapshot.all) {
                    if (drawable(node)) canvas.drawRect(node.left, node.top, node.right, node.bottom, boundsPaint);
                }
            }
            if (selected != null) {
                canvas.drawRect(selected.left, selected.top, selected.right, selected.bottom, selectedFill);
                canvas.drawRect(selected.left, selected.top, selected.right, selected.bottom, selectedStroke);
            }
            canvas.restore();
            if (selected != null) drawLabel(canvas, selected);
            return;
        }

        for (LayoutInspector.Node node : snapshot.all) {
            if (!drawable(node)) continue;
            computeLayer(node.depth);
            canvas.save();
            canvas.concat(layer);
            canvas.concat(base);
            boolean leaf = node.children.isEmpty();
            if (picture != null && (leaf || node.depth == 0)) {
                float s = snapshot.scale;
                src.set(Math.round(node.left * s), Math.round(node.top * s), Math.round(node.right * s), Math.round(node.bottom * s));
                if (src.intersect(0, 0, picture.getWidth(), picture.getHeight())) {
                    dst.set(src.left / s, src.top / s, src.right / s, src.bottom / s);
                    bitmapPaint.setAlpha(node.depth == 0 ? 150 : 255);
                    canvas.drawBitmap(picture, src, dst, bitmapPaint);
                    bitmapPaint.setAlpha(255);
                }
            }
            canvas.drawRect(node.left, node.top, node.right, node.bottom, layerPaint);
            if (node == selected) {
                canvas.drawRect(node.left, node.top, node.right, node.bottom, selectedFill);
                canvas.drawRect(node.left, node.top, node.right, node.bottom, selectedStroke);
            }
            canvas.restore();
        }
    }

    /** "Button · 120 × 48dp" above the selected view (2D). */
    private void drawLabel(Canvas canvas, LayoutInspector.Node node) {
        float density = snapshot.density <= 0 ? 1 : snapshot.density;
        String text = node.simpleName() + " · " + format(node.width() / density) + " × " + format(node.height() / density) + "dp";
        float[] corner = {node.left, node.top};
        base.mapPoints(corner);
        float padding = 4 * getResources().getDisplayMetrics().density;
        float width = labelPaint.measureText(text) + 2 * padding;
        float height = labelPaint.getTextSize() + 2 * padding;
        float x = clamp(corner[0], 0, Math.max(0, getWidth() - width));
        float y = corner[1] - height;
        if (y < 0) y = corner[1];
        canvas.drawRect(x, y, x + width, y + height, labelBackground);
        canvas.drawText(text, x + padding, y + height - padding - labelPaint.descent() / 2, labelPaint);
    }

    private static String format(float value) {
        return Math.abs(value - Math.round(value)) < 0.05f ? String.valueOf(Math.round(value))
                : String.format(Locale.US, "%.1f", value);
    }
}
