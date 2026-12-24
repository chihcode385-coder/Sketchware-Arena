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
    private String importTargetPath, importTargetFolder;
    private boolean importFolderMode;
    private final androidx.activity.result.ActivityResultLauncher<String[]> importJsonLauncher =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    if (importFolderMode) importFolderJson(uri); else importJson(uri);
                }
            });
    private boolean selectionMode;
    private final Set<Map<String, Object>> selectedPalettes = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Sketchware Arena: selected folders (ids) and blocks of the folder (names: the block list is re-read often). */
    private final Set<String> selectedFolders = new java.util.LinkedHashSet<>();
    private final Set<String> selectedBlocks = new java.util.LinkedHashSet<>();
    private final ArrayList<Row> rows = new ArrayList<>();
    private PaletteAdapter paletteAdapter;
    private OnBackPressedCallback backCallback;

    /** One row of the list: a folder, or a palette (by its index in pallet_listmap). */
    private static final class Row {
        final BlockFoldersStore.Folder folder;
        int paletteIndex;
        /** Sketchware Arena: the row of the blocks that are directly in the current folder (no palette). */
        boolean blocksRow;
        /** Sketchware Arena: a block that is directly in the current folder (shown in the folder, not in a sub-folder). */
        HashMap<String, Object> block;

        Row(BlockFoldersStore.Folder folder, int paletteIndex) {
            this.folder = folder;
            this.paletteIndex = paletteIndex;
        }

        /** Folders and the blocks row: everything that isn't a palette (can't be dragged, selected or deleted as one). */
        boolean isFolder() {
            return folder != null || blocksRow;
        }

        boolean isBlock() {
            return block != null;
        }

        boolean isPalette() {
            return !isFolder() && block == null;
        }
    }

    @Override
    public void onCreate(Bundle _savedInstanceState) {
        super.onCreate(_savedInstanceState);
        if (_savedInstanceState != null) {
            importTargetPath = _savedInstanceState.getString("jsonImportPath");
            importTargetFolder = _savedInstanceState.getString("jsonImportFolder");
            importFolderMode = _savedInstanceState.getBoolean("jsonImportFolderMode", false);
        }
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
                if (!from.isPalette() || !to.isPalette()) return false;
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
                        if (!isCurrentlyActive && pos != RecyclerView.NO_POSITION && pos < rows.size() && rows.get(pos).isPalette() && !isDialogShowing) {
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
            binding.paletteCount.setText(getString(R.string.block_folders_selected_count, selectedCount()));
        } else if (!BlockFoldersStore.isRoot(currentFolderId)) {
            int palettes = 0;
            int folderRows = 0;
            int blockRows = 0;
            for (Row row : rows) {
                if (row.isPalette()) palettes++;
                else if (row.isBlock()) blockRows++;
                else folderRows++;
            }
            String summary = getString(R.string.block_folders_folder_summary, palettes, folderRows);
            if (blockRows > 0) summary += " · " + getString(R.string.blocks_manager_blocks_count, (long) blockRows);
            binding.paletteCount.setText(summary);
        } else if (pallet_listmap.isEmpty()) {
            binding.paletteCount.setText(R.string.common_word_no_palettes);
        } else {
            binding.paletteCount.setText(getString(R.string.blocks_manager_palettes_count, pallet_listmap.size()));
        }
        if (getSupportActionBar() != null) {
            if (selectionMode) {
                getSupportActionBar().setTitle(getString(R.string.block_folders_selected_count, selectedCount()));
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
        for (BlockFoldersStore.Folder folder : folders.getChildren(currentFolderId)) {
            rows.add(new Row(folder, -1));
        }
        for (int i = 0; i < pallet_listmap.size(); i++) {
            if (currentFolderId.equals(folders.getPaletteFolder(pallet_listmap.get(i)))) {
                rows.add(new Row(null, i));
            }
        }
        // Sketchware Arena: the blocks of the folder are listed in it (they used to be behind a "Blocks" row that
        // looked like a new sub-folder)
        Set<String> blockNames = new java.util.HashSet<>();
        if (all_blocks_list != null) {
            for (HashMap<String, Object> block : all_blocks_list) {
                if (BlockLanguages.isDirect(block) && currentFolderId.equals(BlockLanguages.folderOf(block, folders))) {
                    Row row = new Row(null, -1);
                    row.block = block;
                    rows.add(row);
                }
                blockNames.add(String.valueOf(block.get("name")));
            }
        }
        // Forget selected items that don't exist anymore
        Set<Map<String, Object>> existing = Collections.newSetFromMap(new IdentityHashMap<>());
        existing.addAll(pallet_listmap);
        selectedPalettes.retainAll(existing);
        selectedBlocks.retainAll(blockNames);
        selectedFolders.removeIf(id -> !folders.exists(id));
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

    /** Sketchware Arena: the AI Block chat; its blocks are saved in the current folder. */
    private void createAiBlock() {
        String content = FileUtil.isExistFile(blocks_dir) ? FileUtil.readFile(blocks_dir) : "";
        if (content.trim().isEmpty()) FileUtil.writeFile(blocks_dir, "[]");
        pro.sketchware.activities.blocksmanager.AiBlockChatActivity.start(this, blocks_dir, currentFolderId, null, null);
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
                .addOption(R.drawable.ic_mtrl_add, R.string.block_json_import_title, R.string.block_json_choose_desc, this::showJsonImportSheet)
                .addOption(R.drawable.ic_mtrl_folder, R.string.block_folders_create_folder,
                        BlockFoldersStore.isRoot(currentFolderId) ? R.string.block_folders_create_folder_desc : R.string.block_folders_create_subfolder_desc,
                        createFolder);
        sheet.show();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("jsonImportPath", importTargetPath);
        state.putString("jsonImportFolder", importTargetFolder);
        state.putBoolean("jsonImportFolderMode", importFolderMode);
    }

    private void showJsonImportSheet() {
        new OptionsBottomSheet(this).setTitle(getString(R.string.block_json_import_title))
                .addOption(R.drawable.ic_mtrl_add, R.string.block_json_blocks_file, R.string.block_json_import_desc, () -> pickJson(false))
                .addOption(R.drawable.ic_mtrl_folder, R.string.block_json_folder_import, R.string.block_json_folder_desc, () -> pickJson(true))
                .show();
    }

    private void pickJson(boolean folder) {
        importTargetPath = blocks_dir; importTargetFolder = currentFolderId; importFolderMode = folder;
        importJsonLauncher.launch(new String[]{"application/json", "text/json", "text/plain", "application/octet-stream"});
    }

    private void importFolderJson(android.net.Uri uri) {
        final String path = importTargetPath == null ? blocks_dir : importTargetPath;
        final String target = importTargetFolder == null ? currentFolderId : importTargetFolder;
        new Thread(() -> {
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                var bundle = pro.sketchware.activities.blocksmanager.BlockFolderJson.parse(
                        pro.sketchware.activities.blocksmanager.BlockJsonImport.read(in));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    try {
                        var plan = prepareFolderJsonImport(path, target, bundle);
                        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this).setTitle(R.string.block_json_folder_import)
                                .setMessage(folderImportSummary(plan))
                                .setNegativeButton(R.string.common_word_cancel, null)
                                .setPositiveButton(R.string.common_word_import, (d,w) -> commitFolderJsonImport(path,target,bundle,false));
                        if (plan.movableDuplicates > 0) dialog.setNeutralButton(R.string.block_folder_restore_existing,
                                (d,w) -> confirmMoveExistingFolderBlocks(path,target,bundle));
                        dialog.show();
                    } catch (Exception e) { showJsonImportError(e); }
                });
            } catch (Exception e) { runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) showJsonImportError(e); }); }
        }, "blocks-folder-json-import").start();
    }

    private pro.sketchware.activities.blocksmanager.BlockFolderJson.Plan prepareFolderJsonImport(String path, String target,
                         pro.sketchware.activities.blocksmanager.BlockFolderJson.Bundle bundle) throws java.io.IOException {
        return prepareFolderJsonImport(path,target,bundle,false);
    }

    private pro.sketchware.activities.blocksmanager.BlockFolderJson.Plan prepareFolderJsonImport(String path, String target,
                         pro.sketchware.activities.blocksmanager.BlockFolderJson.Bundle bundle, boolean moveExisting) throws java.io.IOException {
        // Read fresh destinations for every preview/confirmation, not the lists captured when the picker opened.
        ArrayList<HashMap<String,Object>> all = readJsonImportDestination(path);
        ArrayList<HashMap<String,Object>> palettes = new ArrayList<>();
        if (new File(pallet_dir).exists()) {
            String json = FileUtil.readFile(pallet_dir);
            try {
                if (!JsonParser.parseString(json).isJsonArray()) throw new java.io.IOException("Existing palette file is invalid");
                palettes = getGson().fromJson(json,Helper.TYPE_MAP_LIST);
                if (palettes == null || palettes.contains(null)) throw new java.io.IOException("Existing palette file is invalid");
            } catch (RuntimeException bad) { throw new java.io.IOException("Cannot safely read existing palettes",bad); }
        }
        BlockFoldersStore fresh = new BlockFoldersStore(pallet_dir);
        if (fresh.storageFile().exists()) {
            try {
                JsonElement raw = JsonParser.parseString(FileUtil.readFile(fresh.storageFile().getAbsolutePath()));
                if (!raw.isJsonObject() || !raw.getAsJsonObject().has("folders") || !raw.getAsJsonObject().get("folders").isJsonArray())
                    throw new java.io.IOException("Existing folder file is invalid");
                if (raw.getAsJsonObject().getAsJsonArray("folders").size() != fresh.snapshotRecords().size())
                    throw new java.io.IOException("Existing folder file needs repair before importing");
            } catch (RuntimeException bad) { throw new java.io.IOException("Cannot safely read existing folders",bad); }
        }
        return pro.sketchware.activities.blocksmanager.BlockFolderJson.plan(bundle,all,palettes,fresh.snapshotRecords(),target,builtInImportNames(),moveExisting);
    }

    /** Built-ins only: getExtraBlockData() also includes deleted and unrelated custom-file rows. */
    private Set<String> builtInImportNames() {
        ArrayList<HashMap<String,Object>> builtins = new ArrayList<>();
        mod.hilal.saif.blocks.BlocksHandler.builtInBlocks(builtins);
        Set<String> names = new java.util.HashSet<>();
        for (Map<String,Object> b : builtins) if (b.get("name") != null) names.add(b.get("name").toString());
        return names;
    }

    private String folderImportSummary(pro.sketchware.activities.blocksmanager.BlockFolderJson.Plan plan) {
        return getString(R.string.block_folder_restore_summary,plan.rootName,plan.added,plan.restored,plan.moved,plan.duplicates)
                + (plan.hasChanges ? "" : "\n\n" + getString(R.string.block_folder_nothing_restored));
    }

    private void confirmMoveExistingFolderBlocks(String path,String target,pro.sketchware.activities.blocksmanager.BlockFolderJson.Bundle bundle) {
        try {
            var plan = prepareFolderJsonImport(path,target,bundle,true);
            new MaterialAlertDialogBuilder(this).setTitle(R.string.block_folder_restore_existing)
                    .setMessage(folderImportSummary(plan) + "\n\n" + getString(R.string.block_folder_move_existing_warning))
                    .setNegativeButton(R.string.common_word_cancel,null)
                    .setPositiveButton(R.string.common_word_import,(d,w) -> commitFolderJsonImport(path,target,bundle,true)).show();
        } catch (Exception e) { showJsonImportError(e); }
    }

    private void commitFolderJsonImport(String path, String target, pro.sketchware.activities.blocksmanager.BlockFolderJson.Bundle bundle, boolean moveExisting) {
        try {
            var plan = prepareFolderJsonImport(path,target,bundle,moveExisting);
            if (!plan.hasChanges) {
                new MaterialAlertDialogBuilder(this).setTitle(R.string.block_json_folder_import)
                        .setMessage(R.string.block_folder_nothing_restored).setPositiveButton(android.R.string.ok,null).show();
                return;
            }
            java.util.LinkedHashMap<File,String> files = new java.util.LinkedHashMap<>();
            files.put(new File(path),getGson().toJson(plan.blocks));
            files.put(new File(pallet_dir),getGson().toJson(plan.palettes));
            files.put(new BlockFoldersStore(pallet_dir).storageFile(),getGson().toJson(java.util.Collections.singletonMap("folders",plan.folders)));
            pro.sketchware.activities.blocksmanager.BlockFolderFiles.commit(files);
            readSettings(); refreshList(); BlockLoader.refresh();
            SketchwareUtil.toast(getString(R.string.block_folder_restore_done,plan.added,plan.restored,plan.moved,plan.duplicates),Toast.LENGTH_LONG);
        } catch (Exception e) { showJsonImportError(e); }
    }

    /** SAF works with local files and document providers; validation never executes imported code. */
    private void importJson(android.net.Uri uri) {
        final String path = importTargetPath == null ? blocks_dir : importTargetPath;
        final String target = importTargetFolder == null ? currentFolderId : importTargetFolder;
        new Thread(() -> {
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                ArrayList<HashMap<String,Object>> imported = pro.sketchware.activities.blocksmanager.BlockJsonImport.parse(
                        pro.sketchware.activities.blocksmanager.BlockJsonImport.read(in));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    try {
                        var plan = prepareJsonImport(path, target, imported);
                        new MaterialAlertDialogBuilder(this).setTitle(R.string.block_json_import_title)
                                .setMessage(getString(R.string.block_json_import_confirm, plan.added.size(), plan.duplicates))
                                .setNegativeButton(R.string.common_word_cancel, null)
                                .setPositiveButton(R.string.common_word_import, (d, w) -> commitJsonImport(path, target, imported))
                                .show();
                    } catch (Exception e) { showJsonImportError(e); }
                });
            } catch (Exception e) {
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) showJsonImportError(e); });
            }
        }, "blocks-json-import").start();
    }

    private ArrayList<HashMap<String,Object>> readJsonImportDestination(String path) throws java.io.IOException {
        if (!Objects.equals(path, blocks_dir)) throw new java.io.IOException("Blocks location changed; select the file again");
        if (!new File(path).exists()) return new ArrayList<>();
        String json = FileUtil.readFile(path);
        try {
            if (!JsonParser.parseString(json).isJsonArray()) throw new java.io.IOException("Existing block file is not an array");
            ArrayList<HashMap<String,Object>> list = getGson().fromJson(json, Helper.TYPE_MAP_LIST);
            if (list == null || list.contains(null)) throw new java.io.IOException("Existing block file is invalid");
            return list;
        } catch (RuntimeException bad) { throw new java.io.IOException("Existing block file cannot be read safely", bad); }
    }

    private pro.sketchware.activities.blocksmanager.BlockJsonImport.Plan prepareJsonImport(String path, String target,
                    ArrayList<HashMap<String,Object>> imported) throws java.io.IOException {
        if (!BlockFoldersStore.isRoot(target) && !folders.exists(target)) throw new java.io.IOException("Destination folder no longer exists");
        Set<String> names = new java.util.HashSet<>();
        for (Map<String,Object> b : readJsonImportDestination(path)) if (b.get("name") != null) names.add(b.get("name").toString());
        names.addAll(builtInImportNames());
        return pro.sketchware.activities.blocksmanager.BlockJsonImport.plan(imported, names, target);
    }

    private void commitJsonImport(String path, String target, ArrayList<HashMap<String,Object>> imported) {
        try {
            // Re-evaluate duplicates at confirmation time, never replace a block created meanwhile.
            var plan = prepareJsonImport(path, target, imported);
            if (!plan.added.isEmpty()) {
                ArrayList<HashMap<String,Object>> all = readJsonImportDestination(path); all.addAll(plan.added);
                File file = new File(path); File parent = file.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new java.io.IOException("Cannot create blocks folder");
                android.util.AtomicFile atomic = new android.util.AtomicFile(file);
                java.io.FileOutputStream out = null;
                try {
                    out = atomic.startWrite(); out.write(getGson().toJson(all).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    atomic.finishWrite(out);
                } catch (Exception failure) { if (out != null) atomic.failWrite(out); throw failure; }
                all_blocks_list = all; BlockLoader.refresh(); rebuildRows();
            }
            SketchwareUtil.toast(getString(R.string.block_json_import_done, plan.added.size(), plan.duplicates), Toast.LENGTH_LONG);
        } catch (Exception e) { showJsonImportError(e); }
    }

    private void showJsonImportError(Exception e) {
        new MaterialAlertDialogBuilder(this).setTitle(R.string.blocks_manager_invalid_json_file)
                .setMessage(String.valueOf(e.getMessage())).setPositiveButton(android.R.string.ok, null).show();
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

    /** One portable JSON, including direct blocks, legacy palettes and the entire child hierarchy. */
    private void exportFolder(BlockFoldersStore.Folder folder) {
        try {
            readSettings(); refreshList();
            String json = pro.sketchware.activities.blocksmanager.BlockFolderJson.export(folder.id,all_blocks_list,pallet_listmap,folders.snapshotRecords());
            File root = new File(SketchwarePaths.getRoot(), "resources/block/export");
            String safe = folder.name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (safe.isEmpty() || safe.equals(".") || safe.equals("..")) safe = "blocks-folder";
            File target = new File(root,safe + ".json");
            for (int i=2; target.exists(); i++) target = new File(root,safe + " (" + i + ").json");
            java.util.LinkedHashMap<File,String> files = new java.util.LinkedHashMap<>();files.put(target,json);
            pro.sketchware.activities.blocksmanager.BlockFolderFiles.commit(files);
            var bundle = pro.sketchware.activities.blocksmanager.BlockFolderJson.parse(json);
            new MaterialAlertDialogBuilder(this).setIcon(R.drawable.ic_mtrl_export).setTitle(R.string.block_folders_exported_title)
                    .setMessage(getString(R.string.block_json_folder_exported,bundle.blockCount,bundle.folderCount,
                            SketchwarePaths.toStoragePath(target.getAbsolutePath())))
                    .setPositiveButton(R.string.common_word_ok,null).show();
        } catch (Exception e) { SketchwareUtil.toastError(getString(R.string.block_folders_export_failed,e.getMessage())); }
    }

    // ------------------------------------------------------------------ multi-selection

    private void setSelectionMode(boolean enabled) {
        selectionMode = enabled;
        if (!enabled) {
            selectedPalettes.clear();
            selectedFolders.clear();
            selectedBlocks.clear();
        }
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

    private int selectedCount() {
        return selectedPalettes.size() + selectedFolders.size() + selectedBlocks.size();
    }

    private boolean isSelected(Row row) {
        if (row.folder != null) return selectedFolders.contains(row.folder.id);
        if (row.block != null) return selectedBlocks.contains(String.valueOf(row.block.get("name")));
        if (row.isPalette()) return selectedPalettes.contains(pallet_listmap.get(row.paletteIndex));
        return false;
    }

    private void setSelected(Row row, boolean selected) {
        if (row.folder != null) {
            if (selected) selectedFolders.add(row.folder.id);
            else selectedFolders.remove(row.folder.id);
        } else if (row.block != null) {
            String name = String.valueOf(row.block.get("name"));
            if (selected) selectedBlocks.add(name);
            else selectedBlocks.remove(name);
        } else if (row.isPalette()) {
            HashMap<String, Object> palette = pallet_listmap.get(row.paletteIndex);
            if (selected) selectedPalettes.add(palette);
            else selectedPalettes.remove(palette);
        }
    }

    private void toggleRow(int adapterPosition) {
        if (adapterPosition < 0 || adapterPosition >= rows.size()) return;
        Row row = rows.get(adapterPosition);
        setSelected(row, !isSelected(row));
        paletteAdapter.notifyItemChanged(adapterPosition);
        refreshCount();
    }

    /** Long press on an item: selection mode with this item selected. */
    private void startSelection(int adapterPosition) {
        if (!selectionMode) setSelectionMode(true);
        if (adapterPosition >= 0 && adapterPosition < rows.size() && !isSelected(rows.get(adapterPosition))) toggleRow(adapterPosition);
    }

    private void selectAllInFolder() {
        boolean allSelected = true;
        for (Row row : rows) {
            if (!row.blocksRow && !isSelected(row)) {
                allSelected = false;
                break;
            }
        }
        for (Row row : rows) {
            if (!row.blocksRow) setSelected(row, !allSelected);
        }
        paletteAdapter.notifyDataSetChanged();
        refreshCount();
    }

    private void showSelectionOptions() {
        if (selectedCount() == 0) {
            SketchwareUtil.toast(getString(R.string.block_folders_nothing_selected));
            return;
        }
        new OptionsBottomSheet(this)
                .setTitle(getString(R.string.block_folders_selected_count, selectedCount()))
                .setSubtitle(selectionSummary())
                .addOption(R.drawable.ic_mtrl_drive_file_move, R.string.block_folders_move_selected, R.string.block_folders_move_selected_desc, this::showMoveSelectionSheet)
                .addOption(R.drawable.ic_mtrl_delete, R.string.block_folders_delete_selected, R.string.block_folders_delete_selected_desc, this::confirmDeleteSelection)
                .show();
    }

    private String selectionSummary() {
        return getString(R.string.block_multi_summary, selectedFolders.size(), selectedPalettes.size(), selectedBlocks.size());
    }

    private List<HashMap<String, Object>> selectedBlockMaps() {
        List<HashMap<String, Object>> list = new ArrayList<>();
        if (all_blocks_list == null) return list;
        for (HashMap<String, Object> block : all_blocks_list) {
            if (BlockLanguages.isDirect(block) && selectedBlocks.contains(String.valueOf(block.get("name")))) list.add(block);
        }
        return list;
    }

    /** Moves the selected folders, palettes and blocks to one folder. */
    private void showMoveSelectionSheet() {
        Set<String> excluded = new java.util.HashSet<>();
        for (String id : selectedFolders) {
            if (folders.exists(id)) excluded.addAll(folders.getSubtree(id));
        }
        new MoveToBlockFolderSheet(this, folders, getString(R.string.block_folders_move_selected), selectionSummary(),
                "*multiple*", excluded.isEmpty() ? null : excluded,
                (parent, onCreated) -> showFolderNameDialog(null, parent, onCreated),
                target -> {
                    int moved = 0;
                    int failed = 0;
                    for (String id : new ArrayList<>(selectedFolders)) {
                        BlockFoldersStore.Folder folder = folders.get(id);
                        if (folder == null) continue;
                        String parent = folder.parentId == null ? BlockFoldersStore.ROOT : folder.parentId;
                        if (parent.equals(BlockFoldersStore.isRoot(target) ? BlockFoldersStore.ROOT : target)) {
                            moved++;
                            continue;
                        }
                        if (folders.nameExists(target, folder.name, folder.id) || !folders.move(folder.id, target)) {
                            failed++;
                        } else {
                            moved++;
                        }
                    }
                    for (Map<String, Object> palette : selectedPalettes) {
                        BlockFoldersStore.setPaletteFolder(palette, target);
                        moved++;
                    }
                    List<HashMap<String, Object>> blocks = selectedBlockMaps();
                    for (HashMap<String, Object> block : blocks) {
                        BlockLanguages.setFolder(block, target);
                        moved++;
                    }
                    if (!selectedPalettes.isEmpty()) savePalettes();
                    if (!blocks.isEmpty()) {
                        saveBlocks();
                        BlockLoader.refresh();
                    }
                    setSelectionMode(false);
                    rebuildRows();
                    SketchwareUtil.toast(getString(R.string.block_folders_moved, moved,
                            BlockFoldersStore.isRoot(target) ? getString(R.string.block_folders_root) : buildFolderPath(target)));
                    if (failed > 0) SketchwareUtil.toastError(getString(R.string.block_multi_move_failed, failed));
                }).show();
    }

    /** Deletes the selected folders (with their contents), palettes and blocks. */
    private void confirmDeleteSelection() {
        Set<String> subtree = new java.util.HashSet<>();
        for (String id : selectedFolders) {
            if (folders.exists(id)) subtree.addAll(folders.getSubtree(id));
        }
        Set<Map<String, Object>> palettes = Collections.newSetFromMap(new IdentityHashMap<>());
        palettes.addAll(selectedPalettes);
        for (HashMap<String, Object> palette : pallet_listmap) {
            if (subtree.contains(folders.getPaletteFolder(palette))) palettes.add(palette);
        }
        List<HashMap<String, Object>> blocks = selectedBlockMaps();
        if (all_blocks_list != null) {
            for (HashMap<String, Object> block : all_blocks_list) {
                if (BlockLanguages.isDirect(block) && subtree.contains(BlockLanguages.folderOf(block, folders)) && !blocks.contains(block)) {
                    blocks.add(block);
                }
            }
        }
        int paletteBlocks = 0;
        for (Map<String, Object> palette : palettes) {
            int index = indexOfIdentity(palette);
            if (index >= 0) paletteBlocks += (int) getN(index + 9);
        }
        String message = getString(R.string.block_multi_delete_message, selectedFolders.size(), palettes.size(),
                blocks.size() + paletteBlocks);
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_mtrl_delete)
                .setTitle(getString(R.string.block_folders_delete_selected) + " (" + selectedCount() + ")")
                .setMessage(message)
                .setPositiveButton(R.string.block_move_to_bin, (d, w) -> deleteSelection(selectedFolders, palettes, blocks, true))
                .setNeutralButton(R.string.blocks_manager_delete_permanently, (d, w) -> deleteSelection(selectedFolders, palettes, blocks, false))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void deleteSelection(Set<String> folderIds, Set<Map<String, Object>> palettes, List<HashMap<String, Object>> blocks, boolean toRecycleBin) {
        List<String> ids = new ArrayList<>(folderIds);
        if (!blocks.isEmpty()) {
            if (toRecycleBin) {
                for (HashMap<String, Object> block : blocks) {
                    block.put("palette", "-1");
                    BlockLanguages.setFolder(block, BlockFoldersStore.ROOT);
                }
            } else {
                Set<Map<String, Object>> remove = Collections.newSetFromMap(new IdentityHashMap<>());
                remove.addAll(blocks);
                all_blocks_list.removeIf(remove::contains);
            }
            saveBlocks();
        }
        for (String id : ids) {
            if (folders.exists(id)) folders.delete(id, false, pallet_listmap);
        }
        List<Integer> indexes = new ArrayList<>();
        for (Map<String, Object> palette : palettes) {
            int index = indexOfIdentity(palette);
            if (index >= 0) indexes.add(index);
        }
        if (indexes.isEmpty()) {
            setSelectionMode(false);
            readSettings();
            refreshList();
            BlockLoader.refresh();
            SketchwareUtil.toast(getString(R.string.block_folders_deleted, ids.size() + blocks.size()));
        } else {
            deletePalettes(indexes, toRecycleBin);
            BlockLoader.refresh();
        }
    }

    // ------------------------------------------------------------------ Sketchware Arena: blocks in folders

    private int indexOfBlock(Map<String, Object> block) {
        String name = String.valueOf(block.get("name"));
        for (int i = 0; i < all_blocks_list.size(); i++) {
            if (all_blocks_list.get(i) == block) return i;
        }
        for (int i = 0; i < all_blocks_list.size(); i++) {
            if (name.equals(String.valueOf(all_blocks_list.get(i).get("name")))) return i;
        }
        return -1;
    }

    private void editBlock(Map<String, Object> block) {
        int index = indexOfBlock(block);
        if (index < 0) return;
        Intent intent = new Intent(getApplicationContext(), BlocksManagerCreatorActivity.class);
        intent.putExtra("mode", "edit");
        intent.putExtra("color", String.valueOf(block.get("color")));
        intent.putExtra("path", blocks_dir);
        intent.putExtra("pos", String.valueOf(index));
        startActivity(intent);
    }

    private void showBlockOptions(HashMap<String, Object> block, int adapterPosition) {
        String name = String.valueOf(block.get("name"));
        new OptionsBottomSheet(this)
                .setTitle(name)
                .setSubtitle(String.valueOf(block.get("spec")))
                .addOption(R.drawable.ic_mtrl_edit, getString(R.string.common_word_edit), null, () -> editBlock(block))
                .addOption(R.drawable.ic_mtrl_ai, getString(R.string.block_ai_modify), getString(R.string.block_ai_modify_desc),
                        () -> pro.sketchware.activities.blocksmanager.BlockAiActions.modify(this, blocks_dir, block))
                .addOption(R.drawable.ic_mtrl_bug_report, getString(R.string.block_ai_report), getString(R.string.block_ai_report_desc),
                        () -> pro.sketchware.activities.blocksmanager.BlockAiActions.fixError(this, blocks_dir, block))
                .addOption(R.drawable.ic_mtrl_science, getString(R.string.block_ai_test), getString(R.string.block_ai_test_desc),
                        () -> pro.sketchware.activities.blocksmanager.BlockAiActions.test(this, blocks_dir, block))
                .addOption(R.drawable.ic_mtrl_drive_file_move, getString(R.string.block_folder_move_block), null, () -> {
                    selectedBlocks.clear();
                    selectedFolders.clear();
                    selectedPalettes.clear();
                    selectedBlocks.add(name);
                    showMoveSelectionSheet();
                })
                .addOption(R.drawable.ic_mtrl_checklist, getString(R.string.block_multi_select), getString(R.string.block_multi_select_desc),
                        () -> startSelection(adapterPosition))
                .addOption(R.drawable.ic_mtrl_delete, getString(R.string.common_word_delete), null, () -> new MaterialAlertDialogBuilder(this)
                        .setIcon(R.drawable.ic_mtrl_delete)
                        .setTitle(R.string.blocks_manager_delete_block_title)
                        .setMessage(R.string.blocks_manager_delete_block_message)
                        .setPositiveButton(R.string.common_word_recycle_bin, (d, w) ->
                                deleteSelection(Collections.emptySet(), Collections.emptySet(), new ArrayList<>(Collections.singletonList(block)), true))
                        .setNeutralButton(R.string.blocks_manager_delete_permanently, (d, w) ->
                                deleteSelection(Collections.emptySet(), Collections.emptySet(), new ArrayList<>(Collections.singletonList(block)), false))
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show())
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
                String sub = getString(R.string.block_folders_folder_summary, countPalettesIn(folder.id), folders.getChildren(folder.id).size());
                int direct = countDirectBlocksIn(folder.id);
                if (direct > 0) sub += " · " + getString(R.string.blocks_manager_blocks_count, (long) direct);
                folderHolder.binding.sub.setText(sub);
                folderHolder.binding.backgroundCard.setAlpha(1f);
                folderHolder.binding.check.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
                folderHolder.binding.check.setChecked(selectedFolders.contains(folder.id));
                folderHolder.binding.arrow.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
                folderHolder.binding.backgroundCard.setOnClickListener(v -> {
                    if (selectionMode) {
                        toggleRow(holder.getBindingAdapterPosition());
                    } else {
                        openFolder(folder.id);
                    }
                });
                folderHolder.binding.backgroundCard.setOnLongClickListener(v -> {
                    int pos = holder.getBindingAdapterPosition();
                    if (selectionMode) {
                        if (pos >= 0 && pos < rows.size() && !isSelected(rows.get(pos))) toggleRow(pos);
                        showSelectionOptions();
                    } else {
                        showFolderOptions(folder);
                    }
                    return true;
                });
                return;
            }

            if (row.isBlock()) {
                PaletteHolder blockHolder = (PaletteHolder) holder;
                HashMap<String, Object> block = row.block;
                blockHolder.binding.title.setText(String.valueOf(block.get("name")));
                String spec = String.valueOf(block.get("spec"));
                String language = BlockLanguages.of(block);
                blockHolder.binding.sub.setText((BlockLanguages.JAVA.equals(language) ? "" : getString(BlockLanguages.title(language)) + " · ") + spec);
                try {
                    blockHolder.binding.color.setBackgroundColor(PropertiesUtil.parseColor(String.valueOf(block.get("color"))));
                } catch (Exception e) {
                    blockHolder.binding.color.setBackgroundColor(Color.parseColor(BlockLanguages.DEFAULT_COLOR));
                }
                blockHolder.binding.check.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
                blockHolder.binding.check.setChecked(isSelected(row));
                blockHolder.binding.dragHandler.setVisibility(View.GONE);
                blockHolder.binding.dragHandler.setOnTouchListener(null);
                blockHolder.binding.backgroundCard.setOnClickListener(v -> {
                    if (selectionMode) {
                        toggleRow(holder.getBindingAdapterPosition());
                    } else {
                        editBlock(block);
                    }
                });
                blockHolder.binding.backgroundCard.setOnLongClickListener(v -> {
                    int pos = holder.getBindingAdapterPosition();
                    if (selectionMode) {
                        if (pos >= 0 && pos < rows.size() && !isSelected(rows.get(pos))) toggleRow(pos);
                        showSelectionOptions();
                    } else {
                        showBlockOptions(block, pos);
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
                    if (!isSelected(rows.get(pos))) toggleRow(pos);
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
                    toggleRow(pos);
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

