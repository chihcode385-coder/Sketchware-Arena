package a.a.a;

import android.util.Pair;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ComponentBean;
import com.besome.sketch.beans.EventBean;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import mod.agus.jcoderz.beans.ViewBeans;
import mod.hey.studios.moreblock.ReturnMoreblockManager;
import mod.hey.studios.project.ProjectSettings;
import mod.pranav.viewbinding.ViewBindingBuilder;
import pro.sketchware.utility.CustomVariableUtil;
import pro.sketchware.importer.KotlinPropertyDeclaration;

/**
 * Kotlin version of what {@link Jx} / {@link Lx} / {@link Hx} generate for Java projects for:
 * <ul>
 *     <li>Variables and Lists (fields)</li>
 *     <li>Components: fields, initialization, listeners / callbacks and their events,
 *     onActivityResult() cases (Camera, FilePicker, Google Sign-In)</li>
 *     <li>More Blocks (Kotlin functions with typed parameters and return types)</li>
 *     <li>Custom view adapters (ListView / GridView / Spinner, RecyclerView, ViewPager) with
 *     their onBindCustomView event, FragmentAdapter and DatePickerFragment classes</li>
 * </ul>
 * Event / More Block / onBindCustomView bodies are generated from blocks by {@link KotlinBlockGenerator}.
 */
public class KotlinComponentGenerator {

    private static final String EOL = Jx.EOL;
    private static final Pattern NUMBER = Pattern.compile("-?\\d+");
    private static final Pattern DECIMAL = Pattern.compile("-?\\d+(\\.\\d+)?[dDfF]?");
    private static final Pattern LONG = Pattern.compile("-?\\d+[lL]?");
    private static final Pattern CAST = Pattern.compile("\\(\\s*[A-Za-z_][\\w.<>\\[\\], ]*\\s*\\)\\s*[\\w(\"]");

    private final jq buildConfig;
    private final ProjectFileBean projectFileBean;
    private final eC projectDataManager;
    private final String javaName;
    private final String scId;
    private final boolean isFragment;
    private final boolean isViewBindingEnabled;
    private final boolean appCompat;
    private final boolean hasTabTitleEvent;
    private final HashMap<String, ArrayList<BlockBean>> blocks;

    /**
     * component id -> (event name -> body)
     */
    private final Map<String, Map<String, String>> componentEvents = new LinkedHashMap<>();
    private final Set<String> usedEvents = new HashSet<>();

    private final Set<String> imports = new LinkedHashSet<>();
    private final Set<String> sharedFields = new LinkedHashSet<>();
    private final List<String> fields = new ArrayList<>();
    private final List<String> initializers = new ArrayList<>();
    private final List<String> listeners = new ArrayList<>();
    private final List<String> activityResultCases = new ArrayList<>();
    private final List<String> moreBlocks = new ArrayList<>();
    private final List<String> innerClasses = new ArrayList<>();
    private final List<String> notGenerated = new ArrayList<>();
    private boolean generated;
    private boolean datePickerFragmentAdded;

    public KotlinComponentGenerator(jq buildConfig, ProjectFileBean projectFileBean, eC projectDataManager, boolean hasTabTitleEvent) {
        this.buildConfig = buildConfig;
        this.projectFileBean = projectFileBean;
        this.projectDataManager = projectDataManager;
        this.hasTabTitleEvent = hasTabTitleEvent;
        javaName = projectFileBean.getJavaName();
        scId = projectDataManager.a;
        isFragment = projectFileBean.fileName.contains("_fragment");
        appCompat = buildConfig == null || buildConfig.g;
        isViewBindingEnabled = ProjectSettings.SETTING_GENERIC_VALUE_TRUE.equals(
                new ProjectSettings(scId).getValue(ProjectSettings.SETTING_ENABLE_VIEWBINDING,
                        ProjectSettings.SETTING_GENERIC_VALUE_FALSE));
        HashMap<String, ArrayList<BlockBean>> allBlocks = projectDataManager.b(javaName);
        blocks = allBlocks == null ? new HashMap<>() : allBlocks;

        ArrayList<EventBean> events = projectDataManager.g(javaName);
        if (events != null) {
            for (EventBean event : events) {
                if (event.eventType == EventBean.EVENT_TYPE_COMPONENT) {
                    componentEvents.computeIfAbsent(event.targetId, k -> new LinkedHashMap<>())
                            .put(event.eventName.trim(), blockComment(event.targetId, event.eventName));
                }
            }
        }
    }

    // ------------------------------------------------------------------ results

    private void generate() {
        if (generated) return;
        generated = true;
        addVariables();
        addComponents();
        addMoreBlocks();
        addAdapters();
        for (Map.Entry<String, Map<String, String>> component : componentEvents.entrySet()) {
            for (String eventName : component.getValue().keySet()) {
                if (!usedEvents.contains(component.getKey() + " " + eventName)) {
                    notGenerated.add(component.getKey() + " " + eventName);
                }
            }
        }
    }

    public Set<String> getImports() {
        generate();
        return imports;
    }

    /**
     * @return Field declarations: variables, lists, request codes and components
     */
    public List<String> getFields() {
        generate();
        List<String> result = new ArrayList<>(sharedFields);
        result.addAll(fields);
        return result;
    }

    /**
     * @return Statements initializing components, to be added to {@code initialize()}
     */
    public List<String> getInitializers() {
        generate();
        return initializers;
    }

    /**
     * @return Component listeners / callbacks, to be added to {@code initialize()} after widget listeners
     */
    public List<String> getListeners() {
        generate();
        return listeners;
    }

    /**
     * @return Lines to be added to {@code onActivityResult()} (a {@code when} on the request code), or an empty list
     */
    public List<String> getOnActivityResultLines() {
        generate();
        if (activityResultCases.isEmpty()) return new ArrayList<>();
        List<String> lines = new ArrayList<>();
        lines.add("when (_requestCode) {");
        lines.addAll(activityResultCases);
        lines.add("else -> {");
        lines.add("}");
        lines.add("}");
        return lines;
    }

    public List<String> getMoreBlocks() {
        generate();
        return moreBlocks;
    }

    /**
     * @return Adapter classes and other inner classes (FragmentAdapter, DatePickerFragment)
     */
    public List<String> getInnerClasses() {
        generate();
        return innerClasses;
    }

    public List<String> getNotGenerated() {
        generate();
        return notGenerated;
    }

    // ------------------------------------------------------------------ logic editor preview

