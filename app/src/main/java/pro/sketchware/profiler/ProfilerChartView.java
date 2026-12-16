package pro.sketchware.profiler;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A live chart of the profiler's samples (the last {@link #WINDOW} seconds): lines, stacked areas or bars, with
 * the Activity changes as markers. Touching it shows the values at that moment.
 */
public class ProfilerChartView extends View {

    public static final int WINDOW = 90;

    public enum Mode {LINE, STACKED, BARS}

    public interface Value {
        float of(ProfilerSession.Sample sample);
    }

    public interface Marker {
        /** a label to draw at this sample (or null) */
        String of(ProfilerSession.Sample sample);
    }

    private static final class Series {
        final String name;
        final int color;
        final Value value;

        Series(String name, int color, Value value) {
            this.name = name;
            this.color = color;
            this.value = value;
        }
    }

    private final List<Series> series = new ArrayList<>();
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF plot = new RectF();
    private String title = "";
    private String unit = "";
    private Mode mode = Mode.LINE;
    private float minMax = 1f;
    private Marker markers;
    private List<ProfilerSession.Sample> samples = new ArrayList<>();
    private int touched = -1;
    private final Runnable clearTouch = () -> {
        touched = -1;
        invalidate();
    };
    private final int onSurface;
    private final int onSurfaceVariant;

