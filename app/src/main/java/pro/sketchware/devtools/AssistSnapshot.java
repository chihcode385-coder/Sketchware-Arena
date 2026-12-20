package pro.sketchware.devtools;

import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Build;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.View;

import androidx.annotation.Nullable;

import java.util.List;
import java.util.Locale;

import pro.sketchware.inspector.LayoutInspector;

/**
 * Sketchware Arena — the screen of any app (Android's assist structure + screenshot) as a Layout Inspector snapshot:
 * the same tree, picture, 3D view and attributes as the inspector of Run → Debug, for every app on the phone
 * (read-only: nothing runs inside those apps).
 */
final class AssistSnapshot {

    private static final int MAX_NODES = 6000;

    private final LayoutInspector.Snapshot snapshot = new LayoutInspector.Snapshot();
    private final float density;
    private int nextHash = 1;

    private AssistSnapshot(float density) {
        this.density = density;
    }

    static LayoutInspector.Snapshot build(List<AssistStructure> structures, @Nullable Bitmap screenshot, DisplayMetrics screen) {
        AssistSnapshot b = new AssistSnapshot(screen.density);
        LayoutInspector.Snapshot s = b.snapshot;
        s.width = screen.widthPixels;
        s.height = screen.heightPixels;
        s.density = screen.density;
        for (AssistStructure structure : structures) {
            if (structure == null) continue;
            ComponentName component = structure.getActivityComponent();
            if (s.activity.isEmpty() && component != null) s.activity = component.getPackageName() + "/" + component.getClassName();
            for (int i = 0; i < structure.getWindowNodeCount(); i++) b.window(structure.getWindowNodeAt(i));
        }
        if (screenshot != null && s.width > 0) {
            s.picture = screenshot;
            s.scale = screenshot.getWidth() / (float) s.width;
        }
        return s;
    }

    private void window(AssistStructure.WindowNode window) {
        AssistStructure.ViewNode root = window.getRootViewNode();
        if (root == null) return;
        LayoutInspector.Node node = view(root, null, 0, window.getLeft(), window.getTop(), true);
        if (node == null) return;
        CharSequence title = window.getTitle();
        node.windowTitle = title == null ? "" : title.toString();
        node.attributes.add(0, row("Window", "title", node.windowTitle));
        node.attributes.add(1, row("Window", "position", "[" + window.getLeft() + ", " + window.getTop() + "] "
                + window.getWidth() + " × " + window.getHeight() + " px"));
        if (Build.VERSION.SDK_INT >= 29) node.attributes.add(2, row("Window", "display", String.valueOf(window.getDisplayId())));
        snapshot.roots.add(node);
    }

