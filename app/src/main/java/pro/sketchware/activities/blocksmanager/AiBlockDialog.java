package pro.sketchware.activities.blocksmanager;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import mod.hey.studios.editor.manage.block.v2.BlockLoader;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.GsonUtils;
import pro.sketchware.utility.PropertiesUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: "AI Block" – the AI of the AI settings writes a custom block (spec, type, code, imports, and the
 * files / libraries it needs) from a description. The result is shown, then the user picks the folder of the Block
 * Manager it goes into, and it is saved there as a block without palette.
 */
public final class AiBlockDialog {

    public interface OnSaved {
        void onSaved(@NonNull String folderId);
    }

    private final Activity activity;
    private final String blocksPath;
    private final BlockFoldersStore folders;
    private final String suggestedFolder;
    private final OnSaved onSaved;
    private volatile boolean cancelled;

    public AiBlockDialog(@NonNull Activity activity, @NonNull String blocksPath, @Nullable BlockFoldersStore folders,
                         @Nullable String suggestedFolder, @NonNull OnSaved onSaved) {
        this.activity = activity;
        this.blocksPath = blocksPath;
        this.folders = folders;
        this.suggestedFolder = suggestedFolder == null ? BlockFoldersStore.ROOT : suggestedFolder;
        this.onSaved = onSaved;
    }

    private int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ step 1: description

    public void show() {
        show("", BlockLanguages.JAVA);
    }

