package pro.sketchware.devtools;

import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.deviceagent.PhoneAgentDevice;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * Sketchware Arena — Dev Tools → Test conditions: flip phone-wide settings to see an app as other people do. Runs
 * through Shizuku or Wireless debugging ({@link PhoneAgentDevice#openShell}); "Reset" restores the phone's values.
 */
public class TestConditionsActivity extends AppCompatActivity {

    private static final float[] FONT_SCALES = {0.85f, 1f, 1.15f, 1.3f, 1.5f, 2f};
    private static final float[] DENSITY_FACTORS = {0.85f, 1f, 1.15f, 1.3f};
    private static final float[] ANIM_SCALES = {0f, 0.5f, 1f, 5f};

    private final Handler main = new Handler(Looper.getMainLooper());
    @Nullable
    private volatile PhoneAgentDevice.Shell shell;
    @Nullable
    private TestConditions.State state;
    private boolean binding;
    private boolean busy;

    private LinearProgressIndicator progress;
    private TextView status;
    private MaterialButton statusAction;
    private LinearLayout controls;
    private MaterialButton reset;
    private MaterialSwitch night, rtl, bounds, touches, pointer, overdraw, profile;
    private ChipGroup fontGroup, densityGroup, animGroup;
    private final List<Chip> fontChips = new ArrayList<>(), densityChips = new ArrayList<>(), animChips = new ArrayList<>();

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.devtools_conditions_title);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress);

        NestedScrollView scroll = new NestedScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(4), dp(16), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        UI.addSystemWindowInsetToPadding(scroll, true, false, true, true);

        // how it runs
        MaterialCardView statusCard = card();
        LinearLayout statusBox = new LinearLayout(this);
        statusBox.setGravity(Gravity.CENTER_VERTICAL);
        statusBox.setPadding(dp(16), dp(12), dp(12), dp(12));
        status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        statusBox.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        statusAction = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        statusAction.setVisibility(View.GONE);
        statusBox.addView(statusAction);
        statusCard.addView(statusBox);
        content.addView(statusCard);

        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        content.addView(controls);

        // appearance
        LinearLayout look = section(controls, R.string.devtools_cond_section_look);
        night = toggle(look, R.string.devtools_cond_night, R.string.devtools_cond_night_hint, TestConditions.NIGHT);
        fontGroup = chips(look, R.string.devtools_cond_font, fontChips, labels(FONT_SCALES, true), i ->
                change(TestConditions.FONT, TestConditions.scale(FONT_SCALES[i])));
        densityGroup = chips(look, R.string.devtools_cond_density, densityChips, new String[]{getString(R.string.devtools_cond_small),
                getString(R.string.devtools_cond_default), getString(R.string.devtools_cond_large), getString(R.string.devtools_cond_larger)}, i -> {
            TestConditions.State s = state;
            if (s == null) return;
            change(TestConditions.DENSITY, i == 1 ? "reset" : String.valueOf(Math.round(s.physicalDensity * DENSITY_FACTORS[i])));
        });
        rtl = toggle(look, R.string.devtools_cond_rtl, R.string.devtools_cond_rtl_hint, TestConditions.RTL);

        // layout & touches
        LinearLayout debug = section(controls, R.string.devtools_cond_section_layout);
        bounds = toggle(debug, R.string.devtools_cond_bounds, R.string.devtools_cond_bounds_hint, TestConditions.BOUNDS);
        touches = toggle(debug, R.string.devtools_cond_touches, 0, TestConditions.TOUCHES);
        pointer = toggle(debug, R.string.devtools_cond_pointer, R.string.devtools_cond_pointer_hint, TestConditions.POINTER);

        // speed & rendering
        LinearLayout speed = section(controls, R.string.devtools_cond_section_speed);
        animGroup = chips(speed, R.string.devtools_cond_anim, animChips, new String[]{getString(R.string.devtools_cond_anim_off),
                "0.5×", "1×", getString(R.string.devtools_cond_anim_slow)}, i ->
                change(TestConditions.ANIM, TestConditions.scale(ANIM_SCALES[i])));
        overdraw = toggle(speed, R.string.devtools_cond_overdraw, R.string.devtools_cond_overdraw_hint, TestConditions.OVERDRAW);
        profile = toggle(speed, R.string.devtools_cond_profile, R.string.devtools_cond_profile_hint, TestConditions.PROFILE);

        reset = new MaterialButton(this);
        reset.setText(R.string.devtools_conditions_reset_all);
        reset.setIconResource(R.drawable.ic_mtrl_undo);
        reset.setOnClickListener(v -> resetAll());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(16);
        controls.addView(reset, rlp);
        TextView note = new TextView(this);
        note.setText(R.string.devtools_conditions_note);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        note.setAlpha(0.75f);
        note.setPadding(0, dp(8), 0, 0);
        controls.addView(note);

        setContentView(root);
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // the "Reset" notification while settings are changed
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 8);
        }
        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(permissionListener);
        } catch (Throwable ignored) {
        }
    }

    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener permissionListener =
            (requestCode, grantResult) -> main.post(this::connect);

    @Override
    protected void onResume() {
        super.onResume();
        connect();
    }

    @Override
    protected void onDestroy() {
        try {
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(permissionListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ views

    private MaterialCardView card() {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(18));
        card.setCardElevation(0);
        card.setStrokeWidth(dp(1));
        card.setStrokeColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant, 0x22000000));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout section(LinearLayout parent, @StringRes int title) {
        MaterialCardView card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
        box.addView(t);
        card.addView(box);
        parent.addView(card);
        return box;
    }

    private MaterialSwitch toggle(LinearLayout parent, @StringRes int title, @StringRes int hint, String key) {
        MaterialSwitch sw = new MaterialSwitch(this);
        sw.setText(title);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        parent.addView(sw, lp);
        if (hint != 0) {
            TextView h = new TextView(this);
            h.setText(hint);
            h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            h.setAlpha(0.7f);
            parent.addView(h);
        }
        sw.setOnCheckedChangeListener((b, checked) -> {
            if (!binding) change(key, TestConditions.bool(checked));
        });
        return sw;
    }

    private interface Picked {
        void on(int index);
    }

    private ChipGroup chips(LinearLayout parent, @StringRes int title, List<Chip> out, String[] labels, Picked picked) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t.setPadding(0, dp(10), 0, 0);
        parent.addView(t);
        ChipGroup group = new ChipGroup(this);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        for (int i = 0; i < labels.length; i++) {
            Chip chip = new Chip(this);
            chip.setId(View.generateViewId());
            chip.setText(labels[i]);
            chip.setCheckable(true);
            chip.setCheckedIconVisible(false);
            int index = i;
            chip.setOnClickListener(v -> {
                if (!binding) picked.on(index);
            });
            group.addView(chip);
            out.add(chip);
        }
        parent.addView(group);
        return group;
    }

    private static String[] labels(float[] values, boolean percent) {
        String[] out = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = percent ? Math.round(values[i] * 100) + "%" : String.valueOf(values[i]);
        }
        return out;
    }

    private static int nearest(float[] values, float value) {
        int best = 0;
        for (int i = 1; i < values.length; i++) if (Math.abs(values[i] - value) < Math.abs(values[best] - value)) best = i;
        return best;
    }

    // ------------------------------------------------------------------ state

    private void setBusy(boolean b) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.INVISIBLE);
        setEnabled(controls, !b && shell != null);
    }

    private static void setEnabled(View v, boolean enabled) {
        v.setEnabled(enabled);
        if (v instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) setEnabled(g.getChildAt(i), enabled);
    }

    /** Finds a shell (Shizuku / Wireless debugging) and reads the current settings. */
    private void connect() {
        if (busy) return;
        setBusy(true);
        status.setText(R.string.devtools_conditions_connecting);
        statusAction.setVisibility(View.GONE);
        new Thread(() -> {
            PhoneAgentDevice.Shell found = null;
            TestConditions.State read = null;
            String error = null;
            try {
                found = PhoneAgentDevice.openShell(getApplicationContext());
                if (found != null) read = TestConditions.read(found);
            } catch (Throwable e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                found = null;
            }
            PhoneAgentDevice.Shell s = found;
            TestConditions.State st = read;
            String err = error;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                shell = s;
                state = st;
                setBusy(false);
                showStatus(err);
                if (st != null) bind(st);
            });
        }, "test-conditions-read").start();
    }

    private void showStatus(@Nullable String error) {
        PhoneAgentDevice.Shell s = shell;
        if (s != null) {
            status.setText(getString(R.string.devtools_conditions_via, s.name()));
            statusAction.setVisibility(View.GONE);
            return;
        }
        if (PhoneAgentDevice.shizukuNeedsPermission()) {
            status.setText(R.string.devtools_conditions_shizuku_permission);
            statusAction.setText(R.string.devtools_allow);
            statusAction.setOnClickListener(v -> {
                try {
                    rikka.shizuku.Shizuku.requestPermission(7);
                } catch (Throwable e) {
                    SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                }
            });
            statusAction.setVisibility(View.VISIBLE);
            return;
        }
        status.setText(error != null ? getString(R.string.devtools_conditions_error, error) : getString(R.string.devtools_conditions_no_shell));
        Intent shizuku = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
        if (shizuku != null) {
            statusAction.setText(R.string.devtools_open_shizuku);
            statusAction.setOnClickListener(v -> startActivity(shizuku));
            statusAction.setVisibility(View.VISIBLE);
        } else {
            statusAction.setVisibility(View.GONE);
        }
    }

    private void bind(TestConditions.State s) {
        binding = true;
        night.setChecked(s.night);
        rtl.setChecked(s.rtl);
        bounds.setChecked(s.bounds);
        touches.setChecked(s.touches);
        pointer.setChecked(s.pointer);
        overdraw.setChecked(s.overdraw);
        profile.setChecked(s.profile);
        fontGroup.check(fontChips.get(nearest(FONT_SCALES, s.fontScale)).getId());
        float factor = s.overrideDensity > 0 && s.physicalDensity > 0 ? s.overrideDensity / (float) s.physicalDensity : 1f;
        densityGroup.check(densityChips.get(nearest(DENSITY_FACTORS, factor)).getId());
        animGroup.check(animChips.get(nearest(ANIM_SCALES, s.animScale)).getId());
        binding = false;
        int changed = TestConditions.changedCount(this);
        reset.setText(changed > 0 ? getString(R.string.devtools_conditions_reset_n, changed) : getString(R.string.devtools_conditions_reset_all));
    }

    private void change(String key, String value) {
        PhoneAgentDevice.Shell s = shell;
        TestConditions.State current = state;
        if (s == null || current == null || busy) return;
        setBusy(true);
        new Thread(() -> {
            String error = null;
            TestConditions.State read = current;
            try {
                TestConditions.apply(getApplicationContext(), s, current, key, value);
                read = TestConditions.read(s);
            } catch (Throwable e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String err = error;
            TestConditions.State st = read;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                state = st;
                setBusy(false);
                bind(st);
                if (err != null) SketchwareUtil.toastError(getString(R.string.devtools_conditions_error, err));
                else if (key.equals(TestConditions.RTL)) SketchwareUtil.toast(getString(R.string.devtools_cond_rtl_hint));
            });
        }, "test-conditions-apply").start();
    }

    private void resetAll() {
        PhoneAgentDevice.Shell s = shell;
        if (s == null || busy) return;
        setBusy(true);
        new Thread(() -> {
            String error = null;
            TestConditions.State read = state;
            try {
                TestConditions.resetAll(getApplicationContext(), s);
                read = TestConditions.read(s);
            } catch (Throwable e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String err = error;
            TestConditions.State st = read;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                state = st;
                setBusy(false);
                if (st != null) bind(st);
                SketchwareUtil.toast(err == null ? getString(R.string.devtools_conditions_reset_done)
                        : getString(R.string.devtools_conditions_error, err));
            });
        }, "test-conditions-reset").start();
    }
}
