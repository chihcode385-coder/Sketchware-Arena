package pro.sketchware.editor.codeassist.java;

import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference;
import org.eclipse.jdt.internal.compiler.ast.Assignment;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.CompoundAssignment;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldReference;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.PostfixExpression;
import org.eclipse.jdt.internal.compiler.ast.PrefixExpression;
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ReferenceExpression;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.SourceTypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeVariableBinding;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import pro.sketchware.editor.codeassist.ClasspathIndex;

/**
 * Find Usages, Go to Definition and Rename for Java, resolved with ecj (the same compiler as completion and live
 * problems): what a name refers to is decided by the compiler, so a local {@code title} isn't mixed up with the
 * field {@code title}, and a method call finds the method of the right class. Plain Java (no Android).
 */
public final class JavaRefactoring {

    public static final int LOCAL = 0, FIELD = 1, METHOD = 2, TYPE = 3;

    /** What a name refers to. */
    public static final class Symbol {
        public final int kind;
        public final String name;
        /** Compares bindings across files (L@pos for locals, F type#name, M name(params), T type) */
        final String key;
        /** e.g. "field String MainActivity.title", "method int Calc.add(int, int)" */
        public final String description;
        /** Binary name of the class declaring it (com.my.app.MainActivity$1); for types the type itself */
        public final String declaringType;
        /** Declared in a library (no source): can't be renamed */
        public final boolean library;
        /** A method that overrides / implements a library method (onClick, onCreate…): can't be renamed */
        public final boolean overridesLibrary;
        /** METHOD: the declaring type and all its supertypes */
        final Set<String> owners;

        Symbol(int kind, String name, String key, String description, String declaringType, boolean library,
               boolean overridesLibrary, Set<String> owners) {
            this.kind = kind;
            this.name = name;
            this.key = key;
            this.description = description;
            this.declaringType = declaringType;
            this.library = library;
            this.overridesLibrary = overridesLibrary;
            this.owners = owners;
        }

        public boolean isRenamable() {
            return !library && !overridesLibrary;
        }

        /** The top-level class (file) that declares it. */
        public String topLevelType() {
            int dollar = declaringType.indexOf('$');
            return dollar > 0 ? declaringType.substring(0, dollar) : declaringType;
        }
    }

    /** One place where the symbol's name is written. */
    public static final class Occurrence implements Comparable<Occurrence> {
        public final File file;
        /** end exclusive */
        public final int start, end;
        public final boolean declaration;
        public final boolean write;
        /** 1-based */
        public final int line;
        public final String lineText;

        Occurrence(File file, int start, int end, boolean declaration, boolean write, String text) {
            this.file = file;
            this.start = start;
            this.end = end;
            this.declaration = declaration;
            this.write = write;
            int l = 1;
            for (int i = 0; i < start && i < text.length(); i++) if (text.charAt(i) == '\n') l++;
            this.line = l;
            int ls = text.lastIndexOf('\n', Math.max(0, start - 1)) + 1;
            if (start == 0) ls = 0;
            int le = text.indexOf('\n', start);
            if (le < 0) le = text.length();
            this.lineText = text.substring(ls, le).trim();
        }

        @Override
        public int compareTo(Occurrence o) {
            int c = file.getPath().compareTo(o.file.getPath());
            return c != 0 ? c : Integer.compare(start, o.start);
        }
    }

    public static final class Result {
        public final List<Occurrence> occurrences;
        public final int filesSearched;

        Result(List<Occurrence> occurrences, int filesSearched) {
            this.occurrences = occurrences;
            this.filesSearched = filesSearched;
        }
    }

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Set<String> KEYWORDS = new HashSet<>(java.util.Arrays.asList(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "var", "_"));

    private JavaRefactoring() {
    }

    public static boolean isValidName(String name) {
        return name != null && IDENTIFIER.matcher(name).matches() && !KEYWORDS.contains(name);
    }

    /** What the name at {@code offset} (or just before it) refers to; null when it's nothing we know. */
    public static Symbol symbolAt(ClasspathIndex index, List<File> roots, File file, String text, int offset, long level) {
        Hit[] best = new Hit[1];
        resolve(index, roots, file, text, level, (start, end, binding, declaration, write, cud) -> {
            if (offset < start || offset > end + 1) return; // the cursor just after the name counts too
            if (best[0] == null || end - start < best[0].end - best[0].start) best[0] = new Hit(start, end, binding);
        });
        if (best[0] == null) return null;
        return symbolOf(best[0].binding);
    }

