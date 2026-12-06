package pro.sketchware.editor.codeassist.java;

import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.ast.Assignment;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldReference;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Port of CodeAssist's {@code ContextAnalyzer}: one traversal of ecj's resolved AST that finds the
 * completion marker and derives the context from real bindings — qualifier type, enclosing type,
 * static-ness, visible locals, expected type, plus package / imports of the unit.
 */
final class JdtContextAnalyzer {

    static final String MARKER = "__codeassist_completion__";

    enum Kind {MEMBER_ACCESS, NAME_REFERENCE, TYPE_REFERENCE, PACKAGE_REFERENCE, IMPORT_REFERENCE, NONE}

    static final class ScopeVar {
        final String name;
        final TypeBinding type;
        final boolean parameter;

        ScopeVar(String name, TypeBinding type, boolean parameter) {
            this.name = name;
            this.type = type;
            this.parameter = parameter;
        }
    }

    static final class UnitInfo {
        static final UnitInfo EMPTY = new UnitInfo("", new HashSet<>(), new HashSet<>(), -1);
        final String enclosingPackage;
        final Set<String> importedFqns;
        final Set<String> importedPackages;
        /** end offset of the last import / package declaration, -1 if none */
        final int importAnchorEnd;

        UnitInfo(String enclosingPackage, Set<String> importedFqns, Set<String> importedPackages, int importAnchorEnd) {
            this.enclosingPackage = enclosingPackage;
            this.importedFqns = importedFqns;
            this.importedPackages = importedPackages;
            this.importAnchorEnd = importAnchorEnd;
        }
    }

    static final class Context {
        final Kind kind;
        final String prefix;
        final TypeBinding qualifierType;
        final boolean staticQualifier;
        final String qualifierPath;
        final ReferenceBinding enclosingType;
        final boolean inStaticContext;
        final TypeBinding expectedType;
        final List<ScopeVar> locals;
        final UnitInfo unit;
        final Scope typeScope;

        Context(Kind kind, String prefix, TypeBinding qualifierType, boolean staticQualifier, String qualifierPath,
                ReferenceBinding enclosingType, boolean inStaticContext, TypeBinding expectedType,
                List<ScopeVar> locals, UnitInfo unit, Scope typeScope) {
            this.kind = kind;
            this.prefix = prefix;
            this.qualifierType = qualifierType;
            this.staticQualifier = staticQualifier;
            this.qualifierPath = qualifierPath;
            this.enclosingType = enclosingType;
            this.inStaticContext = inStaticContext;
            this.expectedType = expectedType;
            this.locals = locals;
            this.unit = unit;
            this.typeScope = typeScope;
        }

        static Context none(String prefix, UnitInfo unit) {
            return new Context(Kind.NONE, prefix, null, false, null, null, false, null, new ArrayList<>(), unit, null);
        }
    }

    /** Stackless control-flow signal that stops the traversal once the marker was found. */
    private static final class MarkerFound extends RuntimeException {
        static final MarkerFound INSTANCE = new MarkerFound();

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }

    private JdtContextAnalyzer() {
    }

    static Context analyze(CompilationUnitDeclaration cud, int markerStart, String prefix) {
        UnitInfo unit = unitInfo(cud);
        Context imp = importContext(cud, prefix, unit);
        if (imp != null) return imp;
        Visitor visitor = new Visitor(prefix, markerStart, unit);
        try {
            cud.traverse(visitor, cud.scope);
        } catch (Throwable ignored) {
            // MarkerFound or a recovery hiccup
        }
        return visitor.result != null ? visitor.result : Context.none(prefix, unit);
    }

    private static Context importContext(CompilationUnitDeclaration cud, String prefix, UnitInfo unit) {
        if (cud.imports == null) return null;
        for (ImportReference ir : cud.imports) {
            char[][] tokens = ir.tokens;
            for (int i = 0; i < tokens.length; i++) {
                if (MARKER.equals(new String(tokens[i]))) {
                    String path = JdtNameEnvironment.join(tokens, i);
                    return new Context(Kind.IMPORT_REFERENCE, prefix, null, false, path, null, false, null,
                            new ArrayList<>(), unit, null);
                }
            }
        }
        return null;
    }

