package pro.sketchware.ai;

import android.app.Activity;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Sketchware Arena: the project's AI rules ("always use Kotlin", "Material 3 design", …): a text file in the
 * project's data folder that every AI request of the project gets in its system prompt (AI Assistant, AI Block,
 * code tools, the agent and opencode).
 */
public final class AiRules {

    /** The project open in the editor (set by DesignActivity / the agent), used by {@link AiAssistant#client}. */
    private static volatile String current;

    private AiRules() {
    }

    public static void setCurrent(@Nullable String scId) {
        current = scId;
    }

    @Nullable
    public static String current() {
        return current;
    }

    public static File file(String scId) {
        return new File(SketchwarePaths.getRoot(), "data/" + scId + "/ai_rules.md");
    }

    public static String read(@Nullable String scId) {
        if (scId == null || scId.isEmpty()) return "";
        File f = file(scId);
        if (!f.isFile()) return "";
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    public static void write(String scId, String rules) {
        File f = file(scId);
        try {
            if (rules == null || rules.trim().isEmpty()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                return;
            }
            File dir = f.getParentFile();
            if (dir != null) //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            Files.write(f.toPath(), rules.trim().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    /** The rules as a system prompt part, or null when the project has none. */
    @Nullable
    public static String systemText(@Nullable String scId) {
        String rules = read(scId);
        if (rules.isEmpty()) return null;
        return "The user set these rules for this project. ALWAYS follow them (they win over the defaults above, "
                + "unless that would break the requested output format):\n" + rules;
    }

    /** Editor of the rules with example chips. */
    public static void edit(Activity activity, String scId) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20, activity.getResources().getDisplayMetrics());
        box.setPadding(pad, pad / 3, pad, 0);
        TextView hint = new TextView(activity);
        hint.setText(R.string.ai_rules_info);
        hint.setAlpha(0.8f);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        box.addView(hint);
        TextInputLayout layout = new TextInputLayout(activity);
        layout.setHint(activity.getString(R.string.ai_rules_hint));
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setMinLines(5);
        input.setMaxLines(14);
        input.setGravity(Gravity.TOP);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setText(read(scId));
        layout.addView(input);
        box.addView(layout);
        VoiceInput.attach(activity, layout);
        ChipGroup chips = new ChipGroup(activity);
        String[] examples = activity.getResources().getStringArray(R.array.ai_rules_examples);
        for (String example : examples) {
            Chip chip = new Chip(activity);
            chip.setText(example);
            chip.setOnClickListener(v -> {
                String now = input.getText() == null ? "" : input.getText().toString().trim();
                input.setText(now.isEmpty() ? "- " + example : now + "\n- " + example);
                input.setSelection(input.getText().length());
            });
            chips.addView(chip);
        }
        box.addView(chips);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_rules_title)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) ->
                        write(scId, input.getText() == null ? "" : input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.ai_rules_clear, (d, w) -> write(scId, ""))
                .create();
        dialog.show();
    }
}
