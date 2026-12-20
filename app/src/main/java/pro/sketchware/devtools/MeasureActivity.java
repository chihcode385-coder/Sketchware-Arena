package pro.sketchware.devtools;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.inspector.LayoutInspector;
import pro.sketchware.inspector.LayoutInspectorActivity;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * Sketchware Arena — Dev Tools → Measure &amp; colors, on a screen of any app (read by the assistant, like the whole-phone
 * Layout Inspector): a ruler between views in dp and a color picker with a magnifier.
 */
public class MeasureActivity extends AppCompatActivity implements MeasureView.Listener {

    private static final String EXTRA_TOOL = "tool";
    @Nullable
    private static LayoutInspector.Snapshot pending;
    /** Picked colors of this session (newest first), kept while Sketchware runs. */
    private static final List<Integer> history = new ArrayList<>();

    @Nullable
    private LayoutInspector.Snapshot snapshot;
    private MeasureView view;
    private MaterialButtonToggleGroup tools;
    private MaterialButton measureTool, colorTool;
    private LinearLayout measurePanel, colorPanel;
    private TextView measureText;
    private View swatch;
    private TextView colorTitle, colorDetails;
    private LinearLayout historyRow;
    private int color;
    private boolean hasColor;
    private int previousColor;
    private boolean hasPrevious;

