package pro.sketchware.editor.codeassist;

import androidx.annotation.NonNull;

import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.event.SelectionChangeEvent;
import io.github.rosemoe.sora.event.Unsubscribe;
import io.github.rosemoe.sora.lang.Language;
import io.github.rosemoe.sora.lang.styling.Span;
import io.github.rosemoe.sora.lang.styling.StylesUtils;
import io.github.rosemoe.sora.lang.styling.TextStyle;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion;

/**
 * Completion window for the CodeAssist languages. Sora's default window refuses to complete in
 * several common phone situations, so the popup never appeared:
 * <ul>
 * <li>no styles / no span yet at the caret (new line, analyzer still busy) → no completion</li>
 * <li>an IME (Gboard, ...) moving the selection while composing → the window is hidden</li>
 * <li>two change events within 70 ms (IME replacing its composing text) → the request is dropped</li>
 * </ul>
 * The CodeAssist engines check comments and strings themselves, so only spans explicitly marked
 * "no completion" stop completion here.
 */
public class CodeAssistCompletion extends EditorAutoCompletion {

    private final CodeEditor codeEditor;

    public CodeAssistCompletion(@NonNull CodeEditor editor) {
        super(editor);
        codeEditor = editor;
    }

    /** Installs the CodeAssist completion window on the editor (once) and returns it. */
    public static CodeAssistCompletion install(@NonNull CodeEditor editor) {
        EditorAutoCompletion current = editor.getComponent(EditorAutoCompletion.class);
        if (current instanceof CodeAssistCompletion completion) return completion;
        CodeAssistCompletion completion = new CodeAssistCompletion(editor);
        editor.replaceComponent(EditorAutoCompletion.class, completion);
        editor.getProps().autoCompletionOnComposing = true;
        editor.getProps().cancelCompletionNs = 0;
        return completion;
    }

    /** Installs the window and starts building the classpath index when the language is a CodeAssist one. */
    public static void attach(@NonNull CodeEditor editor) {
        Language language = editor.getEditorLanguage();
        if (language instanceof CodeAssistLanguage codeAssist) {
            install(editor);
            codeAssist.warmUp(editor.getText().toString());
        }
    }

    @Override
    public boolean checkNoCompletion() {
        try {
            Span span = StylesUtils.getSpanForPosition(codeEditor.getStyles(), codeEditor.getCursor().left());
            return span != null && TextStyle.isNoCompletion(span.getStyle());
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    protected void onSelectionChange(@NonNull SelectionChangeEvent event, @NonNull Unsubscribe unsubscribe) {
        if (event.getCause() == SelectionChangeEvent.CAUSE_IME && !event.isSelected()) {
            // Keyboards report their own cursor updates while composing; typing keeps the window up to date
            return;
        }
        super.onSelectionChange(event, unsubscribe);
    }

    @Override
    protected void onContentChange(@NonNull ContentChangeEvent event, @NonNull Unsubscribe unsubscribe) {
        super.onContentChange(event, unsubscribe);
        // Deleting with an IME that is composing: sora only re-completes when no composing text exists
        if (event.getAction() == ContentChangeEvent.ACTION_DELETE && isEnabled() && isShowing()
                && codeEditor.hasComposingText() && !event.isCausedByUndoManager()) {
            requireCompletion();
        }
    }
}
