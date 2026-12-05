package a.a.a;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort, heuristic Java to Kotlin source converter.
 * <p>
 * Used by {@link KotlinBlockGenerator} for code that only exists as Java: the code of custom blocks
 * (Block Manager / built-in extra blocks) and "add source directly" blocks in Kotlin projects.
 * <p>
 * Handles the constructs that are commonly found in block code: semicolons, {@code new},
 * anonymous classes ({@code object :}), lambdas, casts, local variable declarations, for loops,
 * {@code switch} / {@code case} ({@code when}), {@code catch}, ternary operators, {@code X.this},
 * {@code X.class}, {@code instanceof}, bitwise operators and Java-only String / collection methods.
 * Format placeholders ({@code %s}, {@code %1$s}) are kept, so block code templates can be converted
 * before they are formatted.
 */
public final class KotlinCodeConverter {

    // Private use characters: not whitespace (String.trim() keeps them) and not identifier parts
    private static final char LIT_START = '\uE000';
    private static final char LIT_END = '\uE001';
    private static final char OBJECT_MARK = '\uE002';

    private static final Map<String, String> CACHE = Collections.synchronizedMap(new HashMap<>());

    private static final Set<String> PRIMITIVES = new HashSet<>(Arrays.asList(
            "boolean", "byte", "char", "short", "int", "long", "float", "double"));
    private static final Set<String> NUMERIC_KOTLIN = new HashSet<>(Arrays.asList(
            "Int", "Long", "Float", "Double", "Short", "Byte"));
    private static final Set<String> CAST_ALLOWED_KEYWORDS = new HashSet<>(Arrays.asList(
            "return", "else", "case", "throw", "yield", "in", "is", "as"));
    private static final Set<String> NOT_METHOD_NAMES = new HashSet<>(Arrays.asList(
            "if", "for", "while", "switch", "catch", "synchronized", "return", "new", "else", "try", "do"));
    private static final Set<String> CLASS_CALLBACKS = new HashSet<>(Arrays.asList(
            "FullScreenContentCallback", "InterstitialAdLoadCallback", "RewardedAdLoadCallback",
            "RewardedInterstitialAdLoadCallback", "AppOpenAdLoadCallback", "AdLoadCallback", "SimpleCallback",
            "NetworkCallback", "AuthenticationCallback", "OnBackPressedCallback", "OnVerificationStateChangedCallbacks",
            "OnScrollListener", "SimpleOnPageChangeListener", "AnimatorListenerAdapter", "SimpleOnGestureListener",
            "ItemTouchHelper.Callback", "DiffUtil.ItemCallback", "ItemCallback", "OnItemTouchListener"));
    private static final Set<String> INTERFACE_NAMES = new HashSet<>(Arrays.asList(
            "Runnable", "Callable", "Comparator", "TextWatcher", "Continuation", "Interpolator", "TimeInterpolator",
            "FileFilter", "FilenameFilter", "ImageGetter", "Html.ImageGetter", "InputFilter", "Iterator", "Iterable",
            "ActionMode.Callback", "SurfaceHolder.Callback", "Handler.Callback", "CancelableCallback",
            "GoogleMap.CancelableCallback", "OnMapReadyCallback", "ValueCallback", "Thread.UncaughtExceptionHandler",
            "UncaughtExceptionHandler", "RequestListener", "Target"));

    private static final String TYPE = "(?:boolean|byte|char|short|int|long|float|double|[A-Z]\\w*(?:\\.[A-Z]\\w*)*|(?:[a-z_]\\w*\\.)+[A-Z]\\w*(?:\\.[A-Z]\\w*)*)(?:\\s*<[^;=]*>)?(?:\\s*\\[\\s*\\])*";

    private static final Pattern ANNOTATION = Pattern.compile(
            "@(?:Override|NonNull|Nullable|NotNull|Deprecated|Keep|UiThread|MainThread|WorkerThread|CallSuper)\\b"
                    + "|@(?:SuppressLint|SuppressWarnings|TargetApi|RequiresApi|IntRange|FloatRange)\\s*\\([^)]*\\)");
    private static final Pattern METHOD = Pattern.compile(
            "^((?:(?:public|protected|private|static|final|synchronized|abstract)\\s+)*)(?:<[^>]+>\\s+)?(" + TYPE + "|void)\\s+([A-Za-z_]\\w*)\\s*\\((.*)\\)\\s*(?:throws\\s+[\\w.,\\s]+?)?\\s*(\\{?)\\s*;?\\s*$");
    private static final Pattern FOR_EACH = Pattern.compile(
            "^for\\s*\\(\\s*(?:final\\s+)?(" + TYPE + "|var)\\s+([A-Za-z_]\\w*)\\s*:\\s*(.+)\\)\\s*(\\{?)\\s*$");
    private static final Pattern FOR_CLASSIC = Pattern.compile(
            "^for\\s*\\(\\s*(?:int|long|short|byte|var)?\\s*([A-Za-z_]\\w*)\\s*=\\s*([^;]+);\\s*([A-Za-z_]\\w*)\\s*(<=|<|>=|>)\\s*([^;]+);\\s*([^;]*?)\\s*\\)\\s*(\\{?)\\s*$");
    private static final Pattern FOR_EVER = Pattern.compile("^for\\s*\\(\\s*;\\s*;\\s*\\)");
    private static final Pattern SWITCH = Pattern.compile("^switch\\s*\\((.*)\\)\\s*\\{\\s*$");
    private static final Pattern CASE = Pattern.compile("^case\\s+(.+?)\\s*:\\s*(\\{?)\\s*$");
    private static final Pattern DEFAULT = Pattern.compile("^default\\s*:\\s*(\\{?)\\s*$");
    private static final Pattern DECLARATION = Pattern.compile(
            "^(final\\s+)?(" + TYPE + ")\\s+([A-Za-z_]\\w*)\\s*(?:=\\s*(.+?))?\\s*;?\\s*$");
    private static final Pattern CATCH = Pattern.compile(
            "catch\\s*\\(\\s*(?:final\\s+)?([\\w.]+(?:\\s*\\|\\s*[\\w.]+)*)\\s+([A-Za-z_]\\w*)\\s*\\)");
    private static final Pattern NEW_TYPE = Pattern.compile("(?<![\\w.])new\\s+([A-Za-z_][\\w.]*)");
    private static final Pattern NEW_KEYWORD = Pattern.compile("(?<![\\w.])new\\s+(?=[A-Za-z_])");
    private static final Pattern GENERIC_CALL = Pattern.compile("(?<=[\\w])<([\\w\\s,.<>?\\[\\]]*)>(?=\\s*[(:{])");
    private static final Pattern GENERIC_TYPE = Pattern.compile("(?<=[\\w])<([A-Z?][\\w\\s,.<>?\\[\\]]*)>");
    private static final Pattern DOT_THIS = Pattern.compile("((?<![\\w.])[A-Za-z_]\\w*|%\\d+\\$s|%s)\\.this\\b");
    private static final Pattern DOT_CLASS = Pattern.compile("((?<![\\w.])[A-Za-z_][\\w.]*|%\\d+\\$s|%s)\\.class\\b");
    private static final Pattern DOUBLE_LITERAL = Pattern.compile("(?<![\\w.$])(\\d+\\.\\d*|\\.\\d+|\\d+)[dD](?![\\w])");
    private static final Pattern LONG_LITERAL = Pattern.compile("(?<![\\w.$])(\\d+)l(?![\\w])");
    private static final Pattern LEADING_DOT_NUMBER = Pattern.compile("(?<![\\w)\\]])\\.(\\d)");
    private static final Pattern HEX_INT = Pattern.compile("(?<![\\w.])0[xX]([89a-fA-F][0-9a-fA-F]{7})(?![\\w.])");
    private static final Pattern PLACEHOLDER = Pattern.compile("%(?:\\d+\\$)?s");
    private static final Pattern KOTLIN_HINTS = Pattern.compile(
            "\\b(?:val|fun)\\s+\\w|\\bvar\\s+\\w+\\s*:|object\\s*:|this@|\\?\\.|!!|\\bwhen\\s*\\(|\\?:|::class|\\bit\\.");

