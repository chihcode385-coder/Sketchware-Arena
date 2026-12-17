package pro.sketchware.debugger;

import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import androidx.appcompat.widget.TooltipCompat;

import java.util.function.IntConsumer;

import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow;
import pro.sketchware.R;

/**
 * Sketchware Arena: the editor's text actions (select all / cut / copy / paste) with one more button, "Breakpoint"
 * — long-press a line (or select text on it) and toggle a breakpoint there, instead of hitting the small line number.
 */
final class BreakpointActionWindow extends EditorTextActionWindow {

    private final CodeEditor codeEditor;
    private ImageButton breakpointButton;
    private ImageButton copyButton;

    /** @param toggle gets the 0-based line of the selection */
    static void install(CodeEditor editor, IntConsumer toggle) {
        try {
            editor.replaceComponent(EditorTextActionWindow.class, new BreakpointActionWindow(editor, toggle));
        } catch (Throwable ignored) {
            // a different editor version: the line numbers still work
        }
    }

    private BreakpointActionWindow(CodeEditor editor, IntConsumer toggle) {
        super(editor);
        codeEditor = editor;
        ViewGroup root = getView();
        int copyId = editor.getResources().getIdentifier("panel_btn_copy", "id", editor.getContext().getPackageName());
        View copy = copyId != 0 ? root.findViewById(copyId) : null;
        ViewGroup row = copy != null && copy.getParent() instanceof ViewGroup ? (ViewGroup) copy.getParent() : root;
        copyButton = copy instanceof ImageButton ? (ImageButton) copy : null;

        breakpointButton = new ImageButton(editor.getContext());
        breakpointButton.setImageResource(R.drawable.ic_mtrl_bug_report);
        String label = editor.getContext().getString(R.string.debugger_toggle_breakpoint);
        breakpointButton.setContentDescription(label);
        TooltipCompat.setTooltipText(breakpointButton, label);
        if (copy != null) {
            Drawable background = copy.getBackground();
            if (background != null && background.getConstantState() != null) {
                breakpointButton.setBackground(background.getConstantState().newDrawable().mutate());
            } else {
                breakpointButton.setBackground(null);
            }
            breakpointButton.setPadding(copy.getPaddingLeft(), copy.getPaddingTop(), copy.getPaddingRight(), copy.getPaddingBottom());
            breakpointButton.setScaleType(((ImageButton) copy).getScaleType());
            ViewGroup.LayoutParams lp = copy.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) {
                row.addView(breakpointButton, new LinearLayout.LayoutParams((LinearLayout.LayoutParams) lp));
            } else if (lp != null) {
                row.addView(breakpointButton, new ViewGroup.LayoutParams(lp));
            } else {
                row.addView(breakpointButton);
            }
        } else {
            breakpointButton.setBackground(null);
            row.addView(breakpointButton);
        }
        breakpointButton.setOnClickListener(v -> {
            int line = codeEditor.getCursor().getLeftLine();
            int column = codeEditor.getCursor().getLeftColumn();
            dismiss();
            try {
                codeEditor.setSelection(line, column);
            } catch (Throwable ignored) {
            }
            toggle.accept(line);
        });
    }

    @Override
    public void show() {
        // the built-in window measures only its own buttons (and caps the width): make room for ours
        try {
            if (copyButton != null && breakpointButton != null) breakpointButton.setColorFilter(copyButton.getColorFilter());
            View root = getView();
            root.measure(View.MeasureSpec.makeMeasureSpec(1000000, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(100000, View.MeasureSpec.AT_MOST));
            int width = root.getMeasuredWidth();
            int max = codeEditor.getWidth() > 0 ? codeEditor.getWidth() : width;
            if (width > getWidth()) setSize(Math.min(width, max), getHeight());
        } catch (Throwable ignored) {
        }
        super.show();
    }
}
