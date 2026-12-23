package a.a.a;

import android.util.Pair;

import com.besome.sketch.beans.BlockBean;

import java.nio.CharBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.aldi.sayuti.block.ExtraBlockFile;
import mod.hey.studios.editor.manage.block.ExtraBlockInfo;
import mod.hey.studios.editor.manage.block.v2.BlockLoader;
import mod.pranav.viewbinding.ViewBindingBuilder;

/**
 * Kotlin version of {@link Fx}: generates Kotlin code from Logic editor blocks for Kotlin projects.
 * <p>
 * Built-in blocks are translated one by one, keeping the names Java projects use for listeners and
 * fields ({@code _<id>_request_listener}, {@code REQ_CD_<ID>}, ...) which {@link KotlinComponentGenerator}
 * declares as well. Custom blocks (Block Manager, extra blocks) only have Java code, it's converted with
 * {@link KotlinCodeConverter}.
 * <p>
 * Sketchware's "number" type is Double, so numbers are converted explicitly where Android APIs want
 * Int / Long / Float, and number comparisons are done on Doubles.
 */
public class KotlinBlockGenerator {

    private static final Pattern PARAM_PATTERN = Pattern.compile("%m(?!\\.[\\w]+)");
    private static final Pattern PARAM_TYPES = Pattern.compile("%\\w+(?:\\.\\w+)?|%\\w");
    private static final Pattern INT_LITERAL = Pattern.compile("-?\\d+");
    private static final Pattern DECIMAL_LITERAL = Pattern.compile("-?\\d+\\.\\d+");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern HEX_COLOR = Pattern.compile("0[xX][0-9a-fA-F]{8}");
    private static final List<String> VIEW_PARAM_TYPES = Arrays.asList(
            "%m.view", "%m.layout", "%m.textview", "%m.button", "%m.edittext", "%m.imageview", "%m.recyclerview",
            "%m.listview", "%m.gridview", "%m.cardview", "%m.viewpager", "%m.webview", "%m.videoview", "%m.progressbar",
            "%m.seekbar", "%m.switch", "%m.checkbox", "%m.spinner", "%m.tablayout", "%m.bottomnavigation", "%m.adview",
            "%m.swiperefreshlayout", "%m.textinputlayout", "%m.ratingbar", "%m.datepicker", "%m.otpview", "%m.lottie",
            "%m.badgeview", "%m.codeview", "%m.patternview", "%m.signinbutton", "%m.youtubeview");
    private static final List<String> OPERATORS = Arrays.asList("repeat", "+", "-", "*", "/", "%", ">", "=", "<", "&&", "||", "not");
    private static final List<String> ARITHMETIC = Arrays.asList("+", "-", "*", "/", "%", ">", "=", "<", "&&", "||");
    /**
     * Wildcard imports of Java activities ({@link Jx}), so that block code finds the same classes.
     */
    public static final List<String> DEFAULT_IMPORTS = Arrays.asList(
            "android.app.*", "android.os.*", "android.view.*", "android.widget.*", "android.content.*",
            "android.content.res.*", "android.graphics.*", "android.graphics.drawable.*", "android.media.*",
            "android.net.*", "android.text.*", "android.text.style.*", "android.util.*", "android.webkit.*",
            "android.animation.*", "android.view.animation.*", "java.io.*", "java.util.*", "java.util.regex.*",
            "java.text.*", "org.json.*");

    private final String activityName;
    private final jq buildConfig;
    private final ArrayList<BlockBean> eventBlocks;
    private final boolean isViewBindingEnabled;
    private final boolean isActivity;
    private final Set<String> imports;
    private Map<String, BlockBean> blockMap;
    private String moreBlock = "";
    private ArrayList<HashMap<String, Object>> extraBlockData;
    /** Event this code belongs to, for the block line map of debug builds (see pro.sketchware.crash.BlockLineMap). */
    private String mapTarget;
    private String mapEvent;
    private int mapEventId = -1;

    public KotlinBlockGenerator(String activityName, jq buildConfig, ArrayList<BlockBean> eventBlocks,
                                boolean isViewBindingEnabled, Set<String> imports) {
        this.activityName = activityName;
        this.buildConfig = buildConfig;
        this.eventBlocks = eventBlocks;
        this.isViewBindingEnabled = isViewBindingEnabled;
        this.imports = imports == null ? new LinkedHashSet<>() : imports;
        isActivity = !(activityName.endsWith("DialogFragmentActivity") || activityName.endsWith("BottomDialogFragmentActivity")
                || activityName.endsWith("FragmentActivity"));
    }

    /**
     * Generates Kotlin code for an event's blocks.
     *
     * @param imports Receives the imports the generated code needs, can be null
     * @return Kotlin code, empty if there are no blocks
     */
    public static String generate(String activityName, jq buildConfig, ArrayList<BlockBean> blocks,
                                  boolean isViewBindingEnabled, Set<String> imports) {
        return generate(activityName, buildConfig, blocks, isViewBindingEnabled, imports, null, null);
    }

    /**
     * Like {@link #generate(String, jq, ArrayList, boolean, Set)}, tagging the code with the event it belongs to
     * ({@code targetId}, {@code eventName} as in the project data). Only has an effect while a debug build records
     * the block line map (crash → block, Code Inspector); the generated code itself never changes.
     */
    public static String generate(String activityName, jq buildConfig, ArrayList<BlockBean> blocks,
                                  boolean isViewBindingEnabled, Set<String> imports, String targetId, String eventName) {
        if (blocks == null || blocks.isEmpty()) return "";
        try {
            return new KotlinBlockGenerator(activityName, buildConfig, blocks, isViewBindingEnabled, imports)
                    .forEvent(targetId, eventName).generate();
        } catch (Exception e) {
            return "// Failed to generate Kotlin code for this event's blocks: " + e.toString().replace('\n', ' ');
        }
    }

    /** See {@link a.a.a.Fx#forEvent}. */
    public KotlinBlockGenerator forEvent(String targetId, String eventName) {
        mapTarget = targetId;
        mapEvent = eventName;
        return this;
    }

    public String generate() {
        blockMap = new HashMap<>();
        if (eventBlocks == null || eventBlocks.isEmpty()) return "";
        for (BlockBean bean : eventBlocks) {
            blockMap.put(bean.id, bean);
        }
        imports.addAll(DEFAULT_IMPORTS);
        mapEventId = pro.sketchware.crash.BlockLineMap.startEvent(mapTarget, mapEvent);
        String code = generateBlock(eventBlocks.get(0), "");
        if (mapEventId >= 0 && !code.isEmpty()) {
            code += pro.sketchware.crash.BlockLineMap.endMarker(mapEventId);
        }
        code = code.replace("$className", activityName)
                .replace("$context", isActivity ? "this@" + activityName : "requireContext()");
        if (!isActivity) code = toFragmentCode(code);
        return code;
    }

    public Set<String> getImports() {
        return imports;
    }

    // ------------------------------------------------------------------ tree

    private String generateBlock(BlockBean bean, String parentOpcode) {
        ArrayList<String> params = getBlockParams(bean);
        String opcode = getBlockCode(bean, params);
        String code = opcode;
        if (needsParentheses(bean.opCode, parentOpcode)) {
            code = "(" + opcode + ")";
        } else if (mapEventId >= 0 && !code.isEmpty() && isStatementBlock(bean)) {
            code = pro.sketchware.crash.BlockLineMap.markFirstLine(code,
                    pro.sketchware.crash.BlockLineMap.blockMarker(mapEventId, bean.id, describeBlock(bean, 0), !isCodeBlock(bean)));
        }
        if (bean.nextBlock >= 0) {
            String next = generateBlock(String.valueOf(bean.nextBlock), moreBlock);
            code += (code.isEmpty() || next.isEmpty() ? "" : "\r\n") + next;
        }
        return code;
    }

    private String generateBlock(String blockId, String parentOpcode) {
        BlockBean bean = blockMap.get(blockId);
        return bean == null ? "" : generateBlock(bean, parentOpcode);
    }

    /** Code blocks ("add source directly"…) can be anything, the Code Inspector's trace leaves them alone. */
    private static boolean isCodeBlock(BlockBean bean) {
        String op = bean.opCode == null ? "" : bean.opCode.toLowerCase(Locale.ROOT);
        return op.contains("addsourcedirectly") || op.startsWith("asd") || op.equals("addcustomcode");
    }

    private static boolean isStatementBlock(BlockBean bean) {
        String type = bean.type;
        return " ".equals(type) || "c".equals(type) || "e".equals(type) || "f".equals(type);
    }

