package pro.sketchware.importer;

import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/**
 * Converts an Android Studio layout XML into XML that Sketchware's Designer can load
 * (see {@code ViewBeanParser}): Data Binding wrappers, {@code <merge>}, {@code tools:} attributes,
 * ConstraintLayout / MotionLayout (→ RelativeLayout with the equivalent rules), fragments,
 * and resource references from the original project ({@code @string}, {@code @color}, {@code @dimen}).
 * Pure Java (DOM): runs on the JVM too.
 */
public final class LayoutXmlConverter {

    public static final class Result {
        public final String xml;
        public final List<String> warnings;
        public final Set<String> missingDrawables;
        public final int views;

        Result(String xml, List<String> warnings, Set<String> missingDrawables, int views) {
            this.xml = xml;
            this.warnings = warnings;
            this.missingDrawables = missingDrawables;
            this.views = views;
        }
    }

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final String APP_NS = "http://schemas.android.com/apk/res-auto";
    private static final Set<String> CONSTRAINT_HELPERS = new java.util.HashSet<>(java.util.Arrays.asList("Guideline", "Barrier",
            "Group", "Placeholder", "Flow", "Layer", "ReactiveGuide", "MockView", "MotionEffect"));
    private static final Pattern REF = Pattern.compile("^@(\\+?)([a-z]+)/([A-Za-z0-9_.]+)$");

    private final Map<String, String> strings = new HashMap<>();
    private final Map<String, String> colors = new HashMap<>();
    private final Map<String, String> dimens = new HashMap<>();
    private final Set<String> knownDrawables = new LinkedHashSet<>();
    private final List<String> warnings = new ArrayList<>();
    private final Set<String> missingDrawables = new LinkedHashSet<>();
    private final Set<String> warnedTags = new LinkedHashSet<>();
    private boolean inlineStrings = true;
    private int views;

    /** Values of the original project, read from the {@code res} folder next to {@code layoutFile}, if any. */
    public LayoutXmlConverter useResourcesOf(File layoutFile) {
        File layoutDir = layoutFile.getAbsoluteFile().getParentFile();
        File res = layoutDir == null ? null : layoutDir.getParentFile();
        if (res == null || layoutDir.getName() == null || !layoutDir.getName().startsWith("layout")) return this;
        File[] dirs = res.listFiles(File::isDirectory);
        if (dirs == null) return this;
        for (File dir : dirs) {
            String name = dir.getName();
            if (name.equals("values")) {
                File[] files = dir.listFiles((d, n) -> n.endsWith(".xml"));
                if (files != null) for (File f : files) readValues(f);
            } else if (name.startsWith("drawable") || name.startsWith("mipmap")) {
                File[] files = dir.listFiles(File::isFile);
                if (files != null) {
                    for (File f : files) {
                        String n = f.getName();
                        knownDrawables.add(n.contains(".") ? n.substring(0, n.indexOf('.')) : n);
                    }
                }
            }
        }
        return this;
    }

    /** Keep {@code @string/x} references instead of inlining the text (the target project has the strings). */
    public LayoutXmlConverter keepStringReferences() {
        inlineStrings = false;
        return this;
    }

    /** Drawables that exist in the target project: references to them aren't reported as missing. */
    public LayoutXmlConverter withProjectDrawables(Set<String> names) {
        knownDrawables.addAll(names);
        return this;
    }

