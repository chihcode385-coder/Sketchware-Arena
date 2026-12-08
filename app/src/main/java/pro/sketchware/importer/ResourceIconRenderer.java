package pro.sketchware.importer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

import androidx.core.graphics.PathParser;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders the launcher icon of an imported Android project to a bitmap. Supports PNG/WebP/JPG
 * drawables and mipmaps, adaptive icons (mipmap-anydpi-v26), vector drawables, layer-lists,
 * &lt;bitmap&gt;, &lt;inset&gt; and color resources.
 */
public class ResourceIconRenderer {

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final int SIZE = 432;

    private final File resDir;
    private int depth;

    public ResourceIconRenderer(File resDir) {
        this.resDir = resDir;
    }

    /** @param reference e.g. "@mipmap/ic_launcher" */
    public Bitmap render(String reference) {
        if (resDir == null || reference == null || !reference.startsWith("@") || !reference.contains("/")) return null;
        Bitmap bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Boolean adaptive = drawReference(canvas, reference, new RectF(0, 0, SIZE, SIZE), true);
        if (adaptive == null) return null;
        if (adaptive) {
            // Legacy launchers show the inner 72dp of the 108dp adaptive icon layers
            int inset = SIZE / 6;
            return Bitmap.createScaledBitmap(Bitmap.createBitmap(bitmap, inset, inset, SIZE - 2 * inset, SIZE - 2 * inset),
                    192, 192, true);
        }
        return Bitmap.createScaledBitmap(bitmap, 192, 192, true);
    }

