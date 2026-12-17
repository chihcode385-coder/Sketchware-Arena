package pro.sketchware.devices;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Environment;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;

/** Small view helpers shared by the Device Manager screens (views built in code). */
public final class DeviceUi {

    private DeviceUi() {
    }

    public static int dp(Context c, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, c.getResources().getDisplayMetrics());
    }

    public static TextView text(Context c, CharSequence s, int sp, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setPadding(dp(c, 4), dp(c, 2), dp(c, 4), dp(c, 2));
        return t;
    }

    public static TextView secondary(Context c, CharSequence s) {
        TextView t = text(c, s, 13, false);
        t.setAlpha(0.75f);
        return t;
    }

    public static TextView header(Context c, CharSequence title) {
        TextView t = text(c, title, 14, true);
        t.setPadding(dp(c, 4), dp(c, 16), dp(c, 4), dp(c, 6));
        TypedValue color = new TypedValue();
        if (c.getTheme().resolveAttribute(androidx.appcompat.R.attr.colorPrimary, color, true)) t.setTextColor(color.data);
        return t;
    }

    public static LinearLayout box(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(c, 14), dp(c, 12), dp(c, 10), dp(c, 10));
        return box;
    }

    public static MaterialCardView card(Context c, View content) {
        MaterialCardView card = new MaterialCardView(c);
        card.addView(content);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 4);
        lp.bottomMargin = dp(c, 8);
        card.setLayoutParams(lp);
        return card;
    }

    /** An icon + title + subtitle row. */
    public static LinearLayout row(Context c, int icon, CharSequence title, @Nullable CharSequence subtitle) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, 52));
        ImageView image = new ImageView(c);
        image.setImageResource(icon);
        TypedValue tint = new TypedValue();
        if (c.getTheme().resolveAttribute(com.google.android.material.R.attr.colorOnSurfaceVariant, tint, true)) {
            image.setColorFilter(tint.data);
        }
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24));
        ip.setMarginEnd(dp(c, 14));
        row.addView(image, ip);
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(c, title, 15, true));
        if (subtitle != null && subtitle.length() > 0) texts.addView(secondary(c, subtitle));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    public static void clickable(View v) {
        TypedValue ripple = new TypedValue();
        if (v.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
            v.setBackgroundResource(ripple.resourceId);
        }
    }

    public static MaterialButton textButton(Context c, int text, View.OnClickListener click) {
        MaterialButton b = new MaterialButton(c, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        b.setText(text);
        b.setOnClickListener(click);
        return b;
    }

    public static LinearLayout buttons(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        return row;
    }

    /** A label / value pair in a table-like row. */
    public static LinearLayout pair(Context c, String label, String value) {
        LinearLayout row = new LinearLayout(c);
        row.setPadding(0, dp(c, 3), 0, dp(c, 3));
        TextView l = secondary(c, label);
        row.addView(l, new LinearLayout.LayoutParams(dp(c, 120), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = text(c, value, 14, false);
        v.setTextIsSelectable(true);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    public static void showText(Activity a, CharSequence title, CharSequence body) {
        TextView t = new TextView(a);
        t.setText(body);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextIsSelectable(true);
        t.setPadding(dp(a, 20), dp(a, 8), dp(a, 20), dp(a, 8));
        HorizontalScrollView h = new HorizontalScrollView(a);
        h.addView(t);
        ScrollView v = new ScrollView(a);
        v.addView(h);
        new MaterialAlertDialogBuilder(a).setTitle(title).setView(v).setPositiveButton(android.R.string.ok, null).show();
    }

    /** Where downloads from devices go: Download/Sketchware Arena (or the app's own folder if that fails). */
    public static File downloadDir(Context c, String sub) {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Sketchware Arena/" + sub);
        if (dir.isDirectory() || dir.mkdirs()) return dir;
        File fallback = new File(c.getExternalFilesDir(null), sub);
        //noinspection ResultOfMethodCallIgnored
        fallback.mkdirs();
        return fallback;
    }

    public static String safeName(String name) {
        String s = name.replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        return s.isEmpty() ? "file" : s;
    }
}
