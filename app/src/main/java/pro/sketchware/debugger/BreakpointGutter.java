package pro.sketchware.debugger;

import android.view.View;
import android.widget.Toast;

import androidx.annotation.Nullable;

import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.event.ClickEvent;
import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.event.EditorMotionEvent;
import pro.sketchware.R;
import pro.sketchware.debugger.jdwp.JdwpDebugger;

/**
 * Breakpoints in a Java editor: tap a line number to add / remove one. The marks follow edits (lines added or
 * removed above them), show whether the running app has code there, and where the debugger is paused.
 */
public final class BreakpointGutter implements Breakpoints.Listener, DebugSession.Listener {

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    private final DebugCodeEditor editor;
    private final String scId;
    @Nullable
    private String fileName;
    private boolean listening;

    private BreakpointGutter(DebugCodeEditor editor, String scId, @Nullable String fileName) {
        this.editor = editor;
        this.scId = scId;
        this.fileName = fileName;
    }

    /**
     * @param fileName   e.g. MainActivity.java (the class name); null = the first class in the text
     * @param trackEdits move the breakpoints when lines are added / removed (editable editors)
     */
    public static BreakpointGutter attach(DebugCodeEditor editor, String scId, @Nullable String fileName, boolean trackEdits) {
        BreakpointGutter g = new BreakpointGutter(editor, scId, fileName);
        editor.subscribeEvent(ClickEvent.class, (event, unsubscribe) -> {
            // the whole gutter (line number, icon area, divider), not only the digits
            int region = event.getMotionRegion();
            if (region == EditorMotionEvent.REGION_TEXT || region == EditorMotionEvent.REGION_OUTBOUND) return;
            g.toggleLine(event.getLine(), false);
            event.intercept();
        });
        // Sketchware Arena: "Breakpoint" in the text actions (long-press a line, next to Copy)
        BreakpointActionWindow.install(editor, line -> g.toggleLine(line, true));
        if (trackEdits) {
            editor.subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> g.onEdit(event));
        }
        editor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                g.listen(true);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                g.listen(false);
            }
        });
        if (editor.isAttachedToWindow()) g.listen(true);
        g.refresh();
        return g;
    }

    /** Adds / removes the breakpoint of a 0-based line. */
    private void toggleLine(int line, boolean say) {
        String fqcn = fqcn();
        if (fqcn == null) {
            Toast.makeText(editor.getContext(), R.string.debugger_no_class, Toast.LENGTH_SHORT).show();
            return;
        }
        Breakpoints breakpoints = Breakpoints.get(editor.getContext());
        breakpoints.toggle(scId, fqcn, line + 1);
        if (say) {
            boolean on = breakpoints.of(scId).containsKey(fqcn) && breakpoints.of(scId).get(fqcn).contains(line + 1);
            Toast.makeText(editor.getContext(), editor.getContext().getString(on ? R.string.debugger_breakpoint_added
                    : R.string.debugger_breakpoint_removed, line + 1), Toast.LENGTH_SHORT).show();
        }
    }

    private void listen(boolean on) {
        if (on == listening) return;
        listening = on;
        if (on) {
            Breakpoints.get(editor.getContext()).addListener(this);
            DebugSession.addListener(this);
            refresh();
        } else {
            Breakpoints.get(editor.getContext()).removeListener(this);
            DebugSession.removeListener(this);
        }
    }

    /** Another file is shown in the editor (e.g. the debugger's source view). */
    public void setFileName(@Nullable String fileName) {
        this.fileName = fileName;
        refresh();
    }

    /** The class of the text: its package + the file's name. */
    @Nullable
    public String fqcn() {
        String text = editor.getText().toString();
        String name = fileName;
        if (name == null) {
            Matcher m = Pattern.compile("\\b(?:class|interface|enum)\\s+([A-Za-z_$][\\w$]*)").matcher(text);
            if (!m.find()) return null;
            name = m.group(1);
        }
        if (name.endsWith(".java")) name = name.substring(0, name.length() - 5);
        if (name.isEmpty() || name.contains(".")) return null;
        Matcher pkg = PACKAGE.matcher(text);
        return pkg.find() ? pkg.group(1) + "." + name : name;
    }

    @Override
    public void onBreakpointsChanged(String changedScId, String fqcn) {
        if (scId.equals(changedScId)) refresh();
    }

    @Override
    public void onSessionChanged() {
        refresh();
    }

    public void refresh() {
        String fqcn = fqcn();
        if (fqcn == null) {
            editor.setBreakpointMarks(new HashSet<>(), new HashSet<>());
            editor.setExecutionLine(-1);
            return;
        }
        Set<Integer> lines = new HashSet<>();
        Set<Integer> unverified = new HashSet<>();
        DebugSession session = DebugSession.current();
        Set<String> verified = session != null && session.isConnected() && scId.equals(session.scId) ? session.verified() : null;
        for (int line : Breakpoints.get(editor.getContext()).lines(scId, fqcn)) {
            lines.add(line - 1);
            if (verified != null && !verified.contains(fqcn + ":" + line)) unverified.add(line - 1);
        }
        editor.setBreakpointMarks(lines, unverified);
        int exec = -1;
        if (session != null && scId.equals(session.scId)) {
            JdwpDebugger.Frame frame = session.selectedFrame();
            if (frame != null && frame.topLevelClass.equals(fqcn) && frame.line > 0) exec = frame.line - 1;
        }
        if (exec != editor.getExecutionLine()) editor.setExecutionLine(exec);
    }

    private void onEdit(ContentChangeEvent e) {
        int action = e.getAction();
        if (action != ContentChangeEvent.ACTION_INSERT && action != ContentChangeEvent.ACTION_DELETE) return;
        int startLine = e.getChangeStart().line;
        int endLine = e.getChangeEnd().line;
        int delta = endLine - startLine;
        if (delta == 0) return;
        String fqcn = fqcn();
        if (fqcn == null) return;
        Breakpoints store = Breakpoints.get(editor.getContext());
        Set<Integer> old = store.lines(scId, fqcn);
        if (old.isEmpty()) return;
        TreeSet<Integer> moved = new TreeSet<>();
        for (int line1 : old) {
            int l = line1 - 1;
            if (action == ContentChangeEvent.ACTION_INSERT) {
                if (l > startLine || (l == startLine && e.getChangeStart().column == 0)) l += delta;
            } else {
                if (l > endLine) l -= delta;
                else if (l > startLine) l = startLine;
            }
            moved.add(l + 1);
        }
        store.set(scId, fqcn, moved);
    }

    /** For lists: "MainActivity.java:42" */
    public static String label(String fqcn, int line) {
        int dot = fqcn.lastIndexOf('.');
        return fqcn.substring(dot + 1) + ".java:" + line;
    }
}
