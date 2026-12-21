package pro.sketchware.ai;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.event.SelectionChangeEvent;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.widget.CodeEditor;
import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;

/**
 * Sketchware Arena: the AI in the code editors (Java / Kotlin / Dart / XML):
 * <ul>
 *     <li>suggestions while typing: after a short pause the AI proposes how the line goes on, shown above the
 *     keyboard: ✓ inserts it (like Tab in Copilot), ✕ or typing on dismisses it;</li>
 *     <li>"AI on the code": explain, improve, add comments, find bugs, convert Java ↔ Kotlin, or write code from a
 *     description, for the selected code (or the whole file).</li>
 * </ul>
 */
public final class AiCodeTools {

    private static final String PREFS = "ai_code_tools";
    private static final long PAUSE_MS = 1300;
    private static final long MIN_INTERVAL_MS = 3500;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Activity activity;
    private final CodeEditor editor;
    private final String language;
    @Nullable
    private final File file;
    private boolean autoSuggest;
    private int generation;
    private long lastRequest;
    private boolean inserting;
    @Nullable
    private PopupWindow popup;
    @Nullable
    private AiClient pending;
    private final Runnable trigger = this::requestSuggestion;

    private AiCodeTools(Activity activity, CodeEditor editor, String language, @Nullable File file) {
        this.activity = activity;
        this.editor = editor;
        this.language = language;
        this.file = file;
    }

    /** Language name for a file name (java, kotlin, dart, xml…). */
    public static String languageOf(@Nullable String fileName) {
        if (fileName == null) return "java";
        String n = fileName.toLowerCase(Locale.ROOT);
        if (n.endsWith(".kt")) return "kotlin";
        if (n.endsWith(".dart")) return "dart";
        if (n.endsWith(".xml")) return "xml";
        if (n.endsWith(".json")) return "json";
        if (n.endsWith(".js") || n.endsWith(".mjs")) return "javascript";
        if (n.endsWith(".css")) return "css";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "html";
        if (n.endsWith(".gradle") || n.endsWith(".kts")) return "groovy";
        return "java";
    }

