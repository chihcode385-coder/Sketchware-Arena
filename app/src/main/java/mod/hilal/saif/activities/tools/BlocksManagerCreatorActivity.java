package mod.hilal.saif.activities.tools;

import static pro.sketchware.utility.GsonUtils.getGson;

import android.annotation.SuppressLint;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.besome.sketch.lib.ui.ColorPickerDialog;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.JsonParseException;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.Rs;
import mod.hey.studios.util.Helper;
import mod.hilal.saif.lib.PCP;
import pro.sketchware.R;
import pro.sketchware.activities.blocksmanager.BlockFoldersStore;
import pro.sketchware.activities.blocksmanager.BlockAttachments;
import pro.sketchware.activities.blocksmanager.BlockLanguages;
import pro.sketchware.activities.blocksmanager.MoveToBlockFolderSheet;
import pro.sketchware.databinding.ActivityBlocksManagerCreatorBinding;
import pro.sketchware.lib.base.BaseTextWatcher;
import pro.sketchware.lib.highlighter.SimpleHighlighter;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.PropertiesUtil;
import pro.sketchware.utility.SketchwareUtil;

public class BlocksManagerCreatorActivity extends BaseAppCompatActivity {

    private static final Pattern PARAM_PATTERN = Pattern.compile("%m(?!\\.[\\w]+)");
    private final ArrayList<String> id_detector = new ArrayList<>();
    private ActivityBlocksManagerCreatorBinding binding;
    private ArrayList<HashMap<String, Object>> blocksList = new ArrayList<>();
    /**
     * Current mode of this activity, "edit" if editing a block, "add" if creating a new block and "insert" if inserting a block above another
     */
    private String mode = "";
    /**
     * Position of current editing/adding/inserting block in palette
     */
    private int blockPosition = 0;
    private String palletColour = "";
    private String path = "";
    /** Sketchware Arena: language of the block's code, and its folder if it is directly in a folder (no palette). */
    private String language = BlockLanguages.JAVA;
    private String folderId = BlockFoldersStore.ROOT;
    private boolean direct;
    private BlockFoldersStore folderStore;
    /** Sketchware Arena: files that come with the block (name → content), see BlockAttachments. */
    private final java.util.LinkedHashMap<String, String> blockFiles = new java.util.LinkedHashMap<>();
    private final androidx.activity.result.ActivityResultLauncher<String[]> importFileLauncher = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), this::onFileImported);

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ActivityBlocksManagerCreatorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        initialize();
        initializeLogic();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        binding = null;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void initialize() {
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayShowTitleEnabled(true);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        toolbar.setNavigationOnClickListener(view -> onBackPressed());

        binding.name.addTextChangedListener(new BaseTextWatcher() {
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                String string = s.toString();
                if (!id_detector.contains(string)) {
                    binding.nameLayout.setError(null);
                    binding.nameLayout.setErrorEnabled(false);
                    binding.save.setEnabled(true);
                } else if (!mode.equals("edit")) {
                    binding.nameLayout.setError(getString(R.string.blocks_manager_block_name_in_use));
                    binding.nameLayout.setErrorEnabled(true);
                    binding.save.setEnabled(false);
                } else {
                    HashMap<String, Object> savedBlocksListBlock = blocksList.get(blockPosition);
                    Object blockNameObject = savedBlocksListBlock.get("name");

                    if (!string.equals(blockNameObject)) {
                        binding.nameLayout.setError(getString(R.string.blocks_manager_block_name_in_use));
                        binding.nameLayout.setErrorEnabled(true);
                        binding.save.setEnabled(false);
                    }
                }
            }
        });

        binding.type.setOnClickListener(view -> binding.selectType.performClick());
        binding.selectType.setOnClickListener(v -> {
            List<String> types = Arrays.asList(
                    "regular", "c", "e", "s", "b",
                    "d", "v", "a", "f", "l", "p", "h"
            );
            List<String> choices = Arrays.asList(
                    getString(R.string.blocks_manager_block_type_regular),
                    getString(R.string.blocks_manager_block_type_if),
                    getString(R.string.blocks_manager_block_type_if_else),
                    getString(R.string.blocks_manager_block_type_string),
                    getString(R.string.blocks_manager_block_type_boolean),
                    getString(R.string.blocks_manager_block_type_number),
                    getString(R.string.blocks_manager_block_type_variable),
                    getString(R.string.blocks_manager_block_type_map),
                    getString(R.string.blocks_manager_block_type_stop),
                    getString(R.string.blocks_manager_block_type_list),
                    getString(R.string.blocks_manager_block_type_component),
                    getString(R.string.blocks_manager_block_type_header)
            );
            AtomicInteger choice = new AtomicInteger();
            new MaterialAlertDialogBuilder(this).setTitle(R.string.common_word_block_type)
                    .setSingleChoiceItems(choices.toArray(new String[0]),
                            types.indexOf(Helper.getText(binding.type)), (dialog, which) -> choice.set(which))
                    .setPositiveButton(R.string.common_word_save, (dialog, which) -> binding.type.setText(types.get(choice.get())))
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .create().show();
        });

        binding.type.addTextChangedListener(new BaseTextWatcher() {
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (s.toString().equals("e")) {
                    AutoTransition transition = new AutoTransition();
                    transition.setDuration(300L);
                    TransitionManager.beginDelayedTransition(binding.scrollView, transition);
                    binding.spec2Layout.setVisibility(View.VISIBLE);
                } else {
                    AutoTransition transition = new AutoTransition();
                    transition.setDuration(300L);
                    TransitionManager.beginDelayedTransition(binding.scrollView, transition);
                    binding.spec2Layout.setVisibility(View.GONE);
                }
                updateBlockSpec(s.toString(), Helper.getText(binding.colour));
            }
        });

        binding.spec.addTextChangedListener(new BaseTextWatcher() {
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateBlockSpec(Helper.getText(binding.type), Helper.getText(binding.colour));
            }
        });

        binding.openColorPalette.setOnClickListener(v -> {
            String color = binding.colour.getText().toString();
            int hexColor = PropertiesUtil.isHexColor(color) ? PropertiesUtil.parseColor(color) : 0;
            ColorPickerDialog colorPickerDialog = new ColorPickerDialog(this, hexColor, false, false);
            colorPickerDialog.a(new PCP(binding.colour));
            colorPickerDialog.showAtLocation(v, Gravity.CENTER, 0, 0);
        });

        binding.colour.addTextChangedListener(new BaseTextWatcher() {
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!PropertiesUtil.isHexColor(s.toString())) {
                    binding.colourLayout.setError(getString(R.string.blocks_manager_invalid_hex_color));
                    binding.colourLayout.setErrorEnabled(true);
                } else {
                    binding.colourLayout.setError(null);
                    binding.colourLayout.setErrorEnabled(false);
                }
                updateBlockSpec(Helper.getText(binding.type), s.toString());
            }
        });

        binding.cancel.setOnClickListener(Helper.getBackPressedClickListener(this));
        binding.save.setOnClickListener(v -> {
            if (!PropertiesUtil.isHexColor(Helper.getText(binding.colour))) {
                SketchwareUtil.showMessage(getApplicationContext(), getString(R.string.blocks_manager_invalid_hex_color));
                return;
            }
            Matcher matcher = PARAM_PATTERN.matcher(Helper.getText(binding.spec));
            if (matcher.find()) {
                SketchwareUtil.showMessage(getApplicationContext(), getString(R.string.blocks_manager_invalid_block_params));
                return;
            }
            if (Helper.getText(binding.type).isEmpty()) {
                binding.type.setText(" ");
            }
            if (mode.equals("add")) {
                addBlock();
            }
            if (mode.equals("insert")) {
                insertBlockAt(blockPosition);
            }
            if (mode.equals("edit")) {
                editBlock(blockPosition);
            }
        });

        binding.reset.setOnClickListener(v -> binding.colour.setText(palletColour));
        binding.languageGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.language_kotlin) {
                language = BlockLanguages.KOTLIN;
            } else if (checkedId == R.id.language_dart) {
                language = BlockLanguages.DART;
            } else {
                language = BlockLanguages.JAVA;
            }
            binding.languageHint.setText(switch (language) {
                case BlockLanguages.KOTLIN -> R.string.block_language_hint_kotlin;
                case BlockLanguages.DART -> R.string.block_language_hint_dart;
                default -> R.string.block_language_hint;
            });
            updateAttachmentHints();
        });
        binding.blockFilesAdd.setOnClickListener(v -> editBlockFile(null));
        binding.blockFilesImport.setOnClickListener(v -> {
            try {
                importFileLauncher.launch(new String[]{"*/*"});
            } catch (Exception e) {
                SketchwareUtil.toastError(String.valueOf(e.getMessage()));
            }
        });
        binding.folder.setOnClickListener(v -> showFolderPicker());
        binding.folderLayout.setEndIconOnClickListener(v -> showFolderPicker());
        binding.spec.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    break;

                case MotionEvent.ACTION_UP:
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                    break;
            }
            v.onTouchEvent(event);
            return true;
        });
    }

    // ------------------------------------------------------------------ Sketchware Arena: block files + library

    private void updateAttachmentHints() {
        if (binding == null) return;
        boolean dart = BlockLanguages.DART.equals(language);
        binding.blockFilesHint.setText(dart ? R.string.block_files_hint_dart : R.string.block_files_hint_java);
        binding.dependencies.setHint(dart ? R.string.block_library_hint_dart : R.string.block_library_hint);
        renderBlockFiles();
    }

    private void renderBlockFiles() {
        if (binding == null) return;
        binding.blockFilesHolder.removeAllViews();
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        for (java.util.Map.Entry<String, String> file : blockFiles.entrySet()) {
            String name = file.getKey();
            boolean fits = BlockAttachments.fitsLanguage(name, language);
            com.google.android.material.card.MaterialCardView card = new com.google.android.material.card.MaterialCardView(this, null,
                    com.google.android.material.R.attr.materialCardViewOutlinedStyle);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(pad * 2, pad, pad, pad);
            TextView label = new TextView(this);
            int lines = file.getValue().isEmpty() ? 0 : file.getValue().split("\n", -1).length;
            label.setText(name + "  ·  " + getString(R.string.block_files_lines, lines)
                    + (fits ? "" : "\n" + getString(R.string.block_files_other_language)));
            label.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            com.google.android.material.button.MaterialButton remove = new com.google.android.material.button.MaterialButton(this, null,
                    com.google.android.material.R.attr.materialIconButtonStyle);
            remove.setIconResource(R.drawable.ic_mtrl_delete);
            remove.setContentDescription(getString(R.string.common_word_delete));
            remove.setOnClickListener(v -> {
                blockFiles.remove(name);
                renderBlockFiles();
            });
            row.addView(remove);
            card.addView(row);
            card.setOnClickListener(v -> editBlockFile(name));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = pad / 2;
            binding.blockFilesHolder.addView(card, lp);
        }
    }

    /** Adds ({@code oldName} null) or edits a file of the block. */
    private void editBlockFile(@androidx.annotation.Nullable String oldName) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        com.google.android.material.textfield.TextInputLayout nameLayout = new com.google.android.material.textfield.TextInputLayout(this);
        nameLayout.setHint(getString(R.string.block_files_name_hint, String.join(" / ", BlockAttachments.extensions(language))));
        com.google.android.material.textfield.TextInputEditText name = new com.google.android.material.textfield.TextInputEditText(nameLayout.getContext());
        name.setSingleLine(true);
        nameLayout.addView(name);
        box.addView(nameLayout);
        com.google.android.material.textfield.TextInputLayout contentLayout = new com.google.android.material.textfield.TextInputLayout(this);
        contentLayout.setHint(getString(R.string.block_files_content_hint));
        com.google.android.material.textfield.TextInputEditText content = new com.google.android.material.textfield.TextInputEditText(contentLayout.getContext());
        content.setMinLines(8);
        content.setMaxLines(18);
        content.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        content.setTypeface(android.graphics.Typeface.MONOSPACE);
        content.setTextSize(13);
        content.setHorizontallyScrolling(true);
        content.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        contentLayout.addView(content);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = pad / 2;
        box.addView(contentLayout, lp);
        if (oldName != null) {
            name.setText(oldName);
            content.setText(blockFiles.get(oldName));
        } else {
            name.setText(BlockLanguages.DART.equals(language) ? "helper.dart"
                    : BlockLanguages.KOTLIN.equals(language) ? "Helper.kt" : "Helper.java");
        }
        androidx.core.widget.NestedScrollView scroll = new androidx.core.widget.NestedScrollView(this);
        scroll.addView(box);
        androidx.appcompat.app.AlertDialog dialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(oldName == null ? R.string.block_files_add : R.string.block_files_edit)
                .setView(scroll)
                .setPositiveButton(R.string.common_word_save, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String fileName = BlockAttachments.safeName(Helper.getText(name));
            if (fileName.isEmpty() || !BlockAttachments.fitsLanguage(fileName, language)) {
                nameLayout.setError(getString(R.string.block_files_bad_name, String.join(" / ", BlockAttachments.extensions(language))));
                return;
            }
            if (!fileName.equals(oldName) && blockFiles.containsKey(fileName)) {
                nameLayout.setError(getString(R.string.block_files_name_exists));
                return;
            }
            String text = content.getText() == null ? "" : content.getText().toString();
            if (oldName != null && !oldName.equals(fileName)) {
                java.util.LinkedHashMap<String, String> copy = new java.util.LinkedHashMap<>();
                for (java.util.Map.Entry<String, String> e : blockFiles.entrySet()) {
                    if (e.getKey().equals(oldName)) copy.put(fileName, text);
                    else copy.put(e.getKey(), e.getValue());
                }
                blockFiles.clear();
                blockFiles.putAll(copy);
            } else {
                blockFiles.put(fileName, text);
            }
            renderBlockFiles();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void onFileImported(@androidx.annotation.Nullable android.net.Uri uri) {
        if (uri == null) return;
        try {
            String fileName = null;
            try (android.database.Cursor c = getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) fileName = c.getString(0);
            }
            if (fileName == null) fileName = uri.getLastPathSegment();
            fileName = BlockAttachments.safeName(fileName);
            if (fileName.isEmpty() || !BlockAttachments.fitsLanguage(fileName, language)) {
                SketchwareUtil.toastError(getString(R.string.block_files_bad_name, String.join(" / ", BlockAttachments.extensions(language))));
                return;
            }
            String text;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("Can't read " + fileName);
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    if (out.size() > 2 * 1024 * 1024) throw new java.io.IOException("The file is too big (max 2 MB)");
                }
                text = out.toString("UTF-8");
            }
            blockFiles.put(fileName, text);
            renderBlockFiles();
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    private void putAttachments(HashMap<String, Object> block) {
        BlockAttachments.put(block, blockFiles, Helper.getText(binding.dependencies));
    }

    private void initializeLogic() {
        inputProperties();
        addParameters();
        receiveIntents();
        updateAttachmentHints();
        new SimpleHighlighter(binding.code);

        {
            View view = binding.content;
            int left = view.getPaddingLeft();
            int top = view.getPaddingTop();
            int right = view.getPaddingRight();
            int bottom = view.getPaddingBottom();

            ViewCompat.setOnApplyWindowInsetsListener(view, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(left + insets.left, top, right + insets.right, bottom + insets.bottom);
                return i;
            });
        }

        {
            View view = binding.appBarLayout;
            int left = view.getPaddingLeft();
            int top = view.getPaddingTop();
            int right = view.getPaddingRight();
            int bottom = view.getPaddingBottom();

            ViewCompat.setOnApplyWindowInsetsListener(view, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(left + insets.left, top + insets.top, right + insets.right, bottom + insets.bottom);
                return i;
            });
        }
    }

    private View addBlockMenu(String menu, String name) {
        TextView textView = new TextView(this);
        textView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        textView.setPadding(
                (int) SketchwareUtil.getDip(8),
                0,
                (int) SketchwareUtil.getDip(8),
                0
        );
        textView.setTextColor(MaterialColors.getColor(textView, R.attr.colorPrimary));
        textView.setText(name);
        textView.setTextSize(14.0f);
        textView.setTypeface(Typeface.DEFAULT_BOLD);
        textView.setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder(Helper.getText(binding.spec));
            int selectionStart = binding.spec.getSelectionStart();
            sb.insert(selectionStart, menu);
            binding.spec.setText(sb);
            binding.spec.setSelection(selectionStart + menu.length());
        });
        return textView;
    }

    private void inputProperties() {
        binding.name.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        binding.name.setMaxLines(1);
        binding.type.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        binding.type.setMaxLines(1);
        binding.typename.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        binding.typename.setMaxLines(1);
        binding.spec.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        binding.spec.setMaxLines(1);
        binding.colour.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        binding.colour.setMaxLines(1);
        binding.spec2.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        binding.spec2.setMaxLines(1);
        binding.spec2Layout.setVisibility(View.GONE);
    }

    private void addParameters() {
        binding.parametersHolder.addView(addBlockMenu("%s.inputOnly ", "inputOnly"));
        binding.parametersHolder.addView(addBlockMenu("%s ", "string"));
        binding.parametersHolder.addView(addBlockMenu("%b ", "boolean"));
        binding.parametersHolder.addView(addBlockMenu("%d ", "number"));
        binding.parametersHolder.addView(addBlockMenu("%m.varMap ", "map"));
        binding.parametersHolder.addView(addBlockMenu("%m.view ", "view"));
        binding.parametersHolder.addView(addBlockMenu("%m.textview ", "textView"));
        binding.parametersHolder.addView(addBlockMenu("%m.edittext ", "editText"));
        binding.parametersHolder.addView(addBlockMenu("%m.imageview ", "ImageView"));
        binding.parametersHolder.addView(addBlockMenu("%m.listview ", "listView"));
        binding.parametersHolder.addView(addBlockMenu("%m.list ", "list"));
        binding.parametersHolder.addView(addBlockMenu("%m.listMap ", "listMap"));
        binding.parametersHolder.addView(addBlockMenu("%m.listStr ", "listString"));
        binding.parametersHolder.addView(addBlockMenu("%m.listInt ", "listNumber"));
        binding.parametersHolder.addView(addBlockMenu("%m.intent ", "intent"));
        binding.parametersHolder.addView(addBlockMenu("%m.color ", "color"));
        binding.parametersHolder.addView(addBlockMenu("%m.activity ", "activity"));
        binding.parametersHolder.addView(addBlockMenu("%m.resource ", "resource"));
        binding.parametersHolder.addView(addBlockMenu("%m.customViews ", "custom views"));
        binding.parametersHolder.addView(addBlockMenu("%m.layout ", "layout"));
        binding.parametersHolder.addView(addBlockMenu("%m.anim ", "anim"));
        binding.parametersHolder.addView(addBlockMenu("%m.drawable ", "drawable"));
        binding.parametersHolder.addView(addBlockMenu("%m.ResString ", "ResStrings"));
    }

    private void receiveIntents() {
        mode = getIntent().getStringExtra("mode");
        path = getIntent().getStringExtra("path");
        palletColour = getIntent().getStringExtra("color");
        getBlockList();
        if (palletColour == null || palletColour.isEmpty()) palletColour = BlockLanguages.DEFAULT_COLOR;
        try {
            folderStore = new BlockFoldersStore(BlockLanguages.paletteFilePath());
        } catch (Exception e) {
            folderStore = null;
        }
        if (mode.equals("add")) {
            blockPosition = Integer.parseInt(getIntent().getStringExtra("pallet"));
            direct = blockPosition == BlockLanguages.DIRECT_PALETTE;
            String folder = getIntent().getStringExtra("folder");
            folderId = folder == null || folderStore == null || !folderStore.exists(folder) ? BlockFoldersStore.ROOT : folder;
            setLanguage(BlockLanguages.normalize(getIntent().getStringExtra("language")));
            binding.colour.setText(palletColour);
            getSupportActionBar().setTitle(R.string.blocks_manager_add_new_block);
            updateFolderField();
            return;
        }
        blockPosition = Integer.parseInt(getIntent().getStringExtra("pos"));
        if (blockPosition >= 0 && blockPosition < blocksList.size()) {
            HashMap<String, Object> block = blocksList.get(blockPosition);
            direct = BlockLanguages.isDirect(block);
            folderId = BlockLanguages.folderOf(block, folderStore);
            setLanguage(BlockLanguages.of(block));
        } else {
            setLanguage(BlockLanguages.JAVA);
        }
        updateFolderField();
        binding.colour.setText(palletColour);
        getSupportActionBar().setTitle(R.string.common_word_insert_block);
        if (mode.equals("edit")) {
            getSupportActionBar().setTitle(R.string.common_word_edit_block);
            fillUpInputs(blockPosition);
        }
    }

    private void setLanguage(String value) {
        language = BlockLanguages.normalize(value);
        binding.languageGroup.check(switch (language) {
            case BlockLanguages.KOTLIN -> R.id.language_kotlin;
            case BlockLanguages.DART -> R.id.language_dart;
            default -> R.id.language_java;
        });
    }

    /** The folder can only be chosen for blocks that are directly in a folder; blocks of palettes are in their palette. */
    private void updateFolderField() {
        binding.folderLayout.setVisibility(direct ? View.VISIBLE : View.GONE);
        if (!direct) return;
        if (BlockFoldersStore.isRoot(folderId) || folderStore == null) {
            binding.folder.setText(R.string.block_folders_root);
            return;
        }
        binding.folder.setText(TextUtils.join(" / ", folderStore.getPathNames(folderId)));
    }

    private void showFolderPicker() {
        if (folderStore == null) return;
        new MoveToBlockFolderSheet(this, folderStore, getString(R.string.block_folder_pick_title),
                Helper.getText(binding.name).isEmpty() ? getString(R.string.blocks_manager_add_new_block) : Helper.getText(binding.name),
                "*none*", null, null,
                target -> {
                    folderId = BlockFoldersStore.isRoot(target) ? BlockFoldersStore.ROOT : target;
                    updateFolderField();
                }).show();
    }

    private void putLanguageAndFolder(HashMap<String, Object> block) {
        block.put(BlockLanguages.KEY_LANGUAGE, language);
        if (direct) {
            block.put("palette", BlockLanguages.DIRECT_PALETTE_VALUE);
            BlockLanguages.setFolder(block, folderId);
        }
    }

    private void fillUpInputs(int position) {
        HashMap<String, Object> block = blocksList.get(position);

        Object nameObject = block.get("name");
        if (nameObject instanceof String) {
            binding.name.setText((String) nameObject);
        } else {
            binding.nameLayout.setError(getString(R.string.blocks_manager_invalid_name_block_data));
            binding.nameLayout.setErrorEnabled(true);
        }

        Object typeObject = block.get("type");
        if (typeObject instanceof String typeString) {

            if (typeString.equals(" ")) {
                binding.type.setText("regular");
            } else {
                binding.type.setText(typeString);
            }
        } else {
            binding.typeLayout.setError(getString(R.string.blocks_manager_invalid_type_block_data));
            binding.typeLayout.setErrorEnabled(true);
        }

        Object typeName = block.get("typeName");
        if (typeName != null) {
            if (typeName instanceof String) {
                binding.typename.setText((String) typeName);
            } else {
                binding.typenameLayout.setError(getString(R.string.blocks_manager_invalid_typename_block_data));
                binding.typenameLayout.setErrorEnabled(true);
            }
        }

        Object specObject = block.get("spec");
        if (specObject instanceof String) {
            binding.spec.setText((String) specObject);
        } else {
            binding.specLayout.setError(getString(R.string.blocks_manager_invalid_spec_block_data));
            binding.specLayout.setErrorEnabled(true);
        }

        Object spec2Object = block.get("spec2");
        if (spec2Object != null) {
            if (spec2Object instanceof String) {
                binding.spec2.setText((String) spec2Object);
            } else {
                binding.spec2Layout.setError(getString(R.string.blocks_manager_invalid_spec2_block_data));
                binding.spec2Layout.setErrorEnabled(true);
            }
        }

        blockFiles.clear();
        blockFiles.putAll(BlockAttachments.files(block));
        binding.dependencies.setText(BlockAttachments.dependencies(block));
        renderBlockFiles();

        Object importsObject = block.get("imports");
        if (importsObject != null) {
            if (importsObject instanceof String) {
                binding.customImport.setText((String) importsObject);
            } else {
                binding.customImportLayout.setError(getString(R.string.blocks_manager_invalid_imports_block_data));
                binding.customImportLayout.setErrorEnabled(true);
            }
        }

        Object colorObject = block.get("color");
        if (colorObject != null) {
            if (colorObject instanceof String) {
                binding.colour.setText((String) colorObject);
            } else {
                binding.colourLayout.setError(getString(R.string.blocks_manager_invalid_color_block_data));
                binding.colourLayout.setErrorEnabled(true);
            }
        } else {
            binding.colour.setText(palletColour);
        }

        Object codeObject = block.get("code");
        if (codeObject instanceof String) {
            binding.code.setText((String) codeObject);
        } else {
            binding.code.setHint(R.string.blocks_manager_invalid_code_block_data);
        }
    }

    private void getBlockList() {
        id_detector.clear();
        String content = FileUtil.readFile(path);
        if (content == null || content.trim().isEmpty()) {
            // No blocks yet (a block created directly, before any palette wrote "[]"): that isn't a broken file
            blocksList = new ArrayList<>();
            return;
        }
        try {
            blocksList = getGson().fromJson(content, Helper.TYPE_MAP_LIST);

            if (blocksList != null) {
                for (int i = 0, blocksListSize = blocksList.size(); i < blocksListSize; i++) {
                    HashMap<String, Object> block = blocksList.get(i);
                    Object name = block.get("name");

                    if (name instanceof String) {
                        id_detector.add((String) name);
                    } else {
                        SketchwareUtil.toastError(getString(R.string.blocks_manager_custom_block_invalid_name_in_palette, i));
                    }
                }
                return;
            }
        } catch (JsonParseException e) {
        }
        SketchwareUtil.showFailedToParseJsonDialog(this, new File(path), "Custom Blocks", v -> getBlockList());
        blocksList = new ArrayList<>();
    }

    private void updateBlockSpec(String specId, String color) {
        binding.blockArea.removeAllViews();
        var blockType = specId.equalsIgnoreCase("regular") ? " " : specId;
        try {
            var block = new Rs(this, -1, Helper.getText(binding.spec), blockType, Helper.getText(binding.name));
            block.e = PropertiesUtil.isHexColor(color) ? PropertiesUtil.parseColor(color) : Color.parseColor("#F0F0F0");
            binding.blockArea.addView(block);
        } catch (Exception e) {
            var block = new TextView(this);
            block.setTextColor(Color.RED);
            var input = Helper.getText(binding.spec);
            Matcher matcher = PARAM_PATTERN.matcher(input);
            if (matcher.find()) {
                int position = matcher.end();
                //Unable to resolve this error because the Rs class still undecompiled.
                block.setText(getString(R.string.blocks_manager_block_spec_param_error, position));
            } else {
                block.setText(e.toString());
            }
            binding.blockArea.addView(block);
        }
    }

    private void addBlock() {
        HashMap<String, Object> tempMap = new HashMap<>();
        tempMap.put("name", Helper.getText(binding.name));
        if (Helper.getText(binding.type).equals("regular")) {
            tempMap.put("type", " ");
        } else if (Helper.getText(binding.type).isEmpty()) {
            tempMap.put("type", " ");
        } else {
            tempMap.put("type", Helper.getText(binding.type));
        }
        tempMap.put("typeName", Helper.getText(binding.typename));
        tempMap.put("spec", Helper.getText(binding.spec));
        tempMap.put("color", Helper.getText(binding.colour));
        if (Helper.getText(binding.type).equals("e")) {
            tempMap.put("spec2", Helper.getText(binding.spec2));
        }
        if (!TextUtils.isEmpty(Helper.getText(binding.customImport))) {
            tempMap.put("imports", Helper.getText(binding.customImport));
        }
        tempMap.put("code", Helper.getText(binding.code));
        tempMap.put("palette", String.valueOf(blockPosition));
        putLanguageAndFolder(tempMap);
        putAttachments(tempMap);
        blocksList.add(tempMap);
        FileUtil.writeFile(path, getGson().toJson(blocksList));
        SketchwareUtil.toast(getString(R.string.common_word_saved));
        finish();
    }

    private void insertBlockAt(int position) {
        HashMap<String, Object> tempMap = new HashMap<>();
        tempMap.put("name", Helper.getText(binding.name));
        if (Helper.getText(binding.type).equals("regular") || Helper.getText(binding.type).isEmpty()) {
            tempMap.put("type", " ");
        } else {
            tempMap.put("type", Helper.getText(binding.type));
        }
        tempMap.put("typeName", Helper.getText(binding.typename));
        tempMap.put("spec", Helper.getText(binding.spec));
        tempMap.put("color", Helper.getText(binding.colour));
        if (Helper.getText(binding.type).equals("e")) {
            tempMap.put("spec2", Helper.getText(binding.spec2));
        }
        if (!TextUtils.isEmpty(Helper.getText(binding.customImport))) {
            tempMap.put("imports", Helper.getText(binding.customImport));
        }
        tempMap.put("code", Helper.getText(binding.code));
        tempMap.put("palette", blocksList.get(position).get("palette"));
        putLanguageAndFolder(tempMap);
        putAttachments(tempMap);
        blocksList.add(position, tempMap);
        FileUtil.writeFile(path, getGson().toJson(blocksList));
        SketchwareUtil.toast(getString(R.string.common_word_saved));
        finish();
    }

    private void editBlock(int position) {
        HashMap<String, Object> tempMap = blocksList.get(position);
        tempMap.put("name", Helper.getText(binding.name));
        if (Helper.getText(binding.type).equals("regular") || Helper.getText(binding.type).isEmpty()) {
            tempMap.put("type", " ");
        } else {
            tempMap.put("type", Helper.getText(binding.type));
        }
        tempMap.put("typeName", Helper.getText(binding.typename));
        tempMap.put("spec", Helper.getText(binding.spec));
        tempMap.put("color", Helper.getText(binding.colour));
        if (Helper.getText(binding.type).equals("e")) {
            tempMap.put("spec2", Helper.getText(binding.spec2));
        }
        tempMap.put("imports", Helper.getText(binding.customImport));
        tempMap.put("code", Helper.getText(binding.code));
        putLanguageAndFolder(tempMap);
        putAttachments(tempMap);
        FileUtil.writeFile(path, getGson().toJson(blocksList));
        SketchwareUtil.toast(getString(R.string.common_word_saved));
        finish();
    }
}