    /**
     * All the places of a symbol.
     *
     * @param files       the project's Java files to look in (the current file's on-disk copy is replaced by
     *                    {@code currentText})
     * @param cancelled   checked between files
     */
    public static Result usages(ClasspathIndex index, List<File> roots, Symbol symbol, List<File> files, File currentFile,
                                String currentText, long level, BooleanSupplier cancelled) {
        List<Occurrence> out = new ArrayList<>();
        LinkedHashSet<File> todo = new LinkedHashSet<>();
        if (currentFile != null) todo.add(currentFile.getAbsoluteFile());
        if (symbol.kind != LOCAL) for (File f : files) todo.add(f.getAbsoluteFile());
        Pattern word = Pattern.compile("(?<![\\w$])" + Pattern.quote(symbol.name) + "(?![\\w$])");
        int searched = 0;
        for (File f : todo) {
            if (cancelled != null && cancelled.getAsBoolean()) break;
            String text;
            if (currentFile != null && f.equals(currentFile.getAbsoluteFile())) {
                text = currentText;
            } else {
                try {
                    text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    continue;
                }
            }
            if (!word.matcher(text).find()) continue;
            searched++;
            String fileText = text;
            TreeMap<Integer, Occurrence> found = new TreeMap<>();
            resolve(index, roots, f, text, level, (start, end, binding, declaration, write, cud) -> {
                if (end + 1 - start != symbol.name.length()) return;
                if (!fileText.regionMatches(start, symbol.name, 0, symbol.name.length())) return;
                if (!matches(symbol, binding)) return;
                Occurrence old = found.get(start);
                if (old == null || declaration && !old.declaration) {
                    found.put(start, new Occurrence(f, start, end + 1, declaration, write, fileText));
                }
            });
            out.addAll(found.values());
        }
        Collections.sort(out);
        return new Result(out, searched);
    }

    /** The declaration among the usages, or null (library symbols). */
    public static Occurrence declaration(Result usages) {
        for (Occurrence o : usages.occurrences) if (o.declaration) return o;
        return null;
    }

    // ------------------------------------------------------------------ matching

    private static boolean matches(Symbol s, Binding b) {
        String key = keyOf(b);
        if (key == null) return false;
        if (s.kind != METHOD) return key.equals(s.key);
        if (!key.equals(s.key) || !(b instanceof MethodBinding)) return false;
        MethodBinding m = ((MethodBinding) b).original();
        String declaring = typeName(m.declaringClass);
        if (s.owners.contains(declaring)) return true; // the method itself, or one it overrides, is called
        Set<String> candidateOwners = new HashSet<>();
        supertypes(m.declaringClass, candidateOwners);
        return candidateOwners.contains(s.declaringType); // a method overriding ours
    }

    private static Symbol symbolOf(Binding b) {
        String key = keyOf(b);
        if (key == null) return null;
        if (b instanceof LocalVariableBinding) {
            LocalVariableBinding lv = (LocalVariableBinding) b;
            String type = lv.type == null ? "" : new String(lv.type.shortReadableName()) + " ";
            String owner = lv.declaringScope != null && lv.declaringScope.enclosingSourceType() != null
                    ? typeName(lv.declaringScope.enclosingSourceType()) : "";
            return new Symbol(LOCAL, new String(lv.name), key, (lv.declaration instanceof Argument ? "parameter " : "variable ")
                    + type + new String(lv.name), owner, false, false, Collections.emptySet());
        }
        if (b instanceof FieldBinding) {
            FieldBinding f = (FieldBinding) b;
            String type = f.type == null ? "" : new String(f.type.shortReadableName()) + " ";
            return new Symbol(FIELD, new String(f.name), key, "field " + type + simple(f.declaringClass) + "." + new String(f.name),
                    typeName(f.declaringClass), !isSource(f.declaringClass), false, Collections.emptySet());
        }
        if (b instanceof MethodBinding) {
            MethodBinding m = ((MethodBinding) b).original();
            if (m.isConstructor()) return symbolOf(m.declaringClass);
            StringBuilder params = new StringBuilder();
            for (TypeBinding p : m.parameters) {
                if (params.length() > 0) params.append(", ");
                params.append(p.shortReadableName());
            }
            Set<String> owners = new HashSet<>();
            owners.add(typeName(m.declaringClass));
            supertypes(m.declaringClass, owners);
            boolean overridesLibrary = !m.isStatic() && !m.isPrivate() && overridesBinary(m);
            String ret = m.returnType == null ? "" : new String(m.returnType.shortReadableName()) + " ";
            return new Symbol(METHOD, new String(m.selector), key, "method " + ret + simple(m.declaringClass) + "."
                    + new String(m.selector) + "(" + params + ")", typeName(m.declaringClass), !isSource(m.declaringClass),
                    overridesLibrary, owners);
        }
        if (b instanceof TypeBinding) {
            ReferenceBinding t = (ReferenceBinding) ((TypeBinding) b).leafComponentType().erasure();
            String kind = t.isInterface() ? "interface " : t.isEnum() ? "enum " : "class ";
            return new Symbol(TYPE, new String(t.sourceName()), key, kind + typeName(t).replace('$', '.'), typeName(t),
                    !isSource(t), false, Collections.emptySet());
        }
        return null;
    }