    /** Readable one-line text of a block for the block line map: its spec with the parameters filled in. */
    private String describeBlock(BlockBean bean, int depth) {
        String spec = bean.spec == null || bean.spec.isEmpty() ? bean.opCode : bean.spec;
        if (spec == null) return "";
        StringBuilder sb = new StringBuilder();
        Matcher m = PARAM_TYPES.matcher(spec);
        int last = 0;
        int i = 0;
        while (m.find()) {
            sb.append(spec, last, m.start());
            String p = bean.parameters != null && i < bean.parameters.size() ? bean.parameters.get(i) : "";
            if (p == null || p.isEmpty()) {
                p = "_";
            } else if (p.charAt(0) == '@') {
                BlockBean nested = blockMap.get(p.substring(1));
                p = nested == null || depth >= 2 ? "(…)" : "(" + describeBlock(nested, depth + 1) + ")";
            } else if ("%s".equals(m.group())) {
                p = "\"" + p + "\"";
            }
            sb.append(p);
            i++;
            last = m.end();
        }
        sb.append(spec.substring(last));
        return sb.toString().replace('\n', ' ').trim();
    }

    private String subStack(int id) {
        return id >= 0 ? generateBlock(String.valueOf(id), "") : "";
    }

    private static boolean needsParentheses(String opcode, String parentOpcode) {
        return OPERATORS.contains(parentOpcode) && ARITHMETIC.contains(opcode);
    }

    // ------------------------------------------------------------------ parameters

    private ArrayList<String> getBlockParams(BlockBean bean) {
        ArrayList<String> params = new ArrayList<>();
        ArrayList<String> paramsTypes = extractParamsTypes(bean.spec);
        for (int i = 0; i < bean.parameters.size(); i++) {
            String type = i < paramsTypes.size() ? paramsTypes.get(i) : "";
            String param = getParamValue(bean.parameters.get(i), type);
            params.add(typedParam(param, getBlockType(bean, i), bean.opCode));
        }
        return params;
    }

    private String typedParam(String param, int type, String opcode) {
        if (!param.isEmpty() && param.charAt(0) == '@') {
            String code = generateBlock(param.substring(1), opcode);
            if (type == 2 && code.isEmpty()) return "\"\"";
            return code;
        }
        switch (type) {
            case 2:
                return "\"" + escapeString(param) + "\"";
            case 1:
                if (param.isEmpty()) return "0";
                try {
                    if (param.contains(".")) {
                        Double.parseDouble(param);
                        String number = param.replaceAll("[dDfF]$", "");
                        if (number.startsWith(".")) number = "0" + number;
                        if (number.startsWith("-.")) number = "-0" + number.substring(1);
                        if (number.endsWith(".")) number = number + "0";
                        return number;
                    }
                    Integer.parseInt(param);
                    return param;
                } catch (NumberFormatException e) {
                    return param;
                }
            case 0:
                return param.isEmpty() ? "true" : param;
            default:
                return param;
        }
    }

    private String getParamValue(String param, String paramType) {
        if (VIEW_PARAM_TYPES.contains(paramType)) {
            if (isViewBindingEnabled && !param.isEmpty() && !param.startsWith("@") && !param.startsWith("binding.")) {
                return "binding." + ViewBindingBuilder.generateParameterFromId(param);
            }
            if (!param.isEmpty() && !param.startsWith("@") && !param.startsWith("binding.")) {
                return KotlinActivityGenerator.escape(param);
            }
        } else if (paramType.equals("%m.color")) {
            if (param.startsWith("R.color.")) {
                return "getResources().getColor(" + param + ")";
            }
            String attr = null;
            if (param.startsWith("R.attr.")) {
                attr = param;
            } else if (param.startsWith("getMaterialColor(") && param.endsWith(")")) {
                attr = param.substring("getMaterialColor(".length(), param.length() - 1);
            }
            if (attr != null) {
                return "SketchwareUtil.getMaterialColor(" + thisRef() + ", " + attr + ")";
            }
            if (HEX_COLOR.matcher(param).matches()) {
                return param + ".toInt()";
            }
        } else if (paramType.startsWith("%m.") && IDENTIFIER.matcher(param).matches()) {
            // Variables, lists and components named like Kotlin keywords are declared with backticks
            return KotlinActivityGenerator.escape(param);
        }
        return param;
    }

