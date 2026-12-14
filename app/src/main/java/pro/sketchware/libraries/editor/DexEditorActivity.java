package pro.sketchware.libraries.editor;

import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: classes.dex as a package → class tree. A class opens as smali (baksmali) in the code editor
 * (Undo / Redo / Save); back here a Save button at the top assembles the edited classes (smali) into the dex,
 * either over the current file or as a new one.
 */
public class DexEditorActivity extends LibraryEditorActivity {

    private DexEditor editor;
    private int packageCount;

    public static Intent intent(Context context, File file) {
        return new Intent(context, DexEditorActivity.class).putExtra(EXTRA_PATH, file.getAbsolutePath());
    }

    private File workDir() {
        return new File(getCacheDir(), "library_editor/dex_" + Integer.toHexString(file.getAbsolutePath().hashCode()));
    }

    @Override
    protected List<Node> loadFile() throws Exception {
        if (editor == null || !editor.file().equals(file)) {
            editor = new DexEditor(file, workDir());
        }
        editor.load();
        List<Node> out = new ArrayList<>();
        Map<String, List<String>> packages = editor.packages();
        packageCount = packages.size();
        for (Map.Entry<String, List<String>> pkg : packages.entrySet()) {
            String name = pkg.getKey().isEmpty() ? getString(R.string.t94_dex_default_package) : pkg.getKey();
            Node node = new Node(name, getString(R.string.t94_dex_classes, pkg.getValue().size()), R.drawable.ic_mtrl_package, true, null);
            List<Node> classes = new ArrayList<>();
            for (String descriptor : pkg.getValue()) {
                classes.add(new Node(simpleName(descriptor), classSubtitle(descriptor), R.drawable.ic_mtrl_java, false, descriptor));
            }
            node.children = classes;
            out.add(node);
        }
        if (out.size() == 1) out.get(0).expanded = true;
        return out;
    }

    private static String simpleName(String descriptor) {
        String name = DexEditor.javaName(descriptor);
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private String classSubtitle(String descriptor) {
        String name = DexEditor.javaName(descriptor);
        return editor.isEdited(descriptor) ? name + " · " + getString(R.string.t94_edited) : name;
    }

    @Override
    protected void onLeafClick(Node node) {
        String descriptor = (String) node.tag;
        if (descriptor == null) return;
        background(() -> {
            File smali = editor.smali(descriptor);
            return new Object[]{smali, new String(Files.readAllBytes(smali.toPath()), StandardCharsets.UTF_8)};
        }, result -> {
            File smali = (File) result[0];
            String original = (String) result[1];
            openInEditor(smali, simpleName(descriptor) + ".smali", text -> {
                if (text.equals(original)) return;
                editor.markEdited(descriptor, original, text);
                node.subtitle = classSubtitle(descriptor);
                refresh();
                SketchwareUtil.toast(getString(R.string.t94_dex_class_saved));
            });
        });
    }

    @Override
    protected boolean hasUnsavedChanges() {
        return editor != null && editor.hasEdits();
    }

    @Override
    protected void saveTo(File output) throws Exception {
        editor.save(output);
    }

    @Override
    protected void discardChanges() {
        if (editor != null) editor.discardEdits();
    }

    @Override
    protected String infoText() {
        if (editor == null) return "";
        return editor.hasEdits()
                ? getString(R.string.t94_dex_info_edited, editor.classCount(), packageCount, editor.editCount())
                : getString(R.string.t94_dex_info, editor.classCount(), packageCount);
    }
}
