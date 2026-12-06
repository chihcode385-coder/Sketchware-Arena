package pro.sketchware.editor.codeassist;

import androidx.annotation.NonNull;

import io.github.rosemoe.sora.lang.completion.CompletionItem;
import io.github.rosemoe.sora.lang.completion.CompletionItemKind;
import io.github.rosemoe.sora.lang.completion.SimpleCompletionIconDrawer;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.widget.CodeEditor;

/**
 * A completion entry: replaces the typed prefix with {@link #insertText}, places the caret (e.g.
 * between a method's parentheses) and optionally adds an import line.
 */
public class CodeAssistItem extends CompletionItem {

    public final String insertText;
    /** Caret position inside {@link #insertText} after accepting, -1 = at the end */
    public int caretOffset = -1;
    /** Text inserted at {@link #importOffset} (e.g. {@code "import java.util.List;\n"}), or null */
    public String importText;
    public int importOffset = -1;
    /** Lower = shown higher */
    public int score;

    public CodeAssistItem(String label, String desc, CompletionItemKind kind, int prefixLength, String insertText) {
        super(label, desc);
        this.insertText = insertText;
        this.prefixLength = prefixLength;
        kind(kind);
        if (kind != null) {
            try {
                icon = SimpleCompletionIconDrawer.draw(kind);
            } catch (Throwable ignored) {
                // no icon outside Android (tests)
            }
        }
    }

    public CodeAssistItem caret(int offset) {
        caretOffset = offset;
        return this;
    }

    public CodeAssistItem withImport(String text, int offset) {
        importText = text;
        importOffset = offset;
        return this;
    }

    public CodeAssistItem score(int value) {
        score = value;
        return this;
    }

    @Override
    public void performCompletion(@NonNull CodeEditor editor, @NonNull Content text, int line, int column) {
        int caretIndex = text.getCharIndex(line, column);
        int start = Math.max(0, caretIndex - prefixLength);
        text.replace(start, caretIndex, insertText);
        int caretAfter = start + (caretOffset >= 0 && caretOffset <= insertText.length() ? caretOffset : insertText.length());
        if (importText != null && importOffset >= 0 && importOffset <= start && !alreadyImported(text)) {
            CharPosition at = text.getIndexer().getCharPosition(importOffset);
            text.insert(at.line, at.column, importText);
            caretAfter += importText.length();
        }
        CharPosition caret = text.getIndexer().getCharPosition(Math.min(caretAfter, text.length()));
        editor.setSelection(caret.line, caret.column);
    }

    private boolean alreadyImported(Content text) {
        String line = importText.trim();
        return text.toString().contains(line);
    }
}