    /**
     * @return Kotlin code of a Component event, a More Block or an onBindCustomView event,
     * or null if the event isn't one of those
     */
    public String generatePreview(String targetId, String eventName) {
        if ("moreBlock".equals(eventName)) {
            for (Pair<String, String> moreBlock : projectDataManager.i(javaName)) {
                if (moreBlock.first.equals(targetId) || ReturnMoreblockManager.getMbName(moreBlock.first).equals(targetId)) {
                    return Lx.j(generateMoreBlock(moreBlock.first, moreBlock.second), false);
                }
            }
            return null;
        }
        if ("onBindCustomView".equals(eventName)) {
            for (ViewBean viewBean : projectDataManager.f(projectFileBean.getXmlName())) {
                if (viewBean.id.equals(targetId)) {
                    return Lx.j(generateAdapter(viewBean), false);
                }
            }
            return null;
        }
        for (ComponentBean component : projectDataManager.e(javaName)) {
            if (component.componentId.equals(targetId)) {
                int before = listeners.size();
                int beforeCases = activityResultCases.size();
                int beforeClasses = innerClasses.size();
                int beforeInitializers = initializers.size();
                addComponent(component);
                StringBuilder sb = new StringBuilder();
                for (int i = beforeInitializers; i < initializers.size(); i++) sb.append(initializers.get(i)).append(EOL);
                for (int i = before; i < listeners.size(); i++) sb.append(listeners.get(i)).append(EOL);
                if (activityResultCases.size() > beforeCases) {
                    sb.append("// In onActivityResult(_requestCode: Int, _resultCode: Int, _data: Intent?):").append(EOL);
                    sb.append("when (_requestCode) {").append(EOL);
                    for (int i = beforeCases; i < activityResultCases.size(); i++) sb.append(activityResultCases.get(i)).append(EOL);
                    sb.append("}").append(EOL);
                }
                for (int i = beforeClasses; i < innerClasses.size(); i++) sb.append(innerClasses.get(i)).append(EOL);
                if (sb.length() == 0) {
                    sb.append("// ").append(targetId).append(" (").append(mq.a(component.type)).append(") has no Kotlin listener").append(EOL);
                }
                return Lx.j(sb.toString(), false);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ helpers

    /**
     * @return Kotlin code generated from the blocks of an event / More Block / onBindCustomView
     */
    private String blockComment(String target, String event) {
        ArrayList<BlockBean> eventBlocks = blocks.get(target + "_" + event);
        if (eventBlocks == null || eventBlocks.isEmpty()) return "";
        return KotlinBlockGenerator.generate(projectFileBean.getActivityName(), buildConfig, eventBlocks, isViewBindingEnabled, imports,
                target, event);
    }

    private String body(String componentId, String eventName) {
        usedEvents.add(componentId + " " + eventName);
        Map<String, String> events = componentEvents.get(componentId);
        if (events == null) return "";
        String body = events.get(eventName);
        return body == null ? "" : body;
    }

    private boolean hasEvent(String componentId, String... eventNames) {
        Map<String, String> events = componentEvents.get(componentId);
        if (events == null) return false;
        for (String eventName : eventNames) {
            if (events.containsKey(eventName)) return true;
        }
        return false;
    }

    private static String join(String... lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (line == null || line.isEmpty()) continue;
            sb.append(line).append(EOL);
        }
        return sb.toString();
    }

    private static String esc(String identifier) {
        return KotlinActivityGenerator.escape(identifier);
    }

    private void addImport(String value) {
        if (value == null) return;
        String trimmed = value.trim();
        if (trimmed.startsWith("import ")) trimmed = trimmed.substring(7).trim();
        if (trimmed.endsWith(";")) trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        if (trimmed.startsWith("static ")) return;
        if (!trimmed.isEmpty()) imports.add(trimmed);
    }

    private void addImports(String... values) {
        for (String value : values) addImport(value);
    }

    private void addTypeImports(String typeName, String convert) {
        try {
            for (String anImport : mq.getImportsByTypeName(scId, typeName, convert)) addImport(anImport);
        } catch (Exception ignored) {
        }
    }

    private String ctx() {
        return isFragment ? "requireContext()" : "this";
    }

    private String activity() {
        return isFragment ? "requireActivity()" : "this";
    }

    private String appCtx() {
        return isFragment ? "requireContext().applicationContext" : "applicationContext";
    }

    private String systemService(String service) {
        return (isFragment ? "requireContext()." : "") + "getSystemService(" + service + ")";
    }

    private String fragmentManager() {
        if (isFragment) return appCompat ? "requireActivity().supportFragmentManager" : "requireActivity().fragmentManager";
        return appCompat ? "supportFragmentManager" : "fragmentManager";
    }

    // ------------------------------------------------------------------ variables

    private void addVariables() {
        for (Pair<Integer, String> variable : new ArrayList<>(projectDataManager.k(javaName))) {
            int type = variable.first;
            String value = variable.second == null ? "" : variable.second.trim();
            if (value.isEmpty()) continue;
            switch (type) {
                case 0 -> fields.add("private var " + esc(value) + " = false");
                case 1 -> fields.add("private var " + esc(value) + " = 0.0");
                case 2 -> fields.add("private var " + esc(value) + " = \"\"");
                case 3 -> fields.add("private var " + esc(value) + ": HashMap<String, Any> = HashMap()");
                case 5 -> {
                    // "Type name"
                    int space = value.lastIndexOf(' ');
                    if (space > 0) {
                        fields.add(declareProperty("private", value.substring(0, space).trim(), value.substring(space + 1).trim(), null));
                    } else {
                        fields.add("// Invalid custom variable: " + value);
                    }
                }
                case 6 -> fields.add(customVariableDeclaration(value));
                case 9 -> addImport(value);
                default -> fields.add("// Variable not converted: " + value);
            }
        }
        for (Pair<Integer, String> list : projectDataManager.j(javaName)) {
            String name = esc(list.second);
            switch (list.first) {
                case 1 -> fields.add("private var " + name + " = ArrayList<Double>()");
                case 2 -> fields.add("private var " + name + " = ArrayList<String>()");
                case 3 -> fields.add("private var " + name + " = ArrayList<HashMap<String, Any>>()");
                default -> fields.add("// List not converted: " + list.second);
            }
        }
    }

    /** Type-6 Variables may contain a native Kotlin property. Never translate/re-time its initializer. */
    static String customVariableDeclaration(String value) {
        KotlinPropertyDeclaration property = KotlinPropertyDeclaration.parse(value);
        if (property != null) return property.source;
        String declaration = value.endsWith(";") ? value.substring(0, value.length() - 1) : value;
        String type = CustomVariableUtil.getVariableType(declaration);
        String name = CustomVariableUtil.getVariableName(declaration);
        if (type == null || name == null) return "// Java variable not converted: " + value;
        String modifiers = CustomVariableUtil.getVariableModifier(declaration);
        return declareProperty(modifiers == null ? "private" : modifiers, type, name,
                CustomVariableUtil.getVariableInitializer(declaration));
    }

    /**
     * Converts a Java field declaration to a Kotlin property.
     */
    static String declareProperty(String modifiers, String javaType, String name, String initializer) {
        String mods = modifiers == null ? "" : modifiers;
        String visibility = mods.contains("public") ? "" : mods.contains("protected") ? "protected " : "private ";
        boolean isFinal = mods.contains("final");
        String kotlinType = toKotlinType(javaType);
        String propertyName = esc(name);
        if (initializer != null && !initializer.trim().isEmpty()) {
            String expression = toKotlinExpression(initializer.trim(), kotlinType);
            if (expression != null) {
                return visibility + (isFinal ? "val " : "var ") + propertyName + ": " + kotlinType + " = " + expression;
            }
            return "// TODO: Java initializer not converted: " + initializer.trim() + EOL
                    + visibility + uninitializedProperty(propertyName, kotlinType);
        }
        return visibility + uninitializedProperty(propertyName, kotlinType);
    }

    private static String uninitializedProperty(String name, String kotlinType) {
        String defaultValue = getPrimitiveDefault(kotlinType);
        if (defaultValue != null) {
            return "var " + name + ": " + kotlinType + " = " + defaultValue;
        }
        if (kotlinType.endsWith("?")) {
            return "var " + name + ": " + kotlinType + " = null";
        }
        return "lateinit var " + name + ": " + kotlinType;
    }

    private static String getPrimitiveDefault(String kotlinType) {
        return switch (kotlinType) {
            case "Boolean" -> "false";
            case "Int", "Short", "Byte" -> "0";
            case "Long" -> "0L";
            case "Float" -> "0f";
            case "Double" -> "0.0";
            case "Char" -> "0.toChar()";
            default -> null;
        };
    }

    /**
     * @return A Kotlin version of a Java type, e.g. {@code HashMap<String, Object>} -> {@code HashMap<String, Any>}
     */
    static String toKotlinType(String javaType) {
        if (javaType == null) return "Any";
        String type = javaType.trim();
        if (type.isEmpty()) return "Any";
        int selectIndex = type.indexOf(".Select");
        if (selectIndex > 0) type = type.substring(0, selectIndex);
        if (type.endsWith("...")) type = type.substring(0, type.length() - 3).trim() + "[]";
        if (type.endsWith("[]")) {
            String element = type.substring(0, type.length() - 2).trim();
            return switch (element) {
                case "int" -> "IntArray";
                case "long" -> "LongArray";
                case "double" -> "DoubleArray";
                case "float" -> "FloatArray";
                case "boolean" -> "BooleanArray";
                case "byte" -> "ByteArray";
                case "char" -> "CharArray";
                case "short" -> "ShortArray";
                default -> "Array<" + toKotlinType(element) + ">";
            };
        }
        if (type.equals("?")) return "*";
        if (type.startsWith("? extends ")) return "out " + toKotlinType(type.substring(10));
        if (type.startsWith("? super ")) return "in " + toKotlinType(type.substring(8));
        int genericStart = type.indexOf('<');
        if (genericStart > 0 && type.endsWith(">")) {
            String rawBase = type.substring(0, genericStart).trim();
            String base = switch (rawBase) {
                case "Map", "java.util.Map" -> "MutableMap";
                case "List", "java.util.List" -> "MutableList";
                case "Set", "java.util.Set" -> "MutableSet";
                case "Collection", "java.util.Collection" -> "MutableCollection";
                default -> toKotlinType(rawBase);
            };
            List<String> arguments = splitTopLevel(type.substring(genericStart + 1, type.length() - 1));
            StringBuilder sb = new StringBuilder(base).append('<');
            for (int i = 0; i < arguments.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(toKotlinType(arguments.get(i)));
            }
            return sb.append('>').toString();
        }
        return switch (type) {
            case "boolean", "Boolean" -> "Boolean";
            case "int", "Integer" -> "Int";
            case "long", "Long" -> "Long";
            case "float", "Float" -> "Float";
            case "double", "Double" -> "Double";
            case "short", "Short" -> "Short";
            case "byte", "Byte" -> "Byte";
            case "char", "Character" -> "Char";
            case "Object" -> "Any";
            case "void", "Void" -> "Unit";
            case "Map" -> "HashMap<String, Any>";
            case "List" -> "MutableList<Any>";
            default -> type;
        };
    }

    private static List<String> splitTopLevel(String value) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) {
                parts.add(value.substring(start, i).trim());
                start = i + 1;
            }
        }
        parts.add(value.substring(start).trim());
        return parts;
    }

    /**
     * Best-effort conversion of a simple Java expression (literals, constructor calls, method calls) to Kotlin.
     *
     * @return The Kotlin expression, or null if it can't be converted safely
     */
    static String toKotlinExpression(String javaExpression, String kotlinType) {
        String expression = javaExpression.trim();
        if (expression.isEmpty()) return null;

        // Check for unsupported syntax outside of String literals
        String withoutStrings = expression.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"", "\"\"");
        if (withoutStrings.contains("->") || withoutStrings.contains("?") || withoutStrings.contains("{")
                || withoutStrings.contains("}") || withoutStrings.contains(".class") || withoutStrings.contains("instanceof")
                || withoutStrings.contains("::") || withoutStrings.contains("[") || CAST.matcher(withoutStrings).find()) {
            return null;
        }

        if (kotlinType.equals("Double") && (NUMBER.matcher(expression).matches() || DECIMAL.matcher(expression).matches())) {
            String number = expression.replaceAll("[dDfF]$", "");
            return number.contains(".") ? number : number + ".0";
        }
        if (kotlinType.equals("Float") && DECIMAL.matcher(expression).matches()) {
            return expression.replaceAll("[dDfF]$", "") + "f";
        }
        if (kotlinType.equals("Long") && LONG.matcher(expression).matches()) {
            return expression.replaceAll("[lL]$", "") + "L";
        }

        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < expression.length()) {
            char c = expression.charAt(i);
            if (c == '"') {
                // String literal: copy it, escaping Kotlin String templates
                sb.append('"');
                i++;
                while (i < expression.length()) {
                    char s = expression.charAt(i);
                    if (s == '\\' && i + 1 < expression.length()) {
                        sb.append(s).append(expression.charAt(i + 1));
                        i += 2;
                        continue;
                    }
                    if (s == '$') {
                        sb.append("\\$");
                        i++;
                        continue;
                    }
                    sb.append(s);
                    i++;
                    if (s == '"') break;
                }
                continue;
            }
            if (expression.startsWith("new ", i) && (i == 0 || !Character.isJavaIdentifierPart(expression.charAt(i - 1)))) {
                i += 4;
                while (i < expression.length() && expression.charAt(i) == ' ') i++;
                continue;
            }
            if (c == '<' && i > 0 && Character.isJavaIdentifierPart(expression.charAt(i - 1))) {
                int depth = 0;
                int end = -1;
                for (int j = i; j < expression.length(); j++) {
                    char g = expression.charAt(j);
                    if (g == '<') depth++;
                    else if (g == '>') {
                        depth--;
                        if (depth == 0) {
                            end = j;
                            break;
                        }
                    } else if (!(Character.isJavaIdentifierPart(g) || g == ',' || g == ' ' || g == '.' || g == '?')) {
                        break;
                    }
                }
                if (end > 0) {
                    String arguments = expression.substring(i + 1, end).trim();
                    if (!arguments.isEmpty()) {
                        sb.append(toKotlinType("X<" + arguments + ">").substring(1));
                    }
                    i = end + 1;
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ components

    private void addComponents() {
        int requestCode = 100;
        for (ComponentBean component : projectDataManager.e(javaName)) {
            switch (component.type) {
                case ComponentBean.COMPONENT_TYPE_CAMERA, ComponentBean.COMPONENT_TYPE_FILE_PICKER,
                     ComponentBean.COMPONENT_TYPE_FIREBASE_AUTH_GOOGLE_LOGIN -> {
                    requestCode++;
                    fields.add("private val REQ_CD_" + component.componentId.toUpperCase(Locale.ROOT) + " = " + requestCode);
                }
                default -> {
                }
            }
        }
        for (ComponentBean component : projectDataManager.e(javaName)) {
            addComponent(component);
        }
    }

    private static String param(String value, String fallback) {
        if (value == null || value.isEmpty()) return fallback;
        return value.replace(";", "").replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$");
    }

    private void addComponent(ComponentBean component) {
        String id = component.componentId;
        String name = esc(id);
        String typeName = mq.a(component.type);
        addTypeImports(typeName, null);

        switch (component.type) {
            case ComponentBean.COMPONENT_TYPE_INTENT -> {
                addImport("android.content.Intent");
                fields.add("private var " + name + " = Intent()");
            }
            case ComponentBean.COMPONENT_TYPE_SHAREDPREF -> {
                addImports("android.content.SharedPreferences", "android.app.Activity");
                fields.add("private lateinit var " + name + ": SharedPreferences");
                initializers.add(name + " = " + (isFragment ? "requireContext()." : "") + "getSharedPreferences(\""
                        + param(component.param1, "") + "\", Activity.MODE_PRIVATE)");
            }
            case ComponentBean.COMPONENT_TYPE_CALENDAR -> {
                addImport("java.util.Calendar");
                fields.add("private var " + name + ": Calendar = Calendar.getInstance()");
            }
            case ComponentBean.COMPONENT_TYPE_VIBRATOR -> {
                addImports("android.os.Vibrator", "android.content.Context");
                fields.add("private lateinit var " + name + ": Vibrator");
                initializers.add(name + " = " + systemService("Context.VIBRATOR_SERVICE") + " as Vibrator");
            }
            case ComponentBean.COMPONENT_TYPE_TIMERTASK -> {
                addImports("java.util.Timer", "java.util.TimerTask");
                sharedFields.add("private val _timer = Timer()");
                fields.add("private lateinit var " + name + ": TimerTask");
            }
            case ComponentBean.COMPONENT_TYPE_FIREBASE -> addFirebaseDatabase(component, id, name);
            case ComponentBean.COMPONENT_TYPE_DIALOG -> {
                fields.add("private lateinit var " + name + ": AlertDialog.Builder");
                initializers.add(name + " = AlertDialog.Builder(" + activity() + ")");
            }
            case ComponentBean.COMPONENT_TYPE_MEDIAPLAYER -> {
                addImport("android.media.MediaPlayer");
                fields.add("private lateinit var " + name + ": MediaPlayer");
            }
            case ComponentBean.COMPONENT_TYPE_SOUNDPOOL -> {
                addImport("android.media.SoundPool");
                fields.add("private lateinit var " + name + ": SoundPool");
            }
            case ComponentBean.COMPONENT_TYPE_OBJECTANIMATOR -> {
                addImports("android.animation.ObjectAnimator", "android.animation.Animator");
                fields.add("private val " + name + " = ObjectAnimator()");
                if (hasEvent(id, "onAnimationStart", "onAnimationEnd", "onAnimationCancel", "onAnimationRepeat")) {
                    listeners.add(join(name + ".addListener(object : Animator.AnimatorListener {",
                            "override fun onAnimationStart(_param1: Animator) {", body(id, "onAnimationStart"), "}",
                            "override fun onAnimationEnd(_param1: Animator) {", body(id, "onAnimationEnd"), "}",
                            "override fun onAnimationCancel(_param1: Animator) {", body(id, "onAnimationCancel"), "}",
                            "override fun onAnimationRepeat(_param1: Animator) {", body(id, "onAnimationRepeat"), "}",
                            "})"));
                }
            }
            case ComponentBean.COMPONENT_TYPE_GYROSCOPE -> addGyroscope(id, name);
            case ComponentBean.COMPONENT_TYPE_FIREBASE_AUTH -> addFirebaseAuth(id, name);
            case ComponentBean.COMPONENT_TYPE_INTERSTITIAL_AD -> addInterstitialAd(id, name);
            case ComponentBean.COMPONENT_TYPE_FIREBASE_STORAGE -> addFirebaseStorage(component, id, name);
            case ComponentBean.COMPONENT_TYPE_CAMERA -> addCamera(id, name);
            case ComponentBean.COMPONENT_TYPE_FILE_PICKER -> addFilePicker(component, id, name);
            case ComponentBean.COMPONENT_TYPE_REQUEST_NETWORK -> addRequestNetwork(id, name);
            case ComponentBean.COMPONENT_TYPE_TEXT_TO_SPEECH -> {
                addImport("android.speech.tts.TextToSpeech");
                fields.add("private lateinit var " + name + ": TextToSpeech");
                initializers.add(name + " = TextToSpeech(" + appCtx() + ", null)");
            }
            case ComponentBean.COMPONENT_TYPE_SPEECH_TO_TEXT -> addSpeechToText(id, name);
            case ComponentBean.COMPONENT_TYPE_BLUETOOTH_CONNECT -> addBluetoothConnect(id, name);
            case ComponentBean.COMPONENT_TYPE_LOCATION_MANAGER -> addLocationManager(id, name);
            case ComponentBean.COMPONENT_TYPE_REWARDED_VIDEO_AD -> addRewardedAd(id, name);
            case ComponentBean.COMPONENT_TYPE_PROGRESS_DIALOG -> {
                addImport("android.app.ProgressDialog");
                fields.add("private lateinit var " + name + ": ProgressDialog");
            }
            case ComponentBean.COMPONENT_TYPE_DATE_PICKER_DIALOG -> addDatePickerDialog(id, name);
            case ComponentBean.COMPONENT_TYPE_TIME_PICKER_DIALOG -> {
                addImports("android.app.TimePickerDialog", "java.util.Calendar");
                fields.add("private lateinit var " + name + ": TimePickerDialog");
                fields.add("private lateinit var " + esc(id + "_listener") + ": TimePickerDialog.OnTimeSetListener");
                listeners.add(join(esc(id + "_listener") + " = TimePickerDialog.OnTimeSetListener { _timePicker, _hour, _minute ->",
                        body(id, "onTimeSet"), "}",
                        name + " = TimePickerDialog(" + ctx() + ", " + esc(id + "_listener") + ", Calendar.HOUR_OF_DAY, Calendar.MINUTE, false)"));
            }
            case ComponentBean.COMPONENT_TYPE_NOTIFICATION -> fields.add("private lateinit var " + name + ": Notification");
            case ComponentBean.COMPONENT_TYPE_FRAGMENT_ADAPTER -> addFragmentAdapter(id, name);
            case ComponentBean.COMPONENT_TYPE_FIREBASE_AUTH_PHONE -> {
                addImports("com.google.firebase.auth.PhoneAuthProvider", "com.google.firebase.auth.PhoneAuthCredential",
                        "com.google.firebase.FirebaseException");
                fields.add("private lateinit var " + name + ": PhoneAuthProvider.OnVerificationStateChangedCallbacks");
                fields.add("private var " + esc(id + "_resendToken") + ": PhoneAuthProvider.ForceResendingToken? = null");
                listeners.add(join(name + " = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {",
                        "override fun onVerificationCompleted(_credential: PhoneAuthCredential) {", body(id, "onVerificationCompleted"), "}",
                        "override fun onVerificationFailed(e: FirebaseException) {", "val _exception = e.message", body(id, "onVerificationFailed"), "}",
                        "override fun onCodeSent(_verificationId: String, _token: PhoneAuthProvider.ForceResendingToken) {", body(id, "onCodeSent"), "}",
                        "}"));
            }
            case ComponentBean.COMPONENT_TYPE_FIREBASE_CLOUD_MESSAGE -> {
                // No field in Java either
            }
            case ComponentBean.COMPONENT_TYPE_FIREBASE_AUTH_GOOGLE_LOGIN -> {
                addImports("com.google.android.gms.auth.api.signin.GoogleSignIn",
                        "com.google.android.gms.auth.api.signin.GoogleSignInClient", "android.app.Activity");
                fields.add("private lateinit var " + name + ": GoogleSignInClient");
                activityResultCases.add(join("REQ_CD_" + id.toUpperCase(Locale.ROOT) + " -> if (_resultCode == Activity.RESULT_OK) {",
                        "val _task = GoogleSignIn.getSignedInAccountFromIntent(_data)", body(id, "onAccountPicker"),
                        "} else {", body(id, "onAccountPickerCancelled"), "}"));
            }
            default -> notGenerated.add(id + " (" + typeName + ") - custom component");
        }
    }

    private void addFirebaseDatabase(ComponentBean component, String id, String name) {
        addImports("com.google.firebase.database.FirebaseDatabase", "com.google.firebase.database.DatabaseReference",
                "com.google.firebase.database.ChildEventListener", "com.google.firebase.database.DataSnapshot",
                "com.google.firebase.database.DatabaseError", "com.google.firebase.database.GenericTypeIndicator");
        sharedFields.add("private val _firebase = FirebaseDatabase.getInstance()");
        fields.add("private val " + name + ": DatabaseReference = _firebase.getReference(\"" + param(component.param1, "") + "\")");
        String listener = esc("_" + id + "_child_listener");
        fields.add("private lateinit var " + listener + ": ChildEventListener");
        listeners.add(join(listener + " = object : ChildEventListener {",
                "override fun onChildAdded(_param1: DataSnapshot, _param2: String?) {",
                "val _ind = object : GenericTypeIndicator<HashMap<String, Any>>() {}",
                "val _childKey = _param1.key", "val _childValue = _param1.getValue(_ind)",
                body(id, "onChildAdded"), "}", "",
                "override fun onChildChanged(_param1: DataSnapshot, _param2: String?) {",
                "val _ind = object : GenericTypeIndicator<HashMap<String, Any>>() {}",
                "val _childKey = _param1.key", "val _childValue = _param1.getValue(_ind)",
                body(id, "onChildChanged"), "}",
                "override fun onChildMoved(_param1: DataSnapshot, _param2: String?) {", body(id, "onChildMoved"), "}",
                "override fun onChildRemoved(_param1: DataSnapshot) {",
                "val _ind = object : GenericTypeIndicator<HashMap<String, Any>>() {}",
                "val _childKey = _param1.key", "val _childValue = _param1.getValue(_ind)",
                body(id, "onChildRemoved"), "}",
                "override fun onCancelled(_param1: DatabaseError) {",
                "val _errorCode = _param1.code", "val _errorMessage = _param1.message",
                body(id, "onCancelled"), "}",
                "}",
                name + ".addChildEventListener(" + listener + ")"));
    }

    private void addGyroscope(String id, String name) {
        addImports("android.hardware.Sensor", "android.hardware.SensorEvent", "android.hardware.SensorEventListener",
                "android.hardware.SensorManager", "android.content.Context");
        String listener = esc("_" + id + "_sensor_listener");
        fields.add("private lateinit var " + name + ": SensorManager");
        fields.add("private lateinit var " + listener + ": SensorEventListener");
        initializers.add(join(name + " = " + systemService("Context.SENSOR_SERVICE") + " as SensorManager",
                "if (" + name + ".getDefaultSensor(Sensor.TYPE_GYROSCOPE) == null) {",
                "SketchwareUtil.showMessage(" + appCtx() + ", \"Gyroscope is not supported on this device\")",
                "}"));
        listeners.add(join(listener + " = object : SensorEventListener {",
                "override fun onSensorChanged(_param1: SensorEvent) {",
                "val _rotationMatrix = FloatArray(16)",
                "SensorManager.getRotationMatrixFromVector(_rotationMatrix, _param1.values)",
                "val _remappedRotationMatrix = FloatArray(16)",
                "SensorManager.remapCoordinateSystem(_rotationMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, _remappedRotationMatrix)",
                "val _orientations = FloatArray(3)",
                "SensorManager.getOrientation(_remappedRotationMatrix, _orientations)",
                "for (_i in 0 until 3) {",
                "_orientations[_i] = Math.toDegrees(_orientations[_i].toDouble()).toFloat()",
                "}",
                "val _x = _orientations[0].toDouble()",
                "val _y = _orientations[1].toDouble()",
                "val _z = _orientations[2].toDouble()",
                body(id, "onSensorChanged"), "}",
                "override fun onAccuracyChanged(_param1: Sensor?, _param2: Int) {", body(id, "onAccuracyChanged"), "}",
                "}",
                name + ".registerListener(" + listener + ", " + name + ".getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR), SensorManager.SENSOR_DELAY_NORMAL)"));
    }

    private void addFirebaseAuth(String id, String name) {
        addImports("com.google.firebase.auth.FirebaseAuth", "com.google.firebase.auth.AuthResult",
                "com.google.android.gms.tasks.OnCompleteListener", "com.google.android.gms.tasks.Task");
        fields.add("private lateinit var " + name + ": FirebaseAuth");
        initializers.add(name + " = FirebaseAuth.getInstance()");
        String[][] authListeners = {
                {"_" + id + "_create_user_listener", "AuthResult", "onCreateUserComplete"},
                {"_" + id + "_sign_in_listener", "AuthResult", "onSignInUserComplete"},
                {"_" + id + "_reset_password_listener", "Void", "onResetPasswordEmailSent"},
                {id + "_updateEmailListener", "Void", "onUpdateEmailComplete"},
                {id + "_updatePasswordListener", "Void", "onUpdatePasswordComplete"},
                {id + "_emailVerificationSentListener", "Void", "onEmailVerificationSent"},
                {id + "_deleteUserListener", "Void", "onDeleteUserComplete"},
                {id + "_updateProfileListener", "Void", "onUpdateProfileComplete"},
                {id + "_phoneAuthListener", "AuthResult", "signInWithPhoneAuthComplete"},
                {id + "_googleSignInListener", "AuthResult", "onGoogleSignIn"},
        };
        StringBuilder sb = new StringBuilder();
        for (String[] authListener : authListeners) {
            String listener = esc(authListener[0]);
            fields.add("private lateinit var " + listener + ": OnCompleteListener<" + authListener[1] + ">");
            boolean onlySuccess = authListener[2].equals("onResetPasswordEmailSent");
            sb.append(join(listener + " = OnCompleteListener<" + authListener[1] + "> { _param1 ->",
                    "val _success = _param1.isSuccessful",
                    onlySuccess ? "" : "val _errorMessage = _param1.exception?.message ?: \"\"",
                    body(id, authListener[2]), "}"));
        }
        listeners.add(sb.toString());
    }

    private void addFullScreenContentCallback(String id, String name, StringBuilder sb) {
        String callback = esc("_" + id + "_full_screen_content_callback");
        fields.add("private lateinit var " + callback + ": FullScreenContentCallback");
        sb.append(join(callback + " = object : FullScreenContentCallback() {",
                "override fun onAdDismissedFullScreenContent() {", name + " = null", body(id, "onAdDismissedFullScreenContent"), "}",
                "override fun onAdFailedToShowFullScreenContent(_adError: AdError) {", name + " = null",
                "val _errorCode = _adError.code", "val _errorMessage = _adError.message",
                body(id, "onAdFailedToShowFullScreenContent"), "}",
                "override fun onAdShowedFullScreenContent() {", body(id, "onAdShowedFullScreenContent"), "}",
                "}"));
    }

    private void addInterstitialAd(String id, String name) {
        addImports("com.google.android.gms.ads.AdRequest", "com.google.android.gms.ads.interstitial.InterstitialAd",
                "com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback", "com.google.android.gms.ads.AdError",
                "com.google.android.gms.ads.FullScreenContentCallback", "com.google.android.gms.ads.LoadAdError");
        String unitId = buildConfig == null || buildConfig.isDebugBuild ? "ca-app-pub-3940256099942544/1033173712" : buildConfig.interstitialAdUnitId;
        sharedFields.add("private var _ad_unit_id = \"" + param(unitId, "") + "\"");
        fields.add("private var " + name + ": InterstitialAd? = null");
        String loadCallback = esc("_" + id + "_interstitial_ad_load_callback");
        fields.add("private lateinit var " + loadCallback + ": InterstitialAdLoadCallback");
        StringBuilder sb = new StringBuilder();
        sb.append(join(loadCallback + " = object : InterstitialAdLoadCallback() {",
                "override fun onAdLoaded(_param1: InterstitialAd) {", name + " = _param1",
                "_param1.setFullScreenContentCallback(" + esc("_" + id + "_full_screen_content_callback") + ")",
                body(id, "onInterstitialAdLoaded"), "}",
                "override fun onAdFailedToLoad(_param1: LoadAdError) {",
                "val _errorCode = _param1.code", "val _errorMessage = _param1.message",
                body(id, "onInterstitialAdFailedToLoad"), "}",
                "}"));
        addFullScreenContentCallback(id, name, sb);
        listeners.add(sb.toString());
    }

    private void addRewardedAd(String id, String name) {
        addImports("com.google.android.gms.ads.AdRequest", "com.google.android.gms.ads.rewarded.RewardedAd",
                "com.google.android.gms.ads.rewarded.RewardedAdLoadCallback", "com.google.android.gms.ads.OnUserEarnedRewardListener",
                "com.google.android.gms.ads.AdError", "com.google.android.gms.ads.FullScreenContentCallback",
                "com.google.android.gms.ads.LoadAdError");
        String unitId = buildConfig == null || buildConfig.isDebugBuild ? "ca-app-pub-3940256099942544/5224354917" : buildConfig.rewardAdUnitId;
        sharedFields.add("private var _reward_ad_unit_id = \"" + param(unitId, "") + "\"");
        fields.add("private var " + name + ": RewardedAd? = null");
        String reward = esc("_" + id + "_on_user_earned_reward_listener");
        String loadCallback = esc("_" + id + "_rewarded_ad_load_callback");
        fields.add("private lateinit var " + reward + ": OnUserEarnedRewardListener");
        fields.add("private lateinit var " + loadCallback + ": RewardedAdLoadCallback");
        StringBuilder sb = new StringBuilder();
        sb.append(join(loadCallback + " = object : RewardedAdLoadCallback() {",
                "override fun onAdLoaded(_param1: RewardedAd) {", name + " = _param1",
                "_param1.setFullScreenContentCallback(" + esc("_" + id + "_full_screen_content_callback") + ")",
                body(id, "onRewardAdLoaded"), "}",
                "override fun onAdFailedToLoad(_param1: LoadAdError) {",
                "val _errorCode = _param1.code", "val _errorMessage = _param1.message",
                body(id, "onRewardAdFailedToLoad"), "}",
                "}"));
        addFullScreenContentCallback(id, name, sb);
        sb.append(join(reward + " = OnUserEarnedRewardListener { _param1 ->",
                "val _rewardAmount = _param1.amount", "val _rewardType = _param1.type",
                body(id, "onUserEarnedReward"), "}"));
        listeners.add(sb.toString());
    }

    private void addFirebaseStorage(ComponentBean component, String id, String name) {
        addImports("com.google.firebase.storage.FirebaseStorage", "com.google.firebase.storage.StorageReference",
                "com.google.firebase.storage.FileDownloadTask", "com.google.firebase.storage.UploadTask",
                "com.google.firebase.storage.OnProgressListener", "com.google.android.gms.tasks.OnSuccessListener",
                "com.google.android.gms.tasks.OnFailureListener", "com.google.android.gms.tasks.OnCompleteListener",
                "android.net.Uri");
        sharedFields.add("private val _firebase_storage = FirebaseStorage.getInstance()");
        fields.add("private val " + name + ": StorageReference = _firebase_storage.getReference(\"" + param(component.param1, "") + "\")");
        String uploadSuccess = esc("_" + id + "_upload_success_listener");
        String downloadSuccess = esc("_" + id + "_download_success_listener");
        String deleteSuccess = esc("_" + id + "_delete_success_listener");
        String uploadProgress = esc("_" + id + "_upload_progress_listener");
        String downloadProgress = esc("_" + id + "_download_progress_listener");
        String failure = esc("_" + id + "_failure_listener");
        fields.add("private lateinit var " + uploadSuccess + ": OnCompleteListener<Uri>");
        fields.add("private lateinit var " + downloadSuccess + ": OnSuccessListener<FileDownloadTask.TaskSnapshot>");
        fields.add("private lateinit var " + deleteSuccess + ": OnSuccessListener<Any>");
        fields.add("private lateinit var " + uploadProgress + ": OnProgressListener<UploadTask.TaskSnapshot>");
        fields.add("private lateinit var " + downloadProgress + ": OnProgressListener<FileDownloadTask.TaskSnapshot>");
        fields.add("private lateinit var " + failure + ": OnFailureListener");
        listeners.add(join(
                uploadProgress + " = OnProgressListener<UploadTask.TaskSnapshot> { _param1 ->",
                "val _progressValue = (100.0 * _param1.bytesTransferred) / _param1.totalByteCount",
                body(id, "onUploadProgress"), "}",
                downloadProgress + " = OnProgressListener<FileDownloadTask.TaskSnapshot> { _param1 ->",
                "val _progressValue = (100.0 * _param1.bytesTransferred) / _param1.totalByteCount",
                body(id, "onDownloadProgress"), "}",
                uploadSuccess + " = OnCompleteListener<Uri> { _param1 ->",
                "val _downloadUrl = _param1.result.toString()",
                body(id, "onUploadSuccess"), "}",
                downloadSuccess + " = OnSuccessListener<FileDownloadTask.TaskSnapshot> { _param1 ->",
                "val _totalByteCount = _param1.totalByteCount",
                body(id, "onDownloadSuccess"), "}",
                deleteSuccess + " = OnSuccessListener<Any> { _param1 ->",
                body(id, "onDeleteSuccess"), "}",
                failure + " = OnFailureListener { _param1 ->",
                "val _message = _param1.message",
                body(id, "onFailure"), "}"));
    }

    private void addCamera(String id, String name) {
        addImports("android.content.Intent", "android.net.Uri", "android.provider.MediaStore", "android.os.Build",
                "androidx.core.content.FileProvider", "java.io.File", "android.app.Activity");
        String file = esc("_file_" + id);
        String uri = esc("_uri_" + id);
        fields.add("private val " + name + " = Intent(MediaStore.ACTION_IMAGE_CAPTURE)");
        fields.add("private lateinit var " + file + ": File");
        initializers.add(join(file + " = FileUtil.createNewPictureFile(" + appCtx() + ")",
                "val " + uri + ": Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {",
                "FileProvider.getUriForFile(" + appCtx() + ", " + appCtx() + ".packageName + \".provider\", " + file + ")",
                "} else {",
                "Uri.fromFile(" + file + ")",
                "}",
                name + ".putExtra(MediaStore.EXTRA_OUTPUT, " + uri + ")",
                name + ".addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)"));
        activityResultCases.add(join("REQ_CD_" + id.toUpperCase(Locale.ROOT) + " -> if (_resultCode == Activity.RESULT_OK) {",
                "val _filePath = " + file + ".absolutePath", body(id, "onPictureTaken"),
                "} else {", body(id, "onPictureTakenCancel"), "}"));
    }

    private void addFilePicker(ComponentBean component, String id, String name) {
        addImports("android.content.Intent", "android.app.Activity");
        fields.add("private val " + name + " = Intent(Intent.ACTION_GET_CONTENT)");
        initializers.add(join(name + ".type = \"" + param(component.param1, "*/*") + "\"",
                name + ".putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)"));
        activityResultCases.add(join("REQ_CD_" + id.toUpperCase(Locale.ROOT) + " -> if (_resultCode == Activity.RESULT_OK) {",
                "val _filePath = ArrayList<String>()",
                "if (_data != null) {",
                "val _clipData = _data.clipData",
                "if (_clipData != null) {",
                "for (_index in 0 until _clipData.itemCount) {",
                "val _item = _clipData.getItemAt(_index)",
                "_filePath.add(FileUtil.convertUriToFilePath(" + appCtx() + ", _item.uri))",
                "}",
                "} else if (_data.data != null) {",
                "_filePath.add(FileUtil.convertUriToFilePath(" + appCtx() + ", _data.data))",
                "}",
                "}",
                body(id, "onFilesPicked"),
                "} else {", body(id, "onFilesPickedCancel"), "}"));
    }

    private void addRequestNetwork(String id, String name) {
        String listener = esc("_" + id + "_request_listener");
        fields.add("private lateinit var " + name + ": RequestNetwork");
        fields.add("private lateinit var " + listener + ": RequestNetwork.RequestListener");
        initializers.add(name + " = RequestNetwork(" + activity() + ")");
        listeners.add(join(listener + " = object : RequestNetwork.RequestListener {",
                "override fun onResponse(_param1: String, _param2: String, _param3: HashMap<String, Any>) {",
                "val _tag = _param1", "val _response = _param2", "val _responseHeaders = _param3",
                body(id, "onResponse"), "}",
                "override fun onErrorResponse(_param1: String, _param2: String) {",
                "val _tag = _param1", "val _message = _param2",
                body(id, "onErrorResponse"), "}",
                "}"));
    }

    private void addSpeechToText(String id, String name) {
        addImports("android.speech.SpeechRecognizer", "android.speech.RecognizerIntent", "android.speech.RecognitionListener");
        fields.add("private lateinit var " + name + ": SpeechRecognizer");
        initializers.add(name + " = SpeechRecognizer.createSpeechRecognizer(" + ctx() + ")");
        if (hasEvent(id, "onSpeechResult", "onSpeechError")) {
            listeners.add(join(name + ".setRecognitionListener(object : RecognitionListener {",
                    "override fun onReadyForSpeech(_param1: Bundle?) {", "}",
                    "override fun onBeginningOfSpeech() {", "}",
                    "override fun onRmsChanged(_param1: Float) {", "}",
                    "override fun onBufferReceived(_param1: ByteArray?) {", "}",
                    "override fun onEndOfSpeech() {", "}",
                    "override fun onPartialResults(_param1: Bundle?) {", "}",
                    "override fun onEvent(_param1: Int, _param2: Bundle?) {", "}",
                    "override fun onResults(_param1: Bundle?) {",
                    "val _results = _param1?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: ArrayList<String>()",
                    "val _result = if (_results.isEmpty()) \"\" else _results[0]",
                    body(id, "onSpeechResult"), "}",
                    "override fun onError(_param1: Int) {",
                    "val _errorMessage = when (_param1) {",
                    "SpeechRecognizer.ERROR_AUDIO -> \"audio error\"",
                    "SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> \"speech timeout\"",
                    "SpeechRecognizer.ERROR_NO_MATCH -> \"speech no match\"",
                    "SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> \"recognizer busy\"",
                    "SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> \"recognizer insufficient permissions\"",
                    "else -> \"recognizer other error\"",
                    "}",
                    body(id, "onSpeechError"), "}",
                    "})"));
        }
    }

    private void addBluetoothConnect(String id, String name) {
        String listener = esc("_" + id + "_bluetooth_connection_listener");
        fields.add("private lateinit var " + name + ": BluetoothConnect");
        fields.add("private lateinit var " + listener + ": BluetoothConnect.BluetoothConnectionListener");
        initializers.add(name + " = BluetoothConnect(" + activity() + ")");
        listeners.add(join(listener + " = object : BluetoothConnect.BluetoothConnectionListener {",
                "override fun onConnected(_param1: String, _param2: HashMap<String, Any>) {",
                "val _tag = _param1", "val _deviceData = _param2", body(id, "onConnected"), "}",
                "override fun onDataReceived(_param1: String, _param2: ByteArray, _param3: Int) {",
                "val _tag = _param1", "val _data = String(_param2, 0, _param3)", body(id, "onDataReceived"), "}",
                "override fun onDataSent(_param1: String, _param2: ByteArray) {",
                "val _tag = _param1", "val _data = String(_param2)", body(id, "onDataSent"), "}",
                "override fun onConnectionError(_param1: String, _param2: String, _param3: String) {",
                "val _tag = _param1", "val _connectionState = _param2", "val _errorMessage = _param3",
                body(id, "onConnectionError"), "}",
                "override fun onConnectionStopped(_param1: String) {",
                "val _tag = _param1", body(id, "onConnectionStopped"), "}",
                "}"));
    }

    private void addLocationManager(String id, String name) {
        addImports("android.location.Location", "android.location.LocationManager", "android.location.LocationListener",
                "android.content.Context");
        String listener = esc("_" + id + "_location_listener");
        fields.add("private lateinit var " + name + ": LocationManager");
        fields.add("private lateinit var " + listener + ": LocationListener");
        initializers.add(name + " = " + systemService("Context.LOCATION_SERVICE") + " as LocationManager");
        listeners.add(join(listener + " = object : LocationListener {",
                "override fun onLocationChanged(_param1: Location) {",
                "val _lat = _param1.latitude", "val _lng = _param1.longitude", "val _acc = _param1.accuracy.toDouble()",
                body(id, "onLocationChanged"), "}",
                "@Deprecated(\"Deprecated in Java\")",
                "override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {", "}",
                "override fun onProviderEnabled(provider: String) {", "}",
                "override fun onProviderDisabled(provider: String) {", "}",
                "}"));
    }

    private void addDatePickerDialog(String id, String name) {
        addImports("android.app.DatePickerDialog", "android.app.Dialog", "java.util.Calendar");
        fields.add("private lateinit var " + name + ": DatePickerDialog");
        initializers.add(name + " = DatePickerDialog(" + ctx() + ")");
        if (!datePickerFragmentAdded) {
            datePickerFragmentAdded = true;
            addImport(appCompat ? "androidx.fragment.app.DialogFragment" : "android.app.DialogFragment");
            innerClasses.add(join("class DatePickerFragment : DialogFragment(), DatePickerDialog.OnDateSetListener {",
                    "override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {",
                    "val c = Calendar.getInstance()",
                    "val year = c.get(Calendar.YEAR)",
                    "val month = c.get(Calendar.MONTH)",
                    "val day = c.get(Calendar.DAY_OF_MONTH)",
                    "return DatePickerDialog(requireActivity(), this, year, month, day)",
                    "}", "",
                    "override fun onDateSet(_datePicker: DatePicker, _year: Int, _month: Int, _day: Int) {",
                    body(id, "onDateSet"), "}",
                    "}"));
        } else {
            body(id, "onDateSet");
        }
    }

    private void addFragmentAdapter(String id, String name) {
        addImports("androidx.fragment.app.FragmentStatePagerAdapter", "androidx.fragment.app.FragmentManager",
                "androidx.fragment.app.Fragment", "android.content.Context");
        String className = Lx.a(id + "Fragment", false);
        fields.add("private lateinit var " + name + ": " + className);
        initializers.add(name + " = " + className + "(" + appCtx() + ", " + fragmentManager() + ")");
        innerClasses.add(join("inner class " + className + "(var context: Context, manager: FragmentManager) : FragmentStatePagerAdapter(manager) {",
                "// This class is deprecated, you should migrate to ViewPager2:",
                "// https://developer.android.com/reference/androidx/viewpager2/widget/ViewPager2",
                "private var tabCount = 0", "",
                "fun setTabCount(tabCount: Int) {", "this.tabCount = tabCount", "}", "",
                "override fun getCount(): Int {", "return tabCount", "}", "",
                "override fun getPageTitle(_position: Int): CharSequence? {", body(id, "onTabAdded"), "return \"\"", "}", "",
                "override fun getItem(_position: Int): Fragment {", body(id, "onFragmentAdded"), "return Fragment()", "}",
                "}"));
    }

    // ------------------------------------------------------------------ More Blocks

    private void addMoreBlocks() {
        for (Pair<String, String> moreBlock : projectDataManager.i(javaName)) {
            moreBlocks.add(generateMoreBlock(moreBlock.first, moreBlock.second));
        }
    }

    /**
     * Kotlin version of {@link Lx#getMoreBlockCode(String, String, String)}.
     */
    private String generateMoreBlock(String moreBlockName, String spec) {
        String functionName = "_" + ReturnMoreblockManager.getMbName(moreBlockName);
        StringBuilder parameters = new StringBuilder();
        for (String parameterSpec : FB.c(spec)) {
            if (parameterSpec.length() < 2 || parameterSpec.charAt(0) != '%') continue;
            char parameterType = parameterSpec.charAt(1);
            String parameter;
            switch (parameterType) {
                case 'b' -> parameter = "_" + parameterSpec.substring(3) + ": Boolean";
                case 'd' -> parameter = "_" + parameterSpec.substring(3) + ": Double";
                case 's' -> parameter = "_" + parameterSpec.substring(3) + ": String";
                case 'm' -> {
                    int lastIndexOfPeriod = parameterSpec.lastIndexOf('.');
                    if (lastIndexOfPeriod <= 3) continue;
                    String typeName = mq.b(parameterSpec.substring(3, lastIndexOfPeriod));
                    String javaType = mq.e(typeName);
                    addTypeImports(typeName, null);
                    parameter = "_" + parameterSpec.substring(lastIndexOfPeriod + 1) + ": " + toKotlinType(javaType);
                }
                default -> {
                    continue;
                }
            }
            if (parameters.length() > 0) parameters.append(", ");
            parameters.append(parameter);
        }

        String[] callback = pro.sketchware.importer.KotlinCallbackBody.signature(
                projectDataManager.a(javaName, moreBlockName + "_moreBlock"));
        if (callback != null) {
            return "private fun " + functionName + "(): (" + callback[1] + ") -> Unit {" + EOL
                    + "return { " + callback[0] + ": " + callback[1] + " ->" + EOL
                    + blockComment(moreBlockName, "moreBlock") + EOL + "}" + EOL + "}" + EOL;
        }

        String javaReturnType = ReturnMoreblockManager.getMbTypeCode(moreBlockName);
        boolean hasReturn = !(javaReturnType.equals("void") || javaReturnType.trim().isEmpty());
        String returnType = hasReturn ? toKotlinType(javaReturnType) : null;
        String body = blockComment(moreBlockName, "moreBlock");
        StringBuilder sb = new StringBuilder();
        sb.append("fun ").append(functionName).append("(").append(parameters).append(")");
        if (hasReturn) sb.append(": ").append(returnType);
        sb.append(" {").append(EOL);
        if (!body.isEmpty()) sb.append(body).append(EOL);
        if (hasReturn) sb.append("return ").append(getDefaultReturnValue(returnType)).append(EOL);
        sb.append("}").append(EOL);
        return sb.toString();
    }

    private static String getDefaultReturnValue(String kotlinType) {
        String primitive = getPrimitiveDefault(kotlinType);
        if (primitive != null) return primitive;
        if (kotlinType.equals("String")) return "\"\"";
        if (kotlinType.startsWith("HashMap")) return "HashMap()";
        if (kotlinType.startsWith("ArrayList")) return "ArrayList()";
        if (kotlinType.endsWith("?")) return "null";
        return "TODO(\"Return a value\")";
    }

    // ------------------------------------------------------------------ adapters

    private void addAdapters() {
        for (ViewBean viewBean : projectDataManager.f(projectFileBean.getXmlName())) {
            innerClasses.add(generateAdapter(viewBean));
        }
    }

    private String getItemViewsCode(String itemLayoutName) {
        StringBuilder sb = new StringBuilder();
        if (isViewBindingEnabled) return "";
        Ox ox = buildConfig == null ? null : new Ox(buildConfig, projectFileBean);
        for (ViewBean bean : projectDataManager.d(ProjectFileBean.getXmlName(itemLayoutName))) {
            if ("include".equals(bean.convert)) continue;
            if (ox != null && ox.readAttributesToReplace(bean).contains("android:id")) continue;
            String convert = bean.convert == null ? "" : bean.convert;
            String type = Jx.WIDGET_NAME_PATTERN.matcher(convert).replaceAll("");
            if (type.isEmpty()) type = bean.getClassInfo().getClassName();
            if (type.equals("include") || type.equals("#")) continue;
            addTypeImports(type, convert);
            sb.append("val ").append(esc(bean.id)).append(" = _view.findViewById<").append(type)
                    .append(">(R.id.").append(bean.id).append(")").append(EOL);
        }
        return sb.toString();
    }

    private String generateAdapter(ViewBean viewBean) {
        String itemLayout = viewBean.customView;
        String className = Lx.a(viewBean.id, isViewBindingEnabled);
        String bindingName = ViewBindingBuilder.generateFileNameForLayout(itemLayout);
        String onBind = blockComment(viewBean.id, "onBindCustomView");
        usedEvents.add(viewBean.id + " onBindCustomView");
        String views = getItemViewsCode(itemLayout);
        String data = "ArrayList<HashMap<String, Any>>";

        if (viewBean.type == ViewBeans.VIEW_TYPE_WIDGET_RECYCLERVIEW) {
            addImports("androidx.recyclerview.widget.RecyclerView", "androidx.recyclerview.widget.LinearLayoutManager");
            return join("inner class " + className + "(var _data: " + data + ") : RecyclerView.Adapter<" + className + ".ViewHolder>() {", "",
                    "override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {",
                    "val _inflater = layoutInflater",
                    "val _v = _inflater.inflate(R.layout." + itemLayout + ", null)",
                    "val _lp = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)",
                    "_v.layoutParams = _lp",
                    "return ViewHolder(_v)",
                    "}", "",
                    "override fun onBindViewHolder(_holder: ViewHolder, _position: Int) {",
                    "val _view = _holder.itemView",
                    isViewBindingEnabled ? "val binding = " + bindingName + ".bind(_view)" : "",
                    views, onBind,
                    "}", "",
                    "override fun getItemCount(): Int {", "return _data.size", "}", "",
                    "inner class ViewHolder(v: View) : RecyclerView.ViewHolder(v)",
                    "}");
        }
        if (viewBean.type == ViewBeans.VIEW_TYPE_LAYOUT_VIEWPAGER) {
            addImport("androidx.viewpager.widget.PagerAdapter");
            String pageTitle = hasTabTitleEvent ? "return onTabLayoutNewTabAdded(pos)"
                    : "// Use the Activity Event (onTabLayoutNewTabAdded) in order to use this method" + EOL + "return \"page $pos\"";
            return join("inner class " + className + "(var _data: " + data + ") : PagerAdapter() {", "",
                    "var _context: Context = " + appCtx(), "",
                    "constructor(_ctx: Context, _arr: " + data + ") : this(_arr) {", "_context = _ctx", "}", "",
                    "override fun getCount(): Int {", "return _data.size", "}", "",
                    "override fun isViewFromObject(_view: View, _object: Any): Boolean {", "return _view === _object", "}", "",
                    "override fun destroyItem(_container: ViewGroup, _position: Int, _object: Any) {",
                    "_container.removeView(_object as View)", "}", "",
                    "override fun getItemPosition(_object: Any): Int {", "return super.getItemPosition(_object)", "}", "",
                    "override fun getPageTitle(pos: Int): CharSequence? {", pageTitle, "}", "",
                    "override fun instantiateItem(_container: ViewGroup, _position: Int): Any {",
                    isViewBindingEnabled
                            ? "val binding = " + bindingName + ".inflate(LayoutInflater.from(_context), _container, false)" + EOL + "val _view = binding.root"
                            : "val _view = LayoutInflater.from(_context).inflate(R.layout." + itemLayout + ", _container, false)",
                    views, onBind,
                    "_container.addView(_view)",
                    "return _view",
                    "}",
                    "}");
        }
        // ListView, GridView, Spinner
        return join("inner class " + className + "(var _data: " + data + ") : BaseAdapter() {", "",
                "override fun getCount(): Int {", "return _data.size", "}", "",
                "override fun getItem(_index: Int): HashMap<String, Any> {", "return _data[_index]", "}", "",
                "override fun getItemId(_index: Int): Long {", "return _index.toLong()", "}", "",
                "override fun getView(_position: Int, _v: View?, _container: ViewGroup?): View {",
                isViewBindingEnabled
                        ? "val binding = " + bindingName + ".inflate(layoutInflater)" + EOL + "val _view = binding.root"
                        : "val _inflater = layoutInflater" + EOL + "val _view = _v ?: _inflater.inflate(R.layout." + itemLayout + ", null)",
                views, onBind,
                "return _view",
                "}",
                "}");
    }

    static List<String> asList(String... values) {
        return new ArrayList<>(Arrays.asList(values));
    }
}
