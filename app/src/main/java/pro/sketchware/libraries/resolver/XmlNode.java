package pro.sketchware.libraries.resolver;

import android.util.Xml;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.xmlpull.v1.XmlPullParser;

import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A small XML tree (POMs, maven-metadata.xml, AndroidManifest.xml). */
final class XmlNode {

    final String name;
    final Map<String, String> attributes = new LinkedHashMap<>();
    final List<XmlNode> children = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();

    private XmlNode(String name) {
        int colon = name.indexOf(':');
        this.name = colon >= 0 ? name.substring(colon + 1) : name;
    }

    @NonNull
    static XmlNode parse(String xml) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        // some POMs start with a BOM or blank lines before <?xml
        String clean = xml.replace("\uFEFF", "").trim();
        p.setInput(new StringReader(clean));
        Deque<XmlNode> stack = new ArrayDeque<>();
        XmlNode root = null;
        for (int e = p.getEventType(); e != XmlPullParser.END_DOCUMENT; e = p.next()) {
            if (e == XmlPullParser.START_TAG) {
                XmlNode node = new XmlNode(p.getName());
                for (int i = 0; i < p.getAttributeCount(); i++) {
                    node.attributes.put(p.getAttributeName(i), p.getAttributeValue(i));
                }
                if (stack.isEmpty()) {
                    if (root == null) root = node;
                } else {
                    stack.peek().children.add(node);
                }
                stack.push(node);
            } else if (e == XmlPullParser.TEXT) {
                if (!stack.isEmpty()) stack.peek().text.append(p.getText());
            } else if (e == XmlPullParser.END_TAG) {
                if (!stack.isEmpty()) stack.pop();
            }
        }
        if (root == null) throw new Exception("empty XML");
        return root;
    }

    @Nullable
    XmlNode child(String name) {
        for (XmlNode c : children) if (c.name.equals(name)) return c;
        return null;
    }

    List<XmlNode> children(String name) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode c : children) if (c.name.equals(name)) out.add(c);
        return out;
    }

    /** child/child/… path; null if a part is missing. */
    @Nullable
    XmlNode path(String... names) {
        XmlNode node = this;
        for (String n : names) {
            node = node.child(n);
            if (node == null) return null;
        }
        return node;
    }

    String text() {
        return text.toString().trim();
    }

    /** The trimmed text of a child ("" when missing). */
    String text(String child) {
        XmlNode c = child(child);
        return c == null ? "" : c.text();
    }

    @Nullable
    String attribute(String name) {
        String v = attributes.get(name);
        if (v != null) return v;
        for (Map.Entry<String, String> a : attributes.entrySet()) {
            String key = a.getKey();
            int colon = key.indexOf(':');
            if (colon >= 0 && key.substring(colon + 1).equals(name)) return a.getValue();
        }
        return null;
    }
}
