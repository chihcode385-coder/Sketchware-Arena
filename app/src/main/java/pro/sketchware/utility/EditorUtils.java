package pro.sketchware.utility;

import java.io.File;
import pro.sketchware.editor.codeassist.CodeAssistLanguages;
import static pro.sketchware.utility.ThemeUtils.isDarkThemeEnabled;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;

import androidx.annotation.NonNull;

import com.google.android.material.color.MaterialColors;

import io.github.rosemoe.sora.lang.Language;
import io.github.rosemoe.sora.langs.java.JavaLanguage;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula;
import mod.jbk.code.CodeEditorColorSchemes;
import mod.jbk.code.CodeEditorLanguages;
import pro.sketchware.R;

public class EditorUtils {
    EditorUtils() {
    }

    @NonNull
    public static EditorColorScheme getMaterialStyledScheme(CodeEditor editor) {
        var scheme = editor.getColorScheme();
        var primary = MaterialColors.getColor(editor, R.attr.colorPrimary);
        var surface = MaterialColors.getColor(editor, R.attr.colorSurface);
        var surfaceContainer = MaterialColors.getColor(editor, R.attr.colorSurfaceContainer);
        var surfaceContainerLow = MaterialColors.getColor(editor, R.attr.colorSurfaceContainerLow);
        var surfaceContainerHighest = MaterialColors.getColor(editor, R.attr.colorSurfaceContainerHighest);
        var onSurface = MaterialColors.getColor(editor, R.attr.colorOnSurface);
        var onSurfaceVariant = MaterialColors.getColor(editor, R.attr.colorOnSurfaceVariant);
        scheme.setColor(EditorColorScheme.KEYWORD, primary);
        scheme.setColor(EditorColorScheme.FUNCTION_NAME, primary);
        scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, surface);
        scheme.setColor(EditorColorScheme.CURRENT_LINE, surfaceContainerLow);
        scheme.setColor(EditorColorScheme.LINE_NUMBER_PANEL, surfaceContainer);
        scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, surfaceContainer);
        scheme.setColor(EditorColorScheme.LINE_DIVIDER, surfaceContainerHighest);
        scheme.setColor(EditorColorScheme.TEXT_NORMAL, onSurface);
        scheme.setColor(EditorColorScheme.SELECTION_INSERT, onSurfaceVariant);
        return scheme;
    }

    /**
     * Makes the soft keyboard open when the editor is tapped. Sora disables it whenever the
     * configuration reports a hardware keyboard (any {@code keyboard != KEYBOARD_NOKEYS}, which
     * emulators and many phones / tablets / Chromebooks report even without a physical keyboard):
     * the editor then got focus and a cursor but the IME never appeared and typing was impossible.
     */
    public static void enableSoftKeyboard(CodeEditor editor) {
        if (editor == null) return;
        editor.setDisableSoftKbdIfHardKbdAvailable(false);
        editor.setSoftKeyboardEnabled(true);
        editor.setFocusable(true);
        editor.setFocusableInTouchMode(true);
    }

    @NonNull
    public static Typeface getTypeface(Context context) {
        return Typeface.createFromAsset(context.getAssets(), "fonts/jetbrainsmono-regular.ttf");
    }

    public static void loadJavaConfig(CodeEditor editor) {
        loadConfigByLanguage(editor, new JavaLanguage(), false);
    }

    public static void loadKotlinConfig(CodeEditor editor) {
        loadConfigByLanguage(editor, CodeEditorLanguages.loadTextMateLanguage(CodeEditorLanguages.SCOPE_NAME_KOTLIN), true);
    }

    public static void loadXmlConfig(CodeEditor editor) {
        loadConfigByLanguage(editor, CodeEditorLanguages.loadTextMateLanguage(CodeEditorLanguages.SCOPE_NAME_XML), true);
    }

    /** Dart (Flutter projects): TextMate highlighting only. */
    public static void loadDartConfig(CodeEditor editor) {
        loadConfigByLanguage(editor, CodeEditorLanguages.loadTextMateLanguage(CodeEditorLanguages.SCOPE_NAME_DART), true);
    }

    /** Sketchware Arena: JavaScript / CSS / HTML files (web projects). */
    public static boolean isWebFile(String fileName) {
        if (fileName == null) return false;
        String n = fileName.toLowerCase(java.util.Locale.ROOT);
        return n.endsWith(".js") || n.endsWith(".mjs") || n.endsWith(".css") || n.endsWith(".html") || n.endsWith(".htm");
    }

    /** Sketchware Arena: TextMate highlighting of JavaScript / CSS / HTML. */
    public static void loadWebConfig(CodeEditor editor, String fileName) {
        loadConfigByLanguage(editor, CodeEditorLanguages.loadTextMateLanguage(CodeEditorLanguages.webScope(fileName)), true);
    }

    /** Plain text (e.g. pubspec.yaml) with the editor's colors. */
    public static void loadPlainConfig(CodeEditor editor) {
        loadConfigByLanguage(editor, new io.github.rosemoe.sora.lang.EmptyLanguage(), false);
    }

    /** Java with CodeAssist completion; {@code snippet} = code of a block (no class around it). */
    public static void loadJavaConfig(CodeEditor editor, String scId, File file, boolean snippet) {
        loadConfigByLanguage(editor, CodeAssistLanguages.java(scId, file, snippet), false);
    }

    /** Kotlin with CodeAssist completion. */
    public static void loadKotlinConfig(CodeEditor editor, String scId, File file) {
        loadConfigByLanguage(editor, CodeAssistLanguages.kotlin(scId, file), true);
    }

    /** Android XML with CodeAssist completion. */
    public static void loadXmlConfig(CodeEditor editor, String scId, File file) {
        loadConfigByLanguage(editor, CodeAssistLanguages.xml(scId, file), true);
    }

    // todo: use dynamic color scheme for textmate language too
    private static void loadConfigByLanguage(CodeEditor editor, Language language, boolean isTextMate) {
        editor.setEditorLanguage(language);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (isDarkThemeEnabled(editor.getContext())) {
                editor.setColorScheme(isTextMate ?
                        CodeEditorColorSchemes.loadTextMateColorScheme(CodeEditorColorSchemes.THEME_DRACULA) : new SchemeDarcula());
            } else {
                editor.setColorScheme(isTextMate ?
                        CodeEditorColorSchemes.loadTextMateColorScheme(CodeEditorColorSchemes.THEME_GITHUB) : new EditorColorScheme());
            }
        } else {
            editor.setColorScheme(isTextMate ?
                    CodeEditorColorSchemes.loadTextMateColorScheme(CodeEditorColorSchemes.THEME_GITHUB) : new EditorColorScheme());
        }
        editor.setColorScheme(getMaterialStyledScheme(editor));
        editor.setPinLineNumber(true);
        pro.sketchware.editor.codeassist.CodeAssistCompletion.attach(editor);
    }
}
