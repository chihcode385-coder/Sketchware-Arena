package pro.sketchware.editor.codeassist.kotlin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.lang.completion.CompletionItemKind;
import pro.sketchware.editor.codeassist.BinaryTypes;
import pro.sketchware.editor.codeassist.ClasspathIndex;
import pro.sketchware.editor.codeassist.CodeAssistItem;
import pro.sketchware.editor.codeassist.CodeAssistProject;
import pro.sketchware.editor.codeassist.CompletionEngine;
import pro.sketchware.editor.codeassist.PrefixMatcher;

/**
 * Kotlin completion. CodeAssist's Kotlin engine (its own Kotlin PSI + analysis, ~7.7 MB) is too heavy to
 * bundle, so this engine infers types from the source text (declarations, constructor calls,
 * {@code findViewById<T>}, call chains) and reads members of Java / Android classes from the classpath
 * bytecode, presenting getters as Kotlin properties. Also: declared names, members of the class'
 * superclass (e.g. Activity), types with auto-import, keywords and templates.
 */
public final class KotlinCompletionEngine implements CompletionEngine {

    private static final String[] KEYWORDS = {
            "abstract", "annotation", "as", "break", "by", "catch", "class", "companion", "const", "constructor",
            "continue", "data", "do", "else", "enum", "false", "final", "finally", "for", "fun", "if", "import",
            "in", "init", "inline", "inner", "interface", "internal", "is", "lateinit", "null", "object", "open",
            "operator", "override", "package", "private", "protected", "public", "return", "sealed", "super",
            "suspend", "this", "throw", "true", "try", "typealias", "val", "var", "vararg", "when", "where", "while"
    };
    private static final Map<String, String> KOTLIN_TYPES = new HashMap<>();
    private static final Set<String> DEFAULT_IMPORT_PACKAGES = new HashSet<>();

