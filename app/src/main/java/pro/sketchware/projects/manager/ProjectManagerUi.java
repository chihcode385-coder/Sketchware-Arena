package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.bumptech.glide.Glide;
import com.bumptech.glide.signature.ObjectKey;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import a.a.a.MapUtils;
import a.a.a.wq;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.project.ProjectLanguage;

/**
 * The Project Manager parts of the projects screen: filters (favorites, tags, language, last modified), the
 * "Continue where you left off" row, grid / list mode, badges on the project cards, the extra rows of the project and
 * multi-select sheets and the extra toolbar menu items.
 */
public final class ProjectManagerUi {

    private ProjectManagerUi() {
    }

    // ------------------------------------------------------------------ filter

    public static final class Filter {
        public boolean favorites;
        @Nullable
        public String tagId;
        @Nullable
        public String language;
        /** Only the projects modified in the last N days (0 = any). */
        public int modifiedDays;

        public boolean isActive() {
            return favorites || tagId != null || language != null || modifiedDays > 0;
        }

        public void clear() {
            favorites = false;
            tagId = null;
            language = null;
            modifiedDays = 0;
        }
    }

    public static final Filter FILTER = new Filter();

    /** Sort by the last activity (opened / edited / built) instead of the sort dialog's order. */
    public static boolean sortByActivity() {
        return "true".equals(ProjectMeta.getSetting("sortActivity", "false"));
    }

    public static boolean showRecent() {
        return !"false".equals(ProjectMeta.getSetting("showRecent", "true"));
    }

    /** Background thread (reads the project folders for "modified"). */
    public static boolean matchesFilter(HashMap<String, Object> project) {
        String scId = MapUtils.c(project, "sc_id");
        if (FILTER.favorites && !ProjectMeta.isFavorite(scId)) return false;
        if (FILTER.tagId != null && !ProjectMeta.projectTags(scId).contains(FILTER.tagId)) return false;
        if (FILTER.language != null && !FILTER.language.equals(ProjectLanguage.get(scId))) return false;
        if (FILTER.modifiedDays > 0) {
            long modified = Math.max(ProjectFiles.lastModified(scId), ProjectMeta.lastActivity(scId));
            if (modified < System.currentTimeMillis() - FILTER.modifiedDays * 24L * 3600_000L) return false;
        }
        return true;
    }

