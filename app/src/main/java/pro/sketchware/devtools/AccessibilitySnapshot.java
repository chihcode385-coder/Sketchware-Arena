package pro.sketchware.devtools;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import pro.sketchware.inspector.LayoutInspector;

/**
 * Sketchware Arena — the screen of any app read through Sketchware's accessibility service ("view the screen and
 * its content"), as a Layout Inspector snapshot. Unlike the assist structure it has the views' resource ids
 * ({@code com.example:id/button1}) of every app, Compose test tags exposed as ids, and works without being the
 * assistant. Read-only.
 */
final class AccessibilitySnapshot {

    private static String component(String pkg) {
        String cls = InspectorAccessibilityService.activityOf(pkg);
        return cls == null ? pkg : pkg + "/" + cls;
    }

    private static final int MAX_NODES = 6000;

    private final LayoutInspector.Snapshot snapshot = new LayoutInspector.Snapshot();
    private final float density;
    private int nextHash = 1;

    private AccessibilitySnapshot(float density) {
        this.density = density;
    }

    /** The app windows on screen (not Sketchware's own bubble / panels), top-most last. */
    static LayoutInspector.Snapshot build(AccessibilityService service, @Nullable Bitmap screenshot, DisplayMetrics screen) {
        AccessibilitySnapshot b = new AccessibilitySnapshot(screen.density);
        LayoutInspector.Snapshot s = b.snapshot;
        s.width = screen.widthPixels;
        s.height = screen.heightPixels;
        s.density = screen.density;
        String own = service.getPackageName();
        List<AccessibilityWindowInfo> windows = new ArrayList<>();
        try {
            windows.addAll(service.getWindows());
        } catch (Throwable ignored) {
        }
        // drawing order: the bottom window first (getWindows() is top-most first)
        windows.sort((a, c) -> Integer.compare(a.getLayer(), c.getLayer()));
        boolean any = false;
        for (AccessibilityWindowInfo window : windows) {
            int type = window.getType();
            if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) continue;
            CharSequence pkg = root.getPackageName();
            if (pkg != null && own.contentEquals(pkg)) continue;
            if (type == AccessibilityWindowInfo.TYPE_APPLICATION && s.activity.isEmpty() && pkg != null) {
                s.activity = component(pkg.toString());
            }
            b.window(window, root);
            any = true;
        }
        if (!any) {
            // no window list (old phones / service not ready): the active window only
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root != null && (root.getPackageName() == null || !own.contentEquals(root.getPackageName()))) {
                if (root.getPackageName() != null) s.activity = component(root.getPackageName().toString());
                b.window(null, root);
            }
        }
        if (screenshot != null && s.width > 0) {
            s.picture = screenshot;
            s.scale = screenshot.getWidth() / (float) s.width;
        }
        return s;
    }

    private void window(@Nullable AccessibilityWindowInfo window, AccessibilityNodeInfo root) {
        LayoutInspector.Node node = view(root, null, 0, true);
        if (node == null) return;
        String typeName = window == null ? "" : switch (window.getType()) {
            case AccessibilityWindowInfo.TYPE_APPLICATION -> "application";
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard";
            case AccessibilityWindowInfo.TYPE_SYSTEM -> "system";
            case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "split-screen divider";
            default -> String.valueOf(window.getType());
        };
        CharSequence title = window == null ? null : window.getTitle();
        node.windowTitle = (title == null || title.length() == 0 ? (root.getPackageName() == null ? "" : root.getPackageName().toString())
                : title.toString()) + (typeName.isEmpty() ? "" : " (" + typeName + ")");
        node.attributes.add(0, row("Window", "title", node.windowTitle));
        if (window != null) {
            Rect r = new Rect();
            window.getBoundsInScreen(r);
            node.attributes.add(1, row("Window", "position", "[" + r.left + ", " + r.top + "] " + r.width() + " × " + r.height() + " px"));
            node.attributes.add(2, row("Window", "layer", String.valueOf(window.getLayer())));
        }
        snapshot.roots.add(node);
    }

    @Nullable
    private LayoutInspector.Node view(AccessibilityNodeInfo v, @Nullable LayoutInspector.Node parent, int depth, boolean parentShown) {
        if (snapshot.all.size() >= MAX_NODES) {
            snapshot.truncated = true;
            return null;
        }
        LayoutInspector.Node n = new LayoutInspector.Node();
        n.hash = nextHash++;
        CharSequence cls = v.getClassName();
        n.className = cls == null || cls.length() == 0 ? "View" : cls.toString();
        String fullId = v.getViewIdResourceName();
        if (fullId != null && !fullId.isEmpty()) {
            int slash = fullId.lastIndexOf('/');
            n.id = slash >= 0 ? fullId.substring(slash + 1) : fullId;
        }
        CharSequence text = v.getText();
        n.text = text == null || text.length() == 0 ? null : text.toString();
        if (n.text == null && v.getContentDescription() != null && v.getContentDescription().length() > 0) {
            n.text = v.getContentDescription().toString();
        }
        Rect r = new Rect();
        v.getBoundsInScreen(r);
        n.left = r.left;
        n.top = r.top;
        n.right = r.right;
        n.bottom = r.bottom;
        boolean visible = v.isVisibleToUser();
        n.visibility = visible ? View.VISIBLE : View.INVISIBLE;
        n.shown = parentShown && visible;
        n.compose = n.className.startsWith("androidx.compose") || (fullId == null && n.className.equals("android.view.View")
                && parent != null && parent.compose);
        n.depth = depth;
        n.parent = parent;
        attributes(v, n, fullId);
        snapshot.all.add(n);
        int count = v.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo childInfo;
            try {
                childInfo = v.getChild(i);
            } catch (Throwable e) {
                childInfo = null;
            }
            if (childInfo == null) continue;
            LayoutInspector.Node child = view(childInfo, n, depth + 1, n.shown);
            if (child != null) n.children.add(child);
        }
        return n;
    }

    private static String[] row(String group, String name, String value) {
        return new String[]{group, name, value, ""};
    }

    private String dp(int px) {
        float dp = px / density;
        return (dp == Math.round(dp) ? String.valueOf(Math.round(dp)) : String.format(Locale.ROOT, "%.1f", dp)) + "dp";
    }

    private void attributes(AccessibilityNodeInfo v, LayoutInspector.Node n, @Nullable String fullId) {
        List<String[]> a = n.attributes;
        a.add(row("View", "class", n.className));
        if (fullId != null && !fullId.isEmpty()) {
            a.add(row("View", "id", fullId));
            if (fullId.contains(":id/")) a.add(row("View", "R.id", "R.id." + n.id));
        } else {
            a.add(row("View", "id", "— (no id)"));
        }
        if (v.getPackageName() != null) a.add(row("View", "package", v.getPackageName().toString()));
        a.add(row("View", "bounds", "[" + n.left + ", " + n.top + "] – [" + n.right + ", " + n.bottom + "]"));
        a.add(row("View", "size", n.width() + " × " + n.height() + " px  (" + dp(n.width()) + " × " + dp(n.height()) + ")"));
        a.add(row("View", "visibleToUser", String.valueOf(v.isVisibleToUser())));
        if (v.getChildCount() > 0) a.add(row("View", "children", String.valueOf(v.getChildCount())));
        if (Build.VERSION.SDK_INT >= 24) a.add(row("View", "drawingOrder", String.valueOf(v.getDrawingOrder())));
        if (Build.VERSION.SDK_INT >= 33 && v.getUniqueId() != null) a.add(row("View", "uniqueId", v.getUniqueId()));

        CharSequence text = v.getText();
        if (text != null && text.length() > 0) a.add(row("Text", "text", text.toString()));
        if (Build.VERSION.SDK_INT >= 26 && v.getHintText() != null && v.getHintText().length() > 0) {
            a.add(row("Text", "hint", v.getHintText().toString()));
        }
        if (v.isEditable()) a.add(row("Text", "editable", "true"));
        if (v.isPassword()) a.add(row("Text", "password", "true"));
        int inputType = v.getInputType();
        if (inputType != 0) a.add(row("Text", "inputType", inputType(inputType)));
        if (v.getMaxTextLength() > 0) a.add(row("Text", "maxLength", String.valueOf(v.getMaxTextLength())));
        if (v.getTextSelectionStart() >= 0 && v.getTextSelectionEnd() > v.getTextSelectionStart()) {
            a.add(row("Text", "selection", v.getTextSelectionStart() + " – " + v.getTextSelectionEnd()));
        }
        if (v.getError() != null && v.getError().length() > 0) a.add(row("Text", "error", v.getError().toString()));

        StringBuilder state = new StringBuilder();
        if (v.isClickable()) state.append("clickable, ");
        if (v.isLongClickable()) state.append("long-clickable, ");
        if (Build.VERSION.SDK_INT >= 23 && v.isContextClickable()) state.append("context-clickable, ");
        if (v.isFocusable()) state.append("focusable, ");
        if (v.isFocused()) state.append("FOCUSED, ");
        if (v.isAccessibilityFocused()) state.append("accessibility-focused, ");
        if (v.isCheckable()) state.append(v.isChecked() ? "checked, " : "not checked, ");
        if (v.isSelected()) state.append("selected, ");
        if (v.isScrollable()) state.append("scrollable, ");
        if (!v.isEnabled()) state.append("DISABLED, ");
        if (state.length() > 0) a.add(row("State", "flags", state.substring(0, state.length() - 2)));
        a.add(row("State", "enabled", String.valueOf(v.isEnabled())));

        CharSequence desc = v.getContentDescription();
        if (desc != null && desc.length() > 0) a.add(row("Accessibility", "contentDescription", desc.toString()));
        if (Build.VERSION.SDK_INT >= 28) {
            if (v.getTooltipText() != null && v.getTooltipText().length() > 0) a.add(row("Accessibility", "tooltip", v.getTooltipText().toString()));
            if (v.getPaneTitle() != null && v.getPaneTitle().length() > 0) a.add(row("Accessibility", "paneTitle", v.getPaneTitle().toString()));
            if (v.isHeading()) a.add(row("Accessibility", "heading", "true"));
            if (v.isScreenReaderFocusable()) a.add(row("Accessibility", "screenReaderFocusable", "true"));
        }
        if (Build.VERSION.SDK_INT >= 30 && v.getStateDescription() != null && v.getStateDescription().length() > 0) {
            a.add(row("Accessibility", "stateDescription", v.getStateDescription().toString()));
        }
        if (Build.VERSION.SDK_INT >= 26 && v.isImportantForAccessibility()) a.add(row("Accessibility", "important", "true"));
        AccessibilityNodeInfo.RangeInfo range = v.getRangeInfo();
        if (range != null) a.add(row("Accessibility", "range", range.getMin() + " … " + range.getMax() + " (now " + range.getCurrent() + ")"));
        AccessibilityNodeInfo.CollectionInfo collection = v.getCollectionInfo();
        if (collection != null) a.add(row("Accessibility", "collection", collection.getRowCount() + " rows × " + collection.getColumnCount() + " columns"));
        List<AccessibilityNodeInfo.AccessibilityAction> actions = v.getActionList();
        if (actions != null && !actions.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (AccessibilityNodeInfo.AccessibilityAction action : actions) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(action.getLabel() != null ? action.getLabel() : actionName(action.getId()));
            }
            a.add(row("Accessibility", "actions", sb.toString()));
        }
    }

    private static String actionName(int id) {
        return switch (id) {
            case AccessibilityNodeInfo.ACTION_CLICK -> "click";
            case AccessibilityNodeInfo.ACTION_LONG_CLICK -> "longClick";
            case AccessibilityNodeInfo.ACTION_FOCUS -> "focus";
            case AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> "clearFocus";
            case AccessibilityNodeInfo.ACTION_SELECT -> "select";
            case AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> "scrollForward";
            case AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> "scrollBackward";
            case AccessibilityNodeInfo.ACTION_SET_TEXT -> "setText";
            case AccessibilityNodeInfo.ACTION_COPY -> "copy";
            case AccessibilityNodeInfo.ACTION_PASTE -> "paste";
            case AccessibilityNodeInfo.ACTION_CUT -> "cut";
            case AccessibilityNodeInfo.ACTION_EXPAND -> "expand";
            case AccessibilityNodeInfo.ACTION_COLLAPSE -> "collapse";
            case AccessibilityNodeInfo.ACTION_DISMISS -> "dismiss";
            case AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> "a11yFocus";
            case AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> "clearA11yFocus";
            case AccessibilityNodeInfo.ACTION_SET_SELECTION -> "setSelection";
            default -> "0x" + Integer.toHexString(id);
        };
    }

    private static String inputType(int t) {
        int cls = t & InputType.TYPE_MASK_CLASS;
        int variation = t & InputType.TYPE_MASK_VARIATION;
        String name = switch (cls) {
            case InputType.TYPE_CLASS_TEXT -> switch (variation) {
                case InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> "textPassword";
                case InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> "textEmailAddress";
                case InputType.TYPE_TEXT_VARIATION_URI -> "textUri";
                case InputType.TYPE_TEXT_VARIATION_PERSON_NAME -> "textPersonName";
                default -> "text";
            };
            case InputType.TYPE_CLASS_NUMBER -> "number";
            case InputType.TYPE_CLASS_PHONE -> "phone";
            case InputType.TYPE_CLASS_DATETIME -> "datetime";
            default -> "0x" + Integer.toHexString(t);
        };
        if (cls == InputType.TYPE_CLASS_TEXT && (t & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) name += "|textMultiLine";
        return name;
    }

    // ------------------------------------------------------------------ ids for the assist snapshot

    /**
     * The assist structure often has no resource ids (or none for some apps): copies them from the accessibility
     * tree, matching views by their place on the screen and class.
     */
    static int addMissingIds(LayoutInspector.Snapshot target, LayoutInspector.Snapshot ids) {
        java.util.Map<String, LayoutInspector.Node> byBounds = new java.util.HashMap<>();
        for (LayoutInspector.Node n : ids.all) {
            if (n.id == null) continue;
            byBounds.putIfAbsent(n.left + "," + n.top + "," + n.right + "," + n.bottom + "|" + simple(n.className), n);
            byBounds.putIfAbsent(n.left + "," + n.top + "," + n.right + "," + n.bottom, n);
        }
        int added = 0;
        for (LayoutInspector.Node n : target.all) {
            if (n.id != null) continue;
            String key = n.left + "," + n.top + "," + n.right + "," + n.bottom;
            LayoutInspector.Node match = byBounds.get(key + "|" + simple(n.className));
            if (match == null) match = byBounds.get(key);
            if (match == null) continue;
            n.id = match.id;
            String full = match.id;
            for (String[] row : match.attributes) if (row[0].equals("View") && row[1].equals("id")) full = row[2];
            int at = 1;
            for (int i = 0; i < n.attributes.size(); i++) if (n.attributes.get(i)[1].equals("class")) at = i + 1;
            n.attributes.add(Math.min(at, n.attributes.size()), row("View", "id", full));
            n.attributes.add(Math.min(at + 1, n.attributes.size()), row("View", "id from", "accessibility service"));
            added++;
        }
        return added;
    }

    private static String simple(String cls) {
        int dot = cls.lastIndexOf('.');
        return dot >= 0 ? cls.substring(dot + 1) : cls;
    }
}