    public static Intent intent(Context context, LayoutInspector.Snapshot snapshot, boolean colors) {
        pending = snapshot;
        Intent intent = new Intent(context, MeasureActivity.class);
        intent.putExtra(EXTRA_TOOL, colors ? "color" : "measure");
        intent.setData(Uri.parse("sketchware-measure://phone"));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        return intent;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF101010);
        view = new MeasureView(this);
        view.setListener(this);
        root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // top bar
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(0xCC000000);
        top.setPadding(dp(4), dp(4), dp(8), dp(4));
        ImageButton back = new ImageButton(this);
        back.setImageResource(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        back.setColorFilter(Color.WHITE);
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        tools = new MaterialButtonToggleGroup(this);
        tools.setSingleSelection(true);
        tools.setSelectionRequired(true);
        measureTool = toolButton(R.string.devtools_measure_tool);
        colorTool = toolButton(R.string.devtools_color_tool);
        tools.addView(measureTool);
        tools.addView(colorTool);
        top.addView(tools, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton fit = smallButton(getString(R.string.devtools_fit));
        fit.setOnClickListener(v -> view.resetZoom());
        top.addView(fit);
        MaterialButton inspector = smallButton(getString(R.string.devtools_open_inspector));
        inspector.setOnClickListener(v -> {
            if (snapshot != null) startActivity(LayoutInspectorActivity.systemIntent(this, snapshot));
        });
        top.addView(inspector);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        root.addView(top, topLp);
        UI.addSystemWindowInsetToPadding(top, true, true, true, false);

        // bottom panel
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setColor(0xE6181A1C);
        panelBg.setCornerRadii(new float[]{dp(20), dp(20), dp(20), dp(20), 0, 0, 0, 0});
        bottom.setBackground(panelBg);
        bottom.setPadding(dp(16), dp(12), dp(16), dp(10));
        root.addView(bottom, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        UI.addSystemWindowInsetToPadding(bottom, true, false, true, true);

        measurePanel = new LinearLayout(this);
        measurePanel.setOrientation(LinearLayout.VERTICAL);
        measureText = whiteText(13, false);
        measurePanel.addView(measureText);
        LinearLayout measureButtons = new LinearLayout(this);
        measureButtons.setGravity(Gravity.END);
        MaterialButton parent = smallButton(getString(R.string.devtools_parent));
        parent.setOnClickListener(v -> view.selectParentOfLast());
        MaterialButton clear = smallButton(getString(R.string.devtools_clear));
        clear.setOnClickListener(v -> view.clearMeasure());
        MaterialButton copy = smallButton(getString(R.string.devtools_copy));
        copy.setOnClickListener(v -> copy("measure", measureText.getText().toString()));
        measureButtons.addView(parent);
        measureButtons.addView(clear);
        measureButtons.addView(copy);
        measurePanel.addView(measureButtons);
        bottom.addView(measurePanel);

        colorPanel = new LinearLayout(this);
        colorPanel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout colorRow = new LinearLayout(this);
        colorRow.setGravity(Gravity.CENTER_VERTICAL);
        swatch = new View(this);
        colorRow.addView(swatch, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout colorTexts = new LinearLayout(this);
        colorTexts.setOrientation(LinearLayout.VERTICAL);
        colorTexts.setPadding(dp(12), 0, 0, 0);
        colorTitle = whiteText(18, true);
        colorDetails = whiteText(12, false);
        colorDetails.setTextIsSelectable(true);
        colorTexts.addView(colorTitle);
        colorTexts.addView(colorDetails);
        colorRow.addView(colorTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        colorPanel.addView(colorRow);
        LinearLayout colorButtons = new LinearLayout(this);
        colorButtons.setGravity(Gravity.END);
        MaterialButton copyHex = smallButton("#RRGGBB");
        copyHex.setOnClickListener(v -> {
            if (hasColor) copy("color", ColorInfo.hex(color));
        });
        MaterialButton copyArgb = smallButton("#AARRGGBB");
        copyArgb.setOnClickListener(v -> {
            if (hasColor) copy("color", ColorInfo.argb(color));
        });
        MaterialButton copyCode = smallButton("0xFF…");
        copyCode.setOnClickListener(v -> {
            if (hasColor) copy("color", ColorInfo.code(color));
        });
        colorButtons.addView(copyHex);
        colorButtons.addView(copyArgb);
        colorButtons.addView(copyCode);
        colorPanel.addView(colorButtons);
        HorizontalScrollView historyScroll = new HorizontalScrollView(this);
        historyScroll.setHorizontalScrollBarEnabled(false);
        historyRow = new LinearLayout(this);
        historyScroll.addView(historyRow);
        colorPanel.addView(historyScroll);
        bottom.addView(colorPanel);

        tools.addOnButtonCheckedListener((g, id, checked) -> {
            if (checked) applyTool(id == colorTool.getId());
        });
        setContentView(root);

        boolean colors = "color".equals(getIntent().getStringExtra(EXTRA_TOOL));
        tools.check(colors ? colorTool.getId() : measureTool.getId());
        applyTool(colors);
        load();
        renderHistory();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (pending != null) {
            boolean colors = "color".equals(intent.getStringExtra(EXTRA_TOOL));
            tools.check(colors ? colorTool.getId() : measureTool.getId());
            load();
        }
    }

    private void load() {
        LayoutInspector.Snapshot s = pending;
        pending = null;
        if (s == null) {
            if (snapshot == null) measureText.setText(R.string.devtools_inspector_empty);
            return;
        }
        snapshot = s;
        view.setSnapshot(s);
        if (s.picture == null) {
            colorTitle.setText(R.string.devtools_no_screenshot);
            colorDetails.setText("");
        }
    }

    private void applyTool(boolean colors) {
        view.setTool(colors ? MeasureView.Tool.COLOR : MeasureView.Tool.MEASURE);
        measurePanel.setVisibility(colors ? View.GONE : View.VISIBLE);
        colorPanel.setVisibility(colors ? View.VISIBLE : View.GONE);
        if (colors && !hasColor) {
            swatch.setBackground(swatchDrawable(0x00000000));
            colorTitle.setText(snapshot != null && snapshot.picture == null ? getString(R.string.devtools_no_screenshot)
                    : getString(R.string.devtools_color_hint));
            colorDetails.setText("");
        }
        if (!colors && measureText.getText().length() == 0) measureText.setText(R.string.devtools_measure_hint);
    }

    private MaterialButton toolButton(int text) {
        MaterialButton b = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setId(View.generateViewId());
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setStrokeColor(ColorStateList.valueOf(0x66FFFFFF));
        return b;
    }

    private MaterialButton smallButton(String text) {
        MaterialButton b = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(0xFF8AB4F8);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setMinWidth(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setStrokeWidth(0);
        b.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        return b;
    }

    private TextView whiteText(float sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable swatchDrawable(int c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(c);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), 0x66FFFFFF);
        return g;
    }

    private void copy(String label, String text) {
        if (text == null || text.isEmpty()) return;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
        SketchwareUtil.toast(getString(R.string.devtools_copied, text.length() > 40 ? text.substring(0, 40) + "…" : text));
    }

    // ------------------------------------------------------------------ MeasureView.Listener

    @Override
    public void onMeasure(String text) {
        measureText.setText(text.isEmpty() ? getString(R.string.devtools_measure_hint) : text);
    }

    @Override
    public void onColor(int picked, int x, int y, boolean last) {
        if (snapshot == null || snapshot.picture == null) return;
        showColor(picked, x, y);
        if (last) {
            if (hasColor && hasPrevious && previousColor == picked) return;
            history.remove(Integer.valueOf(picked));
            history.add(0, picked);
            while (history.size() > 16) history.remove(history.size() - 1);
            renderHistory();
        }
    }

    private void showColor(int picked, int x, int y) {
        if (!hasColor || color != picked) {
            if (hasColor) {
                previousColor = color;
                hasPrevious = true;
            }
        }
        color = picked;
        hasColor = true;
        swatch.setBackground(swatchDrawable(picked | 0xFF000000));
        colorTitle.setText(ColorInfo.hex(picked));
        float density = snapshot != null && snapshot.density > 0 ? snapshot.density : 1f;
        String where = x >= 0 ? "  @ " + Math.round(x / density) + ", " + Math.round(y / density) + "dp" : "";
        StringBuilder details = new StringBuilder();
        details.append(ColorInfo.rgb(picked)).append("  ").append(ColorInfo.hsl(picked)).append(where);
        int other = history.isEmpty() ? 0 : history.get(0);
        if (!history.isEmpty() && other != picked) {
            details.append('\n').append(getString(R.string.devtools_contrast, ColorInfo.hex(other), ColorInfo.contrastText(picked, other)));
        }
        colorDetails.setText(details);
    }

    private void renderHistory() {
        historyRow.removeAllViews();
        for (int c : history) {
            View chip = new View(this);
            chip.setBackground(swatchDrawable(c | 0xFF000000));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(30), dp(30));
            lp.setMargins(0, dp(6), dp(8), 0);
            chip.setOnClickListener(v -> {
                showColor(c, -1, -1);
                copy("color", ColorInfo.hex(c));
            });
            historyRow.addView(chip, lp);
        }
    }
}