    private static UnitInfo unitInfo(CompilationUnitDeclaration cud) {
        String pkg = cud.currentPackage != null ? JdtNameEnvironment.join(cud.currentPackage.tokens, cud.currentPackage.tokens.length) : "";
        Set<String> fqns = new HashSet<>();
        Set<String> pkgs = new HashSet<>();
        int anchor = cud.currentPackage != null ? cud.currentPackage.declarationSourceEnd : -1;
        if (cud.imports != null) {
            for (ImportReference imp : cud.imports) {
                if (imp.isStatic()) continue;
                String name = JdtNameEnvironment.join(imp.tokens, imp.tokens.length);
                if ((imp.bits & ASTNode.OnDemand) != 0) pkgs.add(name);
                else fqns.add(name);
                if (imp.declarationSourceEnd > anchor) anchor = imp.declarationSourceEnd;
            }
        }
        return new UnitInfo(pkg, fqns, pkgs, anchor);
    }

    private static final class Visitor extends ASTVisitor {
        private final String prefix;
        private final int markerStart;
        private final UnitInfo unit;
        Context result;

        private final ArrayDeque<ReferenceBinding> typeStack = new ArrayDeque<>();
        private final ArrayDeque<Boolean> methodStatic = new ArrayDeque<>();
        private final ArrayDeque<Object> methodReturn = new ArrayDeque<>();
        private final ArrayDeque<Object> expected = new ArrayDeque<>();
        private final List<ScopeVar> locals = new ArrayList<>();
        private static final Object NULL = new Object();

        Visitor(String prefix, int markerStart, UnitInfo unit) {
            this.prefix = prefix;
            this.markerStart = markerStart;
            this.unit = unit;
        }

        private static Object box(TypeBinding t) {
            return t == null ? NULL : t;
        }

        private static TypeBinding unbox(Object o) {
            return o instanceof TypeBinding t ? t : null;
        }

        // --- enclosing type ---
        @Override
        public boolean visit(TypeDeclaration td, CompilationUnitScope scope) {
            pushType(td);
            return true;
        }

        @Override
        public boolean visit(TypeDeclaration td, ClassScope scope) {
            pushType(td);
            return true;
        }

        @Override
        public boolean visit(TypeDeclaration td, BlockScope scope) {
            pushType(td);
            return true;
        }

        private void pushType(TypeDeclaration td) {
            typeStack.addLast(td.binding != null ? td.binding : DUMMY_TYPE_MARK);
        }

        private void popType() {
            typeStack.pollLast();
        }

        @Override
        public void endVisit(TypeDeclaration td, CompilationUnitScope scope) {
            popType();
        }

        @Override
        public void endVisit(TypeDeclaration td, ClassScope scope) {
            popType();
        }

        @Override
        public void endVisit(TypeDeclaration td, BlockScope scope) {
            popType();
        }

        // --- enclosing method ---
        @Override
        public boolean visit(MethodDeclaration md, ClassScope scope) {
            enterMethod(md.binding != null && md.binding.isStatic(), md.binding != null ? md.binding.returnType : null, md.arguments);
            return true;
        }

        @Override
        public void endVisit(MethodDeclaration md, ClassScope scope) {
            exitMethod();
        }

        @Override
        public boolean visit(ConstructorDeclaration cd, ClassScope scope) {
            enterMethod(false, null, cd.arguments);
            return true;
        }

        @Override
        public void endVisit(ConstructorDeclaration cd, ClassScope scope) {
            exitMethod();
        }

        // --- locals + expected type ---
        @Override
        public boolean visit(LocalDeclaration ld, BlockScope scope) {
            TypeBinding type = ld.binding != null ? ld.binding.type : null;
            if (ld.sourceStart < markerStart) locals.add(new ScopeVar(new String(ld.name), type, false));
            expected.addLast(box(type));
            return true;
        }