    private void readValues(File file) {
        try {
            Document doc = parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            NodeList items = doc.getDocumentElement().getChildNodes();
            for (int i = 0; i < items.getLength(); i++) {
                if (!(items.item(i) instanceof Element e)) continue;
                String name = e.getAttribute("name");
                if (name.isEmpty()) continue;
                String value = e.getTextContent() == null ? "" : e.getTextContent().trim();
                switch (e.getTagName()) {
                    case "string" -> strings.put(name, unescapeAndroid(value));
                    case "color" -> colors.put(name, value);
                    case "dimen" -> dimens.put(name, value);
                    default -> {
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static String unescapeAndroid(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        return s.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("\\@", "@").replace("\\?", "?");
    }

    // ------------------------------------------------------------------ convert

    public Result convert(String xml) throws Exception {
        return convert(xml, false);
    }

    /** The parser skips the XML root. Keep the original root (and its ID) as a real Designer view. */
    public Result convertForDesigner(String xml) throws Exception {
        return convert(xml, true);
    }

    private Result convert(String xml, boolean designer) throws Exception {
        Document doc = parse(xml);
        Element root = doc.getDocumentElement();

        /* Data Binding: <layout><data/>VIEW</layout> */
        if (root.getTagName().equals("layout")) {
            Element content = null;
            for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e && !e.getTagName().equals("data")) {
                    content = e;
                    break;
                }
            }
            if (content == null) throw new IllegalArgumentException("The <layout> has no view");
            copyNamespaces(root, content);
            doc.removeChild(root);
            doc.appendChild(content);
            root = content;
            warnings.add("Data Binding expressions (@{…}) were removed; set those values with blocks.");
        }
        if (root.getTagName().equals("merge")) {
            root = rename(doc, root, "LinearLayout");
            root.setAttribute("android:orientation", "vertical");
            warnings.add("<merge> became a vertical LinearLayout.");
        }

        root = convertElement(doc, root, true);
        if (!root.hasAttribute("android:layout_width")) root.setAttribute("android:layout_width", "match_parent");
        if (!root.hasAttribute("android:layout_height")) root.setAttribute("android:layout_height", "match_parent");
        root.setAttribute("xmlns:android", ANDROID_NS);
        root.setAttribute("xmlns:app", APP_NS);
        root.removeAttribute("xmlns:tools");
        if (!missingDrawables.isEmpty()) {
            warnings.add("Add these images in Image Manager (or the references stay as they are): "
                    + String.join(", ", missingDrawables));
        }
        if (designer) {
            wrapRoot(doc);
            views++; // The original XML root is now a regular ViewBean, not the skipped wrapper.
        }
        return new Result(serialize(doc), warnings, missingDrawables, views);
    }

    /** Used by the importer's lossless-original fallback as well as converted layouts. */
    static String wrapForDesigner(String xml) throws Exception {
        Document doc = parse(xml);
        wrapRoot(doc);
        return serialize(doc);
    }

    private static void wrapRoot(Document doc) {
        Element content = doc.getDocumentElement();
        Element wrapper = doc.createElement("FrameLayout");
        copyNamespaces(content, wrapper);
        wrapper.setAttribute("xmlns:android", ANDROID_NS);
        wrapper.setAttribute("android:layout_width", "match_parent");
        wrapper.setAttribute("android:layout_height", "match_parent");
        doc.replaceChild(wrapper, content);
        wrapper.appendChild(content);
    }

    private Element convertElement(Document doc, Element element, boolean isRoot) {
        String tag = element.getTagName();
        String simple = tag.contains(".") ? tag.substring(tag.lastIndexOf('.') + 1) : tag;
        if (!isRoot) views++;

        boolean constraint = simple.equals("ConstraintLayout") || simple.equals("MotionLayout");
        if (constraint) {
            element = rename(doc, element, "RelativeLayout");
            if (warnedTags.add("ConstraintLayout")) {
                warnings.add(simple + " became a RelativeLayout: constraints were translated to RelativeLayout rules"
                        + " (chains, biases and ratios aren't supported).");
            }
        } else if (simple.equals("fragment") || simple.equals("FragmentContainerView")) {
            String name = element.getAttribute("android:name");
            element = rename(doc, element, "FrameLayout");
            element.removeAttribute("android:name");
            element.removeAttribute("app:navGraph");
            element.removeAttribute("app:defaultNavHost");
            warnings.add("The fragment " + (name.isEmpty() ? "" : name + " ") + "became an empty FrameLayout.");
        } else if (simple.equals("ImageFilterView") || simple.equals("ImageFilterButton")) {
            element = rename(doc, element, simple.equals("ImageFilterView") ? "ImageView" : "ImageButton");
        } else if (simple.equals("view") && element.hasAttribute("class")) {
            String cls = element.getAttribute("class");
            element.removeAttribute("class");
            element = rename(doc, element, cls);
        } else if (simple.equals("requestFocus") || simple.equals("tag")) {
            element.getParentNode().removeChild(element);
            return element;
        }

        cleanAttributes(element);

        /* Children: drop ConstraintLayout helpers, convert constraints */
        List<Element> children = new ArrayList<>();
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) children.add(e);
        }
        Map<String, Element> guidelines = new HashMap<>();
        for (Element child : children) {
            String childTag = child.getTagName();
            String childSimple = childTag.contains(".") ? childTag.substring(childTag.lastIndexOf('.') + 1) : childTag;
            if (constraint && CONSTRAINT_HELPERS.contains(childSimple)) {
                if (childSimple.equals("Guideline")) guidelines.put(idName(child.getAttribute("android:id")), child);
                element.removeChild(child);
                if (warnedTags.add(childSimple)) warnings.add(childSimple + " views were removed (ConstraintLayout only).");
            }
        }
        for (Element child : children) {
            if (child.getParentNode() != element) continue;
            Element converted = child;
            if (constraint) translateConstraints(child, guidelines.keySet());
            else stripConstraints(child);
            convertElement(doc, converted, false);
        }
        return element;
    }

    private void cleanAttributes(Element element) {
        NamedNodeMap attrs = element.getAttributes();
        List<String> remove = new ArrayList<>();
        Map<String, String> set = new LinkedHashMap<>();
        for (int i = 0; i < attrs.getLength(); i++) {
            Attr attr = (Attr) attrs.item(i);
            String name = attr.getName();
            String value = attr.getValue();
            if (name.startsWith("tools:") || name.equals("xmlns:tools")) {
                remove.add(name);
                continue;
            }
            if (value.startsWith("@{") || value.startsWith("@={")) {
                remove.add(name);
                continue;
            }
            String resolved = resolveReference(name, value);
            if (!resolved.equals(value)) set.put(name, resolved);
        }
        for (String name : remove) element.removeAttribute(name);
        for (Map.Entry<String, String> e : set.entrySet()) element.setAttribute(e.getKey(), e.getValue());
    }

    private String resolveReference(String attribute, String value) {
        Matcher m = REF.matcher(value.trim());
        if (!m.matches() || !m.group(1).isEmpty()) return value;
        String type = m.group(2);
        String name = m.group(3);
        switch (type) {
            case "string" -> {
                if (inlineStrings && strings.containsKey(name)) return strings.get(name);
            }
            case "color" -> {
                String color = colors.get(name);
                for (int depth = 0; color != null && color.startsWith("@color/") && depth < 5; depth++) {
                    color = colors.get(color.substring(7));
                }
                if (color != null && color.startsWith("#")) return color;
            }
            case "dimen" -> {
                String dimen = dimens.get(name);
                if (dimen != null && !dimen.startsWith("@")) return dimen;
            }
            case "drawable", "mipmap" -> {
                if (!knownDrawables.contains(name) && !name.startsWith("ic_launcher")) missingDrawables.add(name);
            }
            default -> {
            }
        }
        return value;
    }

    /** ConstraintLayout child → RelativeLayout rules. */
    private void translateConstraints(Element view, Set<String> guidelineIds) {
        Map<String, String> c = new HashMap<>();
        NamedNodeMap attrs = view.getAttributes();
        List<String> remove = new ArrayList<>();
        for (int i = 0; i < attrs.getLength(); i++) {
            Attr a = (Attr) attrs.item(i);
            String name = a.getName();
            if (name.startsWith("app:layout_constraint") || name.startsWith("app:layout_goneMargin")
                    || name.startsWith("app:layout_editor_") || name.equals("app:layout_optimizationLevel")) {
                c.put(name.substring(4), a.getValue());
                remove.add(name);
            }
        }
        for (String name : remove) view.removeAttribute(name);

        String startToStart = first(c, "layout_constraintStart_toStartOf", "layout_constraintLeft_toLeftOf");
        String startToEnd = first(c, "layout_constraintStart_toEndOf", "layout_constraintLeft_toRightOf");
        String endToEnd = first(c, "layout_constraintEnd_toEndOf", "layout_constraintRight_toRightOf");
        String endToStart = first(c, "layout_constraintEnd_toStartOf", "layout_constraintRight_toLeftOf");
        String topToTop = c.get("layout_constraintTop_toTopOf");
        String topToBottom = c.get("layout_constraintTop_toBottomOf");
        String bottomToBottom = c.get("layout_constraintBottom_toBottomOf");
        String bottomToTop = c.get("layout_constraintBottom_toTopOf");
        String baseline = c.get("layout_constraintBaseline_toBaselineOf");

        /* Guidelines can't be expressed: treat them as the parent edge */
        startToStart = guideline(startToStart, guidelineIds);
        startToEnd = guideline(startToEnd, guidelineIds);
        endToEnd = guideline(endToEnd, guidelineIds);
        endToStart = guideline(endToStart, guidelineIds);
        topToTop = guideline(topToTop, guidelineIds);
        topToBottom = guideline(topToBottom, guidelineIds);
        bottomToBottom = guideline(bottomToBottom, guidelineIds);
        bottomToTop = guideline(bottomToTop, guidelineIds);

        boolean hStart = startToStart != null || startToEnd != null;
        boolean hEnd = endToEnd != null || endToStart != null;
        boolean vTop = topToTop != null || topToBottom != null;
        boolean vBottom = bottomToBottom != null || bottomToTop != null;

        /* Centered between both parent edges */
        boolean centerH = "parent".equals(startToStart) && "parent".equals(endToEnd);
        boolean centerV = "parent".equals(topToTop) && "parent".equals(bottomToBottom);
        String width = view.getAttribute("android:layout_width");
        String height = view.getAttribute("android:layout_height");
        boolean matchW = "0dp".equals(width) || "0px".equals(width);
        boolean matchH = "0dp".equals(height) || "0px".equals(height);
        float hBias = parseFloat(c.get("layout_constraintHorizontal_bias"), 0.5f);
        float vBias = parseFloat(c.get("layout_constraintVertical_bias"), 0.5f);

        if (matchW) {
            view.setAttribute("android:layout_width", hStart && hEnd ? "match_parent" : "wrap_content");
        }
        if (matchH) {
            view.setAttribute("android:layout_height", vTop && vBottom ? "match_parent" : "wrap_content");
        }

        if (centerH && !matchW && Math.abs(hBias - 0.5f) < 0.01f) {
            view.setAttribute("android:layout_centerHorizontal", "true");
        } else if (centerH && !matchW && hBias > 0.5f) {
            view.setAttribute("android:layout_alignParentEnd", "true");
            view.setAttribute("android:layout_alignParentRight", "true");
        } else {
            horizontal(view, startToStart, true, true);
            horizontal(view, startToEnd, true, false);
            if (!(centerH && !matchW)) {
                horizontal(view, endToEnd, false, true);
                horizontal(view, endToStart, false, false);
            }
            if (!matchW && startToEnd != null && endToStart != null) {
                /* Between two views: a RelativeLayout stretches it, keep wrap_content and the start rule only */
                view.removeAttribute("android:layout_toStartOf");
                view.removeAttribute("android:layout_toLeftOf");
            }
        }

        if (centerV && !matchH && Math.abs(vBias - 0.5f) < 0.01f) {
            view.setAttribute("android:layout_centerVertical", "true");
        } else if (centerV && !matchH && vBias > 0.5f) {
            view.setAttribute("android:layout_alignParentBottom", "true");
        } else {
            vertical(view, topToTop, true, true);
            vertical(view, topToBottom, true, false);
            if (!(centerV && !matchH)) {
                vertical(view, bottomToBottom, false, true);
                vertical(view, bottomToTop, false, false);
            }
            if (!matchH && topToBottom != null && bottomToTop != null) {
                view.removeAttribute("android:layout_above");
            }
        }
        if (baseline != null && !"parent".equals(baseline)) {
            view.setAttribute("android:layout_alignBaseline", "@id/" + idName(baseline));
        }
        if (c.containsKey("layout_constraintDimensionRatio") || c.containsKey("layout_constraintHorizontal_chainStyle")
                || c.containsKey("layout_constraintVertical_chainStyle") || c.containsKey("layout_constraintCircle")) {
            if (warnedTags.add("ratio")) warnings.add("Ratios, chains and circular constraints were dropped; check the result in the preview.");
        }
        if (centerH && centerV && view.hasAttribute("android:layout_centerHorizontal") && view.hasAttribute("android:layout_centerVertical")) {
            view.removeAttribute("android:layout_centerHorizontal");
            view.removeAttribute("android:layout_centerVertical");
            view.setAttribute("android:layout_centerInParent", "true");
        }
    }

    private static String guideline(String target, Set<String> guidelineIds) {
        if (target == null) return null;
        return guidelineIds.contains(idName(target)) ? "parent" : target;
    }

    private static void horizontal(Element view, String target, boolean start, boolean sameSide) {
        if (target == null) return;
        if ("parent".equals(target)) {
            if (sameSide) {
                view.setAttribute(start ? "android:layout_alignParentStart" : "android:layout_alignParentEnd", "true");
                view.setAttribute(start ? "android:layout_alignParentLeft" : "android:layout_alignParentRight", "true");
            }
            return;
        }
        String ref = "@id/" + idName(target);
        if (start && sameSide) {
            view.setAttribute("android:layout_alignStart", ref);
            view.setAttribute("android:layout_alignLeft", ref);
        } else if (start) {
            view.setAttribute("android:layout_toEndOf", ref);
            view.setAttribute("android:layout_toRightOf", ref);
        } else if (sameSide) {
            view.setAttribute("android:layout_alignEnd", ref);
            view.setAttribute("android:layout_alignRight", ref);
        } else {
            view.setAttribute("android:layout_toStartOf", ref);
            view.setAttribute("android:layout_toLeftOf", ref);
        }
    }

    private static void vertical(Element view, String target, boolean top, boolean sameSide) {
        if (target == null) return;
        if ("parent".equals(target)) {
            if (sameSide) view.setAttribute(top ? "android:layout_alignParentTop" : "android:layout_alignParentBottom", "true");
            return;
        }
        String ref = "@id/" + idName(target);
        if (top && sameSide) view.setAttribute("android:layout_alignTop", ref);
        else if (top) view.setAttribute("android:layout_below", ref);
        else if (sameSide) view.setAttribute("android:layout_alignBottom", ref);
        else view.setAttribute("android:layout_above", ref);
    }

    /** Constraint attributes on children of other layouts mean nothing: drop them. */
    private static void stripConstraints(Element view) {
        NamedNodeMap attrs = view.getAttributes();
        List<String> remove = new ArrayList<>();
        for (int i = 0; i < attrs.getLength(); i++) {
            String name = attrs.item(i).getNodeName();
            if (name.startsWith("app:layout_constraint") || name.startsWith("app:layout_editor_")) remove.add(name);
        }
        for (String name : remove) view.removeAttribute(name);
    }

    private static String first(Map<String, String> map, String a, String b) {
        String v = map.get(a);
        return v != null ? v : map.get(b);
    }

    private static float parseFloat(String s, float def) {
        try {
            return s == null ? def : Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    static String idName(String ref) {
        if (ref == null) return "";
        int slash = ref.indexOf('/');
        return slash >= 0 ? ref.substring(slash + 1) : ref;
    }

    // ------------------------------------------------------------------ DOM helpers

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setIgnoringComments(true);
        factory.setExpandEntityReferences(false);
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
        }
        DocumentBuilder builder = factory.newDocumentBuilder();
        String text = xml.trim();
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        return builder.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static Element rename(Document doc, Element element, String newTag) {
        Element renamed = doc.createElement(newTag);
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Attr a = (Attr) attrs.item(i);
            renamed.setAttribute(a.getName(), a.getValue());
        }
        while (element.getFirstChild() != null) renamed.appendChild(element.getFirstChild());
        Node parent = element.getParentNode();
        if (parent != null) parent.replaceChild(renamed, element);
        return renamed;
    }

    private static void copyNamespaces(Element from, Element to) {
        NamedNodeMap attrs = from.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Attr a = (Attr) attrs.item(i);
            if (a.getName().startsWith("xmlns:") && !to.hasAttribute(a.getName())) to.setAttribute(a.getName(), a.getValue());
        }
    }

