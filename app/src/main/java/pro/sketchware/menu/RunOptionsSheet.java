package pro.sketchware.menu;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.SubMenu;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.ThemeUtils;

/**
 * Sketchware Arena: the options next to the Run button as a bottom sheet — big tiles with icons, grouped
 * (Run, Debug &amp; inspect, Build &amp; publish, Code &amp; design, AI), a search box and the recently used ones on top.
 * The options themselves still live in a {@link Menu} (ids, titles, visibility and click listeners), so the sheet
 * always shows exactly what the old drop-down menu had.
 */
public final class RunOptionsSheet {

    private static final int SECTION_RECENT = -1;
    private static final int SECTION_RUN = 0;
    private static final int SECTION_DEBUG = 1;
    private static final int SECTION_BUILD = 2;
    private static final int SECTION_CODE = 3;
    private static final int SECTION_AI = 4;
    private static final int SECTION_MORE = 5;
    private static final int COLUMNS = 3;
    private static final int MAX_RECENT = 6;
    private static final String PREFS = "run_options_sheet";

    private static final class Option {
        final int id;
        final CharSequence title;
        final int icon;
        final int section;
        final Menu owner;

        Option(int id, CharSequence title, int icon, int section, Menu owner) {
            this.id = id;
            this.title = title;
            this.icon = icon;
            this.section = section;
            this.owner = owner;
        }
    }

    private final Activity activity;
    private final Menu menu;
    private final String recentKey;
    private BottomSheetDialog dialog;
    private LinearLayout content;
    private List<Option> options;

    /** @param scope the recently used options are remembered per scope (the project), null for one global list */
    public RunOptionsSheet(Activity activity, Menu menu, String scope) {
        this.activity = activity;
        this.menu = menu;
        this.recentKey = "recent" + (scope == null ? "" : ":" + scope);
    }

    public void show(Runnable onDismiss) {
        options = collect();
        dialog = new BottomSheetDialog(activity);
        Context c = dialog.getContext();

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(16));

