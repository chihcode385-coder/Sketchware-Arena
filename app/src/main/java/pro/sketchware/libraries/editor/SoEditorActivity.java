package pro.sketchware.libraries.editor;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: native library (.so / ELF) editor. A Spinner picks the data type (variables as int8…int64,
 * float, double, string or hex bytes, plus strings, functions, JNI functions, symbols, needed libraries, dynamic
 * entries, sections, segments and the ELF header). Tapping a row shows its values under it; a long press edits the
 * name or the value; the Save button at the top writes the current file or a new one.
 */
public class SoEditorActivity extends LibraryEditorActivity {

    private static final ElfFile.Category[] CATEGORIES = {
            ElfFile.Category.STRINGS, ElfFile.Category.FUNCTIONS, ElfFile.Category.JNI, ElfFile.Category.DYNSYM,
            ElfFile.Category.SYMTAB, ElfFile.Category.LIBRARIES, ElfFile.Category.DYNAMIC, ElfFile.Category.SECTIONS,
            ElfFile.Category.SEGMENTS, ElfFile.Category.HEADER
    };

    private ElfFile elf;
    private boolean dirty;
    private int typeIndex;
    private int itemCount;

    public static Intent intent(Context context, File file) {
        return new Intent(context, SoEditorActivity.class).putExtra(EXTRA_PATH, file.getAbsolutePath());
    }

    @Override
    public void onCreate(@androidx.annotation.Nullable android.os.Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (binding == null) return;
        binding.typeRow.setVisibility(View.VISIBLE);
        ArrayAdapter<CharSequence> types = ArrayAdapter.createFromResource(this, R.array.t94_so_types,
                android.R.layout.simple_spinner_item);
        types.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        binding.typeSpinner.setAdapter(types);
        binding.typeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position == typeIndex) return;
                typeIndex = position;
                showType();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    @Override
    protected boolean searchInsideChildren() {
        return false;
    }

    @Override
    protected List<Node> loadFile() throws Exception {
        if (elf == null || !dirty) {
            elf = new ElfFile(Files.readAllBytes(file.toPath()));
            dirty = false;
        }
        return build();
    }

    /** Rows of the selected data type (background or main thread). */
    private List<Node> build() {
        List<ElfFile.Item> items;
        if (typeIndex < ElfFile.ValueType.values().length) {
            items = elf.variables(ElfFile.ValueType.values()[typeIndex]);
        } else {
            items = elf.items(CATEGORIES[typeIndex - ElfFile.ValueType.values().length]);
        }
        itemCount = items.size();
        List<Node> out = new ArrayList<>();
        for (ElfFile.Item item : items) {
            Node node = new Node(item.name, itemSubtitle(item), R.drawable.ic_mtrl_deployed_code, !item.fields.isEmpty(), item);
            List<Node> children = new ArrayList<>();
            for (ElfFile.Field field : item.fields) {
                children.add(new Node(field.label, elf.format(field), field.editable ? R.drawable.ic_mtrl_edit : R.drawable.ic_mtrl_list,
                        false, field));
            }
            node.children = children;
            out.add(node);
        }
        return out;
    }

    private String itemSubtitle(ElfFile.Item item) {
        // single values are shown right away, the rest after expanding
        if (item.fields.size() == 1 && !item.fields.get(0).string) {
            String value = elf.format(item.fields.get(0));
            return item.detail == null ? value : getString(R.string.t94_so_value_of, item.detail, value);
        }
        return item.detail;
    }

    private void showType() {
        if (elf == null) return;
        background(this::build, nodes -> {
            roots = nodes;
            refresh();
        });
    }

    /** Re-reads every row's text after a value changed. */
    private void refreshTexts() {
        for (Node node : roots) {
            ElfFile.Item item = (ElfFile.Item) node.tag;
            if (item == null) continue;
            if (item.nameField != null) node.title = elf.readString(item.nameField.offset);
            node.subtitle = itemSubtitle(item);
            if (node.children != null) {
                for (Node child : node.children) {
                    if (child.tag instanceof ElfFile.Field field) child.subtitle = elf.format(field);
                }
            }
        }
        refresh();
    }

    @Override
    protected void onLeafClick(Node node) {
        if (node.tag instanceof ElfFile.Field) onNodeLongClick(node);
    }

    @Override
    protected void onNodeLongClick(Node node) {
        OptionsBottomSheet sheet = new OptionsBottomSheet(this).setTitle(node.title);
        boolean any = false;
        if (node.tag instanceof ElfFile.Item item) {
            sheet.setSubtitle(item.detail == null ? "" : item.detail);
            if (item.nameField != null && item.nameField.editable) {
                sheet.addOption(R.drawable.ic_mtrl_edit, getString(R.string.t94_so_edit_name),
                        getString(R.string.t94_so_hint_string, item.nameField.size), () -> editValue(item.nameField));
                any = true;
            }
            for (ElfFile.Field field : item.fields) {
                if (!field.editable || field == item.nameField) continue;
                sheet.addOption(R.drawable.ic_mtrl_tune, getString(R.string.t94_so_edit_value) + " · " + field.label,
                        elf.format(field), () -> editValue(field));
                any = true;
                if (item.fields.size() > 6) break;
            }
        } else if (node.tag instanceof ElfFile.Field field && field.editable) {
            sheet.setSubtitle(elf.format(field));
            sheet.addOption(R.drawable.ic_mtrl_tune, getString(R.string.t94_so_edit_value), field.label, () -> editValue(field));
            any = true;
        }
        if (any) {
            sheet.show();
        } else {
            SketchwareUtil.toast(getString(R.string.t94_so_read_only));
        }
    }

    private String hintFor(ElfFile.Field field) {
        return switch (field.type) {
            case STRING -> getString(R.string.t94_so_hint_string, field.size);
            case FLOAT -> getString(R.string.t94_so_hint_float);
            case BYTES -> getString(R.string.t94_so_hint_bytes, field.size);
            default -> getString(R.string.t94_so_hint_number, field.size);
        };
    }

    private void editValue(ElfFile.Field field) {
        if (!field.editable) {
            SketchwareUtil.toast(getString(R.string.t94_so_read_only));
            return;
        }
        OptionsBottomSheet.showTextInputDialog(this, field.string ? getString(R.string.t94_so_edit_name) + " / " + field.label
                        : getString(R.string.t94_so_edit_value) + " · " + field.label, hintFor(field), elf.editableText(field),
                field.type == ElfFile.Type.BYTES && field.size > 16, text -> {
                    try {
                        elf.set(field, text);
                    } catch (IllegalArgumentException e) {
                        return message(e);
                    }
                    dirty = true;
                    refreshTexts();
                    SketchwareUtil.toast(getString(R.string.t94_so_value_applied));
                    return null;
                });
    }

    @Override
    protected boolean hasUnsavedChanges() {
        return dirty;
    }

    @Override
    protected void saveTo(File output) throws Exception {
        File tmp = new File(output.getAbsolutePath() + ".tmp");
        Files.write(tmp.toPath(), elf.bytes());
        if (output.exists() && !output.delete()) throw new java.io.IOException("Can't replace " + output);
        if (!tmp.renameTo(output)) throw new java.io.IOException("Can't write " + output);
        dirty = false;
    }

    @Override
    protected void discardChanges() {
        dirty = false;
        elf = null;
    }

    @Override
    protected String infoText() {
        if (elf == null) return "";
        String info = elf.summary() + " · " + getString(R.string.t94_so_items, itemCount);
        return dirty ? info + " · " + getString(R.string.t94_edited) : info;
    }
}
