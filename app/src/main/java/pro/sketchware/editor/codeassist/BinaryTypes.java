package pro.sketchware.editor.codeassist;

import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.env.IBinaryField;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.eclipse.jdt.internal.compiler.env.IBinaryNestedType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Member listing of classpath classes read straight from their bytecode with ecj's
 * {@link ClassFileReader} — used by the Kotlin and XML engines, which have no resolved AST.
 */
public final class BinaryTypes {

    public static final class Member {
        public final String name;
        public final String[] parameterTypes;
        public final String type;
        public final boolean method;
        public final boolean isStatic;
        public final boolean deprecated;
        public final String owner;

        Member(String name, String[] parameterTypes, String type, boolean method, boolean isStatic, boolean deprecated, String owner) {
            this.name = name;
            this.parameterTypes = parameterTypes;
            this.type = type;
            this.method = method;
            this.isStatic = isStatic;
            this.deprecated = deprecated;
            this.owner = owner;
        }
    }

    private static final Map<String, ClassFileReader> READERS = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ClassFileReader> eldest) {
            return size() > 400;
        }
    };

    private BinaryTypes() {
    }

    public static ClassFileReader read(ClasspathIndex index, String binaryName) {
        synchronized (READERS) {
            ClassFileReader cached = READERS.get(binaryName);
            if (cached != null) return cached;
        }
        byte[] bytes = index.classBytes(binaryName);
        if (bytes == null) return null;
        try {
            ClassFileReader reader = new ClassFileReader(bytes, (binaryName + ".class").toCharArray(), true);
            synchronized (READERS) {
                READERS.put(binaryName, reader);
            }
            return reader;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean exists(ClasspathIndex index, String fqn) {
        return read(index, toBinary(index, fqn)) != null;
    }

    /** {@code a.b.Outer.Inner} → {@code a/b/Outer$Inner} when Outer is a class. */
    public static String toBinary(ClasspathIndex index, String fqn) {
        String binary = fqn.replace('.', '/');
        if (index.hasType(fqn)) return binary;
        String[] parts = fqn.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('.');
            sb.append(parts[i]);
            if (index.hasType(sb.toString())) {
                StringBuilder nested = new StringBuilder(sb.toString().replace('.', '/'));
                for (int j = i + 1; j < parts.length; j++) nested.append('$').append(parts[j]);
                return nested.toString();
            }
        }
        return binary;
    }

    /** Public members of {@code fqn} and its supertypes (most specific first). */
    public static List<Member> members(ClasspathIndex index, String fqn) {
        Map<String, Member> out = new LinkedHashMap<>();
        visit(index, toBinary(index, fqn), out, new HashSet<>(), 0);
        return new ArrayList<>(out.values());
    }

    private static void visit(ClasspathIndex index, String binary, Map<String, Member> out, Set<String> seen, int depth) {
        if (binary == null || depth > 12 || !seen.add(binary)) return;
        ClassFileReader reader = read(index, binary);
        if (reader == null) return;
        String owner = simple(binary);
        IBinaryMethod[] methods = reader.getMethods();
        if (methods != null) {
            for (IBinaryMethod m : methods) {
                int mod = m.getModifiers();
                if ((mod & ClassFileConstants.AccPublic) == 0 && (mod & ClassFileConstants.AccProtected) == 0) continue;
                if ((mod & ClassFileConstants.AccSynthetic) != 0 || (mod & ClassFileConstants.AccBridge) != 0) continue;
                String selector = new String(m.getSelector());
                if (selector.startsWith("<") || selector.contains("$")) continue;
                String[] desc = parseMethodDescriptor(new String(m.getMethodDescriptor()));
                String[] params = new String[desc.length - 1];
                System.arraycopy(desc, 0, params, 0, params.length);
                String key = selector + "(" + String.join(",", params) + ")";
                out.putIfAbsent(key, new Member(selector, params, desc[desc.length - 1], true,
                        (mod & ClassFileConstants.AccStatic) != 0, (mod & ClassFileConstants.AccDeprecated) != 0, owner));
            }
        }
        IBinaryField[] fields = reader.getFields();
        if (fields != null) {
            for (IBinaryField f : fields) {
                int mod = f.getModifiers();
                if ((mod & ClassFileConstants.AccPublic) == 0 && (mod & ClassFileConstants.AccProtected) == 0) continue;
                if ((mod & ClassFileConstants.AccSynthetic) != 0) continue;
                String name = new String(f.getName());
                if (name.contains("$")) continue;
                out.putIfAbsent("f:" + name, new Member(name, null, typeFromDescriptor(new String(f.getTypeName())), false,
                        (mod & ClassFileConstants.AccStatic) != 0, (mod & ClassFileConstants.AccDeprecated) != 0, owner));
            }
        }
        char[] superName = reader.getSuperclassName();
        if (superName != null) visit(index, new String(superName), out, seen, depth + 1);
        char[][] interfaces = reader.getInterfaceNames();
        if (interfaces != null) for (char[] i : interfaces) visit(index, new String(i), out, seen, depth + 1);
    }

    /** Public nested types of {@code fqn} (simple names). */
    public static List<String> memberTypes(ClasspathIndex index, String fqn) {
        List<String> out = new ArrayList<>();
        ClassFileReader reader = read(index, toBinary(index, fqn));
        if (reader == null) return out;
        IBinaryNestedType[] nested = reader.getMemberTypes();
        if (nested == null) return out;
        for (IBinaryNestedType n : nested) {
            if ((n.getModifiers() & ClassFileConstants.AccPublic) == 0) continue;
            String name = new String(n.getName());
            int dollar = name.lastIndexOf('$');
            String simple = name.substring(dollar + 1);
            if (!simple.isEmpty() && !Character.isDigit(simple.charAt(0))) out.add(simple);
        }
        return out;
    }

    /** Superclass chain of {@code fqn} as dotted names (excluding itself). */
    public static List<String> superclasses(ClasspathIndex index, String fqn) {
        List<String> out = new ArrayList<>();
        String binary = toBinary(index, fqn);
        Set<String> seen = new HashSet<>();
        while (binary != null && seen.add(binary)) {
            ClassFileReader reader = read(index, binary);
            if (reader == null || reader.getSuperclassName() == null) break;
            binary = new String(reader.getSuperclassName());
            out.add(binary.replace('/', '.').replace('$', '.'));
        }
        return out;
    }

    /** Static int fields of a class (e.g. {@code android.R$attr}). */
    public static List<String> staticFieldNames(ClasspathIndex index, String binaryName) {
        List<String> out = new ArrayList<>();
        ClassFileReader reader = read(index, binaryName);
        if (reader == null || reader.getFields() == null) return out;
        for (IBinaryField f : reader.getFields()) {
            if ((f.getModifiers() & ClassFileConstants.AccStatic) != 0) out.add(new String(f.getName()));
        }
        return out;
    }

    private static final Map<Character, String> PRIMITIVES = new HashMap<>();

    static {
        PRIMITIVES.put('Z', "boolean");
        PRIMITIVES.put('B', "byte");
        PRIMITIVES.put('C', "char");
        PRIMITIVES.put('S', "short");
        PRIMITIVES.put('I', "int");
        PRIMITIVES.put('J', "long");
        PRIMITIVES.put('F', "float");
        PRIMITIVES.put('D', "double");
        PRIMITIVES.put('V', "void");
    }

    /** "(ILjava/lang/String;)V" → ["int", "String", "void"] (last = return type, simple names) */
    static String[] parseMethodDescriptor(String descriptor) {
        List<String> out = new ArrayList<>();
        int i = 1;
        while (i < descriptor.length()) {
            char c = descriptor.charAt(i);
            if (c == ')') {
                i++;
                continue;
            }
            int[] end = new int[1];
            out.add(parseType(descriptor, i, end));
            i = end[0];
        }
        return out.toArray(new String[0]);
    }

    private static String parseType(String d, int i, int[] end) {
        int dims = 0;
        while (d.charAt(i) == '[') {
            dims++;
            i++;
        }
        String base;
        char c = d.charAt(i);
        if (c == 'L') {
            int semi = d.indexOf(';', i);
            base = simple(d.substring(i + 1, semi));
            i = semi + 1;
        } else {
            base = PRIMITIVES.getOrDefault(c, "?");
            i++;
        }
        end[0] = i;
        return base + "[]".repeat(dims);
    }

    static String typeFromDescriptor(String descriptor) {
        if (descriptor.isEmpty()) return "?";
        try {
            return parseType(descriptor, 0, new int[1]);
        } catch (Exception e) {
            return descriptor;
        }
    }

    static String simple(String binary) {
        int slash = binary.lastIndexOf('/');
        String s = binary.substring(slash + 1);
        return s.replace('$', '.');
    }

    /** Return type descriptor of a method as a binary class name, or null for primitives / arrays. */
    public static String returnClass(ClasspathIndex index, String ownerFqn, String methodName, int paramCount) {
        return findReturnClass(index, toBinary(index, ownerFqn), methodName, paramCount, new HashSet<>(), 0);
    }

    private static String findReturnClass(ClasspathIndex index, String binary, String name, int paramCount, Set<String> seen, int depth) {
        if (binary == null || depth > 12 || !seen.add(binary)) return null;
        ClassFileReader reader = read(index, binary);
        if (reader == null) return null;
        if (reader.getMethods() != null) {
            for (IBinaryMethod m : reader.getMethods()) {
                if (!name.equals(new String(m.getSelector()))) continue;
                String d = new String(m.getMethodDescriptor());
                String[] parts = parseMethodDescriptor(d);
                if (paramCount >= 0 && parts.length - 1 != paramCount) continue;
                String ret = d.substring(d.indexOf(')') + 1);
                if (ret.startsWith("L")) return ret.substring(1, ret.length() - 1);
                return null;
            }
        }
        if (reader.getFields() != null && paramCount < 0) {
            for (IBinaryField f : reader.getFields()) {
                if (!name.equals(new String(f.getName()))) continue;
                String t = new String(f.getTypeName());
                return t.startsWith("L") ? t.substring(1, t.length() - 1) : null;
            }
        }
        char[] superName = reader.getSuperclassName();
        String found = superName != null ? findReturnClass(index, new String(superName), name, paramCount, seen, depth + 1) : null;
        if (found != null) return found;
        if (reader.getInterfaceNames() != null) {
            for (char[] i : reader.getInterfaceNames()) {
                found = findReturnClass(index, new String(i), name, paramCount, seen, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }
}
