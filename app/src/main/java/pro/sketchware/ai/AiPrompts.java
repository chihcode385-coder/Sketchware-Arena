package pro.sketchware.ai;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: the prompt library: requests the user sends often, saved once and inserted with one tap in
 * every AI text field (AI layout / logic / block, the agent, the code tools…).
 */
public final class AiPrompts {

    private static final String PREFS = "ai_prompts";

    public static final class Prompt {
        public String title;
        public String text;

        Prompt(String title, String text) {
            this.title = title;
            this.text = text;
        }
    }

    private AiPrompts() {
    }

    public static List<Prompt> all(Context context) {
        List<Prompt> list = new ArrayList<>();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String json = prefs.getString("list", null);
        if (json == null) {
            // first use: a few examples
            String[] examples = context.getResources().getStringArray(R.array.ai_prompt_examples);
            for (String e : examples) {
                int bar = e.indexOf('|');
                if (bar > 0) list.add(new Prompt(e.substring(0, bar), e.substring(bar + 1)));
            }
            save(context, list);
            return list;
        }
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                list.add(new Prompt(o.optString("title"), o.optString("text")));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private static void save(Context context, List<Prompt> list) {
        JSONArray array = new JSONArray();
        for (Prompt p : list) {
            try {
                array.put(new JSONObject().put("title", p.title).put("text", p.text));
            } catch (Exception ignored) {
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("list", array.toString()).apply();
    }

    /** Adds the library to {@code layout} (its end icon): pick a saved prompt or save the current text. */
    public static void attach(Activity activity, TextInputLayout layout) {
        layout.setEndIconMode(TextInputLayout.END_ICON_CUSTOM);
        layout.setEndIconDrawable(R.drawable.ic_mtrl_bookmark);
        layout.setEndIconContentDescription(activity.getString(R.string.ai_prompts_title));
        layout.setEndIconOnClickListener(v -> {
            EditText edit = layout.getEditText();
            if (edit != null) show(activity, edit);
        });
    }

    /** The library for a text field: tap = insert, "Save current" adds the field's text. */
    public static void show(Activity activity, @Nullable EditText target) {
        List<Prompt> list = all(activity);
        List<String> items = new ArrayList<>();
        for (Prompt p : list) items.add("📌 " + p.title);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_prompts_title)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    Prompt p = list.get(which);
                    if (target == null) {
                        edit(activity, p, list);
                        return;
                    }
                    String now = target.getText() == null ? "" : target.getText().toString().trim();
                    target.setText(now.isEmpty() ? p.text : now + "\n" + p.text);
                    target.setSelection(target.getText().length());
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.ai_prompts_manage, (d, w) -> manage(activity));
        if (target != null) {
            builder.setPositiveButton(R.string.ai_prompts_save_current, (d, w) -> {
                String text = target.getText() == null ? "" : target.getText().toString().trim();
                if (text.isEmpty()) {
                    SketchwareUtil.toast(activity.getString(R.string.ai_prompt_empty));
                    return;
                }
                edit(activity, new Prompt(text.length() > 40 ? text.substring(0, 40) + "…" : text, text), null);
            });
        }
        if (list.isEmpty()) builder.setMessage(R.string.ai_prompts_empty);
        builder.show();
    }

    /** All prompts: tap to edit, add new ones. */
    public static void manage(Activity activity) {
        List<Prompt> list = all(activity);
        List<String> items = new ArrayList<>();
        for (Prompt p : list) items.add(p.title);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_prompts_manage)
                .setItems(items.toArray(new String[0]), (d, which) -> edit(activity, list.get(which), list))
                .setPositiveButton(R.string.ai_prompts_add, (d, w) -> edit(activity, new Prompt("", ""), null))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Edits {@code prompt}: a new one when {@code existing} is null, else one of {@code existing}. */
    private static void edit(Activity activity, Prompt prompt, @Nullable List<Prompt> existing) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20, activity.getResources().getDisplayMetrics());
        box.setPadding(pad, pad / 3, pad, 0);
        TextInputLayout titleLayout = new TextInputLayout(activity);
        titleLayout.setHint(activity.getString(R.string.ai_prompts_name));
        TextInputEditText title = new TextInputEditText(titleLayout.getContext());
        title.setSingleLine(true);
        title.setText(prompt.title);
        titleLayout.addView(title);
        box.addView(titleLayout);
        TextInputLayout textLayout = new TextInputLayout(activity);
        textLayout.setHint(activity.getString(R.string.ai_prompts_text));
        TextInputEditText text = new TextInputEditText(textLayout.getContext());
        text.setMinLines(4);
        text.setGravity(Gravity.TOP);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setText(prompt.text);
        textLayout.addView(text);
        box.addView(textLayout);
        VoiceInput.attach(activity, textLayout);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(existing == null ? R.string.ai_prompts_add : R.string.ai_prompts_edit)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String t = title.getText() == null ? "" : title.getText().toString().trim();
                    String body = text.getText() == null ? "" : text.getText().toString().trim();
                    if (body.isEmpty()) return;
                    if (t.isEmpty()) t = body.length() > 40 ? body.substring(0, 40) + "…" : body;
                    List<Prompt> list = existing != null ? existing : all(activity);
                    if (existing == null) {
                        list.add(new Prompt(t, body));
                    } else {
                        prompt.title = t;
                        prompt.text = body;
                    }
                    save(activity, list);
                    SketchwareUtil.toast(activity.getString(R.string.ai_prompts_saved));
                })
                .setNegativeButton(android.R.string.cancel, null);
        if (existing != null) {
            builder.setNeutralButton(R.string.ai_prompts_delete, (d, w) -> {
                existing.remove(prompt);
                save(activity, existing);
            });
        }
        builder.show();
    }
}
