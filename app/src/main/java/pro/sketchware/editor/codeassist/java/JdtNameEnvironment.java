package pro.sketchware.editor.codeassist.java;

import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import pro.sketchware.editor.codeassist.ClasspathIndex;

/**
 * Port of CodeAssist's {@code JdtNameEnvironment}: an ecj {@link INameEnvironment} resolving types from
 * the project's source roots (as source) and the classpath JARs (as binary), excluding the edited
 * ("focal") type so the editor buffer is its only definition.
 */
final class JdtNameEnvironment implements INameEnvironment {

    private final ClasspathIndex index;
    private final List<File> sourceRoots;
    private final Set<String> excludedTypes;

    JdtNameEnvironment(ClasspathIndex index, List<File> sourceRoots, Set<String> excludedTypes) {
        this.index = index;
        this.sourceRoots = sourceRoots;
        this.excludedTypes = excludedTypes;
    }

    @Override
    public NameEnvironmentAnswer findType(char[][] compoundTypeName) {
        return resolve(join(compoundTypeName, compoundTypeName.length));
    }

    @Override
    public NameEnvironmentAnswer findType(char[] typeName, char[][] packageName) {
        String pkg = join(packageName, packageName == null ? 0 : packageName.length);
        return resolve(pkg.isEmpty() ? new String(typeName) : pkg + "." + new String(typeName));
    }

    @Override
    public boolean isPackage(char[][] parentPackageName, char[] packageName) {
        String parent = join(parentPackageName, parentPackageName == null ? 0 : parentPackageName.length);
        String pkg = parent.isEmpty() ? new String(packageName) : parent + "." + new String(packageName);
        if (index.isPackage(pkg)) return true;
        String rel = pkg.replace('.', '/');
        for (File root : sourceRoots) {
            if (new File(root, rel).isDirectory()) return true;
        }
        return false;
    }

    @Override
    public void cleanup() {
    }

    private NameEnvironmentAnswer resolve(String fqcn) {
        if (excludedTypes.contains(fqcn)) return null;
        char[] source = sourceOnDisk(fqcn);
        if (source != null) return new NameEnvironmentAnswer(new JdtSourceUnit(fqcn, source), null);
        // nested binary types: a.b.Outer.Inner → a/b/Outer$Inner
        String binary = fqcn.replace('.', '/');
        byte[] bytes = index.classBytes(binary);
        if (bytes == null) return null;
        try {
            return new NameEnvironmentAnswer(new ClassFileReader(bytes, (binary + ".class").toCharArray()), null);
        } catch (Exception e) {
            return null;
        }
    }

    private char[] sourceOnDisk(String fqcn) {
        String rel = fqcn.replace('.', '/') + ".java";
        for (File root : sourceRoots) {
            File file = new File(root, rel);
            if (file.isFile()) {
                try {
                    return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).toCharArray();
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    static String join(char[][] parts, int count) {
        if (parts == null || count == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append('.');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    /** A source unit over in-memory content, identified by its FQCN. */
    static final class JdtSourceUnit implements ICompilationUnit {
        private final char[] contents;
        private final char[] mainType;
        private final char[][] packageName;
        private final char[] fileName;

        JdtSourceUnit(String fqcn, char[] contents) {
            this.contents = contents;
            int dot = fqcn.lastIndexOf('.');
            String pkg = dot < 0 ? "" : fqcn.substring(0, dot);
            mainType = fqcn.substring(dot + 1).toCharArray();
            if (pkg.isEmpty()) {
                packageName = new char[0][];
            } else {
                String[] parts = pkg.split("\\.");
                packageName = new char[parts.length][];
                for (int i = 0; i < parts.length; i++) packageName[i] = parts[i].toCharArray();
            }
            fileName = (fqcn.replace('.', '/') + ".java").toCharArray();
        }

        @Override
        public char[] getContents() {
            return contents;
        }

        @Override
        public char[] getMainTypeName() {
            return mainType;
        }

        @Override
        public char[][] getPackageName() {
            return packageName;
        }

        @Override
        public char[] getFileName() {
            return fileName;
        }

        @Override
        public boolean ignoreOptionalProblems() {
            return false;
        }
    }
}
