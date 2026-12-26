package com.besome.sketch.editor.logic;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.util.AttributeSet;

import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;

import a.a.a.Vs;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.PalettesSearchDialogBinding;
import pro.sketchware.utility.AnalyticsHelper;

public class PaletteSelector extends RecyclerView {

    private final Context context;

    private final String[] MainCategoriesNames = {
            Helper.getResString(R.string.block_category_var),
            Helper.getResString(R.string.block_category_list),
            Helper.getResString(R.string.block_category_control),
            Helper.getResString(R.string.block_category_operator),
            Helper.getResString(R.string.block_category_math),
            Helper.getResString(R.string.block_category_file),
            Helper.getResString(R.string.block_category_view_func),
            Helper.getResString(R.string.block_category_component_func),
            Helper.getResString(R.string.xml_strings),
            Helper.getResString(R.string.block_category_moreblock)
    };

    private final int[] MainCategoriesColors = {
            0xffee7d16, 0xffcc5b22, 0xffe1a92a,
            0xff5cb722, 0xff23b9a9, 0xffa1887f,
            0xff4a6cd4, 0xff2ca5e2, 0xff7c83db,
            0xff8a55d7
    };

    private final int[] MainCategoriesIds = {
            0, 1, 2, 3, 4, 5, 6, 7, -1, 8
    };

    private String searchValue = "";
    /**
     * When true (Kotlin projects), no block palette is listed: blocks generate Java code only.
     */
    private boolean blocksDisabled;
    private PaletteSelectorAdapter paletteAdapter;
    private List<paletteSelectorRecord> allPalettes;

    public PaletteSelector(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.context = context;
    }

    private void initialize(Vs onBlockCategorySelectListener) {
        paletteAdapter = new PaletteSelectorAdapter(this, onBlockCategorySelectListener);
        setAdapter(paletteAdapter);

        Executors.newSingleThreadExecutor().execute(() ->
                new Handler(Looper.getMainLooper()).post(this::initializePalettes)
        );
    }

    private void initializePalettes() {
        allPalettes = new ArrayList<>();

        if (blocksDisabled) {
            paletteAdapter.setPalettes(allPalettes);
            return;
        }

        for (int i = 0; i < MainCategoriesNames.length; i++) {
            allPalettes.add(new paletteSelectorRecord(MainCategoriesIds[i], MainCategoriesNames[i], MainCategoriesColors[i]));
        }

        // Sketchware Arena: the folders of the Block Manager come instead of the palettes that are in them
        java.util.Set<Integer> palettesInFolders = java.util.Collections.emptySet();
        try {
            pro.sketchware.activities.blocksmanager.BlockFoldersStore store = pro.sketchware.activities.blocksmanager.BlockBrowser.store();
            if (pro.sketchware.activities.blocksmanager.BlockBrowser.rootHasBlocks(store)) {
                String title = Helper.getResString(R.string.block_folder_my_blocks);
                if (matchesSearch(title)) {
                    allPalettes.add(new paletteSelectorRecord(pro.sketchware.activities.blocksmanager.BlockBrowser.idOf(
                            pro.sketchware.activities.blocksmanager.BlockFoldersStore.ROOT), title,
                            pro.sketchware.activities.blocksmanager.BlockBrowser.FOLDER_COLOR));
                }
            }
            for (pro.sketchware.activities.blocksmanager.BlockFoldersStore.Folder folder
                    : store.getChildren(pro.sketchware.activities.blocksmanager.BlockFoldersStore.ROOT)) {
                if (matchesSearch(folder.name)) {
                    allPalettes.add(new paletteSelectorRecord(pro.sketchware.activities.blocksmanager.BlockBrowser.idOf(folder.id),
                            "\uD83D\uDCC1 " + folder.name, pro.sketchware.activities.blocksmanager.BlockBrowser.FOLDER_COLOR));
                }
            }
            palettesInFolders = pro.sketchware.activities.blocksmanager.BlockBrowser.palettesInFolders(store,
                    pro.sketchware.activities.blocksmanager.BlockBrowser.palettes());
        } catch (Exception ignored) {
        }

        java.util.Set<Integer> hidden = palettesInFolders;
        new mod.agus.jcoderz.editor.manage.block.palette.PaletteSelector()
                .getPaletteSelector()
                .forEach(palette -> {
                    Object index = palette.get("index");
                    if (index != null && hidden.contains(Integer.parseInt(index.toString()))) return;
                    addDynamicPalette(palette);
                });

        paletteAdapter.setPalettes(allPalettes);

        if (paletteAdapter.getItemCount() > 0) {
            paletteAdapter.selectPosition(0);
        }
    }

