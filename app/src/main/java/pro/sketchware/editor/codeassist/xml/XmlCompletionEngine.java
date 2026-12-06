package pro.sketchware.editor.codeassist.xml;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.lang.completion.CompletionItemKind;
import pro.sketchware.editor.codeassist.BinaryTypes;
import pro.sketchware.editor.codeassist.ClasspathIndex;
import pro.sketchware.editor.codeassist.CodeAssistItem;
import pro.sketchware.editor.codeassist.CodeAssistProject;
import pro.sketchware.editor.codeassist.CompletionEngine;
import pro.sketchware.editor.codeassist.PrefixMatcher;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Android XML completion (CodeAssist's lang-xml needs IntelliJ's PSI, too heavy to bundle): tag names
 * (View classes of android.jar and the libraries), {@code android:} attributes (from
 * {@code android.R$attr}), common {@code app:} / {@code tools:} attributes, attribute values
 * (enums, booleans, {@code @string/}, {@code @drawable/}, {@code @id/}, ... from the project's
 * resources) and closing tags.
 */
public final class XmlCompletionEngine implements CompletionEngine {

    private static final String[] VIEW_PACKAGES = {
            "android.widget", "android.view", "android.webkit",
            "androidx.appcompat.widget", "androidx.recyclerview.widget", "androidx.cardview.widget",
            "androidx.constraintlayout.widget", "androidx.coordinatorlayout.widget", "androidx.core.widget",
            "androidx.viewpager.widget", "androidx.viewpager2.widget", "androidx.swiperefreshlayout.widget",
            "androidx.drawerlayout.widget", "androidx.fragment.app",
            "com.google.android.material.appbar", "com.google.android.material.button",
            "com.google.android.material.card", "com.google.android.material.textfield",
            "com.google.android.material.floatingactionbutton", "com.google.android.material.tabs",
            "com.google.android.material.bottomnavigation", "com.google.android.material.navigation",
            "com.google.android.material.chip", "com.google.android.material.materialswitch",
            "com.google.android.material.switchmaterial", "com.google.android.material.progressindicator",
            "com.google.android.material.slider", "com.google.android.material.divider",
            "com.google.android.material.imageview", "com.google.android.material.textview",
            "com.google.android.material.checkbox", "com.google.android.material.radiobutton",
            "com.google.android.material.bottomappbar", "com.google.android.material.search",
            "com.airbnb.lottie", "com.google.android.gms.ads",
    };
    private static final String[] PRIORITY_ATTRS = {
            "layout_width", "layout_height", "id", "text", "orientation", "gravity", "layout_gravity", "padding",
            "layout_margin", "background", "textSize", "textColor", "src", "visibility", "layout_weight", "hint",
            "inputType", "textStyle", "layout_marginTop", "layout_marginBottom", "layout_marginStart",
            "layout_marginEnd", "paddingStart", "paddingEnd", "paddingTop", "paddingBottom", "layout_below",
            "layout_above", "layout_toEndOf", "layout_toStartOf", "layout_centerInParent", "scaleType",
            "contentDescription", "onClick", "maxLines", "singleLine", "ellipsize", "elevation", "alpha", "tint",
            "clickable", "focusable", "enabled", "checked", "max", "progress", "entries", "fontFamily",
    };
    private static final String[] APP_ATTRS = {
            "layout_behavior", "layout_constraintTop_toTopOf", "layout_constraintBottom_toBottomOf",
            "layout_constraintStart_toStartOf", "layout_constraintEnd_toEndOf", "layout_constraintTop_toBottomOf",
            "layout_constraintBottom_toTopOf", "layout_constraintStart_toEndOf", "layout_constraintEnd_toStartOf",
            "layout_constraintHorizontal_bias", "layout_constraintVertical_bias", "layout_constraintDimensionRatio",
            "layout_scrollFlags", "layout_collapseMode", "layout_anchor", "layout_anchorGravity", "srcCompat",
            "tint", "backgroundTint", "cardCornerRadius", "cardElevation", "cardBackgroundColor", "cardUseCompatPadding",
            "contentPadding", "strokeColor", "strokeWidth", "cornerRadius", "icon", "iconTint", "iconGravity",
            "title", "subtitle", "titleTextColor", "navigationIcon", "menu", "itemIconTint", "itemTextColor",
            "labelVisibilityMode", "tabMode", "tabGravity", "tabIndicatorColor", "tabSelectedTextColor",
            "tabTextColor", "hintEnabled", "endIconMode", "startIconDrawable", "boxStrokeColor", "boxBackgroundMode",
            "counterEnabled", "counterMaxLength", "errorEnabled", "helperText", "fabSize", "fabCustomSize",
            "contentScrim", "expandedTitleMarginStart", "shapeAppearanceOverlay", "indicatorColor", "trackColor",
            "trackThickness", "chipIcon", "checkedChip", "singleSelection", "lottie_rawRes", "lottie_autoPlay",
            "lottie_loop", "lottie_fileName", "adSize", "adUnitId",
    };
    private static final String[] TOOLS_ATTRS = {"context", "text", "listitem", "ignore", "src", "visibility", "layout", "itemCount", "targetApi"};
    private static final Map<String, String[]> VALUES = new HashMap<>();