    /**
     * Draws a resource reference into bounds.
     *
     * @return null if nothing could be drawn, true if it was an adaptive icon
     */
    private Boolean drawReference(Canvas canvas, String reference, RectF bounds, boolean top) {
        if (depth > 8) return null;
        if (reference.startsWith("#")) {
            Integer color = AndroidProjectScanner.parseColor(reference);
            if (color == null) return null;
            Paint p = new Paint();
            p.setColor(color);
            canvas.drawRect(bounds, p);
            return false;
        }
        if (!reference.startsWith("@") || !reference.contains("/")) return null;
        String type = reference.substring(1, reference.indexOf('/'));
        String name = reference.substring(reference.indexOf('/') + 1);
        if (type.startsWith("android:")) return null;
        if (type.equals("color")) {
            Integer color = resolveColor(reference);
            if (color == null) return null;
            Paint p = new Paint();
            p.setColor(color);
            canvas.drawRect(bounds, p);
            return false;
        }
        File[] dirs = resDir.listFiles(File::isDirectory);
        if (dirs == null) return null;
        File bestBitmap = null;
        int bestDensity = -1;
        File xml = null;
        int xmlScore = -1;
        for (File dir : dirs) {
            String dirName = dir.getName();
            if (!dirName.equals(type) && !dirName.startsWith(type + "-")) continue;
            for (String ext : new String[]{".png", ".webp", ".jpg", ".jpeg"}) {
                File f = new File(dir, name + ext);
                if (f.isFile() && density(dirName) > bestDensity) {
                    bestBitmap = f;
                    bestDensity = density(dirName);
                }
            }
            File x = new File(dir, name + ".xml");
            if (x.isFile()) {
                // Prefer anydpi-v26 (adaptive) over the plain folder
                int score = dirName.contains("anydpi") ? 3 : dirName.contains("-v") ? 2 : 1;
                if (score > xmlScore) {
                    xml = x;
                    xmlScore = score;
                }
            }
        }
        depth++;
        try {
            if (xml != null) {
                Boolean drawn = drawXml(canvas, xml, bounds, top);
                if (drawn != null) return drawn;
            }
            if (bestBitmap != null) {
                Bitmap b = BitmapFactory.decodeFile(bestBitmap.getAbsolutePath());
                if (b == null) return null;
                Rect src = new Rect(0, 0, b.getWidth(), b.getHeight());
                if (bestBitmap.getName().endsWith(".9.png")) src.inset(1, 1);
                canvas.drawBitmap(b, src, bounds, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
                return false;
            }
            return null;
        } finally {
            depth--;
        }
    }

    private Boolean drawXml(Canvas canvas, File file, RectF bounds, boolean top) {
        Element root;
        try {
            Document doc = AndroidProjectScanner.parseXml(file);
            root = doc.getDocumentElement();
        } catch (Exception e) {
            return null;
        }
        String tag = root.getTagName();
        switch (tag) {
            case "adaptive-icon" -> {
                boolean drawn = false;
                for (String layer : new String[]{"background", "foreground", "monochrome"}) {
                    if (layer.equals("monochrome") && drawn) break;
                    Element e = firstChild(root, layer);
                    if (e == null) continue;
                    if (drawLayer(canvas, e, bounds)) drawn = true;
                }
                return drawn ? Boolean.TRUE : null;
            }
            case "vector" -> {
                return drawVector(canvas, root, bounds) ? Boolean.FALSE : null;
            }
            case "layer-list" -> {
                boolean drawn = false;
                for (Element item : children(root, "item")) {
                    RectF b = new RectF(bounds);
                    float scale = bounds.width() / 108f;
                    b.left += dimen(attr(item, "left")) * scale;
                    b.top += dimen(attr(item, "top")) * scale;
                    b.right -= dimen(attr(item, "right")) * scale;
                    b.bottom -= dimen(attr(item, "bottom")) * scale;
                    if (drawLayer(canvas, item, b)) drawn = true;
                }
                return drawn ? Boolean.FALSE : null;
            }
            case "inset" -> {
                RectF b = new RectF(bounds);
                String all = attr(root, "inset");
                float w = bounds.width();
                b.left += insetValue(attr(root, "insetLeft").isEmpty() ? all : attr(root, "insetLeft"), w);
                b.top += insetValue(attr(root, "insetTop").isEmpty() ? all : attr(root, "insetTop"), w);
                b.right -= insetValue(attr(root, "insetRight").isEmpty() ? all : attr(root, "insetRight"), w);
                b.bottom -= insetValue(attr(root, "insetBottom").isEmpty() ? all : attr(root, "insetBottom"), w);
                return drawLayer(canvas, root, b) ? Boolean.FALSE : null;
            }
            case "bitmap" -> {
                String src = attr(root, "src");
                return src.isEmpty() ? null : drawReference(canvas, src, bounds, false) == null ? null : Boolean.FALSE;
            }
            case "shape" -> {
                Element solid = firstChild(root, "solid");
                if (solid == null) return null;
                Integer color = resolveColor(attr(solid, "color"));
                if (color == null) return null;
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(color);
                if ("oval".equals(attr(root, "shape"))) canvas.drawOval(bounds, p);
                else canvas.drawRect(bounds, p);
                return false;
            }
            default -> {
                return null;
            }
        }
    }

    /** A layer (adaptive icon background/foreground, layer-list item, inset): android:drawable or a child drawable. */
    private boolean drawLayer(Canvas canvas, Element e, RectF bounds) {
        String drawable = attr(e, "drawable");
        if (!drawable.isEmpty()) {
            return drawReference(canvas, drawable, bounds, false) != null;
        }
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element child)) continue;
            if (child.getTagName().equals("vector")) return drawVector(canvas, child, bounds);
            if (child.getTagName().equals("bitmap") && !attr(child, "src").isEmpty()) {
                return drawReference(canvas, attr(child, "src"), bounds, false) != null;
            }
            if (child.getTagName().equals("inset")) {
                RectF b = new RectF(bounds);
                float v = insetValue(attr(child, "inset"), bounds.width());
                b.inset(v, v);
                return drawLayer(canvas, child, b);
            }
            if (child.getTagName().equals("shape")) {
                Element solid = firstChild(child, "solid");
                Integer color = solid == null ? null : resolveColor(attr(solid, "color"));
                if (color == null) return false;
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(color);
                canvas.drawRect(bounds, p);
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ vectors

    private boolean drawVector(Canvas canvas, Element vector, RectF bounds) {
        float vw = parseFloat(attr(vector, "viewportWidth"), 0);
        float vh = parseFloat(attr(vector, "viewportHeight"), 0);
        if (vw <= 0 || vh <= 0) return false;
        canvas.save();
        canvas.clipRect(bounds);
        canvas.translate(bounds.left, bounds.top);
        canvas.scale(bounds.width() / vw, bounds.height() / vh);
        float alpha = parseFloat(attr(vector, "alpha"), 1f);
        Integer tint = resolveColor(attr(vector, "tint"));
        int[] counter = {0};
        drawGroup(canvas, vector, alpha, tint, counter);
        canvas.restore();
        return counter[0] > 0;
    }

    private void drawGroup(Canvas canvas, Element group, float alpha, Integer tint, int[] counter) {
        for (Node n = group.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e)) continue;
            switch (e.getTagName()) {
                case "group" -> {
                    canvas.save();
                    float px = parseFloat(attr(e, "pivotX"), 0);
                    float py = parseFloat(attr(e, "pivotY"), 0);
                    Matrix matrix = new Matrix();
                    matrix.postTranslate(-px, -py);
                    matrix.postScale(parseFloat(attr(e, "scaleX"), 1), parseFloat(attr(e, "scaleY"), 1));
                    matrix.postRotate(parseFloat(attr(e, "rotation"), 0), 0, 0);
                    matrix.postTranslate(parseFloat(attr(e, "translateX"), 0) + px, parseFloat(attr(e, "translateY"), 0) + py);
                    canvas.concat(matrix);
                    drawGroup(canvas, e, alpha, tint, counter);
                    canvas.restore();
                }
                case "clip-path" -> {
                    Path clip = path(attr(e, "pathData"));
                    if (clip != null) canvas.clipPath(clip);
                }
                case "path" -> {
                    Path path = path(attr(e, "pathData"));
                    if (path == null) continue;
                    if ("evenOdd".equals(attr(e, "fillType"))) path.setFillType(Path.FillType.EVEN_ODD);
                    Paint fill = paintFor(e, "fillColor", alpha * parseFloat(attr(e, "fillAlpha"), 1f), tint);
                    if (fill != null) {
                        fill.setStyle(Paint.Style.FILL);
                        canvas.drawPath(path, fill);
                        counter[0]++;
                    }
                    float strokeWidth = parseFloat(attr(e, "strokeWidth"), 0);
                    if (strokeWidth > 0) {
                        Paint stroke = paintFor(e, "strokeColor", alpha * parseFloat(attr(e, "strokeAlpha"), 1f), tint);
                        if (stroke != null) {
                            stroke.setStyle(Paint.Style.STROKE);
                            stroke.setStrokeWidth(strokeWidth);
                            String cap = attr(e, "strokeLineCap");
                            if (cap.equals("round")) stroke.setStrokeCap(Paint.Cap.ROUND);
                            else if (cap.equals("square")) stroke.setStrokeCap(Paint.Cap.SQUARE);
                            String join = attr(e, "strokeLineJoin");
                            if (join.equals("round")) stroke.setStrokeJoin(Paint.Join.ROUND);
                            else if (join.equals("bevel")) stroke.setStrokeJoin(Paint.Join.BEVEL);
                            canvas.drawPath(path, stroke);
                            counter[0]++;
                        }
                    }
                }
                default -> {
                }
            }
        }
    }

    private Paint paintFor(Element pathElement, String attribute, float alpha, Integer tint) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        String value = attr(pathElement, attribute);
        Integer color = null;
        if (!value.isEmpty()) {
            color = resolveColor(value);
            if (color == null && value.startsWith("@drawable/")) {
                Shader shader = gradientFromFile(value.substring("@drawable/".length()));
                if (shader != null) {
                    paint.setShader(shader);
                    paint.setAlpha((int) (255 * alpha));
                    return paint;
                }
            }
        } else {
            // <aapt:attr name="android:fillColor"><gradient .../></aapt:attr>
            for (Node n = pathElement.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e && e.getLocalName() != null && e.getLocalName().equals("attr")
                        && e.getAttribute("name").endsWith(attribute)) {
                    Element gradient = firstChild(e, "gradient");
                    if (gradient != null) {
                        Shader shader = gradient(gradient);
                        if (shader != null) {
                            paint.setShader(shader);
                            paint.setAlpha((int) (255 * alpha));
                            return paint;
                        }
                    }
                }
            }
        }
        if (color == null) return null;
        if (tint != null) color = (color & 0xFF000000) | (tint & 0x00FFFFFF);
        int a = (int) (((color >>> 24) & 0xFF) * alpha);
        if (a == 0) return null;
        paint.setColor((color & 0x00FFFFFF) | (a << 24));
        return paint;
    }

    private Shader gradientFromFile(String name) {
        File[] dirs = resDir.listFiles(File::isDirectory);
        if (dirs == null) return null;
        for (File dir : dirs) {
            if (!dir.getName().startsWith("drawable")) continue;
            File f = new File(dir, name + ".xml");
            if (!f.isFile()) continue;
            try {
                Element root = AndroidProjectScanner.parseXml(f).getDocumentElement();
                if (root.getTagName().equals("gradient")) return gradient(root);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private Shader gradient(Element g) {
        List<Integer> colors = new ArrayList<>();
        List<Float> offsets = new ArrayList<>();
        for (Element item : children(g, "item")) {
            Integer c = resolveColor(attr(item, "color"));
            if (c == null) continue;
            colors.add(c);
            offsets.add(parseFloat(attr(item, "offset"), colors.size() - 1));
        }
        if (colors.isEmpty()) {
            for (String key : new String[]{"startColor", "centerColor", "endColor"}) {
                Integer c = resolveColor(attr(g, key));
                if (c != null) colors.add(c);
            }
            offsets = null;
        }
        if (colors.size() < 2) return null;
        int[] colorArray = new int[colors.size()];
        for (int i = 0; i < colorArray.length; i++) colorArray[i] = colors.get(i);
        float[] offsetArray = null;
        if (offsets != null) {
            offsetArray = new float[offsets.size()];
            for (int i = 0; i < offsetArray.length; i++) offsetArray[i] = offsets.get(i);
        }
        if ("radial".equals(attr(g, "type"))) {
            float radius = parseFloat(attr(g, "gradientRadius"), 0);
            if (radius <= 0) return null;
            return new RadialGradient(parseFloat(attr(g, "centerX"), 0), parseFloat(attr(g, "centerY"), 0),
                    radius, colorArray, offsetArray, Shader.TileMode.CLAMP);
        }
        return new LinearGradient(parseFloat(attr(g, "startX"), 0), parseFloat(attr(g, "startY"), 0),
                parseFloat(attr(g, "endX"), 0), parseFloat(attr(g, "endY"), 0), colorArray, offsetArray, Shader.TileMode.CLAMP);
    }

    private static Path path(String data) {
        if (data == null || data.isEmpty()) return null;
        try {
            return PathParser.createPathFromPathData(data);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ values

    private Integer resolveColor(String value) {
        if (value == null || value.isEmpty()) return null;
        if (value.startsWith("#")) return AndroidProjectScanner.parseColor(value);
        if (value.startsWith("@android:color/")) {
            return switch (value.substring("@android:color/".length())) {
                case "white" -> 0xFFFFFFFF;
                case "black" -> 0xFF000000;
                case "transparent" -> 0;
                default -> null;
            };
        }
        if (value.startsWith("@color/")) {
            String name = value.substring("@color/".length());
            Integer color = AndroidProjectScanner.findColorResource(resDir, name);
            if (color != null) return color;
            // values/colors.xml entries pointing to other colors
            String raw = findRawColor(name);
            if (raw != null && !raw.equals(value) && depth < 8) {
                depth++;
                try {
                    return resolveColor(raw);
                } finally {
                    depth--;
                }
            }
        }
        return null;
    }

    private String findRawColor(String name) {
        File values = new File(resDir, "values");
        File[] files = values.listFiles((d, n) -> n.endsWith(".xml"));
        if (files == null) return null;
        for (File f : files) {
            try {
                NodeList colors = AndroidProjectScanner.parseXml(f).getElementsByTagName("color");
                for (int i = 0; i < colors.getLength(); i++) {
                    Element e = (Element) colors.item(i);
                    if (name.equals(e.getAttribute("name"))) return e.getTextContent().trim();
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static float dimen(String value) {
        if (value == null || value.isEmpty()) return 0;
        return parseFloat(value.replaceAll("[a-z]+$", ""), 0);
    }

    private static float insetValue(String value, float size) {
        if (value == null || value.isEmpty()) return 0;
        if (value.endsWith("%")) return size * parseFloat(value.substring(0, value.length() - 1), 0) / 100f;
        return dimen(value) * size / 108f;
    }

    private static float parseFloat(String value, float fallback) {
        if (value == null || value.isEmpty()) return fallback;
        try {
            return Float.parseFloat(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int density(String dirName) {
        if (dirName.contains("xxxhdpi")) return 6;
        if (dirName.contains("xxhdpi")) return 5;
        if (dirName.contains("xhdpi")) return 4;
        if (dirName.contains("hdpi")) return 3;
        if (dirName.contains("mdpi")) return 2;
        if (dirName.contains("nodpi")) return 1;
        return 1;
    }

    private static String attr(Element e, String name) {
        String v = e.getAttributeNS(ANDROID_NS, name);
        if (v == null || v.isEmpty()) v = e.getAttribute("android:" + name);
        return v == null ? "" : v.trim();
    }

    private static Element firstChild(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && (tag.equals(e.getTagName()) || tag.equals(e.getLocalName()))) return e;
        }
        return null;
    }

    private static List<Element> children(Element parent, String tag) {
        List<Element> out = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && (tag.equals(e.getTagName()) || tag.equals(e.getLocalName()))) out.add(e);
        }
        return out;
    }
}
