package pro.sketchware.deviceagent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The elements of a device screen as the AI sees them: a short numbered list (type, #id, "text", flags, bounds)
 * instead of the full window hierarchy. Every backend (cloud emulator, BlackBox, this phone) produces this.
 * Pure Java (tested on the JVM).
 */
public final class UiTree {

    public static final class Node {
        public int index = -1;
        public int x1, y1, x2, y2;
        public String cls = "";
        public String id = "";
        public String text = "";
        public String desc = "";
        public String pkg = "";
        public boolean clickable, longClickable, checkable, checked, editable, scrollable, focused, selected, password;
        public boolean enabled = true;
        /** Texts of the children, used as the label of a clickable container without its own text. */
        String childText = "";
        int depth;
        boolean absorbed;

        public int cx() {
            return (x1 + x2) / 2;
        }

        public int cy() {
            return (y1 + y2) / 2;
        }

        public boolean interactive() {
            return clickable || longClickable || checkable || editable || scrollable;
        }

        public String simpleClass() {
            return cls.substring(cls.lastIndexOf('.') + 1);
        }

        /** {@code Button #login "Sign in" clickable [0,210][1080,300]} */
        public String label() {
            StringBuilder sb = new StringBuilder(simpleClass().isEmpty() ? "View" : simpleClass());
            if (!id.isEmpty()) sb.append(" #").append(id.substring(id.indexOf('/') + 1));
            String t = password ? "••••" : text;
            if (!t.isEmpty()) sb.append(" \"").append(cut(t, 70)).append('"');
            else if (!childText.isEmpty()) sb.append(" \"").append(cut(childText, 70)).append('"');
            if (!desc.isEmpty()) sb.append(" desc=\"").append(cut(desc, 50)).append('"');
            if (editable) sb.append(" editable");
            else if (clickable) sb.append(" clickable");
            if (longClickable && !clickable) sb.append(" long-clickable");
            if (checkable) sb.append(checked ? " checked" : " unchecked");
            if (scrollable) sb.append(" scrollable");
            if (focused && editable) sb.append(" focused");
            if (selected) sb.append(" selected");
            if (!enabled) sb.append(" disabled");
            sb.append(" [").append(x1).append(',').append(y1).append("][").append(x2).append(',').append(y2).append(']');
            return sb.toString().replace('\n', ' ').replace('\r', ' ');
        }
    }

    /** The listed elements, {@link Node#index} = position. */
    public final List<Node> nodes;
    /** Package of the window on screen ("" when unknown). */
    public final String foregroundPackage;
    /** Elements that were left out (list too long). */
    public final int omitted;

    public UiTree(List<Node> nodes, String foregroundPackage, int omitted) {
        this.nodes = Collections.unmodifiableList(nodes);
        this.foregroundPackage = foregroundPackage == null ? "" : foregroundPackage;
        this.omitted = omitted;
    }

    public Node get(int index) {
        return index >= 0 && index < nodes.size() ? nodes.get(index) : null;
    }

    /** Numbered list for the AI. */
    public String format() {
        StringBuilder sb = new StringBuilder();
        sb.append("Screen: ").append(foregroundPackage.isEmpty() ? "?" : foregroundPackage)
                .append(" (").append(nodes.size()).append(nodes.size() == 1 ? " element" : " elements").append(")\n");
        for (Node n : nodes) sb.append(n.index).append(": ").append(n.label()).append('\n');
        if (nodes.isEmpty()) sb.append("(no elements found: use a screenshot, tap x y, scroll or key back)\n");
        if (omitted > 0) sb.append("(").append(omitted).append(" more elements left out: scroll or take a screenshot)\n");
        return sb.toString();
    }

    /** What is on screen, to tell whether an action changed anything. */
    public String signature() {
        StringBuilder sb = new StringBuilder(foregroundPackage);
        for (Node n : nodes) sb.append('|').append(n.cls).append(n.id).append(n.text).append(n.checked).append(n.x1).append(n.y1);
        return sb.toString();
    }

    // ------------------------------------------------------------------ building

    /** Builds the list from nodes in document order (depth set): drops noise, merges child texts into containers. */
    public static UiTree build(List<Node> all, int max) {
        Map<String, Integer> packages = new HashMap<>();
        for (Node n : all) {
            if (!n.pkg.isEmpty() && !isSystemUi(n.pkg)) packages.merge(n.pkg, 1, Integer::sum);
        }
        String foreground = "";
        int best = 0;
        for (Map.Entry<String, Integer> e : packages.entrySet()) {
            if (e.getValue() > best) {
                best = e.getValue();
                foreground = e.getKey();
            }
        }
        // a clickable container without text takes the texts of its plain children (a list row, a card…)
        for (int i = 0; i < all.size(); i++) {
            Node n = all.get(i);
            if (!(n.clickable || n.longClickable) || !n.text.isEmpty() || !n.desc.isEmpty() || n.editable) continue;
            StringBuilder texts = new StringBuilder();
            List<Node> taken = new ArrayList<>();
            for (int j = i + 1; j < all.size() && all.get(j).depth > n.depth; j++) {
                Node c = all.get(j);
                if (c.interactive()) continue;
                String t = !c.text.isEmpty() ? c.text : c.desc;
                if (t.isEmpty()) continue;
                if (texts.length() < 90) texts.append(texts.length() == 0 ? "" : " · ").append(t.trim());
                taken.add(c);
            }
            if (texts.length() > 0) {
                n.childText = texts.toString();
                for (Node c : taken) c.absorbed = true;
            }
        }
        List<Node> out = new ArrayList<>();
        int omitted = 0;
        for (Node n : all) {
            if (n.absorbed || isSystemUi(n.pkg)) continue;
            if (!n.interactive() && n.text.isEmpty() && n.desc.isEmpty()) continue;
            if (n.x2 - n.x1 < 4 || n.y2 - n.y1 < 4) continue;
            if (out.size() >= max) {
                omitted++;
                continue;
            }
            n.index = out.size();
            out.add(n);
        }
        return new UiTree(out, foreground, omitted);
    }

    private static boolean isSystemUi(String pkg) {
        return "com.android.systemui".equals(pkg);
    }

    // ------------------------------------------------------------------ uiautomator dump

    private static final Pattern TAG = Pattern.compile("<(/?)node\\b([^>]*?)(/?)>");
    private static final Pattern ATTR = Pattern.compile("([A-Za-z_][\\w-]*)=\"([^\"]*)\"");
    private static final Pattern BOUNDS = Pattern.compile("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");

    /** Parses the XML of {@code uiautomator dump}. */
    public static UiTree parseUiAutomator(String xml, int max) {
        List<Node> all = new ArrayList<>();
        Deque<Node> stack = new ArrayDeque<>();
        Matcher m = TAG.matcher(xml == null ? "" : xml);
        while (m.find()) {
            if (!m.group(1).isEmpty()) {
                if (!stack.isEmpty()) stack.pop();
                continue;
            }
            Map<String, String> a = new HashMap<>();
            Matcher am = ATTR.matcher(m.group(2));
            while (am.find()) a.put(am.group(1), unescape(am.group(2)));
            Node n = new Node();
            n.depth = stack.size();
            n.cls = a.getOrDefault("class", "");
            n.id = a.getOrDefault("resource-id", "");
            n.text = a.getOrDefault("text", "").trim();
            n.desc = a.getOrDefault("content-desc", "").trim();
            n.pkg = a.getOrDefault("package", "");
            n.clickable = "true".equals(a.get("clickable"));
            n.longClickable = "true".equals(a.get("long-clickable"));
            n.checkable = "true".equals(a.get("checkable"));
            n.checked = "true".equals(a.get("checked"));
            n.scrollable = "true".equals(a.get("scrollable"));
            n.focused = "true".equals(a.get("focused"));
            n.selected = "true".equals(a.get("selected"));
            n.password = "true".equals(a.get("password"));
            n.enabled = !"false".equals(a.get("enabled"));
            n.editable = n.cls.contains("EditText") || n.cls.contains("AutoCompleteTextView") || "true".equals(a.get("editable"));
            Matcher b = BOUNDS.matcher(a.getOrDefault("bounds", ""));
            if (b.find()) {
                n.x1 = Integer.parseInt(b.group(1));
                n.y1 = Integer.parseInt(b.group(2));
                n.x2 = Integer.parseInt(b.group(3));
                n.y2 = Integer.parseInt(b.group(4));
            }
            all.add(n);
            if (m.group(3).isEmpty()) stack.push(n);
        }
        return build(all, max);
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int semi = c == '&' ? s.indexOf(';', i) : -1;
            if (semi < 0 || semi - i > 10) {
                sb.append(c);
                continue;
            }
            String e = s.substring(i + 1, semi);
            String r = switch (e) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                default -> null;
            };
            if (r == null && e.startsWith("#")) {
                try {
                    int code = e.startsWith("#x") ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                    r = new String(Character.toChars(code));
                } catch (RuntimeException ignored) {
                }
            }
            if (r == null) {
                sb.append(c);
                continue;
            }
            sb.append(r);
            i = semi;
        }
        return sb.toString();
    }

    static String cut(String s, int max) {
        String t = s.replace('\n', ' ').trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }
}