    /** Extra matches for the toolbar search: language, tag names, notes. */
    public static boolean matchesQuery(Activity activity, HashMap<String, Object> project, String lowerQuery) {
        String scId = MapUtils.c(project, "sc_id");
        String language = ProjectLanguage.get(scId);
        if (language.contains(lowerQuery) || activity.getString(ProjectLanguage.getTitle(language)).toLowerCase(Locale.ROOT).contains(lowerQuery)) {
            return true;
        }
        for (ProjectMeta.Tag tag : ProjectMeta.projectTagObjects(scId)) {
            if (tag.name.toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
        }
        if (lowerQuery.length() >= 3 && ProjectMeta.notes(scId).toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
        return MapUtils.c(project, "sc_ver_name").toLowerCase(Locale.ROOT).equals(lowerQuery);
    }

    public static void showFilterDialog(ProjectsFragment fragment) {
        Activity activity = fragment.requireActivity();
        LinearLayout box = PmUi.vertical(activity, 24);

        MaterialSwitch favorites = new MaterialSwitch(activity);
        favorites.setText(R.string.pm_favorites_only);
        favorites.setChecked(FILTER.favorites);
        box.addView(favorites);

        box.addView(PmUi.header(activity, activity.getString(R.string.pm_filter_language)));
        RadioGroup languages = new RadioGroup(activity);
        String[] langValues = {null, ProjectLanguage.JAVA, ProjectLanguage.KOTLIN, ProjectLanguage.FLUTTER, ProjectLanguage.WEB};
        for (int i = 0; i < langValues.length; i++) {
            RadioButton rb = new RadioButton(activity);
            rb.setId(2000 + i);
            rb.setText(langValues[i] == null ? activity.getString(R.string.pm_filter_any) : activity.getString(ProjectLanguage.getTitle(langValues[i])));
            rb.setChecked(java.util.Objects.equals(langValues[i], FILTER.language));
            languages.addView(rb);
        }
        box.addView(languages);

        box.addView(PmUi.header(activity, activity.getString(R.string.pm_filter_modified)));
        RadioGroup modified = new RadioGroup(activity);
        int[] days = {0, 1, 7, 30, 90};
        int[] dayLabels = {R.string.pm_filter_any, R.string.pm_filter_today, R.string.pm_filter_week, R.string.pm_filter_month, R.string.pm_filter_3months};
        for (int i = 0; i < days.length; i++) {
            RadioButton rb = new RadioButton(activity);
            rb.setId(3000 + i);
            rb.setText(dayLabels[i]);
            rb.setChecked(days[i] == FILTER.modifiedDays);
            modified.addView(rb);
        }
        box.addView(modified);

        List<ProjectMeta.Tag> tags = ProjectMeta.tags();
        RadioGroup tagGroup = new RadioGroup(activity);
        if (!tags.isEmpty()) {
            box.addView(PmUi.header(activity, activity.getString(R.string.pm_tags)));
            RadioButton none = new RadioButton(activity);
            none.setId(4000);
            none.setText(R.string.pm_filter_any);
            none.setChecked(FILTER.tagId == null);
            tagGroup.addView(none);
            for (int i = 0; i < tags.size(); i++) {
                RadioButton rb = new RadioButton(activity);
                rb.setId(4001 + i);
                rb.setText(tags.get(i).name);
                rb.setTextColor(tags.get(i).color);
                rb.setButtonTintList(ColorStateList.valueOf(tags.get(i).color));
                rb.setChecked(tags.get(i).id.equals(FILTER.tagId));
                tagGroup.addView(rb);
            }
            box.addView(tagGroup);
        }

        box.addView(PmUi.header(activity, activity.getString(R.string.pm_filter_display)));
        MaterialSwitch activitySort = new MaterialSwitch(activity);
        activitySort.setText(R.string.pm_sort_activity);
        activitySort.setChecked(sortByActivity());
        box.addView(activitySort);
        MaterialSwitch recent = new MaterialSwitch(activity);
        recent.setText(R.string.pm_show_recent);
        recent.setChecked(showRecent());
        box.addView(recent);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_filter_hint)));

        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_filters)
                .setIcon(R.drawable.ic_mtrl_filter)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.pm_apply, (d, w) -> {
                    FILTER.favorites = favorites.isChecked();
                    int l = languages.getCheckedRadioButtonId() - 2000;
                    FILTER.language = l >= 0 && l < langValues.length ? langValues[l] : null;
                    int m = modified.getCheckedRadioButtonId() - 3000;
                    FILTER.modifiedDays = m >= 0 && m < days.length ? days[m] : 0;
                    int t = tagGroup.getCheckedRadioButtonId() - 4001;
                    FILTER.tagId = t >= 0 && t < tags.size() ? tags.get(t).id : null;
                    ProjectMeta.setSetting("sortActivity", String.valueOf(activitySort.isChecked()));
                    ProjectMeta.setSetting("showRecent", String.valueOf(recent.isChecked()));
                    fragment.refreshProjectsList();
                })
                .setNeutralButton(R.string.pm_filter_clear, (d, w) -> {
                    FILTER.clear();
                    fragment.refreshProjectsList();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ header (chips + recent)

    /** Rebuilds the header above the list. {@code recent} = recently used projects (maps), may be empty. */
    public static void bindHeader(ProjectsFragment fragment, LinearLayout header, List<HashMap<String, Object>> recent, boolean showRecentRow) {
        Activity activity = fragment.requireActivity();
        header.removeAllViews();

        // filter chips
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        int pad = PmUi.dp(activity, 16);
        scroll.setPadding(pad, 0, pad, 0);
        ChipGroup chips = new ChipGroup(activity);
        chips.setSingleLine(true);
        chips.setChipSpacingHorizontal(PmUi.dp(activity, 8));

        Chip filters = chip(activity, activity.getString(FILTER.isActive() ? R.string.pm_filters_active : R.string.pm_filters), R.drawable.ic_mtrl_filter, false);
        filters.setCheckable(false);
        filters.setOnClickListener(v -> showFilterDialog(fragment));
        chips.addView(filters);

        Chip fav = chip(activity, activity.getString(R.string.pm_favorites), R.drawable.ic_mtrl_star, FILTER.favorites);
        fav.setOnClickListener(v -> {
            FILTER.favorites = !FILTER.favorites;
            fragment.refreshProjectsList();
        });
        chips.addView(fav);

        for (String language : new String[]{ProjectLanguage.JAVA, ProjectLanguage.KOTLIN, ProjectLanguage.FLUTTER, ProjectLanguage.WEB}) {
            Chip c = chip(activity, activity.getString(ProjectLanguage.getTitle(language)), ProjectLanguage.getIcon(language), language.equals(FILTER.language));
            c.setOnClickListener(v -> {
                FILTER.language = language.equals(FILTER.language) ? null : language;
                fragment.refreshProjectsList();
            });
            chips.addView(c);
        }
        for (ProjectMeta.Tag tag : ProjectMeta.tags()) {
            Chip c = chip(activity, tag.name, 0, tag.id.equals(FILTER.tagId));
            c.setChipIconResource(R.drawable.ic_mtrl_label);
            c.setChipIconVisible(true);
            colorTagChip(c, tag.color);
            c.setOnClickListener(v -> {
                FILTER.tagId = tag.id.equals(FILTER.tagId) ? null : tag.id;
                fragment.refreshProjectsList();
            });
            c.setOnLongClickListener(v -> {
                ProjectTagsUi.edit(activity, tag, fragment::refreshProjectsList);
                return true;
            });
            chips.addView(c);
        }
        Chip addTag = chip(activity, activity.getString(R.string.pm_tag_new), R.drawable.ic_mtrl_add, false);
        addTag.setCheckable(false);
        addTag.setOnClickListener(v -> ProjectTagsUi.edit(activity, null, fragment::refreshProjectsList));
        chips.addView(addTag);
        if (FILTER.isActive()) {
            Chip clear = chip(activity, activity.getString(R.string.pm_filter_clear), R.drawable.ic_mtrl_close, false);
            clear.setCheckable(false);
            clear.setOnClickListener(v -> {
                FILTER.clear();
                fragment.refreshProjectsList();
            });
            chips.addView(clear);
        }
        scroll.addView(chips);
        header.addView(scroll);

        // continue where you left off
        if (showRecentRow && !recent.isEmpty()) {
            TextView title = PmUi.header(activity, activity.getString(R.string.pm_recent_title));
            title.setPadding(pad, PmUi.dp(activity, 8), pad, PmUi.dp(activity, 4));
            header.addView(title);
            HorizontalScrollView recentScroll = new HorizontalScrollView(activity);
            recentScroll.setHorizontalScrollBarEnabled(false);
            recentScroll.setClipToPadding(false);
            recentScroll.setPadding(pad, 0, pad, PmUi.dp(activity, 8));
            LinearLayout row = new LinearLayout(activity);
            for (HashMap<String, Object> project : recent) {
                row.addView(recentCard(fragment, project));
            }
            recentScroll.addView(row);
            header.addView(recentScroll);
        }
    }

    /** The chip in the tag's color: light tint, the color when it is the active filter. */
    static void colorTagChip(Chip c, int color) {
        int[][] states = {{android.R.attr.state_checked}, {}};
        int solid = color | 0xFF000000;
        int light = (color & 0x00FFFFFF) | 0x2E000000;
        boolean dark = androidx.core.graphics.ColorUtils.calculateLuminance(solid) < 0.5;
        int onSolid = dark ? 0xFFFFFFFF : 0xFF1C1B1F;
        int text = androidx.core.graphics.ColorUtils.blendARGB(solid, 0xFF000000, dark ? 0f : 0.35f);
        c.setChipBackgroundColor(new ColorStateList(states, new int[]{solid, light}));
        c.setTextColor(new ColorStateList(states, new int[]{onSolid, text}));
        c.setChipIconTint(new ColorStateList(states, new int[]{onSolid, solid}));
        c.setChipStrokeColor(ColorStateList.valueOf(solid));
        c.setChipStrokeWidth(c.getResources().getDisplayMetrics().density);
    }

    private static Chip chip(Activity activity, String text, int icon, boolean checked) {
        Chip c = new Chip(activity);
        c.setText(text);
        c.setCheckable(true);
        c.setCheckedIconVisible(false);
        c.setChecked(checked);
        if (icon != 0) {
            c.setChipIconResource(icon);
            c.setChipIconVisible(true);
        }
        return c;
    }

    private static View recentCard(ProjectsFragment fragment, HashMap<String, Object> project) {
        Activity activity = fragment.requireActivity();
        String scId = MapUtils.c(project, "sc_id");
        MaterialCardView card = new MaterialCardView(activity);
        card.setStrokeWidth(0);
        card.setCardBackgroundColor(PmUi.attrColor(activity, com.google.android.material.R.attr.colorSurfaceContainerHigh));
        card.setRadius(PmUi.dp(activity, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(PmUi.dp(activity, 156), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(PmUi.dp(activity, 8));
        card.setLayoutParams(lp);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        int p = PmUi.dp(activity, 10);
        box.setPadding(p, p, p, p);
        ImageView icon = new ImageView(activity);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        File iconFile = new File(wq.e() + File.separator + scId, "icon.png");
        if (MapUtils.a(project, "custom_icon") && iconFile.exists()) {
            Glide.with(activity).load(iconFile).signature(new ObjectKey(iconFile.lastModified()))
                    .placeholder(R.drawable.default_icon).into(icon);
        } else {
            icon.setImageResource(R.drawable.default_icon);
        }
        icon.setClipToOutline(true);
        icon.setBackground(PmUi.pill(0x00000000, PmUi.dp(activity, 10)));
        box.addView(icon, new LinearLayout.LayoutParams(PmUi.dp(activity, 48), PmUi.dp(activity, 48)));
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = PmUi.text(activity, MapUtils.c(project, "my_ws_name"), 14, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(name);
        String status = PmUi.ago(activity, ProjectMeta.lastActivity(scId));
        if (ProjectMeta.getLong(scId, "lastBuilt") > 0) status = (ProjectMeta.getBool(scId, "lastBuildOk") ? "✅ " : "❌ ") + status;
        TextView sub = PmUi.secondary(activity, status);
        sub.setTextSize(11);
        sub.setSingleLine(true);
        texts.addView(sub);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.setMarginStart(PmUi.dp(activity, 8));
        box.addView(texts, tp);
        card.addView(box);
        card.setOnClickListener(v -> fragment.toDesignActivity(scId));
        return card;
    }

    // ------------------------------------------------------------------ cards

    public static boolean isGrid() {
        return "true".equals(ProjectMeta.getSetting("grid", "false"));
    }

    public static void setGrid(boolean grid) {
        ProjectMeta.setSetting("grid", String.valueOf(grid));
    }

    @Nullable
    public static File cover(String scId) {
        File f = new File(new File(ProjectMeta.dir(), "covers"), scId + ".png");
        return f.isFile() ? f : null;
    }

    public static File coverFile(String scId) {
        File dir = new File(ProjectMeta.dir(), "covers");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, scId + ".png");
    }

    /** In grid mode the project's cover (last emulator screenshot) replaces the icon. Returns true if shown. */
    public static boolean bindCover(Activity activity, ImageView view, String scId) {
        File cover = cover(scId);
        // no cover: the project's icon, big (it was a small icon with a wide empty margin)
        int pad = cover == null ? PmUi.dp(activity, 8) : 0;
        view.setPadding(pad, pad, pad, pad);
        view.setScaleType(cover == null ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        if (cover == null || activity.isFinishing() || activity.isDestroyed()) return false;
        Glide.with(activity).load(cover).signature(new ObjectKey(cover.lastModified()))
                .placeholder(R.drawable.default_icon).error(R.drawable.default_icon).into(view);
        return true;
    }

    /** Favorite star, lock, tags and the open TODO count under the project name. */
    public static void bindBadges(Activity activity, View itemView, String scId) {
        View v = itemView.findViewById(R.id.pm_badges);
        if (!(v instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) v;
        group.removeAllViews();
        int color = PmUi.attrColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant);
        if (ProjectMeta.isFavorite(scId)) group.addView(iconBadge(activity, R.drawable.ic_mtrl_star_fill, 0xFFFFB300));
        if (ProjectLock.isLocked(scId)) group.addView(iconBadge(activity, R.drawable.ic_mtrl_lock, color));
        for (ProjectMeta.Tag tag : ProjectMeta.projectTagObjects(scId)) group.addView(PmUi.tagLabel(activity, tag));
        int todos = ProjectMeta.openTodos(scId);
        if (todos > 0) {
            TextView t = PmUi.secondary(activity, "☑ " + todos);
            t.setTextSize(11);
            group.addView(t);
        }
        String repo = ProjectMeta.githubRepo(scId);
        if (repo != null) group.addView(iconBadge(activity, R.drawable.ic_github, color));
        group.setVisibility(group.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private static View iconBadge(Activity activity, int icon, int color) {
        ImageView iv = new ImageView(activity);
        Drawable d = ContextCompat.getDrawable(activity, icon);
        if (d != null) {
            d = d.mutate();
            d.setTint(color);
        }
        iv.setImageDrawable(d);
        iv.setLayoutParams(new ViewGroup.LayoutParams(PmUi.dp(activity, 16), PmUi.dp(activity, 16)));
        return iv;
    }

    // ------------------------------------------------------------------ project options sheet

    private interface Action {
        void run();
    }

    private static final class RowSpec {
        final int icon;
        final String title;
        final String subtitle;
        final boolean needsUnlock;
        final Action action;

        RowSpec(int icon, String title, @Nullable String subtitle, boolean needsUnlock, Action action) {
            this.icon = icon;
            this.title = title;
            this.subtitle = subtitle;
            this.needsUnlock = needsUnlock;
            this.action = action;
        }
    }

    private static void addGroup(Activity activity, LinearLayout container, String scId, List<RowSpec> rows, Runnable dismiss, boolean first) {
        LinearLayout group = new LinearLayout(activity);
        group.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < rows.size(); i++) {
            RowSpec r = rows.get(i);
            LinearLayout row = PmUi.row(activity, r.icon, r.title, r.subtitle, PmUi.groupBackground(i, rows.size()), v -> {
                dismiss.run();
                if (r.needsUnlock) {
                    ProjectLock.runUnlocked(activity, scId, r.action::run);
                } else {
                    r.action.run();
                }
            });
            group.addView(row, PmUi.rowParams(activity, i == 0));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (!first) lp.topMargin = PmUi.dp(activity, 16);
        container.addView(group, lp);
    }

    /** Fills the "manager_rows" container of the project options sheet. */
    public static void addOptionRows(ProjectsFragment fragment, View sheetRoot, HashMap<String, Object> project, Runnable dismiss) {
        View v = sheetRoot.findViewById(R.id.manager_rows);
        if (!(v instanceof LinearLayout)) return;
        LinearLayout container = (LinearLayout) v;
        Activity activity = fragment.requireActivity();
        String scId = MapUtils.c(project, "sc_id");
        String name = MapUtils.c(project, "my_ws_name");
        String pkg = MapUtils.c(project, "my_sc_pkg_name");
        Runnable refresh = fragment::refreshProjectsList;

        boolean favorite = ProjectMeta.isFavorite(scId);
        List<RowSpec> organize = new ArrayList<>();
        organize.add(new RowSpec(favorite ? R.drawable.ic_mtrl_star_fill : R.drawable.ic_mtrl_star,
                activity.getString(favorite ? R.string.pm_favorite_remove : R.string.pm_favorite_add), null, false, () -> {
            ProjectMeta.setFavorite(scId, !favorite);
            refresh.run();
        }));
        List<ProjectMeta.Tag> tags = ProjectMeta.projectTagObjects(scId);
        StringBuilder tagNames = new StringBuilder();
        for (ProjectMeta.Tag t : tags) tagNames.append(tagNames.length() == 0 ? "" : ", ").append(t.name);
        organize.add(new RowSpec(R.drawable.ic_mtrl_label, activity.getString(R.string.pm_tags), tagNames.toString(), false,
                () -> ProjectTagsUi.pick(activity, java.util.Collections.singletonList(scId), name, refresh)));
        int todos = ProjectMeta.openTodos(scId);
        organize.add(new RowSpec(R.drawable.ic_mtrl_checklist, activity.getString(R.string.pm_notes),
                todos > 0 ? activity.getString(R.string.pm_notes_open_todos, todos) : null, true,
                () -> ProjectNotes.show(activity, scId, name, refresh)));
        organize.add(new RowSpec(R.drawable.ic_mtrl_lock, activity.getString(R.string.pm_lock),
                activity.getString(ProjectLock.isLocked(scId) ? R.string.pm_lock_on : R.string.pm_lock_off), true,
                () -> ProjectLock.showSettings(activity, scId, refresh)));
        organize.add(new RowSpec(R.drawable.ic_mtrl_add_home, activity.getString(R.string.pm_shortcut), null, false,
                () -> ProjectShortcuts.pin(activity, scId, name)));
        addGroup(activity, container, scId, organize, dismiss, true);

        List<RowSpec> insights = new ArrayList<>();
        insights.add(new RowSpec(R.drawable.ic_mtrl_insights, activity.getString(R.string.pm_stats), null, true,
                () -> ProjectStats.show(activity, scId, name)));
        insights.add(new RowSpec(R.drawable.ic_mtrl_shield_check, activity.getString(R.string.pm_health), null, true,
                () -> ProjectHealth.show(activity, scId, name)));
        insights.add(new RowSpec(R.drawable.ic_mtrl_clear_all, activity.getString(R.string.pm_clean), null, true,
                () -> ProjectCleaner.show(activity, scId, name, refresh)));
        addGroup(activity, container, scId, insights, dismiss, false);

        List<RowSpec> ship = new ArrayList<>();
        ship.add(new RowSpec(R.drawable.ic_mtrl_apk_document, activity.getString(R.string.pm_releases), null, true,
                () -> ProjectReleases.show(activity, scId, name, refresh)));
        ship.add(new RowSpec(R.drawable.ic_mtrl_share, activity.getString(R.string.pm_share), null, true,
                () -> ProjectShare.show(activity, scId, name)));
        String repo = ProjectMeta.githubRepo(scId);
        ship.add(new RowSpec(R.drawable.ic_mtrl_sync, activity.getString(R.string.pm_sync), repo, true,
                () -> ProjectSync.show(activity, scId, name, pkg, refresh)));
        ship.add(new RowSpec(R.drawable.ic_mtrl_download, activity.getString(R.string.pm_import_from_project), null, true,
                () -> ProjectImporter.show(activity, scId, name, refresh)));
        ship.add(new RowSpec(R.drawable.ic_mtrl_save_as, activity.getString(R.string.pm_template_save), null, true,
                () -> ProjectTemplates.saveAsTemplate(activity, scId, name)));
        addGroup(activity, container, scId, ship, dismiss, false);
    }

    /** Fills the "extra_rows" container of the multi-select sheet (between "Move to folder" and "Delete"). */
    public static void addSelectionRows(ProjectsFragment fragment, View sheetRoot, List<HashMap<String, Object>> projects,
                                        Runnable dismiss, Runnable exitSelection) {
        View v = sheetRoot.findViewById(R.id.extra_rows);
        if (!(v instanceof LinearLayout)) return;
        LinearLayout container = (LinearLayout) v;
        Activity activity = fragment.requireActivity();
        List<String> ids = new ArrayList<>();
        for (HashMap<String, Object> p : projects) ids.add(MapUtils.c(p, "sc_id"));
        boolean allFavorite = true;
        for (String id : ids) allFavorite &= ProjectMeta.isFavorite(id);
        final boolean makeFavorite = !allFavorite;
        Object[][] rows = {
                {makeFavorite ? R.drawable.ic_mtrl_star : R.drawable.ic_mtrl_star_fill,
                        activity.getString(makeFavorite ? R.string.pm_favorite_add : R.string.pm_favorite_remove), (Runnable) () -> {
                    for (String id : ids) ProjectMeta.setFavorite(id, makeFavorite);
                    exitSelection.run();
                    fragment.refreshProjectsList();
                }},
                {R.drawable.ic_mtrl_label, activity.getString(R.string.pm_tags), (Runnable) () ->
                        ProjectTagsUi.pick(activity, ids, activity.getString(R.string.project_multi_select_count, ids.size()), () -> {
                            exitSelection.run();
                            fragment.refreshProjectsList();
                        })},
                {R.drawable.ic_mtrl_export, activity.getString(R.string.pm_bulk_export_selected), (Runnable) () -> {
                    exitSelection.run();
                    ProjectBulk.export(activity, ids, ids.size() + "-projects");
                }},
        };
        for (Object[] r : rows) {
            Runnable action = (Runnable) r[2];
            LinearLayout row = PmUi.row(activity, (Integer) r[0], (String) r[1], null, R.drawable.project_item_shape_middle, x -> {
                dismiss.run();
                action.run();
            });
            container.addView(row, PmUi.rowParams(activity, false));
        }
    }

    // ------------------------------------------------------------------ toolbar menu

    public static void prepareMenu(android.view.Menu menu) {
        MenuItem viewMode = menu.findItem(R.id.pm_menu_view_mode);
        if (viewMode != null) updateViewModeItem(viewMode);
    }

    /** Returns true when the item was a Project Manager item. */
    public static boolean onMenuItem(ProjectsFragment fragment, MenuItem item) {
        Activity activity = fragment.requireActivity();
        int id = item.getItemId();
        if (id == R.id.pm_menu_search_inside) {
            ProjectContentSearch.show(activity, fragment::toDesignActivity);
        } else if (id == R.id.pm_menu_filters) {
            showFilterDialog(fragment);
        } else if (id == R.id.pm_menu_view_mode) {
            setGrid(!isGrid());
            updateViewModeItem(item);
            fragment.applyViewMode();
        } else if (id == R.id.pm_menu_tags) {
            ProjectTagsUi.manage(activity, fragment::refreshProjectsList);
        } else if (id == R.id.pm_menu_templates) {
            ProjectTemplates.showTemplates(activity, fragment.getCurrentFolderId(), fragment::refreshProjectsList);
        } else if (id == R.id.pm_menu_storage) {
            ProjectCleaner.showAll(activity, (scId, name) -> ProjectCleaner.show(activity, scId, name, fragment::refreshProjectsList));
        } else if (id == R.id.pm_menu_trash) {
            ProjectTrashUi.show(fragment);
        } else if (id == R.id.pm_menu_auto_backup) {
            AutoBackup.showSettings(fragment);
        } else if (id == R.id.pm_menu_download_github) {
            ProjectSync.downloadFromGitHub(fragment);
        } else if (id == R.id.pm_menu_import_zip) {
            ProjectShare.importFromZip(fragment);
        } else if (id == R.id.pm_menu_import_url) {
            ProjectShare.importFromUrl(fragment);
        } else if (id == R.id.pm_menu_export_all) {
            ProjectBulk.exportAll(activity);
        } else {
            return false;
        }
        return true;
    }

    private static void updateViewModeItem(MenuItem viewMode) {
        boolean grid = isGrid();
        viewMode.setTitle(grid ? R.string.pm_view_list : R.string.pm_view_grid);
        viewMode.setIcon(grid ? R.drawable.ic_mtrl_list : R.drawable.ic_mtrl_grid);
    }
}
