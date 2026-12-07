package pro.sketchware.activities.preview;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;
import com.besome.sketch.editor.view.ItemView;
import com.besome.sketch.editor.view.ViewPane;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.chip.Chip;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;

import a.a.a.MapUtils;
import a.a.a.eC;
import a.a.a.jC;
import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivityDevicePreviewBinding;

/**
 * Designer → Device preview: the current screen rendered like on real devices, side by side if wanted:
 * several screen sizes (phone, large phone, foldable, tablet; portrait / landscape), right-to-left
 * (Arabic) layout direction, dark mode (night colors from values-night, dark theme) and large fonts.
 */
public class DevicePreviewActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_XML_NAME = "xml_name";
    public static final String EXTRA_TITLE = "title";

    /** name, width dp, height dp (portrait) */
    private static final Object[][] DEVICES = {
            {"Small phone", 360, 640},
            {"Phone", 411, 891},
            {"Large phone", 480, 1040},
            {"Foldable", 673, 841},
            {"Tablet", 800, 1280},
    };

    private ActivityDevicePreviewBinding binding;
    private String scId;
    private String xmlName;
    private ProjectFileBean projectFile;
    private int device = 1;
    private boolean all;
    private boolean rtl;
    private boolean dark;
    private boolean landscape;
    private boolean largeFont;

    public static void open(Activity activity, String scId, String xmlName, @Nullable String title) {
        activity.startActivity(new Intent(activity, DevicePreviewActivity.class)
                .putExtra(EXTRA_SC_ID, scId)
                .putExtra(EXTRA_XML_NAME, xmlName)
                .putExtra(EXTRA_TITLE, title));
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityDevicePreviewBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        xmlName = getIntent().getStringExtra(EXTRA_XML_NAME);
        if (scId == null || xmlName == null) {
            finish();
            return;
        }
        for (ProjectFileBean bean : jC.b(scId).b()) {
            if (xmlName.equals(bean.getXmlName())) projectFile = bean;
        }
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        binding.toolbar.setSubtitle(title != null ? title : xmlName);
        binding.toolbar.setNavigationOnClickListener(v -> finish());

        String[] names = new String[DEVICES.length + 1];
        for (int i = 0; i < DEVICES.length; i++) names[i] = (String) DEVICES[i][0];
        names[DEVICES.length] = getString(R.string.device_preview_all);
        for (int i = 0; i < names.length; i++) {
            Chip chip = new Chip(this);
            chip.setText(names[i]);
            chip.setCheckable(true);
            chip.setId(View.generateViewId());
            final int index = i;
            chip.setChecked(i == device);
            chip.setOnClickListener(v -> {
                all = index == DEVICES.length;
                if (!all) device = index;
                selectDeviceChip(index);
                render();
            });
            binding.devices.addView(chip);
        }
        binding.rtl.setOnCheckedChangeListener((b, c) -> {
            rtl = c;
            render();
        });
        binding.dark.setOnCheckedChangeListener((b, c) -> {
            dark = c;
            render();
        });
        binding.landscape.setOnCheckedChangeListener((b, c) -> {
            landscape = c;
            render();
        });
        binding.largeFont.setOnCheckedChangeListener((b, c) -> {
            largeFont = c;
            render();
        });
        binding.canvas.post(this::render);
    }

    @Override
    public void onConfigurationChanged(@androidx.annotation.NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        binding.canvas.post(this::render);
    }

    private void selectDeviceChip(int index) {
        for (int i = 0; i < binding.devices.getChildCount(); i++) {
            ((Chip) binding.devices.getChildAt(i)).setChecked(i == index);
        }
    }

    // ------------------------------------------------------------------ rendering

    private void render() {
        binding.canvas.removeAllViews();
        int availW = binding.canvas.getWidth() - dp(24);
        int availH = binding.canvas.getHeight() - dp(48);
        if (availW <= 0 || availH <= 0) {
            binding.canvas.post(this::render);
            return;
        }
        if (all) {
            HorizontalScrollView scroll = new HorizontalScrollView(this);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            for (Object[] d : DEVICES) {
                row.addView(deviceFrame(d, Integer.MAX_VALUE, availH));
            }
            scroll.addView(row);
            binding.canvas.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            View frame = deviceFrame(DEVICES[device], availW, availH);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER;
            binding.canvas.addView(frame, lp);
        }
    }

    /** One scaled device: a bezel with the screen rendered at the real dp size, and a caption. */
    private View deviceFrame(Object[] d, int maxW, int maxH) {
        int wDp = (Integer) d[1];
        int hDp = (Integer) d[2];
        if (landscape) {
            int t = wDp;
            wDp = hDp;
            hDp = t;
        }
        float density = getResources().getDisplayMetrics().density;
        int screenW = Math.round(wDp * density);
        int screenH = Math.round(hDp * density);
        float scale = Math.min(1f, Math.min(maxW / (float) screenW, maxH / (float) screenH));
        int shownW = Math.round(screenW * scale);
        int shownH = Math.round(screenH * scale);

        Context ctx = previewContext(wDp, hDp);
        LinearLayout screen = new LinearLayout(ctx);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        screen.setBackgroundColor(dark ? 0xFF121212 : Color.WHITE);
        addSystemBars(ctx, screen);
        ViewPane pane = new ViewPane(ctx);
        pane.setPreviewDarkMode(dark);
        pane.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        screen.addView(pane, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        try {
            pane.initialize(scId, true);
            pane.updateRootLayout(scId, xmlName);
            pane.setResourceManager(jC.d(scId));
            ArrayList<ViewBean> beans = eC.a(jC.a(scId).d(xmlName));
            for (ViewBean bean : beans) {
                View item = pane.createItemView(bean.clone());
                pane.addViewAndUpdateIndex(item);
                if (item instanceof ItemView itemView) itemView.setFixed(true);
            }
        } catch (Throwable e) {
            TextView error = new TextView(ctx);
            error.setText(String.valueOf(e));
            pane.addView(error);
        }

        FrameLayout clip = new FrameLayout(this);
        clip.setClipChildren(true);
        clip.addView(screen, new FrameLayout.LayoutParams(screenW, screenH));
        /* Rendered at the real size, scaled down from the top-left corner to fit */
        screen.setPivotX(0);
        screen.setPivotY(0);
        screen.setScaleX(scale);
        screen.setScaleY(scale);

        FrameLayout bezel = new FrameLayout(this);
        int pad = dp(6);
        bezel.setPadding(pad, pad, pad, pad);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0xFF202124);
        shape.setCornerRadius(dp(18));
        bezel.setBackground(shape);
        bezel.addView(clip, new FrameLayout.LayoutParams(shownW, shownH));
        screen.setLayoutParams(new FrameLayout.LayoutParams(screenW, screenH, Gravity.LEFT | Gravity.TOP));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(dp(8), 0, dp(8), 0);
        column.addView(bezel);
        TextView caption = new TextView(this);
        caption.setText(String.format(Locale.US, "%s · %d×%d dp%s", d[0], wDp, hDp, scale < 1f
                ? String.format(Locale.US, " · %d%%", Math.round(scale * 100)) : ""));
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, dp(6), 0, 0);
        column.addView(caption);
        return column;
    }

    /** Fake status bar and, when the screen has one, the toolbar in the project's colors. */
    private void addSystemBars(Context ctx, LinearLayout screen) {
        HashMap<String, Object> metadata = lC.b(scId);
        int primary = 0xFF008DCD;
        int primaryDark = 0xFF0084C2;
        if (metadata != null) {
            try {
                primary = (int) Double.parseDouble(String.valueOf(metadata.get("color_primary")));
                primaryDark = (int) Double.parseDouble(String.valueOf(metadata.get("color_primary_dark")));
            } catch (Exception ignored) {
            }
        }
        boolean fullscreen = projectFile != null && projectFile.fileType == ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY
                && projectFile.hasActivityOption(ProjectFileBean.OPTION_ACTIVITY_FULLSCREEN);
        boolean toolbar = projectFile != null && projectFile.fileType == ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY
                && projectFile.hasActivityOption(ProjectFileBean.OPTION_ACTIVITY_TOOLBAR);
        if (!fullscreen) {
            LinearLayout status = new LinearLayout(ctx);
            status.setBackgroundColor(dark ? 0xFF000000 : primaryDark);
            status.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            status.setPadding(dp(12), 0, dp(12), 0);
            TextView clock = new TextView(ctx);
            clock.setText("12:00");
            clock.setTextColor(Color.WHITE);
            clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            status.addView(clock);
            screen.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));
        }
        if (toolbar) {
            TextView bar = new TextView(ctx);
            String name = metadata == null ? "" : MapUtils.c(metadata, "my_app_name");
            bar.setText(name);
            bar.setTextColor(Color.WHITE);
            bar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            bar.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            bar.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            bar.setPadding(dp(16), 0, dp(16), 0);
            bar.setBackgroundColor(dark ? 0xFF1F1F1F : primary);
            screen.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        }
    }

    /**
     * A context with the preview's configuration: night mode, font scale, layout direction and screen size.
     * It also reports right-to-left support, so views mirror even though Sketchware itself doesn't.
     */
    private Context previewContext(int wDp, int hDp) {
        Configuration config = new Configuration(getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        config.fontScale = largeFont ? 1.3f : 1f;
        config.setLayoutDirection(rtl ? new Locale("ar") : Locale.US);
        config.screenWidthDp = wDp;
        config.screenHeightDp = hDp;
        config.smallestScreenWidthDp = Math.min(wDp, hDp);
        config.orientation = wDp > hDp ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        ContextThemeWrapper themed = new ContextThemeWrapper(new RtlContext(this), R.style.Theme_SketchwarePro);
        themed.applyOverrideConfiguration(config);
        return themed;
    }

    private static final class RtlContext extends ContextWrapper {
        private ApplicationInfo info;

        RtlContext(Context base) {
            super(base);
        }

        @Override
        public ApplicationInfo getApplicationInfo() {
            if (info == null) {
                info = new ApplicationInfo(super.getApplicationInfo());
                info.flags |= ApplicationInfo.FLAG_SUPPORTS_RTL;
            }
            return info;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