    private static boolean isSource(ReferenceBinding t) {
        return t != null && (t.erasure() instanceof SourceTypeBinding);
    }

    /** A library supertype declares the same method. */
    private static boolean overridesBinary(MethodBinding m) {
        Set<ReferenceBinding> seen = new HashSet<>();
        List<ReferenceBinding> queue = new ArrayList<>();
        addSupers(m.declaringClass, queue);
        while (!queue.isEmpty()) {
            ReferenceBinding t = queue.remove(queue.size() - 1);
            if (t == null || !seen.add(t)) continue;
            if (!isSource(t)) {
                try {
                    for (MethodBinding other : t.getMethods(m.selector)) {
                        if (other.parameters.length == m.parameters.length && other.areParameterErasuresEqual(m)) return true;
                    }
                } catch (Exception ignored) {
                }
            }
            addSupers(t, queue);
        }
        return false;
    }

    private static void addSupers(ReferenceBinding t, List<ReferenceBinding> queue) {
        if (t == null) return;
        try {
            if (t.superclass() != null) queue.add(t.superclass());
            ReferenceBinding[] interfaces = t.superInterfaces();
            if (interfaces != null) Collections.addAll(queue, interfaces);
        } catch (Exception ignored) {
        }
    }

    private static void supertypes(ReferenceBinding t, Set<String> out) {
        List<ReferenceBinding> queue = new ArrayList<>();
        addSupers(t, queue);
        Set<ReferenceBinding> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            ReferenceBinding s = queue.remove(queue.size() - 1);
            if (s == null || !seen.add(s)) continue;
            out.add(typeName(s));
            addSupers(s, queue);
        }
    }

    static String keyOf(Binding b) {
        if (b == null || !b.isValidBinding()) return null;
        if (b instanceof LocalVariableBinding) {
            LocalVariableBinding lv = (LocalVariableBinding) b;
            return lv.declaration == null ? null : "L@" + lv.declaration.sourceStart;
        }
        if (b instanceof FieldBinding) {
            FieldBinding f = (FieldBinding) b;
            if (f.declaringClass == null) return null; // array.length
            return "F" + typeName(f.declaringClass) + "#" + new String(f.name);
        }
        if (b instanceof MethodBinding) {
            MethodBinding m = ((MethodBinding) b).original();
            if (m.declaringClass == null) return null;
            if (m.isConstructor()) return keyOf(m.declaringClass);
            StringBuilder sb = new StringBuilder("M").append(m.selector).append('(');
            for (TypeBinding p : m.parameters) sb.append(p.erasure().signature());
            return sb.append(')').toString();
        }
        if (b instanceof TypeBinding) {
            TypeBinding t = ((TypeBinding) b).leafComponentType();
            if (t == null || t.isBaseType() || t instanceof TypeVariableBinding) return null;
            t = t.erasure();
            if (!(t instanceof ReferenceBinding)) return null;
            return "T" + typeName((ReferenceBinding) t);
        }
        return null;
    }

    /** Binary name: com.my.app.MainActivity$Inner */
    static String typeName(ReferenceBinding t) {
        if (t == null) return "";
        ReferenceBinding e = (ReferenceBinding) t.erasure();
        if (e.isLocalType() || e.isAnonymousType()) {
            if (e.constantPoolName() != null) return new String(e.constantPoolName()).replace('/', '.');
            return typeName(e.enclosingType()) + "$" + new String(e.sourceName()) + "@" + (e instanceof SourceTypeBinding && ((SourceTypeBinding) e).scope != null
                    ? ((SourceTypeBinding) e).scope.referenceContext.sourceStart : 0);
        }
        if (e.compoundName != null) return new String(CharOperation.concatWith(e.compoundName, '.'));
        return new String(e.readableName());
    }

    private static String simple(ReferenceBinding t) {
        return t == null ? "" : new String(t.sourceName());
    }

    // ------------------------------------------------------------------ walking the resolved code

    private static final class Hit {
        final int start, end;
        final Binding binding;

        Hit(int start, int end, Binding binding) {
            this.start = start;
            this.end = end;
            this.binding = binding;
        }
    }

    private interface Sink {
        /** end inclusive */
        void name(int start, int end, Binding binding, boolean declaration, boolean write, CompilationUnitDeclaration cud);
    }

    private static void resolve(ClasspathIndex index, List<File> roots, File file, String text, long level, Sink sink) {
        String fqcn = JavaProblemFinder.fqcnOf(text, file);
        HashSet<String> excluded = new HashSet<>();
        excluded.add(fqcn);
        JdtNameEnvironment env = new JdtNameEnvironment(index, roots, excluded);
        CompilerOptions options = new CompilerOptions();
        options.complianceLevel = level;
        options.originalComplianceLevel = level;
        options.sourceLevel = level;
        options.originalSourceLevel = level;
        options.targetJDK = level;
        options.performMethodsFullRecovery = true;
        options.performStatementsRecovery = true;
        options.storeAnnotations = false;
        options.docCommentSupport = false;
        ICompilerRequestor requestor = result -> {
        };
        Compiler compiler = new Compiler(env, DefaultErrorHandlingPolicies.proceedWithAllProblems(), options,
                requestor, new DefaultProblemFactory(Locale.ENGLISH));
        try {
            CompilationUnitDeclaration cud = compiler.resolve(
                    new JdtNameEnvironment.JdtSourceUnit(fqcn, text.toCharArray()), true, true, false);
            if (cud == null) return;
            cud.traverse(new Walker(sink, cud, text), cud.scope);
        } catch (Throwable ignored) {
            // broken code: whatever was found so far
        } finally {
            env.cleanup();
        }
    }

    private static final class Walker extends ASTVisitor {
        private final Sink sink;
        private final CompilationUnitDeclaration cud;
        private final String text;
        private final Set<Object> writes = Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        Walker(Sink sink, CompilationUnitDeclaration cud, String text) {
            this.sink = sink;
            this.cud = cud;
            this.text = text;
        }

        private void name(int start, char[] name, Binding b, boolean declaration, boolean write) {
            if (b == null || name == null || name.length == 0 || start < 0) return;
            sink.name(start, start + name.length - 1, b, declaration, write, cud);
        }

        private static int start(long position) {
            return (int) (position >>> 32);
        }

        // --- declarations

        @Override
        public boolean visit(TypeDeclaration t, CompilationUnitScope scope) {
            typeDeclaration(t);
            return true;
        }

        @Override
        public boolean visit(TypeDeclaration t, ClassScope scope) {
            typeDeclaration(t);
            return true;
        }

        @Override
        public boolean visit(TypeDeclaration t, BlockScope scope) {
            typeDeclaration(t);
            return true;
        }

        private void typeDeclaration(TypeDeclaration t) {
            if (t.binding != null && t.name != null && !t.binding.isAnonymousType()) name(t.sourceStart, t.name, t.binding, true, false);
        }

        @Override
        public boolean visit(MethodDeclaration m, ClassScope scope) {
            if (m.binding != null) name(m.sourceStart, m.selector, m.binding, true, false);
            return true;
        }

        @Override
        public boolean visit(ConstructorDeclaration c, ClassScope scope) {
            if (c.binding != null && !c.isDefaultConstructor()) name(c.sourceStart, c.selector, c.binding.declaringClass, false, false);
            return true;
        }

        @Override
        public boolean visit(FieldDeclaration f, MethodScope scope) {
            if (f.binding != null) name(f.sourceStart, f.name, f.binding, true, f.initialization != null);
            return true;
        }

        @Override
        public boolean visit(LocalDeclaration l, BlockScope scope) {
            if (l.binding != null) name(l.sourceStart, l.name, l.binding, true, l.initialization != null);
            return true;
        }

        @Override
        public boolean visit(Argument a, BlockScope scope) {
            if (a.binding != null) name(a.sourceStart, a.name, a.binding, true, true);
            return true;
        }

        @Override
        public boolean visit(Argument a, ClassScope scope) {
            if (a.binding != null) name(a.sourceStart, a.name, a.binding, true, true);
            return true;
        }

        @Override
        public boolean visit(ImportReference i, CompilationUnitScope scope) {
            // import com.x.Foo; → the type Foo
            if (i.tokens == null || i.tokens.length == 0 || (i.bits & org.eclipse.jdt.internal.compiler.ast.ASTNode.OnDemand) != 0) return true;
            try {
                Binding b = scope.getImport(i.tokens, false, i.isStatic());
                if (b instanceof ReferenceBinding) {
                    ReferenceBinding t = (ReferenceBinding) b;
                    for (int k = i.tokens.length - 1; k >= 0 && t != null; k--) {
                        name(start(i.sourcePositions[k]), i.tokens[k], t, false, false);
                        t = t.enclosingType();
                    }
                }
            } catch (Throwable ignored) {
            }
            return true;
        }

        // --- writes (x = …, x++, x += …)

        @Override
        public boolean visit(Assignment a, BlockScope scope) {
            writes.add(a.lhs);
            return true;
        }

        @Override
        public boolean visit(CompoundAssignment a, BlockScope scope) {
            writes.add(a.lhs);
            return true;
        }

        @Override
        public boolean visit(PostfixExpression a, BlockScope scope) {
            writes.add(a.lhs);
            return true;
        }

        @Override
        public boolean visit(PrefixExpression a, BlockScope scope) {
            writes.add(a.lhs);
            return true;
        }

        // --- references

        @Override
        public boolean visit(SingleNameReference r, BlockScope scope) {
            singleName(r);
            return true;
        }

        @Override
        public boolean visit(SingleNameReference r, ClassScope scope) {
            singleName(r);
            return true;
        }

        private void singleName(SingleNameReference r) {
            name(r.sourceStart, r.token, r.binding, false, writes.contains(r));
        }

        @Override
        public boolean visit(QualifiedNameReference r, BlockScope scope) {
            qualifiedName(r);
            return true;
        }

        @Override
        public boolean visit(QualifiedNameReference r, ClassScope scope) {
            qualifiedName(r);
            return true;
        }

        private void qualifiedName(QualifiedNameReference r) {
            if (r.tokens == null || r.sourcePositions == null) return;
            int first = r.indexOfFirstFieldBinding; // 1-based index of the token that `binding` is for
            boolean isWrite = writes.contains(r);
            if (r.binding != null && first >= 1 && first <= r.tokens.length) {
                name(start(r.sourcePositions[first - 1]), r.tokens[first - 1], r.binding,
                        false, isWrite && first == r.tokens.length);
                if (r.otherBindings != null) {
                    for (int k = 0; k < r.otherBindings.length && first + k < r.tokens.length; k++) {
                        name(start(r.sourcePositions[first + k]), r.tokens[first + k], r.otherBindings[k], false,
                                isWrite && first + k == r.tokens.length - 1);
                    }
                }
                // Type.field: the type names before
                if (first >= 2 && r.actualReceiverType instanceof ReferenceBinding && r.binding instanceof FieldBinding) {
                    ReferenceBinding t = (ReferenceBinding) r.actualReceiverType;
                    for (int k = first - 2; k >= 0 && t != null; k--) {
                        name(start(r.sourcePositions[k]), r.tokens[k], t, false, false);
                        t = t.enclosingType();
                    }
                }
            }
        }

        @Override
        public boolean visit(FieldReference r, BlockScope scope) {
            name(start(r.nameSourcePosition), r.token, r.binding, false, writes.contains(r));
            return true;
        }

        @Override
        public boolean visit(FieldReference r, ClassScope scope) {
            name(start(r.nameSourcePosition), r.token, r.binding, false, writes.contains(r));
            return true;
        }

        @Override
        public boolean visit(MessageSend m, BlockScope scope) {
            name(start(m.nameSourcePosition), m.selector, m.binding, false, false);
            return true;
        }

        @Override
        public boolean visit(ReferenceExpression r, BlockScope scope) {
            try {
                if (r.selector != null && r.binding != null && !r.binding.isConstructor()) {
                    name(r.nameSourceStart, r.selector, r.binding, false, false);
                }
            } catch (Throwable ignored) {
            }
            return true;
        }

        @Override
        public boolean visit(AllocationExpression a, BlockScope scope) {
            return true;
        }

        @Override
        public boolean visit(QualifiedAllocationExpression a, BlockScope scope) {
            return true;
        }

        // --- type names

        @Override
        public boolean visit(SingleTypeReference t, BlockScope scope) {
            name(t.sourceStart, t.token, t.resolvedType, false, false);
            return true;
        }

        @Override
        public boolean visit(SingleTypeReference t, ClassScope scope) {
            name(t.sourceStart, t.token, t.resolvedType, false, false);
            return true;
        }

        @Override
        public boolean visit(ArrayTypeReference t, BlockScope scope) {
            name(t.sourceStart, t.token, t.resolvedType, false, false);
            return true;
        }

        @Override
        public boolean visit(ArrayTypeReference t, ClassScope scope) {
            name(t.sourceStart, t.token, t.resolvedType, false, false);
            return true;
        }

        @Override
        public boolean visit(ParameterizedSingleTypeReference t, BlockScope scope) {
            name(t.sourceStart, t.token, t.resolvedType, false, false);
            return true;
        }

        @Override
        public boolean visit(ParameterizedSingleTypeReference t, ClassScope scope) {
            name(t.sourceStart, t.token, t.resolvedType, false, false);
            return true;
        }

        private void qualifiedType(char[][] tokens, long[] positions, TypeBinding resolved) {
            if (tokens == null || positions == null || resolved == null) return;
            TypeBinding leaf = resolved.leafComponentType();
            if (!(leaf instanceof ReferenceBinding)) return;
            ReferenceBinding t = (ReferenceBinding) leaf;
            for (int k = tokens.length - 1; k >= 0 && t != null; k--) {
                name(start(positions[k]), tokens[k], t, false, false);
                t = t.enclosingType();
            }
        }

        @Override
        public boolean visit(QualifiedTypeReference t, BlockScope scope) {
            qualifiedType(t.tokens, t.sourcePositions, t.resolvedType);
            return true;
        }

        @Override
        public boolean visit(QualifiedTypeReference t, ClassScope scope) {
            qualifiedType(t.tokens, t.sourcePositions, t.resolvedType);
            return true;
        }

        @Override
        public boolean visit(ArrayQualifiedTypeReference t, BlockScope scope) {
            qualifiedType(t.tokens, t.sourcePositions, t.resolvedType);
            return true;
        }

        @Override
        public boolean visit(ArrayQualifiedTypeReference t, ClassScope scope) {
            qualifiedType(t.tokens, t.sourcePositions, t.resolvedType);
            return true;
        }

        @Override
        public boolean visit(ParameterizedQualifiedTypeReference t, BlockScope scope) {
            qualifiedType(t.tokens, t.sourcePositions, t.resolvedType);
            return true;
        }

        @Override
        public boolean visit(ParameterizedQualifiedTypeReference t, ClassScope scope) {
            qualifiedType(t.tokens, t.sourcePositions, t.resolvedType);
            return true;
        }
    }

    // ------------------------------------------------------------------ rename

    /** The text with every occurrence in it replaced (occurrences of other files are ignored). */
    public static String applyRename(String text, File file, List<Occurrence> occurrences, String newName) {
        List<Occurrence> mine = new ArrayList<>();
        for (Occurrence o : occurrences) if (o.file.getAbsoluteFile().equals(file.getAbsoluteFile())) mine.add(o);
        Collections.sort(mine);
        StringBuilder sb = new StringBuilder(text);
        for (int i = mine.size() - 1; i >= 0; i--) {
            Occurrence o = mine.get(i);
            if (o.end <= sb.length()) sb.replace(o.start, o.end, newName);
        }
        return sb.toString();
    }
}