    static {
        String[] size = {"match_parent", "wrap_content", "0dp"};
        VALUES.put("layout_width", size);
        VALUES.put("layout_height", size);
        VALUES.put("orientation", new String[]{"vertical", "horizontal"});
        VALUES.put("visibility", new String[]{"visible", "invisible", "gone"});
        String[] gravity = {"center", "center_vertical", "center_horizontal", "start", "end", "top", "bottom",
                "left", "right", "fill", "center_vertical|start", "center_vertical|end", "top|center_horizontal"};
        VALUES.put("gravity", gravity);
        VALUES.put("layout_gravity", gravity);
        VALUES.put("foregroundGravity", gravity);
        VALUES.put("textStyle", new String[]{"normal", "bold", "italic", "bold|italic"});
        VALUES.put("inputType", new String[]{"text", "textPassword", "number", "numberDecimal", "numberSigned",
                "phone", "textEmailAddress", "textMultiLine", "textCapSentences", "textCapWords", "textUri",
                "textVisiblePassword", "numberPassword", "date", "time", "none"});
        VALUES.put("scaleType", new String[]{"fitXY", "centerCrop", "centerInside", "fitCenter", "fitStart", "fitEnd", "center", "matrix"});
        VALUES.put("ellipsize", new String[]{"end", "start", "middle", "marquee", "none"});
        VALUES.put("textAlignment", new String[]{"center", "textStart", "textEnd", "viewStart", "viewEnd", "gravity", "inherit"});
        VALUES.put("imeOptions", new String[]{"actionDone", "actionNext", "actionSearch", "actionSend", "actionGo", "actionPrevious", "normal"});
        VALUES.put("layout_scrollFlags", new String[]{"scroll|enterAlways", "scroll|exitUntilCollapsed", "scroll|enterAlways|snap", "scroll", "noScroll"});
        VALUES.put("layout_collapseMode", new String[]{"pin", "parallax", "none"});
        VALUES.put("layout_behavior", new String[]{"@string/appbar_scrolling_view_behavior",
                "com.google.android.material.behavior.HideBottomViewOnScrollBehavior"});
        VALUES.put("endIconMode", new String[]{"clear_text", "password_toggle", "dropdown_menu", "custom", "none"});
        VALUES.put("tabMode", new String[]{"fixed", "scrollable", "auto"});
        VALUES.put("tabGravity", new String[]{"fill", "center", "start"});
        VALUES.put("labelVisibilityMode", new String[]{"labeled", "selected", "unlabeled", "auto"});
        VALUES.put("fabSize", new String[]{"normal", "mini", "auto"});
        VALUES.put("typeface", new String[]{"normal", "sans", "serif", "monospace"});
        VALUES.put("fontFamily", new String[]{"sans-serif", "sans-serif-medium", "sans-serif-light", "sans-serif-condensed", "serif", "monospace"});
        VALUES.put("adSize", new String[]{"BANNER", "LARGE_BANNER", "MEDIUM_RECTANGLE", "FULL_BANNER", "SMART_BANNER"});
    }

