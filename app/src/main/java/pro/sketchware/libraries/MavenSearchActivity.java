package pro.sketchware.libraries;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityMavenSearchBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Searches Maven Central and Google Maven, shows the versions and dependencies of a library and returns the
 * chosen "group:artifact:version" to the local library manager, which downloads and dexes it with its
 * dependencies.
 */
public class MavenSearchActivity extends BaseAppCompatActivity {

    public static final String RESULT_DEPENDENCY = "dependency";
    public static final String RESULT_SKIP_DEPENDENCIES = "skip_dependencies";
    public static final String RESULT_MANUAL = "manual";
    public static final String EXTRA_INSTALLED = "installed";

    private ActivityMavenSearchBinding binding;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<MavenSearch.Library> results = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private ArrayList<String> installed = new ArrayList<>();
    private int searchGeneration;
    private final Runnable debounce = this::runSearch;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMavenSearchBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ArrayList<String> names = getIntent().getStringArrayListExtra(EXTRA_INSTALLED);
        if (names != null) installed = names;
        binding.toolbar.setNavigationOnClickListener(v -> finish());
        Menu menu = binding.toolbar.getMenu();
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.maven_manual).setOnMenuItemClickListener(item -> {
            setResult(RESULT_OK, new Intent().putExtra(RESULT_MANUAL, true));
            finish();
            return true;
        });

        binding.list.setLayoutManager(new LinearLayoutManager(this));
        binding.list.setAdapter(adapter);
        binding.search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                handler.removeCallbacks(debounce);
                handler.postDelayed(debounce, 600);
            }
        });
        binding.search.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                handler.removeCallbacks(debounce);
                runSearch();
                return true;
            }
            return false;
        });
        showPopular();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    private void showPopular() {
        results.clear();
        for (String[] p : MavenSearch.POPULAR) {
            boolean google = p[0].startsWith("androidx.") || p[0].startsWith("com.google.android");
            boolean jitpack = p[2].contains("JitPack");
            MavenSearch.Library library = new MavenSearch.Library(p[0], p[1], null,
                    google ? MavenSearch.GOOGLE : jitpack ? "https://jitpack.io" : MavenSearch.CENTRAL);
            library.description = p[2];
            results.add(library);
        }
        binding.header.setText(R.string.maven_popular);
        adapter.notifyDataSetChanged();
    }

    private void runSearch() {
        String query = binding.search.getText() == null ? "" : binding.search.getText().toString().trim();
        int generation = ++searchGeneration;
        if (query.length() < 2) {
            binding.progress.setVisibility(View.INVISIBLE);
            showPopular();
            return;
        }
        /* Sketchware Arena: a pasted Gradle line / Maven <dependency> / pom.xml goes straight to the downloader */
        if (query.contains("<") || query.contains("\n") || query.contains("(") || query.contains("'") || query.contains("\"")) {
            pro.sketchware.libraries.resolver.LibraryResolver.Coord pasted = pro.sketchware.libraries.resolver.GradleText.single(query);
            if (pasted != null) {
                binding.progress.setVisibility(View.INVISIBLE);
                setResult(RESULT_OK, new Intent().putExtra(RESULT_DEPENDENCY, pasted.toString()));
                finish();
                return;
            }
        }
        binding.progress.setVisibility(View.VISIBLE);
        binding.searchLayout.setError(null);
        executor.execute(() -> {
            List<MavenSearch.Library> found;
            String error = null;
            try {
                found = MavenSearch.search(query, 40);
            } catch (Exception e) {
                found = new ArrayList<>();
                error = e.getMessage();
            }
            List<MavenSearch.Library> finalFound = found;
            String finalError = error;
            handler.post(() -> {
                if (isFinishing() || generation != searchGeneration) return;
                binding.progress.setVisibility(View.INVISIBLE);
                results.clear();
                results.addAll(finalFound);
                if (finalError != null) binding.searchLayout.setError(finalError);
                binding.header.setText(finalFound.isEmpty() ? getString(R.string.maven_no_results, query)
                        : getResources().getQuantityString(R.plurals.maven_results, finalFound.size(), finalFound.size()));
                adapter.notifyDataSetChanged();
            });
        });
    }

    private boolean isInstalled(MavenSearch.Library library) {
        String prefix = library.artifact.toLowerCase(Locale.ROOT) + "-v";
        for (String name : installed) if (name.toLowerCase(Locale.ROOT).startsWith(prefix)) return true;
        return false;
    }

    // ------------------------------------------------------------------ details

    private void showDetails(MavenSearch.Library library) {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        NestedScrollView scroll = new NestedScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(24));
        scroll.addView(box);

        TextView title = text(library.artifact, 20, true);
        box.addView(title);
        TextView coordinate = text(library.coordinate(), 13, false);
        coordinate.setTypeface(Typeface.MONOSPACE);
        coordinate.setTextIsSelectable(true);
        box.addView(coordinate);
        TextView about = text(library.description == null ? "" : library.description, 14, false);
        about.setPadding(0, dp(8), 0, 0);
        box.addView(about);
        TextView meta = text("", 12, false);
        meta.setAlpha(0.7f);
        box.addView(meta);

        MaterialButton version = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        version.setText(R.string.maven_loading_versions);
        version.setEnabled(false);
        LinearLayout.LayoutParams versionParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        versionParams.topMargin = dp(12);
        box.addView(version, versionParams);

        TextView depsTitle = text(getString(R.string.maven_dependencies), 15, true);
        depsTitle.setPadding(0, dp(12), 0, dp(4));
        box.addView(depsTitle);
        LinearProgressIndicator depsProgress = new LinearProgressIndicator(this);
        depsProgress.setIndeterminate(true);
        box.addView(depsProgress);
        TextView deps = text("", 13, false);
        deps.setTypeface(Typeface.MONOSPACE);
        box.addView(deps);

        MaterialCheckBox skip = new MaterialCheckBox(this);
        skip.setText(R.string.maven_skip_dependencies);
        box.addView(skip);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(8), 0, 0);
        MaterialButton copy = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        copy.setText(R.string.maven_copy_gradle);
        MaterialButton add = new MaterialButton(this);
        add.setText(isInstalled(library) ? R.string.maven_add_again : R.string.maven_add);
        add.setEnabled(false);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half2.setMarginStart(dp(8));
        buttons.addView(copy, half);
        buttons.addView(add, half2);
        box.addView(buttons);

        MaterialButton website = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        website.setText(R.string.maven_website);
        website.setVisibility(View.GONE);
        box.addView(website);

        sheet.setContentView(scroll);
        sheet.show();

        final String[] selected = {null};
        final int[] generation = {0};
        Runnable loadDetails = () -> {
            String v = selected[0];
            int gen = ++generation[0];
            depsProgress.setVisibility(View.VISIBLE);
            deps.setText("");
            add.setEnabled(false);
            executor.execute(() -> {
                MavenSearch.Details details = null;
                String error = null;
                try {
                    details = MavenSearch.details(library, v, true);
                } catch (Exception e) {
                    error = e.getMessage();
                }
                MavenSearch.Details d = details;
                String err = error;
                handler.post(() -> {
                    if (!sheet.isShowing() || gen != generation[0]) return;
                    depsProgress.setVisibility(View.GONE);
                    add.setEnabled(true);
                    if (d == null) {
                        deps.setText(getString(R.string.maven_pom_failed, err));
                        return;
                    }
                    if (!TextUtils.isEmpty(d.description)) about.setText(d.description);
                    else if (!TextUtils.isEmpty(d.name)) about.setText(d.name);
                    StringBuilder info = new StringBuilder();
                    info.append(d.packaging == null ? "jar" : d.packaging).append(" · ")
                            .append(library.isGoogle() ? "Google Maven" : library.repository.contains("jitpack") ? "JitPack" : "Maven Central");
                    if (!TextUtils.isEmpty(d.license)) info.append(" · ").append(d.license);
                    if (library.updated > 0) info.append(" · ").append(DateFormat.getDateInstance().format(new Date(library.updated)));
                    meta.setText(info);
                    if (!TextUtils.isEmpty(d.url) && d.url.startsWith("http")) {
                        website.setVisibility(View.VISIBLE);
                        website.setOnClickListener(x -> {
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(d.url)));
                            } catch (Exception ignored) {
                            }
                        });
                    }
                    StringBuilder sb = new StringBuilder();
                    if (d.dependencies.isEmpty()) {
                        sb.append(getString(R.string.maven_no_dependencies));
                    } else {
                        for (MavenSearch.Dependency dep : d.dependencies) sb.append("• ").append(dep).append('\n');
                        int extra = d.transitive.size() - d.dependencies.size();
                        if (extra > 0) {
                            sb.append('\n').append(getString(R.string.maven_transitive, d.transitive.size(), extra));
                            if (d.transitiveIncomplete) sb.append('+');
                        }
                    }
                    deps.setText(sb.toString().trim());
                    deps.setOnClickListener(x -> showAllDependencies(d));
                });
            });
        };

        executor.execute(() -> {
            List<String> versions;
            String error = null;
            try {
                versions = MavenSearch.versions(library);
            } catch (Exception e) {
                versions = new ArrayList<>();
                error = e.getMessage();
            }
            List<String> list = versions;
            String err = error;
            handler.post(() -> {
                if (!sheet.isShowing()) return;
                if (list.isEmpty()) {
                    version.setText(library.latestVersion != null ? library.latestVersion : getString(R.string.maven_no_versions));
                    if (library.latestVersion == null) {
                        depsProgress.setVisibility(View.GONE);
                        deps.setText(err != null ? err : getString(R.string.maven_no_versions));
                        return;
                    }
                    selected[0] = library.latestVersion;
                } else {
                    selected[0] = library.latestVersion != null && list.contains(library.latestVersion)
                            ? library.latestVersion : MavenSearch.latestStable(reverse(list));
                    version.setEnabled(true);
                    version.setOnClickListener(x -> {
                        String[] items = list.toArray(new String[0]);
                        String[] labels = new String[items.length];
                        for (int i = 0; i < items.length; i++) {
                            labels[i] = items[i] + (MavenSearch.isStable(items[i]) ? "" : "  (pre-release)");
                        }
                        new MaterialAlertDialogBuilder(this)
                                .setTitle(R.string.maven_choose_version)
                                .setItems(labels, (dd, which) -> {
                                    selected[0] = items[which];
                                    version.setText(getString(R.string.maven_version, selected[0]));
                                    loadDetails.run();
                                })
                                .show();
                    });
                }
                version.setText(getString(R.string.maven_version, selected[0]));
                loadDetails.run();
            });
        });

        copy.setOnClickListener(x -> {
            if (selected[0] == null) return;
            String line = "implementation(\"" + library.coordinate(selected[0]) + "\")";
            ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("dependency", line));
            SketchwareUtil.toast(getString(R.string.maven_copied));
        });
        add.setOnClickListener(x -> {
            if (selected[0] == null) return;
            sheet.dismiss();
            setResult(RESULT_OK, new Intent()
                    .putExtra(RESULT_DEPENDENCY, library.coordinate(selected[0]))
                    .putExtra(RESULT_SKIP_DEPENDENCIES, skip.isChecked()));
            finish();
        });
    }

    private void showAllDependencies(MavenSearch.Details d) {
        if (d.transitive.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (MavenSearch.Dependency dep : d.transitive) sb.append(dep).append('\n');
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.maven_all_dependencies, d.transitive.size()))
                .setMessage(sb.toString().trim())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private static List<String> reverse(List<String> list) {
        List<String> copy = new ArrayList<>(list);
        java.util.Collections.reverse(copy);
        return copy;
    }

    private TextView text(String value, int sp, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    // ------------------------------------------------------------------ list

    private class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout row = new LinearLayout(parent.getContext());
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TypedValue ripple = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            row.setBackgroundResource(ripple.resourceId);
            TextView title = text("", 16, true);
            TextView subtitle = text("", 13, false);
            subtitle.setTypeface(Typeface.MONOSPACE);
            subtitle.setAlpha(0.8f);
            TextView extra = text("", 12, false);
            extra.setAlpha(0.65f);
            row.addView(title);
            row.addView(subtitle);
            row.addView(extra);
            return new Holder(row, title, subtitle, extra);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            MavenSearch.Library l = results.get(position);
            holder.title.setText(l.artifact + (isInstalled(l) ? "  ✓" : ""));
            holder.subtitle.setText(l.group + (l.latestVersion != null ? " · " + l.latestVersion : ""));
            String source = l.isGoogle() ? "Google Maven" : l.repository.contains("jitpack") ? "JitPack" : "Maven Central";
            String extra = (l.description != null ? l.description + " · " : "") + source
                    + (l.packaging != null ? " · " + l.packaging : "")
                    + (l.versionCount > 0 ? " · " + getResources().getQuantityString(R.plurals.maven_versions, l.versionCount, l.versionCount) : "");
            holder.extra.setText(extra);
            holder.itemView.setOnClickListener(v -> showDetails(l));
        }

        @Override
        public int getItemCount() {
            return results.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final TextView title, subtitle, extra;

            Holder(View itemView, TextView title, TextView subtitle, TextView extra) {
                super(itemView);
                this.title = title;
                this.subtitle = subtitle;
                this.extra = extra;
            }
        }
    }

    public static Intent intent(Activity activity, ArrayList<String> installedLibraries) {
        return new Intent(activity, MavenSearchActivity.class).putStringArrayListExtra(EXTRA_INSTALLED, installedLibraries);
    }
}
