package pro.sketchware.editor.diagnostics;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer;
import io.github.rosemoe.sora.lang.diagnostic.Quickfix;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.widget.CodeEditor;
import pro.sketchware.R;

/**
 * Live problems in a code editor, like Android Studio's red / yellow underlines: the text is analyzed in the
 * background a moment after typing stops, problems are drawn under the code, the cursor on one shows its message
 * with quick fixes (sora-editor's diagnostic tooltip), and an optional status view shows the counts and opens
 * the list of problems.
 */
public final class EditorDiagnostics {

    private static final String TAG = "EditorDiagnostics";
    private static final long DELAY_MS = 700;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "editor-diagnostics");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static final Map<CodeEditor, EditorDiagnostics> ATTACHED = new WeakHashMap<>();

    /** What the analyzer finds in the text. */
    public interface Analyzer {
        List<Problem> analyze(String text) throws Exception;
    }

    /** Changes the editor's text (main thread). */
    public interface FixAction {
        void apply(CodeEditor editor);
    }

    public static final class Fix {
        public final String title;
        public final FixAction action;

        public Fix(String title, FixAction action) {
            this.title = title;
            this.action = action;
        }
    }

    public static final class Problem {
        public static final short ERROR = DiagnosticRegion.SEVERITY_ERROR;
        public static final short WARNING = DiagnosticRegion.SEVERITY_WARNING;
        public static final short INFO = DiagnosticRegion.SEVERITY_TYPO;

        /** Char offsets, end exclusive. */
        public final int start, end;
        public final short severity;
        public final String message;
        public final List<Fix> fixes = new ArrayList<>();

        public Problem(int start, int end, short severity, String message) {
            this.start = start;
            this.end = Math.max(end, start + 1);
            this.severity = severity;
            this.message = message;
        }
    }

    private final CodeEditor editor;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Analyzer analyzer;
    @Nullable
    private TextView status;
    private boolean enabled = true;
    private int generation;
    private List<Problem> problems = Collections.emptyList();
    private final Runnable scheduled = this::analyzeNow;

    private EditorDiagnostics(CodeEditor editor, Analyzer analyzer) {
        this.editor = editor;
        this.analyzer = analyzer;
        editor.subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> schedule());
    }

    /** Starts live problems on {@code editor} (again: replaces the analyzer). */
    public static EditorDiagnostics attach(CodeEditor editor, Analyzer analyzer, @Nullable TextView status) {
        EditorDiagnostics d = ATTACHED.get(editor);
        if (d == null) {
            d = new EditorDiagnostics(editor, analyzer);
            ATTACHED.put(editor, d);
        } else {
            d.analyzer = analyzer;
        }
        if (status != null) d.setStatusView(status);
        d.setEnabled(true);
        return d;
    }

    @Nullable
    public static EditorDiagnostics of(CodeEditor editor) {
        return ATTACHED.get(editor);
    }

    /** Off: problems are cleared (e.g. the editor switched to a language without analysis). */
    public static void detach(CodeEditor editor) {
        EditorDiagnostics d = ATTACHED.get(editor);
        if (d != null) d.setEnabled(false);
    }

    public void setEnabled(boolean on) {
        enabled = on;
        generation++;
        main.removeCallbacks(scheduled);
        if (on) {
            main.postDelayed(scheduled, 150);
        } else {
            show(Collections.emptyList());
        }
    }

    public void setStatusView(@Nullable TextView view) {
        status = view;
        if (view != null) {
            view.setOnClickListener(v -> showList());
            updateStatus();
        }
    }

    public List<Problem> problems() {
        return problems;
    }

    private void schedule() {
        if (!enabled) return;
        main.removeCallbacks(scheduled);
        main.postDelayed(scheduled, DELAY_MS);
    }

    private void analyzeNow() {
        if (!enabled) return;
        final int gen = ++generation;
        final long version = editor.getText().getDocumentVersion();
        final String text = editor.getText().toString();
        final Analyzer a = analyzer;
        WORKER.execute(() -> {
            if (gen != generation) return;
            List<Problem> found;
            long started = System.currentTimeMillis();
            try {
                found = a.analyze(text);
            } catch (Throwable e) {
                Log.w(TAG, "Analysis failed", e);
                return;
            }
            Log.d(TAG, found.size() + " problems in " + (System.currentTimeMillis() - started) + " ms");
            main.post(() -> {
                if (gen != generation || !enabled) return;
                if (editor.getText().getDocumentVersion() != version) return; // typed meanwhile: a new run is coming
                show(found);
            });
        });
    }

    private void show(List<Problem> found) {
        problems = found;
        DiagnosticsContainer container = new DiagnosticsContainer();
        long id = 1;
        long version = editor.getText().getDocumentVersion();
        int length = editor.getText().length();
        for (Problem p : found) {
            int start = Math.max(0, Math.min(p.start, length));
            int end = Math.max(start, Math.min(p.end, length));
            if (start == end) {
                // zero-width at the end of the text: mark the last character
                if (start > 0) start--;
                else if (length > 0) end = 1;
                else continue;
            }
            List<Quickfix> fixes = new ArrayList<>();
            for (Fix fix : p.fixes) {
                fixes.add(new Quickfix(fix.title, version, () -> {
                    try {
                        fix.action.apply(editor);
                    } catch (Throwable e) {
                        Log.w(TAG, "Quick fix failed", e);
                    }
                }));
            }
            DiagnosticDetail detail = new DiagnosticDetail(p.message, null, fixes.isEmpty() ? null : fixes, null);
            container.addDiagnostic(new DiagnosticRegion(start, end, p.severity, id++, detail));
        }
        editor.setDiagnostics(container);
        updateStatus();
    }

    private int count(short severity) {
        int n = 0;
        for (Problem p : problems) if (p.severity == severity) n++;
        return n;
    }

    private void updateStatus() {
        TextView view = status;
        if (view == null) return;
        int errors = count(Problem.ERROR), warnings = count(Problem.WARNING);
        if (!enabled || (errors == 0 && warnings == 0)) {
            view.setVisibility(enabled ? View.VISIBLE : View.GONE);
            view.setText("✓");
            view.setTextColor(0xFF43A047);
            return;
        }
        view.setVisibility(View.VISIBLE);
        StringBuilder sb = new StringBuilder();
        if (errors > 0) sb.append("✕").append(errors);
        if (warnings > 0) {
            if (sb.length() > 0) sb.append(' ');
            sb.append("⚠").append(warnings);
        }
        view.setText(sb);
        view.setTextColor(errors > 0 ? 0xFFE53935 : 0xFFFB8C00);
    }

    /** The problems, errors first; tapping one moves the cursor there. */
    public void showList() {
        Context context = editor.getContext();
        List<Problem> list = new ArrayList<>(problems);
        if (list.isEmpty()) {
            new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.diag_problems_title)
                    .setMessage(R.string.diag_no_problems)
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
            return;
        }
        list.sort((a, b) -> a.severity != b.severity ? Short.compare(b.severity, a.severity) : Integer.compare(a.start, b.start));
        String[] items = new String[list.size()];
        int length = editor.getText().length();
        for (int i = 0; i < list.size(); i++) {
            Problem p = list.get(i);
            int line = editor.getText().getIndexer().getCharLine(Math.min(p.start, length)) + 1;
            String mark = p.severity == Problem.ERROR ? "✕" : p.severity == Problem.WARNING ? "⚠" : "ⓘ";
            items[i] = mark + "  " + context.getString(R.string.diag_line, String.valueOf(line)) + ": " + p.message;
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.diag_problems_title)
                .setItems(items, (d, which) -> jumpTo(list.get(which)))
                .setNegativeButton(R.string.common_word_close, null)
                .show();
    }

    private void jumpTo(Problem p) {
        int length = editor.getText().length();
        CharPosition pos = editor.getText().getIndexer().getCharPosition(Math.max(0, Math.min(p.start, length)));
        editor.setSelection(pos.line, pos.column);
        editor.ensurePositionVisible(pos.line, pos.column);
        editor.requestFocus();
    }
}
