package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;

/** Small helpers to build the Project Manager dialogs in code. */
public final class PmUi {

    public static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();

    private PmUi() {
    }

    public static int dp(Context c, float dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, c.getResources().getDisplayMetrics());
    }

    public static int attrColor(Context c, int attr) {
        TypedValue tv = new TypedValue();
        c.getTheme().resolveAttribute(attr, tv, true);
        return tv.resourceId != 0 ? ContextCompat.getColor(c, tv.resourceId) : tv.data;
    }

    public static LinearLayout vertical(Context c, int paddingDp) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, paddingDp);
        l.setPadding(p, p / 2, p, p / 2);
        return l;
    }

    public static ScrollView scroll(View child) {
        ScrollView s = new ScrollView(child.getContext());
        s.addView(child);
        return s;
    }

    public static TextView text(Context c, CharSequence text, int sizeSp, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(attrColor(c, com.google.android.material.R.attr.colorOnSurface));
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextIsSelectable(false);
        return t;
    }

    public static TextView secondary(Context c, CharSequence text) {
        TextView t = text(c, text, 13, false);
        t.setTextColor(attrColor(c, com.google.android.material.R.attr.colorOnSurfaceVariant));
        return t;
    }

    public static TextView header(Context c, CharSequence text) {
        TextView t = text(c, text, 14, true);
        t.setTextColor(attrColor(c, androidx.appcompat.R.attr.colorPrimary));
        t.setPadding(0, dp(c, 14), 0, dp(c, 6));
        return t;
    }

    /** A tappable row with an icon (like the project options sheet). */
    public static LinearLayout row(Context c, @DrawableRes int icon, CharSequence title, @Nullable CharSequence subtitle,
                                   @DrawableRes int background, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = dp(c, 16);
        row.setPadding(p, dp(c, 14), p, dp(c, 14));
        if (background != 0) row.setBackgroundResource(background);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(onClick);
        ImageView iv = new ImageView(c);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(attrColor(c, com.google.android.material.R.attr.colorOnSurfaceVariant)));
        row.addView(iv, new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24)));
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(c, title, 16, false);
        texts.addView(t);
        if (subtitle != null && subtitle.length() > 0) texts.addView(secondary(c, subtitle));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginStart(dp(c, 16));
        row.addView(texts, lp);
        ImageView arrow = new ImageView(c);
        arrow.setImageResource(R.drawable.ic_mtrl_arrow_right);
        arrow.setImageTintList(ColorStateList.valueOf(attrColor(c, com.google.android.material.R.attr.colorOnSurfaceVariant)));
        row.addView(arrow, new LinearLayout.LayoutParams(dp(c, 20), dp(c, 20)));
        return row;
    }

    /** Background of row {@code index} of {@code count} rows in a group (rounded top / middle / bottom). */
    @DrawableRes
    public static int groupBackground(int index, int count) {
        if (count == 1) return R.drawable.project_item_shape_alone;
        if (index == 0) return R.drawable.project_item_shape_top;
        if (index == count - 1) return R.drawable.project_item_shape_bottom;
        return R.drawable.project_item_shape_middle;
    }

    public static LinearLayout.LayoutParams rowParams(Context c, boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (!first) lp.topMargin = dp(c, 2);
        return lp;
    }

    public static TextInputLayout input(Context c, CharSequence hint, @Nullable String value, boolean multiLine) {
        TextInputLayout til = new TextInputLayout(c);
        til.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        float r = dp(c, 12);
        til.setBoxCornerRadii(r, r, r, r);
        til.setHint(hint);
        TextInputEditText et = new TextInputEditText(til.getContext());
        if (value != null) et.setText(value);
        if (multiLine) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            et.setMinLines(3);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
        }
        til.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 8);
        til.setLayoutParams(lp);
        return til;
    }

    public static String value(TextInputLayout til) {
        return til.getEditText() == null || til.getEditText().getText() == null ? "" : til.getEditText().getText().toString().trim();
    }

    /** A rounded colored dot / label background. */
    public static GradientDrawable pill(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(radius);
        d.setColor(color);
        return d;
    }

    /** A small colored label (tag). */
    public static TextView tagLabel(Context c, ProjectMeta.Tag tag) {
        TextView t = new TextView(c);
        t.setText(tag.name);
        t.setTextSize(11);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(tag.color);
        t.setBackground(pill((tag.color & 0x00FFFFFF) | 0x2E000000, dp(c, 100)));
        t.setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 2));
        t.setSingleLine(true);
        return t;
    }

    public interface Work<T> {
        T run() throws Exception;
    }

    public interface Done<T> {
        void done(T result);
    }

    /** Runs {@code work} in the background with a progress dialog, then {@code done} on the main thread (errors shown). */
    public static <T> void background(Activity activity, CharSequence message, Work<T> work, Done<T> done) {
        LinearLayout box = vertical(activity, 24);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        com.google.android.material.progressindicator.CircularProgressIndicator progress =
                new com.google.android.material.progressindicator.CircularProgressIndicator(activity);
        progress.setIndeterminate(true);
        box.addView(progress);
        TextView tv = text(activity, message, 15, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginStart(dp(activity, 16));
        box.addView(tv, lp);
        box.setPadding(dp(activity, 24), dp(activity, 20), dp(activity, 24), dp(activity, 20));
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity).setView(box).setCancelable(false).show();
        EXECUTOR.execute(() -> {
            T result = null;
            Throwable error = null;
            try {
                result = work.run();
            } catch (Throwable t) {
                error = t;
            }
            T finalResult = result;
            Throwable finalError = error;
            activity.runOnUiThread(() -> {
                try {
                    dialog.dismiss();
                } catch (Exception ignored) {
                }
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (finalError != null) {
                    android.util.Log.e("ProjectManager", "Failed", finalError);
                    showError(activity, finalError);
                } else if (done != null) {
                    done.done(finalResult);
                }
            });
        });
    }

    public static void showError(Activity activity, Throwable error) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_error)
                .setMessage(String.valueOf(error.getMessage() == null ? error : error.getMessage()))
                .setPositiveButton(R.string.common_word_ok, null)
                .show();
    }

    public static String ago(Context c, long time) {
        if (time <= 0) return c.getString(R.string.pm_never);
        return android.text.format.DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(),
                android.text.format.DateUtils.MINUTE_IN_MILLIS).toString();
    }

    public static String duration(Context c, long ms) {
        long minutes = ms / 60000;
        if (minutes < 60) return c.getString(R.string.pm_minutes, minutes);
        return c.getString(R.string.pm_hours_minutes, minutes / 60, minutes % 60);
    }
}
