package pro.sketchware.apk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import mod.hey.studios.project.proguard.ProguardHandler;
import pro.sketchware.R;
import pro.sketchware.activities.settings.CodeShrinkingActivity;

/** Shows what an APK is made of and how to make it smaller. */
public class ApkAnalyzerActivity extends BaseAppCompatActivity {

    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_APK = "apk";

    private String scId;
    private LinearLayout content;
    private MaterialToolbar toolbar;

    public static void open(Activity activity, @Nullable String scId, @Nullable String apkPath) {
        activity.startActivity(new Intent(activity, ApkAnalyzerActivity.class)
                .putExtra(EXTRA_SC_ID, scId).putExtra(EXTRA_APK, apkPath));
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.apk_analyzer_title);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.getMenu().add(Menu.NONE, 1, Menu.NONE, R.string.apk_analyzer_open).setOnMenuItemClickListener(item -> {
            pickApk();
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        String apk = getIntent().getStringExtra(EXTRA_APK);
        if (apk != null && new File(apk).isFile()) {
            analyze(new File(apk));
        } else {
            showEmpty();
            pickApk();
        }
    }

    private void showEmpty() {
        content.removeAllViews();
        TextView text = text(getString(R.string.apk_analyzer_empty), 15, false);
        text.setGravity(Gravity.CENTER);
        text.setPadding(dp(24), dp(48), dp(24), dp(16));
        content.addView(text);
        MaterialButton open = new MaterialButton(this);
        open.setText(R.string.apk_analyzer_open);
        open.setOnClickListener(v -> pickApk());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(open, lp);
    }

    private void pickApk() {
        FilePickerOptions options = new FilePickerOptions();
        options.setExtensions(new String[]{"apk"});
        options.setTitle(getString(R.string.apk_analyzer_open));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFileSelected(File file) {
                analyze(file);
            }
        }).show(getSupportFragmentManager(), "apkPicker");
    }

    private void analyze(File apk) {
        content.removeAllViews();
        CircularProgressIndicator progress = new CircularProgressIndicator(this);
        progress.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(64);
        content.addView(progress, lp);
        toolbar.setSubtitle(apk.getName());

        Executors.newSingleThreadExecutor().execute(() -> {
            ApkAnalyzer.Context context = new ApkAnalyzer.Context();
            PackageInfo info = null;
            try {
                info = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_PERMISSIONS);
                if (info != null && info.applicationInfo != null) {
                    info.applicationInfo.sourceDir = apk.getAbsolutePath();
                    info.applicationInfo.publicSourceDir = apk.getAbsolutePath();
                    context.debuggable = (info.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
                    context.minSdk = info.applicationInfo.minSdkVersion;
                }
            } catch (Throwable ignored) {
            }
            if (scId != null) {
                try {
                    context.shrinkingEnabled = new ProguardHandler(scId).isShrinkingEnabled();
                } catch (Throwable ignored) {
                }
            }
            ApkAnalyzer.Report report = null;
            String error = null;
            try {
                report = ApkAnalyzer.analyze(apk, context);
            } catch (Exception e) {
                error = e.getMessage();
            }
            PackageInfo finalInfo = info;
            ApkAnalyzer.Report finalReport = report;
            String finalError = error;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                content.removeAllViews();
                if (finalReport == null) {
                    content.addView(text(getString(R.string.apk_analyzer_failed, finalError), 15, false));
                    return;
                }
                show(finalReport, finalInfo);
            });
        });
    }

    // ------------------------------------------------------------------ report

    private void show(ApkAnalyzer.Report r, @Nullable PackageInfo info) {
        /* Summary */
        LinearLayout summary = card(null);
        if (info != null) {
            CharSequence label = info.packageName;
            try {
                label = info.applicationInfo.loadLabel(getPackageManager());
            } catch (Throwable ignored) {
            }
            summary.addView(text(label.toString(), 20, true));
            TextView pkg = text(info.packageName + " · " + info.versionName + " (" + (android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode) + ")", 13, false);
            pkg.setTypeface(Typeface.MONOSPACE);
            summary.addView(pkg);
            String sdk = "minSdk " + info.applicationInfo.minSdkVersion + " · targetSdk " + info.applicationInfo.targetSdkVersion
                    + ((info.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0 ? " · debug" : " · release");
            summary.addView(dim(sdk));
        }
        LinearLayout numbers = new LinearLayout(this);
        numbers.setOrientation(LinearLayout.HORIZONTAL);
        numbers.setPadding(0, dp(10), 0, 0);
        numbers.addView(stat(ApkAnalyzer.format(r.fileSize), getString(R.string.apk_analyzer_download)), weight());
        numbers.addView(stat(ApkAnalyzer.format(r.uncompressedSize), getString(R.string.apk_analyzer_installed)), weight());
        numbers.addView(stat(String.format(Locale.US, "%,d", r.totalDefinedMethods), getString(R.string.apk_analyzer_methods)), weight());
        summary.addView(numbers);

        /* Size breakdown */
        LinearLayout sizes = card(getString(R.string.apk_analyzer_breakdown));
        long total = 0;
        for (ApkAnalyzer.Category c : ApkAnalyzer.Category.values()) total += r.compressed(c);
        List<long[]> segments = new ArrayList<>();
        for (ApkAnalyzer.Category c : ApkAnalyzer.Category.values()) {
            if (r.compressed(c) > 0) segments.add(new long[]{r.compressed(c), c.color});
        }
        sizes.addView(new StackedBar(this, segments), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18)));
        for (ApkAnalyzer.Category c : ApkAnalyzer.Category.values()) {
            long size = r.compressed(c);
            if (size == 0) continue;
            sizes.addView(legendRow(c.color, c.label, ApkAnalyzer.format(size),
                    String.format(Locale.US, "%.1f%%", total == 0 ? 0 : size * 100.0 / total)));
        }
        if (!r.abis.isEmpty()) {
            StringBuilder abis = new StringBuilder();
            for (Map.Entry<String, Long> e : r.abis.entrySet()) {
                if (abis.length() > 0) abis.append("  ·  ");
                abis.append(e.getKey()).append(' ').append(ApkAnalyzer.format(e.getValue()));
            }
            TextView abiText = dim(getString(R.string.apk_analyzer_abis, abis));
            abiText.setPadding(0, dp(6), 0, 0);
            sizes.addView(abiText);
        }

        /* Tips */
        LinearLayout tips = card(getString(R.string.apk_analyzer_tips));
        for (ApkAnalyzer.Tip tip : r.tips) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            String title = "💡 " + tip.title + (tip.saving > 0 ? "  (−" + ApkAnalyzer.format(tip.saving) + ")" : "");
            row.addView(text(title, 15, true));
            row.addView(text(tip.detail, 13, false));
            if ("shrinking".equals(tip.action) && scId != null) {
                MaterialButton action = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                action.setText(R.string.apk_analyzer_open_shrinking);
                action.setOnClickListener(v -> startActivity(new Intent(this, CodeShrinkingActivity.class).putExtra("sc_id", scId)));
                row.addView(action, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            tips.addView(row);
        }

        /* DEX */
        LinearLayout dex = card(getString(R.string.apk_analyzer_code));
        for (ApkAnalyzer.Dex d : r.dexFiles) {
            float used = d.methods / (float) ApkAnalyzer.DEX_METHOD_LIMIT;
            dex.addView(legendRow(used > 0.9f ? 0xFFEF5350 : 0xFF42A5F5, d.name, String.format(Locale.US, "%,d methods", d.methods),
                    String.format(Locale.US, "%.0f%% of 64K", used * 100)));
        }
        dex.addView(dim(String.format(Locale.US, "%,d classes · %,d methods defined · %,d fields", r.totalClasses, r.totalDefinedMethods, r.totalFields)));
        if (!r.packages.isEmpty()) {
            TextView head = text(getString(R.string.apk_analyzer_packages), 14, true);
            head.setPadding(0, dp(10), 0, dp(2));
            dex.addView(head);
            int max = r.packages.get(0).methods;
            int count = 0;
            for (ApkAnalyzer.PackageStats p : r.packages) {
                if (count++ >= 15) break;
                dex.addView(packageRow(p, max, r.totalDefinedMethods));
            }
            if (r.packages.size() > 15) {
                MaterialButton all = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
                all.setText(getString(R.string.apk_analyzer_all_packages, r.packages.size()));
                all.setOnClickListener(v -> showAllPackages(r));
                dex.addView(all);
            }
        }

        /* Permissions */
        if (info != null && info.requestedPermissions != null && info.requestedPermissions.length > 0) {
            LinearLayout perms = card(getString(R.string.apk_analyzer_permissions, info.requestedPermissions.length));
            List<String> dangerous = new ArrayList<>(), normal = new ArrayList<>();
            for (String p : info.requestedPermissions) (isDangerous(p) ? dangerous : normal).add(p);
            for (String p : dangerous) {
                TextView t = text("⚠ " + shortPermission(p), 13, true);
                t.setTextColor(0xFFE57373);
                perms.addView(t);
            }
            for (String p : normal) perms.addView(text("• " + shortPermission(p), 13, false));
            if (!dangerous.isEmpty()) {
                TextView note = dim(getString(R.string.apk_analyzer_dangerous_note, dangerous.size()));
                note.setPadding(0, dp(6), 0, 0);
                perms.addView(note);
            }
        }

        /* Largest files */
        LinearLayout files = card(getString(R.string.apk_analyzer_largest));
        for (ApkAnalyzer.Entry e : r.largest(15)) {
            files.addView(legendRow(e.category.color, e.name, ApkAnalyzer.format(e.compressed),
                    e.size != e.compressed ? ApkAnalyzer.format(e.size) + " raw" : "stored"));
        }
    }

    private void showAllPackages(ApkAnalyzer.Report r) {
        StringBuilder sb = new StringBuilder();
        for (ApkAnalyzer.PackageStats p : r.packages) {
            sb.append(String.format(Locale.US, "%,7d  %s (%d classes)%n", p.methods, p.name, p.classes));
        }
        TextView view = text(sb.toString(), 12, false);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextIsSelectable(true);
        view.setPadding(dp(20), dp(8), dp(20), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view);
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.apk_analyzer_all_packages, r.packages.size()))
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private boolean isDangerous(String permission) {
        try {
            PermissionInfo info = getPackageManager().getPermissionInfo(permission, 0);
            return (info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE) == PermissionInfo.PROTECTION_DANGEROUS;
        } catch (Exception e) {
            return false;
        }
    }

    private static String shortPermission(String permission) {
        return permission.startsWith("android.permission.") ? permission.substring(19) : permission;
    }

    // ------------------------------------------------------------------ views

    private LinearLayout card(@Nullable String title) {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(16));
        card.setCardElevation(0);
        TypedValue surface = new TypedValue();
        if (getTheme().resolveAttribute(com.google.android.material.R.attr.colorSurfaceContainer, surface, true)) {
            card.setCardBackgroundColor(surface.data);
        }
        card.setStrokeWidth(0);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        if (title != null) {
            TextView t = text(title, 16, true);
            t.setPadding(0, 0, 0, dp(8));
            box.addView(t);
        }
        card.addView(box);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        content.addView(card, lp);
        return box;
    }

    private View stat(String value, String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(text(value, 18, true));
        box.addView(dim(label));
        return box;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private View legendRow(int color, String label, String value, String extra) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        View dot = new View(this);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        dot.setBackground(shape);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.setMarginEnd(dp(10));
        row.addView(dot, dotLp);
        TextView name = text(label, 13, false);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView v = text(value, 13, true);
        v.setPadding(dp(8), 0, 0, 0);
        row.addView(v);
        TextView e = dim(extra);
        e.setMinWidth(dp(64));
        e.setGravity(Gravity.END);
        row.addView(e);
        return row;
    }

    private View packageRow(ApkAnalyzer.PackageStats p, int max, int total) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(3), 0, dp(3));
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = text(p.name, 13, false);
        name.setTypeface(Typeface.MONOSPACE);
        name.setSingleLine(true);
        line.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        line.addView(dim(String.format(Locale.US, "%,d  ·  %.1f%%", p.methods, total == 0 ? 0 : p.methods * 100.0 / total)));
        box.addView(line);
        FrameLayout track = new FrameLayout(this);
        View fill = new View(this);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(3));
        shape.setColor(0xFF42A5F5);
        fill.setBackground(shape);
        track.addView(fill, new FrameLayout.LayoutParams(0, dp(5)));
        track.post(() -> {
            ViewGroup.LayoutParams lp = fill.getLayoutParams();
            lp.width = Math.max(dp(2), (int) (track.getWidth() * (p.methods / (float) Math.max(1, max))));
            fill.setLayoutParams(lp);
        });
        box.addView(track, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)));
        return box;
    }

    private TextView text(String value, int sp, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private TextView dim(String value) {
        TextView view = text(value, 12, false);
        view.setAlpha(0.7f);
        return view;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    /** Horizontal bar split into colored parts. */
    private static final class StackedBar extends View {
        private final List<long[]> segments;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final android.graphics.Path clip = new android.graphics.Path();

        StackedBar(Context context, List<long[]> segments) {
            super(context);
            this.segments = segments;
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            long total = 0;
            for (long[] s : segments) total += s[0];
            if (total == 0) return;
            float radius = getHeight() / 2f;
            clip.reset();
            rect.set(0, 0, getWidth(), getHeight());
            clip.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            float x = 0;
            for (long[] s : segments) {
                float w = getWidth() * (s[0] / (float) total);
                paint.setColor((int) s[1]);
                canvas.drawRect(x, 0, x + w, getHeight(), paint);
                x += w;
            }
            canvas.restore();
        }
    }
}
