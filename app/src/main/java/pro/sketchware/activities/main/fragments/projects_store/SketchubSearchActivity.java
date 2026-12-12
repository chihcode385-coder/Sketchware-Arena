package pro.sketchware.activities.main.fragments.projects_store;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.bumptech.glide.Glide;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;
import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects_store.api.ProjectModel;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubAPI;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubAccount;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubWeb;

/**
 * Sketchware Arena: search the projects of Sketchub (title and description) with filters by project type and
 * category, endless scrolling (20 projects a page) and the recent searches. Without a working API key: the
 * website's search (its first 20 results).
 */
public class SketchubSearchActivity extends BaseAppCompatActivity {

    public static final String EXTRA_QUERY = "query";
    public static final String EXTRA_CATEGORY = "category";

    private static final String PREFS = "sketchub_search";
    private static final String KEY_RECENT = "recent";
    private static final int MAX_RECENT = 12;

    /** Project types of the API: value, title. */
    private static final String[][] TYPES = {
            {"sketchware_pro", "Sketchware Pro"},
            {"sketchware_project", "Sketchware"},
            {"android_studio_project", "Android Studio"},
            {"sh_recovery", "SH Recovery"},
    };
    /** The categories if the API doesn't answer. */
    private static final String[] DEFAULT_CATEGORIES = {"Books & Reference", "Business", "Communication", "Education",
            "Entertainment", "Example & Tutorial", "Games", "Multi-Device", "Music & Audio", "Other", "Photographic",
            "Productivity", "Social", "Tools", "UI & UX", "Videography"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Gson gson = new Gson();
    private final List<ProjectModel.Project> results = new ArrayList<>();
    private SketchubAPI api;

    private TextInputLayout searchLayout;
    private EditText searchField;
    private ChipGroup typeChips;
    private Chip categoryChip;
    private LinearLayout recentBox;
    private ChipGroup recentChips;
    private TextView status;
    private LinearProgressIndicator progress;
    private RecyclerView list;
    private ResultsAdapter adapter;
    private MaterialButton retry;

    private String query = "";
    @Nullable
    private String category;
    @Nullable
    private String type;
    private int page;
    private int totalPages;
    private boolean loading;
    private boolean websiteResults;
    private int generation;
    @Nullable
    private List<String[]> categories;

    private final Runnable debouncedSearch = () -> search(false);

    public static void start(Context context, @Nullable String query, @Nullable String category) {
        Intent intent = new Intent(context, SketchubSearchActivity.class);
        if (query != null) intent.putExtra(EXTRA_QUERY, query);
        if (category != null) intent.putExtra(EXTRA_CATEGORY, category);
        context.startActivity(intent);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        api = new SketchubAPI(SketchubAccount.effectiveApiKey(this));
        setContentView(buildUi());

        String initialQuery = getIntent().getStringExtra(EXTRA_QUERY);
        category = getIntent().getStringExtra(EXTRA_CATEGORY);
        if (savedInstanceState != null) {
            initialQuery = savedInstanceState.getString(EXTRA_QUERY, initialQuery);
            category = savedInstanceState.getString(EXTRA_CATEGORY, category);
            type = savedInstanceState.getString("type");
        }
        if (initialQuery != null) {
            searchField.setText(initialQuery);
            searchField.setSelection(initialQuery.length());
        }
        query = initialQuery == null ? "" : initialQuery.trim();
        bindTypeChips();
        updateCategoryChip();
        bindRecent();
        searchField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                handler.removeCallbacks(debouncedSearch);
                if (!s.toString().trim().equals(query)) handler.postDelayed(debouncedSearch, 700);
            }
        });
        searchField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                handler.removeCallbacks(debouncedSearch);
                search(true);
                hideKeyboard();
                return true;
            }
            return false;
        });
        load(true);
        if (initialQuery == null && category == null) {
            searchField.requestFocus();
            handler.postDelayed(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(searchField, InputMethodManager.SHOW_IMPLICIT);
            }, 250);
        }
        api.getCategories(list -> {
            if (list != null && !list.isEmpty()) categories = list;
        });
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(EXTRA_QUERY, searchField.getText().toString());
        outState.putString(EXTRA_CATEGORY, category);
        outState.putString("type", type);
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private int attr(int attr) {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(attr, tv, true);
        return tv.resourceId != 0 ? getColor(tv.resourceId) : tv.data;
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(attr(com.google.android.material.R.attr.colorSurface));

        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.store_search_title);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        if (toolbar.getNavigationIcon() != null) {
            toolbar.getNavigationIcon().mutate().setTint(attr(com.google.android.material.R.attr.colorOnSurface));
        }
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        searchLayout = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        searchLayout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        float r = dp(28);
        searchLayout.setBoxCornerRadii(r, r, r, r);
        searchLayout.setHint(getString(R.string.store_search_hint));
        searchLayout.setStartIconDrawable(R.drawable.ic_mtrl_search);
        searchLayout.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT);
        searchField = new com.google.android.material.textfield.TextInputEditText(searchLayout.getContext());
        searchField.setSingleLine(true);
        searchField.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchField.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        searchLayout.addView(searchField, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.setMargins(dp(16), 0, dp(16), dp(4));
        root.addView(searchLayout, sp);

        // filters: category + project types
        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setClipToPadding(false);
        filterScroll.setPadding(dp(16), 0, dp(16), 0);
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        categoryChip = new Chip(this);
        categoryChip.setChipIconResource(R.drawable.ic_mtrl_category);
        categoryChip.setChipIconVisible(true);
        categoryChip.setCloseIconVisible(false);
        categoryChip.setOnClickListener(v -> pickCategory());
        categoryChip.setOnCloseIconClickListener(v -> {
            category = null;
            updateCategoryChip();
            load(true);
        });
        filterRow.addView(categoryChip);
        typeChips = new ChipGroup(this);
        typeChips.setSingleLine(true);
        typeChips.setSingleSelection(true);
        typeChips.setChipSpacingHorizontal(dp(8));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(dp(8));
        filterRow.addView(typeChips, tp);
        filterScroll.addView(filterRow);
        root.addView(filterScroll);

        // recent searches
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        recentBox.setPadding(dp(16), dp(4), dp(16), 0);
        LinearLayout recentHeader = new LinearLayout(this);
        recentHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView recentTitle = new TextView(this);
        recentTitle.setText(R.string.store_search_recent);
        recentTitle.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall);
        recentHeader.addView(recentTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        MaterialButton clear = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        clear.setText(R.string.store_search_clear_recent);
        clear.setOnClickListener(v -> {
            prefs().edit().remove(KEY_RECENT).apply();
            bindRecent();
        });
        recentHeader.addView(clear);
        recentBox.addView(recentHeader);
        recentChips = new ChipGroup(this);
        recentBox.addView(recentChips);
        root.addView(recentBox);

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = dp(4);
        root.addView(progress, pp);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(16), dp(8), dp(8), dp(4));
        status = new TextView(this);
        status.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge);
        status.setTextColor(attr(com.google.android.material.R.attr.colorOnSurfaceVariant));
        statusRow.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        retry = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        retry.setText(R.string.store_search_retry);
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> load(results.isEmpty()));
        statusRow.addView(retry);
        root.addView(statusRow);

        list = new RecyclerView(this);
        LinearLayoutManager lm = new LinearLayoutManager(this);
        list.setLayoutManager(lm);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(24));
        adapter = new ResultsAdapter();
        list.setAdapter(adapter);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy > 0) hideKeyboard();
                if (!loading && !websiteResults && page < totalPages && lm.findLastVisibleItemPosition() >= results.size() - 5) {
                    load(false);
                }
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private void bindTypeChips() {
        typeChips.removeAllViews();
        Chip all = typeChip(getString(R.string.store_search_all_types), null);
        typeChips.addView(all);
        for (String[] t : TYPES) typeChips.addView(typeChip(t[1], t[0]));
    }

    private Chip typeChip(String title, @Nullable String value) {
        Chip chip = new Chip(this);
        chip.setText(title);
        chip.setCheckable(true);
        chip.setCheckedIconVisible(true);
        chip.setChecked(TextUtils.equals(value, type));
        chip.setOnClickListener(v -> {
            if (TextUtils.equals(type, value)) {
                chip.setChecked(true);
                return;
            }
            type = value;
            for (int i = 0; i < typeChips.getChildCount(); i++) {
                ((Chip) typeChips.getChildAt(i)).setChecked(typeChips.getChildAt(i) == chip);
            }
            load(true);
        });
        return chip;
    }

    private void updateCategoryChip() {
        categoryChip.setText(category == null ? getString(R.string.store_search_category) : category);
        categoryChip.setCloseIconVisible(category != null);
        categoryChip.setCheckable(false);
        categoryChip.setChipBackgroundColor(category == null ? null
                : ColorStateList.valueOf(attr(com.google.android.material.R.attr.colorSecondaryContainer)));
    }

    private void pickCategory() {
        List<String> names = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        names.add(null);
        labels.add(getString(R.string.store_search_all_categories));
        if (categories != null) {
            for (String[] c : categories) {
                names.add(c[0]);
                labels.add(c[1].isEmpty() ? c[0] : c[0] + "  (" + c[1] + ")");
            }
        } else {
            names.addAll(Arrays.asList(DEFAULT_CATEGORIES));
            labels.addAll(Arrays.asList(DEFAULT_CATEGORIES));
        }
        int checked = Math.max(0, names.indexOf(category));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.store_search_category)
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    String picked = names.get(which);
                    if (TextUtils.equals(picked, category)) return;
                    category = picked;
                    updateCategoryChip();
                    load(true);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private List<String> recentSearches() {
        String saved = prefs().getString(KEY_RECENT, "");
        List<String> out = new ArrayList<>();
        for (String s : saved.split("\n")) if (!s.trim().isEmpty()) out.add(s);
        return out;
    }

    private void remember(String q) {
        q = q.trim();
        if (q.length() < 2) return;
        List<String> recent = recentSearches();
        for (int i = recent.size() - 1; i >= 0; i--) if (recent.get(i).equalsIgnoreCase(q)) recent.remove(i);
        recent.add(0, q);
        while (recent.size() > MAX_RECENT) recent.remove(recent.size() - 1);
        prefs().edit().putString(KEY_RECENT, TextUtils.join("\n", recent)).apply();
        bindRecent();
    }

    private void bindRecent() {
        recentChips.removeAllViews();
        List<String> recent = recentSearches();
        for (String q : recent) {
            Chip chip = new Chip(this);
            chip.setText(q);
            chip.setChipIconResource(R.drawable.ic_mtrl_history);
            chip.setChipIconVisible(true);
            chip.setOnClickListener(v -> {
                searchField.setText(q);
                searchField.setSelection(q.length());
                handler.removeCallbacks(debouncedSearch);
                search(true);
                hideKeyboard();
            });
            chip.setOnLongClickListener(v -> {
                List<String> all = recentSearches();
                all.remove(q);
                prefs().edit().putString(KEY_RECENT, TextUtils.join("\n", all)).apply();
                bindRecent();
                return true;
            });
            recentChips.addView(chip);
        }
        recentBox.setVisibility(recent.isEmpty() || !query.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && searchField != null) imm.hideSoftInputFromWindow(searchField.getWindowToken(), 0);
    }

    // ------------------------------------------------------------------ loading

    private void search(boolean rememberIt) {
        String q = searchField.getText().toString().trim();
        if (rememberIt) remember(q);
        if (q.equals(query) && !results.isEmpty() && !rememberIt) return;
        query = q;
        bindRecent();
        load(true);
    }

    private void load(boolean reset) {
        int my = ++generation;
        if (reset) {
            page = 0;
            totalPages = 1;
            websiteResults = false;
            results.clear();
            adapter.notifyDataSetChanged();
            list.scrollToPosition(0);
        }
        loading = true;
        retry.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        status.setText(R.string.store_search_loading);
        int nextPage = page + 1;
        if (!api.hasKey()) {
            searchWebsite(my);
            return;
        }
        api.searchProjects(query, category, type, nextPage, model -> {
            if (my != generation || isFinishing() || isDestroyed()) return;
            if (model == null) {
                // the API didn't answer (or the key isn't accepted): the website's search for the first page
                if (nextPage == 1 && !query.isEmpty() && category == null && type == null) {
                    searchWebsite(my);
                } else {
                    failed();
                }
                return;
            }
            loading = false;
            progress.setVisibility(View.INVISIBLE);
            page = nextPage;
            try {
                totalPages = Integer.parseInt(model.getTotalPages() == null ? "1" : model.getTotalPages().trim());
            } catch (NumberFormatException e) {
                totalPages = model.getProjects().size() >= 20 ? page + 1 : page;
            }
            int start = results.size();
            for (ProjectModel.Project p : model.getProjects()) {
                if (p != null && !contains(p.getId())) results.add(p);
            }
            adapter.notifyItemRangeInserted(start, results.size() - start);
            updateStatus();
        });
    }

    private boolean contains(String id) {
        for (ProjectModel.Project p : results) if (TextUtils.equals(p.getId(), id)) return true;
        return false;
    }

    private void searchWebsite(int my) {
        if (query.isEmpty()) {
            loading = false;
            progress.setVisibility(View.INVISIBLE);
            status.setText(R.string.store_search_type_to_search);
            return;
        }
        String q = query;
        new Thread(() -> {
            List<ProjectModel.Project> found;
            try {
                found = SketchubWeb.search(q);
            } catch (Exception e) {
                found = null;
            }
            List<ProjectModel.Project> result = found;
            handler.post(() -> {
                if (my != generation || isFinishing() || isDestroyed()) return;
                if (result == null) {
                    failed();
                    return;
                }
                loading = false;
                websiteResults = true;
                progress.setVisibility(View.INVISIBLE);
                page = 1;
                totalPages = 1;
                results.clear();
                results.addAll(result);
                adapter.notifyDataSetChanged();
                updateStatus();
            });
        }).start();
    }

    private void failed() {
        loading = false;
        progress.setVisibility(View.INVISIBLE);
        status.setText(R.string.store_search_failed);
        retry.setVisibility(View.VISIBLE);
    }

    private void updateStatus() {
        if (results.isEmpty()) {
            status.setText(query.isEmpty() ? getString(R.string.store_search_nothing_filters)
                    : getString(R.string.store_search_nothing, query));
        } else if (query.isEmpty()) {
            status.setText(category == null && type == null ? getString(R.string.store_search_latest)
                    : getString(R.string.store_search_filtered, results.size()));
        } else if (websiteResults) {
            status.setText(getString(R.string.store_search_results_website, results.size(), query));
        } else {
            status.setText(page < totalPages
                    ? getString(R.string.store_search_results_more, query, totalPages * 20)
                    : getString(R.string.store_search_results, results.size(), query));
        }
    }

    private void open(ProjectModel.Project project) {
        if (!query.isEmpty()) remember(query);
        Bundle bundle = new Bundle();
        bundle.putString("project_json", gson.toJson(project));
        Intent intent = new Intent(this, ProjectPreviewActivity.class);
        intent.putExtras(bundle);
        startActivity(intent);
    }

    private static String typeTitle(@Nullable String value) {
        if (value == null) return "";
        for (String[] t : TYPES) if (t[0].equals(value)) return t[1];
        return value.replace('_', ' ');
    }

    private static boolean empty(@Nullable String s) {
        return s == null || s.trim().isEmpty();
    }

    // ------------------------------------------------------------------ list

    private final class ResultsAdapter extends RecyclerView.Adapter<ResultsAdapter.Holder> {

        final class Holder extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView title;
            final TextView subtitle;
            final TextView stats;

            Holder(View v, ImageView icon, TextView title, TextView subtitle, TextView stats) {
                super(v);
                this.icon = icon;
                this.title = title;
                this.subtitle = subtitle;
                this.stats = stats;
            }
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout row = new LinearLayout(parent.getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            TypedValue ripple = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            row.setBackgroundResource(ripple.resourceId);
            row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            MaterialCardView card = new MaterialCardView(parent.getContext());
            card.setRadius(dp(14));
            card.setStrokeWidth(dp(0.5f));
            card.setStrokeColor(attr(com.google.android.material.R.attr.colorSurfaceContainerHighest));
            card.setCardElevation(0);
            ImageView icon = new ImageView(parent.getContext());
            icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(icon, new FrameLayout.LayoutParams(dp(56), dp(56)));
            row.addView(card);

            LinearLayout texts = new LinearLayout(parent.getContext());
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(parent.getContext());
            title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(title);
            TextView subtitle = new TextView(parent.getContext());
            subtitle.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
            subtitle.setTextColor(attr(com.google.android.material.R.attr.colorOnSurfaceVariant));
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(subtitle);
            TextView stats = new TextView(parent.getContext());
            stats.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelSmall);
            stats.setTextColor(attr(com.google.android.material.R.attr.colorOnSurfaceVariant));
            stats.setTypeface(stats.getTypeface(), Typeface.BOLD);
            stats.setSingleLine(true);
            stats.setPadding(0, dp(2), 0, 0);
            texts.addView(stats);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMarginStart(dp(14));
            row.addView(texts, lp);
            return new Holder(row, icon, title, subtitle, stats);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            ProjectModel.Project p = results.get(position);
            String title = empty(p.getTitle()) ? "#" + p.getId() : p.getTitle();
            if ("1".equals(p.getIsVerified())) title += " ✓";
            h.title.setText(title);
            List<String> sub = new ArrayList<>();
            if (!empty(p.getUserName())) sub.add(p.getUserName());
            if (!empty(p.getCategory())) sub.add(p.getCategory());
            if (!empty(p.getProjectType())) sub.add(typeTitle(p.getProjectType()));
            h.subtitle.setText(TextUtils.join(" · ", sub));
            h.subtitle.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);
            List<String> stats = new ArrayList<>();
            stats.add("♥ " + (empty(p.getLikes()) ? "0" : p.getLikes().trim()));
            if (!empty(p.getDownloads())) stats.add("⬇ " + p.getDownloads().trim());
            if (!empty(p.getComments())) stats.add("💬 " + p.getComments().trim());
            if (!empty(p.getProjectSize())) stats.add(p.getProjectSize().trim());
            h.stats.setText(TextUtils.join("   ", stats));
            Glide.with(h.icon).load(p.getIcon()).placeholder(R.drawable.default_image).error(R.drawable.default_image).into(h.icon);
            h.itemView.setOnClickListener(v -> open(p));
        }

        @Override
        public int getItemCount() {
            return results.size();
        }
    }
}
