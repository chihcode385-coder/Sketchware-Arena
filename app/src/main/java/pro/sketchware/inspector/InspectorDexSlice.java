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

/** Never give JADX an entire installed app: index one bounded DEX at a time, copy only the Activity family. */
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
        for (File apk : apks) try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().matches("classes(?:[0-9]+)?\\.dex")) continue;
                for (ClassDef cls : select(zip, entry, type)) {
                    if (!seen.add(cls.getType())) continue;
                    if (++count > MAX_CLASSES) throw new IOException("Activity family too large (over 128 classes)");
                    for (com.android.tools.smali.dexlib2.iface.Method method : cls.getMethods()) {
                        if (method.getImplementation() != null)
                            for (Object ignored : method.getImplementation().getInstructions())
                                if (++instructions > MAX_INSTRUCTIONS) throw new IOException("Activity code too large for on-device inspection");
                    }
                    if (cls.getType().equals(type + ";")) found = true;
                    pool.internClass(cls);
                }
            }
        }
        if (!found) throw new IOException("Activity not found in installed DEX: " + name);
        File output = new File(work, "activity.dex");
        FileDataStore store = new FileDataStore(output);
        try { pool.writeTo(store); } finally { store.close(); }
        return output;
    }

    private static List<ClassDef> select(ZipFile zip, ZipEntry entry, String type) throws IOException {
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
            if (!descriptor.equals(type + ";") && !descriptor.startsWith(type + "$")) continue;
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
}
