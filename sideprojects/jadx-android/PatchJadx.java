import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Makes jadx run on Android 8+: calls to Java 9-11 APIs Android only has from API 33 go to jadx.android.AndroidCompat
 * / CompatPrintWriter instead. usage: PatchJadx in.jar out.jar [extra classes dir to add]
 */
public class PatchJadx {
    static final String COMPAT = "jadx/android/AndroidCompat";
    static final String WRITER = "jadx/android/CompatPrintWriter";
    /** owner.name desc → static replacement desc (receiver first) */
    static final Map<String, String[]> CALLS = new HashMap<>();

    static {
        CALLS.put("java/io/InputStream.readAllBytes()[B", new String[]{"readAllBytes", "(Ljava/io/InputStream;)[B"});
        CALLS.put("java/io/InputStream.readNBytes(I)[B", new String[]{"readNBytes", "(Ljava/io/InputStream;I)[B"});
        CALLS.put("java/io/ByteArrayOutputStream.toString(Ljava/nio/charset/Charset;)Ljava/lang/String;",
                new String[]{"toString", "(Ljava/io/ByteArrayOutputStream;Ljava/nio/charset/Charset;)Ljava/lang/String;"});
        CALLS.put("java/util/zip/Inflater.setInput(Ljava/nio/ByteBuffer;)V",
                new String[]{"setInput", "(Ljava/util/zip/Inflater;Ljava/nio/ByteBuffer;)V"});
    }

    static final Set<String> WRITER_INITS = new HashSet<>(Arrays.asList(
            "(Ljava/io/File;Ljava/nio/charset/Charset;)V", "(Ljava/io/OutputStream;ZLjava/nio/charset/Charset;)V"));

    public static void main(String[] args) throws Exception {
        int patched = 0;
        try (ZipFile in = new ZipFile(args[0]); ZipOutputStream out = new ZipOutputStream(new FileOutputStream(args[1]))) {
            for (Enumeration<? extends ZipEntry> e = in.entries(); e.hasMoreElements(); ) {
                ZipEntry entry = e.nextElement();
                byte[] data = in.getInputStream(entry).readAllBytes();
                if (entry.getName().endsWith(".class")) {
                    ClassNode cls = new ClassNode();
                    new ClassReader(data).accept(cls, 0);
                    int n = patch(cls);
                    if (n > 0) {
                        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                        cls.accept(w);
                        data = w.toByteArray();
                        patched += n;
                        System.out.println("  " + cls.name + ": " + n);
                    }
                }
                ZipEntry copy = new ZipEntry(entry.getName());
                copy.setTime(entry.getTime());
                out.putNextEntry(copy);
                out.write(data);
                out.closeEntry();
            }
            if (args.length > 2) {
                Path root = Paths.get(args[2]);
                try (var walk = Files.walk(root)) {
                    for (Path p : (Iterable<Path>) walk::iterator) {
                        if (!p.toString().endsWith(".class")) continue;
                        out.putNextEntry(new ZipEntry(root.relativize(p).toString().replace(File.separatorChar, '/')));
                        out.write(Files.readAllBytes(p));
                        out.closeEntry();
                    }
                }
            }
        }
        System.out.println(args[0] + ": " + patched + " call(s) patched");
    }

    static int patch(ClassNode cls) {
        int n = 0;
        for (MethodNode m : cls.methods) {
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (!(insn instanceof MethodInsnNode call)) continue;
                String key = call.owner + "." + call.name + call.desc;
                String[] to = CALLS.get(key);
                if (to != null && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
                    m.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, COMPAT, to[0], to[1], false));
                    n++;
                    insn = m.instructions.getFirst(); // restart: the node was replaced
                    continue;
                }
                if (call.getOpcode() == Opcodes.INVOKESPECIAL && call.owner.equals("java/io/PrintWriter")
                        && call.name.equals("<init>") && WRITER_INITS.contains(call.desc)) {
                    TypeInsnNode alloc = null;
                    for (AbstractInsnNode p = call.getPrevious(); p != null; p = p.getPrevious()) {
                        if (p.getOpcode() == Opcodes.NEW && ((TypeInsnNode) p).desc.equals("java/io/PrintWriter")) {
                            alloc = (TypeInsnNode) p;
                            break;
                        }
                    }
                    if (alloc == null) throw new IllegalStateException("no NEW PrintWriter for " + cls.name + "." + m.name);
                    alloc.desc = WRITER;
                    call.owner = WRITER;
                    n++;
                }
            }
        }
        return n;
    }
}