        @Override
        public void endVisit(LocalDeclaration ld, BlockScope scope) {
            expected.pollLast();
        }

        @Override
        public boolean visit(Assignment a, BlockScope scope) {
            TypeBinding type = null;
            try {
                type = a.lhs.resolvedType;
            } catch (Throwable ignored) {
            }
            expected.addLast(box(type));
            return true;
        }

        @Override
        public void endVisit(Assignment a, BlockScope scope) {
            expected.pollLast();
        }

        @Override
        public boolean visit(ReturnStatement r, BlockScope scope) {
            expected.addLast(methodReturn.isEmpty() ? NULL : methodReturn.peekLast());
            return true;
        }

        @Override
        public void endVisit(ReturnStatement r, BlockScope scope) {
            expected.pollLast();
        }

        // --- marker references ---
        @Override
        public boolean visit(QualifiedNameReference ref, BlockScope scope) {
            onQualifiedName(ref, scope);
            return true;
        }

        @Override
        public boolean visit(QualifiedNameReference ref, ClassScope scope) {
            onQualifiedName(ref, scope);
            return true;
        }

        @Override
        public boolean visit(FieldReference ref, BlockScope scope) {
            onFieldRef(ref);
            return true;
        }

        @Override
        public boolean visit(FieldReference ref, ClassScope scope) {
            onFieldRef(ref);
            return true;
        }

        @Override
        public boolean visit(MessageSend ms, BlockScope scope) {
            onMessageSend(ms);
            return true;
        }

        @Override
        public boolean visit(SingleNameReference ref, BlockScope scope) {
            onSingleName(ref);
            return true;
        }

        @Override
        public boolean visit(SingleNameReference ref, ClassScope scope) {
            onSingleName(ref);
            return true;
        }

        @Override
        public boolean visit(SingleTypeReference ref, BlockScope scope) {
            onTypeRef(new String(ref.token), scope);
            return true;
        }

        @Override
        public boolean visit(SingleTypeReference ref, ClassScope scope) {
            onTypeRef(new String(ref.token), scope);
            return true;
        }

        @Override
        public boolean visit(QualifiedTypeReference ref, BlockScope scope) {
            onQualifiedType(ref);
            return true;
        }

        @Override
        public boolean visit(QualifiedTypeReference ref, ClassScope scope) {
            onQualifiedType(ref);
            return true;
        }

        private void enterMethod(boolean isStatic, TypeBinding ret, Argument[] args) {
            methodStatic.addLast(isStatic);
            methodReturn.addLast(box(ret));
            if (args != null) {
                for (Argument a : args) {
                    locals.add(new ScopeVar(new String(a.name), a.binding != null ? a.binding.type : null, true));
                }
            }
        }

        private void exitMethod() {
            methodStatic.pollLast();
            methodReturn.pollLast();
        }

        private void onQualifiedName(QualifiedNameReference ref, Scope scope) {
            char[][] tokens = ref.tokens;
            if (result != null || tokens.length < 2 || !MARKER.equals(new String(tokens[tokens.length - 1]))) return;
            String path = JdtNameEnvironment.join(tokens, tokens.length - 1);
            Object[] resolved = resolveQualifier(ref, scope);
            TypeBinding type = (TypeBinding) resolved[0];
            if (type != null) capture(Kind.MEMBER_ACCESS, type, (Boolean) resolved[1], path, null);
            else capture(Kind.PACKAGE_REFERENCE, null, false, path, null);
        }

