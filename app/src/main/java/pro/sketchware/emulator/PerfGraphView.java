package pro.sketchware.emulator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.TypedValue;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Small live chart of the app's performance on the emulator: CPU (%), memory (MB) and frames per second,
 * one sample every couple of seconds (the last 60 samples).
 */
public class PerfGraphView extends View {

    private static final int MAX = 60;
    private static final int CPU_COLOR = 0xFF42A5F5;
    private static final int MEM_COLOR = 0xFF66BB6A;
    private static final int FPS_COLOR = 0xFFFFA726;

    private final List<float[]> samples = new ArrayList<>(); // cpu, mem, fps, jank (NaN = unknown)
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private String message = "";
    private int threads = -1;

    public PerfGraphView(Context context) {
        super(context);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(dp(1.8f));
        text.setTextSize(dp(11));
        text.setColor(Color.WHITE);
        grid.setColor(0x33FFFFFF);
        grid.setStrokeWidth(1);
        setBackgroundColor(0xCC101010);
    }

    public void add(float cpu, float memMb, float fps, float jank, int threads) {
        samples.add(new float[]{cpu, memMb, fps, jank});
        if (samples.size() > MAX) samples.remove(0);
        this.threads = threads;
        message = "";
        invalidate();
    }

    public void setMessage(String message) {
        this.message = message;
        invalidate();
    }

    public String summary() {
        if (samples.isEmpty()) return message;
        float[] last = samples.get(samples.size() - 1);
        float maxMem = 0, sumCpu = 0, sumFps = 0;
        int nCpu = 0, nFps = 0;
        for (float[] s : samples) {
            if (!Float.isNaN(s[1])) maxMem = Math.max(maxMem, s[1]);
            if (!Float.isNaN(s[0])) {
                sumCpu += s[0];
                nCpu++;
            }
            if (!Float.isNaN(s[2])) {
                sumFps += s[2];
                nFps++;
            }
        }
        return String.format(Locale.US, "CPU now %s (avg %.1f%%) · RAM now %s (max %.0f MB) · FPS now %s (avg %.1f) · jank %s · threads %d",
                fmt(last[0], "%"), nCpu == 0 ? 0 : sumCpu / nCpu, fmt(last[1], " MB"), maxMem, fmt(last[2], ""),
                nFps == 0 ? 0 : sumFps / nFps, fmt(last[3], "%"), threads);
    }

    private static String fmt(float value, String unit) {
        return Float.isNaN(value) ? "–" : String.format(Locale.US, "%.1f%s", value, unit);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        float top = dp(18), bottom = h - dp(4);
        for (int i = 0; i <= 4; i++) {
            float y = top + (bottom - top) * i / 4f;
            canvas.drawLine(0, y, w, y, grid);
        }
        if (samples.isEmpty()) {
            text.setColor(Color.WHITE);
            canvas.drawText(message.isEmpty() ? "…" : message, dp(8), top + dp(14), text);
            return;
        }
        float maxMem = 50;
        for (float[] s : samples) if (!Float.isNaN(s[1])) maxMem = Math.max(maxMem, s[1] * 1.2f);
        drawSeries(canvas, 0, 100, CPU_COLOR, w, top, bottom);
        drawSeries(canvas, 1, maxMem, MEM_COLOR, w, top, bottom);
        drawSeries(canvas, 2, 60, FPS_COLOR, w, top, bottom);

        float[] last = samples.get(samples.size() - 1);
        float x = dp(6);
        x = label(canvas, "CPU " + fmt(last[0], "%"), CPU_COLOR, x);
        x = label(canvas, "RAM " + fmt(last[1], " MB"), MEM_COLOR, x);
        x = label(canvas, "FPS " + fmt(last[2], ""), FPS_COLOR, x);
        label(canvas, "jank " + fmt(last[3], "%") + (threads >= 0 ? " · " + threads + " threads" : ""), Color.LTGRAY, x);
    }

    private float label(Canvas canvas, String value, int color, float x) {
        text.setColor(color);
        canvas.drawText(value, x, dp(13), text);
        return x + text.measureText(value) + dp(10);
    }

    private void drawSeries(Canvas canvas, int index, float max, int color, int w, float top, float bottom) {
        Path path = new Path();
        boolean started = false;
        float step = w / (float) (MAX - 1);
        int offset = MAX - samples.size();
        for (int i = 0; i < samples.size(); i++) {
            float v = samples.get(i)[index];
            if (Float.isNaN(v)) continue;
            float x = (offset + i) * step;
            float y = bottom - (bottom - top) * Math.min(1f, Math.max(0f, v / max));
            if (started) path.lineTo(x, y);
            else {
                path.moveTo(x, y);
                started = true;
            }
        }
        line.setColor(color);
        canvas.drawPath(path, line);
    }

    private float dp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
