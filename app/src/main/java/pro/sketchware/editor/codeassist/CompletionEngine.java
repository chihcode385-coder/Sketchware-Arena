package pro.sketchware.editor.codeassist;

import java.util.List;

/**
 * A language's completion provider, called on the editor's completion thread.
 */
public interface CompletionEngine {

    /**
     * @param text   the whole document
     * @param offset caret offset in {@code text}
     * @return ranked items (best first), empty to fall back to the editor's identifier completion
     */
    List<CodeAssistItem> complete(String text, int offset);
}