    private static final String[] THEME_ATTRS = {
            "?attr/colorPrimary", "?attr/colorOnPrimary", "?attr/colorSecondary", "?attr/colorSurface",
            "?attr/colorOnSurface", "?attr/colorOnSurfaceVariant", "?attr/colorAccent", "?attr/colorControlNormal",
            "?attr/colorPrimaryContainer", "?attr/colorSurfaceContainer", "?attr/actionBarSize",
            "?attr/selectableItemBackground", "?attr/selectableItemBackgroundBorderless", "?attr/homeAsUpIndicator",
            "?attr/textAppearanceTitleLarge", "?attr/textAppearanceBodyMedium", "?attr/textAppearanceBodySmall",
            "?android:attr/textColorPrimary", "?android:attr/textColorSecondary", "?android:attr/selectableItemBackground",
            "?android:attr/listPreferredItemHeight", "?android:attr/windowBackground",
    };

    private static final Map<ClasspathIndex, List<String[]>> VIEW_TAG_CACHE = new HashMap<>();
    private static final Map<ClasspathIndex, List<String>> ANDROID_ATTR_CACHE = new HashMap<>();
    private static final Pattern RES_ENTRY = Pattern.compile("<(string|color|dimen|style|integer|bool|array|string-array|integer-array|plurals|item)\\s+name\\s*=\\s*\"([^\"]+)\"(?:\\s+type\\s*=\\s*\"([^\"]+)\")?");
    private static final Pattern ID = Pattern.compile("@\\+id/([\\w.]+)");

    private final CodeAssistProject project;

    public XmlCompletionEngine(CodeAssistProject project) {
        this.project = project;
    }

    @Override
    public List<CodeAssistItem> complete(String text, int offset) {
        offset = Math.max(0, Math.min(offset, text.length()));
        if (inComment(text, offset)) return Collections.emptyList();
        int lt = text.lastIndexOf('<', Math.max(0, offset - 1));
        int gt = text.lastIndexOf('>', Math.max(0, offset - 1));
        if (lt < 0 || gt > lt) return Collections.emptyList(); // in text content
        String inTag = text.substring(lt, offset);
        ClasspathIndex index = project.index();

        // </   → close the innermost open tag
        if (inTag.startsWith("</")) {
            String typed = inTag.substring(2);
            String open = innermostOpenTag(text.substring(0, lt));
            if (open != null && open.startsWith(typed)) {
                return Collections.singletonList(new CodeAssistItem(open, "close tag", CompletionItemKind.Keyword,
                        typed.length(), open + ">"));
            }
            return Collections.emptyList();
        }
        // <Tag
        if (inTag.matches("<[\\w.:-]*")) {
            return tags(index, inTag.substring(1));
        }
        // attr="value
        int quotes = 0;
        int lastQuote = -1;
        for (int i = 0; i < inTag.length(); i++) {
            if (inTag.charAt(i) == '"') {
                quotes++;
                lastQuote = i;
            }
        }
        if (quotes % 2 == 1) {
            String before = inTag.substring(0, lastQuote);
            Matcher m = Pattern.compile("([\\w:.-]+)\\s*=\\s*$").matcher(before);
            String attr = m.find() ? m.group(1) : "";
            String value = inTag.substring(lastQuote + 1);
            return values(index, text, attr, value);
        }
        // attribute name
        int i = offset;
        while (i > lt && (Character.isLetterOrDigit(text.charAt(i - 1)) || text.charAt(i - 1) == '_'
                || text.charAt(i - 1) == ':' || text.charAt(i - 1) == '-')) i--;
        if (i == offset || Character.isWhitespace(text.charAt(i - 1))) {
            return attributes(index, text.substring(i, offset), text);
        }
        return Collections.emptyList();
    }

    // ---------------------------------------------------------------- tags

    private List<CodeAssistItem> tags(ClasspathIndex index, String typed) {
        List<CodeAssistItem> out = new ArrayList<>();
        PrefixMatcher matcher = new PrefixMatcher(typed);
        for (String[] tag : viewTags(index)) {
            String simple = tag[0];
            String insert = tag[1];
            int grade = Math.min(matcher.grade(simple), matcher.grade(insert));
            if (grade == PrefixMatcher.NONE) continue;
            boolean framework = insert.equals(simple);
            out.add(new CodeAssistItem(simple, framework ? "android" : insert.substring(0, insert.lastIndexOf('.')),
                    CompletionItemKind.Class, typed.length(), insert)
                    .score(grade * 100 + (framework ? 0 : 20) + simple.length()));
        }
        for (String special : new String[]{"include", "merge", "fragment", "requestFocus", "view"}) {
            if (matcher.matches(special)) {
                out.add(new CodeAssistItem(special, "xml", CompletionItemKind.Keyword, typed.length(), special).score(150));
            }
        }
        out.sort((a, b) -> Integer.compare(a.score, b.score));
        return out.size() > 80 ? new ArrayList<>(out.subList(0, 80)) : out;
    }

