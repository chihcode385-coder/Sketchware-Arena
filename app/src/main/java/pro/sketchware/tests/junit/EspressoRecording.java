package pro.sketchware.tests.junit;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Turns a UI test recorded on the cloud emulator (Run options → UI tests, {@link pro.sketchware.tests.TestRecorder})
 * into an Espresso test class. The recording only knows screen positions (0..1), so taps / swipes become
 * coordinate actions on the screen; the text checks become real Espresso checks ({@code withText}). Pure Java.
 */
public final class EspressoRecording {

    private EspressoRecording() {
    }

    /** A valid Java class name from a recording's name, e.g. "login flow" → "LoginFlowTest". */
    public static String className(String name) {
        StringBuilder sb = new StringBuilder();
        boolean upper = true;
        for (char c : (name == null ? "" : name).toCharArray()) {
            if (Character.isLetterOrDigit(c) && c < 128) {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            } else {
                upper = true;
            }
        }
        if (sb.length() == 0 || !Character.isLetter(sb.charAt(0))) sb.insert(0, "Recorded");
        if (!sb.toString().endsWith("Test")) sb.append("Test");
        return sb.toString();
    }

    public static String methodName(String name) {
        String c = className(name);
        if (c.endsWith("Test") && c.length() > 4) c = c.substring(0, c.length() - 4);
        return Character.toLowerCase(c.charAt(0)) + c.substring(1);
    }

    /**
     * @param test        the recording (its JSON file)
     * @param packageName the package of the generated class (the app's package: MainActivity is in it)
     * @param className   the generated class' simple name
     */
    public static String generate(JSONObject test, String packageName, String className) {
        String name = test.optString("name", className);
        JSONArray steps = test.optJSONArray("steps");
        StringBuilder body = new StringBuilder();
        int count = steps == null ? 0 : steps.length();
        for (int i = 0; i < count; i++) {
            JSONObject step = steps.optJSONObject(i);
            if (step == null) continue;
            long delay = step.optLong("delay", 0);
            if (delay >= 400) body.append("        pause(").append(Math.min(delay, 2000)).append(");\n");
            body.append(step(step));
        }
        if (count == 0) body.append("        // the recording has no steps\n");
        JSONObject screen = test.optJSONObject("screen");
        String recordedOn = screen == null ? "" : " (recorded on a " + screen.optInt("w") + "×" + screen.optInt("h") + " screen)";
        return TEMPLATE
                .replace("$PACKAGE$", packageName)
                .replace("$CLASS$", className)
                .replace("$NAME$", comment(name))
                .replace("$SCREEN$", recordedOn)
                .replace("$METHOD$", methodName(name))
                .replace("$STEPS$", body.toString());
    }

    private static String step(JSONObject s) {
        String type = s.optString("type");
        String c = "        // " + comment(describe(s)) + "\n";
        switch (type) {
            case "tap":
                return c + "        onView(isRoot()).perform(tapAt(" + num(s.optDouble("x")) + ", " + num(s.optDouble("y")) + ", Tap.SINGLE));\n";
            case "long_press":
                return c + "        onView(isRoot()).perform(tapAt(" + num(s.optDouble("x")) + ", " + num(s.optDouble("y")) + ", Tap.LONG));\n";
            case "swipe":
                return c + "        onView(isRoot()).perform(swipe(" + num(s.optDouble("x1")) + ", " + num(s.optDouble("y1")) + ", "
                        + num(s.optDouble("x2")) + ", " + num(s.optDouble("y2")) + "));\n";
            case "scroll": {
                double x = s.optDouble("x"), y = s.optDouble("y");
                // mouse wheel: up (positive) shows what's above → swipe down; about a tenth of the screen per notch
                double dy = Math.max(-0.6, Math.min(0.6, s.optInt("v") * 0.1));
                double dx = Math.max(-0.6, Math.min(0.6, s.optInt("h") * -0.1));
                return c + "        onView(isRoot()).perform(swipe(" + num(x) + ", " + num(y) + ", "
                        + num(clamp(x + dx)) + ", " + num(clamp(y + dy)) + "));\n";
            }
            case "text":
                return c + "        onView(allOf(hasFocus(), supportsInputMethods())).perform(typeTextIntoFocusedView("
                        + literal(s.optString("text")) + "));\n";
            case "key":
                return key(s.optInt("code"), c);
            case "assert_text":
                return c + "        waitForText(" + literal(s.optString("text")) + ", " + s.optBoolean("regex") + ", "
                        + Math.max(1000, s.optInt("timeout", 5000)) + ");\n";
            case "wait":
                return c + "        pause(" + Math.max(100, s.optInt("ms", 1000)) + ");\n";
            default:
                return "        // skipped: unknown step \"" + comment(type) + "\"\n";
        }
    }