    private static String serialize(Document doc) throws Exception {
        removeWhitespace(doc.getDocumentElement());
        Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.INDENT, "yes");
        transformer.setOutputProperty(OutputKeys.ENCODING, "utf-8");
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
        try {
            transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
        } catch (Exception ignored) {
        }
        StringWriter writer = new StringWriter();
        transformer.transform(new DOMSource(doc), new StreamResult(writer));
        String out = writer.toString().replace(" standalone=\"no\"", "");
        /* Put the root's xmlns first for readability, one attribute per line */
        return prettyAttributes(out);
    }

    private static void removeWhitespace(Node node) {
        for (Node child = node.getFirstChild(); child != null; ) {
            Node next = child.getNextSibling();
            if (child.getNodeType() == Node.TEXT_NODE && child.getTextContent().trim().isEmpty()) {
                node.removeChild(child);
            } else if (child.getNodeType() == Node.COMMENT_NODE) {
                node.removeChild(child);
            } else if (child.getNodeType() == Node.ELEMENT_NODE) {
                removeWhitespace(child);
            }
            child = next;
        }
    }

    /** {@code <A x="1" y="2">} → one attribute per line, like Android Studio. */
    private static String prettyAttributes(String xml) {
        StringBuilder out = new StringBuilder();
        Matcher m = Pattern.compile("(?m)^([ \\t]*)<([A-Za-z_][\\w.:-]*)((?:\\s+[\\w:.-]+=\"[^\"]*\")+)\\s*(/?)>").matcher(xml);
        int last = 0;
        Pattern attr = Pattern.compile("([\\w:.-]+)=\"([^\"]*)\"");
        while (m.find()) {
            out.append(xml, last, m.start());
            String indent = m.group(1);
            out.append(indent).append('<').append(m.group(2));
            Matcher a = attr.matcher(m.group(3));
            List<String> list = new ArrayList<>();
            while (a.find()) list.add(a.group(1) + "=\"" + a.group(2) + "\"");
            list.sort((x, y) -> Integer.compare(rank(x), rank(y)));
            for (String s : list) out.append('\n').append(indent).append("    ").append(s);
            out.append(m.group(4).isEmpty() ? ">" : " />");
            last = m.end();
        }
        out.append(xml.substring(last));
        return out.toString();
    }

    private static int rank(String attribute) {
        if (attribute.startsWith("xmlns:")) return 0;
        if (attribute.startsWith("android:id=")) return 1;
        if (attribute.startsWith("android:layout_width=")) return 2;
        if (attribute.startsWith("android:layout_height=")) return 3;
        if (attribute.startsWith("android:layout_")) return 4;
        return 5;
    }

    /** Short summary for the UI. */
    public static String summary(Result result) {
        return String.format(Locale.US, "%d views", result.views);
    }
}