    /** [simple name, tag text] of every View subclass in the known view packages */
    private static List<String[]> viewTags(ClasspathIndex index) {
        synchronized (VIEW_TAG_CACHE) {
            List<String[]> cached = VIEW_TAG_CACHE.get(index);
            if (cached != null) return cached;
        }
        List<String[]> out = new ArrayList<>();
        for (String pkg : VIEW_PACKAGES) {
            boolean framework = pkg.equals("android.widget") || pkg.equals("android.view") || pkg.equals("android.webkit");
            for (String simple : index.typesInPackage(pkg)) {
                String fqn = pkg + "." + simple;
                if (simple.endsWith("Adapter") || simple.endsWith("Helper") || simple.endsWith("Manager")) continue;
                List<String> supers = BinaryTypes.superclasses(index, fqn);
                if (!supers.contains("android.view.View") && !fqn.equals("android.view.View")) continue;
                out.add(new String[]{simple, framework ? simple : fqn});
            }
        }
        synchronized (VIEW_TAG_CACHE) {
            VIEW_TAG_CACHE.put(index, out);
        }
        return out;
    }

    private static String innermostOpenTag(String text) {
        Matcher m = Pattern.compile("<(/?)([\\w.:-]+)[^>]*?(/?)>").matcher(text);
        List<String> stack = new ArrayList<>();
        while (m.find()) {
            if (m.group(3).equals("/")) continue;
            if (m.group(1).equals("/")) {
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
            } else if (!m.group(2).startsWith("?") && !m.group(2).startsWith("!")) {
                stack.add(m.group(2));
            }
        }
        // the last unclosed tag might still be open without '>' handled above
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    // ---------------------------------------------------------------- attributes

    private List<CodeAssistItem> attributes(ClasspathIndex index, String typed, String text) {
        List<CodeAssistItem> out = new ArrayList<>();
        String ns = null;
        String name = typed;
        int colon = typed.indexOf(':');
        if (colon >= 0) {
            ns = typed.substring(0, colon);
            name = typed.substring(colon + 1);
        }
        // "and" / "app" typed before the colon: complete the whole "android:..." / "app:..." names
        if (ns == null && name.length() >= 2) {
            if ("android".startsWith(name)) {
                ns = "android";
                name = "";
            } else if ("app".startsWith(name) && text.contains("xmlns:app=")) {
                ns = "app";
                name = "";
            } else if ("tools".startsWith(name) && text.contains("xmlns:tools=")) {
                ns = "tools";
                name = "";
            }
        }
        PrefixMatcher matcher = new PrefixMatcher(name);
        List<String> priority = Arrays.asList(PRIORITY_ATTRS);
        if (ns == null || ns.equals("android")) {
            for (String attr : androidAttributes(index)) {
                int grade = matcher.grade(attr);
                if (grade == PrefixMatcher.NONE) continue;
                int p = priority.indexOf(attr);
                out.add(attributeItem("android", attr, typed.length(), grade * 100 + (p >= 0 ? p : 60 + attr.length())));
            }
        }
        boolean hasApp = text.contains("xmlns:app=");
        if (ns == null && hasApp || "app".equals(ns)) {
            for (String attr : APP_ATTRS) {
                int grade = matcher.grade(attr);
                if (grade != PrefixMatcher.NONE) out.add(attributeItem("app", attr, typed.length(), grade * 100 + 70 + attr.length()));
            }
        }
        if (ns == null && text.contains("xmlns:tools=") || "tools".equals(ns)) {
            for (String attr : TOOLS_ATTRS) {
                int grade = matcher.grade(attr);
                if (grade != PrefixMatcher.NONE) out.add(attributeItem("tools", attr, typed.length(), grade * 100 + 90 + attr.length()));
            }
        }
        if (ns == null && "xmlns".startsWith(name.isEmpty() ? "x" : name.toLowerCase())) {
            out.add(new CodeAssistItem("xmlns:android", "namespace", CompletionItemKind.Module, typed.length(),
                    "xmlns:android=\"http://schemas.android.com/apk/res/android\"").score(300));
            out.add(new CodeAssistItem("xmlns:app", "namespace", CompletionItemKind.Module, typed.length(),
                    "xmlns:app=\"http://schemas.android.com/apk/res-auto\"").score(301));
            out.add(new CodeAssistItem("xmlns:tools", "namespace", CompletionItemKind.Module, typed.length(),
                    "xmlns:tools=\"http://schemas.android.com/tools\"").score(302));
        }
        out.sort((a, b) -> Integer.compare(a.score, b.score));
        return out.size() > 100 ? new ArrayList<>(out.subList(0, 100)) : out;
    }

    private static CodeAssistItem attributeItem(String ns, String attr, int prefixLength, int score) {
        String insert = ns + ":" + attr + "=\"\"";
        return new CodeAssistItem(ns + ":" + attr, ns, CompletionItemKind.Property, prefixLength, insert)
                .caret(insert.length() - 1).score(score);
    }

    private static List<String> androidAttributes(ClasspathIndex index) {
        synchronized (ANDROID_ATTR_CACHE) {
            List<String> cached = ANDROID_ATTR_CACHE.get(index);
            if (cached != null) return cached;
        }
        List<String> attrs = BinaryTypes.staticFieldNames(index, "android/R$attr");
        if (attrs.isEmpty()) attrs = new ArrayList<>(Arrays.asList(PRIORITY_ATTRS));
        synchronized (ANDROID_ATTR_CACHE) {
            ANDROID_ATTR_CACHE.put(index, attrs);
        }
        return attrs;
    }

    // ---------------------------------------------------------------- values

    private List<CodeAssistItem> values(ClasspathIndex index, String text, String attr, String value) {
        List<CodeAssistItem> out = new ArrayList<>();
        String local = attr.substring(attr.indexOf(':') + 1);
        Set<String> candidates = new LinkedHashSet<>();
        if (value.startsWith("@")) {
            candidates.addAll(resourceReferences(index, text, local));
        } else if (value.startsWith("?")) {
            candidates.addAll(Arrays.asList(THEME_ATTRS));
        } else {
            String[] known = VALUES.get(local);
            if (known != null) candidates.addAll(Arrays.asList(known));
            if (local.equals("id")) candidates.add("@+id/");
            if (known == null && !local.equals("id")) {
                candidates.add("true");
                candidates.add("false");
                if (local.contains("Size") || local.startsWith("layout_margin") || local.startsWith("padding")
                        || local.equals("elevation") || local.endsWith("Radius") || local.endsWith("Width") || local.endsWith("Height")) {
                    for (String s : new String[]{"8dp", "16dp", "4dp", "12dp", "24dp", "14sp", "16sp", "18sp"}) candidates.add(s);
                }
            }
            if (local.toLowerCase().contains("color") || local.equals("background") || local.endsWith("Tint")) {
                candidates.add("#FFFFFF");
                candidates.add("#000000");
                candidates.add("@color/");
                candidates.add("@android:color/transparent");
            }
            if (local.equals("text") || local.equals("hint") || local.equals("title") || local.equals("contentDescription")) {
                candidates.add("@string/");
            }
            if (local.equals("src") || local.equals("srcCompat") || local.equals("background") || local.equals("icon")) {
                candidates.add("@drawable/");
            }
        }
        PrefixMatcher matcher = new PrefixMatcher(value);
        int order = 0;
        for (String c : candidates) {
            order++;
            int grade = value.isEmpty() ? PrefixMatcher.PREFIX : matcher.grade(c);
            if (grade == PrefixMatcher.NONE || c.equals(value)) continue;
            CompletionItemKind kind = c.startsWith("@") || c.startsWith("?") ? CompletionItemKind.Reference : CompletionItemKind.Value;
            out.add(new CodeAssistItem(c, local, kind, value.length(), c).score(grade * 1000 + order));
        }
        out.sort((a, b) -> Integer.compare(a.score, b.score));
        return out;
    }

    private Set<String> resourceReferences(ClasspathIndex index, String text, String attr) {
        Set<String> out = new LinkedHashSet<>();
        Set<String> ids = new TreeSet<>();
        Matcher m = ID.matcher(text);
        while (m.find()) ids.add(m.group(1));
        boolean relation = attr.startsWith("layout_") && !attr.equals("layout_width") && !attr.equals("layout_height");
        if (attr.equals("id")) out.add("@+id/");
        if (relation || attr.equals("id")) for (String id : ids) out.add("@id/" + id);
        Map<String, Set<String>> resources = projectResources();
        String[] order = preferredTypes(attr);
        for (String type : order) {
            Set<String> names = resources.get(type);
            if (names != null) for (String name : names) out.add("@" + type + "/" + name);
        }
        for (Map.Entry<String, Set<String>> e : resources.entrySet()) {
            for (String name : e.getValue()) out.add("@" + e.getKey() + "/" + name);
        }
        if (!relation) for (String id : ids) out.add("@id/" + id);
        for (String color : BinaryTypes.staticFieldNames(index, "android/R$color")) out.add("@android:color/" + color);
        for (String type : new String[]{"string", "color", "drawable", "dimen", "style", "layout", "mipmap", "font", "anim", "menu", "xml", "raw"}) {
            out.add("@" + type + "/");
        }
        return out;
    }

    private static String[] preferredTypes(String attr) {
        String a = attr.toLowerCase();
        if (a.contains("color") || a.endsWith("tint")) return new String[]{"color"};
        if (a.equals("text") || a.equals("hint") || a.equals("title") || a.equals("contentdescription") || a.equals("helpertext")) return new String[]{"string"};
        if (a.equals("src") || a.equals("srccompat") || a.equals("background") || a.equals("icon") || a.contains("drawable") || a.contains("icon")) return new String[]{"drawable", "mipmap"};
        if (a.equals("layout") || a.equals("listitem")) return new String[]{"layout"};
        if (a.equals("style") || a.equals("theme") || a.contains("appearance")) return new String[]{"style"};
        if (a.contains("size") || a.contains("margin") || a.contains("padding") || a.contains("width") || a.contains("height") || a.contains("radius") || a.equals("elevation")) return new String[]{"dimen"};
        if (a.equals("fontfamily")) return new String[]{"font"};
        if (a.equals("menu")) return new String[]{"menu"};
        return new String[0];
    }

    private Map<String, Set<String>> projectResources() {
        Map<String, Set<String>> out = new HashMap<>();
        for (File res : project.resDirectories) {
            File[] dirs = res.listFiles(File::isDirectory);
            if (dirs == null) continue;
            for (File dir : dirs) {
                String dirName = dir.getName();
                String type = dirName.contains("-") ? dirName.substring(0, dirName.indexOf('-')) : dirName;
                File[] files = dir.listFiles(File::isFile);
                if (files == null) continue;
                if (type.equals("values")) {
                    for (File f : files) {
                        if (!f.getName().endsWith(".xml")) continue;
                        try {
                            String content = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                            Matcher m = RES_ENTRY.matcher(content);
                            while (m.find()) {
                                String kind = m.group(1);
                                if (kind.equals("item")) {
                                    if (m.group(3) == null) continue;
                                    kind = m.group(3);
                                }
                                if (kind.endsWith("-array")) kind = "array";
                                out.computeIfAbsent(kind, k -> new TreeSet<>()).add(m.group(2));
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } else {
                    for (File f : files) {
                        String name = f.getName();
                        if (name.endsWith(".9.png")) name = name.substring(0, name.length() - 6);
                        else if (name.lastIndexOf('.') > 0) name = name.substring(0, name.lastIndexOf('.'));
                        out.computeIfAbsent(type, k -> new TreeSet<>()).add(name);
                    }
                }
            }
        }
        // Sketchware's image / font managers
        if (project.scId != null) {
            String root = SketchwarePaths.getRootPath();
            addFileNames(out, "drawable", new File(root, "resources/images/" + project.scId));
            addFileNames(out, "font", new File(root, "resources/fonts/" + project.scId));
        }
        return out;
    }

    private static void addFileNames(Map<String, Set<String>> out, String type, File dir) {
        String[] names = dir.list();
        if (names == null) return;
        for (String name : names) {
            if (name.endsWith(".9.png")) name = name.substring(0, name.length() - 6);
            else if (name.lastIndexOf('.') > 0) name = name.substring(0, name.lastIndexOf('.'));
            out.computeIfAbsent(type, k -> new TreeSet<>()).add(name);
        }
    }

    private static boolean inComment(String text, int offset) {
        int open = text.lastIndexOf("<!--", offset);
        if (open < 0) return false;
        int close = text.indexOf("-->", open);
        return close < 0 || close + 3 > offset;
    }

}