    private static String key(int code, String comment) {
        return switch (code) {
            case 4 -> comment + "        Espresso.pressBackUnconditionally();\n";
            case 3, 26, 187 -> comment + "        // skipped: Espresso can't leave the app (HOME / POWER / recent apps)\n";
            case 66 -> comment + "        onView(isRoot()).perform(pressKey(KeyEvent.KEYCODE_ENTER));\n";
            case 67 -> comment + "        onView(isRoot()).perform(pressKey(KeyEvent.KEYCODE_DEL));\n";
            default -> comment + "        onView(isRoot()).perform(pressKey(" + code + "));\n";
        };
    }

    private static String describe(JSONObject s) {
        String type = s.optString("type");
        return switch (type) {
            case "tap" -> String.format(Locale.US, "Tap at %d%%, %d%%", pct(s, "x"), pct(s, "y"));
            case "long_press" -> String.format(Locale.US, "Long press at %d%%, %d%%", pct(s, "x"), pct(s, "y"));
            case "swipe" -> String.format(Locale.US, "Swipe %d%%,%d%% -> %d%%,%d%%", pct(s, "x1"), pct(s, "y1"), pct(s, "x2"), pct(s, "y2"));
            case "scroll" -> String.format(Locale.US, "Scroll %d at %d%%, %d%%", s.optInt("v"), pct(s, "x"), pct(s, "y"));
            case "text" -> "Type \"" + s.optString("text") + "\"";
            case "key" -> "Key " + s.optString("name", String.valueOf(s.optInt("code")));
            case "assert_text" -> (s.optBoolean("regex") ? "Check pattern /" : "Check text \"") + s.optString("text")
                    + (s.optBoolean("regex") ? "/" : "\"");
            case "wait" -> "Wait " + s.optInt("ms") + " ms";
            default -> type;
        };
    }

    private static int pct(JSONObject s, String key) {
        return (int) Math.round(s.optDouble(key) * 100);
    }

    private static double clamp(double v) {
        return Math.max(0.01, Math.min(0.99, v));
    }

    private static String num(double v) {
        if (Double.isNaN(v)) v = 0.5;
        return String.format(Locale.US, "%.4ff", v);
    }