    /** Installs the tools on {@code editor}; the suggestions while typing follow the saved switch. */
    public static AiCodeTools attach(Activity activity, CodeEditor editor, String language, @Nullable File file) {
        AiCodeTools tools = new AiCodeTools(activity, editor, language, file);
        tools.autoSuggest = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("auto_suggest", false);
        editor.subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> tools.onContentChange(event));
        editor.subscribeEvent(SelectionChangeEvent.class, (event, unsubscribe) -> {
            if (event.getCause() == SelectionChangeEvent.CAUSE_TAP || event.getCause() == SelectionChangeEvent.CAUSE_SELECTION_HANDLE
                    || event.getCause() == SelectionChangeEvent.CAUSE_LONG_PRESS) {
                tools.dismiss();
            }
        });
        return tools;
    }

    public boolean isAutoSuggest() {
        return autoSuggest;
    }

    public void setAutoSuggest(boolean enabled) {
        autoSuggest = enabled;
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("auto_suggest", enabled).apply();
        if (!enabled) {
            MAIN.removeCallbacks(trigger);
            dismiss();
        } else if (AiAssistant.client(activity) == null) {
            AiAssistant.showSettings(activity, null);
        }
    }

    private void onContentChange(ContentChangeEvent event) {
        if (inserting) return;
        generation++;
        dismiss();
        MAIN.removeCallbacks(trigger);
        AiClient p = pending;
        if (p != null) p.cancel();
        if (!autoSuggest || event.isCausedByUndoManager() || event.getAction() != ContentChangeEvent.ACTION_INSERT) return;
        CharSequence typed = event.getChangedText();
        if (typed == null || typed.length() > 2) return; // pastes and completions: no suggestion
        MAIN.postDelayed(trigger, PAUSE_MS);
    }

    private void requestSuggestion() {
        if (activity.isFinishing() || editor.getCursor().isSelected()) return;
        long now = System.currentTimeMillis();
        if (now - lastRequest < MIN_INTERVAL_MS) {
            MAIN.postDelayed(trigger, MIN_INTERVAL_MS - (now - lastRequest));
            return;
        }
        lastRequest = now;
        complete(false);
    }

    /** Asks the AI how the code goes on at the cursor ({@code longer}: up to a block, from the menu). */
    public void complete(boolean longer) {
        AiClient client = AiAssistant.client(activity);
        if (client == null) {
            if (longer) AiAssistant.showSettings(activity, null);
            return;
        }
        Content text = editor.getText();
        int cursor = editor.getCursor().getRight();
        String all = text.toString();
        cursor = Math.max(0, Math.min(cursor, all.length()));
        String before = all.substring(Math.max(0, cursor - 4000), cursor);
        String after = all.substring(cursor, Math.min(all.length(), cursor + 1200));
        int myGeneration = generation;
        int myCursor = cursor;
        client.maxTokens = longer ? 900 : 160;
        client.temperature = 0.15;
        pending = client;
        if (longer) SketchwareUtil.toast(activity.getString(R.string.ai_code_completing));
        String system = "You are a code completion engine inside a mobile IDE (Sketchware Pro). Continue the " + language
                + " code exactly at <CURSOR>. Output ONLY the text to insert at the cursor: no markdown fences, no "
                + "explanations, never repeat code that is already before or after the cursor. "
                + (longer ? "Complete the current statement and the logical block around it (up to ~20 lines)."
                : "Keep it short: finish the current line or statement (at most 3 lines).")
                + " Match the indentation and style of the file.";
        String user = (file != null ? "File: " + file.getName() + "\n" : "") + "```" + language + "\n" + before + "<CURSOR>" + after + "\n```";
        new Thread(() -> {
            String answer;
            try {
                answer = client.ask(system, user);
            } catch (Exception e) {
                if (longer) MAIN.post(() -> SketchwareUtil.toast("❌ " + e.getMessage()));
                return;
            } finally {
                if (pending == client) pending = null;
            }
            String suggestion = cleanSuggestion(answer, before, after);
            MAIN.post(() -> {
                if (activity.isFinishing() || myGeneration != generation || suggestion.isEmpty()) {
                    if (longer && suggestion.isEmpty()) SketchwareUtil.toast(activity.getString(R.string.ai_code_no_suggestion));
                    return;
                }
                showSuggestion(suggestion, myCursor);
            });
        }, "ai-complete").start();
    }

    /** The answer without fences, "<CURSOR>" echoes and the part the AI repeated from before the cursor. */
    static String cleanSuggestion(String answer, String before, String after) {
        if (answer == null) return "";
        String s = AiClient.stripThinking(answer);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("```[\\w+-]*\\s*\\n?(.*?)```", java.util.regex.Pattern.DOTALL).matcher(s);
        if (m.find()) s = m.group(1);
        s = s.replace("<CURSOR>", "");
        while (s.endsWith("\n\n")) s = s.substring(0, s.length() - 1);
        // the AI often repeats the current line: keep only what is new
        int lineStart = before.lastIndexOf('\n') + 1;
        String currentLine = before.substring(lineStart);
        String trimmedLine = currentLine.trim();
        if (!trimmedLine.isEmpty()) {
            String st = s.replaceFirst("^\\s+", "");
            if (st.startsWith(trimmedLine)) s = st.substring(trimmedLine.length());
        }
        if (!after.isEmpty() && s.endsWith(after.trim()) && after.trim().length() > 2) {
            s = s.substring(0, s.length() - after.trim().length());
        }
        return s.isEmpty() || s.trim().isEmpty() ? "" : s;
    }

    private void showSuggestion(String suggestion, int at) {
        dismiss();
        MaterialCardView card = new MaterialCardView(activity);
        card.setCardElevation(dp(6));
        card.setRadius(dp(14));
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(8), dp(8), dp(4));
        TextView label = new TextView(activity);
        label.setText(R.string.ai_code_suggestion);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        label.setAlpha(0.7f);
        box.addView(label);
        TextView code = new TextView(activity);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        code.setMaxLines(6);
        code.setEllipsize(TextUtils.TruncateAt.END);
        code.setText(suggestion);
        code.setAlpha(0.85f);
        box.addView(code);
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.END);
        MaterialButton reject = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        reject.setText("✕");
        MaterialButton accept = new MaterialButton(activity);
        accept.setText(R.string.ai_code_accept);
        buttons.addView(reject);
        buttons.addView(accept);
        box.addView(buttons);
        card.addView(box);
        card.setCardBackgroundColor(ThemeUtils.getColor(activity, R.attr.colorSurfaceContainerHigh));
        PopupWindow window = new PopupWindow(card, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        window.setBackgroundDrawable(new ColorDrawable(0));
        window.setOutsideTouchable(false);
        window.setElevation(dp(6));
        reject.setOnClickListener(v -> dismiss());
        accept.setOnClickListener(v -> {
            dismiss();
            insertAt(at, suggestion);
        });
        popup = window;
        try {
            window.showAtLocation(editor, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, dp(64));
        } catch (Exception ignored) {
            popup = null;
        }
    }

    private void insertAt(int index, String text) {
        Content content = editor.getText();
        int i = Math.max(0, Math.min(index, content.length()));
        CharPosition pos = content.getIndexer().getCharPosition(i);
        inserting = true;
        try {
            content.insert(pos.line, pos.column, text);
            CharPosition end = content.getIndexer().getCharPosition(Math.min(i + text.length(), content.length()));
            editor.setSelection(end.line, end.column);
        } finally {
            inserting = false;
        }
    }

    public void dismiss() {
        PopupWindow p = popup;
        popup = null;
        if (p != null) {
            try {
                p.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ AI on the code

    /** The selection (or the whole file) and the actions on it. */
    public void showActions() {
        boolean selected = editor.getCursor().isSelected();
        String all = editor.getText().toString();
        int left = selected ? editor.getCursor().getLeft() : 0;
        int right = selected ? editor.getCursor().getRight() : all.length();
        String code = all.substring(Math.max(0, left), Math.min(all.length(), right));
        boolean kotlin = language.equals("kotlin");
        boolean javaOrKotlin = language.equals("java") || kotlin;
        String[] items = {
                activity.getString(R.string.ai_code_explain),
                activity.getString(R.string.ai_code_bugs),
                activity.getString(R.string.ai_code_improve),
                activity.getString(R.string.ai_code_comment),
                activity.getString(kotlin ? R.string.ai_code_to_java : R.string.ai_code_to_kotlin),
                activity.getString(R.string.ai_code_write),
                activity.getString(R.string.ai_code_complete)};
        new MaterialAlertDialogBuilder(activity)
                .setTitle(selected ? R.string.ai_code_title_selection : R.string.ai_code_title_file)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0 -> explain(code, false);
                        case 1 -> explain(code, true);
                        case 2 -> rewrite(code, left, right, "Improve this code: make it cleaner, safer and faster without "
                                + "changing what it does. Keep the same language and API.");
                        case 3 -> rewrite(code, left, right, "Add short, helpful comments to this code (in "
                                + AiAssistant.userLanguage() + "). Don't change the code itself.");
                        case 4 -> {
                            if (!javaOrKotlin) {
                                SketchwareUtil.toast(activity.getString(R.string.ai_code_convert_only));
                                return;
                            }
                            convert(code, kotlin);
                        }
                        case 5 -> writeFromDescription(left, right, selected);
                        default -> complete(true);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void explain(String code, boolean bugs) {
        String system = bugs
                ? "You review " + language + " code of a Sketchware Pro project (Android). Find real bugs: crashes, null "
                + "pointers, leaks, wrong logic, threading and lifecycle problems. For each: the line, why it's wrong and the "
                + "fixed code. If it looks fine, say so. Be concise. Answer in " + AiAssistant.userLanguage() + "."
                : "You explain " + language + " code to a Sketchware Pro user who may not be a programmer: what it does, step "
                + "by step, in simple words. Be concise. Answer in " + AiAssistant.userLanguage() + ".";
        AiAssistant.chat(activity, activity.getString(bugs ? R.string.ai_code_bugs : R.string.ai_code_explain), system,
                AiClient.Message.user("```" + language + "\n" + clip(code) + "\n```"), null, null);
    }

    private void rewrite(String code, int left, int right, String task) {
        String system = "You edit " + language + " code of a Sketchware Pro project. " + task + " Output ONLY the full new "
                + "code in one ```" + language + " block, nothing else.";
        AiAssistant.run(activity, activity.getString(R.string.ai_generating), system,
                AiClient.Message.user("```" + language + "\n" + clip(code) + "\n```"), language, answer -> {
                    String result = AiClient.extractCode(answer, language);
                    if (result.trim().isEmpty()) {
                        AiAssistant.showText(activity, activity.getString(R.string.ai_code_title_file), answer);
                        return;
                    }
                    preview(result, activity.getString(R.string.ai_code_replace), () -> replace(left, right, result));
                });
    }

    private void convert(String code, boolean fromKotlin) {
        String target = fromKotlin ? "java" : "kotlin";
        String system = "Convert this " + (fromKotlin ? "Kotlin" : "Java") + " Android code to idiomatic " + (fromKotlin ? "Java" : "Kotlin")
                + " with the same behaviour (same class / method names). Output ONLY the code in one ```" + target + " block.";
        AiAssistant.run(activity, activity.getString(R.string.ai_generating), system,
                AiClient.Message.user("```" + language + "\n" + clip(code) + "\n```"), target, answer -> {
                    String result = AiClient.extractCode(answer, target);
                    Runnable saveAsFile = file == null ? null : () -> {
                        String base = file.getName().replaceFirst("\\.[^.]+$", "");
                        File out = new File(file.getParentFile(), base + (fromKotlin ? ".java" : ".kt"));
                        if (out.exists()) {
                            SketchwareUtil.toast(activity.getString(R.string.ai_code_file_exists, out.getName()));
                            return;
                        }
                        try {
                            Files.write(out.toPath(), result.getBytes(StandardCharsets.UTF_8));
                            SketchwareUtil.toast(activity.getString(R.string.ai_code_saved_as, out.getName()));
                        } catch (Exception e) {
                            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                        }
                    };
                    preview(result, saveAsFile == null ? null : activity.getString(R.string.ai_code_save_as_file), saveAsFile);
                });
    }

    private void writeFromDescription(int left, int right, boolean replaceSelection) {
        AiAssistant.promptDialog(activity, activity.getString(R.string.ai_code_write), activity.getString(R.string.ai_code_write_hint), prompt -> {
            String all = editor.getText().toString();
            String before = all.substring(Math.max(0, left - 3000), Math.max(0, left));
            String after = all.substring(Math.min(all.length(), right), Math.min(all.length(), right + 800));
            String system = "You write " + language + " code for a Sketchware Pro project (Android). Write the code the user "
                    + "asks for, to be inserted at <HERE> in the file. Output ONLY that code in one ```" + language + " block.";
            String user = "Request: " + prompt + "\n\n```" + language + "\n" + before + "<HERE>" + after + "\n```";
            AiAssistant.run(activity, activity.getString(R.string.ai_generating), system, AiClient.Message.user(user), language, answer -> {
                String result = AiClient.extractCode(answer, language);
                preview(result, activity.getString(replaceSelection ? R.string.ai_code_replace : R.string.ai_code_insert),
                        () -> replace(left, right, result));
            });
        });
    }

    private void replace(int left, int right, String text) {
        Content content = editor.getText();
        int l = Math.max(0, Math.min(left, content.length()));
        int r = Math.max(l, Math.min(right, content.length()));
        inserting = true;
        try {
            content.replace(l, r, text);
            CharPosition end = content.getIndexer().getCharPosition(Math.min(l + text.length(), content.length()));
            editor.setSelection(end.line, end.column);
        } finally {
            inserting = false;
        }
        SketchwareUtil.toast(activity.getString(R.string.ai_code_applied));
    }

    /** The result with Copy and (optionally) an apply button. */
    private void preview(String code, @Nullable String applyLabel, @Nullable Runnable apply) {
        TextView view = new TextView(activity);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        view.setTextIsSelectable(true);
        view.setText(code);
        view.setPadding(dp(20), dp(8), dp(20), dp(8));
        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.addView(view);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_code_result)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.ai_copy, (d, w) -> {
                    ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                            .setPrimaryClip(ClipData.newPlainText("code", code));
                    SketchwareUtil.toast(activity.getString(R.string.ai_copied));
                });
        if (apply != null && applyLabel != null) builder.setPositiveButton(applyLabel, (d, w) -> apply.run());
        builder.show();
    }

    private static String clip(String code) {
        return code.length() > 24000 ? code.substring(0, 24000) + "\n// …" : code;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.getResources().getDisplayMetrics());
    }
}
