package pro.sketchware.editor.codeassist.java;

import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rosemoe.sora.lang.completion.CompletionItemKind;
import pro.sketchware.editor.codeassist.ClasspathIndex;
import pro.sketchware.editor.codeassist.CodeAssistItem;
import pro.sketchware.editor.codeassist.PrefixMatcher;
import pro.sketchware.editor.codeassist.java.JdtContextAnalyzer.Context;
import pro.sketchware.editor.codeassist.java.JdtContextAnalyzer.Kind;
import pro.sketchware.editor.codeassist.java.JdtContextAnalyzer.ScopeVar;

/**
 * Port of CodeAssist's {@code CandidateCollector} + {@code InternalMembers} + {@code CompletionRanker}:
 * collects candidates for the analyzed context from resolved bindings (members, locals, enclosing
 * members) and from the classpath index (unimported types with auto-import, packages), then ranks
 * them (exact / prefix match, assignable to the expected type, proximity, deprecation).
 */
final class JdtCandidates {

    private enum Proximity {LOCAL, PARAMETER, OWN_MEMBER, NESTED_TYPE, INHERITED, OBJECT_MEMBER, PACKAGE, UNIMPORTED_TYPE}

    private static final class Candidate {
        String name;
        String insertText;
        String presentation;
        String tail;
        CompletionItemKind kind;
        TypeBinding type;
        Proximity proximity;
        boolean deprecated;
        boolean discouraged;
        int caret = -1;
        String importFqn;
    }

    private JdtCandidates() {
    }

