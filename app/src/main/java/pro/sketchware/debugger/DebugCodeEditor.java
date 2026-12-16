package pro.sketchware.debugger;

import android.content.Context;
import android.util.AttributeSet;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.lang.styling.color.ConstColor;
import io.github.rosemoe.sora.lang.styling.line.LineBackground;
import io.github.rosemoe.sora.lang.styling.line.LineGutterBackground;
import io.github.rosemoe.sora.widget.CodeEditor;

/**
 * The code editor with debugger marks: breakpoint lines (red line number) and the line where the app is paused
 * (amber line number, highlighted line). The marks are added to every new highlighting result.
 */
public class DebugCodeEditor extends CodeEditor {

    private static final int BREAKPOINT = 0xFFE53935;
    private static final int BREAKPOINT_UNVERIFIED = 0x88E53935;
    private static final int BREAKPOINT_LINE = 0x1FE53935;
    private static final int EXECUTION = 0xFFFFA000;
    private static final int EXECUTION_LINE = 0x40FFC107;

    private Set<Integer> breakpoints = Collections.emptySet();
    private Set<Integer> unverified = Collections.emptySet();
    private int executionLine = -1;
    /** Lines that have our marks in the current styles (to take them away again) */
    private final Set<Integer> marked = new HashSet<>();
    private Styles markedStyles;

    public DebugCodeEditor(Context context) {
        super(context);
    }

    public DebugCodeEditor(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public DebugCodeEditor(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    /**
     * @param lines      0-based breakpoint lines
     * @param unverified 0-based lines (of {@code lines}) that have no code in the running app
     */
    public void setBreakpointMarks(Set<Integer> lines, Set<Integer> unverified) {
        breakpoints = new HashSet<>(lines);
        this.unverified = new HashSet<>(unverified);
        applyMarks(getStyles());
        invalidate();
    }

    /** 0-based line where the app is paused, -1 for none. */
    public void setExecutionLine(int line) {
        executionLine = line;
        applyMarks(getStyles());
        invalidate();
    }

    public int getExecutionLine() {
        return executionLine;
    }

    @Override
    public void setStyles(Styles styles) {
        applyMarks(styles);
        super.setStyles(styles);
    }

    private void applyMarks(Styles styles) {
        if (styles == null) return;
        try {
            if (styles != markedStyles) {
                marked.clear();
                markedStyles = styles;
            }
            for (int line : marked) {
                styles.eraseLineStyle(line, LineGutterBackground.class);
                styles.eraseLineStyle(line, LineBackground.class);
            }
            marked.clear();
            for (int line : breakpoints) {
                if (line == executionLine) continue;
                styles.addLineStyle(new LineGutterBackground(line, new ConstColor(unverified.contains(line) ? BREAKPOINT_UNVERIFIED : BREAKPOINT)));
                styles.addLineStyle(new LineBackground(line, new ConstColor(BREAKPOINT_LINE)));
                marked.add(line);
            }
            if (executionLine >= 0) {
                styles.addLineStyle(new LineGutterBackground(executionLine, new ConstColor(EXECUTION)));
                styles.addLineStyle(new LineBackground(executionLine, new ConstColor(EXECUTION_LINE)));
                marked.add(executionLine);
            }
        } catch (Throwable ignored) {
            // styles being rebuilt
        }
    }
}
