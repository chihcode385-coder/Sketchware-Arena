package pro.sketchware.ai;

import android.graphics.Bitmap;
import android.graphics.Canvas;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.caverock.androidsvg.SVG;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import mod.bobur.VectorDrawableParser;

/**
 * "AI Create" without an image model: the chat AI draws the icon as code – SVG or an Android vector drawable (XML) –
 * and the app renders it (AndroidSVG; vector XML is converted to SVG first). Works with every chat provider, also
 * ones without an image API (or without an image API key).
 */
public final class AiVectorIcon {

    public static final String SVG_FORMAT = "SVG";
    public static final String XML_FORMAT = "XML";
    private static final int ATTEMPTS = 3;

    private AiVectorIcon() {
    }

    private static final String SYSTEM = """
            You are an icon designer who draws with code. Reply with the code of ONE image only – no explanation, \
            no markdown fences. Use only shapes: path, rect, circle, ellipse, polygon, polyline, line, g, defs, \
            linearGradient, radialGradient (SVG) or path, group, clip-path (vector XML). No text or fonts unless \
            asked, no embedded images, no filters, no CSS, no scripts, no animations. Make it polished: a clear \
            silhouette, 2–5 harmonious colors, gentle gradients or a soft shadow shape are welcome, balanced \
            proportions, crisp geometry with smooth curves.""";

    /** The request for the AI. */
    static String prompt(String description, boolean drawable, String format) {
        StringBuilder sb = new StringBuilder();
        sb.append(drawable ? "Draw an image for use inside a mobile app: " : "Draw an app launcher icon: ")
                .append(description).append(".\n");
        if (XML_FORMAT.equals(format)) {
            sb.append("Format: an Android VectorDrawable XML: <vector xmlns:android=\"http://schemas.android.com/apk/res/android\" "
                    + "android:width=\"512dp\" android:height=\"512dp\" android:viewportWidth=\"512\" "
                    + "android:viewportHeight=\"512\"> with <path android:fillColor=\"#RRGGBB\" android:pathData=\"…\"/> "
                    + "elements (solid colors, #AARRGGBB for transparency).\n");
        } else {
            sb.append("Format: SVG: <svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 512 512\" width=\"512\" "
                    + "height=\"512\">…</svg>.\n");
        }
        if (drawable) {
            sb.append("Transparent background (no background shape), the subject centered and filling most of the "
                    + "512×512 canvas.");
        } else {
            sb.append("A background (solid color or gradient) that fills the WHOLE 512×512 square – no rounded "
                    + "corners, no border, the launcher masks the shape. One bold, simple subject centered on it, "
                    + "about 60% of the size, flat modern style like the icons of popular apps.");
        }
        return sb.toString();
    }

    /**
     * Asks the chat AI for the drawing and renders it; a drawing that can't be rendered goes back to the AI with the
     * error (a few times). Blocking: not on the main thread.
     */
    @NonNull
    public static Bitmap generate(@NonNull AiClient client, @NonNull String description, boolean drawable,
                                  @NonNull String format, int size, @Nullable Consumer<String> status) throws Exception {
        List<AiClient.Message> messages = new ArrayList<>();
        messages.add(AiClient.Message.user(prompt(description, drawable, format)));
        Exception last = null;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            if (attempt > 0 && status != null) status.accept("🔧 " + (last == null ? "" : last.getMessage()));
            String answer = client.chat(SYSTEM, messages);
            try {
                return render(extract(answer), size);
            } catch (Exception e) {
                last = e;
                messages.add(AiClient.Message.assistant(answer.length() > 20000 ? answer.substring(0, 20000) : answer));
                messages.add(AiClient.Message.user("The drawing can't be shown: " + e.getMessage()
                        + ". Return the corrected, complete " + format + " code only."));
            }
        }
        throw last == null ? new Exception("no drawing") : last;
    }

    /** The SVG / vector XML in the AI's answer. */
    @NonNull
    static String extract(String answer) throws Exception {
        String text = answer.replace("```svg", "").replace("```xml", "").replace("```", "");
        String lower = text.toLowerCase(Locale.ROOT);
        int start = lower.indexOf("<svg");
        int end = lower.lastIndexOf("</svg>");
        if (start >= 0 && end > start) return text.substring(start, end + 6);
        start = lower.indexOf("<vector");
        end = lower.lastIndexOf("</vector>");
        if (start >= 0 && end > start) return text.substring(start, end + 9);
        throw new Exception("the answer has no <svg> or <vector> code");
    }

    /** SVG or Android vector XML → a size×size bitmap. */
    @NonNull
    public static Bitmap render(@NonNull String code, int size) throws Exception {
        String svgText = code.contains("<vector") && !code.contains("<svg") ? new VectorDrawableParser(code).toSvg() : code;
        SVG svg;
        try {
            svg = SVG.getFromString(svgText);
        } catch (Exception e) {
            throw new Exception("invalid " + (svgText == code ? "SVG" : "vector XML") + ": " + e.getMessage());
        }
        if (svg.getDocumentViewBox() == null) {
            float w = svg.getDocumentWidth();
            float h = svg.getDocumentHeight();
            svg.setDocumentViewBox(0, 0, w > 0 ? w : 512, h > 0 ? h : 512);
        }
        svg.setDocumentWidth(size);
        svg.setDocumentHeight(size);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        svg.renderToCanvas(new Canvas(bitmap));
        if (isEmpty(bitmap)) {
            bitmap.recycle();
            throw new Exception("the drawing is empty (nothing visible inside the viewBox)");
        }
        return bitmap;
    }

    private static boolean isEmpty(Bitmap bitmap) {
        int step = Math.max(1, bitmap.getWidth() / 32);
        for (int y = 0; y < bitmap.getHeight(); y += step) {
            for (int x = 0; x < bitmap.getWidth(); x += step) {
                if ((bitmap.getPixel(x, y) >>> 24) != 0) return false;
            }
        }
        return true;
    }
}