        TextView title = new TextView(c);
        title.setText(R.string.run_sheet_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(ThemeUtils.getColor(c, com.google.android.material.R.attr.colorOnSurface));
        title.setPadding(dp(4), 0, dp(4), dp(10));
        root.addView(title);

        EditText search = new EditText(c);
        search.setHint(R.string.run_sheet_search);
        search.setSingleLine(true);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_mtrl_search, 0, 0, 0);
        search.setCompoundDrawablePadding(dp(10));
        search.setCompoundDrawableTintList(ColorStateList.valueOf(
                ThemeUtils.getColor(c, com.google.android.material.R.attr.colorOnSurfaceVariant)));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setCornerRadius(dp(28));
        searchBg.setColor(ThemeUtils.getColor(c, com.google.android.material.R.attr.colorSurfaceContainerHigh));
        search.setBackground(searchBg);
        search.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.addView(search, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        NestedScrollView scroll = new NestedScrollView(c);
        content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(4), 0, dp(8));
        scroll.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                fill(s.toString());
            }
        });
        fill("");

        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> {
            if (onDismiss != null) onDismiss.run();
        });
        BottomSheetBehavior<FrameLayout> behavior = dialog.getBehavior();
        behavior.setSkipCollapsed(true);
        behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        dialog.show();
    }

    // ------------------------------------------------------------------ options

    private List<Option> collect() {
        List<Option> list = new ArrayList<>();
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            if (!item.isVisible()) continue;
            if (item.hasSubMenu()) {
                SubMenu sub = item.getSubMenu();
                for (int j = 0; j < sub.size(); j++) {
                    MenuItem child = sub.getItem(j);
                    if (!child.isVisible()) continue;
                    list.add(new Option(child.getItemId(), child.getTitle(), icon(child.getItemId()),
                            section(item.getItemId()), sub));
                }
            } else {
                list.add(new Option(item.getItemId(), item.getTitle(), icon(item.getItemId()),
                        section(item.getItemId()), menu));
            }
        }
        return list;
    }

    /** The ids are the ones DesignActivity gives its menu items. */
    private static int section(int id) {
        switch (id) {
            case 10: case 29: case 18: case 26: case 27: case 28: case 9: case 11: case 12: case 13: case 14:
            case 15: case 4: case 49:
                return SECTION_RUN;
            case 40: case 41: case 42: case 43: case 44: case 45: case 48: case 25: case 3:
                return SECTION_DEBUG;
            case 1: case 19: case 6: case 46: case 23: case 2:
                return SECTION_BUILD;
            case 5: case 7: case 20: case 21: case 22: case 17: case 47: case 50: case 51:
                return SECTION_CODE;
            case 24: case 30: case 31:
                return SECTION_AI;
            default:
                return SECTION_MORE;
        }
    }

    private static int icon(int id) {
        switch (id) {
            case 10: return R.drawable.ic_mtrl_phone_iphone;
            case 29: return R.drawable.ic_mtrl_web;
            case 18: return R.drawable.ic_mtrl_cloud_upload;
            case 26: return R.drawable.ic_mtrl_refresh;
            case 27: return R.drawable.ic_mtrl_reset;
            case 28: return R.drawable.ic_mtrl_stop;
            case 9: return R.drawable.ic_mtrl_wifi;
            case 49: return R.drawable.ic_mtrl_devices;
            case 12: return R.drawable.ic_mtrl_sync;
            case 13: return R.drawable.ic_mtrl_devices;
            case 14: return R.drawable.ic_mtrl_link;
            case 15: return R.drawable.ic_mtrl_sprint;
            case 4: return R.drawable.ic_mtrl_apk_install;
            case 40: return R.drawable.ic_mtrl_bug_report;
            case 41: return R.drawable.ic_mtrl_link_check;
            case 42: return R.drawable.ic_mtrl_preview;
            case 43: return R.drawable.ic_mtrl_target;
            case 44: return R.drawable.ic_mtrl_insights;
            case 45: return R.drawable.ic_mtrl_database_edit;
            case 48: return R.drawable.ic_mtrl_science;
            case 25: return R.drawable.ic_mtrl_checklist;
            case 3: return R.drawable.ic_mtrl_warning;
            case 1: return R.drawable.ic_mtrl_settings;
            case 19: return R.drawable.ic_mtrl_upload;
            case 6: return R.drawable.ic_mtrl_verified_user;
            case 23: return R.drawable.ic_mtrl_apk_document;
            case 46: return R.drawable.ic_mtrl_category;
            case 2: return R.drawable.ic_mtrl_delete;
            case 5: return R.drawable.ic_mtrl_code;
            case 50: return R.drawable.ic_mtrl_terminal;
            case 7: return R.drawable.ic_mtrl_frame_source;
            case 20: return R.drawable.ic_mtrl_download;
            case 21: return R.drawable.ic_mtrl_devices;
            case 22: return R.drawable.ic_mtrl_edit;
            case 51: return R.drawable.ic_mtrl_search;
            case 17: return R.drawable.ic_mtrl_history;
            case 47: return R.drawable.ic_mtrl_git;
            case 24: return R.drawable.ic_mtrl_ai;
            case 30: return R.drawable.ic_mtrl_article;
            case 31: return R.drawable.ic_mtrl_file;
            default: return R.drawable.ic_mtrl_more_vertical;
        }
    }

    private static int sectionTitle(int section) {
        switch (section) {
            case SECTION_RECENT: return R.string.run_sheet_section_recent;
            case SECTION_RUN: return R.string.run_sheet_section_run;
            case SECTION_DEBUG: return R.string.run_sheet_section_debug;
            case SECTION_BUILD: return R.string.run_sheet_section_build;
            case SECTION_CODE: return R.string.run_sheet_section_code;
            case SECTION_AI: return R.string.run_sheet_section_ai;
            default: return R.string.run_sheet_section_more;
        }
    }

    // ------------------------------------------------------------------ UI

    private void fill(String query) {
        content.removeAllViews();
        String q = query.trim().toLowerCase(Locale.ROOT);
        if (!q.isEmpty()) {
            List<Option> found = new ArrayList<>();
            for (Option o : options) {
                if (plain(o.title).toLowerCase(Locale.ROOT).contains(q)) found.add(o);
            }
            if (found.isEmpty()) {
                TextView none = new TextView(content.getContext());
                none.setText(R.string.run_sheet_no_results);
                none.setGravity(Gravity.CENTER);
                none.setPadding(0, dp(32), 0, dp(32));
                none.setTextColor(ThemeUtils.getColor(content.getContext(),
                        com.google.android.material.R.attr.colorOnSurfaceVariant));
                content.addView(none);
            } else {
                addGrid(found);
            }
            return;
        }
        List<Option> recent = recent();
        if (!recent.isEmpty()) {
            addHeader(SECTION_RECENT);
            addGrid(recent);
        }
        Map<Integer, List<Option>> sections = new LinkedHashMap<>();
        for (int s = SECTION_RUN; s <= SECTION_MORE; s++) sections.put(s, new ArrayList<>());
        for (Option o : options) sections.get(o.section).add(o);
        for (Map.Entry<Integer, List<Option>> e : sections.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            addHeader(e.getKey());
            addGrid(e.getValue());
        }
    }

    private void addHeader(int section) {
        TextView header = new TextView(content.getContext());
        header.setText(sectionTitle(section));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(ThemeUtils.getColor(content.getContext(), androidx.appcompat.R.attr.colorPrimary));
        header.setPadding(dp(4), dp(16), dp(4), dp(6));
        content.addView(header);
    }

    private void addGrid(List<Option> list) {
        Context c = content.getContext();
        GridLayout grid = new GridLayout(c);
        grid.setColumnCount(COLUMNS);
        grid.setUseDefaultMargins(false);
        for (Option o : list) {
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
            lp.width = 0;
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            grid.addView(tile(c, o), lp);
        }
        // fill the last row so the tiles keep their width
        int empty = (COLUMNS - list.size() % COLUMNS) % COLUMNS;
        for (int i = 0; i < empty; i++) {
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
            lp.width = 0;
            lp.height = 1;
            grid.addView(new View(c), lp);
        }
        content.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private View tile(Context c, Option o) {
        LinearLayout tile = new LinearLayout(c);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setPadding(dp(4), dp(10), dp(4), dp(10));
        TypedValue ripple = new TypedValue();
        c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        tile.setBackgroundResource(ripple.resourceId);
        tile.setClickable(true);
        tile.setFocusable(true);

        ImageView icon = new ImageView(c);
        icon.setImageResource(o.icon);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setPadding(dp(12), dp(12), dp(12), dp(12));
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(ThemeUtils.getColor(c, com.google.android.material.R.attr.colorSecondaryContainer));
        icon.setBackground(circle);
        icon.setImageTintList(ColorStateList.valueOf(
                ThemeUtils.getColor(c, com.google.android.material.R.attr.colorOnSecondaryContainer)));
        tile.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView label = new TextView(c);
        label.setText(plain(o.title));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setTextColor(ThemeUtils.getColor(c, com.google.android.material.R.attr.colorOnSurface));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = dp(6);
        tile.addView(label, labelLp);

        tile.setContentDescription(plain(o.title));
        tile.setOnClickListener(v -> {
            remember(o.id);
            dialog.dismiss();
            o.owner.performIdentifierAction(o.id, 0);
        });
        return tile;
    }

    /** Menu titles carry an emoji now and then; the tile has its own icon. */
    private static String plain(CharSequence title) {
        String s = title == null ? "" : title.toString();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.OTHER_SYMBOL || type == Character.SURROGATE || cp == 0xFE0F) continue;
            out.appendCodePoint(cp);
        }
        String r = out.toString().replaceAll("\\s+", " ").trim();
        return r.isEmpty() ? s : r;
    }

    // ------------------------------------------------------------------ recently used

    private SharedPreferences prefs() {
        return activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private List<Option> recent() {
        List<Option> list = new ArrayList<>();
        String saved = prefs().getString(recentKey, "");
        if (saved.isEmpty()) return list;
        for (String part : saved.split(",")) {
            try {
                int id = Integer.parseInt(part.trim());
                for (Option o : options) {
                    if (o.id == id) {
                        list.add(o);
                        break;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
            if (list.size() >= COLUMNS) break;
        }
        return list;
    }

    private void remember(int id) {
        List<String> ids = new ArrayList<>();
        ids.add(String.valueOf(id));
        String saved = prefs().getString(recentKey, "");
        if (!saved.isEmpty()) {
            for (String part : saved.split(",")) {
                if (!part.equals(String.valueOf(id)) && ids.size() < MAX_RECENT) ids.add(part);
            }
        }
        prefs().edit().putString(recentKey, TextUtils.join(",", ids)).apply();
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