    private void show(String description, String startLanguage) {
        if (AiAssistant.client(activity) == null) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.ai_block_title)
                    .setMessage(R.string.ai_block_no_ai)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView info = new TextView(activity);
        info.setText(R.string.ai_block_message);
        box.addView(info);
        TextInputLayout layout = new TextInputLayout(activity);
        layout.setHint(activity.getString(R.string.ai_block_description_hint));
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setMinLines(3);
        input.setMaxLines(8);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setText(description);
        layout.addView(input);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        box.addView(layout, lp);
        TextView languageTitle = new TextView(activity);
        languageTitle.setText(R.string.block_language_title);
        languageTitle.setPadding(0, dp(12), 0, dp(4));
        box.addView(languageTitle);
        MaterialButtonToggleGroup group = new MaterialButtonToggleGroup(activity);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        String[] languages = BlockLanguages.ALL;
        int[] ids = new int[languages.length];
        for (int i = 0; i < languages.length; i++) {
            com.google.android.material.button.MaterialButton b = new com.google.android.material.button.MaterialButton(activity,
                    null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            b.setId(View.generateViewId());
            ids[i] = b.getId();
            b.setText(BlockLanguages.title(languages[i]));
            group.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (languages[i].equals(startLanguage)) group.check(b.getId());
        }
        if (group.getCheckedButtonId() == View.NO_ID) group.check(ids[0]);
        box.addView(group, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.addView(box);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_block_title)
                .setView(scroll)
                .setPositiveButton(R.string.ai_block_generate, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = Helper.getText(input).trim();
            if (text.isEmpty()) {
                layout.setError(activity.getString(R.string.ai_block_description_needed));
                return;
            }
            String language = languages[0];
            for (int i = 0; i < ids.length; i++) if (ids[i] == group.getCheckedButtonId()) language = languages[i];
            dialog.dismiss();
            generate(text, language);
        }));
        dialog.show();
    }

    // ------------------------------------------------------------------ step 2: generate

    private static final String SYSTEM = """
            You create custom blocks for Sketchware Pro (a block-based Android app builder). Reply with ONE JSON object \
            only, no explanation, no markdown fences:
            {"name": "...", "type": "...", "spec": "...", "spec2": "", "color": "#RRGGBB", "imports": "", "code": "...", \
            "files": [{"name": "...", "content": "..."}], "dependencies": "", "summary": "..."}
            Rules:
            - name: the block's unique id, camelCase letters and digits only, e.g. "showSnackbarText".
            - type: " " = regular statement block, "c" = statement block with one inner block area, "e" = two inner areas \
            (if/else-like, spec2 is the label of the second area), "s" = reporter returning a String, "d" = reporter \
            returning a number (double), "b" = boolean condition, "f" = final statement (nothing can follow it).
            - spec: the text shown on the block, written in the language of the user's description, with parameters: %s = \
            text input, %d = number input, %b = boolean input, %m.view %m.textview %m.edittext %m.imageview %m.listview = \
            a view of the screen, %m.varMap = a Map variable, %m.listStr / %m.listInt / %m.listMap = list variables, \
            %m.intent, %m.activity, %m.color, %m.drawable. Example: "show snackbar %s on %m.view".
            - code: the code of the block. It is passed to String.format with the parameters in the order of the spec: \
            use %s (or %1$s, %2$s, …) for every parameter; after the parameters come the code of the first inner area and \
            of the second inner area ("c"/"e" blocks), e.g. "if (%1$s) {\\n%2$s\\n}". A literal percent sign must be %%. \
            Text parameters arrive as quoted literals or expressions, number parameters as numbers, views as their \
            variable names (e.g. textview1). Reporters (s/d/b) are expressions without a trailing semicolon. Statements end \
            with ";". The code runs inside the Activity (Java/Kotlin: `this`/getApplicationContext() are available).
            - imports: the import lines the code needs, one per line (Java/Kotlin: "android.widget.Toast"; Dart: \
            "package:http/http.dart"), "" if none.
            - files: only when the block needs a helper class or a small library: whole source files (.java or .kt for \
            Java/Kotlin blocks, .dart for Dart blocks) with a package line (Java/Kotlin); the code then uses that class. \
            [] if none. Keep them complete and compilable.
            - dependencies: libraries the code needs, one per line: Maven coordinates (group:artifact:version) for \
            Java/Kotlin, pub.dev packages ("http: ^1.2.0") for Dart. "" if the Android SDK / Flutter SDK is enough.
            - color: a fitting block color.
            - summary: one short sentence describing the block, in the language of the user's description.
            """;

    private void generate(String description, String language) {
        AiClient client = AiAssistant.client(activity);
        if (client == null) return;
        cancelled = false;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(8));
        TextView status = new TextView(activity);
        status.setText(R.string.ai_block_generating);
        box.addView(status);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        box.addView(progress, lp);
        AlertDialog wait = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_block_title)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(R.string.common_word_cancel, (d, w) -> cancelled = true)
                .show();
        String languageName = switch (language) {
            case BlockLanguages.KOTLIN -> "Kotlin (the code of the block is Kotlin)";
            case BlockLanguages.DART -> "Dart for Flutter projects (the code of the block is Dart; it runs inside the State "
                    + "class of the page: setState, context and the page's widgets' controllers are available)";
            default -> "Java";
        };
        String prompt = "Language of the block: " + languageName + "\n\nThe block the user wants:\n" + description;
        new Thread(() -> {
            String answer = null;
            String error = null;
            try {
                answer = client.ask(SYSTEM, prompt);
            } catch (Exception e) {
                error = e.getMessage();
            }
            String finalAnswer = answer;
            String finalError = error;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                try {
                    wait.dismiss();
                } catch (Exception ignored) {
                }
                if (cancelled) return;
                if (finalAnswer == null) {
                    retryDialog(description, language, String.valueOf(finalError));
                    return;
                }
                HashMap<String, Object> block;
                try {
                    block = parse(finalAnswer, language);
                } catch (Exception e) {
                    retryDialog(description, language, activity.getString(R.string.ai_block_bad_answer, e.getMessage()));
                    return;
                }
                preview(description, language, block);
            });
        }, "ai-block").start();
    }

    private void retryDialog(String description, String language, String message) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_block_failed)
                .setMessage(message)
                .setPositiveButton(R.string.ai_block_try_again, (d, w) -> generate(description, language))
                .setNeutralButton(R.string.ai_block_change_description, (d, w) -> show(description, language))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /** The AI's JSON → a block of block.json (direct block, palette -2). */
    private HashMap<String, Object> parse(String answer, String language) throws Exception {
        String text = answer.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) throw new Exception("no JSON object");
        JSONObject json = new JSONObject(text.substring(start, end + 1));
        String name = json.optString("name", "").replaceAll("[^A-Za-z0-9_]", "");
        if (name.isEmpty()) name = "aiBlock";
        if (!Character.isLetter(name.charAt(0))) name = "b" + name;
        String type = json.optString("type", " ");
        if (!java.util.Arrays.asList(" ", "c", "e", "s", "d", "b", "f").contains(type)) type = type.trim().isEmpty() ? " " : type.trim();
        if (type.equals("regular")) type = " ";
        String spec = json.optString("spec", "").trim();
        if (spec.isEmpty()) throw new Exception("the block has no spec");
        String code = json.optString("code", "");
        if (code.trim().isEmpty()) throw new Exception("the block has no code");
        String color = json.optString("color", BlockLanguages.DEFAULT_COLOR).trim();
        if (!PropertiesUtil.isHexColor(color)) color = BlockLanguages.DEFAULT_COLOR;
        HashMap<String, Object> block = new HashMap<>();
        block.put("name", name);
        block.put("type", type);
        block.put("typeName", "");
        block.put("spec", spec);
        if (type.equals("e")) block.put("spec2", json.optString("spec2", "else"));
        block.put("color", color);
        String imports = json.optString("imports", "").trim();
        if (!imports.isEmpty()) block.put("imports", imports);
        block.put("code", code);
        block.put("palette", BlockLanguages.DIRECT_PALETTE_VALUE);
        block.put(BlockLanguages.KEY_LANGUAGE, language);
        LinkedHashMap<String, String> files = new LinkedHashMap<>();
        JSONArray array = json.optJSONArray("files");
        if (array != null) for (int i = 0; i < array.length(); i++) {
            JSONObject f = array.optJSONObject(i);
            if (f == null) continue;
            String fileName = BlockAttachments.safeName(f.optString("name", ""));
            if (!fileName.isEmpty() && BlockAttachments.fitsLanguage(fileName, language)) files.put(fileName, f.optString("content", ""));
        }
        Object deps = json.opt("dependencies");
        String dependencies;
        if (deps instanceof JSONArray list) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.length(); i++) sb.append(list.optString(i)).append('\n');
            dependencies = sb.toString().trim();
        } else {
            dependencies = deps == null || JSONObject.NULL.equals(deps) ? "" : deps.toString().trim();
        }
        BlockAttachments.put(block, files, dependencies);
        String summary = json.optString("summary", "").trim();
        if (!summary.isEmpty()) block.put("_summary", summary);
        return block;
    }

    // ------------------------------------------------------------------ step 3: preview + folder

    private void preview(String description, String language, HashMap<String, Object> block) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        Object summary = block.remove("_summary");
        if (summary != null) {
            TextView s = new TextView(activity);
            s.setText(summary.toString());
            s.setPadding(0, 0, 0, dp(8));
            box.addView(s);
        }
        try {
            String type = String.valueOf(block.get("type"));
            a.a.a.Rs view = new a.a.a.Rs(activity, -1, String.valueOf(block.get("spec")), type, String.valueOf(block.get("name")));
            String color = String.valueOf(block.get("color"));
            view.e = PropertiesUtil.isHexColor(color) ? PropertiesUtil.parseColor(color) : Color.parseColor("#8a55d7");
            HorizontalScrollView blockScroll = new HorizontalScrollView(activity);
            blockScroll.addView(view);
            blockScroll.setPadding(0, dp(4), 0, dp(12));
            box.addView(blockScroll);
        } catch (Throwable ignored) {
            // the preview is optional
        }
        addSection(box, activity.getString(R.string.ai_block_name_type, block.get("name"), typeName(String.valueOf(block.get("type")))), null);
        addSection(box, activity.getString(R.string.msg_block_embedded_code), String.valueOf(block.get("code")));
        Object imports = block.get("imports");
        if (imports != null) addSection(box, activity.getString(R.string.msg_block_import_e_g_android), imports.toString());
        LinkedHashMap<String, String> files = BlockAttachments.files(block);
        if (!files.isEmpty()) addSection(box, activity.getString(R.string.block_files_title), TextUtils.join("\n", files.keySet()));
        String deps = BlockAttachments.dependencies(block);
        if (!deps.isEmpty()) addSection(box, activity.getString(R.string.block_library_title), deps);
        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.addView(box);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_block_ready)
                .setView(scroll)
                .setCancelable(false)
                .setPositiveButton(R.string.ai_block_choose_folder, (d, w) -> chooseFolder(description, language, block))
                .setNeutralButton(R.string.ai_block_regenerate, (d, w) -> show(description, language))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private String typeName(String type) {
        return switch (type) {
            case "c" -> "c (1 area)";
            case "e" -> "e (2 areas)";
            case "s" -> "s (String)";
            case "d" -> "d (number)";
            case "b" -> "b (boolean)";
            case "f" -> "f (final)";
            default -> "regular";
        };
    }

    private void addSection(LinearLayout box, String title, @Nullable String content) {
        TextView t = new TextView(activity);
        t.setText(title);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(6), 0, dp(2));
        box.addView(t);
        if (content == null) return;
        TextView c = new TextView(activity);
        c.setText(content.length() > 4000 ? content.substring(0, 4000) + "…" : content);
        c.setTypeface(Typeface.MONOSPACE);
        c.setTextSize(12);
        c.setTextIsSelectable(true);
        HorizontalScrollView h = new HorizontalScrollView(activity);
        h.addView(c);
        box.addView(h);
    }

    private void chooseFolder(String description, String language, HashMap<String, Object> block) {
        if (folders == null) {
            save(block, BlockFoldersStore.ROOT);
            return;
        }
        MoveToBlockFolderSheet sheet = new MoveToBlockFolderSheet(activity, folders, activity.getString(R.string.ai_block_folder_title),
                String.valueOf(block.get("spec")), "*none*", null, null, target -> save(block, target));
        sheet.show();
    }

    private void save(HashMap<String, Object> block, String folderId) {
        try {
            String content = FileUtil.isExistFile(blocksPath) ? FileUtil.readFile(blocksPath) : "";
            ArrayList<HashMap<String, Object>> blocks = null;
            if (content != null && !content.trim().isEmpty()) {
                blocks = GsonUtils.getGson().fromJson(content, Helper.TYPE_MAP_LIST);
            }
            if (blocks == null) blocks = new ArrayList<>();
            Set<String> names = new HashSet<>();
            for (Map<String, Object> b : blocks) if (b.get("name") != null) names.add(b.get("name").toString());
            try {
                for (Map<String, Object> b : dev.aldi.sayuti.block.ExtraBlockFile.getExtraBlockData()) {
                    if (b.get("name") != null) names.add(b.get("name").toString());
                }
            } catch (Throwable ignored) {
            }
            String name = String.valueOf(block.get("name"));
            String unique = name;
            for (int i = 2; names.contains(unique); i++) unique = name + i;
            block.put("name", unique);
            String folder = folders != null && !BlockFoldersStore.isRoot(folderId) && folders.exists(folderId) ? folderId : BlockFoldersStore.ROOT;
            BlockLanguages.setFolder(block, folder);
            blocks.add(block);
            FileUtil.writeFile(blocksPath, GsonUtils.getGson().toJson(blocks));
            BlockLoader.refresh();
            String where = BlockFoldersStore.isRoot(folder) || folders == null ? activity.getString(R.string.block_folders_root)
                    : TextUtils.join(" / ", folders.getPathNames(folder));
            SketchwareUtil.toast(activity.getString(R.string.ai_block_saved, unique, where));
            onSaved.onSaved(folder);
        } catch (Exception e) {
            SketchwareUtil.toastError(String.format(Locale.ROOT, "%s", e.getMessage()));
        }
    }
}