    /** A Java string literal. */
    static String literal(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20 || ch > 0x7e) sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
                    else sb.append(ch);
                }
            }
        }
        return sb.append('"').toString();
    }

    /** Text safe inside a line comment (no unicode escapes that javac would decode, no line breaks). */
    private static String comment(String s) {
        return s.replace("\\u", "\\ u").replace('\n', ' ').replace('\r', ' ').replace("*/", "* /");
    }

    private static final String TEMPLATE = """
            package $PACKAGE$;

            import static androidx.test.espresso.Espresso.onView;
            import static androidx.test.espresso.action.ViewActions.pressKey;
            import static androidx.test.espresso.action.ViewActions.typeTextIntoFocusedView;
            import static androidx.test.espresso.assertion.ViewAssertions.matches;
            import static androidx.test.espresso.matcher.ViewMatchers.hasFocus;
            import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
            import static androidx.test.espresso.matcher.ViewMatchers.isRoot;
            import static androidx.test.espresso.matcher.ViewMatchers.supportsInputMethods;
            import static androidx.test.espresso.matcher.ViewMatchers.withText;
            import static org.hamcrest.CoreMatchers.allOf;

            import android.os.SystemClock;
            import android.util.DisplayMetrics;
            import android.view.InputDevice;
            import android.view.KeyEvent;
            import android.view.MotionEvent;
            import android.view.View;
            import android.view.WindowManager;

            import androidx.test.espresso.AmbiguousViewMatcherException;
            import androidx.test.espresso.Espresso;
            import androidx.test.espresso.ViewAction;
            import androidx.test.espresso.action.CoordinatesProvider;
            import androidx.test.espresso.action.GeneralClickAction;
            import androidx.test.espresso.action.GeneralSwipeAction;
            import androidx.test.espresso.action.Press;
            import androidx.test.espresso.action.Swipe;
            import androidx.test.espresso.action.Tap;
            import androidx.test.ext.junit.rules.ActivityScenarioRule;
            import androidx.test.ext.junit.runners.AndroidJUnit4;

            import org.hamcrest.Description;
            import org.hamcrest.Matcher;
            import org.hamcrest.TypeSafeMatcher;
            import org.junit.Rule;
            import org.junit.Test;
            import org.junit.runner.RunWith;

            /**
             * Espresso test converted from the UI test recording "$NAME$"$SCREEN$.
             * Taps and swipes use screen positions like the recording; for sturdier tests replace them with
             * onView(withId(R.id.…)).perform(click()).
             */
            @RunWith(AndroidJUnit4.class)
            public class $CLASS$ {

                @Rule
                public ActivityScenarioRule<MainActivity> rule = new ActivityScenarioRule<>(MainActivity.class);

                @Test
                public void $METHOD$() {
            $STEPS$    }

                // ---- helpers for the recorded steps

                /** A point given relative to the screen (0..1), in screen pixels. */
                private static CoordinatesProvider at(float x, float y) {
                    return view -> {
                        DisplayMetrics metrics = new DisplayMetrics();
                        WindowManager wm = (WindowManager) view.getContext().getSystemService(android.content.Context.WINDOW_SERVICE);
                        wm.getDefaultDisplay().getRealMetrics(metrics);
                        return new float[]{x * metrics.widthPixels, y * metrics.heightPixels};
                    };
                }

                private static ViewAction tapAt(float x, float y, Tap tap) {
                    return new GeneralClickAction(tap, at(x, y), Press.FINGER, InputDevice.SOURCE_UNKNOWN, MotionEvent.BUTTON_PRIMARY);
                }

                private static ViewAction swipe(float x1, float y1, float x2, float y2) {
                    return new GeneralSwipeAction(Swipe.SLOW, at(x1, y1), at(x2, y2), Press.FINGER);
                }

                private static void pause(long ms) {
                    SystemClock.sleep(ms);
                }

                /** Fails unless the text (or a text matching the pattern) is on the screen within the timeout. */
                private static void waitForText(String text, boolean regex, long timeoutMs) {
                    long end = SystemClock.uptimeMillis() + timeoutMs;
                    while (true) {
                        try {
                            onView(allOf(regex ? withText(matching(text)) : withText(text), isDisplayed())).check(matches(isDisplayed()));
                            return;
                        } catch (AmbiguousViewMatcherException found) {
                            return; // it's on the screen more than once
                        } catch (RuntimeException | AssertionError notYet) {
                            if (SystemClock.uptimeMillis() > end) throw notYet;
                            SystemClock.sleep(250);
                        }
                    }
                }

                private static Matcher<String> matching(String pattern) {
                    return new TypeSafeMatcher<String>() {
                        @Override
                        protected boolean matchesSafely(String s) {
                            return java.util.regex.Pattern.compile(pattern).matcher(s).find();
                        }

                        @Override
                        public void describeTo(Description description) {
                            description.appendText("text matching /" + pattern + "/");
                        }
                    };
                }
            }
            """;
}
