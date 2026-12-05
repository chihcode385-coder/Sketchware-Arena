package pro.sketchware.activities.translation;

import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseExpandableListAdapter;
import android.widget.ExpandableListView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SearchView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivitySketchwareTranslationBinding;
import pro.sketchware.databinding.ItemTranslationChildBinding;
import pro.sketchware.databinding.ItemTranslationGroupBinding;
import pro.sketchware.translation.GoogleTranslator;
import pro.sketchware.translation.StringsXml;
import pro.sketchware.translation.TranslationLanguages;
import pro.sketchware.translation.TranslationOverrides;
import pro.sketchware.utility.EdgeInsets;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;

/**
 * "Sketchware translation": translate every string of Sketchware into another language, edit single
 * values, and install the result as the complete strings file used by the whole app.
 */
public class SketchwareTranslationActivity extends BaseAppCompatActivity {

    private static final String TAG = "SketchwareTranslation";
    private static final String INDEX_ASSET = "translation/strings_index.txt";

    private enum FabState {TRANSLATE, TRANSLATING, SAVE}

    private static final class Entry {
        final String name;
        final int id;
        String original;
        String value;
        boolean editedByUser;

        Entry(String name, int id) {
            this.name = name;
            this.id = id;
        }

        boolean isTranslated() {
            return value != null && !value.equals(original);
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Entry> entries = new ArrayList<>();
    private final List<Entry> visible = new ArrayList<>();
    private final StringsAdapter adapter = new StringsAdapter();

    private ActivitySketchwareTranslationBinding binding;
    private String[] sourceCodes;
    private String fromCode = "en";
    private String toCode = "ar";
    private FabState fabState = FabState.TRANSLATE;
    private boolean unsavedChanges;
    private volatile boolean cancelTranslation;
    private String filter = "";
    private boolean onlyUntranslated;
    private boolean loaded;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ActivitySketchwareTranslationBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        EdgeInsets.apply(binding.appBarLayout, binding.stringsList, binding.fab);

        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        setupMenu();

        binding.stringsList.setAdapter(adapter);
        binding.stringsList.setOnItemLongClickListener(this::onItemLongClick);
        binding.stringsList.setOnGroupExpandListener(g -> adapter.notifyDataSetChanged());
        binding.stringsList.setOnGroupCollapseListener(g -> adapter.notifyDataSetChanged());

        binding.fab.setOnClickListener(v -> onFabClicked());
        binding.fab.setEnabled(false);
        binding.swapLanguages.setOnClickListener(v -> swapLanguages());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (fabState == FabState.TRANSLATING) {
                    cancelTranslation = true;
                    return;
                }
                if (unsavedChanges) {
                    new MaterialAlertDialogBuilder(SketchwareTranslationActivity.this)
                            .setTitle(R.string.translation_discard_title)
                            .setMessage(R.string.translation_discard_message)
                            .setPositiveButton(R.string.translation_discard, (d, w) -> finish())
                            .setNegativeButton(R.string.common_word_cancel, null)
                            .show();
                } else {
                    finish();
                }
            }
        });

        loadStrings();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelTranslation = true;
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------ menu

    private void setupMenu() {
        binding.toolbar.inflateMenu(R.menu.menu_sketchware_translation);
        MenuItem searchItem = binding.toolbar.getMenu().findItem(R.id.action_search);
        SearchView searchView = (SearchView) searchItem.getActionView();
        if (searchView != null) {
            searchView.setQueryHint(getString(R.string.translation_search));
            searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
                @Override
                public boolean onQueryTextSubmit(String query) {
                    return true;
                }

                @Override
                public boolean onQueryTextChange(String newText) {
                    filter = newText == null ? "" : newText.trim().toLowerCase(Locale.ROOT);
                    applyFilter();
                    return true;
                }
            });
        }
        binding.toolbar.getMenu().findItem(R.id.action_delete_translation).setVisible(TranslationOverrides.getTranslationFile().exists());
        binding.toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_filter_untranslated) {
                onlyUntranslated = !item.isChecked();
                item.setChecked(onlyUntranslated);
                applyFilter();
                return true;
            } else if (id == R.id.action_delete_translation) {
                confirmDeleteTranslation();
                return true;
            }
            return false;
        });
    }

    private void confirmDeleteTranslation() {
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.icon_delete)
                .setTitle(R.string.translation_delete)
                .setMessage(R.string.translation_delete_message)
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    File file = TranslationOverrides.getTranslationFile();
                    if (file.exists() && !file.delete()) {
                        SketchwareUtil.toastError(getString(R.string.translation_delete_failed));
                        return;
                    }
                    unsavedChanges = false;
                    askRestart(R.string.translation_deleted);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ loading

    private void loadStrings() {
        binding.progress.setIndeterminate(true);
        binding.progress.setVisibility(View.VISIBLE);
        binding.summary.setText(R.string.translation_loading);
        executor.execute(() -> {
            List<Entry> result = new ArrayList<>();
            StringsXml.Content saved = null;
            File file = TranslationOverrides.getTranslationFile();
            if (file.isFile()) {
                try {
                    saved = StringsXml.read(file);
                } catch (IOException e) {
                    Log.w(TAG, "Couldn't read " + file, e);
                }
            }
            String savedFrom = saved == null ? null : saved.sourceLocale;
            String savedTo = saved == null ? null : saved.locale;
            String from = savedFrom != null && contains(TranslationLanguages.sourceCodes(), savedFrom) ? savedFrom : fromCode;
            Resources raw = TranslationOverrides.raw(getResources());
            for (String name : readStringNames()) {
                int id = raw.getIdentifier(name, "string", getPackageName());
                if (id == 0) continue;
                result.add(new Entry(name, id));
            }
            Resources source = sourceResources(from);
            for (Entry entry : result) {
                entry.original = safeGetString(source, entry.id);
                String savedValue = saved == null ? null : saved.strings.get(entry.name);
                entry.value = savedValue != null ? savedValue : entry.original;
            }
            String to = savedTo != null && contains(TranslationLanguages.CODES, savedTo) ? savedTo : toCode;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                fromCode = from;
                toCode = to;
                entries.clear();
                entries.addAll(result);
                loaded = true;
                binding.progress.setVisibility(View.GONE);
                binding.fab.setEnabled(true);
                setupLanguagePickers();
                applyFilter();
            });
        });
    }

    @NonNull
    private List<String> readStringNames() {
        List<String> names = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open(INDEX_ASSET), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) names.add(line);
            }
        } catch (IOException e) {
            Log.w(TAG, "No strings index, falling back to R.string", e);
        }
        if (names.isEmpty()) {
            for (Field field : R.string.class.getFields()) {
                names.add(field.getName());
            }
        }
        return names;
    }

    /** Untranslated resources in the source language (the default English strings for "en"). */
    @NonNull
    private Resources sourceResources(String from) {
        Resources raw = TranslationOverrides.raw(getResources());
        if (TranslationLanguages.AUTO.equals(from)) return raw;
        Configuration configuration = new Configuration(raw.getConfiguration());
        configuration.setLocale(Locale.forLanguageTag(TranslationLanguages.toLocaleTag(from)));
        Context context = createConfigurationContext(configuration);
        return TranslationOverrides.raw(context.getResources());
    }

    @NonNull
    private static String safeGetString(Resources resources, int id) {
        try {
            return resources.getText(id).toString();
        } catch (Resources.NotFoundException e) {
            return "";
        }
    }

    private static boolean contains(String[] array, String value) {
        for (String s : array) if (s.equals(value)) return true;
        return false;
    }

    // ------------------------------------------------------------------ languages

    private void setupLanguagePickers() {
        sourceCodes = TranslationLanguages.sourceCodes();
        String[] sourceNames = new String[sourceCodes.length];
        for (int i = 0; i < sourceCodes.length; i++) sourceNames[i] = TranslationLanguages.displayName(this, sourceCodes[i]);
        String[] targetNames = new String[TranslationLanguages.CODES.length];
        for (int i = 0; i < TranslationLanguages.CODES.length; i++) targetNames[i] = TranslationLanguages.displayName(this, TranslationLanguages.CODES[i]);

        binding.fromLanguage.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, sourceNames));
        binding.toLanguage.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, targetNames));
        binding.fromLanguage.setText(TranslationLanguages.displayName(this, fromCode), false);
        binding.toLanguage.setText(TranslationLanguages.displayName(this, toCode), false);

        binding.fromLanguage.setOnItemClickListener((parent, view, position, id) -> setFromLanguage(sourceCodes[position]));
        binding.toLanguage.setOnItemClickListener((parent, view, position, id) -> setToLanguage(TranslationLanguages.CODES[position]));
    }

    private void setFromLanguage(String code) {
        if (code.equals(fromCode)) return;
        fromCode = code;
        binding.fromLanguage.setText(TranslationLanguages.displayName(this, code), false);
        reloadOriginals();
        if (fabState == FabState.SAVE) setFabState(FabState.TRANSLATE);
    }

    private void setToLanguage(String code) {
        if (code.equals(toCode)) return;
        toCode = code;
        binding.toLanguage.setText(TranslationLanguages.displayName(this, code), false);
        if (fabState == FabState.SAVE) setFabState(FabState.TRANSLATE);
    }

    private void swapLanguages() {
        if (!loaded || fabState == FabState.TRANSLATING || TranslationLanguages.AUTO.equals(fromCode)) return;
        String oldFrom = fromCode;
        setFromLanguage(toCode);
        setToLanguage(oldFrom);
    }

    /** Re-reads the "old values" in the new source language, keeping translated/edited values. */
    private void reloadOriginals() {
        Resources source = sourceResources(fromCode);
        for (Entry entry : entries) {
            String newOriginal = safeGetString(source, entry.id);
            if (!entry.isTranslated()) entry.value = newOriginal;
            entry.original = newOriginal;
        }
        applyFilter();
    }

    // ------------------------------------------------------------------ list

    private void applyFilter() {
        for (int i = 0; i < visible.size(); i++) binding.stringsList.collapseGroup(i);
        visible.clear();
        for (Entry entry : entries) {
            if (onlyUntranslated && entry.isTranslated()) continue;
            if (!filter.isEmpty()
                    && !entry.name.toLowerCase(Locale.ROOT).contains(filter)
                    && !entry.value.toLowerCase(Locale.ROOT).contains(filter)
                    && !entry.original.toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            visible.add(entry);
        }
        adapter.notifyDataSetChanged();
        binding.emptyView.setVisibility(loaded && visible.isEmpty() ? View.VISIBLE : View.GONE);
        updateSummary();
    }

    private void updateSummary() {
        int translated = 0;
        for (Entry entry : entries) if (entry.isTranslated()) translated++;
        binding.summary.setText(getString(R.string.translation_summary, entries.size(), translated, visible.size()));
    }

    private boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        long packed = binding.stringsList.getExpandableListPosition(position);
        int type = ExpandableListView.getPackedPositionType(packed);
        if (type == ExpandableListView.PACKED_POSITION_TYPE_NULL) return false;
        int group = ExpandableListView.getPackedPositionGroup(packed);
        if (group < 0 || group >= visible.size()) return false;
        showEntryOptions(visible.get(group));
        return true;
    }

    private void showEntryOptions(Entry entry) {
        if (fabState == FabState.TRANSLATING) return;
        new OptionsBottomSheet(this)
                .setTitle(entry.name)
                .setSubtitle(entry.value)
                .addOption(R.drawable.ic_mtrl_edit, R.string.translation_edit_value, R.string.translation_edit_value_desc, () -> editEntry(entry))
                .addOption(R.drawable.ic_mtrl_history, R.string.translation_restore_old, R.string.translation_restore_old_desc, () -> {
                    entry.value = entry.original;
                    entry.editedByUser = true;
                    onEntriesChanged();
                    SketchwareUtil.toast(getString(R.string.translation_restored, entry.name));
                })
                .show();
    }

    private void editEntry(Entry entry) {
        OptionsBottomSheet.showTextInputDialog(this, entry.name, getString(R.string.translation_value_hint),
                entry.value, true, text -> {
                    String error = checkPlaceholders(entry.original, text);
                    if (error != null) return error;
                    entry.value = text;
                    entry.editedByUser = true;
                    onEntriesChanged();
                    return null;
                });
    }

    /** Makes sure format specifiers like %1$s / %d are kept, so String.format() won't crash. */
    @Nullable
    private String checkPlaceholders(String original, String value) {
        List<String> a = placeholders(original);
        List<String> b = placeholders(value);
        a.sort(null);
        b.sort(null);
        return a.equals(b) ? null : getString(R.string.translation_placeholders_error, String.join(" ", placeholders(original)));
    }

    private static List<String> placeholders(String s) {
        List<String> out = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z]").matcher(s);
        while (m.find()) out.add(m.group());
        return out;
    }

    private void onEntriesChanged() {
        unsavedChanges = true;
        setFabState(FabState.SAVE);
        adapter.notifyDataSetChanged();
        updateSummary();
    }

    // ------------------------------------------------------------------ FAB

    private void setFabState(FabState state) {
        fabState = state;
        switch (state) {
            case TRANSLATE -> {
                binding.fab.setText(R.string.translation_translate);
                binding.fab.setIconResource(R.drawable.ic_mtrl_translate);
            }
            case TRANSLATING -> {
                binding.fab.setText(R.string.translation_cancel);
                binding.fab.setIconResource(R.drawable.ic_mtrl_close);
            }
            case SAVE -> {
                binding.fab.setText(R.string.common_word_save);
                binding.fab.setIconResource(R.drawable.ic_mtrl_save);
            }
        }
        binding.fromLanguage.setEnabled(state != FabState.TRANSLATING);
        binding.toLanguage.setEnabled(state != FabState.TRANSLATING);
        binding.fromLayout.setEnabled(state != FabState.TRANSLATING);
        binding.toLayout.setEnabled(state != FabState.TRANSLATING);
    }

    private void onFabClicked() {
        if (!loaded) return;
        switch (fabState) {
            case TRANSLATE -> startTranslation();
            case TRANSLATING -> cancelTranslation = true;
            case SAVE -> save();
        }
    }

    private void startTranslation() {
        if (fromCode.equals(toCode)) {
            SketchwareUtil.toastError(getString(R.string.translation_same_language));
            return;
        }
        List<Entry> toTranslate = new ArrayList<>();
        for (Entry entry : entries) {
            if (!entry.editedByUser) toTranslate.add(entry);
        }
        if (toTranslate.isEmpty()) {
            setFabState(FabState.SAVE);
            return;
        }
        List<String> texts = new ArrayList<>(toTranslate.size());
        for (Entry entry : toTranslate) texts.add(entry.original);

        cancelTranslation = false;
        setFabState(FabState.TRANSLATING);
        binding.progress.setIndeterminate(false);
        binding.progress.setMax(texts.size());
        binding.progress.setProgressCompat(0, false);
        binding.progress.setVisibility(View.VISIBLE);
        binding.summary.setText(getString(R.string.translation_progress, 0, texts.size()));

        String from = fromCode;
        String to = toCode;
        executor.execute(() -> {
            GoogleTranslator translator = new GoogleTranslator(from, to);
            GoogleTranslator.Result result = null;
            String error = null;
            try {
                result = translator.translate(texts, (done, total) -> {
                    handler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        binding.progress.setProgressCompat(done, true);
                        binding.summary.setText(getString(R.string.translation_progress, done, total));
                    });
                    return !cancelTranslation;
                });
            } catch (IOException e) {
                error = e.getMessage();
            }
            GoogleTranslator.Result finalResult = result;
            String finalError = error;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                binding.progress.setVisibility(View.GONE);
                if (finalResult == null) {
                    setFabState(FabState.TRANSLATE);
                    updateSummary();
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.translation_failed_title)
                            .setMessage(getString(R.string.translation_failed_message, String.valueOf(finalError)))
                            .setPositiveButton(R.string.common_word_ok, null)
                            .show();
                    return;
                }
                int applied = 0;
                for (int i = 0; i < toTranslate.size(); i++) {
                    String translated = finalResult.translations[i];
                    if (translated != null) {
                        toTranslate.get(i).value = translated;
                        applied++;
                    }
                }
                unsavedChanges = applied > 0 || unsavedChanges;
                setFabState(applied > 0 || unsavedChanges ? FabState.SAVE : FabState.TRANSLATE);
                applyFilter();
                int untouched = toTranslate.size() - applied;
                if (cancelTranslation) {
                    SketchwareUtil.toast(getString(R.string.translation_cancelled, applied));
                } else if (untouched > 0) {
                    SketchwareUtil.toast(getString(R.string.translation_done_with_failures, applied, untouched));
                } else {
                    SketchwareUtil.toast(getString(R.string.translation_done, applied));
                }
            });
        });
    }

    private void save() {
        Map<String, String> all = new LinkedHashMap<>();
        for (Entry entry : entries) all.put(entry.name, entry.value);
        File file = TranslationOverrides.getTranslationFile();
        binding.fab.setEnabled(false);
        String from = fromCode;
        String to = toCode;
        executor.execute(() -> {
            String error = null;
            try {
                StringsXml.write(file, all, to, from,
                        "Sketchware translation (" + from + " -> " + to + "), " + all.size() + " strings. Generated by Sketchware Arena.");
            } catch (IOException e) {
                error = e.getMessage();
            }
            String finalError = error;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                binding.fab.setEnabled(true);
                if (finalError != null) {
                    SketchwareUtil.toastError(getString(R.string.translation_save_failed, finalError));
                    return;
                }
                unsavedChanges = false;
                binding.toolbar.getMenu().findItem(R.id.action_delete_translation).setVisible(true);
                askRestart(R.string.translation_saved);
            });
        });
    }

    private void askRestart(int messageRes) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(messageRes)
                .setMessage(getString(R.string.translation_restart_message, TranslationOverrides.getTranslationFile().getAbsolutePath()))
                .setPositiveButton(R.string.translation_restart_now, (d, w) -> restartApp())
                .setNegativeButton(R.string.translation_restart_later, null)
                .show();
    }

    private void restartApp() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (intent == null) return;
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        Runtime.getRuntime().exit(0);
    }

    // ------------------------------------------------------------------ adapter

    private class StringsAdapter extends BaseExpandableListAdapter {

        @Override
        public int getGroupCount() {
            return visible.size();
        }

        @Override
        public int getChildrenCount(int groupPosition) {
            return 1;
        }

        @Override
        public Object getGroup(int groupPosition) {
            return visible.get(groupPosition);
        }

        @Override
        public Object getChild(int groupPosition, int childPosition) {
            return visible.get(groupPosition).original;
        }

        @Override
        public long getGroupId(int groupPosition) {
            return visible.get(groupPosition).id;
        }

        @Override
        public long getChildId(int groupPosition, int childPosition) {
            return visible.get(groupPosition).id;
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }

        @Override
        public View getGroupView(int groupPosition, boolean isExpanded, View convertView, ViewGroup parent) {
            ItemTranslationGroupBinding item;
            if (convertView != null && convertView.getTag() instanceof ItemTranslationGroupBinding tag) {
                item = tag;
            } else {
                item = ItemTranslationGroupBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
                item.getRoot().setTag(item);
            }
            Entry entry = visible.get(groupPosition);
            item.name.setText(entry.name);
            item.value.setText(entry.value.isEmpty() ? "—" : entry.value);
            item.card.setBackgroundResource(isExpanded ? R.drawable.project_item_shape_top : R.drawable.project_item_shape_alone);
            item.expandIcon.setRotation(isExpanded ? 180f : 0f);

            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            int color;
            if (entry.editedByUser) {
                color = MaterialColors.getColor(item.getRoot(), com.google.android.material.R.attr.colorTertiary);
            } else if (entry.isTranslated()) {
                color = MaterialColors.getColor(item.getRoot(), com.google.android.material.R.attr.colorPrimary);
            } else {
                color = MaterialColors.getColor(item.getRoot(), com.google.android.material.R.attr.colorOutline);
            }
            dot.setColor(color);
            item.stateDot.setBackground(dot);
            return item.getRoot();
        }

        @Override
        public View getChildView(int groupPosition, int childPosition, boolean isLastChild, View convertView, ViewGroup parent) {
            ItemTranslationChildBinding item;
            if (convertView != null && convertView.getTag() instanceof ItemTranslationChildBinding tag) {
                item = tag;
            } else {
                item = ItemTranslationChildBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
                item.getRoot().setTag(item);
            }
            String original = visible.get(groupPosition).original;
            item.oldValue.setText(original.isEmpty() ? "—" : original);
            return item.getRoot();
        }

        @Override
        public boolean isChildSelectable(int groupPosition, int childPosition) {
            return true;
        }
    }
}
