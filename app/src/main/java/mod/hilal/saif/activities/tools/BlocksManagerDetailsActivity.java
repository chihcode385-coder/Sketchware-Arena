package mod.hilal.saif.activities.tools;

import static pro.sketchware.utility.GsonUtils.getGson;

import android.animation.ObjectAnimator;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.os.Bundle;
import android.os.Parcelable;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.appcompat.widget.Toolbar;
import androidx.cardview.widget.CardView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.gson.JsonParseException;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicInteger;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.activities.blocksmanager.BlockAiActions;
import pro.sketchware.activities.blocksmanager.BlockFoldersStore;
import pro.sketchware.activities.blocksmanager.BlockLanguages;
import pro.sketchware.activities.blocksmanager.MoveToBlockFolderSheet;
import pro.sketchware.databinding.ActivityBlocksManagerDetailsBinding;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.SketchwarePaths;

public class BlocksManagerDetailsActivity extends BaseAppCompatActivity {

    private static final String BLOCK_EXPORT_PATH = new File(SketchwarePaths.getRoot(), "resources/block/export/").getAbsolutePath();

    private final ArrayList<HashMap<String, Object>> filtered_list = new ArrayList<>();
    private final ArrayList<Integer> reference_list = new ArrayList<>();
    private ArrayList<HashMap<String, Object>> all_blocks_list = new ArrayList<>();
    private String blocks_path = "";
    private String mode = "normal";
    private ArrayList<HashMap<String, Object>> pallet_list = new ArrayList<>();
    private String pallet_path = "";
    private int palette = 0;
    /** Sketchware Arena: palette -2 lists the blocks that are directly in this folder (no palette). */
    private String directFolder = BlockFoldersStore.ROOT;
    private BlockFoldersStore folderStore;
    private Parcelable listViewSavedState;

    private Toolbar toolbar;
    private ListView block_list;
    private LinearLayout background;
    private FloatingActionButton fab_button;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ActivityBlocksManagerDetailsBinding binding = ActivityBlocksManagerDetailsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        background = binding.background;
        block_list = binding.blockList;
        fab_button = binding.fabButton;

