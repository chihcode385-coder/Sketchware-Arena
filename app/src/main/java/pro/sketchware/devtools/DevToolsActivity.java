package pro.sketchware.devtools;

import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;

import pro.sketchware.R;
import pro.sketchware.deviceagent.PhoneAgentDevice;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * Sketchware Arena — Dev Tools (Design drawer and Project Manager drawer): tools for any app on the phone.
 * 1. Layout Inspector of the whole phone: Sketchware as the assistant app reads the screen of any app (long-press
 * Home / assistant gesture, or the floating bubble) and opens it in the Layout Inspector.
 */
public class DevToolsActivity extends AppCompatActivity {

    private static final String PREFS = "devtools";
    private static final String KEY_TOOL = "bubble_tool";
    public static final String TOOL_INSPECTOR = "inspector";
    public static final String TOOL_MEASURE = "measure";
    public static final String TOOL_COLOR = "color";

    /** What the bubble / long-press Home opens. */
    public static String bubbleTool(android.content.Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_TOOL, TOOL_INSPECTOR);
    }

    private TextView assistantState;
    private MaterialButton assistantButton;
    private TextView overlayState;
    private MaterialButton overlayButton;
    private MaterialSwitch bubbleSwitch;
    private boolean updating;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.devtools_title);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);

        NestedScrollView scroll = new NestedScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        UI.addSystemWindowInsetToPadding(scroll, true, false, true, true);

        content.addView(inspectorCard());
        content.addView(measureCard());
        content.addView(conditionsCard());
        content.addView(adbCard());
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private MaterialCardView card() {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(20));
        card.setCardElevation(0);
        card.setStrokeWidth(dp(1));
        card.setStrokeColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant, 0x22000000));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout header(@DrawableRes int icon, String title, String subtitle) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setColorFilter(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
        row.addView(image, new LinearLayout.LayoutParams(dp(28), dp(28)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(t);
        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        s.setAlpha(0.75f);
        texts.addView(s);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    private View inspectorCard() {
        MaterialCardView card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(12));
        card.addView(box);
        box.addView(header(R.drawable.ic_mtrl_search, getString(R.string.devtools_inspector_title),
                getString(R.string.devtools_inspector_subtitle)));

        // step 0 (Sketchware Arena): the accessibility service: views with their resource ids, no assistant needed
        a11yState = stepText();
        a11yButton = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        a11yButton.setText(R.string.devtools_allow);
        a11yButton.setOnClickListener(v -> {
            InspectorAccessibilityService.openSettings(this);
            SketchwareUtil.toast(getString(R.string.devtools_a11y_pick));
        });
        box.addView(step(a11yState, a11yButton));
        TextView a11yHint = new TextView(this);
        a11yHint.setText(R.string.devtools_a11y_hint);
        a11yHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        a11yHint.setAlpha(0.7f);
        a11yHint.setPadding(0, 0, 0, dp(6));
        a11yHint.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        });
        box.addView(a11yHint);

        // step 1: the assistant app
        assistantState = stepText();
        assistantButton = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        assistantButton.setText(R.string.devtools_open_assistant_settings);
        assistantButton.setOnClickListener(v -> openAssistantSettings());
        box.addView(step(assistantState, assistantButton));

        // step 2: display over other apps
        overlayState = stepText();
        overlayButton = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        overlayButton.setText(R.string.devtools_allow);
        overlayButton.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                SketchwareUtil.toastError(String.valueOf(e.getMessage()));
            }
        });
        box.addView(step(overlayState, overlayButton));

        // the bubble
        bubbleSwitch = new MaterialSwitch(this);
        bubbleSwitch.setText(R.string.devtools_bubble_switch);
        bubbleSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (updating) return;
            if (checked) {
                if (!Settings.canDrawOverlays(this)) {
                    SketchwareUtil.toast(getString(R.string.devtools_need_overlay));
                    updating = true;
                    bubbleSwitch.setChecked(false);
                    updating = false;
                    return;
                }
                InspectorBubbleService.start(this);
            } else {
                InspectorBubbleService.stop(this);
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(8);
        box.addView(bubbleSwitch, slp);

        TextView how = new TextView(this);
        how.setText(R.string.devtools_inspector_how);
        how.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        how.setAlpha(0.8f);
        how.setPadding(0, dp(8), 0, 0);
        box.addView(how);
        return card;
    }

    /** 2. Measure & colors: ruler in dp between views, color picker with a magnifier. */
    private View measureCard() {
        MaterialCardView card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(12));
        card.addView(box);
        box.addView(header(R.drawable.ic_mtrl_pick_color, getString(R.string.devtools_measure_title),
                getString(R.string.devtools_measure_subtitle)));
        TextView opens = new TextView(this);
        opens.setText(R.string.devtools_bubble_opens);
        opens.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        opens.setPadding(0, dp(12), 0, dp(4));
        box.addView(opens);
        com.google.android.material.button.MaterialButtonToggleGroup group = new com.google.android.material.button.MaterialButtonToggleGroup(this);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        String[][] options = {{TOOL_INSPECTOR, getString(R.string.devtools_tool_inspector)},
                {TOOL_MEASURE, getString(R.string.devtools_measure_tool)}, {TOOL_COLOR, getString(R.string.devtools_color_tool)}};
        String current = bubbleTool(this);
        for (String[] o : options) {
            MaterialButton b = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            b.setId(View.generateViewId());
            b.setText(o[1]);
            b.setTag(o[0]);
            b.setAllCaps(false);
            group.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (o[0].equals(current)) group.check(b.getId());
        }
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            Object tag = g.findViewById(id).getTag();
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TOOL, String.valueOf(tag)).apply();
        });
        box.addView(group, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView how = new TextView(this);
        how.setText(R.string.devtools_measure_how);
        how.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        how.setAlpha(0.8f);
        how.setPadding(0, dp(8), 0, 0);
        box.addView(how);
        return card;
    }

    /** 3. Test conditions: dark mode, font / display size, RTL, layout bounds, taps, animations, GPU. */
    private View conditionsCard() {
        MaterialCardView card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(12));
        card.addView(box);
        box.addView(header(R.drawable.ic_mtrl_build, getString(R.string.devtools_conditions_title),
                getString(R.string.devtools_conditions_subtitle)));
        conditionsState = new TextView(this);
        conditionsState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        conditionsState.setPadding(0, dp(10), 0, 0);
        box.addView(conditionsState);
        MaterialButton open = new MaterialButton(this);
        open.setText(R.string.devtools_conditions_open);
        open.setOnClickListener(v -> startActivity(new Intent(this, TestConditionsActivity.class)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.gravity = Gravity.END;
        box.addView(open, lp);
        card.setOnClickListener(v -> open.performClick());
        return card;
    }

    private TextView conditionsState;
    private TextView adbState;

    /** 4. ADB Tool: saved adb commands over the real ADB protocol. */
    private View adbCard() {
        MaterialCardView card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(12));
        card.addView(box);
        box.addView(header(R.drawable.ic_mtrl_terminal, getString(R.string.adbtool_title),
                getString(R.string.adbtool_card_subtitle)));
        adbState = new TextView(this);
        adbState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        adbState.setPadding(0, dp(10), 0, 0);
        box.addView(adbState);
        MaterialButton open = new MaterialButton(this);
        open.setText(R.string.adbtool_open);
        open.setOnClickListener(v -> startActivity(new Intent(this, AdbToolActivity.class)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.gravity = Gravity.END;
        box.addView(open, lp);
        card.setOnClickListener(v -> open.performClick());
        return card;
    }

    private TextView stepText() {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return t;
    }

    private View step(TextView text, MaterialButton button) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginStart(dp(8));
        row.addView(button, blp);
        return row;
    }

    private View comingSoonCard(@DrawableRes int icon, String title) {
        MaterialCardView card = card();
        card.setAlpha(0.55f);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.addView(box);
        box.addView(header(icon, title, getString(R.string.devtools_coming_soon)));
        return card;
    }

    private TextView a11yState;
    private MaterialButton a11yButton;

    private void refresh() {
        boolean a11y = InspectorAccessibilityService.isEnabled(this);
        a11yState.setText(getString(a11y ? R.string.devtools_a11y_on : R.string.devtools_a11y_off));
        a11yButton.setText(a11y ? R.string.devtools_change : R.string.devtools_allow);
        boolean assistant = AssistInspectorService.isActive(this);
        assistantState.setText(getString(assistant ? R.string.devtools_assistant_on : R.string.devtools_assistant_off));
        assistantButton.setText(assistant ? R.string.devtools_change : R.string.devtools_open_assistant_settings);
        boolean overlay = Settings.canDrawOverlays(this);
        overlayState.setText(getString(overlay ? R.string.devtools_overlay_on : R.string.devtools_overlay_off));
        overlayButton.setVisibility(overlay ? View.GONE : View.VISIBLE);
        int changed = TestConditions.changedCount(this);
        String via = PhoneAgentDevice.availability(this);
        conditionsState.setText(changed > 0 ? getString(R.string.devtools_conditions_active, changed)
                : via.isEmpty() ? getString(R.string.devtools_conditions_needs) : getString(R.string.devtools_conditions_ready, via));
        pro.sketchware.core.debug.RemoteDebugManager adb = pro.sketchware.core.debug.RemoteDebugManager.get(this);
        adbState.setText(getString(R.string.adbtool_card_state, AdbToolActivity.savedCount(this),
                adb.getActiveTarget() != null ? getString(R.string.adbtool_connected, adb.getConnectedName())
                        : getString(R.string.adbtool_not_connected_title)));
        updating = true;
        bubbleSwitch.setChecked(InspectorBubbleService.isRunning());
        bubbleSwitch.setEnabled(overlay);
        updating = false;
    }

    /** Settings → Default apps → Digital assistant app (the screen differs between versions / brands). */
    private void openAssistantSettings() {
        String[] actions = {Settings.ACTION_VOICE_INPUT_SETTINGS, "android.settings.MANAGE_DEFAULT_APPS_SETTINGS",
                "android.settings.MANAGE_ASSIST"};
        for (String action : actions) {
            try {
                startActivity(new Intent(action));
                SketchwareUtil.toast(getString(R.string.devtools_pick_sketchware));
                return;
            } catch (Exception ignored) {
            }
        }
        startActivity(new Intent(Settings.ACTION_SETTINGS));
    }
}
