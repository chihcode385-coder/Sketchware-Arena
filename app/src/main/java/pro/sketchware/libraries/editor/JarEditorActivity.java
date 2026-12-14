package pro.sketchware.libraries.editor;

import android.content.Context;
import android.content.Intent;
import android.text.format.Formatter;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: shows the entries of a .jar / .aar / .zip as a folder tree. Text entries open in the code
 * editor; after saving and coming back the "modify current file / create new file" sheet repacks the archive.
 * .class entries are shown as readable bytecode (read only).
 */
public class JarEditorActivity extends LibraryEditorActivity {

    private JarEditor editor;

    public static Intent intent(Context context, File file) {
        return new Intent(context, JarEditorActivity.class).putExtra(EXTRA_PATH, file.getAbsolutePath());
    }

    private File workDir() {
        return new File(getCacheDir(), "library_editor/jar_" + Integer.toHexString(file.getAbsolutePath().hashCode()));
    }

    @Override
    protected List<Node> loadFile() throws Exception {
        if (editor == null || !editor.file().equals(file)) {
            editor = new JarEditor(file, workDir());
        }
        editor.load();
        return nodesFor("");
    }

    private List<Node> nodesFor(String folder) {
        List<Node> out = new ArrayList<>();
        for (JarEditor.Entry entry : editor.list(folder)) {
            if (entry.path.endsWith("/")) {
                Node node = new Node(entry.name(), getString(R.string.t94_jar_files, entry.size), R.drawable.ic_mtrl_folder, true, entry);
                node.expandedIcon = R.drawable.ic_mtrl_folder_open;
                out.add(node);
            } else {
                out.add(new Node(entry.name(), fileSubtitle(entry), iconFor(entry), false, entry));
            }
        }
        return out;
    }

    private String fileSubtitle(JarEditor.Entry entry) {
        String size = entry.size >= 0 ? Formatter.formatShortFileSize(this, entry.size) : "";
        String parent = entry.path.contains("/") ? entry.path.substring(0, entry.path.lastIndexOf('/')) : "";
        String text = parent.isEmpty() ? size : size + " · " + parent;
        return editor.isEdited(entry.path) ? text + " · " + getString(R.string.t94_edited) : text;
    }

    private static int iconFor(JarEditor.Entry entry) {
        if (entry.isClass()) return R.drawable.ic_mtrl_java;
        if (JarEditor.isText(entry.path)) return R.drawable.ic_mtrl_article;
        return R.drawable.ic_mtrl_file;
    }

    @Override
    protected List<Node> loadChildren(Node node) {
        return nodesFor(((JarEditor.Entry) node.tag).path);
    }

    @Override
    protected void onLeafClick(Node node) {
        JarEditor.Entry entry = (JarEditor.Entry) node.tag;
        if (entry == null) return;
        if (entry.isClass()) {
            background(() -> editor.classText(entry.path), text -> {
                SketchwareUtil.toast(getString(R.string.t94_jar_class_read_only));
                openInEditor(text, entry.name() + ".txt", t -> {
                });
            });
            return;
        }
        background(() -> {
            byte[] bytes = editor.read(entry.path);
            if (!JarEditor.isText(entry.path) && !JarEditor.looksLikeText(bytes)) return null;
            return new Object[]{editor.extract(entry.path), new String(bytes, StandardCharsets.UTF_8)};
        }, result -> {
            if (result == null) {
                SketchwareUtil.toastError(getString(R.string.t94_jar_binary));
                return;
            }
            File local = (File) result[0];
            String original = (String) result[1];
            openInEditor(local, entry.name(), text -> {
                if (text.equals(original)) return;
                editor.markEdited(entry.path, original, text);
                node.subtitle = fileSubtitle(entry);
                refresh();
                SketchwareUtil.toast(getString(R.string.t94_data_saved));
                showSaveSheet(null);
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
        editor = null;
    }

    @Override
    protected String infoText() {
        if (editor == null) return "";
        String info = getString(R.string.t94_jar_info, editor.entryCount());
        return editor.hasEdits() ? info + " · " + editor.editCount() + " " + getString(R.string.t94_edited) : info;
    }
}
