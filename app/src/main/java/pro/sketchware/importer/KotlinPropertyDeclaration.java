package pro.sketchware.importer;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A single Kotlin property stored as a type-6 Variable, not as a class-member source block.
 * Its declaration is emitted unchanged by the Kotlin generator. No attempt is made to translate lambda,
 * delegate or constructor initializers to Java, infer arbitrary expression types, or move them to onCreate. */
public final class KotlinPropertyDeclaration {
    private static final String STORAGE_PREFIX = "/*@sw.kotlin.property.v1 ";
    private static final String STORAGE_END = "*/";
    private static final Pattern HEADER = Pattern.compile(
            "^(?:(?:private|public|protected|internal|lateinit|const|final)\\s+)*(val|var)\\s+([A-Za-z_][\\w]*)\\b");
    private static final Pattern FOLLOWING_DECLARATION = Pattern.compile("(?:fun|val|var|class|object)\\s+[A-Za-z_]");
    public final String source;
    public final String name;
    public final String declaredType;
    public final String initializer;
    public final String modifiers;
    public final boolean immutable;

    private KotlinPropertyDeclaration(String source, String name, String type, String initializer,
                                      String modifiers, boolean immutable) {
        this.source = source; this.name = name; declaredType = type; this.initializer = initializer;
        this.modifiers = modifiers; this.immutable = immutable;
    }

    public static KotlinPropertyDeclaration parse(String declaration) {
        if (declaration == null) return null;
        String source = declaration.trim();
        if (source.startsWith(STORAGE_PREFIX)) {
            if (!source.endsWith(STORAGE_END)) return null;
            try {
                source = new String(java.util.Base64.getDecoder().decode(source.substring(STORAGE_PREFIX.length(),
                        source.length() - STORAGE_END.length())), java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException malformed) { return null; }
            if (source.startsWith(STORAGE_PREFIX)) return null;
        }
        String masked = new String(SourceActivityConverter.mask(source, true));
        int start = 0; while (start < masked.length() && Character.isWhitespace(masked.charAt(start))) start++;
        Matcher header = HEADER.matcher(masked.substring(start));
        if (!header.find()) return null;
        int end = start + header.end();
        String tail = masked.substring(end).trim();
        // Accessors / receiver / destructuring declarations need different model support. Do not swallow members.
        if (!(tail.isEmpty() || tail.startsWith(":") || tail.startsWith("=") || tail.startsWith("by "))) return null;
        char[] m = masked.toCharArray();
        for (int i = end; i < m.length; i++) {
            char c = m[i];
            if (c == '(' || c == '[' || c == '{') {
                int close = balancedEnd(m, i);
                if (close < 0) return null;
                i = close;
            } else if (c == ')' || c == ']' || c == '}') return null;
            else if (c == ';' && !masked.substring(i + 1).trim().isEmpty()) return null;
        }
        // Find the initialization operator outside a function-type parameter list / generic type arguments.
        int init = -1, colon = -1, nesting = 0;
        boolean delegated = false;
        for (int i = end; i < m.length; i++) {
            char c = m[i];
            if (c == '(' || c == '[' || c == '<') nesting++;
            else if (c == ')' || c == ']' || c == '>' && i > 0 && m[i - 1] != '-') nesting--;
            if (nesting == 0 && c == ':' && colon < 0) colon = i;
            if (nesting == 0 && c == '=') { init = i; break; }
            if (nesting == 0 && i + 2 < m.length && c == 'b' && m[i + 1] == 'y'
                    && Character.isWhitespace(m[i + 2]) && (i == end || Character.isWhitespace(m[i - 1]))) {
                init = i; delegated = true; break;
            }
            if (nesting < 0) return null;
        }
        String type = colon < 0 ? null : source.substring(colon + 1, init < 0 ? source.length() : init).trim();
        if (type != null && (type.isEmpty() || type.contains("{") || type.contains(";") || type.contains("\n"))) return null;
        String initializer = init < 0 ? null : source.substring(init + (delegated ? 2 : 1)).trim();
        if (initializer != null && initializer.endsWith(";")) initializer = initializer.substring(0, initializer.length() - 1).trim();
        if (initializer != null && initializer.isEmpty() || type == null && initializer == null) return null;
        if (initializer == null && !header.group(1).equals("var")) return null;
        // A line split error must not turn a following property/function into part of this Variable.
        String topLevelTail = masked.substring(end);
        if (containsFollowingDeclaration(topLevelTail)) return null;
        String modifiers = source.substring(start, start + header.start(1)).trim();
        return new KotlinPropertyDeclaration(source, header.group(2), type, initializer, modifiers, header.group(1).equals("val"));
    }

    private static int balancedEnd(char[] text, int start) {
        java.util.ArrayDeque<Character> stack = new java.util.ArrayDeque<>();
        for (int i = start; i < text.length; i++) {
            char c = text[i];
            if (c == '(' || c == '[' || c == '{') stack.push(c);
            else if (c == ')' || c == ']' || c == '}') {
                if (stack.isEmpty()) return -1;
                char open = stack.pop();
                if (c == ')' && open != '(' || c == ']' && open != '[' || c == '}' && open != '{') return -1;
                if (stack.isEmpty()) return i;
            }
        }
        return -1;
    }

    private static boolean containsFollowingDeclaration(String tail) {
        char[] mask = tail.toCharArray();
        Matcher following = FOLLOWING_DECLARATION.matcher(tail);
        for (int i = 0; i < mask.length; i++) {
            char c = mask[i];
            if (c == '(' || c == '[' || c == '{') {
                int close = balancedEnd(mask, i);
                if (close < 0) return true;
                i = close;
            } else if (i == 0 || !Character.isJavaIdentifierPart(mask[i - 1])) {
                if (following.region(i, tail.length()).lookingAt()) return true;
            }
        }
        return false;
    }

    /** eC's Variable sections are line-based (unlike JSON block sections). Encode the declaration in one
     * versioned comment line so callbacks, newlines, ':' and Arabic strings survive save/reopen/backups exactly. */
    public String storageValue() {
        return STORAGE_PREFIX + java.util.Base64.getEncoder().encodeToString(source.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + STORAGE_END;
    }

    /** Palette metadata only. The generated property retains Kotlin's exact explicit/inferred type.
     * Unknown inferred types use the generic object slot, never String/Double or an invented API signature. */
    public String paletteType() {
        if (declaredType == null || declaredType.contains("->")) return "Object";
        String type = declaredType.replace("?", "").trim();
        if (declaredType.trim().endsWith("?") && java.util.Set.of("Int", "Double", "Float", "Long", "Short", "Byte", "Boolean", "Char", "String").contains(type)) return "Object";
        return switch (type) {
            case "Int" -> "int"; case "Double" -> "double"; case "Float" -> "float";
            case "Long" -> "long"; case "Short" -> "short"; case "Byte" -> "byte";
            case "Boolean" -> "boolean"; case "Char" -> "char";
            default -> type;
        };
    }
}