    private final List<String> literals = new ArrayList<>();
    private final Deque<Frame> frames = new ArrayDeque<>();

    private enum Frame {
        NORMAL, OBJECT, WHEN, CASE_BRACE, CASE_IMPLICIT
    }

    private KotlinCodeConverter() {
    }

    /**
     * Converts Java code to Kotlin. Returns the input unchanged if conversion fails.
     */
    public static String convert(String javaCode) {
        if (javaCode == null) return "";
        if (javaCode.trim().isEmpty()) return javaCode;
        String cached = CACHE.get(javaCode);
        if (cached != null) return cached;
        String result;
        try {
            result = new KotlinCodeConverter().run(javaCode);
        } catch (Throwable e) {
            result = javaCode;
        }
        CACHE.put(javaCode, result);
        return result;
    }

    /**
     * @return Whether code (for example of an "add source directly" block) already looks like Kotlin
     */
    public static boolean looksLikeKotlin(String code) {
        if (code == null) return false;
        String stripped = code.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"", "\"\"")
                .replaceAll("//[^\\n]*", "")
                .replaceAll("(?s)/\\*.*?\\*/", "");
        if (stripped.trim().isEmpty()) return false;
        if (KOTLIN_HINTS.matcher(stripped).find()) return true;
        return !stripped.contains(";") && !stripped.contains("new ");
    }

    // ------------------------------------------------------------------ driver

    private String run(String java) {
        String code = protect(java);
        String[] lines = code.split("\r?\n", -1);

        String firstLine = "";
        for (String line : lines) {
            if (!line.trim().isEmpty()) {
                firstLine = line.trim();
                break;
            }
        }
        if (isLabel(firstLine)) frames.push(Frame.WHEN);

        StringBuilder out = new StringBuilder();
        boolean pendingOverride = false;
        boolean first = true;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            String indent = line.substring(0, leadingWhitespace(line));
            if (trimmed.isEmpty()) {
                first = append(out, line, first);
                continue;
            }
            Matcher annotations = ANNOTATION.matcher(trimmed);
            if (annotations.find()) {
                if (trimmed.contains("@Override")) pendingOverride = true;
                trimmed = ANNOTATION.matcher(trimmed).replaceAll("").trim();
                if (trimmed.isEmpty()) continue;
            }

            boolean label = isLabel(trimmed);
            if (frames.peek() == Frame.CASE_IMPLICIT && (label || trimmed.startsWith("}"))) {
                first = append(out, indent + "}", first);
                frames.pop();
            }
            if (trimmed.equals("break;") || trimmed.equals("break")) {
                if (frames.peek() == Frame.CASE_IMPLICIT) {
                    first = append(out, indent + "}", first);
                    frames.pop();
                    continue;
                }
                if (frames.peek() == Frame.CASE_BRACE) continue;
            }
            if (label && frames.peek() == Frame.WHEN) {
                Matcher caseMatcher = CASE.matcher(trimmed);
                String condition;
                boolean hasBrace;
                if (caseMatcher.matches()) {
                    condition = expression(caseMatcher.group(1));
                    hasBrace = !caseMatcher.group(2).isEmpty();
                } else {
                    Matcher defaultMatcher = DEFAULT.matcher(trimmed);
                    defaultMatcher.matches();
                    condition = "else";
                    hasBrace = !defaultMatcher.group(1).isEmpty();
                }
                int next = i + 1;
                while (next < lines.length && lines[next].trim().isEmpty()) next++;
                boolean nextIsLabel = next < lines.length && isLabel(lines[next].trim());
                if (!hasBrace && !condition.equals("else") && (nextIsLabel || next >= lines.length)) {
                    first = append(out, indent + condition + ",", first);
                    continue;
                }
                first = append(out, indent + condition + " -> {", first);
                frames.push(hasBrace ? Frame.CASE_BRACE : Frame.CASE_IMPLICIT);
                pendingOverride = false;
                continue;
            }

            boolean[] isSwitch = new boolean[1];
            String converted = statement(trimmed, pendingOverride, isSwitch);
            StringBuilder clean = new StringBuilder(converted.length());
            boolean switchBraceUsed = false;
            for (int c = 0; c < converted.length(); c++) {
                char ch = converted.charAt(c);
                if (ch == OBJECT_MARK) continue;
                if (ch == '{') {
                    if (c + 1 < converted.length() && converted.charAt(c + 1) == OBJECT_MARK) {
                        frames.push(Frame.OBJECT);
                    } else if (isSwitch[0] && !switchBraceUsed) {
                        frames.push(Frame.WHEN);
                        switchBraceUsed = true;
                    } else {
                        frames.push(Frame.NORMAL);
                    }
                } else if (ch == '}') {
                    if (!frames.isEmpty()) frames.pop();
                }
                clean.append(ch);
            }
            first = append(out, indent + clean, first);
            pendingOverride = false;
        }
        while (frames.peek() == Frame.CASE_IMPLICIT) {
            first = append(out, "}", first);
            frames.pop();
        }
        return restore(out.toString());
    }

    private static int leadingWhitespace(String line) {
        int i = 0;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
        return i;
    }

    private static boolean append(StringBuilder out, String line, boolean first) {
        if (!first) out.append("\r\n");
        out.append(line);
        return false;
    }

    private static boolean isLabel(String trimmed) {
        return CASE.matcher(trimmed).matches() || DEFAULT.matcher(trimmed).matches();
    }

    // ------------------------------------------------------------------ literals

    private String protect(String code) {
        StringBuilder sb = new StringBuilder(code.length());
        int i = 0;
        int length = code.length();
        while (i < length) {
            char c = code.charAt(i);
            int end = -1;
            if (c == '"') {
                if (code.startsWith("\"\"\"", i)) {
                    int close = code.indexOf("\"\"\"", i + 3);
                    end = close < 0 ? length : close + 3;
                } else {
                    int j = i + 1;
                    while (j < length && code.charAt(j) != '"' && code.charAt(j) != '\n') {
                        if (code.charAt(j) == '\\') j++;
                        j++;
                    }
                    end = Math.min(j + 1, length);
                }
            } else if (c == '\'') {
                int j = i + 1;
                while (j < length && code.charAt(j) != '\'' && code.charAt(j) != '\n') {
                    if (code.charAt(j) == '\\') j++;
                    j++;
                }
                end = Math.min(j + 1, length);
            } else if (c == '/' && i + 1 < length && code.charAt(i + 1) == '/') {
                int j = code.indexOf('\n', i);
                end = j < 0 ? length : (j > 0 && code.charAt(j - 1) == '\r' ? j - 1 : j);
            } else if (c == '/' && i + 1 < length && code.charAt(i + 1) == '*') {
                int j = code.indexOf("*/", i + 2);
                end = j < 0 ? length : j + 2;
            }
            if (end > i) {
                String literal = code.substring(i, end);
                if (literal.startsWith("/*") && literal.contains("\n")) {
                    // Keep multi-line comments line based, they're copied as they are
                    sb.append(literal);
                } else {
                    sb.append(LIT_START).append(literals.size()).append(LIT_END);
                    literals.add(literal);
                }
                i = end;
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private String restore(String code) {
        StringBuilder sb = new StringBuilder(code.length() + 64);
        int i = 0;
        while (i < code.length()) {
            char c = code.charAt(i);
            if (c == LIT_START) {
                int end = code.indexOf(LIT_END, i);
                if (end > i) {
                    int index = Integer.parseInt(code.substring(i + 1, end));
                    sb.append(kotlinLiteral(literals.get(index)));
                    i = end + 1;
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static String kotlinLiteral(String literal) {
        if (!literal.startsWith("\"")) return literal;
        StringBuilder sb = new StringBuilder(literal.length() + 8);
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            if (c == '\\' && i + 1 < literal.length()) {
                sb.append(c).append(literal.charAt(i + 1));
                i++;
                continue;
            }
            if (c == '$') {
                // Keep String.format() placeholders like %1$s
                int j = i - 1;
                while (j >= 0 && Character.isDigit(literal.charAt(j))) j--;
                boolean placeholder = j >= 0 && j < i - 1 && literal.charAt(j) == '%';
                sb.append(placeholder ? "$" : "\\$");
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ statements

    private String statement(String t, boolean pendingOverride, boolean[] isSwitch) {
        String line = t;

        Matcher catchMatcher = CATCH.matcher(line);
        if (catchMatcher.find()) {
            String type = catchMatcher.group(1).contains("|") ? "Exception" : catchMatcher.group(1);
            line = line.substring(0, catchMatcher.start()) + "catch (" + catchMatcher.group(2) + ": " + type + ")"
                    + line.substring(catchMatcher.end());
            int brace = line.indexOf('{', catchMatcher.start());
            if (brace >= 0) {
                return line.substring(0, brace + 1) + finish(expression(line.substring(brace + 1)));
            }
            return finish(line);
        }

        Matcher method = METHOD.matcher(line);
        Frame top = frames.peek();
        if (method.matches() && !NOT_METHOD_NAMES.contains(method.group(3))
                && (!method.group(1).trim().isEmpty() || pendingOverride || top == Frame.OBJECT)) {
            boolean isOverride = pendingOverride || top == Frame.OBJECT;
            String returnType = method.group(2).equals("void") ? "" : ": " + kotlinType(method.group(2));
            String visibility = !isOverride && method.group(1).contains("private") ? "private " : "";
            return visibility + (isOverride ? "override " : "") + "fun " + method.group(3) + "(" + parameters(method.group(4)) + ")"
                    + returnType + (method.group(5).isEmpty() ? "" : " {");
        }

        Matcher forEver = FOR_EVER.matcher(line);
        if (forEver.find()) {
            return "while (true)" + finish(expression(line.substring(forEver.end())));
        }
        Matcher forEach = FOR_EACH.matcher(line);
        if (forEach.matches()) {
            return "for (" + forEach.group(2) + " in " + expression(forEach.group(3)) + ")" + (forEach.group(4).isEmpty() ? "" : " {");
        }
        Matcher forClassic = FOR_CLASSIC.matcher(line);
        if (forClassic.matches() && forClassic.group(1).equals(forClassic.group(3))) {
            String loop = classicFor(forClassic);
            if (loop != null) return loop + (forClassic.group(7).isEmpty() ? "" : " {");
        }

        Matcher switchMatcher = SWITCH.matcher(line);
        if (switchMatcher.matches()) {
            isSwitch[0] = true;
            return "when (" + expression(switchMatcher.group(1)) + ") {";
        }

        Matcher declaration = DECLARATION.matcher(line);
        if (declaration.matches()) {
            String converted = declaration(declaration);
            if (converted != null) return converted;
        }

        return finish(expression(line));
    }

    private String classicFor(Matcher m) {
        String variable = m.group(1);
        String start = expression(m.group(2).trim());
        String operator = m.group(4);
        String end = expression(m.group(5).trim());
        String update = m.group(6).replace(" ", "");
        boolean increment = update.equals(variable + "++") || update.equals("++" + variable) || update.equals(variable + "+=1");
        boolean decrement = update.equals(variable + "--") || update.equals("--" + variable) || update.equals(variable + "-=1");
        String step = null;
        if (!increment && !decrement && update.startsWith(variable + "+=")) {
            step = expression(update.substring(variable.length() + 2));
            increment = true;
        } else if (!increment && !decrement && update.startsWith(variable + "-=")) {
            step = expression(update.substring(variable.length() + 2));
            decrement = true;
        }
        String range;
        if (increment && operator.equals("<")) {
            range = start + " until " + end;
        } else if (increment && operator.equals("<=")) {
            range = start + ".." + end;
        } else if (decrement && operator.equals(">=")) {
            range = start + " downTo " + end;
        } else if (decrement && operator.equals(">")) {
            range = start + " downTo (" + end + ") + 1";
        } else {
            return null;
        }
        if (step != null) range = "(" + range + ") step (" + step + ")";
        return "for (" + variable + " in " + range + ")";
    }

    private String declaration(Matcher m) {
        boolean isFinal = m.group(1) != null;
        String javaType = m.group(2).trim();
        String name = m.group(3);
        String initializer = m.group(4);
        if (name.equals("instanceof")) return null;
        String type = kotlinType(javaType);
        String keyword = isFinal ? "val " : "var ";
        if (initializer == null) {
            String defaultValue = primitiveDefault(type);
            if (defaultValue != null) return "var " + name + ": " + type + " = " + defaultValue;
            return "lateinit var " + name + ": " + type;
        }
        String value = initializer.trim();
        if (value.startsWith("{") && value.endsWith("}") && javaType.endsWith("]")) {
            String elements = expression(value.substring(1, value.length() - 1));
            return keyword + name + ": " + type + " = " + arrayOfFunction(type) + "(" + elements + ")";
        }
        value = expression(value);
        if (value.equals("null")) return keyword + name + ": " + type + "? = null";
        if (NUMERIC_KOTLIN.contains(type)) {
            value = numberAs(value, type);
        }
        return keyword + name + ": " + type + " = " + value;
    }

    private static String arrayOfFunction(String kotlinArrayType) {
        return switch (kotlinArrayType) {
            case "IntArray" -> "intArrayOf";
            case "LongArray" -> "longArrayOf";
            case "DoubleArray" -> "doubleArrayOf";
            case "FloatArray" -> "floatArrayOf";
            case "BooleanArray" -> "booleanArrayOf";
            case "ByteArray" -> "byteArrayOf";
            case "CharArray" -> "charArrayOf";
            case "ShortArray" -> "shortArrayOf";
            default -> "arrayOf";
        };
    }

    private static String primitiveDefault(String kotlinType) {
        return switch (kotlinType) {
            case "Boolean" -> "false";
            case "Int", "Short", "Byte" -> "0";
            case "Long" -> "0L";
            case "Float" -> "0f";
            case "Double" -> "0.0";
            case "Char" -> "' '";
            default -> null;
        };
    }

    /**
     * Converts an expression to the given Kotlin number type.
     */
    static String numberAs(String value, String kotlinType) {
        String v = value.trim();
        if (v.endsWith(".to" + kotlinType + "()")) return v;
        boolean intLiteral = v.matches("-?\\d+");
        boolean decimalLiteral = v.matches("-?\\d+\\.\\d+");
        switch (kotlinType) {
            case "Int":
                if (intLiteral) return v;
                break;
            case "Long":
                if (intLiteral) return v + "L";
                if (v.matches("-?\\d+L")) return v;
                break;
            case "Double":
                if (intLiteral) return v + ".0";
                if (decimalLiteral) return v;
                break;
            case "Float":
                if (intLiteral || decimalLiteral) return v + "f";
                if (v.matches("-?\\d+(\\.\\d+)?[fF]")) return v;
                break;
            default:
                break;
        }
        return "(" + v + ").to" + kotlinType + "()";
    }

    private String parameters(String javaParameters) {
        if (javaParameters.trim().isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String parameter : splitTopLevel(javaParameters, ',')) {
            String p = ANNOTATION.matcher(parameter).replaceAll("").trim();
            if (p.startsWith("final ")) p = p.substring(6).trim();
            int space = lastTopLevelSpace(p);
            if (space < 0) continue;
            String type = p.substring(0, space).trim();
            String name = p.substring(space + 1).trim();
            boolean vararg = type.endsWith("...");
            if (vararg) type = type.substring(0, type.length() - 3).trim();
            if (sb.length() > 0) sb.append(", ");
            if (vararg) sb.append("vararg ");
            sb.append(name).append(": ").append(kotlinType(type));
        }
        return sb.toString();
    }

    private static int lastTopLevelSpace(String value) {
        int depth = 0;
        int result = -1;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ' ' && depth == 0) result = i;
        }
        return result;
    }

    /**
     * Java type to Kotlin type, with mutable collection interfaces.
     */
    static String kotlinType(String javaType) {
        String type = javaType.trim().replaceAll("\\s+(?=[<\\[])", "").replaceAll("(?<=[<,])\\s+", "");
        int genericStart = type.indexOf('<');
        if (genericStart > 0 && type.endsWith(">")) {
            String base = type.substring(0, genericStart);
            String mutable = switch (base) {
                case "List", "java.util.List" -> "MutableList";
                case "Map", "java.util.Map" -> "MutableMap";
                case "Set", "java.util.Set" -> "MutableSet";
                case "Collection" -> "MutableCollection";
                default -> null;
            };
            if (mutable != null) {
                String converted = KotlinComponentGenerator.toKotlinType("X" + type.substring(genericStart));
                return mutable + converted.substring(1);
            }
        }
        return KotlinComponentGenerator.toKotlinType(type);
    }

    private static String finish(String line) {
        String result = line.replaceAll("\\s+$", "");
        while (result.endsWith(";")) {
            result = result.substring(0, result.length() - 1).replaceAll("\\s+$", "");
        }
        return result;
    }

    // ------------------------------------------------------------------ expressions

    private String expression(String input) {
        String s = input;
        s = anonymousClassesAndArrays(s);
        s = lambdas(s);
        s = NEW_KEYWORD.matcher(s).replaceAll("");
        s = genericArguments(s);
        s = casts(s);
        s = DOT_THIS.matcher(s).replaceAll("this@$1");
        s = DOT_CLASS.matcher(s).replaceAll("$1::class.java");
        s = s.replaceAll("\\binstanceof\\b", "is");
        s = methods(s);
        s = numbers(s);
        s = bitwise(s);
        s = ternaries(s);
        return s;
    }

    private static int skipSpaces(String s, int i) {
        while (i < s.length() && s.charAt(i) == ' ') i++;
        return i;
    }

    /**
     * @return The index of the bracket that closes the one at {@code open}, or -1
     */
    private static int matching(String s, int open) {
        char o = s.charAt(open);
        char c = switch (o) {
            case '(' -> ')';
            case '[' -> ']';
            case '{' -> '}';
            case '<' -> '>';
            default -> 0;
        };
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == o) depth++;
            else if (ch == c) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private String anonymousClassesAndArrays(String input) {
        String s = input;
        int from = 0;
        for (int guard = 0; guard < 100; guard++) {
            Matcher m = NEW_TYPE.matcher(s);
            if (!m.find(from)) break;
            String typeName = m.group(1);
            int i = m.end(1);
            String generics = "";
            int p = skipSpaces(s, i);
            if (p < s.length() && s.charAt(p) == '<') {
                int close = matching(s, p);
                if (close < 0) {
                    from = m.end();
                    continue;
                }
                generics = s.substring(p, close + 1);
                p = skipSpaces(s, close + 1);
            }
            if (p >= s.length()) {
                from = m.end();
                continue;
            }
            char c = s.charAt(p);
            if (c == '(') {
                int close = matching(s, p);
                if (close < 0) {
                    from = m.end();
                    continue;
                }
                int after = skipSpaces(s, close + 1);
                if (after < s.length() && s.charAt(after) == '{') {
                    String arguments = s.substring(p + 1, close);
                    String kotlinGenerics = generics.isEmpty() || generics.equals("<>") ? "" : genericsToKotlin(generics);
                    boolean isInterface = arguments.trim().isEmpty() && isInterface(typeName);
                    String header = "object : " + typeName + kotlinGenerics + (isInterface ? "" : "(" + arguments + ")") + " {" + OBJECT_MARK;
                    s = s.substring(0, m.start()) + header + s.substring(after + 1);
                    from = m.start() + header.length();
                    continue;
                }
                from = m.end();
                continue;
            }
            if (c == '[') {
                int close = matching(s, p);
                if (close < 0) {
                    from = m.end();
                    continue;
                }
                String size = s.substring(p + 1, close).trim();
                String elementType = KotlinComponentGenerator.toKotlinType(typeName + generics);
                if (size.isEmpty()) {
                    int brace = skipSpaces(s, close + 1);
                    // Skip extra dimensions
                    while (brace + 1 < s.length() && s.charAt(brace) == '[' && s.charAt(brace + 1) == ']') {
                        brace = skipSpaces(s, brace + 2);
                    }
                    if (brace < s.length() && s.charAt(brace) == '{') {
                        int braceClose = matching(s, brace);
                        if (braceClose > 0) {
                            String elements = s.substring(brace + 1, braceClose);
                            String function = PRIMITIVES.contains(typeName)
                                    ? arrayOfFunction(KotlinComponentGenerator.toKotlinType(typeName + "[]")) : "arrayOf<" + elementType + ">";
                            String replacement = function + "(" + elements + ")";
                            s = s.substring(0, m.start()) + replacement + s.substring(braceClose + 1);
                            from = m.start() + function.length();
                            continue;
                        }
                    }
                } else {
                    String replacement = PRIMITIVES.contains(typeName)
                            ? KotlinComponentGenerator.toKotlinType(typeName + "[]") + "(" + size + ")"
                            : "arrayOfNulls<" + elementType + ">(" + size + ")";
                    s = s.substring(0, m.start()) + replacement + s.substring(close + 1);
                    from = m.start() + replacement.length() - size.length() - 1;
                    continue;
                }
            }
            from = m.end();
        }
        return s;
    }

    private static boolean isInterface(String typeName) {
        String simple = typeName.contains(".") ? typeName.substring(typeName.lastIndexOf('.') + 1) : typeName;
        if (CLASS_CALLBACKS.contains(typeName) || CLASS_CALLBACKS.contains(simple)) return false;
        if (typeName.startsWith("RecyclerView.") && simple.equals("OnScrollListener")) return false;
        if (INTERFACE_NAMES.contains(typeName) || INTERFACE_NAMES.contains(simple)) return true;
        if (simple.startsWith("Simple") || simple.endsWith("Adapter")) return false;
        return simple.endsWith("Listener") || simple.endsWith("Callback") || simple.endsWith("Watcher")
                || simple.endsWith("Runnable") || simple.endsWith("Comparator");
    }

    private static String genericsToKotlin(String generics) {
        if (generics.equals("<>")) return "";
        return kotlinType("X" + generics).substring(1);
    }

    private String lambdas(String input) {
        String s = input;
        int searchFrom = 0;
        for (int guard = 0; guard < 50; guard++) {
            int arrow = indexOfOutsideLiterals(s, "->", searchFrom);
            if (arrow < 0) break;
            int j = arrow - 1;
            while (j >= 0 && s.charAt(j) == ' ') j--;
            if (j < 0) break;
            int start;
            String parameters;
            if (s.charAt(j) == ')') {
                int open = matchingBackwards(s, j);
                if (open < 0) break;
                start = open;
                parameters = s.substring(open + 1, j);
            } else if (Character.isJavaIdentifierPart(s.charAt(j))) {
                int k = j;
                while (k >= 0 && Character.isJavaIdentifierPart(s.charAt(k))) k--;
                start = k + 1;
                parameters = s.substring(start, j + 1);
            } else {
                break;
            }
            StringBuilder kotlinParameters = new StringBuilder();
            if (!parameters.trim().isEmpty()) {
                for (String parameter : splitTopLevel(parameters, ',')) {
                    String p = parameter.trim();
                    if (p.startsWith("final ")) p = p.substring(6).trim();
                    int space = lastTopLevelSpace(p);
                    if (kotlinParameters.length() > 0) kotlinParameters.append(", ");
                    if (space > 0) {
                        kotlinParameters.append(p.substring(space + 1).trim()).append(": ").append(kotlinType(p.substring(0, space)));
                    } else {
                        kotlinParameters.append(p);
                    }
                }
            }
            String head = kotlinParameters.length() == 0 ? "{" : "{ " + kotlinParameters + " ->";
            int bodyStart = skipSpaces(s, arrow + 2);
            searchFrom = start + head.length();
            if (bodyStart < s.length() && s.charAt(bodyStart) == '{') {
                s = s.substring(0, start) + head + s.substring(bodyStart + 1);
            } else {
                int depth = 0;
                int end = bodyStart;
                while (end < s.length()) {
                    char c = s.charAt(end);
                    if (c == '(' || c == '[' || c == '{') depth++;
                    else if (c == ')' || c == ']' || c == '}') {
                        if (depth == 0) break;
                        depth--;
                    } else if ((c == ',' || c == ';') && depth == 0) break;
                    end++;
                }
                String body = s.substring(bodyStart, end).trim();
                s = s.substring(0, start) + head + " " + body + " }" + s.substring(end);
                searchFrom = start + head.length() + body.length() + 3;
            }
        }
        return s;
    }

    private static int matchingBackwards(String s, int close) {
        char c = s.charAt(close);
        char o = c == ')' ? '(' : c == ']' ? '[' : c == '}' ? '{' : '<';
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char ch = s.charAt(i);
            if (ch == c) depth++;
            else if (ch == o) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int indexOfOutsideLiterals(String s, String needle, int from) {
        // Literals are protected, so a plain search is enough
        return s.indexOf(needle, from);
    }

    private static String genericArguments(String input) {
        Matcher m = GENERIC_CALL.matcher(input);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(input, last, m.start());
            String arguments = m.group(1).trim();
            if (!arguments.isEmpty()) {
                sb.append(kotlinType("X<" + arguments + ">").substring(1));
            }
            last = m.end();
        }
        sb.append(input.substring(last));
        String s = sb.toString();
        m = GENERIC_TYPE.matcher(s);
        sb = new StringBuilder();
        last = 0;
        while (m.find()) {
            sb.append(s, last, m.start());
            String arguments = m.group(1).trim();
            if (arguments.contains("&") || arguments.contains("|")) {
                sb.append(m.group());
            } else {
                sb.append(kotlinType("X<" + arguments + ">").substring(1));
            }
            last = m.end();
        }
        sb.append(s.substring(last));
        return sb.toString();
    }

    private static final Pattern REFERENCE_TYPE = Pattern.compile(
            "(?:[a-z_]\\w*\\.)*[A-Z]\\w*(?:\\.[A-Z]\\w*)*(?:<[\\w\\s,.<>?]*>)?(?:\\[\\])*");

    private static String casts(String input) {
        String s = input;
        int from = 0;
        for (int guard = 0; guard < 100; guard++) {
            int open = s.indexOf('(', from);
            if (open < 0) break;
            int close = matching(s, open);
            if (close < 0) break;
            String inner = s.substring(open + 1, close).trim();
            boolean primitive = PRIMITIVES.contains(inner);
            boolean reference = !primitive && REFERENCE_TYPE.matcher(inner).matches();
            if (!primitive && !reference) {
                from = open + 1;
                continue;
            }
            // Must not be a call (foo(Bar)) or a condition (if (Flag))
            int before = open - 1;
            while (before >= 0 && s.charAt(before) == ' ') before--;
            if (before >= 0) {
                char b = s.charAt(before);
                if (Character.isJavaIdentifierPart(b)) {
                    int wordStart = before;
                    while (wordStart >= 0 && Character.isJavaIdentifierPart(s.charAt(wordStart))) wordStart--;
                    String word = s.substring(wordStart + 1, before + 1);
                    if (!CAST_ALLOWED_KEYWORDS.contains(word)) {
                        from = open + 1;
                        continue;
                    }
                } else if (b == ')' || b == ']' || b == LIT_END || b == '.') {
                    from = open + 1;
                    continue;
                }
            }
            int operandStart = skipSpaces(s, close + 1);
            if (operandStart >= s.length()) break;
            char first = s.charAt(operandStart);
            boolean validStart = Character.isJavaIdentifierStart(first) || Character.isDigit(first) || first == '('
                    || first == LIT_START || first == '%' || (primitive && (first == '-' || first == '.'));
            if (!validStart) {
                from = open + 1;
                continue;
            }
            int operandEnd = operandEnd(s, operandStart);
            if (operandEnd <= operandStart) {
                from = open + 1;
                continue;
            }
            String operand = s.substring(operandStart, operandEnd).trim();
            String replacement;
            if (primitive) {
                String kotlinType = KotlinComponentGenerator.toKotlinType(inner);
                if (kotlinType.equals("Char")) {
                    replacement = "(" + operand + ").toInt().toChar()";
                } else {
                    replacement = "(" + operand + ").to" + kotlinType + "()";
                }
            } else {
                replacement = "(" + operand + " as " + kotlinType(inner) + ")";
            }
            s = s.substring(0, open) + replacement + s.substring(operandEnd);
            from = 0;
        }
        return s;
    }

    private static int operandEnd(String s, int start) {
        int p = start;
        int length = s.length();
        if (p < length && (s.charAt(p) == '-' || s.charAt(p) == '!')) p = skipSpaces(s, p + 1);
        if (p >= length) return p;
        char c = s.charAt(p);
        if (c == '(') {
            int close = matching(s, p);
            if (close < 0) return -1;
            p = close + 1;
        } else if (c == LIT_START) {
            int end = s.indexOf(LIT_END, p);
            if (end < 0) return -1;
            p = end + 1;
        } else if (c == '%') {
            Matcher placeholder = PLACEHOLDER.matcher(s);
            if (placeholder.find(p) && placeholder.start() == p) {
                p = placeholder.end();
            } else {
                return -1;
            }
        } else if (Character.isDigit(c) || c == '.') {
            while (p < length && (Character.isLetterOrDigit(s.charAt(p)) || s.charAt(p) == '.' || s.charAt(p) == '_')) p++;
            return p;
        } else if (Character.isJavaIdentifierStart(c)) {
            while (p < length && Character.isJavaIdentifierPart(s.charAt(p))) p++;
        } else {
            return -1;
        }
        while (p < length) {
            char ch = s.charAt(p);
            if (ch == '.' && p + 1 < length && (Character.isJavaIdentifierStart(s.charAt(p + 1)) || s.charAt(p + 1) == '%')) {
                p++;
                if (s.charAt(p) == '%') {
                    Matcher placeholder = PLACEHOLDER.matcher(s);
                    if (placeholder.find(p) && placeholder.start() == p) {
                        p = placeholder.end();
                        continue;
                    }
                    return p - 1;
                }
                while (p < length && Character.isJavaIdentifierPart(s.charAt(p))) p++;
            } else if (ch == '(' || ch == '[') {
                int close = matching(s, p);
                if (close < 0) return p;
                p = close + 1;
            } else if (ch == ':' && p + 1 < length && s.charAt(p + 1) == ':') {
                p += 2;
                while (p < length && Character.isJavaIdentifierPart(s.charAt(p))) p++;
            } else {
                break;
            }
        }
        return p;
    }

    private static String methods(String input) {
        String s = input;
        s = s.replaceAll("\\.length\\(\\)", ".length");
        s = s.replaceAll("\\.size\\(\\)", ".size");
        s = s.replaceAll("\\.getClass\\(\\)", ".javaClass");
        s = s.replaceAll("\\.keySet\\(\\)", ".keys");
        s = s.replaceAll("\\.entrySet\\(\\)", ".entries");
        s = s.replaceAll("\\.getBytes\\(\\)", ".toByteArray()");
        s = s.replaceAll("\\.charAt\\(", ".get(");
        s = s.replaceAll("\\.concat\\(", ".plus(");
        s = s.replaceAll("(?<![\\w.])String\\.(valueOf|join|copyValueOf)\\(", "java.lang.String.$1(");
        s = s.replaceAll("(?<![\\w.])(Double|Float|Long|Short|Byte|Boolean)\\.(parse\\w*|valueOf|toString|compare|isNaN|isInfinite|toHexString|toBinaryString|sum|max|min)\\(",
                "java.lang.$1.$2(");
        s = rewriteCall(s, ".replaceAll(", args -> args.size() == 2 ? ".replace(Regex(" + args.get(0).trim() + "), " + args.get(1).trim() + ")" : null);
        s = rewriteCall(s, ".replaceFirst(", args -> args.size() == 2 ? ".replaceFirst(Regex(" + args.get(0).trim() + "), " + args.get(1).trim() + ")" : null);
        s = rewriteCall(s, ".split(", args -> args.size() == 1 ? ".split(Regex(" + args.get(0).trim() + ")).toTypedArray()" : null);
        s = rewriteCall(s, ".equalsIgnoreCase(", args -> args.size() == 1 ? ".equals(" + args.get(0).trim() + ", true)" : null);
        return s;
    }

    private interface CallRewriter {
        String rewrite(List<String> arguments);
    }

    private static String rewriteCall(String input, String call, CallRewriter rewriter) {
        String s = input;
        int from = 0;
        for (int guard = 0; guard < 50; guard++) {
            int index = s.indexOf(call, from);
            if (index < 0) break;
            int open = index + call.length() - 1;
            int close = matching(s, open);
            if (close < 0) break;
            List<String> arguments = splitTopLevel(s.substring(open + 1, close), ',');
            String replacement = rewriter.rewrite(arguments);
            if (replacement == null) {
                from = close;
                continue;
            }
            s = s.substring(0, index) + replacement + s.substring(close + 1);
            from = index + replacement.length();
        }
        return s;
    }

    private static String numbers(String input) {
        String s = input;
        Matcher m = DOUBLE_LITERAL.matcher(s);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(s, last, m.start());
            String number = m.group(1);
            if (number.startsWith(".")) number = "0" + number;
            if (number.endsWith(".")) number = number + "0";
            if (!number.contains(".")) number = number + ".0";
            sb.append(number);
            last = m.end();
        }
        sb.append(s.substring(last));
        s = sb.toString();
        s = LONG_LITERAL.matcher(s).replaceAll("$1L");
        s = LEADING_DOT_NUMBER.matcher(s).replaceAll("0.$1");
        s = HEX_INT.matcher(s).replaceAll("(0x$1).toInt()");
        return s;
    }

    private static String bitwise(String input) {
        String s = input;
        s = s.replaceAll("\\s*(?<![|])\\|(?![|=])\\s*", " or ");
        s = s.replaceAll("\\s*(?<![&])&(?![&=])\\s*", " and ");
        s = s.replaceAll("\\s*\\^(?!=)\\s*", " xor ");
        s = s.replaceAll("\\s*(?<![<])<<(?![<=])\\s*", " shl ");
        s = s.replaceAll("\\s+>>>\\s+", " ushr ");
        s = s.replaceAll("\\s+>>\\s+", " shr ");
        return s;
    }

    // ------------------------------------------------------------------ ternary operator

    private static String ternaries(String input) {
        if (input.indexOf('?') < 0) return input;
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                int close = matching(input, i);
                if (close > i) {
                    sb.append(c).append(ternaries(input.substring(i + 1, close))).append(input.charAt(close));
                    i = close + 1;
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return topLevelTernaries(sb.toString());
    }

    private static String topLevelTernaries(String s) {
        for (int guard = 0; guard < 20; guard++) {
            int question = findTernaryQuestion(s, 0);
            if (question < 0) return s;
            int colon = findTernaryColon(s, question + 1);
            if (colon < 0) return s;
            int start = segmentStart(s, question);
            int end = segmentEnd(s, colon + 1);
            String condition = s.substring(start, question).trim();
            String whenTrue = s.substring(question + 1, colon).trim();
            String whenFalse = topLevelTernaries(s.substring(colon + 1, end).trim());
            String prefix = s.substring(0, start);
            String separator = prefix.isEmpty() || prefix.endsWith(" ") || prefix.endsWith("(") ? "" : " ";
            String replacement = "if (" + condition + ") " + whenTrue + " else " + whenFalse;
            String suffix = s.substring(end);
            s = prefix + separator + replacement + (suffix.isEmpty() || suffix.startsWith(" ") || suffix.startsWith(",")
                    || suffix.startsWith(")") || suffix.startsWith(";") ? "" : " ") + suffix;
        }
        return s;
    }

    private static boolean isGroupOpen(char c) {
        return c == '(' || c == '[' || c == '{';
    }

    private static boolean isGroupClose(char c) {
        return c == ')' || c == ']' || c == '}';
    }

    private static int findTernaryQuestion(String s, int from) {
        int depth = 0;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isGroupOpen(c)) depth++;
            else if (isGroupClose(c)) depth--;
            else if (c == '?' && depth == 0) {
                char next = i + 1 < s.length() ? s.charAt(i + 1) : ' ';
                if (next == '.' || next == ':' || next == '>' || next == ',') continue;
                int n = skipSpaces(s, i + 1);
                if (s.startsWith("extends ", n) || s.startsWith("super ", n)) continue;
                int p = i - 1;
                while (p >= 0 && s.charAt(p) == ' ') p--;
                if (p >= 0 && s.charAt(p) == '<') continue;
                return i;
            }
        }
        return -1;
    }

    private static int findTernaryColon(String s, int from) {
        int depth = 0;
        int nested = 0;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isGroupOpen(c)) depth++;
            else if (isGroupClose(c)) {
                depth--;
                if (depth < 0) return -1;
            } else if (depth == 0 && c == '?') {
                char next = i + 1 < s.length() ? s.charAt(i + 1) : ' ';
                if (next != '.' && next != ':') nested++;
            } else if (depth == 0 && c == ':') {
                if (i + 1 < s.length() && s.charAt(i + 1) == ':') {
                    i++;
                    continue;
                }
                if (nested == 0) return i;
                nested--;
            }
        }
        return -1;
    }

    private static int segmentStart(String s, int question) {
        int depth = 0;
        for (int i = question - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (isGroupClose(c)) depth++;
            else if (isGroupOpen(c)) {
                if (depth == 0) return i + 1;
                depth--;
            } else if (depth == 0) {
                if (c == ',' || c == ';') return i + 1;
                if (c == '=') {
                    char previous = i > 0 ? s.charAt(i - 1) : ' ';
                    char next = i + 1 < s.length() ? s.charAt(i + 1) : ' ';
                    if (next != '=' && previous != '=' && previous != '!' && previous != '<' && previous != '>') return i + 1;
                }
                if (c == '>' && i > 0 && s.charAt(i - 1) == '-') return i + 1;
                if (s.startsWith("return ", i) && (i == 0 || !Character.isJavaIdentifierPart(s.charAt(i - 1)))) {
                    return i + 7;
                }
            }
        }
        return 0;
    }

    private static int segmentEnd(String s, int from) {
        int depth = 0;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isGroupOpen(c)) depth++;
            else if (isGroupClose(c)) {
                if (depth == 0) return i;
                depth--;
            } else if (depth == 0 && (c == ',' || c == ';')) {
                return i;
            }
        }
        return s.length();
    }

    // ------------------------------------------------------------------ helpers

    static List<String> splitTopLevel(String value, char separator) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int angle = 0;
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == '<' && i > 0 && Character.isJavaIdentifierPart(value.charAt(i - 1))) angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (c == separator && depth == 0 && angle == 0) {
                parts.add(value.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(value.substring(start));
        return parts;
    }
}
