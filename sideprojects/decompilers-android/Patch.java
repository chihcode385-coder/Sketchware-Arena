import java.io.*;
import java.util.*;
import java.util.zip.*;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

/**
 * Makes a Java decompiler jar usable in Sketchware Arena (Android, minSdk 26):
 * <ul>
 *     <li>calls to JDK methods Android 8 lacks and D8 doesn't backport go to {@code <pkg>/AndroidCompat};</li>
 *     <li>optionally relocates a package (Fernflower and Vineflower share org.jetbrains.java.decompiler);</li>
 *     <li>drops multi-release versions, module-info, signatures and IntelliJ's __index__.</li>
 * </ul>
 * usage: Patch in.jar out.jar compatInternalName compat.class [fromPrefix toPrefix]
 */
public class Patch {
    static String compat;
    static int redirected;

    public static void main(String[] a) throws Exception {
        String in = a[0], out = a[1];
        compat = a[2];
        byte[] compatClass = readAll(new FileInputStream(a[3]));
        String from = a.length > 5 ? a[4] : null, to = a.length > 5 ? a[5] : null;
        Remapper remapper = from == null ? null : new Remapper() {
            @Override
            public String map(String name) {
                return name.startsWith(from) ? to + name.substring(from.length()) : name;
            }
        };
        Set<String> written = new HashSet<>();
        try (ZipFile zin = new ZipFile(in); ZipOutputStream zout = new ZipOutputStream(new FileOutputStream(out))) {
            for (Enumeration<? extends ZipEntry> e = zin.entries(); e.hasMoreElements(); ) {
                ZipEntry ze = e.nextElement();
                String name = ze.getName();
                if (ze.isDirectory() || name.startsWith("META-INF/versions/") || name.equals("module-info.class")
                        || name.equals("__index__") || name.matches("META-INF/[^/]+\\.(SF|RSA|DSA|EC)")) continue;
                byte[] data = readAll(zin.getInputStream(ze));
                if (name.endsWith(".class")) {
                    ClassReader cr = new ClassReader(data);
                    ClassWriter cw = new ClassWriter(0);
                    ClassVisitor cv = new Redirect(cw);
                    if (remapper != null) cv = new ClassRemapper(cv, remapper);
                    cr.accept(cv, 0);
                    data = cw.toByteArray();
                    if (remapper != null) name = remapper.map(name.substring(0, name.length() - 6)) + ".class";
                } else if (from != null) {
                    String dotted = from.replace('/', '.'), dottedTo = to.replace('/', '.');
                    if (name.startsWith(from)) name = to + name.substring(from.length());
                    if (name.startsWith("META-INF/services/")) {
                        name = name.replace(dotted, dottedTo);
                        data = new String(data, "UTF-8").replace(dotted, dottedTo).getBytes("UTF-8");
                    }
                }
                if (!written.add(name)) continue;
                zout.putNextEntry(new ZipEntry(name));
                zout.write(data);
                zout.closeEntry();
            }
            zout.putNextEntry(new ZipEntry(compat + ".class"));
            zout.write(compatClass);
            zout.closeEntry();
        }
        System.out.println(out + ": " + redirected + " calls redirected");
    }

    static final class Redirect extends ClassVisitor {
        Redirect(ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
            return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, desc, sig, ex)) {
                @Override
                public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                    if (n.equals("toList") && d.equals("()Ljava/util/List;") && owner.equals("java/util/stream/Stream")) {
                        redirected++;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, compat, "toList", "(Ljava/util/stream/Stream;)Ljava/util/List;", false);
                        return;
                    }
                    if (n.equals("isEmpty") && d.equals("()Z") && (owner.equals("java/lang/StringBuilder")
                            || owner.equals("java/lang/StringBuffer") || owner.equals("java/lang/CharSequence"))) {
                        redirected++;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, compat, "isEmpty", "(Ljava/lang/CharSequence;)Z", false);
                        return;
                    }
                    if (n.equals("formatted") && owner.equals("java/lang/String") && d.equals("([Ljava/lang/Object;)Ljava/lang/String;")) {
                        redirected++;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "format", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;", false);
                        return;
                    }
                    if (owner.startsWith("java/io/") && op == Opcodes.INVOKEVIRTUAL) {
                        if (n.equals("readAllBytes") && d.equals("()[B")) {
                            redirected++;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, compat, "readAllBytes", "(Ljava/io/InputStream;)[B", false);
                            return;
                        }
                        if (n.equals("readNBytes") && d.equals("(I)[B")) {
                            redirected++;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, compat, "readNBytes", "(Ljava/io/InputStream;I)[B", false);
                            return;
                        }
                        if (n.equals("transferTo") && d.equals("(Ljava/io/OutputStream;)J")) {
                            redirected++;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, compat, "transferTo", "(Ljava/io/InputStream;Ljava/io/OutputStream;)J", false);
                            return;
                        }
                    }
                    /* covariant Buffer returns (Java 9): ByteBuffer.flip()ByteBuffer → Buffer.flip() + cast */
                    if (owner.startsWith("java/nio/") && owner.endsWith("Buffer") && !owner.equals("java/nio/Buffer")
                            && d.equals("()L" + owner + ";") && Arrays.asList("flip", "clear", "rewind", "mark", "reset").contains(n)) {
                        redirected++;
                        super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/nio/Buffer", n, "()Ljava/nio/Buffer;", false);
                        super.visitTypeInsn(Opcodes.CHECKCAST, owner);
                        return;
                    }
                    if (owner.startsWith("java/nio/") && owner.endsWith("Buffer") && !owner.equals("java/nio/Buffer")
                            && d.equals("(I)L" + owner + ";") && (n.equals("position") || n.equals("limit"))) {
                        redirected++;
                        super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/nio/Buffer", n, "(I)Ljava/nio/Buffer;", false);
                        super.visitTypeInsn(Opcodes.CHECKCAST, owner);
                        return;
                    }
                    super.visitMethodInsn(op, owner, n, d, itf);
                }
            };
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = i.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }
}
