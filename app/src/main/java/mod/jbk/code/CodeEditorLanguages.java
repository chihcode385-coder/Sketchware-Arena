package mod.jbk.code;

import io.github.rosemoe.sora.lang.EmptyLanguage;
import io.github.rosemoe.sora.lang.Language;
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage;
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry;
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry;
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver;
import mod.jbk.util.LogUtil;
import pro.sketchware.SketchApplication;

public class CodeEditorLanguages {
    public static final String SCOPE_NAME_KOTLIN = "source.kotlin";
    public static final String SCOPE_NAME_XML = "text.xml";
    public static final String SCOPE_NAME_DART = "source.dart";
    public static final String SCOPE_NAME_JS = "source.js";
    public static final String SCOPE_NAME_CSS = "source.css";
    public static final String SCOPE_NAME_HTML = "text.html.basic";
    private static final String TAG = "CodeEditorLanguages";

    static {
        FileProviderRegistry.getInstance().addFileProvider(new AssetsFileResolver(SketchApplication.getContext().getAssets()));
        Throwable t;
        try {
            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json");
        } catch (Exception e) {
            t = e;
            // fall-through
        } catch (NoSuchMethodError e) {
            t = e;
            LogUtil.e(TAG, "Probably running on a low API device");
            // fall-through
        }

    }

    /** Sketchware Arena: the TextMate scope of a web file (.js / .css / .html). */
    public static String webScope(String fileName) {
        String n = fileName == null ? "" : fileName.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".css")) return SCOPE_NAME_CSS;
        if (n.endsWith(".html") || n.endsWith(".htm")) return SCOPE_NAME_HTML;
        return SCOPE_NAME_JS;
    }

    public static Language loadTextMateLanguage(String scopeName) {
        Language language;

        try {
            language = TextMateLanguage.create(scopeName, true);
        } catch (Exception | NoSuchMethodError e) {
            LogUtil.e(TAG, "Failed to create language from scope name '" + scopeName + "', using empty one as default language", e);
            language = new EmptyLanguage();
        }

        return language;
    }
}