    /**
     * @param originX where the parent's content (0, 0) is on the screen, its scroll already applied
     */
    @Nullable
    private LayoutInspector.Node view(AssistStructure.ViewNode v, @Nullable LayoutInspector.Node parent, int depth,
                                      int originX, int originY, boolean parentShown) {
        if (snapshot.all.size() >= MAX_NODES) {
            snapshot.truncated = true;
            return null;
        }
        LayoutInspector.Node n = new LayoutInspector.Node();
        n.hash = nextHash++;
        String cls = v.getClassName();
        n.className = cls == null || cls.isEmpty() ? "View" : cls;
        String idEntry = v.getIdEntry();
        n.id = idEntry == null || idEntry.isEmpty() ? null : idEntry;
        CharSequence text = v.getText();
        n.text = text == null || text.length() == 0 ? null : text.toString();
        int left = originX + v.getLeft(), top = originY + v.getTop();
        Matrix m = v.getTransformation();
        if (m != null) {
            float[] values = new float[9];
            m.getValues(values);
            left += Math.round(values[Matrix.MTRANS_X]);
            top += Math.round(values[Matrix.MTRANS_Y]);
        }
        n.left = left;
        n.top = top;
        n.right = left + v.getWidth();
        n.bottom = top + v.getHeight();
        n.visibility = v.getVisibility();
        n.alpha = v.getAlpha();
        n.shown = parentShown && n.visibility == View.VISIBLE;
        n.depth = depth;
        n.parent = parent;
        attributes(v, n);
        snapshot.all.add(n);
        // the children are placed in this view's content: its position minus its scroll
        int childX = left - v.getScrollX(), childY = top - v.getScrollY();
        for (int i = 0; i < v.getChildCount(); i++) {
            LayoutInspector.Node child = view(v.getChildAt(i), n, depth + 1, childX, childY, n.shown);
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

    private static String color(int c) {
        return String.format(Locale.ROOT, "#%08X", c);
    }

    private void attributes(AssistStructure.ViewNode v, LayoutInspector.Node n) {
        List<String[]> a = n.attributes;
        a.add(row("View", "class", n.className));
        String idEntry = v.getIdEntry();
        if (idEntry != null && !idEntry.isEmpty()) {
            String pkg = v.getIdPackage();
            String type = v.getIdType();
            a.add(row("View", "id", (pkg == null ? "" : pkg + ":") + (type == null ? "id" : type) + "/" + idEntry));
        }
        a.add(row("View", "bounds", "[" + n.left + ", " + n.top + "] – [" + n.right + ", " + n.bottom + "]"));
        a.add(row("View", "size", n.width() + " × " + n.height() + " px  (" + dp(n.width()) + " × " + dp(n.height()) + ")"));
        a.add(row("View", "visibility", n.visibility == View.VISIBLE ? "visible" : n.visibility == View.INVISIBLE ? "invisible" : "gone"));
        if (v.getAlpha() != 1f) a.add(row("View", "alpha", String.valueOf(v.getAlpha())));
        if (v.getElevation() != 0f) a.add(row("View", "elevation", dp(Math.round(v.getElevation()))));
        if (v.getScrollX() != 0 || v.getScrollY() != 0) a.add(row("View", "scroll", v.getScrollX() + ", " + v.getScrollY() + " px"));
        if (v.getChildCount() > 0) a.add(row("View", "children", String.valueOf(v.getChildCount())));

        CharSequence text = v.getText();
        if (text != null && text.length() > 0) a.add(row("Text", "text", text.toString()));
        String hint = v.getHint();
        if (hint != null && !hint.isEmpty()) a.add(row("Text", "hint", hint));
        if (text != null || hint != null) {
            if (v.getTextSize() > 0) {
                float sp = v.getTextSize() / density;
                a.add(row("Text", "textSize", String.format(Locale.ROOT, "%.1fsp (%.0f px)", sp, v.getTextSize())));
            }
            if (v.getTextColor() != AssistStructure.ViewNode.TEXT_COLOR_UNDEFINED) a.add(row("Text", "textColor", color(v.getTextColor())));
            if (v.getTextBackgroundColor() != AssistStructure.ViewNode.TEXT_COLOR_UNDEFINED) {
                a.add(row("Text", "textBackground", color(v.getTextBackgroundColor())));
            }
            int style = v.getTextStyle();
            StringBuilder st = new StringBuilder();
            if ((style & AssistStructure.ViewNode.TEXT_STYLE_BOLD) != 0) st.append("bold ");
            if ((style & AssistStructure.ViewNode.TEXT_STYLE_ITALIC) != 0) st.append("italic ");
            if ((style & AssistStructure.ViewNode.TEXT_STYLE_UNDERLINE) != 0) st.append("underline ");
            if ((style & AssistStructure.ViewNode.TEXT_STYLE_STRIKE_THRU) != 0) st.append("strike ");
            if (st.length() > 0) a.add(row("Text", "textStyle", st.toString().trim()));
            if (v.getTextSelectionStart() >= 0 && v.getTextSelectionEnd() > v.getTextSelectionStart()) {
                a.add(row("Text", "selection", v.getTextSelectionStart() + " – " + v.getTextSelectionEnd()));
            }
        }
        int inputType = v.getInputType();
        if (inputType != 0) a.add(row("Text", "inputType", inputType(inputType)));
        if (Build.VERSION.SDK_INT >= 28 && v.getMaxTextLength() > 0) a.add(row("Text", "maxLength", String.valueOf(v.getMaxTextLength())));

        StringBuilder state = new StringBuilder();
        if (v.isClickable()) state.append("clickable, ");
        if (v.isLongClickable()) state.append("long-clickable, ");
        if (v.isContextClickable()) state.append("context-clickable, ");
        if (v.isFocusable()) state.append("focusable, ");
        if (v.isFocused()) state.append("FOCUSED, ");
        if (v.isAccessibilityFocused()) state.append("accessibility-focused, ");
        if (v.isCheckable()) state.append(v.isChecked() ? "checked, " : "not checked, ");
        if (v.isSelected()) state.append("selected, ");
        if (v.isActivated()) state.append("activated, ");
        if (!v.isEnabled()) state.append("DISABLED, ");
        if (state.length() > 0) a.add(row("State", "flags", state.substring(0, state.length() - 2)));
        a.add(row("State", "enabled", String.valueOf(v.isEnabled())));

        CharSequence desc = v.getContentDescription();
        if (desc != null && desc.length() > 0) a.add(row("Accessibility", "contentDescription", desc.toString()));
        String[] hints = v.getAutofillHints();
        if (hints != null && hints.length > 0) a.add(row("Accessibility", "autofillHints", String.join(", ", hints)));
        if (v.getAutofillType() != View.AUTOFILL_TYPE_NONE) {
            a.add(row("Accessibility", "autofillType", switch (v.getAutofillType()) {
                case View.AUTOFILL_TYPE_TEXT -> "text";
                case View.AUTOFILL_TYPE_TOGGLE -> "toggle";
                case View.AUTOFILL_TYPE_LIST -> "list";
                case View.AUTOFILL_TYPE_DATE -> "date";
                default -> String.valueOf(v.getAutofillType());
            }));
        }
        if (v.getHtmlInfo() != null) a.add(row("Web", "tag", v.getHtmlInfo().getTag()));
        if (v.getWebDomain() != null) a.add(row("Web", "domain", v.getWebDomain()));
        if (v.isAssistBlocked()) a.add(row("State", "assist", "blocked by the app"));
    }

    private static String inputType(int t) {
        int cls = t & InputType.TYPE_MASK_CLASS;
        int variation = t & InputType.TYPE_MASK_VARIATION;
        String name = switch (cls) {
            case InputType.TYPE_CLASS_TEXT -> switch (variation) {
                case InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> "textPassword";
                case InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> "textVisiblePassword";
                case InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> "textEmailAddress";
                case InputType.TYPE_TEXT_VARIATION_URI -> "textUri";
                case InputType.TYPE_TEXT_VARIATION_PERSON_NAME -> "textPersonName";
                case InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS -> "textPostalAddress";
                case InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE -> "textShortMessage";
                default -> "text";
            };
            case InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD ? "numberPassword" : "number";
            case InputType.TYPE_CLASS_PHONE -> "phone";
            case InputType.TYPE_CLASS_DATETIME -> "datetime";
            default -> "0x" + Integer.toHexString(t);
        };
        if (cls == InputType.TYPE_CLASS_TEXT && (t & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) name += "|textMultiLine";
        return name;
    }
}
