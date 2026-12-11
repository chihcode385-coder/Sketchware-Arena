package pro.sketchware.ai.agent;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;

import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.utility.SketchwareUtil;

/**
 * The engine of the AI features (AI Agent, AI Fix, new AI app / AI Builder): Sketchware's own agent loop, or opencode
 * in the Ubuntu of Terminal Android. One choice shared by all of them ({@code ai_agent} → {@code engine_opencode}).
 */
public final class AgentEngine {

    static final String PREFS = "ai_agent";
    static final String KEY_OPENCODE = "engine_opencode";

    private AgentEngine() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** opencode was chosen (it may not be installed). */
    public static boolean opencodeSelected(Context context) {
        return prefs(context).getBoolean(KEY_OPENCODE, false);
    }

    /** opencode was chosen and is installed: the AI features use it. */
    public static boolean useOpencode(Context context) {
        return opencodeSelected(context) && OpencodeAgent.isInstalled(context);
    }

    public static void setOpencode(Context context, boolean opencode) {
        prefs(context).edit().putBoolean(KEY_OPENCODE, opencode).apply();
    }

    /** The AI settings opencode gets (null = opencode's own login / model). */
    @Nullable
    static AiClient opencodeSettings(Context context) {
        AiClient settings = prefs(context).getBoolean("opencode_use_ai", true) ? AiAssistant.client(context) : null;
        return OpencodeAgent.providerId(settings) == null ? null : settings;
    }

    /** The -m model reference of opencode (the override of the AI Agent screen, or the AI settings' model). */
    @Nullable
    static String opencodeModel(Context context, @Nullable AiClient settings) {
        return OpencodeAgent.modelRef(settings, prefs(context).getString("opencode_model", ""));
    }

    /**
     * "Engine: Sketchware AI | opencode" with the install state of opencode. The choice is saved right away.
     */
    public static View chooser(Activity activity) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 4);
        box.setPadding(0, pad, 0, pad);

        TextView label = new TextView(activity);
        label.setText(R.string.ai_agent_engine);
        label.setTextAppearance(R.style.TextAppearance_Material3_LabelLarge);
        box.addView(label);

        MaterialButtonToggleGroup group = new MaterialButtonToggleGroup(activity);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        MaterialButton builtin = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        builtin.setId(View.generateViewId());
        builtin.setText(R.string.ai_agent_engine_builtin);
        MaterialButton opencode = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        opencode.setId(View.generateViewId());
        opencode.setText(R.string.ai_agent_engine_opencode);
        group.addView(builtin, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        group.addView(opencode, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        group.check(opencodeSelected(activity) ? opencode.getId() : builtin.getId());
        box.addView(group, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView state = new TextView(activity);
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        state.setAlpha(0.8f);
        box.addView(state);
        MaterialButton install = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        install.setText(R.string.ai_opencode_install);
        install.setIconResource(R.drawable.ic_mtrl_terminal);
        install.setOnClickListener(v -> install(activity));
        box.addView(install, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable refresh = () -> {
            boolean oc = group.getCheckedButtonId() == opencode.getId();
            boolean installed = oc && OpencodeAgent.isInstalled(activity);
            state.setVisibility(oc ? View.VISIBLE : View.GONE);
            state.setText(installed ? R.string.ai_engine_opencode_ready : R.string.ai_engine_opencode_missing);
            install.setVisibility(oc && !installed ? View.VISIBLE : View.GONE);
        };
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            setOpencode(activity, id == opencode.getId());
            refresh.run();
        });
        // back from the terminal after installing: show the new state
        box.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                refresh.run();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
            }
        });
        box.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
            if (hasFocus) refresh.run();
        });
        refresh.run();
        return box;
    }

    /** Installs opencode in the Ubuntu of Terminal Android (opens the terminal). */
    public static void install(Activity activity) {
        if (!AgentShell.isUbuntuInstalled(activity)) {
            SketchwareUtil.toast(activity.getString(R.string.ai_opencode_no_ubuntu));
            activity.startActivity(new Intent(activity, com.example.ubuntuterminal.MainActivity.class));
            return;
        }
        try {
            pro.sketchware.gradle.TerminalBuild.launch(activity, OpencodeAgent.installCommand(activity));
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    private static int dp(Context context, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.getResources().getDisplayMetrics());
    }
}