    static List<CodeAssistItem> collect(Context ctx, ClasspathIndex index, int importOffset, boolean appendCallParens) {
        List<Candidate> candidates = switch (ctx.kind) {
            case MEMBER_ACCESS -> members(ctx, appendCallParens);
            case NAME_REFERENCE -> {
                List<Candidate> inScope = names(ctx, appendCallParens);
                Set<String> taken = new HashSet<>();
                for (Candidate c : inScope) taken.add(c.name);
                inScope.addAll(unimportedTypes(ctx, index, taken));
                yield inScope;
            }
            case TYPE_REFERENCE -> unimportedTypes(ctx, index, new HashSet<>());
            case PACKAGE_REFERENCE, IMPORT_REFERENCE -> packageChildren(ctx, index);
            case NONE -> new ArrayList<>();
        };
        List<CodeAssistItem> items = new ArrayList<>(candidates.size());
        for (Candidate c : candidates) {
            CodeAssistItem item = new CodeAssistItem(c.presentation, c.tail, c.kind, ctx.prefix.length(), c.insertText)
                    .caret(c.caret).score(score(c, ctx));
            if (c.importFqn != null) item.withImport("import " + c.importFqn + ";\n", importOffset);
            items.add(item);
        }
        items.sort((a, b) -> {
            int cmp = Integer.compare(a.score, b.score);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.insertText.length(), b.insertText.length());
            return cmp != 0 ? cmp : a.insertText.compareTo(b.insertText);
        });
        return items;
    }

    // ---------------------------------------------------------------- resolved bindings

    private static List<Candidate> members(Context ctx, boolean appendCallParens) {
        List<Candidate> out = new ArrayList<>();
        if (!(ctx.qualifierType instanceof ReferenceBinding type)) return out;
        ReferenceBinding from = ctx.enclosingType;
        boolean pkg = samePackage(type, from);
        boolean onInstance = !ctx.staticQualifier;
        PrefixMatcher matcher = new PrefixMatcher(ctx.prefix);
        for (MethodBinding m : methods(type)) {
            if (ctx.staticQualifier && !m.isStatic()) continue;
            if (!accessible(m.isPublic(), m.isPrivate(), m.isProtected(), m.declaringClass, from, pkg)) continue;
            if (!matcher.matches(new String(m.selector))) continue;
            out.add(methodCandidate(m, from, appendCallParens, onInstance && m.isStatic()));
        }
        for (FieldBinding f : fields(type)) {
            if (ctx.staticQualifier && !f.isStatic()) continue;
            if (!accessible(f.isPublic(), f.isPrivate(), f.isProtected(), f.declaringClass, from, pkg)) continue;
            if (!matcher.matches(new String(f.name))) continue;
            out.add(fieldCandidate(f, from, onInstance && f.isStatic()));
        }
        if (ctx.staticQualifier) {
            for (ReferenceBinding t : memberTypes(type)) {
                if (!accessible(t.isPublic(), t.isPrivate(), t.isProtected(), t.enclosingType(), from, pkg)) continue;
                if (!matcher.matches(new String(t.sourceName()))) continue;
                out.add(typeCandidate(t));
            }
            if (matcher.matches("class")) {
                Candidate c = keyword("class", "Class");
                c.proximity = Proximity.OWN_MEMBER;
                out.add(c);
            }
        }
        return out;
    }

    private static List<Candidate> names(Context ctx, boolean appendCallParens) {
        Map<String, Candidate> out = new LinkedHashMap<>();
        PrefixMatcher matcher = new PrefixMatcher(ctx.prefix);
        for (ScopeVar v : ctx.locals) {
            if (!matcher.matches(v.name)) continue;
            Candidate c = new Candidate();
            c.name = c.insertText = c.presentation = v.name;
            c.tail = v.type != null ? display(v.type) : null;
            c.kind = CompletionItemKind.Variable;
            c.type = v.type;
            c.proximity = v.parameter ? Proximity.PARAMETER : Proximity.LOCAL;
            out.putIfAbsent("v:" + v.name, c);
        }
        ReferenceBinding from = ctx.enclosingType;
        // walk enclosing types too (inner / anonymous classes see the outer members)
        ReferenceBinding type = from;
        int depth = 0;
        while (type != null && depth++ < 6) {
            for (MethodBinding m : methods(type)) {
                if (ctx.inStaticContext && !m.isStatic()) continue;
                String selector = new String(m.selector);
                if (matcher.matches(selector)) {
                    out.putIfAbsent("m:" + selector + "/" + (m.parameters == null ? 0 : m.parameters.length),
                            methodCandidate(m, from, appendCallParens, false));
                }
            }
            for (FieldBinding f : fields(type)) {
                if (ctx.inStaticContext && !f.isStatic()) continue;
                String name = new String(f.name);
                if (matcher.matches(name)) out.putIfAbsent("f:" + name, fieldCandidate(f, from, false));
            }
            for (ReferenceBinding t : memberTypes(type)) {
                String name = new String(t.sourceName());
                if (matcher.matches(name)) out.putIfAbsent("t:" + name, typeCandidate(t));
            }
            try {
                type = type.enclosingType();
            } catch (Throwable e) {
                type = null;
            }
        }
        return new ArrayList<>(out.values());
    }

    // ---------------------------------------------------------------- index

    private static List<Candidate> unimportedTypes(Context ctx, ClasspathIndex index, Set<String> taken) {
        List<Candidate> out = new ArrayList<>();
        if (ctx.prefix.isEmpty()) return out;
        boolean rankByType = ctx.expectedType != null && ctx.typeScope != null;
        for (String fqn : index.findTypes(ctx.prefix, 60)) {
            String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
            if (taken.contains(simple)) continue;
            boolean collides = false;
            for (String imported : ctx.unit.importedFqns) {
                if (!imported.equals(fqn) && imported.endsWith("." + simple)) {
                    collides = true;
                    break;
                }
            }
            Candidate c = new Candidate();
            c.name = simple;
            c.insertText = collides ? fqn : simple;
            c.presentation = simple;
            int dot = fqn.lastIndexOf('.');
            String pkg = dot < 0 ? "" : fqn.substring(0, dot);
            c.tail = pkg;
            c.kind = CompletionItemKind.Class;
            c.proximity = Proximity.UNIMPORTED_TYPE;
            if (!collides && needsImport(fqn, pkg, ctx)) c.importFqn = fqn;
            if (rankByType) c.type = resolveType(ctx.typeScope, fqn);
            out.add(c);
        }
        return out;
    }

    private static boolean needsImport(String fqn, String pkg, Context ctx) {
        if (pkg.isEmpty() || pkg.equals("java.lang") || pkg.equals(ctx.unit.enclosingPackage)) return false;
        return !ctx.unit.importedFqns.contains(fqn) && !ctx.unit.importedPackages.contains(pkg);
    }

    private static TypeBinding resolveType(Scope scope, String fqn) {
        try {
            String[] parts = fqn.split("\\.");
            char[][] compound = new char[parts.length][];
            for (int i = 0; i < parts.length; i++) compound[i] = parts[i].toCharArray();
            TypeBinding type = scope.getType(compound, compound.length);
            return type != null && type.isValidBinding() ? type : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private static List<Candidate> packageChildren(Context ctx, ClasspathIndex index) {
        List<Candidate> out = new ArrayList<>();
        String q = ctx.qualifierPath == null ? "" : ctx.qualifierPath;
        PrefixMatcher matcher = new PrefixMatcher(ctx.prefix);
        for (String sub : index.subPackages(q)) {
            if (!matcher.matches(sub)) continue;
            Candidate c = new Candidate();
            c.name = c.insertText = c.presentation = sub;
            c.tail = "package";
            c.kind = CompletionItemKind.Module;
            c.proximity = Proximity.PACKAGE;
            out.add(c);
        }
        if (!q.isEmpty()) {
            for (String simple : index.typesInPackage(q)) {
                if (!matcher.matches(simple)) continue;
                Candidate c = new Candidate();
                c.name = c.insertText = c.presentation = simple;
                c.tail = q;
                c.kind = CompletionItemKind.Class;
                c.proximity = Proximity.NESTED_TYPE;
                out.add(c);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- builders

    private static Candidate methodCandidate(MethodBinding m, ReferenceBinding from, boolean appendCallParens, boolean discouraged) {
        Candidate c = new Candidate();
        String name = new String(m.selector);
        TypeBinding[] params = m.parameters == null ? new TypeBinding[0] : m.parameters;
        c.name = name;
        c.insertText = appendCallParens ? name + "()" : name;
        if (appendCallParens && params.length > 0) c.caret = name.length() + 1;
        StringBuilder presentation = new StringBuilder(name).append('(');
        for (int i = 0; i < params.length; i++) {
            if (i > 0) presentation.append(", ");
            presentation.append(display(params[i]));
        }
        c.presentation = presentation.append(')').toString();
        c.tail = display(m.returnType);
        c.kind = m.isConstructor() ? CompletionItemKind.Constructor : CompletionItemKind.Method;
        c.type = m.returnType;
        c.proximity = proximity(m.declaringClass, from);
        c.deprecated = m.isViewedAsDeprecated();
        c.discouraged = discouraged;
        return c;
    }

    private static Candidate fieldCandidate(FieldBinding f, ReferenceBinding from, boolean discouraged) {
        Candidate c = new Candidate();
        c.name = c.insertText = c.presentation = new String(f.name);
        c.tail = display(f.type);
        c.kind = f.isStatic() && f.isFinal() ? CompletionItemKind.Constant : CompletionItemKind.Field;
        c.type = f.type;
        c.proximity = proximity(f.declaringClass, from);
        c.deprecated = f.isViewedAsDeprecated();
        c.discouraged = discouraged;
        return c;
    }

    private static Candidate typeCandidate(ReferenceBinding t) {
        Candidate c = new Candidate();
        c.name = c.insertText = c.presentation = new String(t.sourceName());
        c.tail = packageName(t);
        c.kind = t.isInterface() ? CompletionItemKind.Interface : t.isEnum() ? CompletionItemKind.Enum : CompletionItemKind.Class;
        c.type = t;
        c.proximity = Proximity.NESTED_TYPE;
        c.deprecated = t.isViewedAsDeprecated();
        return c;
    }

    private static Candidate keyword(String word, String tail) {
        Candidate c = new Candidate();
        c.name = c.insertText = c.presentation = word;
        c.tail = tail;
        c.kind = CompletionItemKind.Keyword;
        c.proximity = Proximity.OWN_MEMBER;
        return c;
    }

    private static Proximity proximity(ReferenceBinding declaring, ReferenceBinding from) {
        if (declaring != null && "java.lang.Object".equals(name(declaring))) return Proximity.OBJECT_MEMBER;
        if (from != null && declaring != null && name(declaring).equals(name(from))) return Proximity.OWN_MEMBER;
        return Proximity.INHERITED;
    }

    private static int score(Candidate c, Context ctx) {
        int s = 1000;
        String prefix = ctx.prefix;
        if (c.name.equals(prefix)) s -= 500;
        else if (!prefix.isEmpty() && c.name.startsWith(prefix)) s -= 200;
        else if (!prefix.isEmpty() && c.name.regionMatches(true, 0, prefix, 0, prefix.length())) s -= 120;
        if (ctx.expectedType != null && c.type != null && assignable(c.type, ctx.expectedType)) s -= 300;
        s += switch (c.proximity) {
            case LOCAL -> 0;
            case PARAMETER -> 8;
            case OWN_MEMBER -> 25;
            case NESTED_TYPE -> 35;
            case PACKAGE -> 40;
            case INHERITED -> 55;
            case OBJECT_MEMBER -> 180;
            case UNIMPORTED_TYPE -> 300;
        };
        if (c.discouraged) s += 200;
        if (c.deprecated) s += 400;
        return s;
    }

    private static boolean assignable(TypeBinding from, TypeBinding to) {
        try {
            TypeBinding f = from.erasure();
            TypeBinding t = to.erasure();
            return f.isCompatibleWith(t) || new String(from.readableName()).equals(new String(to.readableName()));
        } catch (Throwable e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- InternalMembers

    static List<MethodBinding> methods(ReferenceBinding type) {
        Map<String, MethodBinding> out = new LinkedHashMap<>();
        visitMethods(type, out, new HashSet<>());
        return new ArrayList<>(out.values());
    }

    private static void visitMethods(ReferenceBinding t, Map<String, MethodBinding> out, Set<String> seen) {
        if (t == null || !t.isValidBinding() || !seen.add(name(t))) return;
        try {
            for (MethodBinding m : t.methods()) {
                if (m.isConstructor() || m.isSynthetic() || m.isDefaultAbstract()) continue;
                StringBuilder key = new StringBuilder(new String(m.selector)).append('(');
                if (m.parameters != null) for (TypeBinding p : m.parameters) key.append(name(p)).append(',');
                out.putIfAbsent(key.append(')').toString(), m);
            }
            visitMethods(t.superclass(), out, seen);
            ReferenceBinding[] interfaces = t.superInterfaces();
            if (interfaces != null) for (ReferenceBinding i : interfaces) visitMethods(i, out, seen);
        } catch (Throwable ignored) {
        }
    }

    static List<FieldBinding> fields(ReferenceBinding type) {
        Map<String, FieldBinding> out = new LinkedHashMap<>();
        visitFields(type, out, new HashSet<>());
        return new ArrayList<>(out.values());
    }

    private static void visitFields(ReferenceBinding t, Map<String, FieldBinding> out, Set<String> seen) {
        if (t == null || !t.isValidBinding() || !seen.add(name(t))) return;
        try {
            for (FieldBinding f : t.fields()) {
                if (f.isSynthetic()) continue;
                out.putIfAbsent(new String(f.name), f);
            }
            visitFields(t.superclass(), out, seen);
            ReferenceBinding[] interfaces = t.superInterfaces();
            if (interfaces != null) for (ReferenceBinding i : interfaces) visitFields(i, out, seen);
        } catch (Throwable ignored) {
        }
    }

    static List<ReferenceBinding> memberTypes(ReferenceBinding type) {
        Map<String, ReferenceBinding> out = new LinkedHashMap<>();
        ReferenceBinding t = type;
        Set<String> seen = new HashSet<>();
        try {
            while (t != null && t.isValidBinding() && seen.add(name(t))) {
                ReferenceBinding[] members = t.memberTypes();
                if (members != null) for (ReferenceBinding m : members) out.putIfAbsent(new String(m.sourceName()), m);
                t = t.superclass();
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<>(out.values());
    }

    private static boolean accessible(boolean isPublic, boolean isPrivate, boolean isProtected,
                                      ReferenceBinding declaring, ReferenceBinding from, boolean samePackage) {
        if (from != null && declaring != null && name(declaring).equals(name(from))) return true;
        if (isPublic) return true;
        if (isPrivate) return false;
        if (isProtected) {
            if (samePackage) return true;
            try {
                return from != null && declaring != null && from.isCompatibleWith(declaring);
            } catch (Throwable e) {
                return false;
            }
        }
        return samePackage;
    }

    private static boolean samePackage(TypeBinding a, TypeBinding b) {
        if (a == null || b == null) return false;
        return new String(a.qualifiedPackageName()).equals(new String(b.qualifiedPackageName()));
    }

    static String display(TypeBinding t) {
        if (t == null) return "?";
        return new String(t.shortReadableName()).replace("? super ", "").replace("? extends ", "");
    }

    private static String packageName(TypeBinding t) {
        String pkg = new String(t.qualifiedPackageName());
        return pkg.isEmpty() ? null : pkg;
    }

    private static String name(TypeBinding t) {
        return new String(t.readableName());
    }
}