    static {
        KOTLIN_TYPES.put("String", "java.lang.String");
        KOTLIN_TYPES.put("Any", "java.lang.Object");
        KOTLIN_TYPES.put("CharSequence", "java.lang.CharSequence");
        KOTLIN_TYPES.put("Throwable", "java.lang.Throwable");
        KOTLIN_TYPES.put("Exception", "java.lang.Exception");
        KOTLIN_TYPES.put("RuntimeException", "java.lang.RuntimeException");
        KOTLIN_TYPES.put("List", "java.util.List");
        KOTLIN_TYPES.put("MutableList", "java.util.List");
        KOTLIN_TYPES.put("ArrayList", "java.util.ArrayList");
        KOTLIN_TYPES.put("Map", "java.util.Map");
        KOTLIN_TYPES.put("MutableMap", "java.util.Map");
        KOTLIN_TYPES.put("HashMap", "java.util.HashMap");
        KOTLIN_TYPES.put("LinkedHashMap", "java.util.LinkedHashMap");
        KOTLIN_TYPES.put("Set", "java.util.Set");
        KOTLIN_TYPES.put("MutableSet", "java.util.Set");
        KOTLIN_TYPES.put("HashSet", "java.util.HashSet");
        KOTLIN_TYPES.put("StringBuilder", "java.lang.StringBuilder");
        KOTLIN_TYPES.put("Iterator", "java.util.Iterator");
        DEFAULT_IMPORT_PACKAGES.add("java.lang");
        DEFAULT_IMPORT_PACKAGES.add("kotlin");
        DEFAULT_IMPORT_PACKAGES.add("kotlin.collections");
        DEFAULT_IMPORT_PACKAGES.add("kotlin.text");
        DEFAULT_IMPORT_PACKAGES.add("kotlin.io");
        DEFAULT_IMPORT_PACKAGES.add("kotlin.ranges");
    }

    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+([\\w.]+)(\\.\\*)?(?:\\s+as\\s+(\\w+))?", Pattern.MULTILINE);
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)", Pattern.MULTILINE);
    private static final Pattern CLASS_SUPER = Pattern.compile("\\bclass\\s+(\\w+)[^{:]*:\\s*([\\w.]+)\\s*(?:\\(|\\{|,|$)", Pattern.MULTILINE);
    private static final Pattern DECLARED = Pattern.compile("\\b(?:val|var|fun|class|object|interface|typealias)\\s+(?:<[^>]*>\\s*)?([A-Za-z_]\\w*)");
    private static final Pattern PARAM = Pattern.compile("[(,]\\s*(?:val\\s+|var\\s+)?([a-z_]\\w*)\\s*:\\s*[A-Z]");

    private final CodeAssistProject project;

    public KotlinCompletionEngine(CodeAssistProject project) {
        this.project = project;
    }

    @Override
    public List<CodeAssistItem> complete(String text, int offset) {
        offset = Math.max(0, Math.min(offset, text.length()));
        String prefix = TextScan.identifierPrefix(text, offset);
        int start = offset - prefix.length();
        if (TextScan.inCommentOrString(text, start, true)) return Collections.emptyList();
        ClasspathIndex index = project.index();
        Imports imports = new Imports(text);
        List<CodeAssistItem> out = new ArrayList<>();
        int dot = TextScan.dotBefore(text, start);
        if (dot >= 0) {
            String receiver = TextScan.receiverBefore(text, dot);
            if (receiver.isEmpty()) return out;
            TypeRef type = new Inference(text, start, imports, index).infer(receiver, 0);
            if (type != null) out.addAll(members(index, type, prefix));
            if (type == null || !type.isStatic) out.addAll(scopeFunctions(prefix));
            return out;
        }
        if (prefix.isEmpty()) return out;
        PrefixMatcher matcher = new PrefixMatcher(prefix);
        Set<String> seen = new HashSet<>();
        // declared names in the file
        for (Pattern p : new Pattern[]{DECLARED, PARAM}) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                String name = m.group(1);
                if (m.start(1) <= offset && offset <= m.end(1)) continue;
                if (!seen.add(name) || !matcher.matches(name)) continue;
                out.add(new CodeAssistItem(name, "declared", Character.isUpperCase(name.charAt(0))
                        ? CompletionItemKind.Class : CompletionItemKind.Variable, prefix.length(), name).score(100 + grade(matcher, name)));
            }
        }
        // members of the enclosing class' superclass (Activity, Fragment, ...)
        String superType = enclosingSuperType(text, start, imports, index);
        if (superType != null) {
            for (CodeAssistItem item : members(index, new TypeRef(superType, false), prefix)) {
                if (seen.add(item.insertText)) out.add(item.score(item.score + 100));
            }
        }
        for (String keyword : KEYWORDS) {
            int g = matcher.grade(keyword);
            if (g <= PrefixMatcher.PREFIX_CI) {
                out.add(new CodeAssistItem(keyword, "keyword", CompletionItemKind.Keyword, prefix.length(), keyword).score(400 + g));
            }
        }
        out.addAll(templates(prefix));
        // types, with auto-import
        int importOffset = importOffset(text);
        String pkg = imports.packageName;
        for (String fqn : index.findTypes(prefix, 50)) {
            String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
            if (seen.contains(simple)) continue;
            String typePkg = fqn.lastIndexOf('.') < 0 ? "" : fqn.substring(0, fqn.lastIndexOf('.'));
            CodeAssistItem item = new CodeAssistItem(simple, typePkg, CompletionItemKind.Class, prefix.length(), simple)
                    .score(600 + grade(matcher, simple) * 10 + simple.length());
            boolean visible = DEFAULT_IMPORT_PACKAGES.contains(typePkg) || typePkg.equals(pkg)
                    || imports.explicit.containsValue(fqn) || imports.wildcards.contains(typePkg);
            if (!visible) {
                if (imports.explicit.containsKey(simple)) continue; // another type with that name is imported
                item.withImport("import " + fqn + "\n", importOffset);
            }
            out.add(item);
        }
        out.sort((a, b) -> a.score != b.score ? Integer.compare(a.score, b.score) : a.insertText.compareTo(b.insertText));
        return out;
    }

    private static int grade(PrefixMatcher matcher, String name) {
        return matcher.grade(name);
    }

    // ---------------------------------------------------------------- members

    private static List<CodeAssistItem> members(ClasspathIndex index, TypeRef type, String prefix) {
        List<CodeAssistItem> out = new ArrayList<>();
        PrefixMatcher matcher = new PrefixMatcher(prefix);
        Map<String, CodeAssistItem> properties = new LinkedHashMap<>();
        List<BinaryTypes.Member> members = BinaryTypes.members(index, type.fqn);
        Set<String> setters = new HashSet<>();
        for (BinaryTypes.Member m : members) {
            if (m.method && m.name.startsWith("set") && m.parameterTypes.length == 1) setters.add(m.name.substring(3));
        }
        int order = 0;
        for (BinaryTypes.Member m : members) {
            order++;
            if (type.isStatic != m.isStatic) continue;
            int base = (m.owner.equals("Object") ? 300 : 0) + (m.deprecated ? 400 : 0) + Math.min(order, 200);
            if (m.method) {
                String property = propertyName(m);
                if (property != null && !type.isStatic) {
                    if (matcher.matches(property) && !properties.containsKey(property)) {
                        boolean mutable = setters.contains(m.name.startsWith("is") ? m.name.substring(2) : m.name.substring(3));
                        properties.put(property, new CodeAssistItem(property, m.type + (mutable ? "  (var)" : "  (val)"),
                                CompletionItemKind.Property, prefix.length(), property)
                                .score(base + matcher.grade(property) * 50));
                    }
                    continue;
                }
                if (!matcher.matches(m.name)) continue;
                String label = m.name + "(" + String.join(", ", m.parameterTypes) + ")";
                CodeAssistItem item = new CodeAssistItem(label, m.type, CompletionItemKind.Method, prefix.length(), m.name + "()")
                        .score(base + matcher.grade(m.name) * 50);
                if (m.parameterTypes.length > 0) item.caret(m.name.length() + 1);
                out.add(item);
            } else {
                if (!matcher.matches(m.name)) continue;
                out.add(new CodeAssistItem(m.name, m.type, m.isStatic ? CompletionItemKind.Constant : CompletionItemKind.Field,
                        prefix.length(), m.name).score(base + matcher.grade(m.name) * 50));
            }
        }
        out.addAll(properties.values());
        if (type.isStatic) {
            for (String nested : BinaryTypes.memberTypes(index, type.fqn)) {
                if (matcher.matches(nested)) {
                    out.add(new CodeAssistItem(nested, "class", CompletionItemKind.Class, prefix.length(), nested).score(20));
                }
            }
        }
        out.sort((a, b) -> Integer.compare(a.score, b.score));
        return out;
    }

    /** getText() → text, isEnabled() → isEnabled */
    private static String propertyName(BinaryTypes.Member m) {
        if (m.parameterTypes.length != 0 || m.type.equals("void")) return null;
        if (m.name.startsWith("get") && m.name.length() > 3 && Character.isUpperCase(m.name.charAt(3))) {
            String rest = m.name.substring(3);
            if (rest.length() > 1 && Character.isUpperCase(rest.charAt(1))) return rest; // getURL → URL
            return Character.toLowerCase(rest.charAt(0)) + rest.substring(1);
        }
        if (m.name.startsWith("is") && m.name.length() > 2 && Character.isUpperCase(m.name.charAt(2)) && m.type.equals("boolean")) {
            return m.name;
        }
        return null;
    }

    private static List<CodeAssistItem> scopeFunctions(String prefix) {
        List<CodeAssistItem> out = new ArrayList<>();
        String[][] functions = {
                {"let", "let { it }", "6"}, {"apply", "apply {  }", "8"}, {"also", "also { it }", "7"},
                {"run", "run {  }", "6"}, {"takeIf", "takeIf { it }", "9"}, {"toString", "toString()", "-1"},
        };
        for (String[] f : functions) {
            if (f[0].startsWith(prefix)) {
                out.add(new CodeAssistItem(f[0], "kotlin", CompletionItemKind.Function, prefix.length(), f[1])
                        .caret(Integer.parseInt(f[2])).score(700));
            }
        }
        return out;
    }

    private static List<CodeAssistItem> templates(String prefix) {
        List<CodeAssistItem> out = new ArrayList<>();
        String[][] templates = {
                {"toast", "Toast.makeText(this, \"\", Toast.LENGTH_SHORT).show()", "22"},
                {"logd", "Log.d(\"TAG\", \"\")", "14"},
                {"forin", "for (i in 0 until ) {\n}", "17"},
                {"foreach", "forEach {  }", "10"},
                {"fun", "fun name() {\n}", "4"},
                {"whenx", "when () {\n    else -> {}\n}", "6"},
                {"ifnull", "if ( == null) {\n}", "4"},
                {"println", "println()", "8"},
        };
        String lower = prefix.toLowerCase();
        for (String[] t : templates) {
            if (t[0].startsWith(lower)) {
                out.add(new CodeAssistItem(t[0], "template", CompletionItemKind.Snippet, prefix.length(), t[1])
                        .caret(Integer.parseInt(t[2])).score(450));
            }
        }
        return out;
    }

    private static int importOffset(String text) {
        Matcher m = IMPORT.matcher(text);
        int end = -1;
        while (m.find()) end = m.end();
        if (end < 0) {
            Matcher p = PACKAGE.matcher(text);
            if (p.find()) end = p.end();
        }
        if (end < 0) return 0;
        int nl = text.indexOf('\n', end);
        return nl < 0 ? text.length() : nl + 1;
    }

    private static String enclosingSuperType(String text, int offset, Imports imports, ClasspathIndex index) {
        Matcher m = CLASS_SUPER.matcher(text);
        String found = null;
        while (m.find() && m.start() < offset) found = m.group(2);
        return found == null ? null : resolveType(found, imports, index);
    }

    // ---------------------------------------------------------------- types

    static final class TypeRef {
        final String fqn;
        final boolean isStatic;

        TypeRef(String fqn, boolean isStatic) {
            this.fqn = fqn;
            this.isStatic = isStatic;
        }
    }

    static final class Imports {
        final Map<String, String> explicit = new HashMap<>();
        final Set<String> wildcards = new HashSet<>();
        final String packageName;

        Imports(String text) {
            Matcher m = IMPORT.matcher(text);
            while (m.find()) {
                String name = m.group(1);
                if (m.group(2) != null) {
                    wildcards.add(name);
                } else {
                    String alias = m.group(3) != null ? m.group(3) : name.substring(name.lastIndexOf('.') + 1);
                    explicit.put(alias, name);
                }
            }
            Matcher p = PACKAGE.matcher(text);
            packageName = p.find() ? p.group(1) : "";
        }
    }

    static String resolveType(String name, Imports imports, ClasspathIndex index) {
        if (name == null || name.isEmpty()) return null;
        int lt = name.indexOf('<');
        if (lt > 0) name = name.substring(0, lt);
        name = name.replace("?", "").trim();
        if (name.contains(".")) {
            if (BinaryTypes.exists(index, name)) return name;
            String head = name.substring(0, name.indexOf('.'));
            String resolvedHead = resolveType(head, imports, index);
            if (resolvedHead != null) return resolvedHead + name.substring(name.indexOf('.'));
            return null;
        }
        String explicit = imports.explicit.get(name);
        if (explicit != null) return explicit;
        String kotlin = KOTLIN_TYPES.get(name);
        if (kotlin != null) return kotlin;
        if (!imports.packageName.isEmpty() && index.hasType(imports.packageName + "." + name)) return imports.packageName + "." + name;
        for (String wildcard : imports.wildcards) {
            if (index.hasType(wildcard + "." + name)) return wildcard + "." + name;
        }
        if (index.hasType("java.lang." + name)) return "java.lang." + name;
        List<String> candidates = index.typesNamed(name);
        if (candidates.isEmpty()) return null;
        for (String c : candidates) if (c.startsWith("android.widget.") || c.startsWith("android.view.")) return c;
        for (String c : candidates) if (c.startsWith("android.")) return c;
        return candidates.get(0);
    }

    /** Type inference over the source text. */
    private static final class Inference {
        private final String text;
        private final int offset;
        private final Imports imports;
        private final ClasspathIndex index;

        Inference(String text, int offset, Imports imports, ClasspathIndex index) {
            this.text = text;
            this.offset = offset;
            this.imports = imports;
            this.index = index;
        }

        TypeRef infer(String expression, int depth) {
            if (depth > 4) return null;
            List<String> segments = TextScan.splitChain(expression.trim());
            if (segments.isEmpty()) return null;
            // fully-qualified type at the start: android.widget.Toast.makeText(...)
            int startAt = 1;
            TypeRef current = null;
            if (Character.isLowerCase(segments.get(0).charAt(0)) && segments.size() > 1) {
                StringBuilder qualified = new StringBuilder(segments.get(0));
                for (int i = 1; i < segments.size(); i++) {
                    String segment = segments.get(i);
                    if (!segment.matches("\\w+")) break;
                    qualified.append('.').append(segment);
                    if (index.hasType(qualified.toString())) {
                        current = new TypeRef(qualified.toString(), true);
                        startAt = i + 1;
                        break;
                    }
                }
            }
            if (current == null) current = first(segments.get(0), depth);
            for (int i = startAt; i < segments.size() && current != null; i++) {
                current = next(current, segments.get(i));
            }
            return current;
        }

        private TypeRef first(String segment, int depth) {
            segment = stripNullability(segment);
            if (segment.startsWith("\"")) return new TypeRef("java.lang.String", false);
            if (segment.equals("this")) {
                String superType = enclosingSuperType(text, offset, imports, index);
                return superType == null ? null : new TypeRef(superType, false);
            }
            String name = TextScan.callName(segment);
            boolean call = segment.length() > name.length();
            if (name.isEmpty()) return null;
            if (call) {
                String typeArg = TextScan.typeArgument(segment);
                if (Character.isUpperCase(name.charAt(0))) {
                    String fqn = resolveType(name, imports, index);
                    return fqn == null ? null : new TypeRef(fqn, false);
                }
                if (typeArg != null) {
                    String fqn = resolveType(typeArg, imports, index);
                    if (fqn != null) return new TypeRef(fqn, false);
                }
                String superType = enclosingSuperType(text, offset, imports, index);
                if (superType != null) {
                    String ret = BinaryTypes.returnClass(index, superType, name, TextScan.argumentCount(segment));
                    if (ret != null) return new TypeRef(ret.replace('/', '.').replace('$', '.'), false);
                }
                return null;
            }
            TypeRef declared = declaredType(name, depth);
            if (declared != null) return declared;
            if (Character.isUpperCase(name.charAt(0))) {
                String fqn = resolveType(name, imports, index);
                if (fqn != null) return new TypeRef(fqn, true);
            }
            String superType = enclosingSuperType(text, offset, imports, index);
            if (superType != null) {
                TypeRef property = property(new TypeRef(superType, false), name);
                if (property != null) return property;
            }
            return null;
        }

        private TypeRef next(TypeRef current, String segment) {
            segment = stripNullability(segment);
            String name = TextScan.callName(segment);
            if (name.isEmpty()) return null;
            if (segment.length() > name.length()) {
                String typeArg = TextScan.typeArgument(segment);
                if (typeArg != null) {
                    String fqn = resolveType(typeArg, imports, index);
                    if (fqn != null) return new TypeRef(fqn, false);
                }
                String ret = BinaryTypes.returnClass(index, current.fqn, name, TextScan.argumentCount(segment));
                return ret == null ? null : new TypeRef(ret.replace('/', '.').replace('$', '.'), false);
            }
            if (current.isStatic) {
                for (String nested : BinaryTypes.memberTypes(index, current.fqn)) {
                    if (nested.equals(name)) return new TypeRef(current.fqn + "." + name, true);
                }
            }
            return property(current, name);
        }

        private TypeRef property(TypeRef owner, String name) {
            String ret = BinaryTypes.returnClass(index, owner.fqn, name, -1);
            if (ret == null && !name.isEmpty()) {
                String cap = Character.toUpperCase(name.charAt(0)) + name.substring(1);
                ret = BinaryTypes.returnClass(index, owner.fqn, "get" + cap, 0);
                if (ret == null) ret = BinaryTypes.returnClass(index, owner.fqn, name, 0);
            }
            return ret == null ? null : new TypeRef(ret.replace('/', '.').replace('$', '.'), false);
        }

        private TypeRef declaredType(String name, int depth) {
            String n = Pattern.quote(name);
            Pattern[] typed = {
                    Pattern.compile("\\b(?:val|var)\\s+" + n + "\\s*:\\s*([A-Za-z_][\\w.]*)"),
                    Pattern.compile("[(,]\\s*(?:val\\s+|var\\s+)?" + n + "\\s*:\\s*([A-Za-z_][\\w.]*)"),
                    Pattern.compile("\\b" + n + "\\s*=\\s*findViewById<([\\w.]+)>"),
                    Pattern.compile("\\bfor\\s*\\(\\s*" + n + "\\s*:\\s*([A-Za-z_][\\w.]*)"),
            };
            for (Pattern p : typed) {
                String type = lastMatchBefore(p);
                if (type != null) {
                    String fqn = resolveType(type, imports, index);
                    if (fqn != null) return new TypeRef(fqn, false);
                }
            }
            String expression = lastMatchBefore(Pattern.compile("\\b(?:val|var)\\s+" + n + "\\s*=\\s*([^\\n;]+)"));
            if (expression != null) {
                expression = expression.trim();
                if (expression.startsWith("\"")) return new TypeRef("java.lang.String", false);
                return infer(expression, depth + 1);
            }
            return null;
        }

        private String lastMatchBefore(Pattern p) {
            Matcher m = p.matcher(text);
            String found = null;
            String any = null;
            while (m.find()) {
                if (m.start() < offset) found = m.group(1);
                else if (any == null) any = m.group(1);
            }
            return found != null ? found : any;
        }

        private static String stripNullability(String segment) {
            String s = segment.trim();
            while (s.endsWith("!!") || s.endsWith("?")) s = s.endsWith("!!") ? s.substring(0, s.length() - 2) : s.substring(0, s.length() - 1);
            return s.trim();
        }
    }
}
