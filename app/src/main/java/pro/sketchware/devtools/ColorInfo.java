package pro.sketchware.devtools;

import android.graphics.Color;

import java.util.Locale;

/** Sketchware Arena — a picked color in the formats a developer pastes (Dev Tools → Measure &amp; colors). */
final class ColorInfo {

    private ColorInfo() {
    }

    /** #RRGGBB */
    static String hex(int c) {
        return String.format(Locale.ROOT, "#%06X", c & 0xFFFFFF);
    }

    /** #AARRGGBB (Android XML / Color.parseColor) */
    static String argb(int c) {
        return String.format(Locale.ROOT, "#%08X", c);
    }

    static String rgb(int c) {
        return "rgb(" + Color.red(c) + ", " + Color.green(c) + ", " + Color.blue(c) + ")";
    }

    static String hsl(int c) {
        float r = Color.red(c) / 255f, g = Color.green(c) / 255f, b = Color.blue(c) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float l = (max + min) / 2, h = 0, s = 0;
        if (max != min) {
            float delta = max - min;
            s = l > 0.5f ? delta / (2 - max - min) : delta / (max + min);
            if (max == r) h = (g - b) / delta + (g < b ? 6 : 0);
            else if (max == g) h = (b - r) / delta + 2;
            else h = (r - g) / delta + 4;
            h *= 60;
        }
        return String.format(Locale.ROOT, "hsl(%d, %d%%, %d%%)", Math.round(h), Math.round(s * 100), Math.round(l * 100));
    }

    /** 0xFFRRGGBB as Java / Kotlin code */
    static String code(int c) {
        return String.format(Locale.ROOT, "0xFF%06X", c & 0xFFFFFF);
    }

    private static double channel(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static double relativeLuminance(int c) {
        return 0.2126 * channel(Color.red(c)) + 0.7152 * channel(Color.green(c)) + 0.0722 * channel(Color.blue(c));
    }

    /** WCAG contrast ratio (1 … 21). */
    static double contrast(int a, int b) {
        double la = relativeLuminance(a), lb = relativeLuminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** "4.5:1 ✓ AA" style verdict for normal text. */
    static String contrastText(int a, int b) {
        double ratio = contrast(a, b);
        String verdict = ratio >= 7 ? "AAA" : ratio >= 4.5 ? "AA" : ratio >= 3 ? "AA large text" : "fail";
        return String.format(Locale.ROOT, "%.2f:1 · %s", ratio, verdict);
    }
}
