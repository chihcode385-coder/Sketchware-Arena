package pro.sketchware.libraries.editor;

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import com.android.tools.smali.smali.Smali;
import com.android.tools.smali.smali.SmaliOptions;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Sketchware Arena: opens a classes.dex, turns single classes into smali (baksmali) and writes the dex back after
 * classes were edited (smali assembles the edited classes, dexlib2's DexPool merges them with the untouched ones).
 */
public final class DexEditor {

    private File dexFile;
    private final File workDir;
    private DexBackedDexFile dex;
    private final Map<String, ClassDef> classes = new TreeMap<>();
    /** class descriptor → edited .smali file */
    private final Map<String, File> edited = new LinkedHashMap<>();
    private int apiLevel = 26;

    public DexEditor(File dexFile, File workDir) {
        this.dexFile = dexFile;
        this.workDir = workDir;
    }

    public void load() throws IOException {
        dex = DexFileFactory.loadDexFile(dexFile, Opcodes.getDefault());
        if (dex.getOpcodes() != null && dex.getOpcodes().api > 0) apiLevel = Math.max(apiLevel, dex.getOpcodes().api);
        classes.clear();
        for (ClassDef def : dex.getClasses()) classes.put(def.getType(), def);
        if (!workDir.exists() && !workDir.mkdirs()) throw new IOException("Can't create " + workDir);
    }

    public int classCount() {
        return classes.size();
    }

    /** "Lcom/example/Foo;" → "com.example.Foo" */
    public static String javaName(String descriptor) {
        String d = descriptor;
        if (d.startsWith("L") && d.endsWith(";")) d = d.substring(1, d.length() - 1);
        return d.replace('/', '.');
    }

    /** Packages (java names, "" for the default package) → class descriptors, both sorted. */
    public Map<String, List<String>> packages() {
        Map<String, List<String>> out = new TreeMap<>();
        for (String type : classes.keySet()) {
            String name = javaName(type);
            int dot = name.lastIndexOf('.');
            String pkg = dot < 0 ? "" : name.substring(0, dot);
            List<String> list = out.get(pkg);
            if (list == null) {
                list = new ArrayList<>();
                out.put(pkg, list);
            }
            list.add(type);
        }
        for (List<String> list : out.values()) Collections.sort(list);
        return out;
    }

    public boolean isEdited(String descriptor) {
        return edited.containsKey(descriptor);
    }

    public boolean hasEdits() {
        return !edited.isEmpty();
    }

    public int editCount() {
        return edited.size();
    }

    private File smaliFileFor(String descriptor) {
        String name = javaName(descriptor).replaceAll("[^A-Za-z0-9._$-]", "_");
        return new File(workDir, name + ".smali");
    }

    /**
     * Writes the class as smali (once; later calls return the same file so earlier edits are kept) and returns it.
     */
    public File smali(String descriptor) throws IOException {
        File file = smaliFileFor(descriptor);
        if (edited.containsKey(descriptor) && file.exists()) return file;
        ClassDef def = classes.get(descriptor);
        if (def == null) throw new IOException("Class not found: " + descriptor);
        BaksmaliOptions options = new BaksmaliOptions();
        options.apiLevel = apiLevel;
        options.localsDirective = true;
        options.sequentialLabels = true;
        options.debugInfo = true;
        options.accessorComments = false;
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8));
             BaksmaliWriter baksmali = new BaksmaliWriter(writer)) {
            new ClassDefinition(options, def).writeTo(baksmali);
        }
        return file;
    }

    /** Remembers the smali file as edited if its text differs from the original disassembly. */
    public void markEdited(String descriptor, String originalText, String currentText) {
        if (originalText != null && originalText.equals(currentText)) return;
        edited.put(descriptor, smaliFileFor(descriptor));
    }

    public void discardEdits() {
        for (File file : edited.values()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
        edited.clear();
    }

    /**
     * Assembles the edited classes and writes a full dex (edited + untouched classes) to {@code output}.
     *
     * @throws IOException with smali's error output when a class doesn't assemble
     */
    public void save(File output) throws IOException {
        File assembled = new File(workDir, "edited-" + System.nanoTime() + ".dex");
        Map<String, ClassDef> replacements = new LinkedHashMap<>();
        if (!edited.isEmpty()) {
            SmaliOptions options = new SmaliOptions();
            options.apiLevel = apiLevel;
            options.outputDexFile = assembled.getAbsolutePath();
            options.verboseErrors = true;
            options.jobs = 1;
            List<String> files = new ArrayList<>();
            for (File f : edited.values()) files.add(f.getAbsolutePath());
            java.io.ByteArrayOutputStream errors = new java.io.ByteArrayOutputStream();
            java.io.PrintStream oldErr = System.err;
            boolean ok;
            try {
                System.setErr(new java.io.PrintStream(errors, true, "UTF-8"));
                ok = Smali.assemble(options, files);
            } catch (Exception e) {
                ok = false;
                errors.write(String.valueOf(e).getBytes(StandardCharsets.UTF_8));
            } finally {
                System.setErr(oldErr);
            }
            if (!ok || !assembled.exists()) {
                String message = errors.toString("UTF-8").trim();
                throw new IOException(message.isEmpty() ? "smali couldn't assemble the edited classes" : message);
            }
            DexBackedDexFile edits = DexFileFactory.loadDexFile(assembled, Opcodes.forApi(apiLevel));
            for (ClassDef def : edits.getClasses()) replacements.put(def.getType(), def);
        }
        DexPool pool = new DexPool(dex.getOpcodes() != null ? dex.getOpcodes() : Opcodes.forApi(apiLevel));
        for (Map.Entry<String, ClassDef> entry : classes.entrySet()) {
            ClassDef replacement = replacements.remove(entry.getKey());
            pool.internClass(replacement != null ? replacement : entry.getValue());
        }
        // classes that were renamed in the smali source
        for (ClassDef extra : replacements.values()) pool.internClass(extra);
        File tmp = new File(output.getAbsolutePath() + ".tmp");
        pool.writeTo(new FileDataStore(tmp));
        //noinspection ResultOfMethodCallIgnored
        assembled.delete();
        if (output.exists() && !output.delete()) throw new IOException("Can't replace " + output);
        if (!tmp.renameTo(output)) throw new IOException("Can't write " + output);
        edited.clear();
        // keep working on the file that was just written ("save as" switches to the new file)
        dexFile = output;
        load();
    }

    public File file() {
        return dexFile;
    }
}
