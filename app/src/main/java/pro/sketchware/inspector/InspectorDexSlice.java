package pro.sketchware.inspector;

import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Never give JADX an entire installed app: index one bounded DEX at a time, copy only the Activity family and a bounded set of direct Binding dependencies. */
public final class InspectorDexSlice {
    private static final int MAX_DEX = 32 << 20;
    private static final int MAX_CLASSES = 128;
    private static final int MAX_INSTRUCTIONS = 100000;

    public static File extract(List<File> apks, String name, File work) throws IOException {
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Cannot create DEX workspace");
        String type = "L" + name.replace('.', '/');
        DexPool pool = new DexPool(Opcodes.getDefault());
        boolean found = false;
        int count = 0;
        int instructions = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.Set<String> roots = new java.util.LinkedHashSet<>();
        roots.add(type);
        // Only directly referenced Binding classes, never recursive application-wide dependency loading.
        java.util.Set<String> bindings = new java.util.LinkedHashSet<>();
        for (int pass = 0; pass < 2; pass++) {
            for (File apk : apks) try (ZipFile zip = new ZipFile(apk)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (!entry.getName().matches("classes(?:[0-9]+)?\\.dex")) continue;
                    for (ClassDef cls : select(zip, entry, roots)) {
                        if (!seen.add(cls.getType())) continue;
                        if (++count > MAX_CLASSES) throw new IOException("Activity family too large (over 128 classes)");
                        for (com.android.tools.smali.dexlib2.iface.Method method : cls.getMethods()) {
                            if (method.getImplementation() != null)
                                for (Object ignored : method.getImplementation().getInstructions())
                                    if (++instructions > MAX_INSTRUCTIONS) throw new IOException("Activity code too large for on-device inspection");
                        }
                        if (cls.getType().equals(type + ";")) found = true;
                        if (pass == 0) discoverBindings(cls, bindings);
                        pool.internClass(cls);
                    }
                }
            }
            if (pass == 0) {
                bindings.remove(type);
                if (bindings.size() > 8) throw new IOException("More than 8 directly referenced Binding classes");
                if (bindings.isEmpty()) break;
                roots = new java.util.LinkedHashSet<>(bindings);
            }
        }
        if (!found) throw new IOException("Activity not found in installed DEX: " + name);
        File output = new File(work, "activity.dex");
        FileDataStore store = new FileDataStore(output);
        try { pool.writeTo(store); } finally { store.close(); }
        return output;
    }

    private static List<ClassDef> select(ZipFile zip, ZipEntry entry, java.util.Set<String> roots) throws IOException {
        // Reject rather than inflate an unbounded DEX/zip entry in a phone heap.
        if (entry.getSize() < 0 || entry.getSize() > MAX_DEX)
            throw new IOException("DEX entry exceeds the 32 MB inspection safety limit");
        byte[] bytes = new byte[(int) entry.getSize()];
        try (InputStream in = zip.getInputStream(entry)) {
            int offset = 0;
            while (offset < bytes.length) {
                int read = in.read(bytes, offset, bytes.length - offset);
                if (read < 0) throw new IOException("Truncated DEX");
                offset += read;
            }
            if (in.read() != -1) throw new IOException("DEX size mismatch");
        }
        DexBackedDexFile dex = new DexBackedDexFile(Opcodes.getDefault(), bytes);
        List<ClassDef> selected = new ArrayList<>();
        int instructions = 0;
        for (ClassDef cls : dex.getClasses()) {
            String descriptor = cls.getType();
            boolean selectedRoot = false;
            for (String root : roots) if (descriptor.equals(root + ";") || descriptor.startsWith(root + "$")) {
                selectedRoot = true; break;
            }
            if (!selectedRoot) continue;
            if (selected.size() >= MAX_CLASSES) throw new IOException("Activity family too large");
            for (com.android.tools.smali.dexlib2.iface.Method m : cls.getMethods()) {
                if (m.getImplementation() != null)
                    for (Object ignored : m.getImplementation().getInstructions())
                        if (++instructions > MAX_INSTRUCTIONS) throw new IOException("Activity code too large");
            }
            // Deep copy only chosen classes. Do not retain each full DEX through DexBackedClassDef.
            selected.add(ImmutableClassDef.of(cls));
        }
        return selected;
    }
    private static void bindingType(String descriptor, java.util.Set<String> bindings) throws IOException {
        if (!descriptor.startsWith("L") || !descriptor.endsWith("Binding;")
                || descriptor.startsWith("Landroid/") || descriptor.startsWith("Landroidx/")) return;
        bindings.add(descriptor.substring(0, descriptor.length() - 1));
        if (bindings.size() > 8) throw new IOException("Too many Binding dependencies for safe inspection");
    }

    private static void discoverBindings(ClassDef cls, java.util.Set<String> bindings) throws IOException {
        for (com.android.tools.smali.dexlib2.iface.Field field : cls.getFields()) bindingType(field.getType(), bindings);
        for (com.android.tools.smali.dexlib2.iface.Method method : cls.getMethods()) {
            bindingType(method.getReturnType(), bindings);
            for (CharSequence p : method.getParameterTypes()) bindingType(p.toString(), bindings);
            if (method.getImplementation() == null) continue;
            for (com.android.tools.smali.dexlib2.iface.instruction.Instruction instruction : method.getImplementation().getInstructions()) {
                if (!(instruction instanceof com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction)) continue;
                com.android.tools.smali.dexlib2.iface.reference.Reference ref =
                        ((com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction) instruction).getReference();
                if (ref instanceof com.android.tools.smali.dexlib2.iface.reference.TypeReference)
                    bindingType(((com.android.tools.smali.dexlib2.iface.reference.TypeReference) ref).getType(), bindings);
                else if (ref instanceof com.android.tools.smali.dexlib2.iface.reference.FieldReference) {
                    com.android.tools.smali.dexlib2.iface.reference.FieldReference field = (com.android.tools.smali.dexlib2.iface.reference.FieldReference) ref;
                    bindingType(field.getDefiningClass(), bindings); bindingType(field.getType(), bindings);
                } else if (ref instanceof com.android.tools.smali.dexlib2.iface.reference.MethodReference) {
                    com.android.tools.smali.dexlib2.iface.reference.MethodReference call = (com.android.tools.smali.dexlib2.iface.reference.MethodReference) ref;
                    bindingType(call.getDefiningClass(), bindings); bindingType(call.getReturnType(), bindings);
                }
            }
        }
    }

    public static List<String> sourceClasses(File slice, String activity) throws IOException {
        List<String> names = new ArrayList<>();
        names.add(activity);
        for (ClassDef cls : com.android.tools.smali.dexlib2.DexFileFactory.loadDexFile(slice, Opcodes.getDefault()).getClasses()) {
            String type = cls.getType();
            if (type.endsWith("Binding;")) {
                String name = type.substring(1, type.length() - 1).replace('/', '.');
                if (!name.equals(activity) && !name.contains("$")) names.add(name);
            }
        }
        if (names.size() > 9) throw new IOException("Too many Binding sources");
        return names;
    }

}
