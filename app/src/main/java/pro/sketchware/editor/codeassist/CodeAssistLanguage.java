package pro.sketchware.editor.codeassist;

import android.os.Bundle;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import io.github.rosemoe.sora.lang.Language;
import io.github.rosemoe.sora.lang.QuickQuoteHandler;
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager;
import io.github.rosemoe.sora.lang.completion.CompletionCancelledException;
import io.github.rosemoe.sora.lang.completion.CompletionItem;
import io.github.rosemoe.sora.lang.completion.CompletionPublisher;
import io.github.rosemoe.sora.lang.format.Formatter;
import io.github.rosemoe.sora.lang.smartEnter.NewlineHandler;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.ContentReference;
import io.github.rosemoe.sora.widget.SymbolPairMatch;

/**
 * Wraps the editor's highlighting language (Java / TextMate Kotlin / TextMate XML) and adds
 * CodeAssist-style completion from a {@link CompletionEngine}. When the engine has nothing, the
 * wrapped language's own completion (identifiers / keywords) is used.
 */
public class CodeAssistLanguage implements Language {

    private static final String TAG = "CodeAssistLanguage";
    private static final int MAX_ITEMS = 150;

    private final Language base;
    private final CompletionEngine engine;

    public CodeAssistLanguage(Language base, CompletionEngine engine) {
        this.base = base;
        this.engine = engine;
    }

    public Language getBase() {
        return base;
    }

    @NonNull
    @Override
    public AnalyzeManager getAnalyzeManager() {
        return base.getAnalyzeManager();
    }

    @Override
    public int getInterruptionLevel() {
        // No Thread.interrupt(): it can break file reads of the name environment mid-way
        return INTERRUPTION_LEVEL_NORMAL;
    }

    private volatile boolean warmedUp;

    /**
     * Builds the classpath index and loads the compiler in the background, so the first completion
     * request after opening the editor is not slowed down by it.
     */
    public void warmUp(String text) {
        if (warmedUp) return;
        warmedUp = true;
        Thread thread = new Thread(() -> {
            long start = System.currentTimeMillis();
            try {
                String content = text == null ? "" : text;
                engine.complete(content, content.length());
            } catch (Throwable t) {
                Log.w(TAG, "Warm-up failed", t);
            }
            Log.d(TAG, "Warm-up took " + (System.currentTimeMillis() - start) + " ms");
        }, "CodeAssistWarmUp");
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    @Override
    public void requireAutoComplete(@NonNull ContentReference content, @NonNull CharPosition position,
                                    @NonNull CompletionPublisher publisher, @NonNull Bundle extraArguments)
            throws CompletionCancelledException {
        List<CodeAssistItem> items = null;
        long start = System.currentTimeMillis();
        try {
            String text = content.getReference().toString();
            int offset = content.getCharIndex(position.line, position.column);
            items = engine.complete(text, offset);
        } catch (CompletionCancelledException e) {
            throw e;
        } catch (Throwable t) {
            Log.w(TAG, "Completion failed", t);
        }
        Log.d(TAG, "Completion: " + (items == null ? "failed" : items.size() + " items") + " in "
                + (System.currentTimeMillis() - start) + " ms");
        if (items == null || items.isEmpty()) {
            base.requireAutoComplete(content, position, publisher, extraArguments);
            return;
        }
        List<CompletionItem> list = new ArrayList<>(Math.min(items.size(), MAX_ITEMS));
        for (int i = 0; i < items.size() && i < MAX_ITEMS; i++) {
            CodeAssistItem item = items.get(i);
            item.sortText = String.format("%06d", Math.max(0, i));
            list.add(item);
        }
        publisher.setComparator((a, b) -> {
            String sa = a.sortText == null ? "" : a.sortText;
            String sb = b.sortText == null ? "" : b.sortText;
            return sa.compareTo(sb);
        });
        publisher.addItems(list);
    }

    @Override
    public int getIndentAdvance(@NonNull ContentReference content, int line, int column) {
        return base.getIndentAdvance(content, line, column);
    }

    @Override
    public int getIndentAdvance(@NonNull ContentReference content, int line, int column, int spaceCountOnLine, int tabCountOnLine) {
        return base.getIndentAdvance(content, line, column, spaceCountOnLine, tabCountOnLine);
    }

    @Override
    public boolean useTab() {
        return base.useTab();
    }

    @NonNull
    @Override
    public Formatter getFormatter() {
        return base.getFormatter();
    }

    @Override
    public SymbolPairMatch getSymbolPairs() {
        return base.getSymbolPairs();
    }

    @Nullable
    @Override
    public NewlineHandler[] getNewlineHandlers() {
        return base.getNewlineHandlers();
    }

    @Nullable
    @Override
    public QuickQuoteHandler getQuickQuoteHandler() {
        return base.getQuickQuoteHandler();
    }

    @Override
    public void destroy() {
        base.destroy();
    }
}
