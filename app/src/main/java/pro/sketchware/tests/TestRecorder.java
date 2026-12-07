package pro.sketchware.tests;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns the raw input the cloud emulator page sends to the device (scrcpy control messages: touches,
 * key codes, text) into the steps of a UI test: tap, long press, swipe, text, key, plus the checks the
 * user adds while recording (text visible on screen).
 * <p>
 * Positions are stored relative to the screen (0..1), so a test also replays on another resolution.
 * Every step keeps the pause before it ({@code delay}, ms) so the replay waits like the user did.
 */
public final class TestRecorder {

    /** Test file format version */
    public static final int VERSION = 1;

    public static final String TAP = "tap";
    public static final String LONG_PRESS = "long_press";
    public static final String SWIPE = "swipe";
    public static final String TEXT = "text";
    public static final String KEY = "key";
    public static final String SCROLL = "scroll";
    public static final String ASSERT_TEXT = "assert_text";
    public static final String WAIT = "wait";

    private static final int ACTION_DOWN = 0;
    private static final int ACTION_UP = 1;
    private static final int ACTION_MOVE = 2;
    private static final int ACTION_CANCEL = 3;
    /** Movement (relative to the screen width) still counted as a tap */
    private static final double TAP_SLOP = 0.03;
    private static final long LONG_PRESS_MS = 500;
    /** Text typed within this time is merged into one step */
    private static final long TEXT_MERGE_MS = 2500;

    public interface Clock {
        long now();
    }

    private final Clock clock;
    private final List<JSONObject> steps = new ArrayList<>();
    private final long startedAt;
    private long lastEventEnd;
    private int ignoredPointers;

    /* the gesture of the first finger */
    private boolean down;
    private long pointer;
    private long downAt;
    private double downX, downY, lastX, lastY, maxDistance;
    private int screenW, screenH;

    public TestRecorder() {
        this(System::currentTimeMillis);
    }

    public TestRecorder(Clock clock) {
        this.clock = clock;
        startedAt = clock.now();
        lastEventEnd = startedAt;
    }

    // ------------------------------------------------------------------ raw input

