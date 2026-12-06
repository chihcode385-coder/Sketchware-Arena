package pro.sketchware.editor.codeassist;

import java.io.File;

import io.github.rosemoe.sora.lang.Language;
import io.github.rosemoe.sora.langs.java.JavaLanguage;
import mod.jbk.code.CodeEditorLanguages;
import pro.sketchware.editor.codeassist.java.JavaCompletionEngine;
import pro.sketchware.editor.codeassist.kotlin.KotlinCompletionEngine;
import pro.sketchware.editor.codeassist.xml.XmlCompletionEngine;

/**
 * Editor languages with CodeAssist completion: syntax highlighting from sora-editor (Java) / TextMate
 * (Kotlin, XML), completion from the ported engines.
 */
public final class CodeAssistLanguages {

    private CodeAssistLanguages() {
    }

    /**
     * @param scId    project id, may be null (completion then only knows android.jar + libraries)
     * @param file    edited file, may be null
     * @param snippet true for code typed inside a block (no class around it)
     */
    public static Language java(String scId, File file, boolean snippet) {
        CodeAssistProject project = CodeAssistProject.get(scId, file);
        return new CodeAssistLanguage(new JavaLanguage(), new JavaCompletionEngine(project, file, snippet));
    }

    public static Language kotlin(String scId, File file) {
        CodeAssistProject project = CodeAssistProject.get(scId, file);
        return new CodeAssistLanguage(CodeEditorLanguages.loadTextMateLanguage(CodeEditorLanguages.SCOPE_NAME_KOTLIN),
                new KotlinCompletionEngine(project));
    }

    public static Language xml(String scId, File file) {
        CodeAssistProject project = CodeAssistProject.get(scId, file);
        return new CodeAssistLanguage(CodeEditorLanguages.loadTextMateLanguage(CodeEditorLanguages.SCOPE_NAME_XML),
                new XmlCompletionEngine(project));
    }

    /** Language for a file name: .java / .kt / .xml, null otherwise. */
    public static Language forFile(String scId, File file) {
        String name = file == null ? "" : file.getName().toLowerCase();
        if (name.endsWith(".java")) return java(scId, file, false);
        if (name.endsWith(".kt") || name.endsWith(".kts")) return kotlin(scId, file);
        if (name.endsWith(".xml")) return xml(scId, file);
        return null;
    }
}