        initialize();
        _receive_intents();
    }

    private void initialize() {

        toolbar = (Toolbar) getLayoutInflater().inflate(R.layout.toolbar_improved, background, false);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayShowTitleEnabled(true);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        toolbar.setNavigationOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        background.addView(toolbar, 0);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (mode.equals("editor")) {
                    mode = "normal";
                    Parcelable savedState = block_list.onSaveInstanceState();
                    block_list.setAdapter(new Adapter(filtered_list));
                    ((BaseAdapter) block_list.getAdapter()).notifyDataSetChanged();
                    block_list.onRestoreInstanceState(savedState);
                    fabButtonVisibility(true);
                    onCreateOptionsMenu(toolbar.getMenu());
                } else {
                    finish();
                }
            }
        });

        fab_button.setOnClickListener(v -> {
            if (isDirect()) {
                Intent intent = new Intent(getApplicationContext(), BlocksManagerCreatorActivity.class);
                intent.putExtra("mode", "add");
                intent.putExtra("color", BlockLanguages.DEFAULT_COLOR);
                intent.putExtra("path", blocks_path);
                intent.putExtra("pallet", BlockLanguages.DIRECT_PALETTE_VALUE);
                intent.putExtra("folder", directFolder);
                intent.putExtra("language", lastLanguage());
                startActivity(intent);
                return;
            }
            Object paletteColor = pallet_list.get(palette - 9).get("color");
            if (paletteColor instanceof String) {
                Intent intent = new Intent(getApplicationContext(), BlocksManagerCreatorActivity.class);
                intent.putExtra("mode", "add");
                intent.putExtra("color", (String) paletteColor);
                intent.putExtra("path", blocks_path);
                intent.putExtra("pallet", String.valueOf(palette));
                startActivity(intent);
            } else {
                SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_palette_color, palette - 9));
            }
        });
    }

    public void openFileExplorerImport() {
        FilePickerOptions options = new FilePickerOptions();
        options.setExtensions(new String[]{"json"});
        options.setTitle(getString(R.string.blocks_manager_select_json_file));

        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFileSelected(File file) {
                if (FileUtil.readFile(file.getAbsolutePath()).isEmpty()) {
                    SketchwareUtil.toastError(getString(R.string.blocks_manager_selected_file_empty));
                } else if (FileUtil.readFile(file.getAbsolutePath()).equals("[]")) {
                    SketchwareUtil.toastError(getString(R.string.blocks_manager_selected_file_empty));
                } else {
                    try {
                        ArrayList<HashMap<String, Object>> readMap = getGson().fromJson(FileUtil.readFile(file.getAbsolutePath()), Helper.TYPE_MAP_LIST);
                        _importBlocks(readMap);
                    } catch (JsonParseException e) {
                        SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_json_file));
                    }
                }
            }
        };

        FilePickerDialogFragment dialog = new FilePickerDialogFragment(options, callback);

        dialog.show(getSupportFragmentManager(), "filePickerDialog");
    }

    @Override
    public void onStop() {
        super.onStop();
        listViewSavedState = block_list.onSaveInstanceState();
    }

    @Override
    public void onStart() {
        super.onStart();
        if (listViewSavedState != null) {
            block_list.onRestoreInstanceState(listViewSavedState);
            _refreshLists();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.clear();
        if (Integer.parseInt(getIntent().getStringExtra("position")) != -1) {
            if (mode.equals("normal")) {
                menu.add(Menu.NONE, Menu.NONE, Menu.NONE, R.string.blocks_manager_swap).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_swap_vertical)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                menu.add(Menu.NONE, Menu.NONE, Menu.NONE, R.string.common_word_import);
                menu.add(Menu.NONE, Menu.NONE, Menu.NONE, R.string.common_word_export);
            } else {
                menu.add(Menu.NONE, Menu.NONE, Menu.NONE, R.string.blocks_manager_swap).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_save)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            }
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem menuItem) {
        String title = menuItem.getTitle().toString();
        if (title.equals(getString(R.string.blocks_manager_swap))) {
                if (mode.equals("normal")) {
                    mode = "editor";
                    fabButtonVisibility(false);
                } else {
                    mode = "normal";
                    fabButtonVisibility(true);
                }
                Parcelable savedInstanceState = block_list.onSaveInstanceState();
                block_list.setAdapter(new Adapter(filtered_list));
                ((BaseAdapter) block_list.getAdapter()).notifyDataSetChanged();
                block_list.onRestoreInstanceState(savedInstanceState);
                onCreateOptionsMenu(toolbar.getMenu());
        } else if (title.equals(getString(R.string.common_word_import))) {
                openFileExplorerImport();
        } else if (title.equals(getString(R.string.common_word_export))) {
                Object paletteName = isDirect() ? folderTitle() : pallet_list.get(palette - 9).get("name");
                if (paletteName instanceof String) {
                    String paletteString = (String) paletteName;
                    // Palette names are only checked for non-emptiness at creation. Encode
                    // reversibly: distinct names stay distinct files, while separators can't
                    // enable path traversal ("\\s" is the escaped form of "/", "\\" of "\").
                    String safeName = paletteString.replace("\\", "\\\\").replace("/", "\\s");
                    String exportTo = new File(BLOCK_EXPORT_PATH, safeName + ".json").getAbsolutePath();
                    FileUtil.writeFile(exportTo, getGson().toJson(filtered_list));
                    SketchwareUtil.toast(getString(R.string.blocks_manager_exported_blocks_to, exportTo), Toast.LENGTH_LONG);
                } else {
                    SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_palette_name, palette - 9));
                }
        } else {
                return false;
        }
        return super.onOptionsItemSelected(menuItem);
    }

    private void _receive_intents() {
        palette = Integer.parseInt(getIntent().getStringExtra("position"));
        pallet_path = getIntent().getStringExtra("dirP");
        blocks_path = getIntent().getStringExtra("dirB");
        try {
            folderStore = new BlockFoldersStore(pallet_path);
        } catch (Exception e) {
            folderStore = null;
        }
        String folder = getIntent().getStringExtra("folder");
        directFolder = folder == null || folderStore == null || !folderStore.exists(folder) ? BlockFoldersStore.ROOT : folder;
        _refreshLists();
        if (isDirect()) {
            getSupportActionBar().setTitle(R.string.block_folder_blocks_title);
            getSupportActionBar().setSubtitle(folderTitle());
        } else if (palette == -1) {
            getSupportActionBar().setTitle(R.string.blocks_manager_recycle_bin_title);
            fab_button.setVisibility(View.GONE);
        } else {
            Object paletteName = pallet_list.get(palette - 9).get("name");

            if (paletteName instanceof String) {
                getSupportActionBar().setTitle(R.string.common_word_manage_block);
                getSupportActionBar().setSubtitle((String) paletteName);
            }
        }
    }

    private void _refreshLists() {
        filtered_list.clear();
        reference_list.clear();
        String paletteFileContent = FileUtil.readFile(pallet_path);
        String blocksFileContent = FileUtil.readFile(blocks_path);
        if (paletteFileContent.isEmpty()) {
            FileUtil.writeFile(pallet_path, "[]");
            paletteFileContent = "[]";
        }
        if (blocksFileContent.isEmpty()) {
            FileUtil.writeFile(blocks_path, "[]");
            blocksFileContent = "[]";
        }

        parseLists:
        {
            try {
                pallet_list = getGson().fromJson(paletteFileContent, Helper.TYPE_MAP_LIST);

                if (pallet_list != null) {
                    break parseLists;
                }
                // fall-through to shared error handling
            } catch (JsonParseException e) {
                // fall-through to shared error handling
            }

            SketchwareUtil.showFailedToParseJsonDialog(this, new File(pallet_path), "Custom Block Palettes", v -> _refreshLists());
            pallet_list = new ArrayList<>();
        }

        parseBlocks:
        {
            try {
                all_blocks_list = getGson().fromJson(blocksFileContent, Helper.TYPE_MAP_LIST);

                if (all_blocks_list != null) {
                    break parseBlocks;
                }
                // fall-through to shared error handling
            } catch (JsonParseException e) {
                // fall-through to shared error handling
            }

            SketchwareUtil.showFailedToParseJsonDialog(this, new File(blocks_path), "Custom Blocks", v -> _refreshLists());
            all_blocks_list = new ArrayList<>();
        }

        for (int i = 0; i < all_blocks_list.size(); i++) {
            HashMap<String, Object> block = all_blocks_list.get(i);

            Object blockPalette = block.get("palette");
            if (blockPalette instanceof String) {
                try {
                    if (Integer.parseInt(((String) blockPalette).trim()) == palette
                            && (!isDirect() || directFolder.equals(BlockLanguages.folderOf(block, folderStore)))) {
                        reference_list.add(i);
                        filtered_list.add(block);
                    }
                } catch (NumberFormatException e) {
                    SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_palette_entry_in_block, i + 1));
                }
            }
        }
        Parcelable onSaveInstanceState = block_list.onSaveInstanceState();
        block_list.setAdapter(new Adapter(filtered_list));
        ((BaseAdapter) block_list.getAdapter()).notifyDataSetChanged();
        block_list.onRestoreInstanceState(onSaveInstanceState);
    }

    private void _swapitems(int sourcePosition, int targetPosition) {
        Collections.swap(all_blocks_list, sourcePosition, targetPosition);
        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
        _refreshLists();
    }

    private boolean isDirect() {
        return palette == BlockLanguages.DIRECT_PALETTE;
    }

    private String folderTitle() {
        if (BlockFoldersStore.isRoot(directFolder) || folderStore == null) return getString(R.string.block_folders_root);
        return android.text.TextUtils.join(" / ", folderStore.getPathNames(directFolder));
    }

    /** New blocks of a folder get the language of its last block. */
    private String lastLanguage() {
        return filtered_list.isEmpty() ? BlockLanguages.JAVA : BlockLanguages.of(filtered_list.get(filtered_list.size() - 1));
    }

    /** The color new/edited blocks start with: the palette's, or the default color for blocks in folders. */
    private Object paletteColorValue() {
        if (isDirect() || palette - 9 < 0 || palette - 9 >= pallet_list.size()) return BlockLanguages.DEFAULT_COLOR;
        return pallet_list.get(palette - 9).get("color");
    }

    private void _moveToFolder(int position) {
        if (folderStore == null) return;
        HashMap<String, Object> block = all_blocks_list.get(position);
        new MoveToBlockFolderSheet(this, folderStore, getString(R.string.block_folder_move_block),
                String.valueOf(block.get("name")), isDirect() ? directFolder : "*none*", null, null,
                target -> {
                    block.put("palette", BlockLanguages.DIRECT_PALETTE_VALUE);
                    BlockLanguages.setFolder(block, target);
                    FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                    _refreshLists();
                }).show();
    }

    private void _showItemPopup(View view, int position) {
        if (palette == -1) {
            PopupMenu popupMenu = new PopupMenu(this, view);
            Menu menu = popupMenu.getMenu();
            menu.add(R.string.blocks_manager_delete_permanently);
            menu.add(R.string.common_word_restore);
            popupMenu.setOnMenuItemClickListener(item -> {
                String itemTitle = item.getTitle().toString();
                if (itemTitle.equals(getString(R.string.blocks_manager_delete_permanently))) {
                        _deleteBlock(position);
                } else if (itemTitle.equals(getString(R.string.common_word_restore))) {
                        _changePallette(position);
                } else {
                        return false;
                }
                return true;
            });
            popupMenu.show();
            return;
        }
        HashMap<String, Object> block = all_blocks_list.get(position);
        String blockName = String.valueOf(block.get("name"));
        OptionsBottomSheet sheet = new OptionsBottomSheet(this)
                .setTitle(blockName)
                .setSubtitle(String.valueOf(block.get("spec")));
        sheet.addOption(R.drawable.ic_mtrl_ai, getString(R.string.block_ai_modify), getString(R.string.block_ai_modify_desc),
                () -> BlockAiActions.modify(this, blocks_path, block));
        sheet.addOption(R.drawable.ic_mtrl_bug_report, getString(R.string.block_ai_report), getString(R.string.block_ai_report_desc),
                () -> BlockAiActions.fixError(this, blocks_path, block));
        sheet.addOption(R.drawable.ic_mtrl_science, getString(R.string.block_ai_test), getString(R.string.block_ai_test_desc),
                () -> BlockAiActions.test(this, blocks_path, block));
        /* Sketchware Arena: translate the block into another language, saved inside the block */
        sheet.addOption(R.drawable.ic_mtrl_code, getString(R.string.block_translate), pro.sketchware.activities.blocksmanager.BlockTranslator.describe(this, block),
                () -> pro.sketchware.activities.blocksmanager.BlockTranslator.start(this, blocks_path, block, () -> {
                    FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                    _refreshLists();
                }));
        sheet.addOption(R.drawable.ic_mtrl_add, getString(R.string.blocks_manager_insert_above), null, () -> {
            Object paletteColor = paletteColorValue();
            if (paletteColor instanceof String) {
                Intent intent = new Intent(getApplicationContext(), BlocksManagerCreatorActivity.class);
                intent.putExtra("mode", "insert");
                intent.putExtra("path", blocks_path);
                intent.putExtra("color", (String) paletteColor);
                intent.putExtra("pos", String.valueOf(position));
                if (isDirect()) {
                    intent.putExtra("pallet", BlockLanguages.DIRECT_PALETTE_VALUE);
                    intent.putExtra("folder", directFolder);
                    intent.putExtra("language", BlockLanguages.of(block));
                }
                startActivity(intent);
            } else {
                SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_palette_color, palette - 9));
            }
        });
        sheet.addOption(R.drawable.ic_mtrl_checklist, getString(R.string.common_word_duplicate), null, () -> _duplicateBlock(position));
        if (!isDirect()) {
            sheet.addOption(R.drawable.ic_mtrl_palette, getString(R.string.blocks_manager_move_to_palette), null, () -> _changePallette(position));
        }
        sheet.addOption(R.drawable.ic_mtrl_drive_file_move, getString(R.string.block_folder_move_block), null, () -> _moveToFolder(position));
        sheet.addOption(R.drawable.ic_mtrl_delete, getString(R.string.common_word_delete), null, () -> new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.blocks_manager_delete_block_title)
                .setMessage(R.string.blocks_manager_delete_block_message)
                .setPositiveButton(R.string.common_word_recycle_bin, (dialog, which) -> _moveToRecycleBin(position))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setNeutralButton(R.string.blocks_manager_delete_permanently, (dialog, which) -> _deleteBlock(position))
                .show());
        sheet.show();
    }

    private void _duplicateBlock(int position) {
        HashMap<String, Object> block = new HashMap<>(all_blocks_list.get(position));
        Object blockName = block.get("name");

        if (blockName instanceof String) {
            if (((String) blockName).matches("(?s).*_copy[0-9][0-9]")) {
                block.put("name", ((String) blockName).replaceAll("_copy[0-9][0-9]", "_copy" + SketchwareUtil.getRandom(11, 99)));
            } else {
                block.put("name", blockName + "_copy" + SketchwareUtil.getRandom(11, 99));
            }
        }
        all_blocks_list.add(position + 1, block);
        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
        _refreshLists();
    }

    private void _deleteBlock(int position) {
        all_blocks_list.remove(position);
        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
        _refreshLists();
    }

    private void _moveToRecycleBin(int position) {
        all_blocks_list.get(position).put("palette", "-1");
        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
        _refreshLists();
    }

    private void _changePallette(int position) {
        ArrayList<String> paletteNames = new ArrayList<>();
        for (int j = 0, pallet_listSize = pallet_list.size(); j < pallet_listSize; j++) {
            HashMap<String, Object> palette = pallet_list.get(j);
            Object name = palette.get("name");

            if (name instanceof String) {
                paletteNames.add((String) name);
            } else {
                SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_custom_block_palette_name, j + 1));
            }
        }

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setNegativeButton(R.string.common_word_cancel, null);
        if (palette == -1) {
            AtomicInteger restoreToChoice = new AtomicInteger(-1);
            // Sketchware Arena: blocks can also go back to a folder (without a palette)
            HashMap<String, Object> restored = all_blocks_list.get(position);
            String restoreFolder = BlockLanguages.folderOf(restored, folderStore);
            paletteNames.add(0, "\uD83D\uDCC1 " + (BlockFoldersStore.isRoot(restoreFolder) || folderStore == null
                    ? getString(R.string.block_folders_root)
                    : android.text.TextUtils.join(" / ", folderStore.getPathNames(restoreFolder))));
            builder.setTitle(R.string.common_word_restore_to)
                    .setSingleChoiceItems(paletteNames.toArray(new String[0]), -1, (dialog, which) -> restoreToChoice.set(which))
                    .setPositiveButton(R.string.common_word_restore, (dialog, which) -> {
                        if (restoreToChoice.get() == 0) {
                            restored.put("palette", BlockLanguages.DIRECT_PALETTE_VALUE);
                            BlockLanguages.setFolder(restored, restoreFolder);
                            Collections.swap(all_blocks_list, position, all_blocks_list.size() - 1);
                            FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                            _refreshLists();
                        } else if (restoreToChoice.get() > 0) {
                            all_blocks_list.get(position).put("palette", String.valueOf(restoreToChoice.get() - 1 + 9));
                            Collections.swap(all_blocks_list, position, all_blocks_list.size() - 1);
                            FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                            _refreshLists();
                        }
                    });
        } else {
            AtomicInteger moveToChoice = new AtomicInteger(palette - 9);
            builder.setTitle(R.string.common_word_move_to)
                    .setSingleChoiceItems(paletteNames.toArray(new String[0]), palette - 9, (dialog, which) -> moveToChoice.set(which))
                    .setPositiveButton(R.string.blocks_manager_move, (dialog, which) -> {
                        all_blocks_list.get(position).put("palette", String.valueOf(moveToChoice.get() + 9));
                        Collections.swap(all_blocks_list, position, all_blocks_list.size() - 1);
                        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                        _refreshLists();
                    });
        }
        builder.show();
    }

    /** @return import toast text: duplicate skips are counted only among selected blocks. */
    private static String importResultMessage(int[] result) {
        int added = result[0];
        int skipped = result[1];
        return skipped == 0 ? "Imported successfully"
                : added + " imported, " + skipped + " skipped (name already exists)";
    }

    /**
     * Appends the selected imported blocks to {@link #all_blocks_list}, skipping any whose
     * name already exists - block lookup is first-match-by-name, so duplicates silently
     * shadowed the user's own definition. @return {{added, duplicateSkipped}}.
     */
    private int[] appendNonDuplicateBlocks(ArrayList<HashMap<String, Object>> blocks, java.util.function.IntPredicate selector) {
        java.util.HashSet<String> existingNames = new java.util.HashSet<>();
        for (HashMap<String, Object> block : all_blocks_list) {
            Object name = block.get("name");
            if (name instanceof String) {
                existingNames.add((String) name);
            }
        }
        int added = 0;
        int duplicateSkipped = 0;
        for (int i = 0; i < blocks.size(); i++) {
            if (selector.test(i)) {
                HashMap<String, Object> map = blocks.get(i);
                Object name = map.get("name");
                if (name instanceof String && existingNames.contains(name)) {
                    duplicateSkipped++;
                    continue;
                }
                map.put("palette", String.valueOf(palette));
                if (isDirect()) BlockLanguages.setFolder(map, directFolder);
                all_blocks_list.add(map);
                if (name instanceof String) {
                    existingNames.add((String) name);
                }
                added++;
            }
        }
        return new int[]{added, duplicateSkipped};
    }

    private void _importBlocks(ArrayList<HashMap<String, Object>> blocks) {
        try {
            ArrayList<String> names = new ArrayList<>();
            ArrayList<Integer> validIndices = new ArrayList<>();
            ArrayList<Integer> toAdd = new ArrayList<>();
            for (int i = 0; i < blocks.size(); i++) {
                Object blockName = blocks.get(i).get("name");

                if (blockName instanceof String) {
                    names.add((String) blockName);
                    validIndices.add(i);
                } else {
                    SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_import_block_name, i + 1));
                }
            }
            MaterialAlertDialogBuilder import_dialog = new MaterialAlertDialogBuilder(this);
            import_dialog.setTitle(R.string.common_word_import_blocks)
                    .setMultiChoiceItems(names.toArray(new CharSequence[0]), null, (dialog, which, isChecked) -> {
                        Integer blockIndex = validIndices.get(which);
                        if (isChecked) {
                            toAdd.add(blockIndex);
                        } else {
                            toAdd.remove(blockIndex);
                        }
                    })
                    .setPositiveButton(R.string.common_word_import, (dialog, which) -> {
                        int[] result = appendNonDuplicateBlocks(blocks, toAdd::contains);
                        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                        _refreshLists();
                        SketchwareUtil.toast(importResultMessage(result));
                    })
                    .setNegativeButton(R.string.blocks_manager_reverse, (dialog, which) -> {
                        int[] result = appendNonDuplicateBlocks(blocks, i -> validIndices.contains(i) && !toAdd.contains(i));
                        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                        _refreshLists();
                        SketchwareUtil.toast(importResultMessage(result));
                    })
                    .setNeutralButton(R.string.blocks_manager_all, (dialog, which) -> {
                        int[] result = appendNonDuplicateBlocks(blocks, validIndices::contains);
                        FileUtil.writeFile(blocks_path, getGson().toJson(all_blocks_list));
                        _refreshLists();
                        SketchwareUtil.toast(importResultMessage(result));
                    })
                    .show();
        } catch (Exception e) {
            SketchwareUtil.toastError(getString(R.string.blocks_manager_error_occurred_bracket, e.getMessage()));
        }
    }

    private void fabButtonVisibility(boolean visible) {
        if (visible) {
            ObjectAnimator.ofFloat(fab_button, "translationX", fab_button.getTranslationX(), -50.0f, 0.0f).setDuration(400L).start();
        } else {
            ObjectAnimator.ofFloat(fab_button, "translationX", fab_button.getTranslationX(), -50.0f, 250.0f).setDuration(400L).start();
        }
    }

    private class Adapter extends BaseAdapter {

        private final ArrayList<HashMap<String, Object>> blocks;

        public Adapter(ArrayList<HashMap<String, Object>> data) {
            blocks = data;
        }

        @Override
        public int getCount() {
            return blocks.size();
        }

        @Override
        public HashMap<String, Object> getItem(int position) {
            return blocks.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = getLayoutInflater().inflate(R.layout.block_customview, parent, false);
            }

            HashMap<String, Object> block = blocks.get(position);

            LinearLayout background = convertView.findViewById(R.id.background);
            TextView name = convertView.findViewById(R.id.name);
            TextView spec = convertView.findViewById(R.id.spec);
            CardView upLayout = convertView.findViewById(R.id.up_layout);
            CardView downLayout = convertView.findViewById(R.id.down_layout);
            LinearLayout down = convertView.findViewById(R.id.down);
            LinearLayout up = convertView.findViewById(R.id.up);

            if (mode.equals("normal")) {
                downLayout.setVisibility(View.GONE);
                upLayout.setVisibility(View.GONE);
            } else {
                downLayout.setVisibility(position != blocks.size() - 1 ? View.VISIBLE : View.GONE);
                upLayout.setVisibility(position != 0 ? View.VISIBLE : View.GONE);
            }

            Object blockName = block.get("name");
            if (blockName instanceof String) {
                name.setText((String) blockName);
                spec.setHint("");
            } else {
                name.setText("");
                name.setHint(R.string.blocks_manager_invalid_block_name_entry);
            }

            Object blockSpec = block.get("spec");
            if (blockSpec instanceof String) {
                spec.setText((String) blockSpec);
                spec.setHint("");
            } else {
                spec.setText("");
                spec.setHint(R.string.blocks_manager_invalid_block_spec_entry);
            }

            Object blockType = block.get("type");
            if (blockType instanceof String) {
                switch ((String) blockType) {
                    case " ":
                    case "regular":
                        spec.setBackgroundResource(R.drawable.block_ori);
                        break;

                    case "b":
                        spec.setBackgroundResource(R.drawable.block_boolean);
                        break;

                    case "c":
                    case "e":
                        spec.setBackgroundResource(R.drawable.if_else);
                        break;

                    case "d":
                        spec.setBackgroundResource(R.drawable.block_num);
                        break;

                    case "f":
                        spec.setBackgroundResource(R.drawable.block_stop);
                        break;

                    default:
                        spec.setBackgroundResource(R.drawable.block_string);
                        break;
                }
            } else {
                spec.setBackgroundResource(R.drawable.block_string);
            }

            if (palette == -1) {
                spec.getBackground().setColorFilter(new PorterDuffColorFilter(0xff9e9e9e, PorterDuff.Mode.MULTIPLY));
            } else {
                if (block.containsKey("color")) {
                    Object blockColor = block.get("color");

                    if (blockColor instanceof String) {
                        int color = -1;
                        try {
                            color = Color.parseColor((String) blockColor);
                        } catch (IllegalArgumentException e) {
                            SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_color_entry_in_block, position + 1));
                        }

                        if (color != -1) {
                            spec.getBackground().setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.MULTIPLY));
                        }
                    } else {
                        SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_color_entry_in_block, position + 1));
                    }
                } else {
                    Object paletteColor = paletteColorValue();

                    if (paletteColor instanceof String) {
                        try {
                            spec.getBackground().setColorFilter(new PorterDuffColorFilter(
                                    Color.parseColor((String) paletteColor),
                                    PorterDuff.Mode.MULTIPLY
                            ));
                        } catch (IllegalArgumentException e) {
                            SketchwareUtil.toastError(getString(R.string.blocks_manager_invalid_color_in_custom_block_palette, palette - 8));
                        }
                    }
                }
            }
            up.setOnClickListener(v -> {
                if (position > 0) {
                    _swapitems(reference_list.get(position), reference_list.get(position - 1));
                }
            });
            down.setOnClickListener(v -> {
                if (position < filtered_list.size() - 1) {
                    _swapitems(reference_list.get(position), reference_list.get(position + 1));
                }
            });
            if (mode.equals("normal")) {
                background.setOnClickListener(v -> {
                    if (palette == -1) {
                        _showItemPopup(background, reference_list.get(position));
                    } else {
                        Object paletteColor = paletteColorValue();

                        if (paletteColor instanceof String) {
                            Intent intent = new Intent(getApplicationContext(), BlocksManagerCreatorActivity.class);
                            intent.putExtra("mode", "edit");
                            intent.putExtra("color", (String) paletteColor);
                            intent.putExtra("path", blocks_path);
                            intent.putExtra("pos", String.valueOf(reference_list.get(position)));
                            startActivity(intent);
                        }
                    }
                });
                background.setOnLongClickListener(v -> {
                    _showItemPopup(background, reference_list.get(position));
                    return true;
                });
            }
            return convertView;
        }
    }
}
