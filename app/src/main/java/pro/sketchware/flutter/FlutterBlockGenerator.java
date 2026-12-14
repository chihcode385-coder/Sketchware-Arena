package pro.sketchware.flutter;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ViewBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the blocks of a Sketchware event (Logic editor) to Dart statements for the State class of a
 * generated Flutter screen.
 * <p>
 * Variables, control flow, logic, math, strings, lists and maps are converted completely. Widget blocks
 * work on the state of the screen (the generator makes the text, visibility, enabled state, ... of the
 * widgets that blocks change dynamic). Blocks without a Flutter equivalent yet become a {@code // TODO}
 * comment (statements) or a typed placeholder value (expressions), so the generated code still compiles.
 */
final class FlutterBlockGenerator {

    private static final Pattern PARAM = Pattern.compile("%\\w+(?:\\.\\w+)*|%\\w");
    private static final Pattern INT_LITERAL = Pattern.compile("-?\\d+");
    private static final Pattern NUMBER_LITERAL = Pattern.compile("-?\\d+(\\.\\d+)?|-?\\.\\d+");
    private static final Pattern SIMPLE = Pattern.compile("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*(\\(\\))?");

    /** Operators whose operands are wrapped in parentheses when they're operators themselves. */
    private static final List<String> OPERATORS = List.of("+", "-", "*", "/", "%", ">", "=", "<", "&&", "||", "not");

    private final FlutterGenerator gen;
    private final Map<String, BlockBean> blockMap = new HashMap<>();
    private final List<BlockBean> blocks;
    /** number of blocks that couldn't be converted */
    int unsupported;

    FlutterBlockGenerator(FlutterGenerator gen, List<BlockBean> blocks) {
        this.gen = gen;
        this.blocks = blocks == null ? new ArrayList<>() : blocks;
        for (BlockBean bean : this.blocks) {
            if (bean != null && bean.id != null) blockMap.put(bean.id, bean);
        }
    }

    /** @return the statements of the event (empty if it has no blocks) */
    String generate() {
        if (blocks.isEmpty() || blocks.get(0) == null) return "";
        return chain(blocks.get(0));
    }

    // ------------------------------------------------------------------ tree

    /** A block and the blocks after it. */
    private String chain(BlockBean first) {
        StringBuilder sb = new StringBuilder();
        BlockBean bean = first;
        int guard = 0;
        while (bean != null && guard++ < 10000) {
            String code = statement(bean);
            if (!code.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(code);
            }
            bean = bean.nextBlock >= 0 ? blockMap.get(String.valueOf(bean.nextBlock)) : null;
        }
        return sb.toString();
    }

    private String subStack(int id) {
        if (id < 0) return "";
        BlockBean bean = blockMap.get(String.valueOf(id));
        return bean == null ? "" : chain(bean);
    }

    private static String body(String code) {
        return code.isEmpty() ? "" : FlutterGenerator.indent(code, "  ") + "\n";
    }

    private String statement(BlockBean bean) {
        String code = code(bean, params(bean));
        if (code == null) {
            unsupported++;
            String plugin = pluginOf(bean.opCode);
            if (plugin != null) {
                return "// TODO: block \"" + describe(bean) + "\" (" + bean.opCode + ") needs " + plugin;
            }
            return "// TODO: block \"" + describe(bean) + "\" (" + bean.opCode + ") isn't converted to Dart yet";
        }
        if (isExpression(bean) && !code.isEmpty()) {
            /* a reporter block used as a statement (Sketchware allows it for some blocks) */
            return code + ";";
        }
        return code;
    }

    /** The Flutter plugin (with its own setup) a block of Firebase / AdMob / Bluetooth / Maps needs, or null. */
    private static String pluginOf(String opCode) {
        String op = opCode == null ? "" : opCode.toLowerCase(Locale.ROOT);
        if (op.startsWith("firebase")) return "a Firebase component of this screen";
        if (op.startsWith("adview") || op.startsWith("banneradview")) return "an AdView of this screen";
        if (op.startsWith("interstitialad") || op.startsWith("rewarded")) return "an AdMob component of this screen";
        if (op.startsWith("bluetooth")) return "a BluetoothConnect component of this screen";
        if (op.startsWith("mapview")) return "a MapView of this screen";
        return null;
    }

    private static boolean isExpression(BlockBean bean) {
        /* isConnected is a command block that is used as a boolean value */
        if ("isConnected".equals(bean.opCode)) return true;
        String type = bean.type == null ? " " : bean.type;
        return !(type.equals(" ") || type.equals("c") || type.equals("e") || type.equals("f"));
    }

    /** Value of a nested block (a reporter). */
    private String reporter(String id, int paramType, String parentOp) {
        BlockBean bean = blockMap.get(id);
        if (bean == null) return defaultValue(paramType);
        String code = code(bean, params(bean));
        if (code == null) {
            unsupported++;
            return "/* TODO: " + bean.opCode + " */ " + placeholder(bean.type, paramType);
        }
        if (code.isEmpty()) return defaultValue(paramType);
        if (OPERATORS.contains(parentOp) && hasTopLevelSpace(code)) {
            /* an operand that is an expression itself: (a + b) * c */
            return "(" + code + ")";
        }
        return code;
    }

    /** {@code a + b} has, {@code f(a, b)} / {@code 'a b'} / {@code (a + b)} don't. */
    private static boolean hasTopLevelSpace(String code) {
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (quoted) {
                if (c == '\\') i++;
                else if (c == '\'') quoted = false;
            } else if (c == '\'') {
                quoted = true;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ' ' && depth == 0 && !code.startsWith("/*")) {
                return true;
            }
        }
        return false;
    }

    private static String placeholder(String blockType, int paramType) {
        if ("s".equals(blockType)) return "''";
        if ("d".equals(blockType)) return "0";
        if ("b".equals(blockType)) return "false";
        return paramType == 3 ? "null" : defaultValue(paramType);
    }

    private static String defaultValue(int paramType) {
        return switch (paramType) {
            case 0 -> "false";
            case 1 -> "0";
            case 2 -> "''";
            default -> "null";
        };
    }

    // ------------------------------------------------------------------ parameters

    /** Parameter types of a block spec: 0 boolean, 1 number, 2 String, 3 selector (raw value). */
    static List<Integer> paramTypes(String spec) {
        List<Integer> types = new ArrayList<>();
        if (spec == null) return types;
        Matcher m = PARAM.matcher(spec);
        while (m.find()) {
            String p = m.group();
            char c = p.length() > 1 ? p.charAt(1) : 'm';
            /* "%s.inputOnly": text typed in the block that is used as it is (a name, Java code) */
            if (p.endsWith(".inputOnly")) c = 'm';
            types.add(c == 'b' ? 0 : c == 'd' ? 1 : c == 's' ? 2 : 3);
        }
        return types;
    }

    private List<String> params(BlockBean bean) {
        List<String> out = new ArrayList<>();
        if (bean.parameters == null) return out;
        List<Integer> types = paramTypes(bean.spec);
        for (int i = 0; i < bean.parameters.size(); i++) {
            String raw = bean.parameters.get(i) == null ? "" : bean.parameters.get(i);
            int type = i < types.size() ? types.get(i) : 3;
            out.add(param(raw, type, bean.opCode));
        }
        return out;
    }

    private String param(String raw, int type, String opCode) {
        if (!raw.isEmpty() && raw.charAt(0) == '@') {
            return reporter(raw.substring(1), type, opCode);
        }
        return switch (type) {
            case 0 -> raw.isEmpty() ? "true" : raw;
            case 1 -> {
                String value = raw.trim();
                if (value.isEmpty()) yield "0";
                if (value.endsWith("d") || value.endsWith("f")) value = value.substring(0, value.length() - 1);
                yield NUMBER_LITERAL.matcher(value).matches() ? value : raw;
            }
            case 2 -> FlutterGenerator.str(unescape(raw));
            default -> raw;
        };
    }

    /** Sketchware text fields support the {@code \n} and {@code \t} escapes. */
    private static String unescape(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length() && (text.charAt(i + 1) == 'n' || text.charAt(i + 1) == 't')) {
                sb.append(text.charAt(i + 1) == 'n' ? '\n' : '\t');
                i++;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** A number expression as an int ({@code num} → {@code int}). */
    static String toInt(String expr) {
        String e = expr.trim();
        if (INT_LITERAL.matcher(e).matches()) return e;
        if (e.matches("-?\\d+\\.0+")) return e.substring(0, e.indexOf('.'));
        if (SIMPLE.matcher(e).matches() || (e.startsWith("(") && e.endsWith(")") && balanced(e))) return e + ".toInt()";
        return "(" + e + ").toInt()";
    }

    /** A number expression as a double. */
    static String toDouble(String expr) {
        String e = expr.trim();
        if (INT_LITERAL.matcher(e).matches()) return e + ".0";
        if (NUMBER_LITERAL.matcher(e).matches()) return e;
        return recv(e) + ".toDouble()";
    }

    /** {@code (a) + (b)} isn't one parenthesized expression, {@code (a + b)} is. */
    private static boolean balanced(String e) {
        int depth = 0;
        for (int i = 0; i < e.length(); i++) {
            char c = e.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0 && i < e.length() - 1) return false;
            }
        }
        return depth == 0;
    }

    /** Receiver of a method call: parenthesized unless it's simple. */
    private static String recv(String expr) {
        String e = expr.trim();
        if (SIMPLE.matcher(e).matches() || e.startsWith("'") && e.endsWith("'") && e.indexOf('\'', 1) == e.length() - 1
                || (e.startsWith("(") && e.endsWith(")") && balanced(e)) || e.matches("[\\w.]+\\[[^\\]]*]")) {
            return e;
        }
        return "(" + e + ")";
    }

    /** A variable / list / map / component selected in a block (a name, unless it's an expression). */
    private static String var(String name) {
        String n = name == null ? "" : name.trim();
        if (n.matches(".*[()\\[\\].' ].*")) return n;
        return FlutterGenerator.ident(n);
    }

    private static String unquote(String literal) {
        String s = literal.trim();
        if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) return s.substring(1, s.length() - 1);
        return s;
    }

    private String describe(BlockBean bean) {
        String spec = bean.spec == null || bean.spec.isEmpty() ? bean.opCode : bean.spec;
        StringBuilder sb = new StringBuilder();
        Matcher m = PARAM.matcher(spec);
        int last = 0;
        int i = 0;
        while (m.find()) {
            sb.append(spec, last, m.start());
            String p = bean.parameters != null && i < bean.parameters.size() ? bean.parameters.get(i) : "";
            if (p == null || p.isEmpty()) p = "_";
            else if (p.charAt(0) == '@') p = "(…)";
            sb.append(p);
            i++;
            last = m.end();
        }
        sb.append(spec.substring(last));
        return sb.toString().replace('\n', ' ').replace("*/", "* /").trim();
    }

    // ------------------------------------------------------------------ opcodes

    /** @return the Dart code of a block, or null if it isn't supported */
    private String code(BlockBean bean, List<String> p) {
        String op = bean.opCode == null ? "" : bean.opCode;
        switch (op) {
            /* ---------------- variables */
            case "getVar":
                return var(bean.spec);
            case "getArg":
                return var(bean.spec);
            case "setVarBoolean", "setVarInt", "setVarString":
                return var(p.get(0)) + " = " + p.get(1) + ";";
            case "increaseInt":
                return var(p.get(0)) + "++;";
            case "decreaseInt":
                return var(p.get(0)) + "--;";
            case "definedFunc": {
                String spec = bean.spec == null ? "" : bean.spec;
                int space = spec.indexOf(' ');
                String name = gen.moreBlockMethod(space < 0 ? spec : spec.substring(0, space));
                String call = name + "(" + String.join(", ", p) + ")";
                return " ".equals(bean.type) ? call + ";" : call;
            }

            /* ---------------- control */
            case "if":
                return "if (" + p.get(0) + ") {\n" + body(subStack(bean.subStack1)) + "}";
            case "ifElse":
                return "if (" + p.get(0) + ") {\n" + body(subStack(bean.subStack1)) + "} else {\n"
                        + body(subStack(bean.subStack2)) + "}";
            case "repeat": {
                String i = "repeat" + bean.id.replaceAll("\\W", "");
                return "for (var " + i + " = 0; " + i + " < " + toInt(p.get(0)) + "; " + i + "++) {\n"
                        + body(subStack(bean.subStack1)) + "}";
            }
            case "repeatKnownNum": {
                String i = var(p.get(1).isEmpty() ? "i" : p.get(1));
                return "for (var " + i + " = 0; " + i + " < " + toInt(p.get(0)) + "; " + i + "++) {\n"
                        + body(subStack(bean.subStack1)) + "}";
            }
            case "forever":
                return "while (true) {\n" + body(subStack(bean.subStack1)) + "}";
            case "whileLoop":
                return "while (" + p.get(0) + ") {\n" + body(subStack(bean.subStack1)) + "}";
            case "tryCatch":
                return "try {\n" + body(subStack(bean.subStack1)) + "} catch (e) {\n" + body(subStack(bean.subStack2)) + "}";
            case "break":
                return "break;";
            case "continue":
                return "continue;";
            case "returnString", "returnNumber", "returnBoolean":
                return "return " + p.get(0) + ";";

            /* ---------------- logic & math */
            case "true", "false":
                return op;
            case "not":
                return "!" + p.get(0);
            case "+", "-", "*", "/", "%", ">", "<", "&&", "||":
                return p.get(0) + " " + op + " " + p.get(1);
            case "=":
                return p.get(0) + " == " + p.get(1);
            case "random":
                gen.useHelper("random");
                return "sketchRandom(" + p.get(0) + ", " + p.get(1) + ")";
            case "mathGetDip":
                return p.get(0);
            case "mathGetDisplayWidth":
                return "MediaQuery.sizeOf(context).width";
            case "mathGetDisplayHeight":
                return "MediaQuery.sizeOf(context).height";
            case "mathPi":
                gen.useImport("math");
                return "math.pi";
            case "mathE":
                gen.useImport("math");
                return "math.e";
            case "mathPow":
                gen.useImport("math");
                return "math.pow(" + p.get(0) + ", " + p.get(1) + ")";
            case "mathMin":
                gen.useImport("math");
                return "math.min(" + p.get(0) + ", " + p.get(1) + ")";
            case "mathMax":
                gen.useImport("math");
                return "math.max(" + p.get(0) + ", " + p.get(1) + ")";
            case "mathSqrt", "mathSin", "mathCos", "mathTan", "mathAsin", "mathAcos", "mathAtan", "mathExp", "mathLog": {
                gen.useImport("math");
                String fn = op.substring(4).toLowerCase(Locale.ROOT);
                return "math." + fn + "(" + p.get(0) + ")";
            }
            case "mathLog10":
                gen.useImport("math");
                return "math.log(" + p.get(0) + ") / math.ln10";
            case "mathToRadian":
                gen.useImport("math");
                return recv(p.get(0)) + " * math.pi / 180";
            case "mathToDegree":
                gen.useImport("math");
                return recv(p.get(0)) + " * 180 / math.pi";
            case "mathAbs":
                return recv(p.get(0)) + ".abs()";
            case "mathRound":
                return recv(p.get(0)) + ".round()";
            case "mathCeil":
                return recv(p.get(0)) + ".ceil()";
            case "mathFloor":
                return recv(p.get(0)) + ".floor()";

            /* ---------------- strings */
            case "stringLength":
                return recv(p.get(0)) + ".length";
            case "stringJoin":
                return p.get(0) + " + " + p.get(1);
            case "stringIndex":
                return recv(p.get(1)) + ".indexOf(" + p.get(0) + ")";
            case "stringLastIndex":
                return recv(p.get(1)) + ".lastIndexOf(" + p.get(0) + ")";
            case "stringSub":
                return recv(p.get(0)) + ".substring(" + toInt(p.get(1)) + ", " + toInt(p.get(2)) + ")";
            case "stringEquals":
                return p.get(0) + " == " + p.get(1);
            case "stringContains":
                return recv(p.get(0)) + ".contains(" + p.get(1) + ")";
            case "stringReplace":
                return recv(p.get(0)) + ".replaceAll(" + p.get(1) + ", " + p.get(2) + ")";
            case "stringReplaceFirst":
                return recv(p.get(0)) + ".replaceFirst(RegExp(" + p.get(1) + "), " + p.get(2) + ")";
            case "stringReplaceAll":
                return recv(p.get(0)) + ".replaceAll(RegExp(" + p.get(1) + "), " + p.get(2) + ")";
            case "toNumber":
                return "double.parse(" + p.get(0) + ")";
            case "trim":
                return recv(p.get(0)) + ".trim()";
            case "toUpperCase":
                return recv(p.get(0)) + ".toUpperCase()";
            case "toLowerCase":
                return recv(p.get(0)) + ".toLowerCase()";
            case "toString":
                return recv(toInt(p.get(0))) + ".toString()";
            case "toStringWithDecimal":
                return recv(p.get(0)) + ".toDouble().toString()";
            case "toStringFormat": {
                String pattern = unquote(p.get(1));
                int dot = pattern.indexOf('.');
                if (dot >= 0 && pattern.substring(dot + 1).matches("[#0]+")) {
                    return recv(p.get(0)) + ".toStringAsFixed(" + (pattern.length() - dot - 1) + ")";
                }
                return recv(p.get(0)) + ".toString()";
            }
            case "currentTime":
                return "DateTime.now().millisecondsSinceEpoch";
            case "addSourceDirectly": {
                String source = bean.parameters == null || bean.parameters.isEmpty() || bean.parameters.get(0) == null
                        ? "" : bean.parameters.get(0);
                if (source.trim().isEmpty()) return "";
                /* known Java code (FirebaseAuth user operations, FirebasePhoneAuth), or Dart after a "// dart" line */
                JavaSnippetConverter java = new JavaSnippetConverter(gen);
                String dart = java.convert(source);
                if (dart != null) {
                    unsupported += java.unconverted;
                    return dart;
                }
                unsupported++;
                return "// TODO: Java code (add source directly), write it in Dart:\n"
                        + FlutterGenerator.indent(source.replace("\r", ""), "// ");
            }

            /* ---------------- maps */
            case "mapCreateNew":
                return var(p.get(0)) + " = {};";
            case "mapPut":
                return var(p.get(0)) + "[" + p.get(1) + "] = " + p.get(2) + ";";
            case "mapGet":
                return var(p.get(0)) + "[" + p.get(1) + "].toString()";
            case "mapContainKey":
                return var(p.get(0)) + ".containsKey(" + p.get(1) + ")";
            case "mapRemoveKey":
                return var(p.get(0)) + ".remove(" + p.get(1) + ");";
            case "mapSize", "lengthList":
                return var(p.get(0)) + ".length";
            case "mapClear", "clearList":
                return var(p.get(0)) + ".clear();";
            case "mapIsEmpty":
                return var(p.get(0)) + ".isEmpty";
            case "mapGetAllKeys":
                return var(p.get(1)) + "\n  ..clear()\n  ..addAll(" + var(p.get(0)) + ".keys);";
            case "mapToStr", "listMapToStr":
                gen.useImport("convert");
                return "jsonEncode(" + var(p.get(0)) + ")";
            case "strToMap":
                gen.useImport("convert");
                return var(p.get(1)) + " = Map<String, dynamic>.from(jsonDecode(" + p.get(0) + ") as Map);";
            case "strToListMap":
                gen.useImport("convert");
                return var(p.get(1)) + " = (jsonDecode(" + p.get(0) + ") as List)\n"
                        + "    .map((e) => Map<String, dynamic>.from(e as Map))\n    .toList();";

            /* ---------------- lists */
            case "addListInt", "addListStr":
                return var(p.get(1)) + ".add(" + p.get(0) + ");";
            case "addMapToList":
                return var(p.get(1)) + ".add(" + var(p.get(0)) + ");";
            case "insertListInt", "insertListStr":
                return var(p.get(2)) + ".insert(" + toInt(p.get(1)) + ", " + p.get(0) + ");";
            case "insertMapToList":
                return var(p.get(2)) + ".insert(" + toInt(p.get(1)) + ", " + var(p.get(0)) + ");";
            case "getAtListInt", "getAtListStr":
                return var(p.get(1)) + "[" + toInt(p.get(0)) + "]";
            case "indexListInt", "indexListStr":
                return var(p.get(1)) + ".indexOf(" + p.get(0) + ")";
            case "containListInt", "containListStr":
                return var(p.get(0)) + ".contains(" + p.get(1) + ")";
            case "deleteList":
                return var(p.get(1)) + ".removeAt(" + toInt(p.get(0)) + ");";
            case "addListMap":
                return var(p.get(2)) + ".add({" + p.get(0) + ": " + p.get(1) + "});";
            case "insertListMap":
                return var(p.get(3)) + ".insert(" + toInt(p.get(2)) + ", {" + p.get(0) + ": " + p.get(1) + "});";
            case "getAtListMap":
                return var(p.get(2)) + "[" + toInt(p.get(0)) + "][" + p.get(1) + "].toString()";
            case "setListMap":
                return var(p.get(3)) + "[" + toInt(p.get(2)) + "][" + p.get(0) + "] = " + p.get(1) + ";";
            case "containListMap":
                return var(p.get(0)) + "[" + toInt(p.get(1)) + "].containsKey(" + p.get(2) + ")";
            case "getMapInList":
                return var(p.get(2)) + " = " + var(p.get(1)) + "[" + toInt(p.get(0)) + "];";

            /* ---------------- more control */
            case "ternaryNumber", "ternaryString":
                return p.get(0) + " ? " + p.get(1) + " : " + p.get(2);
            case "RepeatKnownNumDescending": {
                String i = var(p.get(1).isEmpty() ? "i" : p.get(1));
                return "for (var " + i + " = " + toInt(p.get(0)) + " - 1; " + i + " > -1; " + i + "--) {\n"
                        + body(subStack(bean.subStack1)) + "}";
            }
            case "forLoopIncrease": {
                String i = var(p.get(0));
                return "for (" + i + " = " + p.get(1) + "; " + p.get(2) + "; " + var(p.get(3)) + "++) {\n"
                        + body(subStack(bean.subStack1)) + "}";
            }
            case "switchNum", "switchStr":
                return switchBlock(bean, p.get(0));
            case "caseNum", "caseStr", "defaultSwitch":
                /* only inside a switch block (switchBlock converts them) */
                return null;

            /* ---------------- more strings */
            case "reverse":
                return "String.fromCharCodes(" + recv(p.get(0)) + ".runes.toList().reversed)";
            case "stringSplitToList":
                gen.useHelper("splitToList");
                return var(p.get(2)) + " = splitToList(" + p.get(0) + ", " + p.get(1) + ");";
            case "stringMatches":
                gen.useHelper("stringMatches");
                return "stringMatches(" + p.get(0) + ", " + p.get(1) + ")";
            case "toHashCode":
                gen.useHelper("javaHashCode");
                return "javaHashCode(" + p.get(0) + ")";
            case "fileutilStartsWith":
                return recv(p.get(0)) + ".startsWith(" + p.get(1) + ")";
            case "fileutilEndsWith":
                return recv(p.get(0)) + ".endsWith(" + p.get(1) + ")";

            /* ---------------- more maps */
            case "hashmapPutNumber":
                return var(p.get(0)) + "[" + p.get(1) + "] = " + toInt(p.get(2)) + ";";
            case "hashmapPutNumber2":
                return var(p.get(0)) + "[" + p.get(1) + "] = " + toDouble(p.get(2)) + ";";
            case "hashmapPutBoolean":
                return var(p.get(0)) + "[" + p.get(1) + "] = " + p.get(2) + ";";
            case "hashmapPutMap", "hashmapPutListmap", "hashmapPutListstr":
                return var(p.get(0)) + "[" + p.get(1) + "] = " + var(p.get(2)) + ";";
            case "hashmapGetNumber":
                return "num.parse(" + var(p.get(0)) + "[" + p.get(1) + "].toString())";
            case "hashmapGetBoolean":
                return "(" + var(p.get(0)) + "[" + p.get(1) + "] as bool)";
            case "hashmapGetMap":
                return "Map<String, dynamic>.from(" + var(p.get(0)) + "[" + p.get(1) + "] as Map)";
            case "hashmapGetListmap":
                return "(" + var(p.get(0)) + "[" + p.get(1) + "] as List).map((e) => Map<String, dynamic>.from(e as Map)).toList()";
            case "hashmapListstr":
                return "(" + var(p.get(0)) + "[" + p.get(1) + "] as List).map((e) => e.toString()).toList()";
            case "mapContainValue":
                return var(p.get(0)) + ".containsValue(" + p.get(1) + ")";

            /* ---------------- more lists */
            case "sortList", "sortListnum":
                return var(p.get(0)) + ".sort();";
            case "sortListmap":
                gen.useHelper("sortListMap");
                return "sortListMap(" + var(p.get(0)) + ", " + p.get(1) + ", " + p.get(2) + ", " + p.get(3) + ");";
            case "shuffleList":
                return var(p.get(0)) + ".shuffle();";
            case "reverseList": {
                String list = var(p.get(0));
                return list + ".setAll(0, " + list + ".reversed.toList());";
            }
            case "swapInList":
                gen.useHelper("swapInList");
                return "swapInList(" + var(p.get(0)) + ", " + toInt(p.get(1)) + ", " + toInt(p.get(2)) + ");";
            case "setAtPosListnum", "setAtPosListstr":
                return var(p.get(2)) + "[" + toInt(p.get(1)) + "] = " + p.get(0) + ";";
            case "setMapAtPosListmap":
                return var(p.get(2)) + "[" + toInt(p.get(1)) + "] = " + var(p.get(0)) + ";";
            case "getMapAtPosListmap":
                return var(p.get(1)) + "[" + toInt(p.get(0)) + "]";
            case "deleteMapFromListmap":
                /* a reporter block ("a") used as a statement: statement() adds the ';' */
                return var(p.get(1)) + ".remove(" + var(p.get(0)) + ")";
            case "GsonListTojsonString":
                gen.useImport("convert");
                return "jsonEncode(" + var(p.get(0)) + ")";
            case "GsonStringToListNumber":
                gen.useImport("convert");
                return var(p.get(1)) + " = (jsonDecode(" + p.get(0) + ") as List).map((e) => e as num).toList();";
            case "GsonStringToListString":
                gen.useImport("convert");
                return var(p.get(1)) + " = (jsonDecode(" + p.get(0) + ") as List).map((e) => e.toString()).toList();";

            /* ---------------- files (FileUtil, dart:io) */
            case "fileutilread":
                gen.useHelper("fileUtil");
                return "FileUtil.readFile(" + p.get(0) + ")";
            case "fileutilwrite":
                gen.useHelper("fileUtil");
                return "FileUtil.writeFile(" + p.get(1) + ", " + p.get(0) + ");";
            case "fileutilcopy":
                gen.useHelper("fileUtil");
                return "FileUtil.copyFile(" + p.get(0) + ", " + p.get(1) + ");";
            case "fileutilmove":
                gen.useHelper("fileUtil");
                return "FileUtil.moveFile(" + p.get(0) + ", " + p.get(1) + ");";
            case "renameFile":
                gen.useHelper("fileUtil");
                return "FileUtil.rename(" + p.get(0) + ", " + p.get(1) + ");";
            case "fileutildelete":
                gen.useHelper("fileUtil");
                return "FileUtil.deleteFile(" + p.get(0) + ");";
            case "fileutilisexist":
                gen.useHelper("fileUtil");
                return "FileUtil.isExistFile(" + p.get(0) + ")";
            case "fileutilisdir":
                gen.useHelper("fileUtil");
                return "FileUtil.isDirectory(" + p.get(0) + ")";
            case "fileutilisfile":
                gen.useHelper("fileUtil");
                return "FileUtil.isFile(" + p.get(0) + ")";
            case "fileutillength":
                gen.useHelper("fileUtil");
                return "FileUtil.getFileLength(" + p.get(0) + ")";
            case "fileutillistdir":
                gen.useHelper("fileUtil");
                return "FileUtil.listDir(" + p.get(0) + ", " + var(p.get(1)) + ");";
            case "fileutilmakedir":
                gen.useHelper("fileUtil");
                return "FileUtil.makeDir(" + p.get(0) + ");";
            case "fileutilGetLastSegmentPath":
                gen.useHelper("fileUtil");
                return "FileUtil.lastSegment(" + p.get(0) + ")";
            case "getExternalStorageDir":
                return "'/storage/emulated/0'";
            case "getPackageDataDir":
                return FlutterGenerator.str("/storage/emulated/0/Android/data/" + gen.androidPackage() + "/files");
            case "getPublicDir":
                return FlutterGenerator.str("/storage/emulated/0/" + publicDir(p.get(0)));

            /* ---------------- keyboard, snackbar, intents */
            case "hideKeyboard":
                return "FocusManager.instance.primaryFocus?.unfocus();";
            case "showKeyboard":
                gen.useImport("services");
                return "SystemChannels.textInput.invokeMethod('TextInput.show');";
            case "showSnackbar": {
                String action = subStack(bean.subStack1);
                boolean hasAction = !p.get(2).equals("''") || !action.isEmpty();
                return "ScaffoldMessenger.of(context).showSnackBar(SnackBar(\n"
                        + "  content: Text(" + p.get(1) + "),\n"
                        + (hasAction ? "  action: SnackBarAction(\n"
                        + "    label: " + p.get(2) + ",\n"
                        + "    onPressed: () {\n"
                        + "      if (!mounted) return;\n"
                        + stateCallback(action, "      ")
                        + "    },\n"
                        + "  ),\n" : "")
                        + "));";
            }
            case "intentSetAction": {
                String action = unquote(p.get(1));
                return gen.intentField(p.get(0), "Action") + " = " + FlutterGenerator.str(action) + ";";
            }
            case "intentSetData":
                return gen.intentField(p.get(0), "Data") + " = " + p.get(1) + ";";
            case "intentSetFlags":
                /* Navigator has no task flags: the screen is pushed like with no flags */
                return gen.intentField(p.get(0), "Route") != null ? "" : null;
            case "startActivityWithChooser":
                return startActivity(p.get(0));
            case "finishAffinity":
                gen.useImport("services");
                return "SystemNavigator.pop();";

            /* ---------------- screen */
            case "doToast":
                return "ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(" + p.get(0) + ")));";
            case "copyToClipboard":
                gen.useImport("services");
                return "Clipboard.setData(ClipboardData(text: " + p.get(0) + "));";
            case "setTitle":
                return gen.titleField() + " = " + p.get(0) + ";";
            case "menuAddItem":
                /* onCreateOptionsMenu: an item of the AppBar menu */
                return gen.optionsMenuField() + ".add((id: " + toInt(p.get(0)) + ", title: " + p.get(1) + "));";
            case "finishActivity":
                return gen.finishMethod() + "();";
            case "openDrawer":
                return gen.scaffoldKey() + ".currentState?.openDrawer();";
            case "closeDrawer":
                return gen.scaffoldKey() + ".currentState?.closeDrawer();";
            case "intentSetScreen": {
                String route = gen.routeOf(p.get(1));
                if (route == null) return null;
                return gen.intentField(p.get(0), "Route") + " = " + FlutterGenerator.str(route) + ";";
            }
            case "intentPutExtra":
                return gen.intentField(p.get(0), "Extras") + "[" + p.get(1) + "] = " + p.get(2) + ";";
            case "intentGetString":
                return gen.extraMethod() + "(" + p.get(0) + ")";
            case "startActivity":
                return startActivity(p.get(0));

            /* ---------------- components */
            case "fileSetFileName":
                return gen.prefsFile(p.get(0)) + " = " + p.get(1) + ";";
            case "fileGetData":
                return "prefGet(" + gen.prefsFile(p.get(0)) + ", " + p.get(1) + ")";
            case "fileSetData":
                return "prefSet(" + gen.prefsFile(p.get(0)) + ", " + p.get(1) + ", " + p.get(2) + ");";
            case "fileRemoveData":
                return "prefRemove(" + gen.prefsFile(p.get(0)) + ", " + p.get(1) + ");";
            case "calendarGetNow":
                return gen.calendarVar(p.get(0)) + " = DateTime.now();";
            case "calendarAdd", "calendarSet": {
                gen.useHelper(op);
                String c = gen.calendarVar(p.get(0));
                return c + " = " + op + "(" + c + ", " + FlutterGenerator.str(unquote(p.get(1))) + ", " + p.get(2) + ");";
            }
            case "calendarFormat": {
                gen.useHelper("calendarFormat");
                String pattern = p.get(1).equals("''") ? "'yyyy/MM/dd hh:mm:ss'" : p.get(1);
                return "calendarFormat(" + gen.calendarVar(p.get(0)) + ", " + pattern + ")";
            }
            case "calendarDiff":
                return gen.calendarVar(p.get(0)) + ".millisecondsSinceEpoch - " + gen.calendarVar(p.get(1)) + ".millisecondsSinceEpoch";
            case "calendarGetTime":
                return gen.calendarVar(p.get(0)) + ".millisecondsSinceEpoch";
            case "calendarSetTime":
                return gen.calendarVar(p.get(0)) + " = DateTime.fromMillisecondsSinceEpoch(" + toInt(p.get(1)) + ");";
            case "vibratorAction":
                gen.useImport("services");
                return "HapticFeedback.vibrate();";
            case "timerAfter": {
                String t = gen.timerVar(p.get(0));
                return t + "?.cancel();\n"
                        + t + " = Timer(Duration(milliseconds: " + toInt(p.get(1)) + "), () {\n"
                        + "  if (!mounted) return;\n"
                        + stateCallback(subStack(bean.subStack1), "  ")
                        + "});";
            }
            case "timerEvery": {
                String t = gen.timerVar(p.get(0));
                String tick = "tick" + bean.id.replaceAll("\\W", "");
                return "void " + tick + "() {\n"
                        + "  if (!mounted) return;\n"
                        + stateCallback(subStack(bean.subStack1), "  ")
                        + "}\n"
                        + t + "?.cancel();\n"
                        + t + " = Timer(Duration(milliseconds: " + toInt(p.get(1)) + "), () {\n"
                        + "  " + tick + "();\n"
                        + "  " + t + " = Timer.periodic(Duration(milliseconds: " + toInt(p.get(2)) + "), (_) => " + tick + "());\n"
                        + "});";
            }
            case "timerCancel":
                return gen.timerVar(p.get(0)) + "?.cancel();";
            case "dialogSetTitle":
                return gen.dialogVar(p.get(0)) + "Title = " + p.get(1) + ";";
            case "dialogSetMessage":
                return gen.dialogVar(p.get(0)) + "Message = " + p.get(1) + ";";
            case "dialogOkButton", "dialogCancelButton", "dialogNeutralButton": {
                String d = gen.dialogVar(p.get(0));
                String b = op.equals("dialogOkButton") ? "Ok" : op.equals("dialogCancelButton") ? "Cancel" : "Neutral";
                String onClick = subStack(bean.subStack1);
                return d + b + "Text = " + p.get(1) + ";\n"
                        + d + b + " = " + (onClick.isEmpty() ? "null;" : "() {\n" + stateCallback(onClick, "  ") + "};");
            }
            case "dialogShow":
                gen.dialogVar(p.get(0));
                return gen.dialogDisplayMethod(p.get(0)) + "();";
            case "dialogDismiss": {
                String d = gen.dialogVar(p.get(0));
                return "if (" + d + "Context != null) {\n  Navigator.pop(" + d + "Context!);\n}";
            }

            case "mediaplayerCreate": {
                String mp = gen.mediaPlayerVar(p.get(0));
                String asset = gen.soundAsset(p.get(1));
                if (mp == null || asset == null) return null;
                return mp + "Position = Duration.zero;\n"
                        + mp + "Ready = " + mp + ".setSource(AssetSource(" + FlutterGenerator.str(asset) + "));";
            }
            case "mediaplayerStart": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + "Ready.then((_) => " + mp + ".resume());";
            }
            case "mediaplayerPause": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + ".pause();";
            }
            case "mediaplayerSeek": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + ".seek(Duration(milliseconds: " + toInt(p.get(1)) + "));";
            }
            case "mediaplayerGetCurrent": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + "Position.inMilliseconds";
            }
            case "mediaplayerGetDuration": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + "Duration.inMilliseconds";
            }
            case "mediaplayerReset": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + ".stop();";
            }
            case "mediaplayerRelease": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + ".release();";
            }
            case "mediaplayerIsPlaying": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + ".state == PlayerState.playing";
            }
            case "mediaplayerSetLooping": {
                String mp = gen.mediaPlayerVar(p.get(0));
                if (mp == null) return null;
                String mode = p.get(1).equals("true") ? "ReleaseMode.loop" : p.get(1).equals("false") ? "ReleaseMode.stop"
                        : p.get(1) + " ? ReleaseMode.loop : ReleaseMode.stop";
                return mp + ".setReleaseMode(" + mode + ");";
            }
            case "mediaplayerIsLooping": {
                String mp = gen.mediaPlayerVar(p.get(0));
                return mp == null ? null : mp + ".releaseMode == ReleaseMode.loop";
            }
            case "requestnetworkSetParams": {
                String rn = gen.requestNetworkVar(p.get(0));
                if (rn == null) return null;
                String type = unquote(p.get(2)).trim();
                return rn + "Params = " + var(p.get(1)) + ";\n"
                        + rn + "ParamsAsBody = " + type.endsWith("REQUEST_BODY") + ";";
            }
            case "requestnetworkSetHeaders": {
                String rn = gen.requestNetworkVar(p.get(0));
                return rn == null ? null : rn + "Headers = " + var(p.get(1)) + ";";
            }
            case "requestnetworkStartRequestNetwork": {
                String rn = gen.requestNetworkVar(p.get(0));
                if (rn == null) return null;
                String method = unquote(p.get(1)).trim().toUpperCase(Locale.ROOT);
                if (method.isEmpty()) method = "GET";
                return rn + "Start(" + FlutterGenerator.str(method) + ", " + p.get(2) + ", " + p.get(3) + ");";
            }
            case "textToSpeechSetPitch": {
                String tts = gen.ttsVar(p.get(0));
                return tts == null ? null : tts + ".setPitch(" + recv(p.get(1)) + ".toDouble());";
            }
            case "textToSpeechSetSpeechRate": {
                /* Android: 1.0 is the normal rate, flutter_tts (Android): 0.5 */
                String tts = gen.ttsVar(p.get(0));
                return tts == null ? null : tts + ".setSpeechRate((" + p.get(1) + " * 0.5).toDouble());";
            }
            case "textToSpeechSpeak": {
                String tts = gen.ttsVar(p.get(0));
                return tts == null ? null : tts + ".speak(" + p.get(1) + ");";
            }
            case "textToSpeechIsSpeaking": {
                String tts = gen.ttsVar(p.get(0));
                return tts == null ? null : tts + "Speaking";
            }
            case "textToSpeechStop", "textToSpeechShutdown": {
                String tts = gen.ttsVar(p.get(0));
                return tts == null ? null : tts + ".stop();\n" + tts + "Speaking = false;";
            }
            case "datePickerDialogShow":
                return gen.showDatePickerCode();
            case "timePickerDialogShow":
                return gen.showTimePickerCode(p.isEmpty() ? null : p.get(0));

            /* ---------------- SoundPool */
            case "soundpoolCreate": {
                String sp = gen.soundPoolVar(p.get(0));
                return sp == null ? null : sp + "Create(" + p.get(1) + ");";
            }
            case "soundpoolLoad": {
                String sp = gen.soundPoolVar(p.get(0));
                if (sp == null) return null;
                String asset = gen.soundAsset(p.get(1));
                return asset == null ? "0" : sp + "Load(" + FlutterGenerator.str(asset) + ")";
            }
            case "soundpoolStreamPlay": {
                String sp = gen.soundPoolVar(p.get(0));
                return sp == null ? null : sp + "Play(" + p.get(1) + ", " + p.get(2) + ")";
            }
            case "soundpoolStreamStop": {
                String sp = gen.soundPoolVar(p.get(0));
                return sp == null ? null : sp + "Stop(" + p.get(1) + ");";
            }

            /* ---------------- ProgressDialog */
            case "progressdialogCreate":
                return gen.progressDialogVar(p.get(0)) == null ? null : "";
            case "progressdialogSetTitle", "progressdialogSetMessage", "progressdialogSetMax", "progressdialogSetProgress",
                 "progressdialogSetCancelable", "progressdialogSetCanceledOutside", "progressdialogSetCanceled": {
                String pd = gen.progressDialogVar(p.get(0));
                if (pd == null) return null;
                return pd + switch (op) {
                    case "progressdialogSetTitle" -> ".title = " + p.get(1);
                    case "progressdialogSetMessage" -> ".message = " + p.get(1);
                    case "progressdialogSetMax" -> ".max = " + toInt(p.get(1));
                    case "progressdialogSetProgress" -> ".progress = " + toInt(p.get(1));
                    case "progressdialogSetCancelable" -> ".cancelable = " + p.get(1);
                    default -> ".canceledOnTouchOutside = " + p.get(1);
                } + ";";
            }
            case "progressdialogSetStyle": {
                String pd = gen.progressDialogVar(p.get(0));
                return pd == null ? null : pd + ".horizontal = " + unquote(p.get(1)).trim().endsWith("HORIZONTAL") + ";";
            }
            case "progressdialogShow": {
                String pd = gen.progressDialogVar(p.get(0));
                return pd == null ? null : pd + ".show(context);";
            }
            case "progressdialogDismiss": {
                String pd = gen.progressDialogVar(p.get(0));
                return pd == null ? null : pd + ".dismiss();";
            }

            /* ---------------- ObjectAnimator */
            case "objectanimatorSetTarget":
                return gen.animatorTarget(p.get(0), p.get(1));
            case "objectanimatorSetProperty":
                return gen.animatorProperty(p.get(0), p.get(1));
            case "objectanimatorSetValue", "objectanimatorSetFromTo", "objectanimatorSetDuration", "objectanimatorSetRepeatMode",
                 "objectanimatorSetRepeatCount", "objectanimatorSetInterpolator", "objectanimatorStart", "objectanimatorCancel",
                 "objectanimatorIsRunning": {
                String oa = gen.animatorVar(p.get(0));
                if (oa == null) return null;
                return switch (op) {
                    case "objectanimatorSetValue" -> oa + "Values = [" + toDouble(p.get(1)) + "];";
                    case "objectanimatorSetFromTo" -> oa + "Values = [" + toDouble(p.get(1)) + ", " + toDouble(p.get(2)) + "];";
                    case "objectanimatorSetDuration" -> oa + ".duration = Duration(milliseconds: " + toInt(p.get(1)) + ");";
                    case "objectanimatorSetRepeatMode" -> oa + "Reverse = " + unquote(p.get(1)).trim().equals("REVERSE") + ";";
                    case "objectanimatorSetRepeatCount" -> oa + "RepeatCount = " + toInt(p.get(1)) + ";";
                    case "objectanimatorSetInterpolator" -> oa + "Curve = " + FlutterGenerator.animatorCurve(p.get(1)) + ";";
                    case "objectanimatorStart" -> oa + "Start();";
                    case "objectanimatorCancel" -> oa + "Cancel();";
                    default -> oa + "Running";
                };
            }

            /* ---------------- Firebase (Realtime Database) */
            case "firebaseAdd": {
                String fb = gen.firebaseVar(p.get(0));
                return fb == null ? null : "sketchFirebaseWrite('" + fb + "', () => " + fb + ".child(" + p.get(1) + ").update(" + var(p.get(2)) + "));";
            }
            case "firebasePush": {
                String fb = gen.firebaseVar(p.get(0));
                return fb == null ? null : "sketchFirebaseWrite('" + fb + "', () => " + fb + ".push().update(" + var(p.get(1)) + "));";
            }
            case "firebaseGetPushKey": {
                String fb = gen.firebaseVar(p.get(0));
                return fb == null ? null : "(" + fb + ".push().key ?? '')";
            }
            case "firebaseDelete": {
                String fb = gen.firebaseVar(p.get(0));
                return fb == null ? null : "sketchFirebaseWrite('" + fb + "', () => " + fb + ".child(" + p.get(1) + ").remove());";
            }
            case "firebaseGetChildren": {
                String fb = gen.firebaseVar(p.get(0));
                if (fb == null) return null;
                return fb + ".get().then((snapshot) {\n"
                        + "  if (!mounted) return;\n"
                        + stateCallback(var(p.get(1)) + " = sketchFirebaseChildren(snapshot);"
                        + (bean.subStack1 >= 0 ? "\n" + subStack(bean.subStack1) : ""), "  ").replaceAll("\n$", "") + "\n"
                        + "}).catchError((Object error) => debugPrint('" + fb + ": $error'));";
            }
            case "firebaseStartListen", "firebaseStopListen": {
                String fb = gen.firebaseVar(p.get(0));
                return fb == null ? null : fb + (op.equals("firebaseStartListen") ? "StartListen();" : "StopListen();");
            }

            /* ---------------- FirebaseAuth */
            case "firebaseauthCreateUser", "firebaseauthSignInUser": {
                String a = gen.firebaseAuthVar(p.get(0));
                if (a == null) return null;
                if (p.get(1).equals("''") || p.get(2).equals("''")) return "";
                return a + (op.equals("firebaseauthCreateUser") ? "CreateUser(" : "SignInUser(") + p.get(1) + ", " + p.get(2) + ");";
            }
            case "firebaseauthSignInAnonymously": {
                String a = gen.firebaseAuthVar(p.get(0));
                return a == null ? null : a + "SignInAnonymously();";
            }
            case "firebaseauthResetPassword": {
                String a = gen.firebaseAuthVar(p.get(0));
                if (a == null) return null;
                return p.get(1).equals("''") ? "" : a + "ResetPassword(" + p.get(1) + ");";
            }
            case "firebaseauthIsLoggedIn":
                gen.useFirebaseAuth();
                return "(sketchFirebaseUser() != null)";
            case "firebaseauthGetCurrentUser":
                gen.useFirebaseAuth();
                return "(sketchFirebaseUser()?.email ?? '')";
            case "firebaseauthGetUid":
                gen.useFirebaseAuth();
                return "(sketchFirebaseUser()?.uid ?? '')";
            case "firebaseauthSignOutUser":
                gen.useFirebaseAuth();
                return "sketchFirebaseSignOut();";

            /* ---------------- FirebaseStorage */
            case "firebasestorageUploadFile", "firebasestorageDownloadFile": {
                String fs = gen.firebaseStorageVar(p.get(0));
                if (fs == null) return null;
                if (p.get(1).equals("''") || p.get(2).equals("''")) return "";
                return fs + (op.equals("firebasestorageUploadFile") ? "Upload(" : "Download(") + p.get(1) + ", " + p.get(2) + ");";
            }
            case "firebasestorageDelete": {
                String fs = gen.firebaseStorageVar(p.get(0));
                if (fs == null) return null;
                return p.get(1).equals("''") ? "" : fs + "Delete(" + p.get(1) + ");";
            }

            /* ---------------- AdMob: AdView (banner), InterstitialAd, RewardedVideoAd */
            case "adViewLoadAd", "bannerAdViewLoadAd": {
                ViewBean v = gen.logicView(p.get(0));
                String b = v == null ? null : gen.bannerField(v);
                return b == null ? null : b + "LoadAd();";
            }
            case "interstitialAdLoad", "interstitialAdShow": {
                String ia = gen.interstitialVar(p.get(0));
                return ia == null ? null : ia + (op.equals("interstitialAdLoad") ? "Load();" : "Show();");
            }
            case "interstitialAdIsLoaded": {
                String ia = gen.interstitialVar(p.get(0));
                return ia == null ? null : "(" + ia + " != null)";
            }
            case "interstitialadCreate", "interstitialadLoadAd", "interstitialadShow",
                 "interstitialAdRegisterFullScreenContentCallback", "rewardedAdRegisterFullScreenContentCallback":
                /* old blocks that generate no code in Sketchware either */
                return "";
            case "rewardedVideoAdLoad", "rewardedVideoAdShow": {
                String ra = gen.rewardedVar(p.get(0));
                return ra == null ? null : ra + (op.equals("rewardedVideoAdLoad") ? "Load();" : "Show();");
            }

            /* ---------------- Gyroscope, Camera, FilePicker, SpeechToText, LocationManager, Notification */
            case "gyroscopeStartListen", "gyroscopeStopListen": {
                String g = gen.gyroscopeVar(p.get(0));
                return g == null ? null : g + (op.equals("gyroscopeStartListen") ? "StartListen();" : "StopListen();");
            }
            case "camerastarttakepicture": {
                String c = gen.cameraVar(p.get(0));
                return c == null ? null : c + "TakePicture();";
            }
            case "filepickerstartpickfiles": {
                String fp = gen.filePickerVar(p.get(0));
                return fp == null ? null : fp + "PickFiles();";
            }
            case "speechToTextStartListening": {
                String stt = gen.speechToTextVar(p.get(0));
                return stt == null ? null : stt + "StartListening();";
            }
            case "speechToTextStopListening", "speechToTextShutdown": {
                String stt = gen.speechToTextVar(p.get(0));
                return stt == null ? null : stt + (op.equals("speechToTextStopListening") ? ".stop();" : ".cancel();");
            }
            case "locationManagerRequestLocationUpdates": {
                String lm = gen.locationVar(p.get(0));
                if (lm == null) return null;
                boolean gps = !unquote(p.get(1)).trim().startsWith("NETWORK");
                return lm + "RequestUpdates(" + gps + ", " + p.get(2) + ", " + p.get(3) + ");";
            }
            case "locationManagerRemoveUpdates": {
                String lm = gen.locationVar(p.get(0));
                return lm == null ? null : lm + "RemoveUpdates();";
            }
            case "notificationShow":
                return gen.notificationVar(p.get(0))
                        ? "showNotification(" + toInt(p.get(1)) + ", " + p.get(2) + ", " + p.get(3) + ");" : null;
            case "notificationCancel":
                return gen.notificationVar(p.get(0)) ? "cancelNotification(" + toInt(p.get(1)) + ");" : null;
            case "notificationCancelAll":
                return gen.notificationVar(p.get(0)) ? "cancelNotification(null);" : null;
            case "fcmGetToken":
                return gen.cloudMessageVar(p.get(0)) ? "fcmGetToken().then((_) {\n"
                        + "  if (!mounted) return;\n"
                        + stateCallback(subStack(bean.subStack1), "  ")
                        + "});" : null;
            case "fcmToken":
                return gen.cloudMessageVar(p.get(0)) ? "sketchFcmToken" : null;
            case "fcmSubscribeTopic":
                return gen.cloudMessageVar(p.get(0)) ? "fcmSubscribe(" + p.get(1) + ");" : null;
            case "fcmUnsubscribeTopic":
                return gen.cloudMessageVar(p.get(0)) ? "fcmUnsubscribe(" + p.get(1) + ");" : null;
            case "fcmDeleteToken":
                return gen.cloudMessageVar(p.get(0)) ? "fcmDeleteToken();" : null;

            /* ---------------- the rest of the basic palette */
            case "Accelerate", "Decelerate", "AccelerateDeccelerate", "Bounce":
                /* interpolators of objectanimatorSetInterpolator */
                return FlutterGenerator.str(op);
            case "getResStr":
                return gen.resString(bean.spec);
            case "getResString":
                return gen.resString(p.isEmpty() ? "" : p.get(0));
            case "isDrawerOpen":
                return gen.hasDrawer() ? "(" + gen.scaffoldKey() + ".currentState?.isDrawerOpen ?? false)" : "false";
            case "fabIcon": {
                String path = gen.imageAsset(p.get(0));
                String f = path == null ? null : gen.fabField("Icon");
                return f == null ? null : f + " = " + FlutterGenerator.str(path) + ";";
            }
            case "fabSize": {
                String f = gen.fabField("Mini");
                return f == null ? null : f + " = " + unquote(p.get(0)).toUpperCase(Locale.ROOT).contains("MINI") + ";";
            }
            case "fabVisibility": {
                String f = gen.fabField("Visible");
                return f == null ? null : f + " = " + !unquote(p.get(0)).trim().equalsIgnoreCase("hide") + ";";
            }
            case "setThumbResource", "setTrackResource":
                return "// " + op + ": the Switch keeps the colors of the theme (drawables aren't used by Flutter)";
            case "viewOnClick", "viewOnLongClick", "checkboxOnChecked", "onSwipeRefreshLayout": {
                ViewBean v = gen.logicView(p.isEmpty() ? "" : p.get(0));
                if (v == null) return null;
                String listener = subStack(bean.subStack1);
                if (op.equals("onSwipeRefreshLayout")) {
                    String r = gen.refreshField(v);
                    if (r == null) return null;
                    return r + "OnRefresh = () {\n  if (!mounted) return;\n" + stateCallback(listener, "  ") + "};";
                }
                String kind = op.equals("viewOnClick") ? "OnClick" : op.equals("viewOnLongClick") ? "OnLongClick" : "OnChecked";
                if (kind.equals("OnChecked") && !FlutterGenerator.isCheckable(v)) return null;
                String f = gen.listenerField(v, kind);
                if (f == null) return null;
                return f + " = (" + (kind.equals("OnChecked") ? "isChecked" : "") + ") {\n  if (!mounted) return;\n"
                        + stateCallback(listener, "  ") + "};";
            }
            case "checkboxIsChecked":
                return "isChecked";

            /* ---------------- bitmap files (package:image) */
            case "resizeBitmapFileRetainRatio", "resizeBitmapFileToSquare", "resizeBitmapFileWithRoundedBorder", "rotateBitmapFile",
                 "setBitmapFileBrightness", "setBitmapFileContrast", "resizeBitmapFileToCircle", "cropBitmapFileFromCenter",
                 "scaleBitmapFile", "skewBitmapFile", "setBitmapFileColorFilter": {
                if (p.size() < 2 || p.get(0).equals("''") || p.get(1).equals("''")) return "";
                gen.useHelper("bitmap");
                String method = switch (op) {
                    case "resizeBitmapFileRetainRatio" -> "resizeRetainRatio";
                    case "resizeBitmapFileToSquare" -> "resizeToSquare";
                    case "resizeBitmapFileWithRoundedBorder" -> "roundedBorder";
                    case "rotateBitmapFile" -> "rotate";
                    case "setBitmapFileBrightness" -> "brightness";
                    case "setBitmapFileContrast" -> "contrast";
                    case "resizeBitmapFileToCircle" -> "resizeToCircle";
                    case "cropBitmapFileFromCenter" -> "cropFromCenter";
                    case "scaleBitmapFile" -> "scale";
                    case "skewBitmapFile" -> "skew";
                    default -> "colorFilter";
                };
                List<String> args = new ArrayList<>(List.of(p.get(0), p.get(1)));
                switch (op) {
                    case "resizeBitmapFileToCircle" -> {
                    }
                    case "cropBitmapFileFromCenter" -> {
                        args.add(p.get(3));
                        args.add(p.get(2));
                    }
                    case "scaleBitmapFile", "skewBitmapFile" -> {
                        args.add(p.get(2));
                        args.add(p.get(3));
                    }
                    case "setBitmapFileColorFilter" -> {
                        String color = FlutterGenerator.colorExpr(p.get(2));
                        args.add(color != null ? color : "Color(" + toInt(p.get(2)) + ")");
                    }
                    default -> args.add(p.get(2));
                }
                return "BitmapUtil." + method + "(" + String.join(", ", args) + ");";
            }
            case "getJpegRotate":
                if (p.get(0).equals("''")) return "0";
                gen.useHelper("bitmap");
                return "BitmapUtil.jpegRotate(" + p.get(0) + ")";

            /* ---------------- more blocks of Sketchware Pro */
            case "customToast", "customToastWithIcon": {
                String textColor = FlutterGenerator.colorExpr(p.get(1));
                String bgColor = FlutterGenerator.colorExpr(p.get(3));
                String text = "Text(" + p.get(0) + ", style: TextStyle(" + (textColor == null ? "" : "color: " + textColor + ", ")
                        + "fontSize: " + toDouble(p.get(2)) + "))";
                String icon = op.equals("customToastWithIcon") && p.size() > 6 ? gen.imageAsset(p.get(6)) : null;
                String content = icon == null ? text
                        : "Row(children: [Image.asset(" + FlutterGenerator.str(icon) + ", width: 24, height: 24), "
                        + "const SizedBox(width: 8), Flexible(child: " + text + ")])";
                return "ScaffoldMessenger.of(context).showSnackBar(SnackBar(\n"
                        + "  content: " + content + ",\n"
                        + (bgColor == null ? "" : "  backgroundColor: " + bgColor + ",\n")
                        + "  behavior: SnackBarBehavior.floating,\n"
                        + "  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(" + toDouble(p.get(4)) + ")),\n"
                        + "));";
            }
            case "html":
                return recv(p.get(0)) + ".replaceAll(RegExp(r'<br\\s*/?>', caseSensitive: false), '\\n')"
                        + ".replaceAll(RegExp(r'<[^>]*>'), '').replaceAll('&nbsp;', ' ').replaceAll('&lt;', '<')"
                        + ".replaceAll('&gt;', '>').replaceAll('&quot;', '\"').replaceAll('&amp;', '&')";
            case "notifyDataSetChanged", "refreshingList", "ViewPagerNotifyOnDtatChange":
                /* the blocks run in setState: the widgets are rebuilt with the new data */
                return "";
            case "returnMap", "returnListStr", "returnListMap":
                return "return " + var(p.get(0)) + ";";
            case "asdBoolean", "asdNumber", "asdString": {
                /* code typed in the block: kept when it is also valid Dart (names, numbers, operators, strings) */
                String raw = bean.parameters == null || bean.parameters.isEmpty() || bean.parameters.get(0) == null
                        ? "" : bean.parameters.get(0).trim();
                if (raw.isEmpty()) return null;
                if (!raw.matches("[\\w\\s.+\\-*/%<>=!&|?:()\"']*")) return null;
                /* every name must be a variable of the screen (string literals aside) */
                Matcher names = Pattern.compile("[A-Za-z_]\\w*").matcher(raw.replaceAll("\"[^\"]*\"|'[^']*'", "''"));
                while (names.find()) {
                    String name = names.group();
                    if (!name.equals("true") && !name.equals("false") && !gen.isDeclared(name)) return null;
                }
                return raw.contains(" ") ? "(" + raw + ")" : raw;
            }
            case "LightStatusBar":
                gen.useImport("services");
                return "SystemChrome.setSystemUIOverlayStyle(const SystemUiOverlayStyle(\n"
                        + "  statusBarColor: Colors.white,\n  statusBarIconBrightness: Brightness.dark,\n"
                        + "  statusBarBrightness: Brightness.light,\n));";
            case "changeStatebarColour": {
                String color = FlutterGenerator.colorExpr(p.get(p.size() - 1));
                if (color == null) return null;
                gen.useImport("services");
                return "SystemChrome.setSystemUIOverlayStyle(SystemUiOverlayStyle(statusBarColor: " + color + "));";
            }

            /* ---------------- BluetoothConnect */
            case "bluetoothConnectIsBluetoothEnabled", "bluetoothConnectIsBluetoothActivated", "bluetoothConnectGetRandomUuid",
                 "bluetoothConnectActivateBluetooth", "bluetoothConnectGetPairedDevices", "bluetoothConnectReadyConnection",
                 "bluetoothConnectReadyConnectionToUuid", "bluetoothConnectStartConnection",
                 "bluetoothConnectStartConnectionToUuid", "bluetoothConnectStopConnection", "bluetoothConnectSendData": {
                String bt = gen.bluetoothVar(p.get(0));
                if (bt == null) return null;
                return switch (op) {
                    case "bluetoothConnectIsBluetoothEnabled" -> bt + ".isBluetoothEnabled";
                    case "bluetoothConnectIsBluetoothActivated" -> bt + ".isBluetoothActivated";
                    case "bluetoothConnectGetRandomUuid" -> bt + ".getRandomUuid()";
                    case "bluetoothConnectActivateBluetooth" -> bt + ".activateBluetooth();";
                    case "bluetoothConnectGetPairedDevices" -> bt + ".getPairedDevices(" + var(p.get(1)) + ");";
                    case "bluetoothConnectReadyConnection" -> bt + ".readyConnection(" + p.get(1) + ");";
                    case "bluetoothConnectReadyConnectionToUuid" -> bt + ".readyConnection(" + p.get(2) + ", " + p.get(1) + ");";
                    case "bluetoothConnectStartConnection" -> bt + ".startConnection(" + p.get(1) + ", " + p.get(2) + ");";
                    case "bluetoothConnectStartConnectionToUuid" ->
                            bt + ".startConnection(" + p.get(2) + ", " + p.get(3) + ", " + p.get(1) + ");";
                    case "bluetoothConnectStopConnection" -> bt + ".stopConnection(" + p.get(1) + ");";
                    default -> bt + ".sendData(" + p.get(1) + ", " + p.get(2) + ");";
                };
            }

            /* ---------------- MapView (google_maps_flutter) */
            case "mapViewSetMapType", "mapViewMoveCamera", "mapViewZoomTo", "mapViewZoomIn", "mapViewZoomOut", "mapViewAddMarker",
                 "mapViewSetMarkerInfo", "mapViewSetMarkerPosition", "mapViewSetMarkerColor", "mapViewSetMarkerIcon",
                 "mapViewSetMarkerVisible": {
                ViewBean v = gen.logicView(p.get(0));
                String m = v == null ? null : gen.mapField(v);
                if (m == null) return null;
                return switch (op) {
                    case "mapViewSetMapType" -> m + "MapType = " + FlutterGenerator.mapType(p.get(1)) + ";";
                    case "mapViewMoveCamera" -> m + "Map?.moveCamera(CameraUpdate.newLatLng(LatLng(" + toDouble(p.get(1)) + ", "
                            + toDouble(p.get(2)) + ")));";
                    case "mapViewZoomTo" -> m + "Map?.moveCamera(CameraUpdate.zoomTo(" + toDouble(p.get(1)) + "));";
                    case "mapViewZoomIn" -> m + "Map?.moveCamera(CameraUpdate.zoomIn());";
                    case "mapViewZoomOut" -> m + "Map?.moveCamera(CameraUpdate.zoomOut());";
                    case "mapViewAddMarker" -> m + "AddMarker(" + p.get(1) + ", " + toDouble(p.get(2)) + ", " + toDouble(p.get(3)) + ");";
                    case "mapViewSetMarkerInfo" -> m + "Marker(" + p.get(1) + ", (mk) => mk.copyWith(infoWindowParam: InfoWindow(title: "
                            + p.get(2) + ", snippet: " + p.get(3) + ")));";
                    case "mapViewSetMarkerPosition" -> m + "Marker(" + p.get(1) + ", (mk) => mk.copyWith(positionParam: LatLng("
                            + toDouble(p.get(2)) + ", " + toDouble(p.get(3)) + ")));";
                    case "mapViewSetMarkerColor" -> m + "Marker(" + p.get(1) + ", (mk) => mk.copyWith(iconParam: "
                            + "BitmapDescriptor.defaultMarkerWithHue(" + FlutterGenerator.markerHue(p.get(2)) + "), alphaParam: "
                            + toDouble(p.get(3)) + "));";
                    case "mapViewSetMarkerIcon" -> {
                        String asset = gen.imageAsset(p.get(2));
                        yield asset == null ? null : m + "Marker(" + p.get(1) + ", (mk) => mk.copyWith(iconParam: AssetMapBitmap("
                                + FlutterGenerator.str(asset) + ", width: 48)));";
                    }
                    default -> m + "Marker(" + p.get(1) + ", (mk) => mk.copyWith(visibleParam: " + p.get(2) + "));";
                };
            }

            /* ---------------- LottieAnimation, CodeView, BadgeView, WaveSideBar, PatternLockView, YoutubePlayer, OTPView,
             *                  SignInButton */
            case "lottieSetAnimationFromAsset", "lottieSetAnimationFromJson", "lottieSetAnimationFromUrl", "lottieSetRepeatCount",
                 "lottieSetSpeed": {
                ViewBean v = gen.logicView(p.get(0));
                String l = v == null ? null : gen.lottieField(v);
                if (l == null) return null;
                return switch (op) {
                    case "lottieSetAnimationFromAsset" -> l + "Lottie = " + assetPath(p.get(1)) + ";";
                    case "lottieSetAnimationFromJson", "lottieSetAnimationFromUrl" -> l + "Lottie = " + p.get(1) + ";";
                    case "lottieSetRepeatCount" -> l + "LottieRepeat = " + toInt(p.get(1)) + ";";
                    default -> l + "LottieSpeed = " + toDouble(p.get(1)) + ";";
                };
            }
            case "codeviewSetCode", "codeviewSetTheme", "codeviewSetLanguage", "codeviewApply": {
                ViewBean v = gen.logicView(p.get(0));
                String c = v == null ? null : gen.codeViewField(v);
                if (c == null) return null;
                return switch (op) {
                    case "codeviewSetCode" -> c + "Code = " + p.get(1) + ";";
                    case "codeviewSetTheme" -> c + "CodeTheme = " + FlutterGenerator.codeViewTheme(p.get(1)) + ";";
                    case "codeviewSetLanguage" -> c + "CodeLanguage = " + FlutterGenerator.codeViewLanguage(p.get(1)) + ";";
                    /* the view is rebuilt with the new code (setState of the event) */
                    default -> "";
                };
            }
            case "getBadgeCount", "setBadgeNumber", "setBadgeString", "setBadgeBackground", "setBadgeTextColor",
                 "setBadgeTextSize": {
                ViewBean v = gen.logicView(p.get(0));
                String b = v == null ? null : gen.badgeField(v);
                if (b == null) return null;
                switch (op) {
                    case "getBadgeCount":
                        return "(int.tryParse(" + b + "Badge) ?? 0)";
                    case "setBadgeNumber":
                        return b + "Badge = '${" + toInt(p.get(1)) + "}';";
                    case "setBadgeString":
                        return b + "Badge = " + p.get(1) + ";";
                    case "setBadgeTextSize":
                        return b + "BadgeTextSize = " + toDouble(p.get(1)) + ";";
                    default: {
                        String color = FlutterGenerator.colorExpr(p.get(1));
                        if (color == null) return null;
                        return b + (op.equals("setBadgeBackground") ? "BadgeBg" : "BadgeTextColor") + " = " + color + ";";
                    }
                }
            }
            case "setCustomLetter": {
                ViewBean v = gen.logicView(p.get(0));
                String sb = v == null ? null : gen.sideBarField(v);
                if (sb == null) return null;
                String letters = letterList(p.get(1));
                return letters == null ? null : sb + "Letters = " + letters + ";";
            }
            case "patternToString", "patternToMD5", "patternToSha1": {
                ViewBean v = gen.logicView(p.get(0));
                if (v == null || v.type != FlutterGenerator.PATTERNLOCK) return null;
                gen.useHelper(op.equals("patternToString") ? "pattern" : "patternHash");
                String fn = op.equals("patternToString") ? "sketchPatternString" : op.equals("patternToMD5") ? "sketchPatternMd5"
                        : "sketchPatternSha1";
                return fn + "(" + var(p.get(1)) + ")";
            }
            case "patternSetDotCount", "patternSetNormalStateColor", "patternSetCorrectStateColor", "patternSetWrongStateColor",
                 "patternSetViewMode", "patternLockClear": {
                ViewBean v = gen.logicView(p.get(0));
                String kind = switch (op) {
                    case "patternSetDotCount" -> "dots";
                    case "patternSetViewMode" -> "mode";
                    case "patternLockClear" -> "clear";
                    default -> "colors";
                };
                String pl = v == null ? null : gen.patternField(v, kind);
                if (pl == null) return null;
                switch (op) {
                    case "patternSetDotCount":
                        return pl + "PatternDots = " + toInt(p.get(1)) + ";";
                    case "patternSetViewMode": {
                        String mode = unquote(p.get(1)).replace("PatternLockView.PatternViewMode.", "").trim().toUpperCase(Locale.ROOT);
                        if (!mode.equals("CORRECT") && !mode.equals("WRONG")) mode = "AUTO_DRAW";
                        return pl + "PatternMode = '" + mode + "';";
                    }
                    case "patternLockClear":
                        return pl + "PatternClear++;";
                    default: {
                        String color = FlutterGenerator.colorExpr(p.get(1));
                        if (color == null) return null;
                        String field = op.equals("patternSetNormalStateColor") ? "PatternNormal"
                                : op.equals("patternSetCorrectStateColor") ? "PatternCorrect" : "PatternWrong";
                        return pl + field + " = " + color + ";";
                    }
                }
            }
            case "YTPVLifecycle": {
                ViewBean v = gen.logicView(p.get(0));
                /* the player follows the lifecycle of the screen by itself */
                return v == null || gen.youtubeField(v) == null ? null : "";
            }
            case "YTPVSetListener", "YTPVSetListenerAutoplay": {
                ViewBean v = gen.logicView(p.get(0));
                String y = v == null ? null : gen.youtubeField(v);
                if (y == null) return null;
                String ready = subStack(bean.subStack1);
                return y + "." + (op.equals("YTPVSetListener") ? "cueVideoById" : "loadVideoById") + "(videoId: sketchYoutubeId("
                        + p.get(1) + "));" + (ready.isEmpty() ? "" : "\n" + ready);
            }
            case "otpViewSetFieldCount", "otpViewSetOTPText", "otpViewGetOTPText", "otpViewSetOTPListener": {
                ViewBean v = gen.logicView(p.get(0));
                if (v == null || v.type != FlutterGenerator.OTP) return null;
                switch (op) {
                    case "otpViewSetFieldCount": {
                        String count = gen.otpField(v, false);
                        return count == null ? null : count + " = " + toInt(p.get(1)) + ";";
                    }
                    case "otpViewSetOTPText":
                        return widget("setText", p);
                    case "otpViewGetOTPText":
                        return widget("getText", p);
                    default: {
                        String listener = gen.otpField(v, true);
                        if (listener == null) return null;
                        String entered = subStack(bean.subStack1);
                        return listener + " = (otp) {\n"
                                + "  if (!mounted) return;\n"
                                + stateCallback(entered, "  ")
                                + "};";
                    }
                }
            }
            case "signInButtonSetColorScheme", "signInButtonSetSize": {
                ViewBean v = gen.logicView(p.get(0));
                String sb = v == null ? null : gen.signInButtonField(v);
                if (sb == null) return null;
                String value = unquote(p.get(1)).replace("SignInButton.", "").trim().toUpperCase(Locale.ROOT);
                if (op.equals("signInButtonSetColorScheme")) return sb + "SignInDark = " + value.equals("COLOR_DARK") + ";";
                return sb + "SignInSize = " + (value.equals("SIZE_ICON_ONLY") ? 0 : value.equals("SIZE_WIDE") ? 2 : 1) + ";";
            }

            /* ---------------- widgets */
            case "setText", "getText", "setEnable", "getEnable", "setVisible", "setChecked", "getChecked",
                 "seekBarSetProgress", "seekBarGetProgress", "seekBarSetMax", "seekBarGetMax", "setHint",
                 "setBgColor", "setTextColor", "setImage", "setAlpha", "getAlpha", "setRotate", "getRotate",
                 "listSetData", "listSetCustomViewData", "recyclerSetCustomViewData", "gridSetCustomViewData",
                 "listRefresh", "spnSetData", "spnRefresh", "spnSetSelection", "spnGetSelection",
                 "webViewLoadUrl", "webViewGetUrl", "webViewSetCacheMode", "webViewCanGoBack", "webViewCanGoForward",
                 "webViewGoBack", "webViewGoForward", "webViewClearCache", "webViewClearHistory", "webViewStopLoading",
                 "webViewZoomIn", "webViewZoomOut",
                 "setTextSize", "setGravity", "setClickable", "setScaleX", "setScaleY", "setTranslationX", "setTranslationY",
                 "getScaleX", "getScaleY", "getTranslationX", "getTranslationY", "getWidth", "getHeight", "performClick",
                 "requestFocus", "setHintTextColor", "setElevation", "setImageUrl", "setImageFilePath", "setColorFilter",
                 "setBgResource", "setTypeface", "listSmoothScrollTo", "listViewSetSelection", "setCardBackgroundColor",
                 "setCardRadius", "progressBarSetIndeterminate", "EditTextSelectAll", "EditTextSetSelection",
                 "EditTextShowError", "EditTextSetMaxLines", "EditTextSingleLine", "EdittextGetselectionStart",
                 "EdittextGetselectionEnd",
                 "getLocationX", "getLocationY", "calendarViewGetDate", "calendarViewSetDate", "calendarViewSetMinDate",
                 "calnedarViewSetMaxDate", "listGetCheckedCount", "listGetCheckedPosition", "listGetCheckedPositions",
                 "listSetItemChecked", "spnSetCustomViewData", "pagerSetCustomViewData", "setRefreshing", "pagerSetCurrentItem",
                 "pagerGetCurrentItem", "getRating", "setRating", "setNumStars", "setStepSize", "videoviewSetVideoUri",
                 "videoviewStart", "videoviewPause", "videoviewStop", "videoviewIsPlaying", "videoviewCanPause",
                 "videoviewCanSeekForward", "videoviewCanSeekBackward", "videoviewGetDuration", "videoviewGetCurrentPosition",
                 "setCornerRadiusView", "setStrokeView", "setRadiusAndStrokeView", "setGradientBackground", "setCardElevation",
                 "setPreventCornerOverlap", "setUseCompatPadding", "tilSetError", "tilSetErrorEnabled", "EditTextLines",
                 "gridSetNumColumns", "recyclerSmoothScrollToPosition", "removeView", "removeViews", "setImageIdentifier",
                 "setImageCustomRes", "setBgDrawable", "recyclerSetLayoutManager", "recyclerSetHasFixedSize":
                return widget(op, p);
            default:
                return extraBlock(op, p, bean);
        }
    }

    /**
     * The code of a custom block whose language is Dart: like Java blocks, its code is a format string with the
     * parameters, then the blocks inside its first and second slot. Null if it isn't a Dart custom block.
     */
    private String customDartBlock(String op, List<String> p, BlockBean bean) {
        mod.hey.studios.editor.manage.block.ExtraBlockInfo info;
        try {
            info = mod.hey.studios.editor.manage.block.v2.BlockLoader.getBlockInfo(op);
        } catch (Throwable e) {
            return null;
        }
        if (info == null || info.isMissing) return null;
        // Sketchware Arena: a Java / Kotlin block with a saved Dart translation works in Flutter projects too
        if (!"dart".equals(info.getLanguage()) && info.getTranslatedCode("dart") == null) return null;
        String code = info.codeFor("dart");
        if (code == null || code.trim().isEmpty()) return "";
        List<Object> args = new ArrayList<>(p);
        args.add(bean.subStack1 >= 0 ? subStack(bean.subStack1) : " ");
        args.add(bean.subStack2 >= 0 ? subStack(bean.subStack2) : " ");
        try {
            return String.format(code, args.toArray());
        } catch (Exception e) {
            return "/* Failed to resolve Custom Block's code: " + e + " */";
        }
    }

    /** Comment for a block that only changes something Flutter doesn't have (it is ignored). */
    private static String ignored(String op, String why) {
        return "// " + op + ": " + why;
    }

    /** Android constants of the scroll states (AbsListView / RecyclerView / ViewPager): 0 idle, 1 dragging, 2 settling. */
    private static String scrollState(String constant) {
        String c = unquote(constant).toUpperCase(Locale.ROOT);
        if (c.contains("TOUCH") || c.contains("DRAG")) return "1";
        if (c.contains("FLING") || c.contains("SETTL")) return "2";
        return "0";
    }

    /**
     * The blocks of the block manager extras (BlocksHandler, ExtraBlocks, ExtraPaletteBlock) that aren't in the main
     * switch; null if not supported.
     */
    private String extraBlock(String op, List<String> p, BlockBean bean) {
        switch (op) {
            /* ---- command blocks / Java-only blocks */
            case "CommandBlockJava", "CommandBlockXML", "setRecyclerViewLayoutParams", "menuAddMenuItem":
                return "";
            case "customImport", "customImport2":
                return ignored(op, "Java imports aren't used in Dart (" + unquote(p.isEmpty() ? "" : p.get(0)).replace("\n", " ") + ")");
            case "intentSetType":
                return ignored(op, "the screens of Flutter have no MIME type");
            case "returnTitle":
                return "return " + p.get(0) + ";";

            /* ---- FragmentAdapter (onFragmentAdded): the page of the position is a screen of the project */
            case "returnFragment": {
                FlutterGenerator.Screen screen = gen.screenOf(p.get(0));
                return screen == null ? "return const SizedBox.shrink(); // " + unquote(p.get(0))
                        : "return const " + screen.className + "();";
            }
            case "returnView":
                return "return null; // the view " + unquote(p.get(0)) + " is a widget of the designer";

            /* ---- Permission / custom variable / initializer command blocks */
            case "addPermission", "removePermission":
                gen.permission(p.isEmpty() ? "" : p.get(0), op.equals("addPermission"));
                return "";
            case "addCustomVariable": {
                String declaration = bean.parameters == null || bean.parameters.isEmpty() || bean.parameters.get(0) == null
                        ? "" : bean.parameters.get(0);
                return gen.customVariable(declaration);
            }
            case "addInitializer": {
                String source = bean.parameters == null || bean.parameters.isEmpty() || bean.parameters.get(0) == null
                        ? "" : bean.parameters.get(0);
                if (source.trim().isEmpty()) return "";
                JavaSnippetConverter java = new JavaSnippetConverter(gen);
                String dart = java.convert(source);
                if (dart != null) {
                    unsupported += java.unconverted;
                    return dart;
                }
                unsupported++;
                return "// TODO: Java code (add initializer), write it in Dart:\n"
                        + FlutterGenerator.indent(source.replace("\r", ""), "// ");
            }

            /* ---- network / apps / services */
            case "isConnected":
                gen.useHelper("connectivity");
                return "sketchIsConnected()";
            case "launchApp":
                gen.useHelper("appChannel");
                return gen.intentField(p.get(0), "Package") + " = " + p.get(1) + ";";
            case "startService", "stopService":
                return ignored(op, "the Android service " + unquote(p.get(0)) + " is Java code (a Flutter app has no services)");
            case "sendBroadcast":
                return ignored(op, "Android broadcasts aren't used in Flutter");

            /* ---- Menu get menu from file (onCreateOptionsMenu) */
            case "menuInflater":
                return gen.inflateMenu(unquote(p.get(0)));

            /* ---- assets: InputStream getFileFromAsset / InputStream to String */
            case "getAssetFile": {
                gen.useHelper("assetTexts");
                String name = var(p.get(0));
                String value = "sketchAssetText(" + p.get(1) + ")";
                return gen.isDeclared(name) ? name + " = " + value + ";" : "var " + name + " = " + value + ";";
            }
            case "copyAssetFile": {
                gen.useHelper("assetTexts");
                String name = var(p.get(0));
                return gen.isDeclared(name) ? "(" + name + " ?? '').toString()" : name;
            }

            /* ---- CropImageView (the result goes to onActivityResult like Android's crop action) */
            case "imageCrop": {
                gen.useHelper("imageCrop");
                String crop = "sketchCropImage(" + p.get(0) + ")";
                if (!gen.hasActivityEvent("onActivityResult")) return crop + ";";
                return crop + ".then((croppedPath) {\n"
                        + "  if (mounted) onActivityResult(" + toInt(p.get(1)) + ", croppedPath.isEmpty ? 0 : -1, {'path': croppedPath});\n"
                        + "});";
            }

            /* ---- scroll state constants (onScrollChanged / onRecyclerScrollChanged / onPageChanged) */
            case "listscrollparam", "recyclerscrollparam", "pagerscrollparam":
                return scrollState(p.isEmpty() ? "" : p.get(0));

            /* ---- options menu (onCreateOptionsMenu): the items of the AppBar menu */
            case "submenuAddItem":
                return gen.optionsMenuField() + ".add((id: " + toInt(p.get(1)) + ", title: " + p.get(2) + "));";
            case "menuAddSubmenu": {
                /* the items of the submenu are added to the menu */
                gen.optionsMenuField();
                String items = subStack(bean.subStack1);
                return "// submenu " + unquote(p.size() > 1 ? p.get(1) : "").replace("\n", " ") + (items.isEmpty() ? "" : "\n" + items);
            }
            case "menuFindItem":
                gen.optionsMenuField();
                return toInt(p.get(0));
            case "menuItemSetEnabled", "menuItemSetVisible": {
                String set = gen.optionsMenuStateField(op.equals("menuItemSetEnabled") ? "Disabled" : "Hidden");
                String item = toInt(p.get(0));
                return "if (" + p.get(1) + ") {\n  " + set + ".remove(" + item + ");\n} else {\n  " + set + ".add(" + item + ");\n}";
            }

            /* ---- File (custom variable of type File) */
            case "fileCanExecute", "fileCanRead", "fileCanWrite", "fileGetName", "fileGetParent", "fileGetPath", "fileIsHidden": {
                gen.useHelper("sketchFile");
                String f = "sketchFile(" + p.get(0) + ")";
                return switch (op) {
                    case "fileCanExecute" -> "sketchFileMode(" + p.get(0) + ", 0x49)";
                    case "fileCanRead" -> "sketchFileMode(" + p.get(0) + ", 0x124)";
                    case "fileCanWrite" -> "sketchFileMode(" + p.get(0) + ", 0x92)";
                    case "fileGetName" -> f + ".uri.pathSegments.lastWhere((segment) => segment.isNotEmpty, orElse: () => '')";
                    case "fileGetParent" -> f + ".parent.path";
                    case "fileGetPath" -> f + ".path";
                    default -> f + ".uri.pathSegments.lastWhere((segment) => segment.isNotEmpty, orElse: () => '').startsWith('.')";
                };
            }
            case "fileContainsData":
                gen.useHelper("prefs");
                return "sketchPrefs.containsKey(" + gen.prefsFile(p.get(0)) + " + '/' + " + p.get(1) + ")";
            case "fileutilcopydir":
                gen.useHelper("fileUtil");
                return "FileUtil.copyDir(" + p.get(0) + ", " + p.get(1) + ");";

            /* ---- Intent */
            case "intentHasExtra":
                return gen.hasExtraMethod() + "(" + p.get(0) + ")";
            case "intentRemoveExtra":
                return gen.intentField(p.get(0), "Extras") + ".remove(" + p.get(1) + ");";

            /* ---- Dialog */
            case "Dialog SetIcon": {
                String path = gen.imageAsset(p.get(1));
                if (path == null) return null;
                return gen.dialogIconField(p.get(0)) + " = " + FlutterGenerator.str(path) + ";";
            }

            /* ---- AsyncTask: onPreExecute → doInBackground → onPostExecute */
            case "AsyncTaskExecute":
                return gen.asyncTaskExecute(p.get(0), p.get(1));
            case "AsyncTaskPublishProgress":
                return gen.asyncTaskProgress(toInt(p.get(0)));
            default:
                break;
        }
        /* Sketchware Arena: custom blocks of the Block Manager that have Dart code */
        String custom = customDartBlock(op, p, bean);
        if (custom != null) return custom;
        /* blocks of a view */
        ViewBean v = p.isEmpty() ? null : gen.logicView(p.get(0));
        if (v == null) return null;
        return extraViewBlock(op, p, v, bean);
    }

    private String extraViewBlock(String op, List<String> p, ViewBean v, BlockBean bean) {
        String id = FlutterGenerator.ident(v.id);
        switch (op) {
            /* ---- addView: the view (removed by removeView) is shown again; the designer places it */
            case "addView", "addViews": {
                ViewBean child = gen.logicView(p.get(1));
                return child == null ? null : gen.visibilityField(child) + " = 'VISIBLE';";
            }
            /* ---- ListView header / footer: the view of the designer is shown / hidden with the list */
            case "ListViewAddHeader", "ListViewAddFooter", "listViewRemoveHeader", "listViewRemoveFooter": {
                ViewBean child = gen.logicView(p.get(1));
                if (child == null) return null;
                return gen.visibilityField(child) + " = " + (op.startsWith("ListViewAdd") ? "'VISIBLE'" : "'GONE'") + ";";
            }
            /* ---- background setColorFilter: the background gets the color */
            case "setColorFilterView": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                if (color == null) return null;
                String mode = unquote(p.size() > 2 ? p.get(2) : "").toUpperCase(Locale.ROOT).replace("PORTERDUFF.MODE.", "");
                if (mode.equals("DST")) return ignored(op, "PorterDuff.Mode.DST keeps the background");
                return gen.bgColorField(v) + " = " + (mode.equals("CLEAR") ? "Colors.transparent" : color) + ";";
            }
            /* ---- ViewPager setFragmentAdapter: the pages are the screens of the adapter's onFragmentAdded */
            case "pagerSetFragmentAdapter": {
                String count = gen.fragmentAdapter(v, unquote(p.get(1)));
                return count == null ? null : count + " = " + toInt(p.get(2)) + ";";
            }
            case "viewOnTouch": {
                String f = gen.listenerField(v, "OnTouch");
                if (f == null) return null;
                return f + " = () {\n  if (!mounted) return;\n" + stateCallback(subStack(bean.subStack1), "  ") + "};";
            }
            case "checkViewVisibility": {
                String value = unquote(p.get(1)).toUpperCase(Locale.ROOT).replace("VIEW.", "");
                if (!(value.equals("VISIBLE") || value.equals("INVISIBLE") || value.equals("GONE"))) return null;
                return "(" + gen.visibilityField(v) + " == " + FlutterGenerator.str(value) + ")";
            }
            case "webviewGetProgress": {
                String f = gen.webProgressField(v);
                return f;
            }
            case "EditTextdiableSuggestion": {
                if (!FlutterGenerator.isTextInput(v) || gen.inItem()) return null;
                return gen.suggestionsField(v) + " = false;";
            }

            /* ---- ListView / GridView / RecyclerView */
            case "getLastVisiblePosition": {
                String s = gen.scrollController(v);
                String data = gen.listDataField(v);
                if (s == null || data == null) return null;
                gen.useHelper("visibleItems");
                return "(" + s + ".hasClients ? sketchLastVisible(" + s + ".position, " + data + ".length) : -1)";
            }
            case "recyclerScrollToPositionWithOffset": {
                String s = gen.scrollController(v);
                if (s == null) return null;
                return "if (" + s + ".hasClients) {\n  " + s + ".jumpTo((" + recv(p.get(1)) + " * 56.0 - " + recv(p.get(2))
                        + " / MediaQuery.of(context).devicePixelRatio).clamp(0.0, " + s + ".position.maxScrollExtent));\n}";
            }
            case "recyclerSetLayoutManagerHorizontal": {
                String f = gen.horizontalField(v);
                return f == null ? null : f + " = true;";
            }
            case "gridSetVerticalSpacing", "gridSetHorizontalSpacing": {
                String f = gen.gridSpacingField(v, op.equals("gridSetVerticalSpacing"));
                return f == null ? null : f + " = " + toDouble(p.get(1)) + ";";
            }
            case "gridSetColumnWidth", "gridSetStretchMode", "listSetSelector", "listSetTranscriptMode", "listSetStackFromBottom":
                return ignored(op, "the Flutter list keeps its default layout");

            /* ---- TimePicker */
            case "timepickerSetIs24Hour": {
                String f = gen.time24Field(v);
                return f == null ? null : f + " = " + p.get(1) + ";";
            }
            case "timepickerSetCurrentHour", "timepickerSetHour", "timepickerSetCurrentMinute", "timepickerSetMinute": {
                String t = gen.timePickerField(v);
                if (t == null) return null;
                String part = op.endsWith("Hour") ? "hour" : "minute";
                return t + " = " + t + ".replacing(" + part + ": " + toInt(p.get(1)) + ");";
            }

            /* ---- AutoCompleteTextView / MultiAutoCompleteTextView */
            case "autoComSetData", "multiAutoComSetData": {
                String f = gen.autoDataField(v);
                return f == null ? null : f + " = List<String>.from(" + var(p.get(1)) + ");";
            }
            case "setThreshold": {
                String f = gen.thresholdField(v);
                return f == null ? null : f + " = " + toInt(p.get(1)) + ";";
            }
            case "setTokenizer":
                /* the MultiAutoCompleteTextView of Flutter always separates the values with commas */
                return v.type == FlutterGenerator.MULTIAUTOCOMPLETE ? "" : null;

            /* ---- TabLayout */
            case "addTab": {
                String f = gen.tabsField(v);
                return f == null ? null : f + ".add(" + p.get(1) + ");";
            }
            case "setupWithViewPager": {
                ViewBean pager = gen.logicView(p.get(1));
                String link = pager == null ? null : gen.linkTabs(v, pager);
                return link == null ? null : "";
            }
            case "setTabTextColors": {
                String normal = FlutterGenerator.colorExpr(p.get(1)), selected = FlutterGenerator.colorExpr(p.get(2));
                String f = gen.tabStyleField(v, "TextColor", "Color?");
                String g = gen.tabStyleField(v, "SelectedColor", "Color?");
                if (normal == null || selected == null || f == null) return null;
                return f + " = " + normal + ";\n" + g + " = " + selected + ";";
            }
            case "setSelectedTabIndicatorColor", "setTabRippleColor": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                String f = gen.tabStyleField(v, op.equals("setTabRippleColor") ? "Ripple" : "IndicatorColor", "Color?");
                return color == null || f == null ? null : f + " = " + color + ";";
            }
            case "setSelectedTabIndicatorHeight": {
                String f = gen.tabStyleField(v, "IndicatorHeight", "double?");
                return f == null ? null : f + " = " + toDouble(p.get(1)) + ";";
            }
            case "setInlineLabel":
                return v.type == FlutterGenerator.TABLAYOUT ? ignored(op, "the tabs of Flutter have their label under the icon") : null;

            /* ---- BottomNavigationView */
            case "bottomMenuAddItem": {
                String f = gen.navItemsField(v);
                if (f == null) return null;
                String icon = gen.imageAsset(p.size() > 3 ? p.get(3) : "");
                return f + ".add((id: " + toInt(p.get(1)) + ", title: " + p.get(2) + ", icon: "
                        + FlutterGenerator.str(icon == null ? "" : icon) + "));";
            }

            /* ---- ViewPager */
            case "pagerSetOffscreenPageLimit", "pagerGetOffscreenPageLimit": {
                if (v.type != FlutterGenerator.VIEWPAGER) return null;
                String f = gen.offscreenField(v);
                if (f == null) return null;
                /* PageView builds the pages next to the visible one itself */
                return op.equals("pagerGetOffscreenPageLimit") ? f : f + " = " + toInt(p.get(1)) + ";";
            }

            /* ---- BubbleLayout */
            case "setBubbleColor": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                return color == null ? null : gen.bgColorField(v) + " = " + color + ";";
            }
            case "setBubbleStrokeColor", "setBubbleStrokeWidth", "setBubbleCornerRadius", "setBubbleArrowHeight",
                 "setBubbleArrowWidth", "setBubbleArrowPosition":
                return ignored(op, "the bubble's shape isn't drawn in Flutter (its color is the background)");

            /* ---- TextInputLayout box / counter */
            case "tilSetBoxBgColor", "tilSetBoxStrokeColor": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                String f = gen.tilField(v, op.equals("tilSetBoxBgColor") ? "Fill" : "Stroke");
                return color == null || f == null ? null : f + " = " + color + ";";
            }
            case "tilSetBoxBgMode": {
                String f = gen.tilField(v, "Mode");
                if (f == null) return null;
                String mode = unquote(p.get(1)).toUpperCase(Locale.ROOT);
                return f + " = " + (mode.contains("NONE") ? 0 : mode.contains("FILLED") ? 1 : 2) + ";";
            }
            case "tilSetBoxCornerRadii": {
                String f = gen.tilField(v, "Radii");
                if (f == null) return null;
                return f + " = BorderRadius.only(topLeft: Radius.circular(" + toDouble(p.get(1)) + "), topRight: Radius.circular("
                        + toDouble(p.get(2)) + "), bottomLeft: Radius.circular(" + toDouble(p.get(3))
                        + "), bottomRight: Radius.circular(" + toDouble(p.get(4)) + "));";
            }
            case "tilSetCounterEnabled": {
                String f = gen.tilField(v, "Counter");
                return f == null ? null : f + " = " + p.get(1) + ";";
            }
            case "tilSetCounterMaxLength", "tilGetCounterMaxLength": {
                String f = gen.tilField(v, "MaxLength");
                if (f == null) return null;
                return op.equals("tilGetCounterMaxLength") ? f : f + " = " + toInt(p.get(1)) + ";";
            }
            default:
                return null;
        }
    }

    /** Path of a file of the assets folder: 'x.json' → 'assets/x.json' */
    private static String assetPath(String name) {
        String n = name.trim();
        if (n.startsWith("'") && n.endsWith("'") && n.indexOf('\'', 1) == n.length() - 1) {
            String file = n.substring(1, n.length() - 1).replaceFirst("^/+", "");
            return FlutterGenerator.str(file.startsWith("assets/") ? file : "assets/" + file);
        }
        return "'assets/${" + n + "}'";
    }

    /** setCustomLetter: {"A", "B"} (Java array text typed in the block) → ['A', 'B'] */
    private static String letterList(String raw) {
        String t = raw.trim();
        if (t.startsWith("{") && t.endsWith("}")) t = t.substring(1, t.length() - 1);
        List<String> items = new ArrayList<>();
        Matcher m = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"|'((?:[^'\\\\]|\\\\.)*)'").matcher(t);
        while (m.find()) {
            String item = m.group(1) != null ? m.group(1) : m.group(2);
            items.add(FlutterGenerator.str(item.replace("\\\"", "\"").replace("\\'", "'")));
        }
        if (items.isEmpty()) {
            /* a list variable / expression */
            return t.isEmpty() ? null : "List<String>.from(" + t + ")";
        }
        return "[" + String.join(", ", items) + "]";
    }

    /** {@code setState(() { code });} for code that runs later (timer, dialog button). */
    private static String stateCallback(String code, String indent) {
        if (code.isEmpty()) return "";
        return indent + "setState(() {\n" + FlutterGenerator.indent(code, indent + "  ") + "\n" + indent + "});\n";
    }

    /** switch / case blocks → an if / else if chain (works for any value, not only constants) */
    private String switchBlock(BlockBean bean, String value) {
        String v = "switch" + bean.id.replaceAll("\\W", "");
        StringBuilder sb = new StringBuilder("final " + v + " = " + value + ";\n");
        String defaultBody = null;
        boolean first = true;
        BlockBean c = bean.subStack1 >= 0 ? blockMap.get(String.valueOf(bean.subStack1)) : null;
        int guard = 0;
        while (c != null && guard++ < 10000) {
            String op = c.opCode == null ? "" : c.opCode;
            if (op.equals("caseNum") || op.equals("caseStr")) {
                List<String> cp = params(c);
                sb.append(first ? "if (" : " else if (").append(v).append(" == ").append(cp.isEmpty() ? "null" : cp.get(0))
                        .append(") {\n").append(body(subStack(c.subStack1))).append("}");
                first = false;
            } else if (op.equals("defaultSwitch")) {
                defaultBody = subStack(c.subStack1);
            } else {
                String code = statement(c);
                if (!code.isEmpty()) sb.insert(0, code + "\n");
            }
            c = c.nextBlock >= 0 ? blockMap.get(String.valueOf(c.nextBlock)) : null;
        }
        if (defaultBody != null) {
            if (first) sb.append("{\n").append(body(defaultBody)).append("}");
            else sb.append(" else {\n").append(body(defaultBody)).append("}");
        } else if (first) {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    /** startActivity: opens the URI of the intent (intentSetData) or pushes its screen */
    private String startActivity(String intent) {
        String push = "Navigator.pushNamed(context, " + gen.intentField(intent, "Route") + ", arguments: "
                + gen.intentField(intent, "Extras") + ")";
        if (gen.hasActivityEvent("onActivityResult")) {
            /* onActivityResult when the screen closes: RESULT_OK (-1) if it returned data, else RESULT_CANCELED (0) */
            push += ".then((routeResult) {\n"
                    + "  if (mounted) onActivityResult(0, routeResult == null ? 0 : -1,\n"
                    + "      routeResult is Map ? Map<String, dynamic>.from(routeResult) : <String, dynamic>{});\n"
                    + "})";
        }
        push += ";";
        if (gen.launchesUri(intent)) {
            String data = gen.intentField(intent, "Data");
            push = "if (" + data + ".isNotEmpty) {\n"
                    + "  launchUrl(Uri.parse(" + data + "), mode: LaunchMode.externalApplication);\n"
                    + "} else {\n"
                    + "  " + FlutterGenerator.indentRest(push, "  ") + "\n"
                    + "}";
        }
        if (!gen.launchesApp(intent)) return push;
        /* "set app package": the Intent opens the launcher activity of that app */
        String app = gen.intentField(intent, "Package");
        return "if (" + app + ".isNotEmpty) {\n"
                + "  sketchAppChannel.invokeMethod('launchApp', {'package': " + app + "});\n"
                + "} else {\n"
                + "  " + FlutterGenerator.indentRest(push, "  ") + "\n"
                + "}";
    }

    /** Environment.DIRECTORY_* → the name of the folder */
    private static String publicDir(String constant) {
        String c = unquote(constant).replace("Environment.", "").replace("DIRECTORY_", "").toUpperCase(Locale.ROOT);
        return switch (c) {
            case "DOWNLOADS" -> "Download";
            case "DCIM" -> "DCIM";
            case "" -> "";
            default -> c.charAt(0) + c.substring(1).toLowerCase(Locale.ROOT);
        };
    }

    /** {@code bold}, {@code italic}, {@code bold|italic} → bits of the typeface field */
    private static int typefaceBits(String style) {
        String s = unquote(style).toLowerCase(Locale.ROOT);
        int bits = 0;
        if (s.contains("bold")) bits |= 1;
        if (s.contains("italic")) bits |= 2;
        return bits;
    }

    /** Blocks of views that aren't simple fields (WebView, EditText, ListView, ...); null if not handled here. */
    private String viewBlock(String op, List<String> p, ViewBean v) {
        boolean item = gen.inItem();
        switch (op) {
            /* ---- WebView */
            case "webViewLoadUrl": {
                String c = gen.webView(v);
                return c == null ? null : c + ".loadRequest(Uri.parse(" + p.get(1) + "));";
            }
            case "webViewGetUrl", "webViewCanGoBack", "webViewCanGoForward": {
                String c = gen.webViewState(v);
                if (c == null) return null;
                return c + (op.equals("webViewGetUrl") ? "Url" : op.equals("webViewCanGoBack") ? "CanGoBack" : "CanGoForward");
            }
            case "webViewGoBack":
                return gen.webView(v) == null ? null : gen.webView(v) + ".goBack();";
            case "webViewGoForward":
                return gen.webView(v) == null ? null : gen.webView(v) + ".goForward();";
            case "webViewClearCache":
                return gen.webView(v) == null ? null : gen.webView(v) + ".clearCache();";
            case "webViewSetCacheMode", "webViewClearHistory":
                /* webview_flutter manages the cache mode / history itself */
                return gen.webView(v) == null ? null : "";
            case "webViewStopLoading":
                return gen.webView(v) == null ? null : gen.webView(v) + ".runJavaScript('window.stop();');";
            case "webViewZoomIn", "webViewZoomOut": {
                String c = gen.webView(v);
                if (c == null) return null;
                String factor = op.equals("webViewZoomIn") ? "1.25" : "0.8";
                return c + ".runJavaScript(\"document.body.style.zoom = (parseFloat(document.body.style.zoom || '1') * "
                        + factor + ").toString();\");";
            }

            /* ---- EditText */
            case "EditTextSelectAll":
                if (item || !FlutterGenerator.isTextInput(v)) return null;
                return FlutterGenerator.ident(v.id) + ".selection = TextSelection(baseOffset: 0, extentOffset: "
                        + FlutterGenerator.ident(v.id) + ".text.length);";
            case "EditTextSetSelection":
                if (item || !FlutterGenerator.isTextInput(v)) return null;
                return FlutterGenerator.ident(v.id) + ".selection = TextSelection(baseOffset: " + toInt(p.get(1))
                        + ", extentOffset: " + toInt(p.get(2)) + ");";
            case "EdittextGetselectionStart", "EdittextGetselectionEnd":
                if (item || !FlutterGenerator.isTextInput(v)) return null;
                return FlutterGenerator.ident(v.id) + ".selection." + (op.endsWith("Start") ? "start" : "end");
            case "EditTextShowError": {
                String f = gen.errorField(v);
                if (f == null) return null;
                return f + " = " + (p.get(1).equals("''") ? "null" : p.get(1)) + ";";
            }
            case "EditTextSetMaxLines": {
                String f = gen.maxLinesField(v);
                return f == null ? null : f + " = " + toInt(p.get(1)) + ";";
            }
            case "EditTextSingleLine": {
                String f = gen.maxLinesField(v);
                if (f == null) return null;
                if (p.get(1).equals("true")) return f + " = 1;";
                if (p.get(1).equals("false")) return f + " = null;";
                return f + " = " + p.get(1) + " ? 1 : null;";
            }
            case "requestFocus": {
                String f = gen.focusNode(v);
                return f == null ? null : f + ".requestFocus();";
            }
            case "setHintTextColor": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                String f = gen.hintColorField(v);
                return color == null || f == null ? null : f + " = " + color + ";";
            }

            /* ---- ListView */
            case "listSmoothScrollTo", "listViewSetSelection", "recyclerSmoothScrollToPosition": {
                String s = gen.scrollController(v);
                if (s == null) return null;
                /* ListTile height (56); custom items may differ */
                String offset = recv(p.get(1)) + " * 56.0";
                return "if (" + s + ".hasClients) {\n  " + s
                        + (!op.equals("listViewSetSelection")
                        ? ".animateTo(" + offset + ", duration: const Duration(milliseconds: 300), curve: Curves.easeOut);"
                        : ".jumpTo(" + offset + ");")
                        + "\n}";
            }

            /* ---- sizes, clicks */
            case "getWidth", "getHeight": {
                if (item) return null;
                return gen.sizeOf(gen.sizeKey(v), op.equals("getWidth"));
            }
            case "performClick": {
                if (item) return null;
                String m = gen.clickMethod(v);
                return m == null ? "" : m + "();";
            }

            /* ---- text */
            case "setTextSize": {
                String f = gen.textSizeField(v);
                return f == null ? null : f + " = " + toDouble(p.get(1)) + ";";
            }
            case "setTypeface": {
                String f = gen.typefaceField(v);
                if (f == null) return null;
                String font = unquote(p.get(1));
                String code = f + " = " + typefaceBits(p.get(2)) + ";";
                if (gen.hasFont(font)) {
                    code += "\n" + gen.fontField(v, font) + " = " + FlutterGenerator.str(font) + ";";
                } else if (font.equals("default_font")) {
                    code += "\n" + gen.fontField(v, null) + " = null;";
                }
                return code;
            }
            case "setGravity": {
                String f = gen.alignField(v);
                if (f == null) return null;
                String h = unquote(p.get(2)).toUpperCase(Locale.ROOT);
                String align = h.contains("CENTER") ? "TextAlign.center"
                        : h.contains("RIGHT") || h.contains("END") ? "TextAlign.right" : "TextAlign.left";
                return f + " = " + align + ";";
            }

            /* ---- images */
            case "setImageUrl", "setImageFilePath": {
                String f = gen.imageField(v);
                if (f == null) return null;
                gen.useHelper("sketchImage");
                return f + " = " + p.get(1) + ";";
            }
            case "setColorFilter": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                String f = gen.colorFilterField(v);
                return color == null || f == null ? null : f + " = " + color + ";";
            }
            case "setBgResource": {
                String res = unquote(p.get(1));
                String path = res.equals("NONE") ? "" : gen.imageAsset(res);
                return path == null ? null : gen.bgImageField(v) + " = " + FlutterGenerator.str(path) + ";";
            }

            /* ---- view properties */
            case "setClickable":
                return gen.clickableField(v) + " = " + p.get(1) + ";";
            case "setScaleX", "setScaleY", "setTranslationX", "setTranslationY": {
                String property = Character.toLowerCase(op.charAt(3)) + op.substring(4);
                return gen.animatedField(v, property) + " = " + toDouble(p.get(1)) + ";";
            }
            case "getScaleX", "getScaleY", "getTranslationX", "getTranslationY":
                return gen.animatedField(v, Character.toLowerCase(op.charAt(3)) + op.substring(4));
            case "setElevation":
                return gen.elevationField(v) + " = " + toDouble(p.get(1)) + ";";
            case "setCardBackgroundColor": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                return color == null || !gen.isCard(v) ? null : gen.bgColorField(v) + " = " + color + ";";
            }
            case "setCardRadius": {
                String f = gen.cardRadiusField(v);
                return f == null ? null : f + " = " + toDouble(p.get(1)) + ";";
            }
            case "progressBarSetIndeterminate": {
                String f = gen.indeterminateField(v);
                return f == null ? null : f + " = " + p.get(1) + ";";
            }

            /* ---- position, CalendarView */
            case "getLocationX", "getLocationY":
                return item ? null : gen.locationOf(v, op.endsWith("X"));
            case "calendarViewGetDate": {
                String f = gen.calendarField(v, "Date");
                return f == null ? null : f + ".millisecondsSinceEpoch";
            }
            case "calendarViewSetDate", "calendarViewSetMinDate", "calnedarViewSetMaxDate": {
                String kind = op.equals("calendarViewSetDate") ? "Date" : op.equals("calendarViewSetMinDate") ? "Min" : "Max";
                String f = gen.calendarField(v, kind);
                return f == null ? null : f + " = DateTime.fromMillisecondsSinceEpoch(" + toInt(p.get(1)) + ");";
            }

            /* ---- ListView checked items, Spinner / ViewPager data */
            case "listGetCheckedCount": {
                String f = gen.checkedItemsField(v);
                return f == null ? null : f + ".length";
            }
            case "listGetCheckedPosition": {
                String f = gen.checkedItemsField(v);
                return f == null ? null : "(" + f + ".isEmpty ? -1 : " + f + ".first)";
            }
            case "listGetCheckedPositions": {
                String f = gen.checkedItemsField(v);
                if (f == null) return null;
                String list = var(p.get(1));
                return list + ".clear();\n" + list + ".addAll(" + f + ".toList()..sort());";
            }
            case "listSetItemChecked": {
                String f = gen.checkedItemsField(v);
                if (f == null) return null;
                String position = toInt(p.get(1));
                if (p.get(2).equals("true")) return f + ".add(" + position + ");";
                if (p.get(2).equals("false")) return f + ".remove(" + position + ");";
                return "if (" + p.get(2) + ") {\n  " + f + ".add(" + position + ");\n} else {\n  " + f + ".remove(" + position + ");\n}";
            }
            case "spnSetCustomViewData": {
                if (!gen.isSpinner(v)) return null;
                String name = FlutterGenerator.ident(v.id);
                /* a Spinner shows text: the first value of each map */
                return name + "Items = [for (final item in " + var(p.get(1)) + ") '${item is Map && item.isNotEmpty ? item.values.first : item}'];\n"
                        + "if (!" + name + "Items.contains(" + name + "Value)) {\n"
                        + "  " + name + "Value = " + name + "Items.isEmpty ? null : " + name + "Items.first;\n}";
            }
            case "pagerSetCustomViewData": {
                String data = gen.listDataField(v);
                return data == null ? null : data + " = " + var(p.get(1)) + ";";
            }
            case "pagerSetCurrentItem": {
                String pager = gen.pagerField(v);
                if (pager == null) return null;
                String page = toInt(p.get(1));
                return pager + "Page = " + page + ";\n"
                        + "if (" + pager + "Pager.hasClients) {\n"
                        + "  " + pager + "Pager.animateToPage(" + page + ", duration: const Duration(milliseconds: 300), curve: Curves.easeInOut);\n"
                        + "}";
            }
            case "pagerGetCurrentItem": {
                String pager = gen.pagerField(v);
                return pager == null ? null : pager + "Page";
            }

            /* ---- SwipeRefreshLayout */
            case "setRefreshing": {
                String r = gen.refreshField(v);
                if (r == null) return null;
                String on = "if (" + r + "RefreshKey.currentState != null) {\n"
                        + "  " + r + "RefreshManual = true;\n"
                        + "  " + r + "RefreshKey.currentState!.show();\n"
                        + "}";
                String off = "if (" + r + "Refresh != null && !" + r + "Refresh!.isCompleted) {\n"
                        + "  " + r + "Refresh!.complete();\n"
                        + "}";
                if (p.get(1).equals("true")) return on;
                if (p.get(1).equals("false")) return off;
                return "if (" + p.get(1) + ") {\n" + FlutterGenerator.indent(on, "  ") + "\n} else {\n"
                        + FlutterGenerator.indent(off, "  ") + "\n}";
            }

            /* ---- RatingBar */
            case "getRating":
                return gen.ratingField(v);
            case "setRating": {
                String f = gen.ratingField(v);
                return f == null ? null : f + " = " + toDouble(p.get(1)) + ";";
            }
            case "setNumStars": {
                String f = gen.numStarsField(v);
                return f == null ? null : f + " = " + toInt(p.get(1)) + ";";
            }
            case "setStepSize":
                /* the rating is changed by whole stars */
                return gen.ratingField(v) == null ? null : "";

            /* ---- VideoView (video_player) */
            case "videoviewSetVideoUri": {
                String c = gen.videoField(v);
                if (c == null) return null;
                /* onPrepared / onError / onCompletion events of the VideoView */
                String prepared = gen.viewEventCall(v, "onPrepared", "");
                String error = gen.viewEventCall(v, "onError", "1, 0");
                String completion = gen.viewEventCall(v, "onCompletion", "");
                StringBuilder video = new StringBuilder(c + "?.dispose();\n")
                        .append(c).append(" = sketchVideoController(").append(p.get(1)).append(");\n");
                if (completion != null) {
                    video.append("{\n")
                            .append("  final videoController = ").append(c).append("!;\n")
                            .append("  var videoCompleted = false;\n")
                            .append("  videoController.addListener(() {\n")
                            .append("    final done = videoController.value.isCompleted;\n")
                            .append("    if (done && !videoCompleted && mounted) ").append(completion).append('\n')
                            .append("    videoCompleted = done;\n")
                            .append("  });\n")
                            .append("}\n");
                }
                video.append(c).append("!.initialize().then((_) {\n");
                if (prepared == null) {
                    video.append("  if (mounted) setState(() {});\n");
                } else {
                    video.append("  if (!mounted) return;\n  setState(() {});\n  ").append(prepared).append('\n');
                }
                video.append("}");
                if (error != null) video.append(", onError: (Object videoError) {\n  if (mounted) ").append(error).append("\n}");
                return video.append(");").toString();
            }
            case "videoviewStart", "videoviewPause", "videoviewStop": {
                String c = gen.videoField(v);
                if (c == null) return null;
                if (op.equals("videoviewStart")) return c + "?.play();";
                if (op.equals("videoviewPause")) return c + "?.pause();";
                return c + "?.pause();\n" + c + "?.seekTo(Duration.zero);";
            }
            case "videoviewIsPlaying": {
                String c = gen.videoField(v);
                return c == null ? null : "(" + c + "?.value.isPlaying ?? false)";
            }
            case "videoviewCanPause", "videoviewCanSeekForward", "videoviewCanSeekBackward": {
                String c = gen.videoField(v);
                return c == null ? null : "(" + c + "?.value.isInitialized ?? false)";
            }
            case "videoviewGetDuration", "videoviewGetCurrentPosition": {
                String c = gen.videoField(v);
                if (c == null) return null;
                return "(" + c + "?.value." + (op.equals("videoviewGetDuration") ? "duration" : "position") + ".inMilliseconds ?? 0)";
            }

            /* ---- backgrounds (radius, stroke, gradient), CardView */
            case "setCornerRadiusView": {
                String color = FlutterGenerator.colorExpr(p.get(2));
                if (color == null) return null;
                return gen.decorationField(v) + " = BoxDecoration(color: " + color + ", borderRadius: BorderRadius.circular("
                        + toDouble(p.get(1)) + "));";
            }
            case "setStrokeView": {
                String stroke = FlutterGenerator.colorExpr(p.get(2)), color = FlutterGenerator.colorExpr(p.get(3));
                if (stroke == null || color == null) return null;
                return gen.decorationField(v) + " = BoxDecoration(color: " + color + ", border: Border.all(color: " + stroke
                        + ", width: " + toDouble(p.get(1)) + "));";
            }
            case "setRadiusAndStrokeView": {
                String stroke = FlutterGenerator.colorExpr(p.get(3)), color = FlutterGenerator.colorExpr(p.get(4));
                if (stroke == null || color == null) return null;
                return gen.decorationField(v) + " = BoxDecoration(\n  color: " + color + ",\n  borderRadius: BorderRadius.circular("
                        + toDouble(p.get(1)) + "),\n  border: Border.all(color: " + stroke + ", width: " + toDouble(p.get(2)) + "),\n);";
            }
            case "setGradientBackground": {
                String from = FlutterGenerator.colorExpr(p.get(1)), to = FlutterGenerator.colorExpr(p.get(2));
                if (from == null || to == null) return null;
                return gen.decorationField(v) + " = BoxDecoration(gradient: LinearGradient(begin: Alignment.bottomRight, "
                        + "end: Alignment.topLeft, colors: [" + from + ", " + to + "]));";
            }
            case "setCardElevation":
                return gen.isCard(v) ? gen.elevationField(v) + " = " + toDouble(p.get(1)) + ";" : null;
            case "setPreventCornerOverlap", "setUseCompatPadding":
                return gen.isCard(v) ? "" : null;
            case "recyclerSetLayoutManager", "recyclerSetHasFixedSize":
                return gen.listDataField(v) != null ? "" : null;

            /* ---- TextInputLayout, EditText, GridView */
            case "tilSetError", "tilSetErrorEnabled": {
                String f = null;
                for (ViewBean child : gen.childrenOf(v)) {
                    if (FlutterGenerator.isTextInput(child)) {
                        f = gen.errorField(child);
                        break;
                    }
                }
                if (f == null) return null;
                if (op.equals("tilSetErrorEnabled")) return p.get(1).equals("true") ? "" : f + " = null;";
                return p.get(1).equals("''") ? f + " = null;" : f + " = " + p.get(1) + ";";
            }
            case "EditTextLines": {
                String f = gen.maxLinesField(v);
                return f == null ? null : f + " = " + toInt(p.get(1)) + ";";
            }
            case "gridSetNumColumns": {
                String f = gen.columnsField(v);
                return f == null ? null : f + " = " + toInt(p.get(1)) + ";";
            }

            /* ---- layouts, images */
            case "removeView": {
                ViewBean child = gen.logicView(p.get(1));
                return child == null ? null : gen.visibilityField(child) + " = 'GONE';";
            }
            case "removeViews": {
                List<String> lines = new ArrayList<>();
                for (ViewBean child : gen.childrenOf(v)) lines.add(gen.visibilityField(child) + " = 'GONE';");
                return String.join("\n", lines);
            }
            case "setImageIdentifier": {
                String f = gen.imageField(v);
                if (f == null) return null;
                gen.useHelper("imageNames");
                gen.useHelper("sketchImage");
                return f + " = sketchImageAssets[" + p.get(1) + "] ?? '';";
            }
            case "setImageCustomRes": {
                String path = gen.imageAsset(p.get(1));
                String f = gen.imageField(v);
                return path == null || f == null ? null : f + " = " + FlutterGenerator.str(path) + ";";
            }
            case "setBgDrawable": {
                String res = unquote(p.get(1));
                String path = res.equals("NONE") ? "" : gen.imageAsset(res);
                return path == null ? null : gen.bgImageField(v) + " = " + FlutterGenerator.str(path) + ";";
            }
            default:
                return null;
        }
    }

    /** Blocks that change/read the state of a widget of the screen. */
    private String widget(String op, List<String> p) {
        String id = p.isEmpty() ? "" : p.get(0);
        ViewBean v = gen.logicView(id);
        if (v == null) return null;
        String name = FlutterGenerator.ident(v.id);
        boolean input = FlutterGenerator.isTextInput(v);
        if (gen.inItem()) {
            /* ListView item (onBindCustomView): the properties are local variables of the item */
            switch (op) {
                case "setText":
                    if (input) return gen.itemInputTextField(v) + " = " + p.get(1) + ";";
                    break;
                case "getText":
                    if (input) return gen.itemInputTextField(v);
                    break;
                case "setChecked":
                    return FlutterGenerator.isCheckable(v) ? gen.checkedField(v) + " = " + p.get(1) + ";" : null;
                case "getChecked":
                    return FlutterGenerator.isCheckable(v) ? gen.checkedField(v) : null;
                case "seekBarSetProgress":
                    if (!FlutterGenerator.isSeekBar(v)) return null;
                    return gen.progressField(v) + " = " + recv(p.get(1)) + ".toDouble();";
                case "seekBarGetProgress":
                    return FlutterGenerator.isSeekBar(v) ? gen.progressField(v) : null;
                case "seekBarSetMax":
                    if (!FlutterGenerator.isSeekBar(v)) return null;
                    return gen.seekBarMaxField(v) + " = " + recv(p.get(1)) + ".toDouble();";
                default:
                    break;
            }
        }
        String special = viewBlock(op, p, v);
        if (special != null) return special;
        switch (op) {
            case "setBgColor": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                return color == null ? null : gen.bgColorField(v) + " = " + color + ";";
            }
            case "setTextColor": {
                String color = FlutterGenerator.colorExpr(p.get(1));
                String field = gen.textColorField(v);
                return color == null || field == null ? null : field + " = " + color + ";";
            }
            case "setImage": {
                String path = gen.imageAsset(p.get(1));
                String field = gen.imageField(v);
                return path == null || field == null ? null : field + " = " + FlutterGenerator.str(path) + ";";
            }
            case "setAlpha":
                return gen.alphaField(v) + " = " + recv(p.get(1)) + ".toDouble();";
            case "getAlpha":
                return gen.alphaField(v);
            case "setRotate":
                return gen.rotationField(v) + " = " + recv(p.get(1)) + ".toDouble();";
            case "getRotate":
                return gen.rotationField(v);
            case "listSetData", "listSetCustomViewData", "recyclerSetCustomViewData", "gridSetCustomViewData": {
                String data = gen.listDataField(v);
                return data == null ? null : data + " = " + var(p.get(1)) + ";";
            }
            case "listRefresh", "spnRefresh":
                /* the blocks run in setState: the widgets are rebuilt with the new data */
                return gen.listDataField(v) != null || gen.isSpinner(v) ? "" : null;
            case "spnSetData": {
                if (!gen.isSpinner(v)) return null;
                return name + "Items = " + var(p.get(1)) + ";\n"
                        + "if (!" + name + "Items.contains(" + name + "Value)) {\n"
                        + "  " + name + "Value = " + name + "Items.isEmpty ? null : " + name + "Items.first;\n}";
            }
            case "spnSetSelection":
                if (!gen.isSpinner(v)) return null;
                return name + "Value = " + name + "Items[" + toInt(p.get(1)) + "];";
            case "spnGetSelection":
                if (!gen.isSpinner(v)) return null;
                return name + "Items.indexOf(" + name + "Value ?? '')";
            default:
                break;
        }
        switch (op) {
            case "setText":
                if (input) return name + ".text = " + p.get(1) + ";";
                String text = gen.textField(v);
                return text == null ? null : text + " = " + p.get(1) + ";";
            case "getText":
                if (input) return name + ".text";
                return gen.textField(v);
            case "setHint":
                if (!input) return null;
                return gen.hintField(v) + " = " + p.get(1) + ";";
            case "setEnable":
                return gen.enabledField(v) + " = " + p.get(1) + ";";
            case "getEnable":
                return gen.enabledField(v);
            case "setVisible": {
                String value = unquote(p.get(1)).toUpperCase(Locale.ROOT);
                if (value.startsWith("VIEW.")) value = value.substring(5);
                if (!(value.equals("VISIBLE") || value.equals("INVISIBLE") || value.equals("GONE"))) return null;
                return gen.visibilityField(v) + " = " + FlutterGenerator.str(value) + ";";
            }
            case "setChecked": {
                if (FlutterGenerator.isRadio(v)) {
                    String group = gen.radioGroupField(v);
                    String self = FlutterGenerator.str(v.id);
                    if (p.get(1).equals("true")) return group + " = " + self + ";";
                    if (p.get(1).equals("false")) return "if (" + group + " == " + self + ") {\n  " + group + " = null;\n}";
                    return "if (" + p.get(1) + ") {\n  " + group + " = " + self + ";\n} else if (" + group + " == " + self
                            + ") {\n  " + group + " = null;\n}";
                }
                if (!FlutterGenerator.isCheckable(v)) return null;
                return name + " = " + p.get(1) + ";";
            }
            case "getChecked":
                if (FlutterGenerator.isRadio(v)) return gen.radioGroupField(v) + " == " + FlutterGenerator.str(v.id);
                if (!FlutterGenerator.isCheckable(v)) return null;
                return name;
            case "seekBarSetProgress":
                if (!FlutterGenerator.isSeekBar(v)) return null;
                return name + " = " + recv(p.get(1)) + ".clamp(0, " + gen.seekBarMaxField(v) + ").toDouble();";
            case "seekBarGetProgress":
                if (!FlutterGenerator.isSeekBar(v)) return null;
                return name;
            case "seekBarSetMax":
                if (!FlutterGenerator.isSeekBar(v)) return null;
                return gen.seekBarMaxField(v) + " = " + recv(p.get(1)) + ".toDouble();\n"
                        + "if (" + name + " > " + gen.seekBarMaxField(v) + ") {\n  " + name + " = " + gen.seekBarMaxField(v) + ";\n}";
            case "seekBarGetMax":
                if (!FlutterGenerator.isSeekBar(v)) return null;
                return gen.seekBarMaxField(v);
            default:
                return null;
        }
    }
}