    /** Rebuild after manager edits/deletions: old numeric palette slots must not keep stale labels. */
    public void refreshPalettes() {
        if (paletteAdapter != null) initializePalettes();
    }

    public void performClickPalette(int tag) {
        paletteAdapter.selectPaletteById(tag);
    }

    private void addDynamicPalette(HashMap<String, Object> paletteMap) {
        String text = Objects.requireNonNull(paletteMap.get("text")).toString();
        if (matchesSearch(text)) {
            int index = Integer.parseInt(Objects.requireNonNull(paletteMap.get("index")).toString());
            int color = Integer.parseInt(Objects.requireNonNull(paletteMap.get("color")).toString());
            allPalettes.add(new paletteSelectorRecord(index, text, color));
        }
    }

    public boolean matchesSearch(String title) {
        return searchValue.isEmpty() || title.toLowerCase().contains(searchValue.toLowerCase());
    }

    public void showSearchDialog() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(context);
        PalettesSearchDialogBinding binding = PalettesSearchDialogBinding.inflate(((Activity) context).getLayoutInflater());

        dialog.setTitle(R.string.search_in_palettes_dialog_title);
        dialog.setPositiveButton(R.string.search, (v1, which) -> {
            if (binding.textInputLayoutSearch.getError() == null) {
                startSearch(v1, Helper.getText(binding.edittextSearchValue).trim());
            }
            v1.dismiss();
        });
        dialog.setNegativeButton(R.string.common_word_cancel, (v1, which) -> v1.dismiss());
        if (!searchValue.isEmpty()) {
            dialog.setNeutralButton(R.string.common_word_restore, (v1, which) -> startSearch(v1, ""));
        }
        dialog.setView(binding.getRoot());
        binding.edittextSearchValue.setText(searchValue);
        binding.edittextSearchValue.addTextChangedListener(new SimpleTextWatcher(s -> validateSearch(s.toString(), binding.textInputLayoutSearch)));
        dialog.show();
    }

    private boolean canSearch(String query) {
        String trimmedQuery = query.trim().toLowerCase();
        return allPalettes.stream().anyMatch(palette -> {
            String title = palette.text().toLowerCase();
            return title.contains(trimmedQuery);
        });
    }

    private void validateSearch(String query, TextInputLayout layout) {
        layout.setError(canSearch(query) ? null : Helper.getResString(R.string.search_error_message));
    }

    private void startSearch(DialogInterface dialog, String query) {
        if (!query.isEmpty()) {
            AnalyticsHelper.logFeatureSearch(context, query, "logic_blocks");
        }
        searchValue = query;
        Executors.newSingleThreadExecutor().execute(() ->
                new Handler(Looper.getMainLooper()).post(() -> {
                    initializePalettes();
                    dialog.dismiss();
                })
        );
    }

    /**
     * Hides every palette (built-in and custom). Must be called before
     * {@link #setOnBlockCategorySelectListener(Vs)}.
     */
    public void setBlocksDisabled(boolean disabled) {
        blocksDisabled = disabled;
    }

    public void setOnBlockCategorySelectListener(Vs listener) {
        initialize(listener);
    }

    public record paletteSelectorRecord(int index, String text, int color) {
    }

    public record SimpleTextWatcher(
            java.util.function.Consumer<CharSequence> onTextChanged) implements android.text.TextWatcher {

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void afterTextChanged(Editable s) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            if (onTextChanged != null) {
                onTextChanged.accept(s);
            }
        }
    }
}