        /** {type, isStatic}: the qualifier as a (package-qualified) type first, then a variable/field chain. */
        private Object[] resolveQualifier(QualifiedNameReference ref, Scope scope) {
            char[][] toks = ref.tokens;
            char[][] qualifier = Arrays.copyOfRange(toks, 0, toks.length - 1);
            try {
                TypeBinding asType = scope.getType(qualifier, qualifier.length);
                if (asType instanceof ReferenceBinding rb && asType.isValidBinding()) return new Object[]{rb, true};
            } catch (Throwable ignored) {
            }
            Binding first = null;
            try {
                first = scope.getBinding(toks[0], Binding.VARIABLE | Binding.TYPE, ref, true);
                if (first != null && !first.isValidBinding()) first = null;
            } catch (Throwable ignored) {
            }
            TypeBinding type = null;
            boolean isStatic = false;
            if (first instanceof VariableBinding vb) {
                type = vb.type;
            } else if (first instanceof ReferenceBinding rb) {
                type = rb;
                isStatic = true;
            }
            for (int i = 1; i < toks.length - 1; i++) {
                if (!(type instanceof ReferenceBinding recv)) return new Object[]{null, false};
                FieldBinding field = null;
                try {
                    field = scope.getField(recv, toks[i], ref);
                    if (field != null && !field.isValidBinding()) field = null;
                } catch (Throwable ignored) {
                }
                if (field != null) {
                    type = field.type;
                    isStatic = false;
                    continue;
                }
                ReferenceBinding member = null;
                try {
                    ReferenceBinding[] members = recv.memberTypes();
                    if (members != null) {
                        for (ReferenceBinding m : members) {
                            if (new String(m.sourceName()).equals(new String(toks[i]))) {
                                member = m;
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (member == null) return new Object[]{null, false};
                type = member;
                isStatic = true;
            }
            return new Object[]{type, isStatic};
        }

        private void onFieldRef(FieldReference ref) {
            if (result != null || !MARKER.equals(new String(ref.token))) return;
            TypeBinding type = null;
            try {
                type = ref.receiver.resolvedType;
            } catch (Throwable ignored) {
            }
            capture(Kind.MEMBER_ACCESS, type, false, null, null);
        }

        private void onMessageSend(MessageSend ms) {
            if (result != null || !MARKER.equals(new String(ms.selector))) return;
            boolean isStatic = ms.receiver instanceof SingleNameReference snr && snr.binding instanceof ReferenceBinding;
            TypeBinding type = null;
            try {
                type = ms.receiver.resolvedType;
            } catch (Throwable ignored) {
            }
            if (ms.receiver != null && ms.receiver.isImplicitThis()) {
                capture(Kind.NAME_REFERENCE, null, false, null, null);
                return;
            }
            capture(Kind.MEMBER_ACCESS, type, isStatic, null, null);
        }

        private void onSingleName(SingleNameReference ref) {
            if (result != null || !MARKER.equals(new String(ref.token))) return;
            capture(Kind.NAME_REFERENCE, null, false, null, null);
        }

        private void onTypeRef(String name, Scope scope) {
            if (result != null || !MARKER.equals(name)) return;
            capture(Kind.TYPE_REFERENCE, null, false, null, scope);
        }

        private void onQualifiedType(QualifiedTypeReference ref) {
            char[][] tokens = ref.tokens;
            if (result != null || tokens.length < 2 || !MARKER.equals(new String(tokens[tokens.length - 1]))) return;
            String head = new String(tokens[0]);
            for (ScopeVar v : locals) if (v.name.equals(head)) return;
            capture(Kind.PACKAGE_REFERENCE, null, false, JdtNameEnvironment.join(tokens, tokens.length - 1), null);
        }

        private void capture(Kind kind, TypeBinding qualifierType, boolean staticQualifier, String qualifierPath, Scope typeScope) {
            ReferenceBinding enclosing = typeStack.isEmpty() || typeStack.peekLast() == DUMMY_TYPE_MARK ? null : typeStack.peekLast();
            result = new Context(kind, prefix, qualifierType, staticQualifier, qualifierPath, enclosing,
                    !methodStatic.isEmpty() && methodStatic.peekLast(),
                    expected.isEmpty() ? null : unbox(expected.peekLast()),
                    new ArrayList<>(locals), unit, typeScope);
            throw MarkerFound.INSTANCE;
        }
    }

    /** Placeholder for a type declaration without binding (ArrayDeque doesn't accept null). */
    private static final ReferenceBinding DUMMY_TYPE_MARK = new org.eclipse.jdt.internal.compiler.lookup.ProblemReferenceBinding(
            new char[][]{"?".toCharArray()}, null, 0);
}
