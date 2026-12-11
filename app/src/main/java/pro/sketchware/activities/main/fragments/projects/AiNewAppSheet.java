package pro.sketchware.activities.main.fragments.projects;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDragHandleView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.function.BiConsumer;

import a.a.a.DateTimeUtils;
import a.a.a.DeviceUtils;
import a.a.a.lC;
import a.a.a.oB;
import a.a.a.wq;
import mod.hey.studios.project.ProjectSettings;
import mod.hey.studios.util.ProjectFile;
import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;

/**
 * Projects FAB → "AI": the user describes the app, Sketchware creates an empty project and opens it in Design, where
 * the {@link pro.sketchware.ai.agent.AiBuilder} writes the app and keeps adding features.
 */
public final class AiNewAppSheet {

    /** Feature rounds after the first version ({@code -1} = until stopped). */
    private static final int[] ROUNDS = {0, 3, 6, -1};

    public interface Callback {
        /** The project was created: open it and start the builder. */
        void onCreated(String scId, String idea, int featureRounds);
    }

    private AiNewAppSheet() {
    }

    public static void show(Activity activity, Callback callback) {
        AiAssistant.ensureConfigured(activity, () -> showSheet(activity, callback));
    }

    private static void showSheet(Activity activity, Callback callback) {
        BottomSheetDialog dialog = new BottomSheetDialog(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, 0, 0, dp(activity, 16));
        root.addView(new BottomSheetDragHandleView(activity));

        TextView title = new TextView(activity);
        title.setText(R.string.ai_new_app_title);
        title.setTextAppearance(R.style.TextAppearance_Material3_TitleLarge);
        title.setPadding(dp(activity, 16), 0, dp(activity, 16), 0);
        root.addView(title);
        TextView subtitle = new TextView(activity);
        subtitle.setText(R.string.ai_new_app_subtitle);
        subtitle.setTextAppearance(R.style.TextAppearance_Material3_BodyMedium);
        subtitle.setTextColor(ThemeUtils.getColor(activity, R.attr.colorOnSurfaceVariant));
        subtitle.setPadding(dp(activity, 16), dp(activity, 4), dp(activity, 16), dp(activity, 8));
        root.addView(subtitle);

        TextInputLayout ideaLayout = new TextInputLayout(activity, null, R.attr.textInputOutlinedStyle);
        ideaLayout.setHint(activity.getString(R.string.ai_new_app_idea_hint));
        TextInputEditText idea = new TextInputEditText(ideaLayout.getContext());
        idea.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        idea.setMinLines(4);
        idea.setMaxLines(10);
        idea.setGravity(Gravity.TOP | Gravity.START);
        ideaLayout.addView(idea);
        root.addView(ideaLayout, margins(activity));

        TextInputLayout nameLayout = new TextInputLayout(activity, null, R.attr.textInputOutlinedStyle);
        nameLayout.setHint(activity.getString(R.string.ai_new_app_name_hint));
        TextInputEditText name = new TextInputEditText(nameLayout.getContext());
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        name.setSingleLine(true);
        nameLayout.addView(name);
        root.addView(nameLayout, margins(activity));

        TextView roundsLabel = new TextView(activity);
        roundsLabel.setText(R.string.ai_new_app_rounds);
        roundsLabel.setTextAppearance(R.style.TextAppearance_Material3_LabelLarge);
        roundsLabel.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), 0);
        root.addView(roundsLabel);
        ChipGroup rounds = new ChipGroup(activity);
        rounds.setSingleSelection(true);
        rounds.setSelectionRequired(true);
        int[] labels = {R.string.ai_new_app_rounds_none, R.string.ai_new_app_rounds_3, R.string.ai_new_app_rounds_6,
                R.string.ai_new_app_rounds_forever};
        for (int i = 0; i < labels.length; i++) {
            Chip chip = new Chip(activity, null, R.attr.chipStyle);
            chip.setId(View.generateViewId());
            chip.setText(labels[i]);
            chip.setCheckable(true);
            chip.setTag(ROUNDS[i]);
            chip.setChecked(i == 1);
            rounds.addView(chip);
        }
        root.addView(rounds, margins(activity));

        // Sketchware AI or opencode writes the app (the same choice as the AI Agent / AI Fix)
        root.addView(pro.sketchware.ai.agent.AgentEngine.chooser(activity), margins(activity));

        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        root.addView(progress, margins(activity));

        MaterialButton create = new MaterialButton(activity);
        create.setText(R.string.ai_new_app_create);
        create.setIconResource(R.drawable.ic_mtrl_ai);
        root.addView(create, margins(activity));

        create.setOnClickListener(v -> {
            String text = idea.getText() == null ? "" : idea.getText().toString().trim();
            if (text.length() < 8) {
                ideaLayout.setError(activity.getString(R.string.ai_new_app_idea_short));
                return;
            }
            ideaLayout.setError(null);
            int featureRounds = 3;
            View checked = rounds.findViewById(rounds.getCheckedChipId());
            if (checked != null && checked.getTag() instanceof Integer n) featureRounds = n;
            String appName = name.getText() == null ? "" : name.getText().toString().trim();
            if (appName.isEmpty()) appName = guessAppName(text);
            create.setEnabled(false);
            progress.setVisibility(View.VISIBLE);
            int roundsChosen = featureRounds;
            String finalName = appName;
            createProject(activity, finalName, (scId, error) -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (scId == null) {
                    create.setEnabled(true);
                    progress.setVisibility(View.GONE);
                    SketchwareUtil.toastError(String.valueOf(error));
                    return;
                }
                dialog.dismiss();
                callback.onCreated(scId, text, roundsChosen);
            });
        });

        dialog.setContentView(root);
        dialog.setOnShowListener(d -> dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED));
        dialog.show();
        idea.requestFocus();
    }

    /** First words of the description as the app name ("A todo list app with…" → "Todo List"). */
    static String guessAppName(String idea) {
        String[] words = idea.replaceAll("[^\\p{L}\\p{N} ]", " ").trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String w : words) {
            String lw = w.toLowerCase(Locale.ROOT);
            if (n == 0 && (lw.equals("a") || lw.equals("an") || lw.equals("the") || lw.equals("make") || lw.equals("create")
                    || lw.equals("build") || lw.equals("app"))) continue;
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            if (++n >= 3) break;
        }
        return sb.length() == 0 ? "My App" : sb.toString();
    }

    /** Creates an empty Java project like "New project" does (background thread), reports on the main thread. */
    static void createProject(Context context, String appName, BiConsumer<String, String> done) {
        Handler main = new Handler(Looper.getMainLooper());
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                String sc = lC.b();
                String projectName = toProjectName(appName);
                if (projectName.isEmpty()) projectName = lC.c();
                String pkg = "com.my." + projectName.toLowerCase(Locale.ROOT);

                HashMap<String, Object> data = new HashMap<>();
                data.put("sc_id", sc);
                data.put("my_sc_pkg_name", pkg);
                data.put("my_ws_name", projectName);
                data.put("my_app_name", appName);
                data.put("my_sc_reg_dt", new DateTimeUtils().a("yyyyMMddHHmmss"));
                data.put(ProjectLanguage.KEY, ProjectLanguage.JAVA);
                data.put("custom_icon", false);
                data.put("isIconAdaptive", false);
                data.put("sc_ver_code", "1");
                data.put("sc_ver_name", "1.0");
                data.put("sketchware_ver", DeviceUtils.d(app));
                String[] keys = {ProjectFile.COLOR_ACCENT, ProjectFile.COLOR_PRIMARY, ProjectFile.COLOR_PRIMARY_DARK,
                        ProjectFile.COLOR_CONTROL_HIGHLIGHT, ProjectFile.COLOR_CONTROL_NORMAL};
                for (String key : keys) data.put(key, ProjectFile.getDefaultColor(key));
                lC.a(sc, data);
                wq.a(app, sc);
                new oB().b(wq.b(sc));
                ProjectSettings settings = new ProjectSettings(sc);
                settings.setValue(ProjectSettings.SETTING_NEW_XML_COMMAND, ProjectSettings.SETTING_GENERIC_VALUE_TRUE);
                settings.setValue(ProjectSettings.SETTING_ENABLE_VIEWBINDING, ProjectSettings.SETTING_GENERIC_VALUE_FALSE);
                settings.setValue(ProjectLanguage.KEY, ProjectLanguage.JAVA);
                oB dirs = new oB();
                dirs.f(wq.e() + File.separator + sc);
                dirs.f(wq.g() + File.separator + sc);
                dirs.f(wq.t() + File.separator + sc);
                dirs.f(wq.d() + File.separator + sc);
                String strings = wq.b(sc) + "/files/resource/values/strings.xml";
                if (FileUtil.isExistFile(strings)) {
                    String xml = FileUtil.readFile(strings).replaceAll("(<string\\s+name=\"app_name\">)(.*?)(</string>)",
                            "$1" + appName.replace("$", "\\$").replace("&", "&amp;").replace("<", "&lt;") + "$3");
                    FileUtil.writeFile(strings, xml);
                }
                main.post(() -> done.accept(sc, null));
            } catch (Exception e) {
                main.post(() -> done.accept(null, e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }, "ai-new-project").start();
    }

    /** "Todo List!" → "TodoList" (Sketchware project names: letters and digits, starting with a letter). */
    static String toProjectName(String appName) {
        StringBuilder sb = new StringBuilder();
        boolean upper = true;
        for (char c : appName.toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                if (sb.length() == 0 && c >= '0' && c <= '9') sb.append("App");
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            } else {
                upper = true;
            }
        }
        return sb.length() > 30 ? sb.substring(0, 30) : sb.toString();
    }

    @NonNull
    private static LinearLayout.LayoutParams margins(Context context) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(context, 16), dp(context, 8), dp(context, 16), 0);
        return lp;
    }

    private static int dp(Context context, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.getResources().getDisplayMetrics());
    }
}