    /** A touch message: Android MotionEvent action, pointer id, position in a {@code w}×{@code h} frame. */
    public synchronized void onTouch(int action, long pointerId, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) return;
        double nx = clamp(x / (double) w);
        double ny = clamp(y / (double) h);
        long now = clock.now();
        switch (action) {
            case ACTION_DOWN -> {
                if (down) {
                    if (pointerId != pointer) ignoredPointers++;
                    return;
                }
                down = true;
                pointer = pointerId;
                downAt = now;
                downX = lastX = nx;
                downY = lastY = ny;
                maxDistance = 0;
                screenW = w;
                screenH = h;
            }
            case ACTION_MOVE -> {
                if (!down || pointerId != pointer) return;
                lastX = nx;
                lastY = ny;
                maxDistance = Math.max(maxDistance, distance(downX, downY, nx, ny));
            }
            case ACTION_UP, ACTION_CANCEL -> {
                if (!down || pointerId != pointer) return;
                down = false;
                lastX = nx;
                lastY = ny;
                maxDistance = Math.max(maxDistance, distance(downX, downY, nx, ny));
                if (action == ACTION_CANCEL) return;
                long duration = Math.max(0, now - downAt);
                JSONObject step;
                if (maxDistance <= TAP_SLOP) {
                    step = newStep(duration >= LONG_PRESS_MS ? LONG_PRESS : TAP, downAt);
                    put(step, "x", round(downX));
                    put(step, "y", round(downY));
                    if (duration >= LONG_PRESS_MS) put(step, "ms", Math.min(duration, 5000));
                } else {
                    step = newStep(SWIPE, downAt);
                    put(step, "x1", round(downX));
                    put(step, "y1", round(downY));
                    put(step, "x2", round(lastX));
                    put(step, "y2", round(lastY));
                    put(step, "ms", Math.max(80, Math.min(duration, 3000)));
                }
                add(step, now);
            }
            default -> {
            }
        }
    }

    /** A key message (Android KeyEvent action and key code). Only key presses (not releases or repeats) are kept. */
    public synchronized void onKey(int action, int keyCode, int repeat) {
        if (action != ACTION_DOWN || repeat != 0) return;
        long now = clock.now();
        JSONObject step = newStep(KEY, now);
        put(step, "code", keyCode);
        put(step, "name", keyName(keyCode));
        add(step, now);
    }

    /** Text typed into the focused field. */
    public synchronized void onText(String text) {
        if (text == null || text.isEmpty()) return;
        long now = clock.now();
        JSONObject last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (last != null && TEXT.equals(last.optString("type")) && now - lastEventEnd <= TEXT_MERGE_MS) {
            put(last, "text", last.optString("text") + text);
            lastEventEnd = now;
            return;
        }
        JSONObject step = newStep(TEXT, now);
        put(step, "text", text);
        add(step, now);
    }

    /** Mouse wheel: replayed as a short swipe. */
    public synchronized void onScroll(int x, int y, int w, int h, int hScroll, int vScroll) {
        if (w <= 0 || h <= 0 || (hScroll == 0 && vScroll == 0)) return;
        long now = clock.now();
        JSONObject last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (last != null && SCROLL.equals(last.optString("type")) && now - lastEventEnd <= 400) {
            put(last, "h", last.optInt("h") + hScroll);
            put(last, "v", last.optInt("v") + vScroll);
            lastEventEnd = now;
            return;
        }
        JSONObject step = newStep(SCROLL, now);
        put(step, "x", round(clamp(x / (double) w)));
        put(step, "y", round(clamp(y / (double) h)));
        put(step, "h", hScroll);
        put(step, "v", vScroll);
        add(step, now);
    }

    // ------------------------------------------------------------------ checks added by the user

    /** The replay fails unless {@code text} becomes visible on the screen (within {@code timeoutMs}). */
    public synchronized void addAssertText(String text, boolean regex, int timeoutMs) {
        if (text == null || text.trim().isEmpty()) return;
        long now = clock.now();
        JSONObject step = newStep(ASSERT_TEXT, now);
        put(step, "text", text.trim());
        if (regex) put(step, "regex", true);
        put(step, "timeout", Math.max(1000, timeoutMs));
        add(step, now);
    }

    public synchronized void addWait(int ms) {
        long now = clock.now();
        JSONObject step = newStep(WAIT, now);
        put(step, "ms", Math.max(100, ms));
        add(step, now);
    }

    /** Removes the last step (undo while recording). */
    public synchronized boolean removeLast() {
        if (steps.isEmpty()) return false;
        steps.remove(steps.size() - 1);
        return true;
    }

    // ------------------------------------------------------------------ result

    public synchronized int size() {
        return steps.size();
    }

    public synchronized int ignoredPointers() {
        return ignoredPointers;
    }

    public long elapsedMs() {
        return clock.now() - startedAt;
    }

    public synchronized List<JSONObject> steps() {
        return new ArrayList<>(steps);
    }

    /** The test file. */
    public synchronized JSONObject toJson(String name, String packageName) {
        JSONObject test = new JSONObject();
        try {
            test.put("version", VERSION);
            test.put("name", name);
            test.put("package", packageName == null ? "" : packageName);
            test.put("recorded", System.currentTimeMillis());
            if (screenW > 0) test.put("screen", new JSONObject().put("w", screenW).put("h", screenH));
            JSONArray array = new JSONArray();
            for (JSONObject step : steps) array.put(new JSONObject(step.toString()));
            test.put("steps", array);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return test;
    }

    /** One line description of a step, e.g. "Tap at 50%, 31%" or "Type \"hello\"". */
    public static String describe(JSONObject step) {
        String type = step.optString("type");
        return switch (type) {
            case TAP -> String.format(Locale.US, "Tap at %d%%, %d%%", pct(step, "x"), pct(step, "y"));
            case LONG_PRESS -> String.format(Locale.US, "Long press at %d%%, %d%% (%d ms)", pct(step, "x"), pct(step, "y"), step.optInt("ms"));
            case SWIPE -> String.format(Locale.US, "Swipe %d%%,%d%% → %d%%,%d%%", pct(step, "x1"), pct(step, "y1"), pct(step, "x2"), pct(step, "y2"));
            case TEXT -> "Type \"" + step.optString("text") + "\"";
            case KEY -> "Key " + step.optString("name", String.valueOf(step.optInt("code")));
            case SCROLL -> String.format(Locale.US, "Scroll %d at %d%%, %d%%", step.optInt("v"), pct(step, "x"), pct(step, "y"));
            case ASSERT_TEXT -> (step.optBoolean("regex") ? "Check pattern /" + step.optString("text") + "/" : "Check text \"" + step.optString("text") + "\"");
            case WAIT -> "Wait " + step.optInt("ms") + " ms";
            default -> type;
        };
    }

    public static String keyName(int code) {
        return switch (code) {
            case 3 -> "HOME";
            case 4 -> "BACK";
            case 19 -> "DPAD_UP";
            case 20 -> "DPAD_DOWN";
            case 21 -> "DPAD_LEFT";
            case 22 -> "DPAD_RIGHT";
            case 24 -> "VOLUME_UP";
            case 25 -> "VOLUME_DOWN";
            case 26 -> "POWER";
            case 61 -> "TAB";
            case 66 -> "ENTER";
            case 67 -> "DEL";
            case 82 -> "MENU";
            case 111 -> "ESCAPE";
            case 112 -> "FORWARD_DEL";
            case 187 -> "APP_SWITCH";
            default -> "KEYCODE_" + code;
        };
    }

    // ------------------------------------------------------------------ helpers

    private JSONObject newStep(String type, long at) {
        JSONObject step = new JSONObject();
        put(step, "type", type);
        put(step, "delay", Math.max(0, at - lastEventEnd));
        return step;
    }

    private void add(JSONObject step, long end) {
        steps.add(step);
        lastEventEnd = end;
    }

    private static void put(JSONObject object, String key, Object value) {
        try {
            object.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int pct(JSONObject step, String key) {
        return (int) Math.round(step.optDouble(key) * 100);
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static double distance(double x1, double y1, double x2, double y2) {
        return Math.hypot(x2 - x1, y2 - y1);
    }

    private static double round(double v) {
        return Math.round(v * 10000) / 10000.0;
    }
}
