package pro.sketchware.activities.blocksmanager;

import android.app.Activity;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: "Add a programming language" of the Block Manager's long-press sheet. The AI translates the block's
 * code (and imports / files) into another language and the translation is saved inside the block
 * ({@link BlockLanguages#KEY_TRANSLATIONS}). A project of that language then uses the translation: a Kotlin project
 * uses the Kotlin translation instead of the automatic Java → Kotlin conversion, a Java project can use a Kotlin block
 * that has a Java translation, a Flutter project a block with a Dart translation.
 */
public final class BlockTranslator {

    private static final String SYSTEM = """
            You translate custom blocks of Sketchware (an Android app builder) from one programming language to another.
            A block's code is a Java String.format template: each %s (or %1$s, %2$s …) is replaced by the value of one
            parameter of the block's spec, in order, then come two more values: the code of the blocks put inside the
            block's first and second inner area. Rules for the translated code:
            - keep exactly the same placeholders, in the same order and the same number (a literal percent sign is %%);
            - parameters are inserted as expressions of the target language (a text parameter is already a quoted string);
            - Java: statements end with ';'. Kotlin: no ';', use Kotlin APIs and null-safety; the code runs inside an
              AppCompatActivity (or Fragment) whose views and variables have the same names as in Java.
            - Dart (Flutter): the code runs inside the State class of a StatefulWidget ('context', 'setState' available),
              use Flutter / Dart APIs.
            - imports: the classes the translated code needs, one per line (Kotlin / Java: fully qualified names;
              Dart: package:… URIs). Return "" if none.
            - files: translate every source file of the block into the target language (Helper.java → Helper.kt for
              Kotlin, .kt → .java for Java, → .dart for Dart). Leave XML files out (they are kept as they are).
            Answer with ONE JSON object only, no markdown:
            {"code": "<translated template>", "imports": "<one per line>", "files": [{"name": "Helper.kt", "content": "…"}], "notes": "<short notes for the user>"}
            """;

    private BlockTranslator() {
    }

    private static int dp(Activity a, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
    }

    /** Short description for the long-press sheet: the saved translations. */
    @NonNull
    public static String describe(@NonNull Activity activity, @NonNull Map<String, Object> block) {
        List<String> saved = new ArrayList<>();
        for (String l : BlockLanguages.translatedLanguages(block)) saved.add(activity.getString(BlockLanguages.title(l)));
        return saved.isEmpty() ? activity.getString(R.string.block_translate_desc)
                : activity.getString(R.string.block_translate_saved, String.join(", ", saved));
    }

    /**
     * Chooses the language, then translates or shows / deletes a saved translation.
     *
     * @param save writes block.json (the block map is changed in place) and refreshes the list
     */
    public static void start(@NonNull Activity activity, @NonNull String blocksPath, @NonNull Map<String, Object> block,
                             @NonNull Runnable save) {
        String own = BlockLanguages.of(block);
        List<String> targets = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (String l : BlockLanguages.ALL) {
            if (l.equals(own)) continue;
            targets.add(l);
            String label = activity.getString(BlockLanguages.title(l));
            if (BlockLanguages.translation(block, l) != null) label += "  ✓ " + activity.getString(R.string.block_translate_saved_mark);
            labels.add(label);
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.block_translate_title, String.valueOf(block.get("name")),
                        activity.getString(BlockLanguages.title(own))))
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    String target = targets.get(which);
                    if (BlockLanguages.translation(block, target) != null) {
                        showSaved(activity, blocksPath, block, target, save);
                    } else {
                        translate(activity, blocksPath, block, target, save);
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void showSaved(Activity activity, String blocksPath, Map<String, Object> block, String target, Runnable save) {
        Map<String, Object> view = BlockLanguages.forProject(block, target);
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.block_translate_saved_title, activity.getString(BlockLanguages.title(target))))
                .setView(codeView(activity, summary(view)))
                .setPositiveButton(R.string.block_translate_again, (d, w) -> translate(activity, blocksPath, block, target, save))
                .setNegativeButton(R.string.common_word_delete, (d, w) -> {
                    BlockLanguages.removeTranslation(block, target);
                    save.run();
                    SketchwareUtil.toast(activity.getString(R.string.block_translate_deleted));
                });
        if (!BlockLanguages.DART.equals(target)) {
            dialog.setNeutralButton(R.string.block_ai_test, (d, w) -> BlockAiActions.test(activity, blocksPath, view, false));
        }
        dialog.show();
    }

    private static void translate(Activity activity, String blocksPath, Map<String, Object> block, String target, Runnable save) {
        String own = BlockLanguages.of(block);
        StringBuilder prompt = new StringBuilder();
        prompt.append("Translate this block from ").append(name(own)).append(" to ").append(name(target)).append(".\n\n");
        prompt.append("Block name: ").append(block.get("name")).append('\n');
        prompt.append("Spec: ").append(block.get("spec")).append('\n');
        prompt.append("Type: ").append(block.get("type") == null ? " " : block.get("type")).append('\n');
        prompt.append("Code template:\n").append(block.get("code") == null ? "" : block.get("code")).append("\n\n");
        Object imports = block.get("imports");
        if (imports != null && !imports.toString().trim().isEmpty()) prompt.append("Imports:\n").append(imports).append("\n\n");
        String deps = BlockAttachments.dependencies(block);
        if (!deps.trim().isEmpty()) prompt.append("Libraries (stay the same): ").append(deps).append("\n\n");
        for (Map.Entry<String, String> f : BlockAttachments.files(block).entrySet()) {
            if (BlockAttachments.isXml(f.getKey())) continue;
            prompt.append("File ").append(f.getKey()).append(":\n").append(f.getValue()).append("\n\n");
        }
        AiAssistant.run(activity, activity.getString(R.string.block_translate_running, activity.getString(BlockLanguages.title(target))),
                SYSTEM, AiClient.Message.user(prompt.toString()), "json", answer -> {
                    JSONObject json = json(answer);
                    String code = json == null ? "" : json.optString("code", "");
                    if (code.trim().isEmpty()) {
                        AiAssistant.showText(activity, activity.getString(R.string.block_translate_failed), answer);
                        return;
                    }
                    LinkedHashMap<String, String> files = new LinkedHashMap<>();
                    JSONArray array = json.optJSONArray("files");
                    if (array != null) for (int i = 0; i < array.length(); i++) {
                        JSONObject f = array.optJSONObject(i);
                        if (f == null) continue;
                        String fileName = BlockAttachments.safeName(f.optString("name", ""));
                        if (fileName.isEmpty() || !BlockAttachments.fitsLanguage(fileName, target)) continue;
                        files.put(fileName, f.optString("content", ""));
                    }
                    if (!files.isEmpty() && !BlockLanguages.DART.equals(target)) {
                        // XML resources / the manifest part stay the block's own
                        for (Map.Entry<String, String> f : BlockAttachments.files(block).entrySet()) {
                            if (BlockAttachments.isXml(f.getKey())) files.putIfAbsent(f.getKey(), f.getValue());
                        }
                    }
                    BlockLanguages.putTranslation(block, target, code, json.optString("imports", ""), files);
                    save.run();
                    String notes = json.optString("notes", "").trim();
                    Map<String, Object> view = BlockLanguages.forProject(block, target);
                    MaterialAlertDialogBuilder done = new MaterialAlertDialogBuilder(activity)
                            .setIcon(R.drawable.ic_mtrl_check)
                            .setTitle(activity.getString(R.string.block_translate_done, activity.getString(BlockLanguages.title(target))))
                            .setView(codeView(activity, (notes.isEmpty() ? "" : notes + "\n\n") + summary(view)))
                            .setPositiveButton(android.R.string.ok, null);
                    if (!BlockLanguages.DART.equals(target)) {
                        done.setNeutralButton(R.string.block_ai_test, (d, w) -> BlockAiActions.test(activity, blocksPath, view, false));
                    }
                    done.show();
                });
    }

    private static String name(String language) {
        return switch (language) {
            case BlockLanguages.KOTLIN -> "Kotlin";
            case BlockLanguages.DART -> "Dart (Flutter)";
            default -> "Java";
        };
    }

    private static String summary(Map<String, Object> view) {
        StringBuilder sb = new StringBuilder();
        sb.append(view.get("code") == null ? "" : view.get("code"));
        Object imports = view.get("imports");
        if (imports != null && !imports.toString().trim().isEmpty()) sb.append("\n\n// imports\n").append(imports);
        for (Map.Entry<String, String> f : BlockAttachments.files(view).entrySet()) {
            sb.append("\n\n// ").append(f.getKey()).append('\n').append(f.getValue());
        }
        return sb.toString().trim();
    }

    private static NestedScrollView codeView(Activity activity, String text) {
        TextView t = new TextView(activity);
        t.setText(text);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextIsSelectable(true);
        t.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), dp(activity, 8));
        HorizontalScrollView hs = new HorizontalScrollView(activity);
        hs.addView(t);
        NestedScrollView vs = new NestedScrollView(activity);
        vs.addView(hs);
        return vs;
    }

    @Nullable
    private static JSONObject json(String answer) {
        if (answer == null) return null;
        String text = answer.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return new JSONObject(text.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }
}
