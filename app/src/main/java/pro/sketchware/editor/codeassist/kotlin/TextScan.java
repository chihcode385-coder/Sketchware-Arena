package pro.sketchware.editor.codeassist.kotlin;

import java.util.ArrayList;
import java.util.List;

/**
 * Small lexical helpers for the text-based engines.
 */
public final class TextScan {

    private TextScan() {
    }

    public static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    public static String identifierPrefix(String text, int offset) {
        int i = offset;
        while (i > 0 && isIdentifierPart(text.charAt(i - 1))) i--;
        return text.substring(i, offset);
    }

    /**
     * True if {@code offset} is inside a comment or string literal. With {@code kotlin}, code inside
     * a {@code ${...}} string template counts as code.
     */
    public static boolean inCommentOrString(String text, int offset, boolean kotlin) {
        int i = 0;
        int n = Math.min(offset, text.length());
        while (i < n) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                int end = text.indexOf('\n', i);
                if (end < 0 || end >= offset) return true;
                i = end + 1;
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0 || end + 2 > offset) return true;
                i = end + 2;
            } else if (c == '"' && text.startsWith("\"\"\"", i)) {
                int end = text.indexOf("\"\"\"", i + 3);
                if (end < 0 || end >= offset) return !(kotlin && inTemplate(text, i + 3, offset));
                i = end + 3;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < text.length() && text.charAt(j) != c && text.charAt(j) != '\n') {
                    if (text.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (kotlin && c == '"' && text.startsWith("${", j)) {
                        int close = text.indexOf('}', j);
                        j = (close < 0 ? text.length() : close) + 1;
                        continue;
                    }
                    j++;
                }
                if (j >= offset) return !(kotlin && inTemplate(text, i + 1, offset));
                i = j + 1;
            } else {
                i++;
            }
        }
        return false;
    }

    /** offset is inside an unclosed ${ ... } that starts after {@code from} */
    private static boolean inTemplate(String text, int from, int offset) {
        int open = text.lastIndexOf("${", Math.max(0, offset - 1));
        if (open < from) return false;
        int close = text.indexOf('}', open);
        return close < 0 || close >= offset;
    }

    /** Index of the '.' right before {@code start} (member access), or -1. */
    public static int dotBefore(String text, int start) {
        int i = start - 1;
        while (i >= 0 && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i--;
        if (i >= 0 && text.charAt(i) == '.') {
            if (i > 0 && text.charAt(i - 1) == '.') return -1; // range operator ..
            return i;
        }
        return -1;
    }

    /** The receiver expression ending right before the '.' at {@code dot} (e.g. {@code a.b(c)?.d}). */
    public static String receiverBefore(String text, int dot) {
        int i = dot - 1;
        if (i >= 0 && text.charAt(i) == '?') i--;
        while (i >= 0 && text.charAt(i) == '!') i--;
        int end = i + 1;
        while (i >= 0) {
            char c = text.charAt(i);
            if (c == ')' || c == ']' || c == '>') {
                char open = c == ')' ? '(' : c == ']' ? '[' : '<';
                int depth = 0;
                while (i >= 0) {
                    char d = text.charAt(i);
                    if (d == c) depth++;
                    else if (d == open && --depth == 0) break;
                    i--;
                }
                i--;
            } else if (c == '"') {
                int j = i - 1;
                while (j >= 0 && text.charAt(j) != '"') j--;
                i = j - 1;
            } else if (isIdentifierPart(c)) {
                i--;
            } else if (c == '.' || (c == '?' && i + 1 < text.length() && text.charAt(i + 1) == '.')
                    || (c == '!' && i > 0 && text.charAt(i - 1) == '!')) {
                i--;
            } else {
                break;
            }
        }
        return text.substring(Math.max(0, i + 1), Math.max(0, end));
    }

    /** Splits {@code a.b(c, d.e).f} into {@code [a, b(c, d.e), f]} (also handles ?. and !!.). */
    public static List<String> splitChain(String expression) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        StringBuilder current = new StringBuilder();
        boolean inString = false;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '"') inString = !inString;
            if (!inString) {
                if (c == '(' || c == '[' || c == '<') depth++;
                else if (c == ')' || c == ']' || c == '>') depth--;
                else if (c == '.' && depth == 0) {
                    String s = current.toString();
                    if (s.endsWith("?")) s = s.substring(0, s.length() - 1);
                    out.add(s);
                    current.setLength(0);
                    continue;
                }
            }
            current.append(c);
        }
        if (current.length() > 0) out.add(current.toString());
        return out;
    }

    /** Leading identifier of a chain segment ({@code foo<T>(x)} → {@code foo}). */
    public static String callName(String segment) {
        int i = 0;
        while (i < segment.length() && isIdentifierPart(segment.charAt(i))) i++;
        return segment.substring(0, i);
    }

    /** {@code foo<Bar>(x)} → {@code Bar} */
    public static String typeArgument(String segment) {
        String name = callName(segment);
        if (segment.length() > name.length() && segment.charAt(name.length()) == '<') {
            int close = segment.indexOf('>', name.length());
            if (close > 0) return segment.substring(name.length() + 1, close).trim();
        }
        return null;
    }

    /** Number of arguments of the first argument list in the segment, -1 if none. */
    public static int argumentCount(String segment) {
        int open = segment.indexOf('(');
        if (open < 0) return segment.contains("{") ? 1 : -1;
        int depth = 0;
        int count = 0;
        boolean any = false;
        for (int i = open + 1; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c == '(' || c == '[' || c == '{' || c == '<') depth++;
            else if (c == ')' || c == ']' || c == '}' || c == '>') {
                if (depth == 0) break;
                depth--;
            } else if (c == ',' && depth == 0) count++;
            else if (!Character.isWhitespace(c)) any = true;
        }
        int args = any ? count + 1 : 0;
        // trailing lambda: foo(x) { }
        int close = segment.lastIndexOf(')');
        if (close >= 0 && segment.indexOf('{', close) > 0) args++;
        return args;
    }
}
