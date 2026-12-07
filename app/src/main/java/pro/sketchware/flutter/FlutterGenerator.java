package pro.sketchware.flutter;

import com.besome.sketch.beans.LayoutBean;
import com.besome.sketch.beans.TextBean;
import com.besome.sketch.beans.ViewBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the views of a Sketchware project (the Android widgets the user places in the designer) into a
 * Flutter app: {@code lib/main.dart} with one screen per activity, and {@code pubspec.yaml}.
 * <p>
 * The designer keeps showing Android widgets; this class maps each of them to the closest Flutter widget
 * (LinearLayout → Column/Row, ScrollView → SingleChildScrollView, Button → ElevatedButton, EditText →
 * TextField, ...) together with sizes, margins, paddings, colors, gravity and weights.
 * <p>
 * Model only (no Android APIs) so it can be unit tested; {@link FlutterProject#load} reads a project.
 */
public final class FlutterGenerator {

    /* View types (ViewBean + mod.agus.jcoderz.beans.ViewBeans) */
    static final int LINEAR = 0, RELATIVE = 1, HSCROLL = 2, BUTTON = 3, TEXTVIEW = 4, EDITTEXT = 5, IMAGEVIEW = 6,
            WEBVIEW = 7, PROGRESSBAR = 8, LISTVIEW = 9, SPINNER = 10, CHECKBOX = 11, VSCROLL = 12, SWITCH = 13,
            SEEKBAR = 14, CALENDAR = 15, FAB = 16, ADVIEW = 17, MAPVIEW = 18, RADIOBUTTON = 19, RATINGBAR = 20,
            VIDEOVIEW = 21, SEARCHVIEW = 22, AUTOCOMPLETE = 23, MULTIAUTOCOMPLETE = 24, GRIDVIEW = 25,
            ANALOGCLOCK = 26, DATEPICKER = 27, TIMEPICKER = 28, DIGITALCLOCK = 29, TABLAYOUT = 30, VIEWPAGER = 31,
            BOTTOMNAV = 32, BADGE = 33, PATTERNLOCK = 34, WAVESIDEBAR = 35, CARDVIEW = 36, COLLAPSINGTOOLBAR = 37,
            TEXTINPUTLAYOUT = 38, SWIPEREFRESH = 39, RADIOGROUP = 40, MATERIALBUTTON = 41, SIGNINBUTTON = 42,
            CIRCLEIMAGE = 43, LOTTIE = 44, YOUTUBE = 45, OTP = 46, CODEVIEW = 47, RECYCLERVIEW = 48;

    private static final int MATCH = LayoutBean.LAYOUT_MATCH_PARENT;
    private static final int WRAP = LayoutBean.LAYOUT_WRAP_CONTENT;

    private static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
            "abstract", "as", "assert", "async", "await", "base", "break", "case", "catch", "class", "const",
            "continue", "covariant", "default", "deferred", "do", "dynamic", "else", "enum", "export", "extends",
            "extension", "external", "factory", "false", "final", "finally", "for", "function", "get", "hide",
            "if", "implements", "import", "in", "interface", "is", "late", "library", "mixin", "new", "null",
            "of", "on", "operator", "part", "required", "rethrow", "return", "sealed", "set", "show", "static",
            "super", "switch", "sync", "this", "throw", "true", "try", "type", "typedef", "var", "void", "when",
            "while", "with", "yield",
            /* members of State / widgets */
            "build", "context", "dispose", "initState", "mounted", "setState", "widget", "key", "debugLabel"));

    /** One activity of the project. */
    public static final class Screen {
        public String fileName = "main";
        public String className = "MainScreen";
        public String route = "/";
        public String title = "";
        public boolean toolbar = true;
        public boolean fullscreen;
        public List<ViewBean> views = new ArrayList<>();
        public List<ViewBean> drawerViews;
        public ViewBean fab;
        /** ids of views that have an onClick event in the logic editor */
        public Set<String> clickEvents = new HashSet<>();
    }

    /** What the generator needs to know about a project. */
    public static final class Project {
        public String appName = "Sketchware App";
        public String packageName = "com.my.newproject";
        public String versionName = "1.0";
        public String versionCode = "1";
        public int colorPrimary = 0xff008dcd;
        public int colorAccent = 0xff008dcd;
        public List<Screen> screens = new ArrayList<>();
        /** custom view (ListView item) name → its views */
        public Map<String, List<ViewBean>> customViews = new HashMap<>();
        /** image resource name → file name in assets/images (with extension) */
        public Map<String, String> images = new LinkedHashMap<>();
        /** font name → file name in assets/fonts (with extension) */
        public Map<String, String> fonts = new LinkedHashMap<>();
    }

    private final Project project;
    private boolean usesWebView;
    private boolean usesPlaceholder;
    private final Set<String> usedFonts = new HashSet<>();

    /* per screen */
    private Screen screen;
    private LinkedHashMap<String, String> fields;
    private List<String> disposals;
    private LinkedHashMap<String, String> methods;
    private Map<String, List<ViewBean>> children;
    private Map<String, ViewBean> byId;

    public FlutterGenerator(Project project) {
        this.project = project;
    }

    // ------------------------------------------------------------------ public API

    /** @return {@code lib/main.dart} */
    public String mainDart() {
        StringBuilder screensCode = new StringBuilder();
        for (Screen s : project.screens) {
            screensCode.append('\n').append(screenClass(s));
        }
        StringBuilder out = new StringBuilder();
        out.append("// Generated by Sketchware Arena from the project's design.\n")
                .append("// Each Sketchware activity is a screen (route); the Android widgets of the designer are\n")
                .append("// converted to the equivalent Flutter widgets.\n\n")
                .append("import 'package:flutter/material.dart';\n");
        if (usesWebView) out.append("import 'package:webview_flutter/webview_flutter.dart';\n");
        out.append("\nvoid main() {\n  runApp(const SketchwareApp());\n}\n\n");

        Screen first = project.screens.isEmpty() ? null : project.screens.get(0);
        StringBuilder routes = new StringBuilder();
        for (Screen s : project.screens) {
            routes.append("        ").append(str(s.route)).append(": (context) => const ").append(s.className).append("(),\n");
        }
        out.append("class SketchwareApp extends StatelessWidget {\n")
                .append("  const SketchwareApp({super.key});\n\n")
                .append("  @override\n")
                .append("  Widget build(BuildContext context) {\n")
                .append("    return MaterialApp(\n")
                .append("      title: ").append(str(project.appName)).append(",\n")
                .append("      debugShowCheckedModeBanner: false,\n")
                .append("      theme: ThemeData(\n")
                .append("        colorScheme: ColorScheme.fromSeed(seedColor: ").append(color(project.colorPrimary)).append("),\n")
                .append("        useMaterial3: true,\n")
                .append("      ),\n")
                .append("      initialRoute: ").append(str(first == null ? "/" : first.route)).append(",\n")
                .append("      routes: {\n").append(routes)
                .append("      },\n")
                .append("    );\n")
                .append("  }\n")
                .append("}\n");
        if (first == null) {
            out.append("\n// The project has no activities.\n");
        }
        out.append(screensCode);
        if (usesPlaceholder) {
            out.append("""

                    /// Shown for Android widgets that have no Flutter equivalent yet (AdView, MapView, ...).
                    class SketchPlaceholder extends StatelessWidget {
                      const SketchPlaceholder(this.name, {super.key});

                      final String name;

                      @override
                      Widget build(BuildContext context) {
                        return Container(
                          padding: const EdgeInsets.all(8),
                          decoration: BoxDecoration(
                            border: Border.all(color: Colors.grey),
                            borderRadius: BorderRadius.circular(4),
                          ),
                          child: Text(name, style: const TextStyle(color: Colors.grey)),
                        );
                      }
                    }
                    """);
        }
        return out.toString();
    }

    /** @return {@code pubspec.yaml}; call after {@link #mainDart()} (dependencies depend on the widgets used) */
    public String pubspec() {
        StringBuilder out = new StringBuilder();
        out.append("# Generated by Sketchware Arena\n")
                .append("name: ").append(packageName(project.packageName)).append('\n')
                .append("description: ").append(yaml(project.appName + " - made with Sketchware Arena")).append('\n')
                .append("publish_to: 'none'\n")
                .append("version: ").append(version(project.versionName, project.versionCode)).append("\n\n")
                .append("environment:\n")
                .append("  sdk: '>=3.9.0 <4.0.0'\n\n")
                .append("dependencies:\n")
                .append("  flutter:\n")
                .append("    sdk: flutter\n")
                .append("  cupertino_icons: ^1.0.8\n");
        if (usesWebView) out.append("  webview_flutter: ^4.10.0\n");
        out.append("\ndev_dependencies:\n")
                .append("  flutter_test:\n")
                .append("    sdk: flutter\n\n")
                .append("flutter:\n")
                .append("  uses-material-design: true\n");
        if (!project.images.isEmpty()) {
            out.append("  assets:\n    - assets/images/\n");
        }
        List<String> fonts = new ArrayList<>();
        for (String font : usedFonts) {
            if (project.fonts.containsKey(font)) fonts.add(font);
        }
        Collections.sort(fonts);
        if (!fonts.isEmpty()) {
            out.append("  fonts:\n");
            for (String font : fonts) {
                out.append("    - family: ").append(font).append('\n')
                        .append("      fonts:\n")
                        .append("        - asset: assets/fonts/").append(project.fonts.get(font)).append('\n');
            }
        }
        return out.toString();
    }

    /** Fonts used by the generated code (assets/fonts must contain them). */
    public Set<String> usedFonts() {
        return usedFonts;
    }

    /**
     * Shell script that adds and configures the Android runner ({@code flutter create}) of the generated
     * project: application id and label. {@code --no-ndk} removes the NDK requirement (ARM hosts).
     */
    public String configureAndroidScript() {
        String pkg = project.packageName == null || project.packageName.isEmpty() ? "com.my.newproject" : project.packageName;
        int dot = pkg.lastIndexOf('.');
        String org = dot > 0 ? pkg.substring(0, dot) : "com.sketchware";
        String label = project.appName == null || project.appName.isEmpty() ? "App" : project.appName;
        String xmlLabel = label.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        return "#!/bin/bash\n"
                + "# Generated by Sketchware Arena: adds/configures the Android runner of this Flutter project.\n"
                + "# Usage: bash sketchware/configure_android.sh [--no-ndk]   (run in the project folder)\n"
                + "set -e\n"
                + "ORG=" + shell(org) + "\n"
                + "NAME=" + shell(packageName(pkg)) + "\n"
                + "PKG=" + shell(pkg) + "\n"
                + "LABEL=" + shell(xmlLabel) + "\n"
                + """
                if [ ! -f android/app/src/main/AndroidManifest.xml ]; then
                  echo "Creating the Android runner (flutter create)"
                  flutter create --org "$ORG" --project-name "$NAME" --platforms android --no-pub .
                  rm -f test/widget_test.dart
                fi
                G=android/app/build.gradle.kts
                [ -f "$G" ] || G=android/app/build.gradle
                sed -i -E "s#(applicationId[[:space:]]*=?[[:space:]]*)\\"[^\\"]*\\"#\\1\\"$PKG\\"#" "$G"
                if [ "$1" = "--no-ndk" ]; then
                  # The NDK isn't available for ARM Linux hosts: debug builds don't need it
                  sed -i -E '/ndkVersion/d' "$G"
                fi
                LABEL_SED=$(printf '%s' "$LABEL" | sed -e 's/[\\\\&#]/\\\\&/g')
                sed -i -E "s#android:label=\\"[^\\"]*\\"#android:label=\\"$LABEL_SED\\"#" android/app/src/main/AndroidManifest.xml
                echo "Android runner: $PKG"
                """;
    }

    // ------------------------------------------------------------------ screens

    private String screenClass(Screen s) {
        screen = s;
        fields = new LinkedHashMap<>();
        disposals = new ArrayList<>();
        methods = new LinkedHashMap<>();

        index(s.views);
        String body = rootColumn(rootsOf(s.views));
        String drawer = null;
        if (s.drawerViews != null) {
            index(s.drawerViews);
            drawer = call("Drawer", "child: " + call("SafeArea", "child: " + call("SingleChildScrollView",
                    "child: " + flex(true, rootsOf(s.drawerViews), 0, new Ctx(1, true, false), false))));
        }
        String fab = null;
        if (s.fab != null) {
            ViewBean f = s.fab;
            String icon = imageWidget(f.image == null ? null : f.image.resName, null, false);
            if (icon == null) icon = "Icon(Icons.add)";
            fab = call("FloatingActionButton",
                    "onPressed: " + clickHandler(f.id, true),
                    "backgroundColor: " + color(isSet(f.layout.backgroundColor) ? f.layout.backgroundColor : project.colorAccent),
                    "foregroundColor: Colors.white",
                    "child: " + icon);
        }

        List<String> scaffold = new ArrayList<>();
        if (s.toolbar && !s.fullscreen) {
            scaffold.add("appBar: " + call("AppBar",
                    "title: Text(" + str(s.title) + ")",
                    "backgroundColor: " + color(project.colorPrimary),
                    "foregroundColor: Colors.white"));
        }
        if (drawer != null) scaffold.add("drawer: " + drawer);
        scaffold.add("body: " + call("SafeArea", "child: " + body));
        if (fab != null) scaffold.add("floatingActionButton: " + fab);

        StringBuilder out = new StringBuilder();
        out.append("/// ").append(s.fileName).append(".xml (").append(activityName(s.fileName)).append(")\n");
        out.append("class ").append(s.className).append(" extends StatefulWidget {\n")
                .append("  const ").append(s.className).append("({super.key});\n\n")
                .append("  @override\n")
                .append("  State<").append(s.className).append("> createState() => _").append(s.className).append("State();\n")
                .append("}\n\n");
        out.append("class _").append(s.className).append("State extends State<").append(s.className).append("> {\n");
        for (String field : fields.values()) {
            out.append("  ").append(field).append('\n');
        }
        if (!fields.isEmpty()) out.append('\n');
        if (!disposals.isEmpty()) {
            out.append("  @override\n  void dispose() {\n");
            for (String d : disposals) out.append("    ").append(d).append('\n');
            out.append("    super.dispose();\n  }\n\n");
        }
        out.append("  @override\n")
                .append("  Widget build(BuildContext context) {\n")
                .append("    return ").append(indentRest(call("Scaffold", scaffold.toArray(new String[0])), "    ")).append(";\n")
                .append("  }\n");
        for (String method : methods.values()) {
            out.append('\n').append(indent(method, "  ")).append('\n');
        }
        out.append("}\n");
        return out.toString();
    }

    private void index(List<ViewBean> views) {
        children = new LinkedHashMap<>();
        byId = new HashMap<>();
        for (ViewBean v : views) {
            if (v == null || v.id == null) continue;
            byId.put(v.id, v);
        }
        for (ViewBean v : views) {
            if (v == null || v.id == null) continue;
            String parent = isRoot(v) ? "" : v.parent;
            children.computeIfAbsent(parent, k -> new ArrayList<>()).add(v);
        }
        for (List<ViewBean> list : children.values()) {
            list.sort((a, b) -> Integer.compare(a.index, b.index));
        }
    }

    private boolean isRoot(ViewBean v) {
        return v.parent == null || v.parent.isEmpty() || v.parent.equals("root") || !byId.containsKey(v.parent);
    }

    private List<ViewBean> rootsOf(List<ViewBean> views) {
        List<ViewBean> roots = children.get("");
        return roots == null ? new ArrayList<>() : roots;
    }

    private String rootColumn(List<ViewBean> roots) {
        // The root of every Sketchware layout is a vertical, match_parent LinearLayout
        return call("SizedBox",
                "width: double.infinity",
                "child: " + flex(true, roots, 0, new Ctx(1, true, true), true));
    }

    // ------------------------------------------------------------------ layout

    /** Layout context of the children of a view group. */
    private static final class Ctx {
        /** 0 = stack, 1 = vertical, 2 = horizontal */
        final int axis;
        /** width available to children is bounded */
        final boolean wB;
        /** height available to children is bounded */
        final boolean hB;
        /** inside a ListView/GridView item: no state */
        boolean item;
        /** id of the RadioGroup the children belong to */
        String radioGroup;

        Ctx(int axis, boolean wB, boolean hB) {
            this.axis = axis;
            this.wB = wB;
            this.hB = hB;
        }

        Ctx child(int axis, boolean wB, boolean hB) {
            Ctx c = new Ctx(axis, wB, hB);
            c.item = item;
            c.radioGroup = radioGroup;
            return c;
        }
    }

    /** Column/Row of {@code views}; {@code mainMax} = take all the space of the main axis. */
    private String flex(boolean vertical, List<ViewBean> views, int gravity, Ctx ctx, boolean mainMax) {
        List<String> args = new ArrayList<>();
        int h = gravity & 0x07, v = gravity & 0x70;
        int main = vertical ? (v == 0x10 ? 1 : v == 0x50 ? 2 : 0) : (h == 1 ? 1 : h == 5 ? 2 : 0);
        int cross = vertical ? (h == 1 ? 1 : h == 5 ? 2 : 0) : (v == 0x10 ? 1 : v == 0x50 ? 2 : 0);
        if (main != 0) args.add("mainAxisAlignment: MainAxisAlignment." + (main == 1 ? "center" : "end"));
        args.add("crossAxisAlignment: CrossAxisAlignment." + (cross == 1 ? "center" : cross == 2 ? "end" : "start"));
        if (!mainMax) args.add("mainAxisSize: MainAxisSize.min");
        List<String> items = new ArrayList<>();
        for (ViewBean child : views) {
            items.add(view(child, ctx));
        }
        args.add("children: " + list(items));
        return call(vertical ? "Column" : "Row", args.toArray(new String[0]));
    }

    private String stack(List<ViewBean> views, int gravity, Ctx ctx) {
        List<String> items = new ArrayList<>();
        for (ViewBean child : views) {
            String w = view(child, ctx);
            String align = relativeAlignment(child);
            if (align != null) w = call("Align", "alignment: " + align, "child: " + w);
            items.add(w);
        }
        String alignment = gravity == 0 ? null : "alignment: " + alignment(gravity);
        return call("Stack", alignment, "children: " + list(items));
    }

    /** RelativeLayout rules of a child (only the "align to parent" ones can be expressed in a Stack). */
    private static String relativeAlignment(ViewBean v) {
        Map<String, String> attrs = v.parentAttributes;
        if (attrs == null || attrs.isEmpty()) return null;
        int x = -1, y = -1;
        boolean any = false;
        for (Map.Entry<String, String> e : attrs.entrySet()) {
            if (!"true".equals(e.getValue())) continue;
            String key = e.getKey().replace("android:", "");
            switch (key) {
                case "layout_centerInParent" -> {
                    x = 0;
                    y = 0;
                }
                case "layout_centerHorizontal" -> x = 0;
                case "layout_centerVertical" -> y = 0;
                case "layout_alignParentRight", "layout_alignParentEnd" -> x = 1;
                case "layout_alignParentBottom" -> y = 1;
                case "layout_alignParentLeft", "layout_alignParentStart", "layout_alignParentTop" -> {
                }
                default -> {
                    continue;
                }
            }
            any = true;
        }
        if (!any || (x == -1 && y == -1)) return null;
        return "Alignment(" + x + ", " + y + ")";
    }

    private static String alignment(int gravity) {
        int h = gravity & 0x07, v = gravity & 0x70;
        String vy = v == 0x10 ? "center" : v == 0x50 ? "bottom" : "top";
        String hx = h == 1 ? "Center" : h == 5 ? "Right" : "Left";
        if (vy.equals("center")) return hx.equals("Center") ? "Alignment.center" : "Alignment.center" + hx;
        return "Alignment." + vy + hx;
    }

    /** One view with its size, margins, paddings, background and weight, laid out in {@code ctx}. */
    private String view(ViewBean v, Ctx ctx) {
        LayoutBean l = v.layout == null ? new LayoutBean() : v.layout;
        boolean wMatch = l.width == MATCH, hMatch = l.height == MATCH;
        boolean wFixed = l.width >= 0, hFixed = l.height >= 0;

        boolean expanded = false;
        int flexValue = Math.max(1, l.weight);
        if (ctx.axis == 1 && (l.weight > 0 || hMatch) && ctx.hB) expanded = true;
        if (ctx.axis == 2 && (l.weight > 0 || wMatch) && ctx.wB) expanded = true;

        /* constraints the content of this view gets */
        boolean wB, hB;
        if (ctx.axis == 1) {
            wB = ctx.wB || wFixed;
            hB = hFixed || expanded;
        } else if (ctx.axis == 2) {
            wB = wFixed || expanded;
            hB = ctx.hB || hFixed;
        } else {
            wB = wFixed || (wMatch && ctx.wB);
            hB = hFixed || (hMatch && ctx.hB);
        }

        Double width = null, height = null;
        if (wFixed) width = (double) l.width;
        else if (wMatch && !(ctx.axis == 2) && ctx.wB) width = Double.POSITIVE_INFINITY;
        if (hFixed) height = (double) l.height;
        else if (hMatch && ctx.axis != 1 && ctx.hB) height = Double.POSITIVE_INFINITY;
        if (expanded) {
            /* the Expanded decides the main axis size */
            if (ctx.axis == 1) height = null;
            else width = null;
        }

        String content = content(v, ctx, wB || width != null, hB || height != null,
                wMatch || wFixed || (expanded && ctx.axis == 2), hMatch || hFixed || (expanded && ctx.axis == 1));

        /* widgets that need a bounded size */
        if (needsWidth(v) && width == null && !(expanded && ctx.axis == 2) && !(ctx.axis != 2 && ctx.wB)) {
            if (ctx.axis == 2 && ctx.wB) {
                expanded = true;
                flexValue = Math.max(1, l.weight);
            } else {
                width = 220d;
            }
        }
        if (needsHeight(v) && height == null && !(expanded && ctx.axis == 1)) {
            height = 250d;
        }

        boolean ownBackground = v.type == BUTTON || v.type == MATERIALBUTTON || v.type == CARDVIEW || v.type == FAB;
        String bg = ownBackground ? null : background(l);
        String padding = edgeInsets(l.paddingLeft, l.paddingTop, l.paddingRight, l.paddingBottom);
        String margin = edgeInsets(l.marginLeft, l.marginTop, l.marginRight, l.marginBottom);
        if (v.type == BUTTON || v.type == MATERIALBUTTON) {
            /* paddings are part of the button's style */
            padding = null;
        }

        String w = content;
        if (screen != null && !ctx.item && screen.clickEvents.contains(v.id) && !isClickable(v)) {
            w = call("InkWell", "onTap: " + clickHandler(v.id, true), "child: " + w);
        }
        if (width != null || height != null || bg != null || padding != null || margin != null) {
            List<String> args = new ArrayList<>();
            if (width != null) args.add("width: " + dim(width));
            if (height != null) args.add("height: " + dim(height));
            if (margin != null) args.add("margin: " + margin);
            if (padding != null) args.add("padding: " + padding);
            if (bg != null) args.add(bg);
            args.add("child: " + w);
            w = call("Container", args.toArray(new String[0]));
        }
        if (v.alpha > 0f && v.alpha < 1f) {
            w = call("Opacity", "opacity: " + num(v.alpha), "child: " + w);
        }
        if (v.image != null && v.image.rotate != 0 && (v.type == IMAGEVIEW || v.type == CIRCLEIMAGE)) {
            w = call("Transform.rotate", "angle: " + v.image.rotate + " * 3.141592653589793 / 180", "child: " + w);
        }
        /* layout_gravity */
        int lg = l.layoutGravity;
        if (lg != 0 && !expanded) {
            if (ctx.axis == 1 && ctx.wB && (lg & 0x07) != 0 && (lg & 0x07) != 3) {
                w = call("Align", "alignment: " + ((lg & 0x07) == 1 ? "Alignment.center" : "Alignment.centerRight"),
                        "heightFactor: 1", "child: " + w);
            } else if (ctx.axis == 2 && ctx.hB && (lg & 0x70) != 0 && (lg & 0x70) != 0x30) {
                w = call("Align", "alignment: " + ((lg & 0x70) == 0x10 ? "Alignment.center" : "Alignment.bottomCenter"),
                        "widthFactor: 1", "child: " + w);
            } else if (ctx.axis == 0) {
                w = call("Align", "alignment: " + alignment(lg), "child: " + w);
            }
        }
        if (expanded) {
            w = flexValue == 1 ? call("Expanded", "child: " + w) : call("Expanded", "flex: " + flexValue, "child: " + w);
        }
        return w;
    }

    private static boolean needsWidth(ViewBean v) {
        return switch (v.type) {
            case EDITTEXT, AUTOCOMPLETE, MULTIAUTOCOMPLETE, SEARCHVIEW, SEEKBAR, OTP, TEXTINPUTLAYOUT, TABLAYOUT,
                 BOTTOMNAV, CALENDAR, DATEPICKER, LISTVIEW, GRIDVIEW, RECYCLERVIEW, WEBVIEW, VIEWPAGER, VIDEOVIEW,
                 MAPVIEW, YOUTUBE -> true;
            case PROGRESSBAR -> isHorizontalProgress(v);
            default -> false;
        };
    }

    private static boolean needsHeight(ViewBean v) {
        return switch (v.type) {
            case WEBVIEW, VIEWPAGER, VIDEOVIEW, MAPVIEW, YOUTUBE -> true;
            default -> false;
        };
    }

    private static boolean isClickable(ViewBean v) {
        return switch (v.type) {
            case BUTTON, MATERIALBUTTON, FAB, CHECKBOX, SWITCH, RADIOBUTTON, SIGNINBUTTON -> true;
            default -> false;
        };
    }

    private static boolean isHorizontalProgress(ViewBean v) {
        return v.progressStyle != null && v.progressStyle.toLowerCase(Locale.ROOT).contains("horizontal");
    }

    private String background(LayoutBean l) {
        String image = l.backgroundResource == null || l.backgroundResource.isEmpty() || "NONE".equals(l.backgroundResource)
                ? null : project.images.get(l.backgroundResource);
        boolean hasColor = l.backgroundColor != 0 && isSet(l.backgroundColor);
        if (image == null) return hasColor ? "color: " + color(l.backgroundColor) : null;
        List<String> args = new ArrayList<>();
        if (hasColor) args.add("color: " + color(l.backgroundColor));
        args.add("image: " + call("DecorationImage", "image: AssetImage(" + str("assets/images/" + image) + ")", "fit: BoxFit.cover"));
        return "decoration: " + call("BoxDecoration", args.toArray(new String[0]));
    }

    // ------------------------------------------------------------------ widgets

    /**
     * The widget itself (without size/margin decorations).
     *
     * @param wB      width given to the widget is bounded
     * @param hB      height given to the widget is bounded
     * @param wFill   the widget fills its width (match_parent / fixed / expanded)
     * @param hFill   the widget fills its height
     */
    private String content(ViewBean v, Ctx ctx, boolean wB, boolean hB, boolean wFill, boolean hFill) {
        LayoutBean l = v.layout == null ? new LayoutBean() : v.layout;
        TextBean t = v.text == null ? new TextBean() : v.text;
        String id = ident(v.id);
        List<ViewBean> kids = children.getOrDefault(v.id, Collections.emptyList());
        boolean enabled = v.enabled != 0;

        switch (v.type) {
            case LINEAR, COLLAPSINGTOOLBAR, TEXTINPUTLAYOUT, RADIOGROUP -> {
                boolean vertical = l.orientation == LayoutBean.ORIENTATION_VERTICAL
                        || v.type == COLLAPSINGTOOLBAR || v.type == TEXTINPUTLAYOUT
                        || (v.type == RADIOGROUP && l.orientation != LayoutBean.ORIENTATION_HORIZONTAL);
                Ctx c = ctx.child(vertical ? 1 : 2, wB, hB);
                if (v.type == RADIOGROUP) {
                    c.radioGroup = v.id;
                    String group = radioGroup(v.id, kids, ctx.item);
                    return call("RadioGroup<String>", group, "child: " + flex(vertical, kids, l.gravity, c, vertical ? hFill : wFill));
                }
                return flex(vertical, kids, l.gravity, c, vertical ? hFill : wFill);
            }
            case RELATIVE -> {
                return stack(kids, l.gravity, ctx.child(0, wB, hB));
            }
            case VSCROLL, SWIPEREFRESH -> {
                Ctx c = ctx.child(1, wB, false);
                String column = flex(true, kids, l.gravity, c, false);
                if (wFill && wB) column = call("SizedBox", "width: double.infinity", "child: " + column);
                if (v.type == SWIPEREFRESH) {
                    return call("RefreshIndicator",
                            "onRefresh: () async {}",
                            "child: " + call("SingleChildScrollView",
                                    "physics: const AlwaysScrollableScrollPhysics()", "child: " + column));
                }
                return call("SingleChildScrollView", "child: " + column);
            }
            case HSCROLL -> {
                Ctx c = ctx.child(2, false, hB);
                return call("SingleChildScrollView", "scrollDirection: Axis.horizontal",
                        "child: " + flex(false, kids, l.gravity, c, false));
            }
            case CARDVIEW -> {
                Ctx c = ctx.child(1, wB, hB);
                String col = kids.isEmpty() ? "SizedBox(width: 48, height: 48)" : flex(true, kids, l.gravity, c, hFill);
                boolean hasColor = l.backgroundColor != 0 && isSet(l.backgroundColor);
                return call("Card", "margin: EdgeInsets.zero", hasColor ? "color: " + color(l.backgroundColor) : null,
                        "clipBehavior: Clip.antiAlias", "child: " + col);
            }
            case BUTTON, MATERIALBUTTON, SIGNINBUTTON -> {
                String handler = enabled ? clickHandler(v.id, !ctx.item) : "null";
                List<String> style = new ArrayList<>();
                if (l.backgroundColor != 0 && isSet(l.backgroundColor)) style.add("backgroundColor: " + color(l.backgroundColor));
                if (isSet(t.textColor) && t.textColor != 0) style.add("foregroundColor: " + color(t.textColor));
                String padding = edgeInsets(l.paddingLeft, l.paddingTop, l.paddingRight, l.paddingBottom);
                if (padding != null) style.add("padding: " + padding);
                String kind = v.type == MATERIALBUTTON ? "FilledButton" : v.type == SIGNINBUTTON ? "OutlinedButton" : "ElevatedButton";
                String label = v.type == SIGNINBUTTON && (t.text == null || t.text.isEmpty()) ? "Sign in with Google" : t.text;
                return call(kind,
                        "onPressed: " + handler,
                        style.isEmpty() ? null : "style: " + call(kind + ".styleFrom", style.toArray(new String[0])),
                        "child: " + text(label, t, l.gravity, false));
            }
            case TEXTVIEW -> {
                return text(t.text, t, l.gravity, true);
            }
            case EDITTEXT, AUTOCOMPLETE, MULTIAUTOCOMPLETE, SEARCHVIEW, OTP -> {
                return textField(v, t, ctx);
            }
            case IMAGEVIEW, CIRCLEIMAGE -> {
                String fit = boxFit(v.image == null ? null : v.image.scaleType);
                String img = imageWidget(v.image == null ? null : v.image.resName, fit, v.type == CIRCLEIMAGE);
                if (img == null) img = "Icon(Icons.image, size: 48, color: Colors.grey)";
                if (v.type == CIRCLEIMAGE) img = call("ClipOval", "child: " + img);
                return img;
            }
            case WEBVIEW -> {
                if (ctx.item) return placeholder("WebView");
                usesWebView = true;
                field(id, "late final WebViewController " + id + " = WebViewController()\n"
                        + "    ..setJavaScriptMode(JavaScriptMode.unrestricted)\n"
                        + "    ..loadHtmlString('<html><body></body></html>');");
                return "WebViewWidget(controller: " + id + ")";
            }
            case PROGRESSBAR -> {
                if (isHorizontalProgress(v)) {
                    String value = v.max > 0 ? num(Math.max(0, Math.min(1, v.progress / (double) v.max))) : null;
                    return value == null || "true".equals(v.indeterminate) ? "LinearProgressIndicator()"
                            : "LinearProgressIndicator(value: " + value + ")";
                }
                return "CircularProgressIndicator()";
            }
            case LISTVIEW, RECYCLERVIEW, GRIDVIEW -> {
                return listView(v, ctx);
            }
            case SPINNER -> {
                if (ctx.item) return "DropdownButton<String>(items: const [], onChanged: null)";
                field(id + "Items", "List<String> " + id + "Items = [];");
                field(id + "Value", "String? " + id + "Value;");
                return call("DropdownButton<String>",
                        "value: " + id + "Value",
                        "items: " + id + "Items.map((e) => DropdownMenuItem(value: e, child: Text(e))).toList()",
                        "onChanged: " + (enabled ? "(value) => setState(() => " + id + "Value = value)" : "null"));
            }
            case CHECKBOX, SWITCH -> {
                String value;
                String onChanged;
                if (ctx.item) {
                    value = v.checked == 1 ? "true" : "false";
                    onChanged = "(value) {}";
                } else {
                    field(id, "bool " + id + " = " + (v.checked == 1) + ";");
                    value = id;
                    onChanged = enabled ? "(value) => setState(() => " + id + " = value" + (v.type == CHECKBOX ? " ?? false" : "") + ")" : "null";
                }
                String control = call(v.type == CHECKBOX ? "Checkbox" : "Switch", "value: " + value, "onChanged: " + onChanged);
                String label = t.text == null || t.text.isEmpty() ? null : text(t.text, t, 0, false);
                if (label == null) return control;
                List<String> row = v.type == CHECKBOX ? Arrays.asList(control, label) : Arrays.asList(label, control);
                return call("Row", "mainAxisSize: MainAxisSize.min", "children: " + list(row));
            }
            case RADIOBUTTON -> {
                String radio = "Radio<String>(value: " + str(v.id) + ")";
                String label = t.text == null || t.text.isEmpty() ? null : text(t.text, t, 0, false);
                String w = label == null ? radio
                        : call("Row", "mainAxisSize: MainAxisSize.min", "children: " + list(Arrays.asList(radio, label)));
                if (ctx.radioGroup == null) {
                    /* a RadioButton outside of a RadioGroup is its own group */
                    w = call("RadioGroup<String>", radioGroup(v.id, Collections.singletonList(v), ctx.item), "child: " + w);
                }
                return w;
            }
            case SEEKBAR -> {
                double max = v.max > 0 ? v.max : 100;
                if (ctx.item) return "Slider(value: " + num(Math.min(v.progress, max)) + ", max: " + num(max) + ", onChanged: (value) {})";
                field(id, "double " + id + " = " + num(Math.max(0, Math.min(v.progress, max))) + ";");
                return call("Slider", "value: " + id, "max: " + num(max),
                        "onChanged: " + (enabled ? "(value) => setState(() => " + id + " = value)" : "null"));
            }
            case CALENDAR, DATEPICKER -> {
                return call("CalendarDatePicker",
                        "initialDate: DateTime.now()",
                        "firstDate: DateTime(1900)",
                        "lastDate: DateTime(2100)",
                        "onDateChanged: (date) {}");
            }
            case TIMEPICKER -> {
                return call("OutlinedButton.icon",
                        "icon: const Icon(Icons.access_time)",
                        "label: const Text('Pick a time')",
                        "onPressed: () => showTimePicker(context: context, initialTime: TimeOfDay.now())");
            }
            case DIGITALCLOCK -> {
                return call("StreamBuilder<DateTime>",
                        "stream: Stream.periodic(const Duration(seconds: 1), (_) => DateTime.now())",
                        "builder: (context, snapshot) => Text(TimeOfDay.fromDateTime(snapshot.data ?? DateTime.now()).format(context)"
                                + (t.textSize > 0 ? ", style: TextStyle(fontSize: " + t.textSize + ")" : "") + ")");
            }
            case ANALOGCLOCK -> {
                return "Icon(Icons.access_time, size: 96)";
            }
            case RATINGBAR -> {
                int stars = intAttr(v.inject, "numStars", 5);
                if (ctx.item) {
                    return "Row(mainAxisSize: MainAxisSize.min, children: List.generate(" + stars
                            + ", (i) => const Icon(Icons.star_border, color: Colors.amber)))";
                }
                field(id, "double " + id + " = 0;");
                return call("Row", "mainAxisSize: MainAxisSize.min",
                        "children: List.generate(" + stars + ", (i) => " + call("IconButton",
                                "icon: Icon(i < " + id + " ? Icons.star : Icons.star_border, color: Colors.amber)",
                                "onPressed: () => setState(() => " + id + " = i + 1.0)") + ")");
            }
            case TABLAYOUT -> {
                return call("DefaultTabController", "length: 3",
                        "child: TabBar(tabs: const [Tab(text: 'Tab 1'), Tab(text: 'Tab 2'), Tab(text: 'Tab 3')])");
            }
            case VIEWPAGER -> {
                return "PageView(children: const [Center(child: Text('Page 1')), Center(child: Text('Page 2')), Center(child: Text('Page 3'))])";
            }
            case BOTTOMNAV -> {
                String selected = "0";
                String onSelected = "(index) {}";
                if (!ctx.item) {
                    field(id + "Index", "int " + id + "Index = 0;");
                    selected = id + "Index";
                    onSelected = "(index) => setState(() => " + id + "Index = index)";
                }
                return call("NavigationBar",
                        "selectedIndex: " + selected,
                        "onDestinationSelected: " + onSelected,
                        "destinations: const [\n"
                                + "  NavigationDestination(icon: Icon(Icons.home), label: 'Home'),\n"
                                + "  NavigationDestination(icon: Icon(Icons.search), label: 'Search'),\n"
                                + "  NavigationDestination(icon: Icon(Icons.person), label: 'Profile'),\n"
                                + "]");
            }
            case BADGE -> {
                return "Badge(label: Text(" + str(t.text == null || t.text.isEmpty() ? "1" : t.text) + "))";
            }
            case FAB -> {
                return call("FloatingActionButton", "onPressed: " + clickHandler(v.id, !ctx.item), "child: const Icon(Icons.add)");
            }
            default -> {
                if (!kids.isEmpty()) {
                    return flex(true, kids, l.gravity, ctx.child(1, wB, hB), hFill);
                }
                return placeholder(typeName(v));
            }
        }
    }

    private String text(String value, TextBean t, int gravity, boolean withColor) {
        List<String> args = new ArrayList<>();
        args.add(str(value == null ? "" : value));
        int h = gravity & 0x07;
        if (h == 1) args.add("textAlign: TextAlign.center");
        else if (h == 5) args.add("textAlign: TextAlign.right");
        if (t.singleLine == 1) {
            args.add("maxLines: 1");
            args.add("overflow: TextOverflow.ellipsis");
        } else if (t.line > 0) {
            args.add("maxLines: " + t.line);
        }
        String style = textStyle(t, withColor, false);
        if (style != null) args.add("style: " + style);
        return call("Text", args.toArray(new String[0]));
    }

    private String textStyle(TextBean t, boolean withColor, boolean hint) {
        List<String> args = new ArrayList<>();
        if (t.textSize > 0) args.add("fontSize: " + t.textSize);
        int c = hint ? t.hintColor : t.textColor;
        if (withColor && c != 0 && isSet(c)) args.add("color: " + color(c));
        if (!hint) {
            if (t.textType == TextBean.TEXT_TYPE_BOLD || t.textType == TextBean.TEXT_TYPE_BOLDITALIC) {
                args.add("fontWeight: FontWeight.bold");
            }
            if (t.textType == TextBean.TEXT_TYPE_ITALIC || t.textType == TextBean.TEXT_TYPE_BOLDITALIC) {
                args.add("fontStyle: FontStyle.italic");
            }
            if (t.textFont != null && !t.textFont.isEmpty() && !"default_font".equals(t.textFont)
                    && project.fonts.containsKey(t.textFont)) {
                usedFonts.add(t.textFont);
                args.add("fontFamily: " + str(t.textFont));
            }
        }
        if (args.isEmpty()) return null;
        return call("TextStyle", args.toArray(new String[0]));
    }

    private String textField(ViewBean v, TextBean t, Ctx ctx) {
        String id = ident(v.id);
        List<String> args = new ArrayList<>();
        if (!ctx.item) {
            field(id, "final TextEditingController " + id + " = TextEditingController("
                    + (t.text == null || t.text.isEmpty() ? "" : "text: " + str(t.text)) + ");");
            disposals.add(id + ".dispose();");
            args.add("controller: " + id);
        }
        boolean outlined = false;
        ViewBean parent = v.parent == null ? null : byId.get(v.parent);
        if (parent != null && parent.type == TEXTINPUTLAYOUT) outlined = true;
        List<String> deco = new ArrayList<>();
        String hint = t.hint == null ? "" : t.hint;
        if (outlined) {
            if (!hint.isEmpty()) deco.add("labelText: " + str(hint));
            deco.add("border: const OutlineInputBorder()");
        } else if (!hint.isEmpty()) {
            deco.add("hintText: " + str(hint));
            String hintStyle = textStyle(t, true, true);
            if (hintStyle != null && t.hintColor != 0 && isSet(t.hintColor)) deco.add("hintStyle: " + hintStyle);
        }
        if (v.type == SEARCHVIEW) {
            deco.add("prefixIcon: const Icon(Icons.search)");
            if (hint.isEmpty()) deco.add("hintText: 'Search'");
        }
        if (v.type == OTP) {
            deco.add("counterText: ''");
            if (hint.isEmpty()) deco.add("hintText: '••••••'");
        }
        if (!deco.isEmpty()) args.add("decoration: " + call("InputDecoration", deco.toArray(new String[0])));
        String style = textStyle(t, true, false);
        if (v.type == OTP) {
            args.add("textAlign: TextAlign.center");
            args.add("maxLength: 6");
            args.add("keyboardType: TextInputType.number");
            style = "const TextStyle(fontSize: 24, letterSpacing: 12)";
        } else {
            String keyboard = keyboardType(t.inputType);
            if (keyboard != null) args.add("keyboardType: " + keyboard);
        }
        boolean password = isPassword(t.inputType);
        if (password) args.add("obscureText: true");
        if (style != null) args.add("style: " + style);
        int h = (v.layout == null ? 0 : v.layout.gravity) & 0x07;
        if (h == 1 && v.type != OTP) args.add("textAlign: TextAlign.center");
        if (password || t.singleLine == 1 || v.type == SEARCHVIEW || v.type == OTP) {
            args.add("maxLines: 1");
        } else if (t.line > 0) {
            args.add("maxLines: " + t.line);
        } else {
            args.add("maxLines: null");
        }
        if (v.enabled == 0) args.add("enabled: false");
        return call("TextField", args.toArray(new String[0]));
    }

    private static String keyboardType(int inputType) {
        int cls = inputType & 0x0f;
        int variation = inputType & 0xff0;
        if (cls == 2) return (inputType & 0x2000) != 0 ? "const TextInputType.numberWithOptions(decimal: true)" : "TextInputType.number";
        if (cls == 3) return "TextInputType.phone";
        if (cls == 4) return "TextInputType.datetime";
        if (cls == 1 && variation == 0x20) return "TextInputType.emailAddress";
        if (cls == 1 && variation == 0x10) return "TextInputType.url";
        return null;
    }

    private static boolean isPassword(int inputType) {
        int cls = inputType & 0x0f;
        int variation = inputType & 0xff0;
        return (cls == 1 && (variation == 0x80 || variation == 0xe0 || variation == 0x90)) || (cls == 2 && variation == 0x10);
    }

    private String listView(ViewBean v, Ctx ctx) {
        String id = ident(v.id);
        String data = id + "Data";
        boolean grid = v.type == GRIDVIEW;
        String item;
        List<ViewBean> custom = v.customView == null || v.customView.isEmpty() || "none".equalsIgnoreCase(v.customView)
                ? null : project.customViews.get(v.customView);
        if (custom != null) {
            String method = "_build" + capitalize(id) + "Item";
            if (!methods.containsKey(method)) {
                /* the custom view is generated with its own index (it is a different layout file) */
                Map<String, List<ViewBean>> savedChildren = children;
                Map<String, ViewBean> savedById = byId;
                index(custom);
                Ctx itemCtx = new Ctx(1, true, false);
                itemCtx.item = true;
                String body = flex(true, rootsOf(custom), 0, itemCtx, false);
                children = savedChildren;
                byId = savedById;
                methods.put(method, "/// Item of " + v.id + " (custom view " + v.customView + ".xml).\n"
                        + "/// " + data + "[index] holds the data of the item.\n"
                        + "Widget " + method + "(BuildContext context, int index) {\n"
                        + "  return " + indentRest(body, "  ") + ";\n"
                        + "}");
            }
            item = "(context, index) => " + method + "(context, index)";
        } else {
            item = "(context, index) => ListTile(title: Text('${" + data + "[index]}'))";
        }
        if (ctx.item) {
            return placeholder(grid ? "GridView" : "ListView");
        }
        field(data, "List<Map<String, dynamic>> " + data + " = [];");
        if (grid) {
            int columns = intAttr(v.inject, "numColumns", 2);
            return call("GridView.builder",
                    "shrinkWrap: true",
                    "gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(crossAxisCount: " + Math.max(1, columns) + ")",
                    "itemCount: " + data + ".length",
                    "itemBuilder: " + item);
        }
        return call("ListView.builder",
                "shrinkWrap: true",
                "itemCount: " + data + ".length",
                "itemBuilder: " + item);
    }

    /** groupValue + onChanged of a RadioGroup (the selected RadioButton id is kept in the state). */
    private String radioGroup(String groupId, List<ViewBean> kids, boolean item) {
        String initial = null;
        for (ViewBean kid : kids) {
            if (kid.type == RADIOBUTTON && kid.checked == 1) initial = kid.id;
        }
        if (item) {
            return "groupValue: " + (initial == null ? "null" : str(initial)) + ",\nonChanged: (value) {}";
        }
        String var = ident(groupId) + "Value";
        field(var, "String? " + var + (initial == null ? "" : " = " + str(initial)) + ";");
        return "groupValue: " + var + ",\nonChanged: (value) => setState(() => " + var + " = value)";
    }

    /** {@code Image.asset} of an image resource, or null if the project has no such image. */
    private String imageWidget(String resName, String fit, boolean circle) {
        if (resName == null || resName.isEmpty() || "NONE".equals(resName)) return null;
        String file = project.images.get(resName);
        if (file == null) return null;
        List<String> args = new ArrayList<>();
        args.add(str("assets/images/" + file));
        if (circle) args.add("fit: BoxFit.cover");
        else if (fit != null) args.add("fit: " + fit);
        return call("Image.asset", args.toArray(new String[0]));
    }

    private static String boxFit(String scaleType) {
        if (scaleType == null) return null;
        return switch (scaleType) {
            case "CENTER" -> "BoxFit.none";
            case "CENTER_CROP" -> "BoxFit.cover";
            case "CENTER_INSIDE" -> "BoxFit.scaleDown";
            case "FIT_XY" -> "BoxFit.fill";
            case "FIT_CENTER", "FIT_START", "FIT_END" -> "BoxFit.contain";
            default -> null;
        };
    }

    /** Handler for the onClick event of a view: a method (created once) or an empty closure. */
    private String clickHandler(String viewId, boolean stateful) {
        if (screen == null || !stateful) return "() {}";
        String name = "on" + capitalize(ident(viewId)) + "Click";
        if (!methods.containsKey(name)) {
            boolean hasEvent = screen.clickEvents.contains(viewId);
            methods.put(name, "/// " + viewId + " onClick\n"
                    + "void " + name + "() {\n"
                    + (hasEvent ? "  // TODO: the blocks of this event aren't converted to Dart yet, write the code here.\n"
                    : "  // Called when " + viewId + " is clicked.\n")
                    + navigationHint()
                    + "}");
        }
        return name;
    }

    private String navigationHint() {
        for (Screen s : project.screens) {
            if (s != screen) {
                return "  // Open another screen: Navigator.pushNamed(context, " + str(s.route) + ");\n";
            }
        }
        return "";
    }

    private String placeholder(String name) {
        usesPlaceholder = true;
        return "SketchPlaceholder(" + str(name) + ")";
    }

    private void field(String name, String declaration) {
        fields.putIfAbsent(name, declaration);
    }

    private static String typeName(ViewBean v) {
        return switch (v.type) {
            case ADVIEW -> "AdView";
            case MAPVIEW -> "MapView";
            case VIDEOVIEW -> "VideoView";
            case PATTERNLOCK -> "PatternLockView";
            case WAVESIDEBAR -> "WaveSideBar";
            case LOTTIE -> "LottieAnimationView";
            case YOUTUBE -> "YouTubePlayerView";
            case CODEVIEW -> "CodeView";
            default -> v.convert != null && !v.convert.isEmpty() ? v.convert
                    : v.customView != null && !v.customView.isEmpty() ? v.customView : "View " + v.id;
        };
    }

    private static int intAttr(String inject, String attr, int fallback) {
        if (inject == null) return fallback;
        Matcher m = Pattern.compile(attr + "\\s*=\\s*\"(\\d+)\"").matcher(inject);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    // ------------------------------------------------------------------ code helpers

    static String call(String name, String... args) {
        List<String> list = new ArrayList<>();
        for (String a : args) if (a != null) list.add(a);
        if (list.isEmpty()) return name + "()";
        String flat = name + "(" + String.join(", ", list) + ")";
        if (flat.length() <= 80 && !flat.contains("\n")) return flat;
        StringBuilder sb = new StringBuilder(name).append("(\n");
        for (String a : list) sb.append(indent(a, "  ")).append(",\n");
        return sb.append(")").toString();
    }

    static String list(List<String> items) {
        if (items.isEmpty()) return "[]";
        String flat = "[" + String.join(", ", items) + "]";
        if (flat.length() <= 80 && !flat.contains("\n")) return flat;
        StringBuilder sb = new StringBuilder("[\n");
        for (String a : items) sb.append(indent(a, "  ")).append(",\n");
        return sb.append("]").toString();
    }

    static String indent(String code, String prefix) {
        StringBuilder sb = new StringBuilder();
        String[] lines = code.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            if (!lines[i].isEmpty()) sb.append(prefix).append(lines[i]);
        }
        return sb.toString();
    }

    /** Indents all lines but the first one. */
    static String indentRest(String code, String prefix) {
        int nl = code.indexOf('\n');
        if (nl < 0) return code;
        return code.substring(0, nl + 1) + indent(code.substring(nl + 1), prefix);
    }

    static String str(String value) {
        StringBuilder sb = new StringBuilder("'");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '$' -> sb.append("\\$");
                case '\n' -> sb.append("\\n");
                case '\r' -> {
                }
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('\'').toString();
    }

    static String color(int argb) {
        return String.format(Locale.US, "Color(0x%08X)", argb);
    }

    /** Sketchware stores "no color" as 0xffffff. */
    static boolean isSet(int color) {
        return color != 0xffffff;
    }

    static String edgeInsets(int left, int top, int right, int bottom) {
        if (left == 0 && top == 0 && right == 0 && bottom == 0) return null;
        if (left == top && top == right && right == bottom) return "EdgeInsets.all(" + left + ")";
        if (left == right && top == bottom) {
            if (top == 0) return "EdgeInsets.symmetric(horizontal: " + left + ")";
            if (left == 0) return "EdgeInsets.symmetric(vertical: " + top + ")";
            return "EdgeInsets.symmetric(horizontal: " + left + ", vertical: " + top + ")";
        }
        return "EdgeInsets.fromLTRB(" + left + ", " + top + ", " + right + ", " + bottom + ")";
    }

    static String dim(double value) {
        if (Double.isInfinite(value)) return "double.infinity";
        return num(value);
    }

    static String num(double value) {
        if (value == Math.rint(value)) return Long.toString((long) value);
        String s = String.format(Locale.US, "%.3f", value);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** A valid Dart identifier for a view id. */
    static String ident(String id) {
        if (id == null || id.isEmpty()) return "view";
        StringBuilder sb = new StringBuilder();
        for (char c : id.toCharArray()) {
            sb.append(Character.isLetterOrDigit(c) && c < 128 || c == '_' ? c : '_');
        }
        String s = sb.toString();
        if (Character.isDigit(s.charAt(0))) s = "v" + s;
        if (RESERVED.contains(s)) s = s + "View";
        return s;
    }

    static String capitalize(String s) {
        if (s.isEmpty()) return s;
        int i = 0;
        while (i < s.length() - 1 && s.charAt(i) == '_') i++;
        return Character.toUpperCase(s.charAt(i)) + s.substring(i + 1);
    }

    static String activityName(String fileName) {
        StringBuilder sb = new StringBuilder();
        for (String part : fileName.split("_")) {
            if (!part.isEmpty()) sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb + "Activity";
    }

    /** Dart package name (lowercase_with_underscores) from the last part of the Android package. */
    public static String packageName(String androidPackage) {
        String last = androidPackage == null ? "" : androidPackage.substring(androidPackage.lastIndexOf('.') + 1);
        String s = last.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (s.isEmpty() || !Character.isLetter(s.charAt(0)) || RESERVED.contains(s) || s.equals("flutter") || s.equals("test")) {
            s = "sketchware_" + (s.isEmpty() ? "app" : s.replaceAll("^[^a-z]+", ""));
            if (s.endsWith("_")) s = s + "app";
        }
        return s;
    }

    /** pubspec version (major.minor.patch+build). */
    static String version(String name, String code) {
        List<String> parts = new ArrayList<>();
        if (name != null) {
            for (String p : name.split("\\.")) {
                String digits = p.replaceAll("[^0-9]", "");
                if (!digits.isEmpty()) parts.add(String.valueOf(Integer.parseInt(digits.length() > 9 ? digits.substring(0, 9) : digits)));
                if (parts.size() == 3) break;
            }
        }
        while (parts.size() < 3) parts.add(parts.isEmpty() ? "1" : "0");
        String build = code == null ? "1" : code.replaceAll("[^0-9]", "");
        if (build.isEmpty()) build = "1";
        return String.join(".", parts) + "+" + build;
    }

    static String yaml(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"";
    }

    static String shell(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /** Dart class name of a screen from the Sketchware file name ({@code main} → {@code MainScreen}). */
    public static String screenClassName(String fileName) {
        StringBuilder sb = new StringBuilder();
        for (String part : fileName.split("[^A-Za-z0-9]")) {
            if (!part.isEmpty()) sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        if (sb.length() == 0 || Character.isDigit(sb.charAt(0))) sb.insert(0, "S");
        return sb + "Screen";
    }
}