    private static ArrayList<String> extractParamsTypes(String input) {
        ArrayList<String> matches = new ArrayList<>();
        Matcher matcher = PARAM_TYPES.matcher(input);
        while (matcher.find()) {
            matches.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        return matches;
    }

    private static int getBlockType(BlockBean blockBean, int parameterIndex) {
        ArrayList<Gx> classInfo = blockBean.getParamClassInfo();
        if (classInfo == null || parameterIndex >= classInfo.size()) return 3;
        Gx paramClassInfo = classInfo.get(parameterIndex);
        if (paramClassInfo.b("boolean")) return 0;
        if (paramClassInfo.b("double")) return 1;
        if (paramClassInfo.b("String")) return 2;
        return 3;
    }

    /**
     * Same as {@link Fx}'s string escaping, plus Kotlin String templates ({@code $}).
     */
    private static String escapeString(String input) {
        StringBuilder escaped = new StringBuilder(input.length() + 16);
        CharBuffer buffer = CharBuffer.wrap(input);
        for (int i = 0; i < buffer.length(); ++i) {
            char c = buffer.get(i);
            if (c == '"') {
                escaped.append("\\\"");
            } else if (c == '$') {
                escaped.append("\\$");
            } else if (c == '\\') {
                if (i < buffer.length() - 1) {
                    char next = buffer.get(i + 1);
                    if (next != 'n' && next != 't') {
                        escaped.append("\\\\");
                    } else {
                        escaped.append('\\').append(next);
                        i++;
                    }
                } else {
                    escaped.append("\\\\");
                }
            } else if (c == '\n') {
                escaped.append("\\n");
            } else {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }

    private boolean hasEmptySelectorParam(ArrayList<String> params, String spec) {
        if (PARAM_PATTERN.matcher(spec).find()) return false;
        Matcher paramMatcher = Pattern.compile("%[bdsm]").matcher(spec);
        int count = 0;
        ArrayList<Integer> selectorParamPositions = new ArrayList<>();
        while (paramMatcher.find()) {
            if ("%m".equals(paramMatcher.group())) selectorParamPositions.add(count);
            count++;
        }
        for (int position : selectorParamPositions) {
            if (position >= params.size()) continue;
            String param = params.get(position);
            if (param == null || param.isEmpty()) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ number helpers

    private static boolean isIntLiteral(String value) {
        return INT_LITERAL.matcher(value.trim()).matches();
    }

    private static boolean isDecimalLiteral(String value) {
        return DECIMAL_LITERAL.matcher(value.trim()).matches();
    }

    private static String toInt(String value) {
        if (isIntLiteral(value)) return value.trim();
        return "(" + value + ").toInt()";
    }

    private static String toLong(String value) {
        if (isIntLiteral(value)) return value.trim() + "L";
        return "(" + value + ").toLong()";
    }

    private static String toFloat(String value) {
        if (isIntLiteral(value) || isDecimalLiteral(value)) return value.trim() + "f";
        return "(" + value + ").toFloat()";
    }

    private static String toDouble(String value) {
        if (isIntLiteral(value)) return value.trim() + ".0";
        if (isDecimalLiteral(value)) return value.trim();
        return "(" + value + ").toDouble()";
    }

    private String thisRef() {
        return "this@" + activityName;
    }

    private static String drawable(String name) {
        return name.replaceAll("\\.9", "").toLowerCase(Locale.ROOT);
    }

    private boolean hasDrawer() {
        try {
            return buildConfig != null && buildConfig.a(activityName).hasDrawer;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isEmptyString(String param) {
        return param.equals("\"\"");
    }

    // ------------------------------------------------------------------ blocks

    private String getBlockCode(BlockBean bean, ArrayList<String> params) {
        String opcode = "";
        switch (bean.opCode) {
            case "definedFunc": {
                int space = bean.spec.indexOf(" ");
                String name = "_" + (space < 0 ? bean.spec : bean.spec.substring(0, space));
                StringBuilder call = new StringBuilder(name).append("(");
                ArrayList<String> paramsTypes = extractParamsTypes(bean.spec);
                for (int i = 0; i < params.size(); i++) {
                    if (i > 0) call.append(", ");
                    String param = getParamValue(params.get(i), i < paramsTypes.size() ? paramsTypes.get(i) : "");
                    ArrayList<Gx> classInfo = bean.getParamClassInfo();
                    Gx paramInfo = classInfo != null && i < classInfo.size() ? classInfo.get(i) : null;
                    if (paramInfo != null && paramInfo.b("boolean")) {
                        call.append(param.isEmpty() ? "true" : param);
                    } else if (paramInfo != null && paramInfo.b("double")) {
                        call.append(param.isEmpty() ? "0.0" : toDouble(param));
                    } else if (paramInfo != null && paramInfo.b("String")) {
                        call.append(param.isEmpty() ? "\"\"" : param);
                    } else {
                        call.append(param);
                    }
                }
                call.append(")");
                // Fx passes the More Block's type to the next block, keep that behavior
                moreBlock = bean.type;
                opcode = call.toString();
                break;
            }
            case "getArg":
                opcode = "_" + bean.spec;
                break;
            case "getVar":
                opcode = KotlinActivityGenerator.escape(bean.spec);
                break;
            case "getResStr":
                opcode = "getString(R.string." + bean.spec + ")";
                break;
            case "setVarBoolean", "setVarString":
                opcode = params.get(0) + " = " + params.get(1);
                break;
            case "setVarInt":
                opcode = params.get(0) + " = " + toDouble(params.get(1));
                break;
            case "increaseInt":
                opcode = params.get(0) + "++";
                break;
            case "decreaseInt":
                opcode = params.get(0) + "--";
                break;
            case "mapCreateNew":
                opcode = params.get(0) + " = HashMap()";
                break;
            case "mapPut":
                opcode = String.format("%s.put(%s, %s)", params.get(0), params.get(1), params.get(2));
                break;
            case "mapGet":
                opcode = String.format("%s.get(%s).toString()", params.get(0), params.get(1));
                break;
            case "mapContainKey":
                opcode = String.format("%s.containsKey(%s)", params.get(0), params.get(1));
                break;
            case "mapRemoveKey":
                opcode = String.format("%s.remove(%s)", params.get(0), params.get(1));
                break;
            case "mapSize", "lengthList":
                opcode = params.get(0) + ".size";
                break;
            case "mapClear", "clearList":
                opcode = params.get(0) + ".clear()";
                break;
            case "mapIsEmpty":
                opcode = params.get(0) + ".isEmpty()";
                break;
            case "mapGetAllKeys":
                opcode = String.format("SketchwareUtil.getAllKeysFromMap(%s, %s)", params.get(0), params.get(1));
                break;
            case "addListInt":
                opcode = String.format("%s.add(%s)", params.get(1), toDouble(params.get(0)));
                break;
            case "insertListInt":
                opcode = String.format("%s.add(%s, %s)", params.get(2), toInt(params.get(1)), toDouble(params.get(0)));
                break;
            case "getAtListInt":
                opcode = String.format("%s.get(%s)", params.get(1), toInt(params.get(0)));
                break;
            case "indexListInt":
                opcode = String.format("%s.indexOf(%s)", params.get(1), toDouble(params.get(0)));
                break;
            case "indexListStr":
                opcode = String.format("%s.indexOf(%s)", params.get(1), params.get(0));
                break;
            case "containListInt":
                opcode = String.format("%s.contains(%s)", params.get(0), toDouble(params.get(1)));
                break;
            case "containListStr":
                opcode = String.format("%s.contains(%s)", params.get(0), params.get(1));
                break;
            case "addListStr", "addMapToList":
                opcode = String.format("%s.add(%s)", params.get(1), params.get(0));
                break;
            case "insertListStr":
                opcode = String.format("%s.add(%s, %s)", params.get(2), toInt(params.get(1)), params.get(0));
                break;
            case "getAtListStr":
                opcode = String.format("%s.get(%s)", params.get(1), toInt(params.get(0)));
                break;
            case "addListMap":
                opcode = String.format("%s.add(hashMapOf<String, Any>(%s to %s))", params.get(2), params.get(0), params.get(1));
                break;
            case "insertListMap":
                opcode = String.format("%s.add(%s, hashMapOf<String, Any>(%s to %s))", params.get(3), toInt(params.get(2)), params.get(0), params.get(1));
                break;
            case "getAtListMap":
                opcode = String.format("%s.get(%s).get(%s).toString()", params.get(2), toInt(params.get(0)), params.get(1));
                break;
            case "setListMap":
                opcode = String.format("%s.get(%s).put(%s, %s)", params.get(3), toInt(params.get(2)), params.get(0), params.get(1));
                break;
            case "containListMap":
                opcode = String.format("%s.get(%s).containsKey(%s)", params.get(0), toInt(params.get(1)), params.get(2));
                break;
            case "insertMapToList":
                opcode = String.format("%s.add(%s, %s)", params.get(2), toInt(params.get(1)), params.get(0));
                break;
            case "getMapInList":
                opcode = String.format("%s = %s.get(%s)", params.get(2), params.get(1), toInt(params.get(0)));
                break;
            case "deleteList":
                opcode = String.format("%s.removeAt(%s)", params.get(1), toInt(params.get(0)));
                break;
            case "forever":
                opcode = "while (true) {\r\n" + subStack(bean.subStack1) + "\r\n}";
                break;
            case "repeat":
                opcode = "for (_repeat" + bean.id + " in 0 until " + toInt(params.get(0)) + ") {\r\n"
                        + subStack(bean.subStack1) + "\r\n}";
                break;
            case "if":
                opcode = "if (" + params.get(0) + ") {\r\n" + subStack(bean.subStack1) + "\r\n}";
                break;
            case "ifElse":
                opcode = "if (" + params.get(0) + ") {\r\n" + subStack(bean.subStack1) + "\r\n} else {\r\n"
                        + subStack(bean.subStack2) + "\r\n}";
                break;
            case "break":
                opcode = "break";
                break;
            case "true", "false":
                opcode = bean.opCode;
                break;
            case "not":
                opcode = "!" + params.get(0);
                break;
            case "+", "-", "*", "/", "%", ">", "<", "&&", "||":
                opcode = params.get(0) + " " + bean.opCode + " " + params.get(1);
                break;
            case "=":
                // Kotlin can't compare Int and Double with ==
                opcode = toDouble(params.get(0)) + " == " + toDouble(params.get(1));
                break;
            case "random":
                opcode = String.format("SketchwareUtil.getRandom(%s, %s)", toInt(params.get(0)), toInt(params.get(1)));
                break;
            case "stringLength":
                opcode = params.get(0) + ".length";
                break;
            case "stringJoin":
                opcode = String.format("%s.plus(%s)", params.get(0), params.get(1));
                break;
            case "stringIndex":
                opcode = String.format("%s.indexOf(%s)", params.get(1), params.get(0));
                break;
            case "stringLastIndex":
                opcode = String.format("%s.lastIndexOf(%s)", params.get(1), params.get(0));
                break;
            case "stringSub":
                opcode = String.format("%s.substring(%s, %s)", params.get(0), toInt(params.get(1)), toInt(params.get(2)));
                break;
            case "stringEquals":
                opcode = String.format("%s.equals(%s)", params.get(0), params.get(1));
                break;
            case "stringContains":
                opcode = String.format("%s.contains(%s)", params.get(0), params.get(1));
                break;
            case "stringReplace":
                opcode = String.format("%s.replace(%s, %s)", params.get(0), params.get(1), params.get(2));
                break;
            case "stringReplaceFirst":
                opcode = String.format("%s.replaceFirst(Regex(%s), %s)", params.get(0), params.get(1), params.get(2));
                break;
            case "stringReplaceAll":
                opcode = String.format("%s.replace(Regex(%s), %s)", params.get(0), params.get(1), params.get(2));
                break;
            case "toNumber": {
                String number = params.get(0);
                opcode = "(" + (isEmptyString(number) ? "\"0\"" : number) + ").toDouble()";
                break;
            }
            case "currentTime":
                opcode = "System.currentTimeMillis()";
                break;
            case "trim":
                opcode = params.get(0) + ".trim()";
                break;
            case "toUpperCase":
                opcode = params.get(0) + ".uppercase()";
                break;
            case "toLowerCase":
                opcode = params.get(0) + ".lowercase()";
                break;
            case "toString":
                opcode = toLong(params.get(0)) + ".toString()";
                break;
            case "toStringWithDecimal":
                opcode = "(" + toDouble(params.get(0)) + ").toString()";
                break;
            case "toStringFormat":
                imports.add("java.text.DecimalFormat");
                opcode = String.format("DecimalFormat(%s).format(%s)", params.get(1), params.get(0));
                break;
            case "addCustomVariable":
            case "addInitializer":
                // emitted as class members / initializer code by KotlinActivityGenerator
                opcode = "";
                break;
            case "asdBoolean": {
                // Raw, typed condition used by imported Kotlin callback branches. Do not quote it or
                // pass it through Java Boolean/Double rewrites: Kotlin's nullable smart casts matter.
                String raw = bean.parameters.isEmpty() ? "" : bean.parameters.get(0);
                String prefix = pro.sketchware.importer.KotlinCallbackBody.CONDITION_PREFIX;
                opcode = raw.startsWith(prefix) ? raw.substring(prefix.length()) : getCodeExtraBlock(bean);
                break;
            }
            case "addSourceDirectly": {
                String source = bean.parameters.isEmpty() ? null : bean.parameters.get(0);
                if (source != null) {
                    opcode = KotlinCodeConverter.looksLikeKotlin(source) ? source : KotlinCodeConverter.convert(source);
                }
                break;
            }
            case "strToMap":
                addGsonImports();
                opcode = String.format("%s = Gson().fromJson<HashMap<String, Any>>(%s, object : TypeToken<HashMap<String, Any>>() {}.type)",
                        params.get(1), params.get(0));
                break;
            case "mapToStr", "listMapToStr":
                addGsonImports();
                opcode = String.format("Gson().toJson(%s)", params.get(0));
                break;
            case "strToListMap":
                addGsonImports();
                opcode = String.format("%s = Gson().fromJson<ArrayList<HashMap<String, Any>>>(%s, object : TypeToken<ArrayList<HashMap<String, Any>>>() {}.type)",
                        params.get(1), params.get(0));
                break;
            case "mathGetDip":
                opcode = String.format("SketchwareUtil.getDip(getApplicationContext(), %s)", toInt(params.get(0)));
                break;
            case "mathGetDisplayWidth":
                opcode = "SketchwareUtil.getDisplayWidthPixels(getApplicationContext())";
                break;
            case "mathGetDisplayHeight":
                opcode = "SketchwareUtil.getDisplayHeightPixels(getApplicationContext())";
                break;
            case "mathPi":
                opcode = "Math.PI";
                break;
            case "mathE":
                opcode = "Math.E";
                break;
            case "mathPow":
                opcode = String.format("Math.pow(%s, %s)", toDouble(params.get(0)), toDouble(params.get(1)));
                break;
            case "mathMin":
                opcode = String.format("Math.min(%s, %s)", toDouble(params.get(0)), toDouble(params.get(1)));
                break;
            case "mathMax":
                opcode = String.format("Math.max(%s, %s)", toDouble(params.get(0)), toDouble(params.get(1)));
                break;
            case "mathSqrt", "mathAbs", "mathRound", "mathCeil", "mathFloor", "mathSin", "mathCos", "mathTan",
                 "mathAsin", "mathAcos", "mathAtan", "mathExp", "mathLog", "mathLog10", "mathToRadian", "mathToDegree": {
                String function = switch (bean.opCode) {
                    case "mathSqrt" -> "sqrt";
                    case "mathAbs" -> "abs";
                    case "mathRound" -> "round";
                    case "mathCeil" -> "ceil";
                    case "mathFloor" -> "floor";
                    case "mathSin" -> "sin";
                    case "mathCos" -> "cos";
                    case "mathTan" -> "tan";
                    case "mathAsin" -> "asin";
                    case "mathAcos" -> "acos";
                    case "mathAtan" -> "atan";
                    case "mathExp" -> "exp";
                    case "mathLog" -> "log";
                    case "mathLog10" -> "log10";
                    case "mathToRadian" -> "toRadians";
                    default -> "toDegrees";
                };
                opcode = "Math." + function + "(" + toDouble(params.get(0)) + ")";
                break;
            }
            case "viewOnClick":
                opcode = params.get(0) + ".setOnClickListener { _view ->\r\n" + subStack(bean.subStack1) + "\r\n}";
                break;
            case "isDrawerOpen":
                opcode = hasDrawer() ? (isViewBindingEnabled ? "binding.Drawer" : "_drawer") + ".isDrawerOpen(GravityCompat.START)" : "";
                break;
            case "openDrawer":
                opcode = hasDrawer() ? (isViewBindingEnabled ? "binding.Drawer" : "_drawer") + ".openDrawer(GravityCompat.START)" : "";
                break;
            case "closeDrawer":
                opcode = hasDrawer() ? (isViewBindingEnabled ? "binding.Drawer" : "_drawer") + ".closeDrawer(GravityCompat.START)" : "";
                break;
            case "setEnable":
                opcode = String.format("%s.setEnabled(%s)", params.get(0), params.get(1));
                break;
            case "getEnable":
                opcode = params.get(0) + ".isEnabled()";
                break;
            case "setText":
                opcode = String.format("%s.setText(%s)", params.get(0), params.get(1));
                break;
            case "setTypeface": {
                String style = "0";
                try {
                    Pair<Integer, String>[] styles = sq.a("property_text_style");
                    for (Pair<Integer, String> s : styles) {
                        if (s.second.equals(params.get(2))) {
                            style = String.valueOf(s.first);
                            break;
                        }
                    }
                } catch (Exception ignored) {
                }
                imports.add("android.graphics.Typeface");
                String fontName = params.get(1);
                if ("default_font".equals(fontName)) {
                    opcode = String.format("%s.setTypeface(Typeface.DEFAULT, %s)", params.get(0), style);
                } else {
                    opcode = String.format("%s.setTypeface(Typeface.createFromAsset(getAssets(), \"fonts/%s.ttf\"), %s)", params.get(0), fontName, style);
                }
                break;
            }
            case "getText":
                opcode = params.get(0) + ".getText().toString()";
                break;
            case "setBgColor":
                opcode = String.format("%s.setBackgroundColor(%s)", params.get(0), params.get(1));
                break;
            case "setBgResource": {
                String resource = params.get(1).equals("NONE") ? "0" : "R.drawable." + params.get(1).replaceAll("\\.9", "");
                opcode = String.format("%s.setBackgroundResource(%s)", params.get(0), resource);
                break;
            }
            case "setTextColor":
                opcode = String.format("%s.setTextColor(%s)", params.get(0), params.get(1));
                break;
            case "setImage":
                opcode = String.format("%s.setImageResource(R.drawable.%s)", params.get(0), drawable(params.get(1)));
                break;
            case "setColorFilter":
                opcode = String.format("%s.setColorFilter(%s, PorterDuff.Mode.MULTIPLY)", params.get(0), params.get(1));
                break;
            case "requestFocus":
                opcode = params.get(0) + ".requestFocus()";
                break;
            case "doToast":
                opcode = String.format("SketchwareUtil.showMessage(getApplicationContext(), %s)", params.get(0));
                break;
            case "copyToClipboard":
                opcode = String.format("(getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(\"clipboard\", %s))", params.get(0));
                break;
            case "setTitle":
                opcode = isActivity ? "setTitle(" + params.get(0) + ")" : "requireActivity().setTitle(" + params.get(0) + ")";
                break;
            case "intentSetAction":
                opcode = String.format("%s.setAction(%s)", params.get(0), isEmptyString(params.get(1)) ? "" : "Intent." + params.get(1));
                break;
            case "intentSetData":
                opcode = String.format("%s.setData(Uri.parse(%s))", params.get(0), params.get(1));
                break;
            case "intentSetScreen":
                opcode = String.format("%s.setClass(getApplicationContext(), %s::class.java)", params.get(0), params.get(1));
                break;
            case "intentPutExtra":
                opcode = String.format("%s.putExtra(%s, %s)", params.get(0), params.get(1), params.get(2));
                break;
            case "intentSetFlags":
                opcode = String.format("%s.setFlags(Intent.FLAG_ACTIVITY_%s)", params.get(0), params.get(1));
                break;
            case "intentGetString":
                opcode = String.format("(getIntent().getStringExtra(%s) ?: \"\")", params.get(0));
                break;
            case "startActivity":
                opcode = "startActivity(" + params.get(0) + ")";
                break;
            case "finishActivity":
                opcode = "finish()";
                break;
            case "fileSetFileName":
                opcode = String.format("%s = getApplicationContext().getSharedPreferences(%s, Activity.MODE_PRIVATE)", params.get(0), params.get(1));
                break;
            case "fileGetData":
                opcode = String.format("(%s.getString(%s, \"\") ?: \"\")", params.get(0), params.get(1));
                break;
            case "fileSetData":
                opcode = String.format("%s.edit().putString(%s, %s).commit()", params.get(0), params.get(1), params.get(2));
                break;
            case "fileRemoveData":
                opcode = String.format("%s.edit().remove(%s).commit()", params.get(0), params.get(1));
                break;
            case "calendarGetNow":
                opcode = params.get(0) + " = Calendar.getInstance()";
                break;
            case "calendarAdd":
                opcode = String.format("%s.add(Calendar.%s, %s)", params.get(0), params.get(1), toInt(params.get(2)));
                break;
            case "calendarSet":
                opcode = String.format("%s.set(Calendar.%s, %s)", params.get(0), params.get(1), toInt(params.get(2)));
                break;
            case "calendarFormat":
                opcode = String.format("SimpleDateFormat(%s).format(%s.getTime())",
                        !isEmptyString(params.get(1)) ? params.get(1) : "\"yyyy/MM/dd hh:mm:ss\"", params.get(0));
                break;
            case "calendarDiff":
                opcode = String.format("(%s.getTimeInMillis() - %s.getTimeInMillis())", params.get(0), params.get(1));
                break;
            case "calendarGetTime":
                opcode = params.get(0) + ".getTimeInMillis()";
                break;
            case "calendarSetTime":
                opcode = String.format("%s.setTimeInMillis(%s)", params.get(0), toLong(params.get(1)));
                break;
            case "setVisible":
                opcode = String.format("%s.setVisibility(%s)", params.get(0), Fx.visibilityArgument(params.get(1)));
                break;
            case "setClickable":
                opcode = String.format("%s.setClickable(%s)", params.get(0), params.get(1));
                break;
            case "setRotate":
                opcode = String.format("%s.setRotation(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "getRotate":
                opcode = params.get(0) + ".getRotation()";
                break;
            case "setAlpha":
                opcode = String.format("%s.setAlpha(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "getAlpha":
                opcode = params.get(0) + ".getAlpha()";
                break;
            case "setTranslationX":
                opcode = String.format("%s.setTranslationX(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "getTranslationX":
                opcode = params.get(0) + ".getTranslationX()";
                break;
            case "setTranslationY":
                opcode = String.format("%s.setTranslationY(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "getTranslationY":
                opcode = params.get(0) + ".getTranslationY()";
                break;
            case "setScaleX":
                opcode = String.format("%s.setScaleX(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "getScaleX":
                opcode = params.get(0) + ".getScaleX()";
                break;
            case "setScaleY":
                opcode = String.format("%s.setScaleY(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "getScaleY":
                opcode = params.get(0) + ".getScaleY()";
                break;
            case "getLocationX":
                opcode = String.format("SketchwareUtil.getLocationX(%s)", params.get(0));
                break;
            case "getLocationY":
                opcode = String.format("SketchwareUtil.getLocationY(%s)", params.get(0));
                break;
            case "setChecked":
                opcode = String.format("%s.setChecked(%s)", params.get(0), params.get(1));
                break;
            case "getChecked":
                opcode = params.get(0) + ".isChecked()";
                break;
            case "listSetData":
                opcode = String.format("%s.setAdapter(ArrayAdapter<String>(getBaseContext(), android.R.layout.simple_list_item_1, %s))", params.get(0), params.get(1));
                break;
            case "listSetCustomViewData", "recyclerSetCustomViewData", "spnSetCustomViewData",
                 "pagerSetCustomViewData", "gridSetCustomViewData": {
                String param = params.get(0);
                if (param.isEmpty()) break;
                String paramAdapter = param;
                if (isViewBindingEnabled && paramAdapter.startsWith("binding.")) {
                    paramAdapter = paramAdapter.substring("binding.".length());
                }
                paramAdapter = paramAdapter.replace("`", "");
                opcode = String.format("%s.setAdapter(%s(%s))", param, Lx.a(paramAdapter, isViewBindingEnabled), params.get(1));
                break;
            }
            case "listRefresh":
                opcode = String.format("(%s.getAdapter() as BaseAdapter).notifyDataSetChanged()", params.get(0));
                break;
            case "listSetItemChecked":
                opcode = String.format("%s.setItemChecked(%s, %s)", params.get(0), toInt(params.get(1)), params.get(2));
                break;
            case "listGetCheckedPosition":
                opcode = params.get(0) + ".getCheckedItemPosition()";
                break;
            case "listGetCheckedPositions":
                opcode = String.format("%s = SketchwareUtil.getCheckedItemPositionsToArray(%s)", params.get(1), params.get(0));
                break;
            case "listGetCheckedCount":
                opcode = params.get(0) + ".getCheckedItemCount()";
                break;
            case "listSmoothScrollTo":
                opcode = String.format("%s.smoothScrollToPosition(%s)", params.get(0), toInt(params.get(1)));
                break;
            case "spnSetData":
                opcode = String.format("%s.setAdapter(ArrayAdapter<String>(getBaseContext(), android.R.layout.simple_spinner_dropdown_item, %s))", params.get(0), params.get(1));
                break;
            case "spnRefresh":
                opcode = String.format("(%s.getAdapter() as ArrayAdapter<*>).notifyDataSetChanged()", params.get(0));
                break;
            case "spnSetSelection":
                opcode = String.format("%s.setSelection(%s)", params.get(0), toInt(params.get(1)));
                break;
            case "spnGetSelection":
                opcode = params.get(0) + ".getSelectedItemPosition()";
                break;
            case "webViewLoadUrl":
                opcode = String.format("%s.loadUrl(%s)", params.get(0), params.get(1));
                break;
            case "webViewGetUrl":
                opcode = "(" + params.get(0) + ".getUrl() ?: \"\")";
                break;
            case "webViewSetCacheMode":
                opcode = String.format("%s.getSettings().setCacheMode(WebSettings.%s)", params.get(0), params.get(1));
                break;
            case "webViewCanGoBack":
                opcode = params.get(0) + ".canGoBack()";
                break;
            case "webViewCanGoForward":
                opcode = params.get(0) + ".canGoForward()";
                break;
            case "webViewGoBack":
                opcode = params.get(0) + ".goBack()";
                break;
            case "webViewGoForward":
                opcode = params.get(0) + ".goForward()";
                break;
            case "webViewClearCache":
                opcode = params.get(0) + ".clearCache(true)";
                break;
            case "webViewClearHistory":
                opcode = params.get(0) + ".clearHistory()";
                break;
            case "webViewStopLoading":
                opcode = params.get(0) + ".stopLoading()";
                break;
            case "webViewZoomIn":
                opcode = params.get(0) + ".zoomIn()";
                break;
            case "webViewZoomOut":
                opcode = params.get(0) + ".zoomOut()";
                break;
            case "calendarViewGetDate":
                opcode = params.get(0) + ".getDate()";
                break;
            case "calendarViewSetDate":
                opcode = String.format("%s.setDate(%s, true, true)", params.get(0), toLong(params.get(1)));
                break;
            case "calendarViewSetMinDate":
                opcode = String.format("%s.setMinDate(%s)", params.get(0), toLong(params.get(1)));
                break;
            case "calnedarViewSetMaxDate":
                opcode = String.format("%s.setMaxDate(%s)", params.get(0), toLong(params.get(1)));
                break;
            case "adViewLoadAd": {
                imports.add("com.google.android.gms.ads.AdRequest");
                StringBuilder testDevices = new StringBuilder();
                if (buildConfig != null && buildConfig.t != null) {
                    for (Object device : buildConfig.t) {
                        testDevices.append(".addTestDevice(\"").append(device).append("\")\r\n");
                    }
                }
                opcode = String.format("%s.loadAd(AdRequest.Builder()%s.build())", params.get(0), testDevices);
                break;
            }
            case "mapViewSetMapType":
                opcode = String.format("_%s_controller.setMapType(GoogleMap.%s)", params.get(0), params.get(1));
                break;
            case "mapViewMoveCamera":
                opcode = String.format("_%s_controller.moveCamera(%s, %s)", params.get(0), toDouble(params.get(1)), toDouble(params.get(2)));
                break;
            case "mapViewZoomTo":
                opcode = String.format("_%s_controller.zoomTo(%s)", params.get(0), toDouble(params.get(1)));
                break;
            case "mapViewZoomIn":
                opcode = String.format("_%s_controller.zoomIn()", params.get(0));
                break;
            case "mapViewZoomOut":
                opcode = String.format("_%s_controller.zoomOut()", params.get(0));
                break;
            case "mapViewAddMarker":
                opcode = String.format("_%s_controller.addMarker(%s, %s, %s)", params.get(0), params.get(1), toDouble(params.get(2)), toDouble(params.get(3)));
                break;
            case "mapViewSetMarkerInfo":
                opcode = String.format("_%s_controller.setMarkerInfo(%s, %s, %s)", params.get(0), params.get(1), params.get(2), params.get(3));
                break;
            case "mapViewSetMarkerPosition":
                opcode = String.format("_%s_controller.setMarkerPosition(%s, %s, %s)", params.get(0), params.get(1), toDouble(params.get(2)), toDouble(params.get(3)));
                break;
            case "mapViewSetMarkerColor":
                opcode = String.format("_%s_controller.setMarkerColor(%s, BitmapDescriptorFactory.%s, %s)", params.get(0), params.get(1), params.get(2), toDouble(params.get(3)));
                break;
            case "mapViewSetMarkerIcon":
                opcode = String.format("_%s_controller.setMarkerIcon(%s, R.drawable.%s)", params.get(0), params.get(1),
                        (params.get(2).endsWith(".9") ? params.get(2).replaceAll("\\.9", "") : params.get(2)).toLowerCase(Locale.ROOT));
                break;
            case "mapViewSetMarkerVisible":
                opcode = String.format("_%s_controller.setMarkerVisible(%s, %s)", params.get(0), params.get(1), params.get(2));
                break;
            case "vibratorAction":
                opcode = String.format("%s.vibrate(%s)", params.get(0), toLong(params.get(1)));
                break;
            case "timerAfter":
                opcode = params.get(0) + " = object : TimerTask() {\r\noverride fun run() {\r\nrunOnUiThread {\r\n"
                        + subStack(bean.subStack1) + "\r\n}\r\n}\r\n}\r\n_timer.schedule(" + params.get(0) + ", " + toLong(params.get(1)) + ")";
                break;
            case "timerEvery":
                opcode = params.get(0) + " = object : TimerTask() {\r\noverride fun run() {\r\nrunOnUiThread {\r\n"
                        + subStack(bean.subStack1) + "\r\n}\r\n}\r\n}\r\n_timer.scheduleAtFixedRate(" + params.get(0) + ", "
                        + toLong(params.get(1)) + ", " + toLong(params.get(2)) + ")";
                break;
            case "timerCancel":
                opcode = params.get(0) + ".cancel()";
                break;
            case "firebaseAdd":
                opcode = String.format("%s.child(%s).updateChildren(%s)", params.get(0), params.get(1), params.get(2));
                break;
            case "firebasePush":
                opcode = String.format("%s.push().updateChildren(%s)", params.get(0), params.get(1));
                break;
            case "firebaseGetPushKey":
                opcode = "(" + params.get(0) + ".push().getKey() ?: \"\")";
                break;
            case "firebaseDelete":
                opcode = String.format("%s.child(%s).removeValue()", params.get(0), params.get(1));
                break;
            case "firebaseGetChildren":
                opcode = params.get(0) + ".addListenerForSingleValueEvent(object : ValueEventListener {\r\n"
                        + "override fun onDataChange(_dataSnapshot: DataSnapshot) {\r\n"
                        + params.get(1) + " = ArrayList()\r\n"
                        + "try {\r\n"
                        + "val _ind = object : GenericTypeIndicator<HashMap<String, Any>>() {}\r\n"
                        + "for (_data in _dataSnapshot.getChildren()) {\r\n"
                        + "val _map = _data.getValue(_ind)\r\n"
                        + "if (_map != null) " + params.get(1) + ".add(_map)\r\n"
                        + "}\r\n"
                        + "} catch (_e: Exception) {\r\n"
                        + "_e.printStackTrace()\r\n"
                        + "}\r\n"
                        + subStack(bean.subStack1) + "\r\n"
                        + "}\r\n"
                        + "override fun onCancelled(_databaseError: DatabaseError) {\r\n"
                        + "}\r\n"
                        + "})";
                break;
            case "firebaseauthCreateUser":
                if (!isEmptyString(params.get(1)) && !isEmptyString(params.get(2))) {
                    opcode = String.format("%s.createUserWithEmailAndPassword(%s, %s).addOnCompleteListener(%s, _%s_create_user_listener)",
                            params.get(0), params.get(1), params.get(2), thisRef(), params.get(0));
                }
                break;
            case "firebaseauthSignInUser":
                if (!isEmptyString(params.get(1)) && !isEmptyString(params.get(2))) {
                    opcode = String.format("%s.signInWithEmailAndPassword(%s, %s).addOnCompleteListener(%s, _%s_sign_in_listener)",
                            params.get(0), params.get(1), params.get(2), thisRef(), params.get(0));
                }
                break;
            case "firebaseauthSignInAnonymously":
                opcode = String.format("%s.signInAnonymously().addOnCompleteListener(%s, _%s_sign_in_listener)", params.get(0), thisRef(), params.get(0));
                break;
            case "firebaseauthIsLoggedIn":
                opcode = "(FirebaseAuth.getInstance().getCurrentUser() != null)";
                break;
            case "firebaseauthGetCurrentUser":
                opcode = "(FirebaseAuth.getInstance().getCurrentUser()?.getEmail() ?: \"\")";
                break;
            case "firebaseauthGetUid":
                opcode = "(FirebaseAuth.getInstance().getCurrentUser()?.getUid() ?: \"\")";
                break;
            case "firebaseauthResetPassword":
                if (!isEmptyString(params.get(1))) {
                    opcode = String.format("%s.sendPasswordResetEmail(%s).addOnCompleteListener(_%s_reset_password_listener)", params.get(0), params.get(1), params.get(0));
                }
                break;
            case "firebaseauthSignOutUser":
                opcode = "FirebaseAuth.getInstance().signOut()";
                break;
            case "firebaseStartListen":
                opcode = String.format("%s.addChildEventListener(_%s_child_listener)", params.get(0), params.get(0));
                break;
            case "firebaseStopListen":
                opcode = String.format("%s.removeEventListener(_%s_child_listener)", params.get(0), params.get(0));
                break;
            case "gyroscopeStartListen":
                opcode = String.format("%s.registerListener(_%s_sensor_listener, %s.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR), SensorManager.SENSOR_DELAY_NORMAL)",
                        params.get(0), params.get(0), params.get(0));
                break;
            case "gyroscopeStopListen":
                opcode = String.format("%s.unregisterListener(_%s_sensor_listener)", params.get(0), params.get(0));
                break;
            case "dialogSetTitle":
                opcode = String.format("%s.setTitle(%s)", params.get(0), params.get(1));
                break;
            case "dialogSetMessage":
                opcode = String.format("%s.setMessage(%s)", params.get(0), params.get(1));
                break;
            case "dialogShow":
                opcode = params.get(0) + ".create().show()";
                break;
            case "dialogOkButton":
                opcode = params.get(0) + ".setPositiveButton(" + params.get(1) + ") { _dialog, _which ->\r\n" + subStack(bean.subStack1) + "\r\n}";
                break;
            case "dialogCancelButton":
                opcode = params.get(0) + ".setNegativeButton(" + params.get(1) + ") { _dialog, _which ->\r\n" + subStack(bean.subStack1) + "\r\n}";
                break;
            case "dialogNeutralButton":
                opcode = params.get(0) + ".setNeutralButton(" + params.get(1) + ") { _dialog, _which ->\r\n" + subStack(bean.subStack1) + "\r\n}";
                break;
            case "mediaplayerCreate":
                opcode = String.format("%s = MediaPlayer.create(getApplicationContext(), R.raw.%s)", params.get(0), params.get(1).toLowerCase(Locale.ROOT));
                break;
            case "mediaplayerStart":
                opcode = params.get(0) + ".start()";
                break;
            case "mediaplayerPause":
                opcode = params.get(0) + ".pause()";
                break;
            case "mediaplayerSeek":
                opcode = String.format("%s.seekTo(%s)", params.get(0), toInt(params.get(1)));
                break;
            case "mediaplayerGetCurrent":
                opcode = params.get(0) + ".getCurrentPosition()";
                break;
            case "mediaplayerGetDuration":
                opcode = params.get(0) + ".getDuration()";
                break;
            case "mediaplayerReset":
                opcode = params.get(0) + ".reset()";
                break;
            case "mediaplayerRelease":
                opcode = params.get(0) + ".release()";
                break;
            case "mediaplayerIsPlaying":
                opcode = params.get(0) + ".isPlaying()";
                break;
            case "mediaplayerSetLooping":
                opcode = String.format("%s.setLooping(%s)", params.get(0), params.get(1));
                break;
            case "mediaplayerIsLooping":
                opcode = params.get(0) + ".isLooping()";
                break;
            case "soundpoolCreate":
                opcode = String.format("%s = SoundPool(%s, AudioManager.STREAM_MUSIC, 0)", params.get(0), toInt(params.get(1)));
                break;
            case "soundpoolLoad":
                opcode = String.format("%s.load(getApplicationContext(), R.raw.%s, 1)", params.get(0), params.get(1));
                break;
            case "soundpoolStreamPlay":
                opcode = String.format("%s.play(%s, 1.0f, 1.0f, 1, %s, 1.0f)", params.get(0), toInt(params.get(1)), toInt(params.get(2)));
                break;
            case "soundpoolStreamStop":
                opcode = String.format("%s.stop(%s)", params.get(0), toInt(params.get(1)));
                break;
            case "setThumbResource":
                opcode = String.format("%s.setThumbResource(R.drawable.%s)", params.get(0), drawable(params.get(1)));
                break;
            case "setTrackResource":
                opcode = String.format("%s.setTrackResource(R.drawable.%s)", params.get(0), drawable(params.get(1)));
                break;
            case "seekBarSetProgress":
                opcode = String.format("%s.setProgress(%s)", params.get(0), toInt(params.get(1)));
                break;
            case "seekBarGetProgress":
                opcode = params.get(0) + ".getProgress()";
                break;
            case "seekBarSetMax":
                opcode = String.format("%s.setMax(%s)", params.get(0), toInt(params.get(1)));
                break;
            case "seekBarGetMax":
                opcode = params.get(0) + ".getMax()";
                break;
            case "objectanimatorSetTarget":
                opcode = String.format("%s.setTarget(%s)", params.get(0), params.get(1));
                break;
            case "objectanimatorSetProperty":
                opcode = String.format("%s.setPropertyName(\"%s\")", params.get(0), params.get(1));
                break;
            case "objectanimatorSetValue":
                opcode = String.format("%s.setFloatValues(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "objectanimatorSetFromTo":
                opcode = String.format("%s.setFloatValues(%s, %s)", params.get(0), toFloat(params.get(1)), toFloat(params.get(2)));
                break;
            case "objectanimatorSetDuration":
                opcode = String.format("%s.setDuration(%s)", params.get(0), toLong(params.get(1)));
                break;
            case "objectanimatorSetRepeatMode":
                opcode = String.format("%s.setRepeatMode(ValueAnimator.%s)", params.get(0), params.get(1));
                break;
            case "objectanimatorSetRepeatCount":
                opcode = String.format("%s.setRepeatCount(%s)", params.get(0), toInt(params.get(1)));
                break;
            case "objectanimatorSetInterpolator": {
                String interpolator = switch (params.get(1)) {
                    case "Accelerate" -> "AccelerateInterpolator()";
                    case "Decelerate" -> "DecelerateInterpolator()";
                    case "AccelerateDeccelerate" -> "AccelerateDecelerateInterpolator()";
                    case "Bounce" -> "BounceInterpolator()";
                    default -> "LinearInterpolator()";
                };
                opcode = String.format("%s.setInterpolator(%s)", params.get(0), interpolator);
                break;
            }
            case "objectanimatorStart":
                opcode = params.get(0) + ".start()";
                break;
            case "objectanimatorCancel":
                opcode = params.get(0) + ".cancel()";
                break;
            case "objectanimatorIsRunning":
                opcode = params.get(0) + ".isRunning()";
                break;
            case "interstitialadCreate", "interstitialadLoadAd", "interstitialadShow":
                opcode = "";
                break;
            case "firebasestorageUploadFile":
                if (!isEmptyString(params.get(1)) && !isEmptyString(params.get(2))) {
                    opcode = String.format("%s.child(%s).putFile(Uri.fromFile(File(%s))).addOnFailureListener(_%s_failure_listener).addOnProgressListener(_%s_upload_progress_listener)"
                                    + ".continueWithTask(com.google.android.gms.tasks.Continuation<UploadTask.TaskSnapshot, com.google.android.gms.tasks.Task<Uri>> { _task ->\r\n"
                                    + "%s.child(%s).getDownloadUrl()\r\n"
                                    + "}).addOnCompleteListener(_%s_upload_success_listener)",
                            params.get(0), params.get(2), params.get(1), params.get(0), params.get(0), params.get(0), params.get(2), params.get(0));
                }
                break;
            case "firebasestorageDownloadFile":
                if (!isEmptyString(params.get(1)) && !isEmptyString(params.get(2))) {
                    opcode = String.format("_firebase_storage.getReferenceFromUrl(%s).getFile(File(%s)).addOnSuccessListener(_%s_download_success_listener).addOnFailureListener(_%s_failure_listener).addOnProgressListener(_%s_download_progress_listener)",
                            params.get(1), params.get(2), params.get(0), params.get(0), params.get(0));
                }
                break;
            case "firebasestorageDelete":
                if (!isEmptyString(params.get(1))) {
                    opcode = String.format("_firebase_storage.getReferenceFromUrl(%s).delete().addOnSuccessListener(_%s_delete_success_listener).addOnFailureListener(_%s_failure_listener)",
                            params.get(1), params.get(0), params.get(0));
                }
                break;
            case "fileutilread":
                if (!isEmptyString(params.get(0))) opcode = "FileUtil.readFile(" + params.get(0) + ")";
                break;
            case "fileutilwrite":
                if (!isEmptyString(params.get(0))) opcode = String.format("FileUtil.writeFile(%s, %s)", params.get(1), params.get(0));
                break;
            case "fileutilcopy":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.copyFile(%s, %s)", params.get(0), params.get(1));
                }
                break;
            case "fileutilmove":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.moveFile(%s, %s)", params.get(0), params.get(1));
                }
                break;
            case "fileutildelete":
                if (!isEmptyString(params.get(0))) opcode = "FileUtil.deleteFile(" + params.get(0) + ")";
                break;
            case "fileutilisexist":
                if (!isEmptyString(params.get(0))) opcode = "FileUtil.isExistFile(" + params.get(0) + ")";
                break;
            case "fileutilmakedir":
                if (!isEmptyString(params.get(0))) opcode = "FileUtil.makeDir(" + params.get(0) + ")";
                break;
            case "fileutillistdir":
                if (!isEmptyString(params.get(0))) opcode = String.format("FileUtil.listDir(%s, %s)", params.get(0), params.get(1));
                break;
            case "fileutilisdir":
                opcode = "FileUtil.isDirectory(" + params.get(0) + ")";
                break;
            case "fileutilisfile":
                if (!isEmptyString(params.get(0))) opcode = "FileUtil.isFile(" + params.get(0) + ")";
                break;
            case "fileutillength":
                if (!isEmptyString(params.get(0))) opcode = "FileUtil.getFileLength(" + params.get(0) + ")";
                break;
            case "fileutilStartsWith":
                if (!isEmptyString(params.get(0))) opcode = String.format("%s.startsWith(%s)", params.get(0), params.get(1));
                break;
            case "fileutilEndsWith":
                if (!isEmptyString(params.get(0))) opcode = String.format("%s.endsWith(%s)", params.get(0), params.get(1));
                break;
            case "fileutilGetLastSegmentPath":
                if (!isEmptyString(params.get(0))) opcode = "(Uri.parse(" + params.get(0) + ").getLastPathSegment() ?: \"\")";
                break;
            case "getExternalStorageDir":
                opcode = "FileUtil.getExternalStorageDir()";
                break;
            case "getPackageDataDir":
                opcode = "FileUtil.getPackageDataDir(getApplicationContext())";
                break;
            case "getPublicDir":
                opcode = "FileUtil.getPublicDir(Environment." + params.get(0) + ")";
                break;
            case "resizeBitmapFileRetainRatio":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.resizeBitmapFileRetainRatio(%s, %s, %s)", params.get(0), params.get(1), toInt(params.get(2)));
                }
                break;
            case "resizeBitmapFileToSquare":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.resizeBitmapFileToSquare(%s, %s, %s)", params.get(0), params.get(1), toInt(params.get(2)));
                }
                break;
            case "resizeBitmapFileToCircle":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.resizeBitmapFileToCircle(%s, %s)", params.get(0), params.get(1));
                }
                break;
            case "resizeBitmapFileWithRoundedBorder":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.resizeBitmapFileWithRoundedBorder(%s, %s, %s)", params.get(0), params.get(1), toInt(params.get(2)));
                }
                break;
            case "cropBitmapFileFromCenter":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.cropBitmapFileFromCenter(%s, %s, %s, %s)", params.get(0), params.get(1), toInt(params.get(3)), toInt(params.get(2)));
                }
                break;
            case "rotateBitmapFile":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.rotateBitmapFile(%s, %s, %s)", params.get(0), params.get(1), toFloat(params.get(2)));
                }
                break;
            case "scaleBitmapFile":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.scaleBitmapFile(%s, %s, %s, %s)", params.get(0), params.get(1), toFloat(params.get(2)), toFloat(params.get(3)));
                }
                break;
            case "skewBitmapFile":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.skewBitmapFile(%s, %s, %s, %s)", params.get(0), params.get(1), toFloat(params.get(2)), toFloat(params.get(3)));
                }
                break;
            case "setBitmapFileColorFilter":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.setBitmapFileColorFilter(%s, %s, %s)", params.get(0), params.get(1), params.get(2));
                }
                break;
            case "setBitmapFileBrightness":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.setBitmapFileBrightness(%s, %s, %s)", params.get(0), params.get(1), toFloat(params.get(2)));
                }
                break;
            case "setBitmapFileContrast":
                if (!isEmptyString(params.get(0)) && !isEmptyString(params.get(1))) {
                    opcode = String.format("FileUtil.setBitmapFileContrast(%s, %s, %s)", params.get(0), params.get(1), toFloat(params.get(2)));
                }
                break;
            case "getJpegRotate":
                if (!isEmptyString(params.get(0))) opcode = "FileUtil.getJpegRotate(" + params.get(0) + ")";
                break;
            case "filepickerstartpickfiles", "camerastarttakepicture":
                opcode = String.format("startActivityForResult(%s, REQ_CD_%s)", params.get(0), params.get(0).replace("`", "").toUpperCase(Locale.ROOT));
                break;
            case "setImageFilePath":
                if (!isEmptyString(params.get(1))) {
                    opcode = String.format("%s.setImageBitmap(FileUtil.decodeSampleBitmapFromPath(%s, 1024, 1024))", params.get(0), params.get(1));
                }
                break;
            case "setImageUrl":
                if (!isEmptyString(params.get(1))) {
                    imports.add("com.bumptech.glide.Glide");
                    opcode = String.format("Glide.with(getApplicationContext()).load(Uri.parse(%s)).into(%s)", params.get(1), params.get(0));
                }
                break;
            case "setHint":
                if (!isEmptyString(params.get(0))) opcode = String.format("%s.setHint(%s)", params.get(0), params.get(1));
                break;
            case "setHintTextColor":
                if (!isEmptyString(params.get(1))) opcode = String.format("%s.setHintTextColor(%s)", params.get(0), params.get(1));
                break;
            case "requestnetworkSetParams":
                opcode = String.format("%s.setParams(%s, RequestNetworkController.%s)", params.get(0), params.get(1), params.get(2));
                break;
            case "requestnetworkSetHeaders":
                opcode = String.format("%s.setHeaders(%s)", params.get(0), params.get(1));
                break;
            case "requestnetworkStartRequestNetwork":
                opcode = String.format("%s.startRequestNetwork(RequestNetworkController.%s, %s, %s, _%s_request_listener)",
                        params.get(0), params.get(1), params.get(2), params.get(3), params.get(0));
                break;
            case "progressBarSetIndeterminate":
                opcode = String.format("%s.setIndeterminate(%s)", params.get(0), params.get(1));
                break;
            case "textToSpeechSetPitch":
                opcode = String.format("%s.setPitch(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "textToSpeechSetSpeechRate":
                opcode = String.format("%s.setSpeechRate(%s)", params.get(0), toFloat(params.get(1)));
                break;
            case "textToSpeechSpeak":
                opcode = String.format("%s.speak(%s, TextToSpeech.QUEUE_ADD, null)", params.get(0), params.get(1));
                break;
            case "textToSpeechIsSpeaking":
                opcode = params.get(0) + ".isSpeaking()";
                break;
            case "textToSpeechStop":
                opcode = params.get(0) + ".stop()";
                break;
            case "textToSpeechShutdown":
                opcode = params.get(0) + ".shutdown()";
                break;
            case "speechToTextStartListening":
                opcode = "run {\r\n"
                        + "val _intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)\r\n"
                        + "_intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName())\r\n"
                        + "_intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)\r\n"
                        + "_intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())\r\n"
                        + params.get(0) + ".startListening(_intent)\r\n"
                        + "}";
                break;
            case "speechToTextStopListening":
                opcode = params.get(0) + ".stopListening()";
                break;
            case "speechToTextShutdown":
                opcode = params.get(0) + ".cancel()\r\n" + params.get(0) + ".destroy()";
                break;
            case "bluetoothConnectReadyConnection":
                opcode = String.format("%s.readyConnection(_%s_bluetooth_connection_listener, %s)", params.get(0), params.get(0), params.get(1));
                break;
            case "bluetoothConnectReadyConnectionToUuid":
                opcode = String.format("%s.readyConnection(_%s_bluetooth_connection_listener, %s, %s)", params.get(0), params.get(0), params.get(1), params.get(2));
                break;
            case "bluetoothConnectStartConnection":
                opcode = String.format("%s.startConnection(_%s_bluetooth_connection_listener, %s, %s)", params.get(0), params.get(0), params.get(1), params.get(2));
                break;
            case "bluetoothConnectStartConnectionToUuid":
                opcode = String.format("%s.startConnection(_%s_bluetooth_connection_listener, %s, %s, %s)", params.get(0), params.get(0), params.get(1), params.get(2), params.get(3));
                break;
            case "bluetoothConnectStopConnection":
                opcode = String.format("%s.stopConnection(_%s_bluetooth_connection_listener, %s)", params.get(0), params.get(0), params.get(1));
                break;
            case "bluetoothConnectSendData":
                opcode = String.format("%s.sendData(_%s_bluetooth_connection_listener, %s, %s)", params.get(0), params.get(0), params.get(1), params.get(2));
                break;
            case "bluetoothConnectIsBluetoothEnabled":
                opcode = params.get(0) + ".isBluetoothEnabled()";
                break;
            case "bluetoothConnectIsBluetoothActivated":
                opcode = params.get(0) + ".isBluetoothActivated()";
                break;
            case "bluetoothConnectActivateBluetooth":
                opcode = params.get(0) + ".activateBluetooth()";
                break;
            case "bluetoothConnectGetPairedDevices":
                opcode = String.format("%s.getPairedDevices(%s)", params.get(0), params.get(1));
                break;
            case "bluetoothConnectGetRandomUuid":
                opcode = params.get(0) + ".getRandomUUID()";
                break;
            case "locationManagerRequestLocationUpdates": {
                String request = String.format("%s.requestLocationUpdates(LocationManager.%s, %s, %s, _%s_location_listener)",
                        params.get(0), params.get(1), toLong(params.get(2)), toFloat(params.get(3)), params.get(0));
                if (buildConfig == null || buildConfig.g) {
                    opcode = "if (androidx.core.content.ContextCompat.checkSelfPermission(" + thisRef()
                            + ", android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {\r\n"
                            + request + "\r\n}";
                } else {
                    opcode = "if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {\r\n"
                            + request + "\r\n}";
                }
                break;
            }
            case "locationManagerRemoveUpdates":
                opcode = params.get(0) + ".removeUpdates(_" + params.get(0) + "_location_listener)";
                break;
            case "fabIcon":
                opcode = String.format("%s.setImageResource(R.drawable.%s)", isViewBindingEnabled ? "binding.Fab" : "_fab", params.get(0).replaceAll("\\.9", ""));
                break;
            case "fabSize":
                opcode = String.format("%s.setSize(FloatingActionButton.SIZE_%s)", isViewBindingEnabled ? "binding.Fab" : "_fab", params.get(0));
                break;
            case "fabVisibility":
                opcode = String.format("%s.%s()", isViewBindingEnabled ? "binding.Fab" : "_fab", params.get(0));
                break;
            default:
                opcode = getCodeExtraBlock(bean);
        }

        if (hasEmptySelectorParam(params, bean.spec)) {
            opcode = "";
        }
        return opcode;
    }

    private void addGsonImports() {
        imports.add("com.google.gson.Gson");
        imports.add("com.google.gson.reflect.TypeToken");
    }

    // ------------------------------------------------------------------ custom blocks

    private String getCodeExtraBlock(BlockBean blockBean) {
        ArrayList<String> parameters = new ArrayList<>();
        ArrayList<String> paramsTypes = extractParamsTypes(blockBean.spec);
        for (int i = 0; i < blockBean.parameters.size(); i++) {
            String parameterValue = getParamValue(blockBean.parameters.get(i), i < paramsTypes.size() ? paramsTypes.get(i) : "");
            int type = getBlockType(blockBean, i);
            if (parameterValue.isEmpty()) {
                parameters.add(switch (type) {
                    case 0 -> "true";
                    case 1 -> "0";
                    case 2 -> "\"\"";
                    default -> "";
                });
            } else {
                parameters.add(typedParam(parameterValue, type, blockBean.opCode));
            }
        }
        parameters.add(blockBean.subStack1 >= 0 ? generateBlock(String.valueOf(blockBean.subStack1), "") : " ");
        parameters.add(blockBean.subStack2 >= 0 ? generateBlock(String.valueOf(blockBean.subStack2), "") : " ");

        ExtraBlockInfo blockInfo = BlockLoader.getBlockInfo(blockBean.opCode);
        if (blockInfo.isMissing && buildConfig != null) {
            blockInfo = BlockLoader.getBlockFromProject(buildConfig.sc_id, blockBean.opCode);
        }
        addExtraBlockImports(blockBean.opCode);

        // Sketchware Arena: a saved Kotlin translation of the block is used as it is (no automatic conversion)
        String translated = "kotlin".equals(blockInfo.getLanguage()) ? null : blockInfo.getTranslatedCode("kotlin");
        String javaCode = blockInfo.getLanguage().equals("dart") ? blockInfo.codeFor("java") : blockInfo.getCode();
        if (translated != null && translated.trim().isEmpty()) translated = null;
        if (translated != null) javaCode = translated;
        if (javaCode == null || javaCode.trim().isEmpty()) return "";
        String kotlinCode = translated != null || "kotlin".equals(blockInfo.getLanguage()) || KotlinCodeConverter.looksLikeKotlin(javaCode)
                ? javaCode : KotlinCodeConverter.convert(javaCode);
        try {
            return String.format(kotlinCode, parameters.toArray(new Object[0]));
        } catch (Exception e) {
            return "/* Failed to resolve Custom Block's code: " + e + " */";
        }
    }

    private void addExtraBlockImports(String opcode) {
        try {
            if (extraBlockData == null) extraBlockData = ExtraBlockFile.getExtraBlockData();
            for (HashMap<String, Object> block : extraBlockData) {
                Object name = block.get("name");
                if (name != null && name.toString().equals(opcode)) {
                    // Sketchware Arena: cleaned, without the imports of the block's own files (project package)
                    for (String value : pro.sketchware.activities.blocksmanager.BlockAttachments.cleanImports(
                            pro.sketchware.activities.blocksmanager.BlockLanguages.forProject(block, "kotlin"), false)) {
                        if (!imports.contains(value)) imports.add(value);
                    }
                    break;
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ fragments

    /**
     * Kotlin version of the Fragment replacements {@link Jx} does for Java code.
     */
    private String toFragmentCode(String code) {
        return code.replaceAll("(?<![\\w.@])getApplicationContext\\(\\)", "requireContext().getApplicationContext()")
                .replaceAll("(?<![\\w.@])getBaseContext\\(\\)", "requireActivity().getBaseContext()")
                .replaceAll("(?<![\\w.@])getSystemService\\(", "requireContext().getSystemService(")
                .replaceAll("(?<![\\w.@])getAssets\\(\\)", "requireContext().getAssets()")
                .replaceAll("(?<![\\w.@])getSharedPreferences\\(", "requireContext().getSharedPreferences(")
                .replaceAll("(?<![\\w.@])runOnUiThread(?=\\s*[({])", "requireActivity().runOnUiThread")
                .replaceAll("(?<![\\w.@])getSupportFragmentManager\\(\\)", "requireActivity().getSupportFragmentManager()")
                .replaceAll("(?<![\\w.@])getIntent\\(\\)", "requireActivity().getIntent()")
                .replaceAll("(?<![\\w.@])finish\\(\\)", "requireActivity().finish()")
                .replaceAll("(?<![\\w.@])getPackageName\\(\\)", "requireContext().getPackageName()")
                .replaceAll("(?<![\\w.@])getWindow\\(\\)", "requireActivity().getWindow()")
                .replaceAll("(?<![\\w.@])checkSelfPermission\\(", "requireContext().checkSelfPermission(")
                .replace("this@" + activityName, "requireActivity()");
    }
}
