package mod.hilal.saif.activities.tools;

import static pro.sketchware.utility.GsonUtils.getGson;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.besome.sketch.lib.ui.ColorPickerDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import mod.hey.studios.editor.manage.block.v2.BlockLoader;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivityBlocksManagerBinding;
import pro.sketchware.databinding.DialogBlockConfigurationBinding;
import pro.sketchware.databinding.DialogPaletteBinding;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.PropertiesUtil;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.SketchwarePaths;
import androidx.activity.OnBackPressedCallback;
import java.util.IdentityHashMap;
import java.util.Set;
import pro.sketchware.activities.blocksmanager.BlockFoldersStore;
import pro.sketchware.activities.blocksmanager.BlockLanguages;
import pro.sketchware.activities.blocksmanager.MoveToBlockFolderSheet;
import pro.sketchware.databinding.ItemBlockFolderBinding;
import pro.sketchware.databinding.ItemBlockPaletteBinding;
import pro.sketchware.utility.OptionsBottomSheet;

public class BlocksManager extends BaseAppCompatActivity {

    boolean isDialogShowing;
    View draggedView;
    private ArrayList<HashMap<String, Object>> all_blocks_list = new ArrayList<>();
    private String blocks_dir;
    private String pallet_dir;
    private int oldPos;
    private int newPos;
    private Activity activity;
    private ArrayList<HashMap<String, Object>> pallet_listmap = new ArrayList<>();
    private ItemTouchHelper itemTouchHelper;
    private ActivityBlocksManagerBinding binding;
    private DialogPaletteBinding dialogBinding;
    private Vibrator vibrator;

    // Sketchware Arena: folders + multi-selection
    private static final int MENU_SETTINGS = Menu.FIRST;
    private static final int MENU_SELECT = Menu.FIRST + 1;
    private static final int MENU_SELECT_ALL = Menu.FIRST + 2;
    private BlockFoldersStore folders;
    private String currentFolderId = BlockFoldersStore.ROOT;
    private boolean selectionMode;
    private final Set<Map<String, Object>> selectedPalettes = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ArrayList<Row> rows = new ArrayList<>();
    private PaletteAdapter paletteAdapter;
    private OnBackPressedCallback backCallback;

    /** One row of the list: a folder, or a palette (by its index in pallet_listmap). */
    private static final class Row {
        final BlockFoldersStore.Folder folder;
        int paletteIndex;
        /** Sketchware Arena: the row of the blocks that are directly in the current folder (no palette). */
        boolean blocksRow;

        Row(BlockFoldersStore.Folder folder, int paletteIndex) {
            this.folder = folder;
            this.paletteIndex = paletteIndex;
        }

        /** Folders and the blocks row: everything that isn't a palette (can't be dragged, selected or deleted as one). */
        boolean isFolder() {
            return folder != null || blocksRow;
        }
    }