    public ProfilerChartView(Context context) {
        super(context);
        onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0xFF000000);
        onSurfaceVariant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF666666);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(dp(1.6f));
        line.setStrokeJoin(Paint.Join.ROUND);
        grid.setColor(onSurfaceVariant);
        grid.setAlpha(50);
        grid.setStrokeWidth(1);
        text.setTextSize(dp(11));
        text.setColor(onSurfaceVariant);
        marker.setStrokeWidth(dp(1));
        marker.setPathEffect(new DashPathEffect(new float[]{dp(3), dp(3)}, 0));
        marker.setColor(MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
        marker.setTextSize(dp(10));
    }

    private float dp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    public ProfilerChartView setup(String title, String unit, Mode mode, float minMax) {
        this.title = title;
        this.unit = unit;
        this.mode = mode;
        this.minMax = minMax;
        return this;
    }

    public ProfilerChartView add(String name, int color, Value value) {
        series.add(new Series(name, color, value));
        return this;
    }

    public ProfilerChartView markers(Marker markers) {
        this.markers = markers;
        return this;
    }

    public void setSamples(List<ProfilerSession.Sample> samples) {
        this.samples = samples;
        invalidate();
    }

    private int first() {
        return Math.max(0, samples.size() - WINDOW);
    }

    private float valueAt(ProfilerSession.Sample sample, int upTo) {
        if (mode != Mode.STACKED) return series.get(upTo).value.of(sample);
        float sum = 0;
        for (int i = 0; i <= upTo; i++) sum += series.get(i).value.of(sample);
        return sum;
    }

    private static float niceMax(float value) {
        if (value <= 0) return 1;
        double magnitude = Math.pow(10, Math.floor(Math.log10(value)));
        double[] steps = {1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10};
        for (double step : steps) {
            if (step * magnitude >= value) return (float) (step * magnitude);
        }
        return (float) (10 * magnitude);
    }

    private String format(float value) {
        if (value >= 100 || value == Math.floor(value)) return String.format(Locale.US, "%.0f", value);
        if (value >= 10) return String.format(Locale.US, "%.1f", value);
        return String.format(Locale.US, "%.2f", value);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(width, (int) dp(150));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float pad = dp(12);
        float titleHeight = dp(22);
        float legendHeight = dp(20);
        plot.set(pad + dp(34), pad + titleHeight, getWidth() - pad, getHeight() - pad - legendHeight);

        // title and the latest value(s)
        text.setTextSize(dp(13));
        text.setColor(onSurface);
        text.setFakeBoldText(true);
        canvas.drawText(title, pad, pad + dp(13), text);
        text.setFakeBoldText(false);
        text.setTextSize(dp(11));
        text.setColor(onSurfaceVariant);
        ProfilerSession.Sample shown = touched >= 0 && touched < samples.size() ? samples.get(touched)
                : samples.isEmpty() ? null : samples.get(samples.size() - 1);
        if (shown != null) {
            float total = mode == Mode.STACKED ? valueAt(shown, series.size() - 1) : series.get(0).value.of(shown);
            String now = format(total) + " " + unit;
            if (mode == Mode.LINE && series.size() > 1) {
                StringBuilder builder = new StringBuilder();
                for (Series s : series) {
                    if (builder.length() > 0) builder.append("  ");
                    builder.append(s.name).append(' ').append(format(s.value.of(shown)));
                }
                now = builder + " " + unit;
            }
            if (touched >= 0) now = "-" + (samples.size() - 1 - touched) + "s  " + now;
            canvas.drawText(now, getWidth() - pad - text.measureText(now), pad + dp(13), text);
        }

        // scale
        int first = first();
        float max = minMax;
        for (int i = first; i < samples.size(); i++) {
            for (int s = 0; s < series.size(); s++) max = Math.max(max, valueAt(samples.get(i), s));
        }
        max = niceMax(max * 1.05f);
        for (int g = 0; g <= 2; g++) {
            float y = plot.bottom - plot.height() * g / 2f;
            canvas.drawLine(plot.left, y, plot.right, y, grid);
            String label = format(max * g / 2f);
            canvas.drawText(label, plot.left - dp(4) - text.measureText(label), y + dp(4), text);
        }

        float step = plot.width() / (WINDOW - 1);
        float startX = plot.right - (samples.size() - 1 - first) * step;
        int count = samples.size() - first;
        if (count > 0) {
            if (mode == Mode.BARS) {
                float barWidth = Math.max(1, step * 0.7f);
                for (int i = first; i < samples.size(); i++) {
                    float x = startX + (i - first) * step;
                    float bottom = plot.bottom;
                    for (int s = 0; s < series.size(); s++) {
                        float v = series.get(s).value.of(samples.get(i));
                        if (v <= 0) continue;
                        // the first series is the whole bar, the next ones are parts of it drawn on top
                        float top = plot.bottom - plot.height() * Math.min(1f, v / max);
                        fill.setColor(series.get(s).color);
                        canvas.drawRect(x - barWidth / 2, top, x + barWidth / 2, bottom, fill);
                    }
                }
            } else {
                for (int s = series.size() - 1; s >= 0; s--) {
                    Series current = series.get(s);
                    path.reset();
                    for (int i = first; i < samples.size(); i++) {
                        float x = startX + (i - first) * step;
                        float y = plot.bottom - plot.height() * Math.min(1f, valueAt(samples.get(i), s) / max);
                        if (i == first) path.moveTo(x, y);
                        else path.lineTo(x, y);
                    }
                    if (mode == Mode.STACKED || series.size() == 1) {
                        Path area = new Path(path);
                        area.lineTo(plot.right, plot.bottom);
                        area.lineTo(startX, plot.bottom);
                        area.close();
                        fill.setColor(current.color);
                        fill.setAlpha(mode == Mode.STACKED ? 200 : 60);
                        canvas.drawPath(area, fill);
                    }
                    line.setColor(current.color);
                    canvas.drawPath(path, line);
                }
            }
            // markers (Activity changes, garbage collections)
            if (markers != null) {
                float lastLabelX = -1000;
                for (int i = first; i < samples.size(); i++) {
                    String label = markers.of(samples.get(i));
                    if (label == null) continue;
                    float x = startX + (i - first) * step;
                    marker.setStyle(Paint.Style.STROKE);
                    canvas.drawLine(x, plot.top, x, plot.bottom, marker);
                    if (!label.isEmpty() && x - lastLabelX > dp(60)) {
                        marker.setStyle(Paint.Style.FILL);
                        canvas.drawText(label, Math.min(x + dp(2), plot.right - marker.measureText(label)), plot.top + dp(9), marker);
                        lastLabelX = x;
                    }
                }
            }
            if (touched >= first && touched < samples.size()) {
                float x = startX + (touched - first) * step;
                grid.setAlpha(160);
                canvas.drawLine(x, plot.top, x, plot.bottom, grid);
                grid.setAlpha(50);
            }
        }

        // legend
        float x = pad;
        float y = getHeight() - pad - dp(4);
        for (Series s : series) {
            fill.setColor(s.color);
            fill.setAlpha(255);
            canvas.drawCircle(x + dp(4), y - dp(4), dp(4), fill);
            x += dp(12);
            canvas.drawText(s.name, x, y, text);
            x += text.measureText(s.name) + dp(12);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (samples.isEmpty()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                removeCallbacks(clearTouch);
                getParent().requestDisallowInterceptTouchEvent(true);
                float step = plot.width() / (WINDOW - 1);
                int first = first();
                float startX = plot.right - (samples.size() - 1 - first) * step;
                int index = first + Math.round((event.getX() - startX) / step);
                touched = Math.max(first, Math.min(samples.size() - 1, index));
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                getParent().requestDisallowInterceptTouchEvent(false);
                postDelayed(clearTouch, 2500);
                return true;
            }
        }
        return super.onTouchEvent(event);
    }
}