    @Override
    public void onCreate(Bundle _savedInstanceState) {
        super.onCreate(_savedInstanceState);
        binding = ActivityBlocksManagerBinding.inflate(getLayoutInflater());
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);

        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.background, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), systemBars.bottom);
            return insets;
        });

        initialize();
    }

    @Override
    public void onStop() {
        super.onStop();
        BlockLoader.refresh();
    }

    private void initialize() {
        activity = this;

        setSupportActionBar(binding.toolbar);

        Objects.requireNonNull(getSupportActionBar()).setDisplayShowTitleEnabled(true);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        binding.toolbar.setNavigationOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        binding.paletteRecycler.setLayoutManager(new LinearLayoutManager(this));
        paletteAdapter = new PaletteAdapter();
        binding.paletteRecycler.setAdapter(paletteAdapter);
        binding.fab.setOnClickListener(v -> showCreateSheet());
        backCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (selectionMode) {
                    setSelectionMode(false);
                } else if (!BlockFoldersStore.isRoot(currentFolderId)) {
                    BlockFoldersStore.Folder folder = folders.get(currentFolderId);
                    openFolder(folder == null ? BlockFoldersStore.ROOT : folder.parentId);
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, backCallback);

        readSettings();
        refreshList();
        recycleBin(binding.recycleBinCard);

        itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder, @NonNull RecyclerView.ViewHolder target) {
                oldPos = viewHolder.getBindingAdapterPosition();
                newPos = target.getBindingAdapterPosition();
                if (oldPos < 0 || newPos < 0 || oldPos >= rows.size() || newPos >= rows.size()) return false;
                Row from = rows.get(oldPos);
                Row to = rows.get(newPos);
                // Palettes can only be reordered among palettes (folders stay on top)
                if (from.isFolder() || to.isFolder()) return false;
                int fromIndex = from.paletteIndex;
                int toIndex = to.paletteIndex;

                Collections.swap(pallet_listmap, fromIndex, toIndex);
                swapRelatedBlocks(fromIndex + 9, toIndex + 9);
                // Rows keep their (sorted) palette indexes, only the palettes behind them were swapped
                Collections.swap(rows, oldPos, newPos);
                rows.get(oldPos).paletteIndex = fromIndex;
                rows.get(newPos).paletteIndex = toIndex;

                paletteAdapter.notifyItemMoved(oldPos, newPos);
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {

            }

            @Override
            public void onSelectedChanged(RecyclerView.ViewHolder viewHolder, int action) {
                if (action == ItemTouchHelper.ACTION_STATE_DRAG) {
                    viewHolder.itemView.setAlpha(0.7f);
                    draggedView = viewHolder.itemView;
                }
                super.onSelectedChanged(viewHolder, action);
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override
            public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
                viewHolder.itemView.setAlpha(1f);
                FileUtil.writeFile(blocks_dir, getGson().toJson(all_blocks_list));
                FileUtil.writeFile(pallet_dir, getGson().toJson(pallet_listmap));
            }

            @Override
            public void onChildDraw(@NonNull Canvas c, @NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder, float dX, float dY, int actionState, boolean isCurrentlyActive) {
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive);
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    binding.background.setClipChildren(!isItNearTrash(draggedView, binding.recycleBin));
                    if (isItInTrash(draggedView, binding.recycleBin)) {
                        int pos = viewHolder.getBindingAdapterPosition();
                        binding.recycleBinCard.setAlpha(0.5f);
                        if (!isCurrentlyActive && pos != RecyclerView.NO_POSITION && pos < rows.size() && !rows.get(pos).isFolder() && !isDialogShowing) {
                            vibrator.vibrate(40L);
                            showMoveToBinDialog(pos);
                            isDialogShowing = true;
                        }
                        return;
                    }
                }
                binding.recycleBinCard.setAlpha(1f);
                isDialogShowing = false;
            }

        });

        itemTouchHelper.attachToRecyclerView(binding.paletteRecycler);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (selectionMode) {
            menu.add(Menu.NONE, MENU_SELECT_ALL, Menu.NONE, R.string.block_folders_select_all).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_checklist)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            return true;
        }
        menu.add(Menu.NONE, MENU_SELECT, Menu.NONE, R.string.block_folders_multi_select).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_checklist)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, MENU_SETTINGS, Menu.NONE, R.string.common_word_settings).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_settings)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem menuItem) {
        int itemId = menuItem.getItemId();
        if (itemId == android.R.id.home) {
            getOnBackPressedDispatcher().onBackPressed();
            return true;
        } else if (itemId == MENU_SELECT) {
            setSelectionMode(true);
            return true;
        } else if (itemId == MENU_SELECT_ALL) {
            selectAllInFolder();
            return true;
        } else if (itemId == MENU_SETTINGS) {
            showBlockConfigurationDialog();
        } else {
            return false;
        }
        return super.onOptionsItemSelected(menuItem);
    }

    @Override
    public void onResume() {
        super.onResume();
        readSettings();
        refreshList();
        refreshCount();
    }

    private void showBlockConfigurationDialog() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setIcon(R.drawable.ic_folder_48dp);
        dialog.setTitle(R.string.common_word_block_configuration);

        DialogBlockConfigurationBinding dialogBinding = DialogBlockConfigurationBinding.inflate(getLayoutInflater());

        dialogBinding.palettesPath.setText(SketchwarePaths.toStoragePath(pallet_dir));
        dialogBinding.blocksPath.setText(SketchwarePaths.toStoragePath(blocks_dir));

        dialog.setView(dialogBinding.getRoot());

        dialog.setPositiveButton(R.string.common_word_save, (view, which) -> {
            ConfigActivity.setSetting(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH, Objects.requireNonNull(dialogBinding.palettesPath.getText()).toString());
            ConfigActivity.setSetting(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_BLOCK_FILE_PATH, Objects.requireNonNull(dialogBinding.blocksPath.getText()).toString());

            readSettings();
            refreshList();
            view.dismiss();
        });

        dialog.setNegativeButton(R.string.common_word_cancel, null);

        dialog.setNeutralButton(R.string.common_word_defaults, (view, which) -> {
            ConfigActivity.setSetting(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH, ConfigActivity.getDefaultValue(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH));
            ConfigActivity.setSetting(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_BLOCK_FILE_PATH, ConfigActivity.getDefaultValue(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_BLOCK_FILE_PATH));

            readSettings();
            refreshList();
            view.dismiss();
        });

        dialog.show();
    }

    private void showMoveToBinDialog(int position) {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(activity);
        dialog.setIcon(R.drawable.ic_mtrl_delete);
        dialog.setTitle(R.string.block_move_to_bin);
        dialog.setMessage(R.string.common_message_confirm);
        dialog.setPositiveButton(R.string.common_word_yes, (v, which) -> {
            int paletteIndex = rows.get(position).paletteIndex;
            draggedView = null;
            deletePalettes(Collections.singletonList(paletteIndex), true);
            v.dismiss();
        });
        dialog.setNegativeButton(R.string.common_word_cancel, (d, w) -> rebuildRows());
        dialog.setOnCancelListener(d -> rebuildRows());
        dialog.show();
    }

    private void readSettings() {
        pallet_dir = SketchwarePaths.fromStoragePath(ConfigActivity.getStringSettingValueOrSetAndGet(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH,
                (String) ConfigActivity.getDefaultValue(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_PALETTE_FILE_PATH)));
        blocks_dir = SketchwarePaths.fromStoragePath(ConfigActivity.getStringSettingValueOrSetAndGet(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_BLOCK_FILE_PATH,
                (String) ConfigActivity.getDefaultValue(ConfigActivity.SETTING_BLOCKMANAGER_DIRECTORY_BLOCK_FILE_PATH)));
        folders = new BlockFoldersStore(pallet_dir);

        if (FileUtil.isExistFile(blocks_dir) && isValidJson(FileUtil.readFile(blocks_dir))) {
            try {
                all_blocks_list = getGson().fromJson(FileUtil.readFile(blocks_dir), Helper.TYPE_MAP_LIST);

                if (all_blocks_list != null) {
                    return;
                }
                // fall-through to shared handler
            } catch (JsonParseException e) {
                // fall-through to shared handler
            }

            SketchwareUtil.showFailedToParseJsonDialog(this, new File(blocks_dir), "Custom Blocks", v -> readSettings());
        }
    }

    private Boolean isValidJson(String json) {
        try {
            JsonElement element = JsonParser.parseString(json);
            return element.isJsonObject() || element.isJsonArray();
        } catch (JsonSyntaxException e) {
            return false;
        }
    }

    private void refreshList() {
        parsePaletteJson:
        {
            String paletteJsonContent;
            if (FileUtil.isExistFile(pallet_dir) && !(paletteJsonContent = FileUtil.readFile(pallet_dir)).isEmpty()) {
                try {
                    pallet_listmap = getGson().fromJson(paletteJsonContent, Helper.TYPE_MAP_LIST);

                    if (pallet_listmap != null) {
                        break parsePaletteJson;
                    }
                    // fall-through to shared handler
                } catch (JsonParseException e) {
                    // fall-through to shared handler
                }

                SketchwareUtil.showFailedToParseJsonDialog(this, new File(pallet_dir), "Custom Block Palettes", v -> refreshList());
            }
            pallet_listmap = new ArrayList<>();
        }

        rebuildRows();
        binding.recycleSub.setText(getString(R.string.blocks_manager_blocks_count, (long) getN(-1)));
        refreshCount();
    }

    private double getN(double _p) {
        int n = 0;
        if (all_blocks_list == null) return 0;

        for (int i = 0; i < all_blocks_list.size(); i++) {
            if (Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString().equals(String.valueOf((long) _p))) {
                n++;
            }
        }
        return n;
    }

    private void refreshCount() {
        if (selectionMode) {
            binding.paletteCount.setText(getString(R.string.block_folders_selected_count, selectedPalettes.size()));
        } else if (!BlockFoldersStore.isRoot(currentFolderId)) {
            int palettes = 0;
            for (Row row : rows) if (!row.isFolder()) palettes++;
            binding.paletteCount.setText(getString(R.string.block_folders_folder_summary, palettes, rows.size() - palettes));
        } else if (pallet_listmap.isEmpty()) {
            binding.paletteCount.setText(R.string.common_word_no_palettes);
        } else {
            binding.paletteCount.setText(getString(R.string.blocks_manager_palettes_count, pallet_listmap.size()));
        }
        if (getSupportActionBar() != null) {
            if (selectionMode) {
                getSupportActionBar().setTitle(getString(R.string.block_folders_selected_count, selectedPalettes.size()));
            } else {
                getSupportActionBar().setTitle(R.string.common_word_block_manager);
            }
            getSupportActionBar().setSubtitle(BlockFoldersStore.isRoot(currentFolderId) ? null : buildFolderPath(currentFolderId));
        }
        if (backCallback != null) {
            backCallback.setEnabled(selectionMode || !BlockFoldersStore.isRoot(currentFolderId));
        }
    }

    private void recycleBin(View view) {
        view.setOnClickListener(v -> {
            Intent intent = new Intent(getApplicationContext(), BlocksManagerDetailsActivity.class);
            intent.putExtra("position", "-1");
            intent.putExtra("dirB", blocks_dir);
            intent.putExtra("dirP", pallet_dir);
            startActivity(intent);
        });
        view.setOnLongClickListener(v -> {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.common_word_recycle_bin)
                    .setMessage(R.string.blocks_manager_empty_recycle_bin_message)
                    .setPositiveButton(R.string.blocks_manager_empty, (dialog, which) -> emptyRecyclebin())
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return true;
        });
    }

    private void removeRelatedBlocks(double _p) {
        List<Map<String, Object>> newBlocks = new LinkedList<>();
        for (int i = 0; i < all_blocks_list.size(); i++) {
            if (!(Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) == _p)) {
                if (Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) > _p) {
                    HashMap<String, Object> m = all_blocks_list.get(i);
                    m.put("palette", String.valueOf((long) (Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) - 1)));
                    newBlocks.add(m);
                } else {
                    newBlocks.add(all_blocks_list.get(i));
                }
            }
        }
        FileUtil.writeFile(blocks_dir, getGson().toJson(newBlocks));
        readSettings();
    }

    private void swapRelatedBlocks(double f, double s) {
        final String TEMP_PALETTE = "TEMP_SWAP";
        for (Map<String, Object> block : all_blocks_list) {
            Object paletteObj = block.get("palette");

            if (paletteObj == null) continue;
            double paletteValue;
            try {
                paletteValue = Double.parseDouble(paletteObj.toString());
            } catch (NumberFormatException e) {
                continue;
            }

            if (paletteValue == f) {
                block.put("palette", TEMP_PALETTE);
            } else if (paletteValue == s) {
                block.put("palette", String.valueOf((long) f));
            }
        }
        for (Map<String, Object> block : all_blocks_list) {
            if (TEMP_PALETTE.equals(block.get("palette"))) {
                block.put("palette", String.valueOf((long) s));
            }
        }
    }

    private void insertBlocksAt(double _p) {
        for (int i = 0; i < all_blocks_list.size(); i++) {
            if (Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) > _p || Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) == _p) {
                all_blocks_list.get(i).put("palette", String.valueOf((long) (Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) + 1)));
            }
        }
        FileUtil.writeFile(blocks_dir, getGson().toJson(all_blocks_list));
        readSettings();
        refreshList();
    }

    private void moveRelatedBlocksToRecycleBin(double _p) {
        for (int i = 0; i < all_blocks_list.size(); i++) {
            if (Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) == _p) {
                all_blocks_list.get(i).put("palette", "-1");
            }
        }
        FileUtil.writeFile(blocks_dir, getGson().toJson(all_blocks_list));
        readSettings();
    }

    private void emptyRecyclebin() {
        List<Map<String, Object>> newBlocks = new LinkedList<>();
        for (int i = 0; i < all_blocks_list.size(); i++) {
            if (!(Double.parseDouble(Objects.requireNonNull(all_blocks_list.get(i).get("palette")).toString()) == -1)) {
                newBlocks.add(all_blocks_list.get(i));
            }
        }
        FileUtil.writeFile(blocks_dir, getGson().toJson(newBlocks));
        readSettings();
        refreshList();
    }

    private void showPaletteDialog(boolean isEditing, Integer oldPosition, String oldName, String oldColor, Integer insertAtPosition) {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setIcon(R.drawable.icon_style_white_96);
        dialog.setTitle(!isEditing ? R.string.blocks_manager_create_new_palette : R.string.blocks_manager_edit_palette);

        dialogBinding = DialogPaletteBinding.inflate(getLayoutInflater());

        if (isEditing) {
            dialogBinding.nameEditText.setText(oldName);
            dialogBinding.colorEditText.setText(oldColor.replace("#", ""));
        }

        dialogBinding.openColorPalette.setOnClickListener(v1 -> {
            ColorPickerDialog colorPickerDialog = new ColorPickerDialog(this, 0xFFFFFFFF, false, false);
            colorPickerDialog.a(new ColorPickerDialog.b() {
                @Override
                public void a(int colorInt) {
                    dialogBinding.colorEditText.setText(String.format("%06X", colorInt & 0x00FFFFFF));
                }

                @Override
                public void a(String var1, int var2) {

                }
            });
            colorPickerDialog.showAtLocation(dialogBinding.openColorPalette, Gravity.CENTER, 0, 0);
        });

        dialog.setView(dialogBinding.getRoot());

        dialog.setPositiveButton(R.string.common_word_save, (v, which) -> {
            String nameInput = Objects.requireNonNull(dialogBinding.nameEditText.getText()).toString();
            String colorInput = Objects.requireNonNull(dialogBinding.colorEditText.getText()).toString();

            if (nameInput.isEmpty()) {
                SketchwareUtil.toast(getString(R.string.blocks_manager_name_cannot_be_empty), Toast.LENGTH_SHORT);
                return;
            }
            // add hash for the color 
            colorInput = "#" + colorInput;

            if (!PropertiesUtil.isHexColor(colorInput)) {
                SketchwareUtil.toast(getString(R.string.blocks_manager_enter_valid_hex_color), Toast.LENGTH_SHORT);
                return;
            }

            if (PropertiesUtil.isHexColor(colorInput)) {
                Color.parseColor(colorInput);
                if (!isEditing) {
                    HashMap<String, Object> map = new HashMap<>();
                    map.put("name", nameInput);
                    map.put("color", colorInput);
                    BlockFoldersStore.setPaletteFolder(map, currentFolderId);

                    if (insertAtPosition == null) {
                        pallet_listmap.add(map);
                        FileUtil.writeFile(pallet_dir, getGson().toJson(pallet_listmap));
                        readSettings();
                        rebuildRows();
                    } else {
                        pallet_listmap.add(insertAtPosition, map);
                        FileUtil.writeFile(pallet_dir, getGson().toJson(pallet_listmap));
                        readSettings();
                        insertBlocksAt(insertAtPosition + 9);
                    }
                } else {
                    pallet_listmap.get(oldPosition).put("name", nameInput);
                    pallet_listmap.get(oldPosition).put("color", colorInput);
                    FileUtil.writeFile(pallet_dir, getGson().toJson(pallet_listmap));
                    readSettings();
                    refreshList();
                }
                refreshCount();
                v.dismiss();
            }
        });

        dialog.setNegativeButton(R.string.common_word_cancel, null);
        dialog.show();
    }


    private boolean isItInTrash(View draggedView, View trash) {
        if (draggedView == null) return false;

        int[] trashLocation = new int[2];
        trash.getLocationOnScreen(trashLocation);

        int[] draggedLocation = new int[2];
        draggedView.getLocationOnScreen(draggedLocation);

        int draggedY = draggedLocation[1];

        return draggedY <= trashLocation[1] + draggedView.getMeasuredHeight() / 2 && draggedY >= trashLocation[1] - draggedView.getMeasuredHeight() / 2;
    }

    private boolean isItNearTrash(View draggedView, View trash) {
        if (draggedView == null) return false;

        int[] trashLocation = new int[2];
        trash.getLocationOnScreen(trashLocation);

        int[] draggedLocation = new int[2];
        draggedView.getLocationOnScreen(draggedLocation);

        int draggedY = draggedLocation[1];

        return draggedY <= trashLocation[1] + draggedView.getMeasuredHeight() * 2 / 2 && draggedY >= trashLocation[1] - draggedView.getMeasuredHeight() * 2 / 2;
    }


    // ------------------------------------------------------------------ Sketchware Arena: folders

    private void rebuildRows() {
        if (folders == null) return;
        if (!BlockFoldersStore.isRoot(currentFolderId) && !folders.exists(currentFolderId)) {
            currentFolderId = BlockFoldersStore.ROOT;
        }
        rows.clear();
        if (countDirectBlocksIn(currentFolderId) > 0) {
            Row blocksRow = new Row(null, -1);
            blocksRow.blocksRow = true;
            rows.add(blocksRow);
        }
        for (BlockFoldersStore.Folder folder : folders.getChildren(currentFolderId)) {
            rows.add(new Row(folder, -1));
        }
        for (int i = 0; i < pallet_listmap.size(); i++) {
            if (currentFolderId.equals(folders.getPaletteFolder(pallet_listmap.get(i)))) {
                rows.add(new Row(null, i));
            }
        }
        // Forget selected palettes that don't exist anymore
        Set<Map<String, Object>> existing = Collections.newSetFromMap(new IdentityHashMap<>());
        existing.addAll(pallet_listmap);
        selectedPalettes.retainAll(existing);
        if (paletteAdapter != null) paletteAdapter.notifyDataSetChanged();
        refreshCount();
    }

    private void openFolder(String folderId) {
        currentFolderId = folderId == null ? BlockFoldersStore.ROOT : folderId;
        rebuildRows();
        binding.paletteRecycler.scrollToPosition(0);
    }

    private String buildFolderPath(String folderId) {
        StringBuilder path = new StringBuilder();
        for (String name : folders.getPathNames(folderId)) {
            if (path.length() > 0) path.append(" / ");
            path.append(name);
        }
        return path.toString();
    }

    private int countPalettesIn(String folderId) {
        int count = 0;
        for (HashMap<String, Object> palette : pallet_listmap) {
            if (folderId.equals(folders.getPaletteFolder(palette))) count++;
        }
        return count;
    }

    /** Blocks that are directly in a folder (no palette); a block whose folder was removed is in the root. */
    private int countDirectBlocksIn(String folderId) {
        if (all_blocks_list == null) return 0;
        int count = 0;
        for (HashMap<String, Object> block : all_blocks_list) {
            if (BlockLanguages.isDirect(block) && folderId.equals(BlockLanguages.folderOf(block, folders))) count++;
        }
        return count;
    }

    private void openDirectBlocks(String folderId) {
        Intent intent = new Intent(getApplicationContext(), BlocksManagerDetailsActivity.class);
        intent.putExtra("position", BlockLanguages.DIRECT_PALETTE_VALUE);
        intent.putExtra("folder", folderId);
        intent.putExtra("dirB", blocks_dir);
        intent.putExtra("dirP", pallet_dir);
        startActivity(intent);
    }

    /** Sketchware Arena: blocks are created directly in the current folder, without a palette. */
    private void createBlockHere() {
        String content = FileUtil.isExistFile(blocks_dir) ? FileUtil.readFile(blocks_dir) : "";
        if (content.trim().isEmpty()) FileUtil.writeFile(blocks_dir, "[]");
        Intent intent = new Intent(getApplicationContext(), BlocksManagerCreatorActivity.class);
        intent.putExtra("mode", "add");
        intent.putExtra("color", BlockLanguages.DEFAULT_COLOR);
        intent.putExtra("path", blocks_dir);
        intent.putExtra("pallet", BlockLanguages.DIRECT_PALETTE_VALUE);
        intent.putExtra("folder", currentFolderId);
        startActivity(intent);
    }

    /** Sketchware Arena: the AI writes a block, then the user picks its folder. */
    private void createAiBlock() {
        new pro.sketchware.activities.blocksmanager.AiBlockDialog(this, blocks_dir, folders, currentFolderId, folderId -> {
            readSettings();
            refreshList();
            if (!folderId.equals(currentFolderId)) openFolder(folderId);
        }).show();
    }

    private void saveBlocks() {
        FileUtil.writeFile(blocks_dir, getGson().toJson(all_blocks_list));
    }

    private void savePalettes() {
        FileUtil.writeFile(pallet_dir, getGson().toJson(pallet_listmap));
    }

    private void showCreateSheet() {
        OptionsBottomSheet sheet = new OptionsBottomSheet(this)
                .setTitle(getString(R.string.block_folders_create_title))
                .setSubtitle(BlockFoldersStore.isRoot(currentFolderId) ? getString(R.string.block_folders_root) : buildFolderPath(currentFolderId));
        // Sketchware Arena: no palettes anymore, blocks are created directly (old palettes still work)
        Runnable createFolder = () -> showFolderNameDialog(null, currentFolderId, null);
        sheet.addOption(R.drawable.ic_mtrl_add, R.string.block_folder_create_block,
                        BlockFoldersStore.isRoot(currentFolderId) ? R.string.block_folder_create_block_desc : R.string.block_folder_create_block_in_folder_desc,
                        this::createBlockHere)
                .addOption(R.drawable.ic_mtrl_ai, R.string.ai_block_title, R.string.ai_block_option_desc, this::createAiBlock)
                .addOption(R.drawable.ic_mtrl_folder, R.string.block_folders_create_folder,
                        BlockFoldersStore.isRoot(currentFolderId) ? R.string.block_folders_create_folder_desc : R.string.block_folders_create_subfolder_desc,
                        createFolder);
        sheet.show();
    }

    /**
     * @param folder   folder to rename, or null to create one in {@code parentId}
     * @param onDone   called after the folder was created/renamed, can be null
     */
    private void showFolderNameDialog(BlockFoldersStore.Folder folder, String parentId, Runnable onDone) {
        boolean rename = folder != null;
        String parent = rename ? folder.parentId : parentId;
        OptionsBottomSheet.showTextInputDialog(this,
                getString(rename ? R.string.block_folders_rename_folder : R.string.block_folders_create_folder),
                getString(R.string.block_folders_folder_name), rename ? folder.name : null, false, text -> {
                    String name = text.trim();
                    if (name.isEmpty()) return getString(R.string.block_folders_name_empty);
                    if (folders.nameExists(parent, name, rename ? folder.id : null)) {
                        return getString(R.string.block_folders_name_exists);
                    }
                    if (rename) {
                        folders.rename(folder.id, name);
                    } else {
                        folders.create(name, parent);
                    }
                    rebuildRows();
                    if (onDone != null) onDone.run();
                    return null;
                });
    }

    private void showPaletteOptions(int paletteIndex) {
        HashMap<String, Object> palette = pallet_listmap.get(paletteIndex);
        String name = String.valueOf(palette.get("name"));
        new OptionsBottomSheet(this)
                .setTitle(name)
                .setSubtitle(getString(R.string.blocks_manager_blocks_count, (long) getN(paletteIndex + 9)))
                .addOption(R.drawable.ic_mtrl_edit, R.string.common_word_edit, R.string.block_folders_edit_palette_desc, () ->
                        showPaletteDialog(true, paletteIndex, name, String.valueOf(palette.get("color")), null))
                .addOption(R.drawable.ic_mtrl_folder, R.string.block_folders_move_palette, R.string.block_folders_move_palette_desc, () ->
                        showMovePalettesSheet(Collections.singletonList(palette)))
                .addOption(R.drawable.ic_mtrl_add, R.string.blocks_manager_insert, R.string.block_folders_insert_desc, () ->
                        showPaletteDialog(false, null, null, "#ffffff", paletteIndex))
                .addOption(R.drawable.ic_mtrl_delete, R.string.common_word_delete, R.string.block_folders_delete_palette_desc, () ->
                        confirmDeletePalettes(Collections.singletonList(palette), name))
                .show();
    }

    private void showFolderOptions(BlockFoldersStore.Folder folder) {
        new OptionsBottomSheet(this)
                .setTitle(folder.name)
                .setSubtitle(getString(R.string.block_folders_folder_summary, countPalettesIn(folder.id), folders.getChildren(folder.id).size()))
                .addOption(R.drawable.ic_mtrl_export, R.string.block_folders_export_folder, R.string.block_folders_export_folder_desc, () -> exportFolder(folder))
                .addOption(R.drawable.ic_mtrl_folder, R.string.block_folders_move_folder, R.string.block_folders_move_folder_desc, () -> showMoveFolderSheet(folder))
                .addOption(R.drawable.ic_mtrl_edit, R.string.block_folders_rename_folder, R.string.block_folders_rename_folder_desc, () -> showFolderNameDialog(folder, null, null))
                .addOption(R.drawable.ic_mtrl_delete, R.string.block_folders_delete_folder, R.string.block_folders_delete_folder_desc, () -> confirmDeleteFolder(folder))
                .show();
    }

    private void showMovePalettesSheet(List<Map<String, Object>> palettes) {
        if (palettes.isEmpty()) return;
        String current = palettes.size() == 1 ? folders.getPaletteFolder(palettes.get(0)) : "*multiple*";
        String subtitle = palettes.size() == 1 ? String.valueOf(palettes.get(0).get("name"))
                : getString(R.string.block_folders_selected_count, palettes.size());
        new MoveToBlockFolderSheet(this, folders,
                getString(palettes.size() == 1 ? R.string.block_folders_move_palette : R.string.block_folders_move_selected),
                subtitle, current, null,
                (parent, onCreated) -> showFolderNameDialog(null, parent, onCreated),
                target -> {
                    for (Map<String, Object> palette : palettes) BlockFoldersStore.setPaletteFolder(palette, target);
                    savePalettes();
                    if (selectionMode) setSelectionMode(false);
                    rebuildRows();
                    SketchwareUtil.toast(getString(R.string.block_folders_moved, palettes.size(),
                            BlockFoldersStore.isRoot(target) ? getString(R.string.block_folders_root) : buildFolderPath(target)));
                }).show();
    }

    private void showMoveFolderSheet(BlockFoldersStore.Folder folder) {
        new MoveToBlockFolderSheet(this, folders, getString(R.string.block_folders_move_folder), folder.name,
                folder.parentId == null ? BlockFoldersStore.ROOT : folder.parentId, folders.getSubtree(folder.id),
                (parent, onCreated) -> showFolderNameDialog(null, parent, onCreated),
                target -> {
                    if (folders.nameExists(target, folder.name, folder.id)) {
                        SketchwareUtil.toastError(getString(R.string.block_folders_name_exists));
                        return;
                    }
                    if (!folders.move(folder.id, target)) {
                        SketchwareUtil.toastError(getString(R.string.block_folders_move_failed));
                        return;
                    }
                    rebuildRows();
                    SketchwareUtil.toast(getString(R.string.block_folders_folder_moved, folder.name));
                }).show();
    }

    private void confirmDeleteFolder(BlockFoldersStore.Folder folder) {
        Set<String> subtree = folders.getSubtree(folder.id);
        List<Integer> inside = new ArrayList<>();
        for (int i = 0; i < pallet_listmap.size(); i++) {
            if (subtree.contains(folders.getPaletteFolder(pallet_listmap.get(i)))) inside.add(i);
        }
        // Sketchware Arena: blocks directly in the folder (or its sub-folders)
        List<HashMap<String, Object>> directBlocks = new ArrayList<>();
        if (all_blocks_list != null) {
            for (HashMap<String, Object> block : all_blocks_list) {
                if (BlockLanguages.isDirect(block) && subtree.contains(BlockLanguages.folderOf(block, folders))) directBlocks.add(block);
            }
        }
        String parentOfDeleted = folder.parentId == null ? BlockFoldersStore.ROOT : folder.parentId;
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_mtrl_delete)
                .setTitle(getString(R.string.block_folders_delete_folder_title, folder.name))
                .setNegativeButton(R.string.common_word_cancel, null);
        if (inside.isEmpty() && directBlocks.isEmpty() && subtree.size() == 1) {
            dialog.setMessage(R.string.block_folders_delete_empty_folder_message)
                    .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                        folders.delete(folder.id, true, pallet_listmap);
                        rebuildRows();
                    });
        } else {
            dialog.setMessage(getString(R.string.block_folders_delete_folder_message, inside.size(), subtree.size() - 1))
                    .setPositiveButton(R.string.block_folders_delete_keep_contents, (d, w) -> {
                        for (HashMap<String, Object> block : directBlocks) {
                            if (folder.id.equals(BlockLanguages.folderOf(block, folders))) BlockLanguages.setFolder(block, parentOfDeleted);
                        }
                        if (!directBlocks.isEmpty()) saveBlocks();
                        folders.delete(folder.id, true, pallet_listmap);
                        savePalettes();
                        rebuildRows();
                    })
                    .setNeutralButton(R.string.block_folders_delete_with_contents, (d, w) -> {
                        for (HashMap<String, Object> block : directBlocks) block.put("palette", "-1");
                        if (!directBlocks.isEmpty()) {
                            saveBlocks();
                            binding.recycleSub.setText(getString(R.string.blocks_manager_blocks_count, (long) getN(-1)));
                        }
                        folders.delete(folder.id, false, pallet_listmap);
                        if (inside.isEmpty()) {
                            rebuildRows();
                        } else {
                            // Their blocks go to the recycle bin, so nothing is lost by accident
                            deletePalettes(inside, true);
                        }
                    });
        }
        dialog.show();
    }

    private void confirmDeletePalettes(List<Map<String, Object>> palettes, String title) {
        List<Integer> indexes = new ArrayList<>();
        for (Map<String, Object> palette : palettes) {
            int index = indexOfIdentity(palette);
            if (index >= 0) indexes.add(index);
        }
        if (indexes.isEmpty()) return;
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_mtrl_delete)
                .setTitle(title)
                .setMessage(indexes.size() == 1 ? getString(R.string.blocks_manager_remove_palette_blocks_message)
                        : getString(R.string.block_folders_delete_selected_message, indexes.size()))
                .setPositiveButton(R.string.blocks_manager_remove_permanently, (d, w) -> deletePalettes(indexes, false))
                .setNeutralButton(R.string.block_move_to_bin, (d, w) -> deletePalettes(indexes, true))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private int indexOfIdentity(Map<String, Object> palette) {
        for (int i = 0; i < pallet_listmap.size(); i++) {
            if (pallet_listmap.get(i) == palette) return i;
        }
        return -1;
    }

    /**
     * Deletes palettes by index. Their blocks are moved to the recycle bin or removed.
     */
    private void deletePalettes(List<Integer> indexes, boolean toRecycleBin) {
        List<Integer> sorted = new ArrayList<>(new java.util.TreeSet<>(indexes));
        Collections.reverse(sorted); // highest first, so lower indexes stay valid
        for (int index : sorted) {
            if (index < 0 || index >= pallet_listmap.size()) continue;
            if (toRecycleBin) moveRelatedBlocksToRecycleBin(index + 9);
            pallet_listmap.remove(index);
            savePalettes();
            removeRelatedBlocks(index + 9);
        }
        if (selectionMode) setSelectionMode(false);
        readSettings();
        rebuildRows();
        binding.recycleSub.setText(getString(R.string.blocks_manager_blocks_count, (long) getN(-1)));
        SketchwareUtil.toast(getString(R.string.block_folders_deleted, sorted.size()));
    }

    private void exportFolder(BlockFoldersStore.Folder folder) {
        File exportRoot = new File(SketchwarePaths.getRoot(), "resources/block/export");
        String safe = folder.name.replaceAll("[\\\\/:*?\"<>|]", "_");
        File target = new File(exportRoot, safe);
        for (int i = 1; target.exists(); i++) target = new File(exportRoot, safe + " (" + i + ")");
        try {
            int[] counts = new int[2];
            exportFolderTo(folder.id, target, counts);
            new MaterialAlertDialogBuilder(this)
                    .setIcon(R.drawable.ic_mtrl_export)
                    .setTitle(R.string.block_folders_exported_title)
                    .setMessage(getString(R.string.block_folders_exported_message, counts[0], counts[1], SketchwarePaths.toStoragePath(target.getAbsolutePath())))
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
        } catch (Exception e) {
            SketchwareUtil.toastError(getString(R.string.block_folders_export_failed, e.getMessage()));
        }
    }

    /** Writes one JSON file per palette (same format as the palette "Export" in its blocks screen) plus folder.json. */
    private void exportFolderTo(String folderId, File dir, int[] counts) throws Exception {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("Can't create " + dir);
        org.json.JSONArray paletteArray = new org.json.JSONArray();
        java.util.HashSet<String> usedNames = new java.util.HashSet<>();
        for (int i = 0; i < pallet_listmap.size(); i++) {
            HashMap<String, Object> palette = pallet_listmap.get(i);
            if (!folderId.equals(folders.getPaletteFolder(palette))) continue;
            String name = String.valueOf(palette.get("name"));
            String fileName = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            String unique = fileName;
            for (int n = 1; !usedNames.add(unique.toLowerCase(java.util.Locale.ROOT)); n++) unique = fileName + " (" + n + ")";
            ArrayList<HashMap<String, Object>> blocks = new ArrayList<>();
            String paletteKey = String.valueOf((long) (i + 9));
            for (HashMap<String, Object> block : all_blocks_list) {
                Object p = block.get("palette");
                if (p == null) continue;
                try {
                    if (paletteKey.equals(String.valueOf((long) Double.parseDouble(p.toString())))) blocks.add(block);
                } catch (NumberFormatException ignored) {
                }
            }
            FileUtil.writeFile(new File(dir, unique + ".json").getAbsolutePath(), getGson().toJson(blocks));
            org.json.JSONObject info = new org.json.JSONObject();
            info.put("name", name);
            info.put("color", String.valueOf(palette.get("color")));
            info.put("file", unique + ".json");
            info.put("blocks", blocks.size());
            paletteArray.put(info);
            counts[0]++;
        }
        org.json.JSONArray folderArray = new org.json.JSONArray();
        for (BlockFoldersStore.Folder child : folders.getChildren(folderId)) {
            String childName = child.name.replaceAll("[\\\\/:*?\"<>|]", "_");
            File childDir = new File(dir, childName);
            for (int n = 1; childDir.exists(); n++) childDir = new File(dir, childName + " (" + n + ")");
            exportFolderTo(child.id, childDir, counts);
            folderArray.put(childDir.getName());
            counts[1]++;
        }
        org.json.JSONObject manifest = new org.json.JSONObject();
        BlockFoldersStore.Folder folder = folders.get(folderId);
        manifest.put("name", folder == null ? "" : folder.name);
        manifest.put("palettes", paletteArray);
        manifest.put("folders", folderArray);
        manifest.put("exportedBy", "Sketchware Arena");
        FileUtil.writeFile(new File(dir, "folder.json").getAbsolutePath(), manifest.toString(2));
    }

    // ------------------------------------------------------------------ multi-selection

    private void setSelectionMode(boolean enabled) {
        selectionMode = enabled;
        if (!enabled) selectedPalettes.clear();
        if (enabled) {
            binding.fab.hide();
        } else {
            binding.fab.show();
        }
        if (getSupportActionBar() != null) {
            if (enabled) {
                getSupportActionBar().setHomeAsUpIndicator(R.drawable.ic_mtrl_close);
            } else {
                getSupportActionBar().setHomeAsUpIndicator(null);
            }
        }
        invalidateOptionsMenu();
        if (paletteAdapter != null) paletteAdapter.notifyDataSetChanged();
        refreshCount();
        if (enabled) SketchwareUtil.toast(getString(R.string.block_folders_selection_hint));
    }

    private void toggleSelected(Map<String, Object> palette, int adapterPosition) {
        if (!selectedPalettes.remove(palette)) selectedPalettes.add(palette);
        paletteAdapter.notifyItemChanged(adapterPosition);
        refreshCount();
    }

    private void selectAllInFolder() {
        boolean allSelected = true;
        for (Row row : rows) {
            if (!row.isFolder() && !selectedPalettes.contains(pallet_listmap.get(row.paletteIndex))) {
                allSelected = false;
                break;
            }
        }
        for (Row row : rows) {
            if (row.isFolder()) continue;
            if (allSelected) {
                selectedPalettes.remove(pallet_listmap.get(row.paletteIndex));
            } else {
                selectedPalettes.add(pallet_listmap.get(row.paletteIndex));
            }
        }
        paletteAdapter.notifyDataSetChanged();
        refreshCount();
    }

    private void showSelectionOptions() {
        if (selectedPalettes.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.block_folders_nothing_selected));
            return;
        }
        List<Map<String, Object>> selected = new ArrayList<>();
        for (HashMap<String, Object> palette : pallet_listmap) {
            if (selectedPalettes.contains(palette)) selected.add(palette);
        }
        new OptionsBottomSheet(this)
                .setTitle(getString(R.string.block_folders_selected_count, selected.size()))
                .addOption(R.drawable.ic_mtrl_folder, R.string.block_folders_move_selected, R.string.block_folders_move_selected_desc, () -> showMovePalettesSheet(selected))
                .addOption(R.drawable.ic_mtrl_delete, R.string.block_folders_delete_selected, R.string.block_folders_delete_selected_desc, () ->
                        confirmDeletePalettes(selected, getString(R.string.block_folders_delete_selected)))
                .show();
    }

    // ------------------------------------------------------------------ adapter

    public class PaletteAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private static final int TYPE_FOLDER = 0;
        private static final int TYPE_PALETTE = 1;

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).isFolder() ? TYPE_FOLDER : TYPE_PALETTE;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == TYPE_FOLDER) {
                return new FolderHolder(ItemBlockFolderBinding.inflate(inflater, parent, false));
            }
            return new PaletteHolder(ItemBlockPaletteBinding.inflate(inflater, parent, false));
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Row row = rows.get(position);
            if (holder instanceof FolderHolder folderHolder && row.blocksRow) {
                String folderId = currentFolderId;
                folderHolder.binding.title.setText(R.string.block_folder_blocks_title);
                folderHolder.binding.sub.setText(getString(R.string.blocks_manager_blocks_count, (long) countDirectBlocksIn(folderId)));
                folderHolder.binding.backgroundCard.setAlpha(1f);
                folderHolder.binding.backgroundCard.setOnClickListener(v -> openDirectBlocks(folderId));
                folderHolder.binding.backgroundCard.setOnLongClickListener(v -> {
                    createBlockHere();
                    return true;
                });
                return;
            }
            if (holder instanceof FolderHolder folderHolder) {
                BlockFoldersStore.Folder folder = row.folder;
                folderHolder.binding.title.setText(folder.name);
                folderHolder.binding.sub.setText(getString(R.string.block_folders_folder_summary, countPalettesIn(folder.id), folders.getChildren(folder.id).size()));
                folderHolder.binding.backgroundCard.setAlpha(1f);
                folderHolder.binding.backgroundCard.setOnClickListener(v -> openFolder(folder.id));
                folderHolder.binding.backgroundCard.setOnLongClickListener(v -> {
                    if (selectionMode) {
                        showSelectionOptions();
                    } else {
                        showFolderOptions(folder);
                    }
                    return true;
                });
                return;
            }

            PaletteHolder paletteHolder = (PaletteHolder) holder;
            HashMap<String, Object> palette = pallet_listmap.get(row.paletteIndex);
            String paletteColorValue = String.valueOf(palette.get("color"));
            paletteHolder.binding.title.setText(String.valueOf(palette.get("name")));
            paletteHolder.binding.sub.setText(getString(R.string.blocks_manager_blocks_count, (long) getN(row.paletteIndex + 9)));
            try {
                paletteHolder.binding.color.setBackgroundColor(PropertiesUtil.parseColor(paletteColorValue));
            } catch (Exception ignored) {
            }
            binding.recycleSub.setText(getString(R.string.blocks_manager_blocks_count, (long) getN(-1)));

            boolean checked = selectedPalettes.contains(palette);
            paletteHolder.binding.check.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            paletteHolder.binding.check.setChecked(checked);
            paletteHolder.binding.dragHandler.setVisibility(selectionMode ? View.GONE : View.VISIBLE);

            paletteHolder.binding.backgroundCard.setOnLongClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= rows.size()) return true;
                if (selectionMode) {
                    if (!selectedPalettes.contains(palette)) toggleSelected(palette, pos);
                    showSelectionOptions();
                } else {
                    showPaletteOptions(rows.get(pos).paletteIndex);
                }
                return true;
            });

            paletteHolder.binding.dragHandler.setOnTouchListener((v, event) -> {
                if (event.getAction() == MotionEvent.ACTION_DOWN && !selectionMode) {
                    itemTouchHelper.startDrag(holder);
                }
                return false;
            });

            paletteHolder.binding.backgroundCard.setOnClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= rows.size()) return;
                if (selectionMode) {
                    toggleSelected(pallet_listmap.get(rows.get(pos).paletteIndex), pos);
                    return;
                }
                Intent intent = new Intent(getApplicationContext(), BlocksManagerDetailsActivity.class);
                intent.putExtra("position", String.valueOf((long) (rows.get(pos).paletteIndex + 9)));
                intent.putExtra("dirB", blocks_dir);
                intent.putExtra("dirP", pallet_dir);
                startActivity(intent);
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        class FolderHolder extends RecyclerView.ViewHolder {
            final ItemBlockFolderBinding binding;

            FolderHolder(ItemBlockFolderBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }

        class PaletteHolder extends RecyclerView.ViewHolder {
            final ItemBlockPaletteBinding binding;

            PaletteHolder(ItemBlockPaletteBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}

