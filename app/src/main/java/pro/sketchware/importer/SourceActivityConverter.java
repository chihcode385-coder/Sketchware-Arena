package pro.sketchware.importer;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.EventBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the source of a Kotlin Activity (or a Java Activity JavaParser couldn't handle) into a
 * Sketchware screen without a full parser:
 * <ul>
 *     <li>the statements of onCreate become "add source directly" blocks of the onCreate event,</li>
 *     <li>findViewById / ViewBinding references are mapped to the views of the Designer layout,</li>
 *     <li>simple click listeners become onClick events,</li>
 *     <li>every other class member is kept 1:1 with "Custom Variable" blocks.</li>
 * </ul>
 * Kotlin declarations outside the class (top level functions, constants, other classes) are returned in
 * {@link #topLevelCode} so they can be written to a companion .kt file.
 * <p>
 * Pure Java, no Android APIs.
 */
public class SourceActivityConverter {

    private static final Set<String> KOTLIN_RESERVED = Set.of("initialize", "initializeLogic", "onCreate");
    private static final Set<String> JAVA_RESERVED = Set.of("initialize", "initializeLogic", "showMessage",
            "getLocationX", "getLocationY", "getRandom", "getCheckedItemPositionsToArray", "getDip",
            "getDisplayWidthPixels", "getDisplayHeightPixels", "getAllKeysFromMap");

    private final JavaLogicConverter.Context ctx;
    private final boolean kotlin;
    private final JavaLogicConverter.Result result = new JavaLogicConverter.Result();
    private final List<String> rawMembers = new ArrayList<>();
    private final Set<String> onCreateLocals = new HashSet<>();
    private StructuredMemberImporter structured;

    /** Kotlin code found outside the activity class, null if there is none. */
    public String topLevelCode;
    /** Imports of the original file (after renames), for {@link #topLevelCode}. */
    public final List<String> topLevelImports = new ArrayList<>();

    public SourceActivityConverter(JavaLogicConverter.Context ctx, boolean kotlin) {
        this.ctx = ctx;
        this.kotlin = kotlin;
    }

    public JavaLogicConverter.Result getResult() {
        return result;
    }

    // ------------------------------------------------------------------ entry point

    public JavaLogicConverter.Result convert(String source, String originalSimpleName) throws ConversionException {
        String src = source.replace("\r\n", "\n");
        src = JavaLogicConverter.rewriteReferences(src, ctx.fqcnRenames, ctx.classRenames);
        src = renameLayouts(src);

        char[] m = mask(src, kotlin);
        String masked = new String(m);
        Matcher cls = Pattern.compile("\\bclass\\s+" + Pattern.quote(renamedSimpleName(originalSimpleName)) + "\\b").matcher(masked);
        if (!cls.find()) {
            throw new ConversionException("Class " + originalSimpleName + " not found in its source file");
        }
        int open = findBodyStart(m, cls.end());
        if (open < 0) throw new ConversionException("Class " + originalSimpleName + " has no body");
        ActivityInheritanceImporter.header(src.substring(cls.end(), open), kotlin, result);
        int close = matching(m, open);
        if (close < 0) throw new ConversionException("Unbalanced braces in " + originalSimpleName);

        // Declaration start: back up over modifiers/annotations on the same "line"
        int declStart = lineStart(masked, cls.start());

        // ---------------------------------------------------------------- imports and top level code
        String originalPackage = "";
        Matcher pkg = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;?").matcher(masked);
        if (pkg.find()) originalPackage = pkg.group(1);
        convertImports(src, masked, declStart, originalPackage);
        String before = stripHeader(src.substring(0, declStart), masked.substring(0, declStart));
        String after = src.substring(close + 1);
        if (kotlin) {
            String top = (before + "\n" + after).trim();
            if (!isBlankCode(top)) {
                topLevelCode = top.replaceAll("(?m)^private\\s+", "internal ");
                result.notes.add("Top level declarations of " + originalSimpleName + ".kt moved to "
                        + ctx.activityName + "Extras.kt");
            }
        } else {
            for (String extra : List.of(before.trim(), after.trim())) {
                if (!isBlankCode(extra)) {
                    addRawMember(extra.replaceAll("(?m)^public\\s+", ""));
                    result.warnings.add("Extra top-level types moved inside " + ctx.activityName);
                }
            }
        }

        // ---------------------------------------------------------------- members
        List<String> members = new ArrayList<>();
        for (int[] r : split(m, open + 1, close)) {
            String text = src.substring(r[0], r[1]).trim();
            if (!text.isEmpty()) members.add(text);
        }

        String onCreate = null;
        String savedStateName = "savedInstanceState";
        Pattern onCreatePattern = kotlin
                ? Pattern.compile("\\bfun\\s+onCreate\\s*\\(\\s*(\\w+)\\s*:\\s*(?:android\\.os\\.)?Bundle\\?\\s*\\)")
                : Pattern.compile("\\bvoid\\s+onCreate\\s*\\(\\s*(?:final\\s+)?(?:@\\w+\\s+)?(?:android\\.os\\.)?Bundle\\s+(\\w+)\\s*\\)");
        for (String member : members) {
            Matcher om = onCreatePattern.matcher(new String(mask(member, kotlin)));
            if (om.find()) {
                onCreate = member;
                savedStateName = om.group(1);
                break;
            }
        }
        if (onCreate != null) members.remove(onCreate);
        else result.warnings.add(originalSimpleName + " has no onCreate(Bundle) method");

        // ---------------------------------------------------------------- onCreate statements
        List<String> statements = new ArrayList<>();
        if (onCreate != null) {
            char[] om = mask(onCreate, kotlin);
            int bodyOpen = -1;
            Matcher sig = onCreatePattern.matcher(new String(om));
            if (sig.find()) bodyOpen = indexOf(om, '{', sig.end());
            int bodyClose = bodyOpen < 0 ? -1 : matching(om, bodyOpen);
            if (bodyOpen < 0 || bodyClose < 0) {
                throw new ConversionException("Couldn't read the body of " + originalSimpleName + ".onCreate");
            }
            for (int[] r : split(om, bodyOpen + 1, bodyClose)) {
                String text = onCreate.substring(r[0], r[1]).trim();
                if (!text.isEmpty()) statements.add(text);
            }
        }

        Map<String, String> renames = new LinkedHashMap<>();
        String bindingName = null;
        List<String> logic = new ArrayList<>();
        for (String stmt : statements) {
            String flat = new String(mask(stmt, kotlin)).trim();
            if (flat.matches("(?s)super\\s*\\.\\s*onCreate\\s*\\(.*")) continue;
            Matcher scv = Pattern.compile("^setContentView\\s*\\((.*)\\)\\s*;?$", Pattern.DOTALL).matcher(flat);
            if (scv.find()) {
                Matcher lm = Pattern.compile("R\\.layout\\.(\\w+)").matcher(scv.group(1));
                if (lm.find()) result.detectedLayout = lm.group(1);
                continue;
            }
            Matcher bm = (kotlin
                    ? Pattern.compile("^(?:(?:val|var)\\s+)?(\\w+)\\s*(?::\\s*[\\w.]+)?\\s*=\\s*(?:[\\w.]+\\.)?(\\w+)Binding\\s*\\.\\s*inflate\\s*\\(", Pattern.DOTALL)
                    : Pattern.compile("^(?:(?:final\\s+)?[\\w.]*Binding\\s+)?(\\w+)\\s*=\\s*(?:[\\w.]+\\.)?(\\w+)Binding\\s*\\.\\s*inflate\\s*\\(", Pattern.DOTALL)).matcher(flat);
            if (bm.find()) {
                bindingName = bm.group(1);
                continue;
            }
            String[] view = findViewByIdAssignment(flat);
            if (view != null && ctx.views.containsKey(view[1])) {
                if (!view[0].equals(view[1])) renames.put(view[0], view[1]);
                continue;
            }
            logic.add(stmt);
        }

        // Members: binding fields and view fields of the Designer layout are generated by Sketchware
        List<String> keptMembers = new ArrayList<>();
        for (String member : members) {
            String flat = new String(mask(member, kotlin)).trim();
            String lazyView = lazyViewField(flat);
            if (lazyView != null) continue;
            if (isBindingField(flat)) {
                Matcher name = Pattern.compile(kotlin ? "\\b(?:val|var)\\s+(\\w+)" : "Binding\\s+(\\w+)").matcher(flat);
                if (name.find() && (bindingName == null || bindingName.equals(name.group(1)))) {
                    bindingName = name.group(1);
                    continue;
                }
            }
            keptMembers.add(member);
        }
        // lazy view fields: private val btn by lazy { findViewById<Button>(R.id.btn_ok) }
        for (String member : members) {
            String lazyView = lazyViewField(new String(mask(member, kotlin)).trim());
            if (lazyView != null) {
                String[] parts = lazyView.split(" ");
                if (ctx.views.containsKey(parts[1])) {
                    if (!parts[0].equals(parts[1])) renames.put(parts[0], parts[1]);
                } else {
                    keptMembers.add(member);
                }
            }
        }
        List<String> finalMembers = new ArrayList<>();
        for (String member : keptMembers) {
            String flat = new String(mask(member, kotlin)).trim();
            boolean viewField = false;
            for (Map.Entry<String, String> rename : renames.entrySet()) {
                if (isPlainField(flat, rename.getKey())) {
                    viewField = true;
                    break;
                }
            }
            // Fields named exactly like a view id are declared by Sketchware as well
            for (String id : ctx.views.keySet()) {
                if (!viewField && isPlainField(flat, id) && referencesView(statements, id)) viewField = true;
            }
            if (!viewField) finalMembers.add(member);
        }

        // ---------------------------------------------------------------- renames
        Set<String> reserved = kotlin ? KOTLIN_RESERVED : JAVA_RESERVED;
        Map<String, String> methodRenames = new HashMap<>();
        for (String member : finalMembers) {
            Matcher fm = Pattern.compile(kotlin ? "\\bfun\\s+(\\w+)\\s*\\(" : "\\b(\\w+)\\s*\\([^)]*\\)\\s*(?:throws[^{]*)?\\{")
                    .matcher(new String(mask(member, kotlin)));
            if (fm.find() && reserved.contains(fm.group(1)) && !isOverride(member)) {
                methodRenames.put(fm.group(1), fm.group(1) + "Imported");
            }
        }
        for (Map.Entry<String, String> e : methodRenames.entrySet()) {
            result.notes.add("Method " + e.getKey() + "() renamed to " + e.getValue() + "() (name is used by Sketchware)");
        }

        List<String> processedLogic = new ArrayList<>();
        for (String stmt : logic) processedLogic.add(transform(stmt, renames, methodRenames, bindingName));
        List<String> processedMembers = new ArrayList<>();
        for (String member : finalMembers) processedMembers.add(transform(member, renames, methodRenames, bindingName));
        if (bindingName != null) {
            Pattern left = Pattern.compile("(?<![\\w.])" + Pattern.quote(bindingName) + "\\b");
            for (String code : concat(processedLogic, processedMembers)) {
                if (left.matcher(new String(mask(code, kotlin))).find()) {
                    result.warnings.add("ViewBinding \"" + bindingName + "\" is still used for more than views in "
                            + ctx.activityName + " - adjust that code manually");
                    break;
                }
            }
            result.variables.removeIf(v -> v.type == JavaLogicConverter.VAR_IMPORT && v.name.contains(".databinding."));
            topLevelImports.removeIf(v -> v.contains(".databinding."));
        }
        if (!kotlin && !"savedInstanceState".equals(savedStateName)) {
            // Sketchware's Java initializeLogic() has no Bundle parameter
            List<String> fixed = new ArrayList<>();
            for (String stmt : processedLogic) fixed.add(replaceCode(stmt, savedStateName, "null"));
            processedLogic = fixed;
        } else if (kotlin && !"savedInstanceState".equals(savedStateName)) {
            List<String> fixed = new ArrayList<>();
            for (String stmt : processedLogic) fixed.add(replaceCode(stmt, savedStateName, "savedInstanceState"));
            processedLogic = fixed;
        }

        structured = new StructuredMemberImporter(ctx, result, this, kotlin);
        processedMembers = structured.organize(processedMembers, processedLogic);

        // Locals of onCreate: listeners using them must stay in onCreate
        for (String stmt : processedLogic) {
            Matcher lm = Pattern.compile("^(?:val|var)\\s+(\\w+)").matcher(stmt);
            if (lm.find()) onCreateLocals.add(lm.group(1));
        }

        // ---------------------------------------------------------------- blocks
        JavaLogicConverter.BlockSink sink = new JavaLogicConverter.BlockSink();
        BlockBean previous = null;
        for (String stmt : processedLogic) {
            if (kotlin && toClickEvent(stmt)) continue;
            BlockBean b = sourceBlock(sink, stmt);
            if (previous != null) previous.nextBlock = Integer.parseInt(b.id);
            previous = b;
        }
        result.initializeLogic = sink.blocks;
        for (String member : processedMembers) addRawMember(member);
        finishMembersMoreBlock();
        return result;
    }

    // ------------------------------------------------------------------ click events

    /** btn.setOnClickListener { ... } → onClick event of btn */
    private boolean toClickEvent(String stmt) {
        char[] m = mask(stmt, true);
        Matcher cm = Pattern.compile("^(\\w+)\\s*\\.\\s*setOnClickListener\\s*\\{").matcher(new String(m));
        if (!cm.find()) return false;
        String viewId = cm.group(1);
        Integer viewType = ctx.views.get(viewId);
        if (viewType == null) return false;
        int open = cm.end() - 1;
        int close = matching(m, open);
        if (close != stmt.length() - 1) return false;
        for (JavaLogicConverter.EventDef existing : result.events) {
            if (existing.bean.targetId.equals(viewId) && existing.bean.eventName.equals("onClick")) return false;
        }
        String body = stmt.substring(open + 1, close);
        String maskedBody = new String(mask(body, true));
        for (String local : onCreateLocals) {
            if (Pattern.compile("(?<![\\w.])" + Pattern.quote(local) + "\\b").matcher(maskedBody).find()) return false;
        }
        Matcher param = Pattern.compile("^\\s*(\\w+)\\s*(?::\\s*[\\w.?]+\\s*)?->").matcher(body);
        if (param.find()) {
            String name = param.group(1);
            body = body.substring(param.end());
            if (!name.equals("_")) body = replaceCode(body, name, "_view");
        } else if (Pattern.compile("(?<![\\w.])it\\b").matcher(new String(mask(body, true))).find()) {
            if (body.indexOf('{') >= 0) return false;
            body = replaceCode(body, "it", "_view");
        }
        char[] bm = mask(body, true);
        JavaLogicConverter.EventDef def = new JavaLogicConverter.EventDef();
        def.bean = new EventBean(EventBean.EVENT_TYPE_VIEW, viewType, viewId, "onClick");
        JavaLogicConverter.BlockSink sink = new JavaLogicConverter.BlockSink();
        BlockBean previous = null;
        for (int[] r : split(bm, 0, body.length())) {
            String text = body.substring(r[0], r[1]).trim();
            if (text.isEmpty()) continue;
            BlockBean b = sourceBlock(sink, text);
            if (previous != null) previous.nextBlock = Integer.parseInt(b.id);
            previous = b;
        }
        def.blocks = sink.blocks;
        result.events.add(def);
        return true;
    }

    // ------------------------------------------------------------------ helpers: views

    /** "name = findViewById(R.id.x)" → {name, x} */
    private String[] findViewByIdAssignment(String flat) {
        Pattern p = kotlin
                ? Pattern.compile("^(?:(?:val|var)\\s+)?(\\w+)\\s*(?::\\s*[\\w.<>?]+\\s*)?=\\s*(?:this\\s*\\.\\s*)?(?:findViewById|requireViewById)\\s*(?:<[\\w.<>?]+>)?\\s*\\(\\s*R\\.id\\.(\\w+)\\s*\\)(?:\\s*as\\??\\s*[\\w.<>?]+)?\\s*;?$")
                : Pattern.compile("^(?:(?:final\\s+)?[\\w.<>]+\\s+)?(\\w+)\\s*=\\s*(?:\\(\\s*[\\w.<>]+\\s*\\)\\s*)?(?:this\\s*\\.\\s*)?(?:findViewById|requireViewById)\\s*\\(\\s*R\\.id\\.(\\w+)\\s*\\)\\s*;$");
        Matcher m = p.matcher(flat);
        return m.find() ? new String[]{m.group(1), m.group(2)} : null;
    }

    /** "private val btn by lazy { findViewById<Button>(R.id.x) }" → "btn x" */
    private String lazyViewField(String flat) {
        if (!kotlin) return null;
        Matcher m = Pattern.compile("^(?:(?:private|internal|protected|public)\\s+)?val\\s+(\\w+)\\s*(?::\\s*[\\w.<>?]+\\s*)?by\\s+lazy\\s*(?:\\([^)]*\\)\\s*)?\\{\\s*(?:findViewById|requireViewById)\\s*(?:<[\\w.<>?]+>)?\\s*\\(\\s*R\\.id\\.(\\w+)\\s*\\)(?:\\s*as\\??\\s*[\\w.<>?]+)?\\s*\\}$")
                .matcher(flat);
        return m.find() ? m.group(1) + " " + m.group(2) : null;
    }

    private boolean isBindingField(String flat) {
        if (kotlin) {
            return Pattern.compile("^(?:@\\w+\\s+)*(?:(?:private|internal|protected|public|lateinit)\\s+)*(?:val|var)\\s+\\w+\\s*(?::\\s*[\\w.]*Binding\\??\\s*(?:=\\s*null)?\\s*$|(?::\\s*[\\w.]*Binding\\s*)?by\\s+lazy\\s*\\{\\s*[\\w.]*Binding\\s*\\.\\s*inflate\\s*\\(.*\\)\\s*\\}$)",
                    Pattern.DOTALL).matcher(flat).find();
        }
        return Pattern.compile("^(?:(?:private|protected|public)\\s+)?[\\w.]*Binding\\s+\\w+\\s*;$").matcher(flat).find();
    }

    private boolean isPlainField(String flat, String name) {
        String q = Pattern.quote(name);
        if (kotlin) {
            return Pattern.compile("^(?:@\\w+\\s+)*(?:(?:private|internal|protected|public|lateinit)\\s+)*var\\s+" + q
                    + "\\s*:\\s*[\\w.<>]+\\??\\s*(?:=\\s*null)?\\s*$").matcher(flat).find();
        }
        return Pattern.compile("^(?:(?:private|protected|public|static|final)\\s+)*[\\w.<>]+\\s+" + q
                + "\\s*(?:=\\s*null)?\\s*;$").matcher(flat).find();
    }

    private boolean referencesView(List<String> statements, String id) {
        Pattern p = Pattern.compile("R\\.id\\." + Pattern.quote(id) + "\\b");
        for (String s : statements) if (p.matcher(s).find()) return true;
        return false;
    }

    private boolean isOverride(String member) {
        String flat = new String(mask(member, kotlin));
        return kotlin ? Pattern.compile("\\boverride\\b").matcher(flat).find() : flat.contains("@Override");
    }

    private String transform(String code, Map<String, String> renames, Map<String, String> methodRenames, String bindingName) {
        String out = code;
        for (Map.Entry<String, String> e : renames.entrySet()) out = replaceCode(out, e.getKey(), e.getValue());
        for (Map.Entry<String, String> e : methodRenames.entrySet()) out = replaceCode(out, e.getKey(), e.getValue());
        if (bindingName != null) {
            Map<String, String> byCamel = new HashMap<>();
            for (String id : ctx.views.keySet()) byCamel.put(bindingProperty(id), id);
            String root = kotlin
                    ? "(findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0))"
                    : "(((android.view.ViewGroup) findViewById(android.R.id.content)).getChildAt(0))";
            Pattern p = Pattern.compile("(?<![\\w.])" + Pattern.quote(bindingName) + "(\\s*[?!]*\\s*\\.\\s*)(\\w+)\\b");
            char[] m = mask(out, kotlin);
            Matcher matcher = p.matcher(out);
            StringBuilder sb = new StringBuilder();
            int last = 0;
            while (matcher.find()) {
                if (m[matcher.start()] != out.charAt(matcher.start())) continue;
                String property = matcher.group(2);
                String replacement = null;
                if (byCamel.containsKey(property)) replacement = byCamel.get(property);
                else if (property.equals("root")) replacement = root;
                if (replacement == null) continue;
                sb.append(out, last, matcher.start()).append(replacement);
                last = matcher.end();
            }
            sb.append(out.substring(last));
            out = sb.toString();
        }
        return out;
    }

    /** activity_main's "btn_save" → binding property "btnSave" */
    static String bindingProperty(String id) {
        StringBuilder sb = new StringBuilder();
        boolean upper = false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c == '_') {
                upper = sb.length() > 0;
            } else if (upper) {
                sb.append(Character.toUpperCase(c));
                upper = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ helpers: imports

    private void convertImports(String src, String masked, int end, String originalPackage) {
        Set<String> added = new LinkedHashSet<>();
        Matcher im = Pattern.compile("(?m)^\\s*import\\s+(static\\s+)?(\\w+(?:\\.\\w+)*(?:\\.\\*)?)(\\s+as\\s+\\w+)?\\s*;?").matcher(masked);
        while (im.find() && im.start() < end) {
            boolean isStatic = im.group(1) != null;
            String name = im.group(2);
            String alias = im.group(3) == null ? "" : im.group(3).trim();
            if (name.startsWith("kotlinx.android.synthetic")) {
                result.warnings.add("Kotlin synthetics (" + name + ") aren't supported, use the view ids instead");
                continue;
            }
            if (!name.endsWith(".*")) {
                int dot = name.lastIndexOf('.');
                if (dot > 0 && name.substring(0, dot).equals(ctx.targetPackage) && alias.isEmpty()) continue;
            }
            String value = kotlin
                    ? name + (alias.isEmpty() ? "" : " " + alias)
                    : (isStatic ? "static " : "") + name;
            topLevelImports.add(value);
            if (added.add(value)) result.variables.add(new JavaLogicConverter.VarDef(JavaLogicConverter.VAR_IMPORT, value));
        }
        if (!originalPackage.isEmpty() && !originalPackage.equals(ctx.targetPackage)
                && ctx.packagesWithSources.contains(originalPackage)) {
            String value = originalPackage + ".*";
            topLevelImports.add(value);
            if (added.add(value)) result.variables.add(new JavaLogicConverter.VarDef(JavaLogicConverter.VAR_IMPORT, value));
        }
    }

    /** Removes package and import lines (and file annotations) from the code before the class. */
    private static String stripHeader(String code, String masked) {
        StringBuilder sb = new StringBuilder();
        String[] lines = code.split("\n", -1);
        String[] maskedLines = masked.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String ml = i < maskedLines.length ? maskedLines[i].trim() : lines[i].trim();
            if (ml.startsWith("package ") || ml.startsWith("import ") || ml.startsWith("@file:")) continue;
            sb.append(lines[i]).append('\n');
        }
        return sb.toString();
    }

    private boolean isBlankCode(String code) {
        return new String(mask(code, kotlin)).trim().isEmpty();
    }

    private String renamedSimpleName(String originalSimpleName) {
        String renamed = ctx.classRenames.get(originalSimpleName);
        return renamed == null ? originalSimpleName : renamed;
    }

    private String renameLayouts(String src) {
        if (ctx.layoutRenames.isEmpty()) return src;
        Matcher m = Pattern.compile("\\bR\\s*\\.\\s*layout\\s*\\.\\s*(\\w+)").matcher(src);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String renamed = ctx.layoutRenames.get(m.group(1));
            if (renamed == null) continue;
            sb.append(src, last, m.start(1)).append(renamed);
            last = m.end(1);
        }
        sb.append(src.substring(last));
        return sb.toString();
    }

    // ------------------------------------------------------------------ blocks

    private BlockBean sourceBlock(JavaLogicConverter.BlockSink sink, String code) {
        if (structured != null) {
            BlockBean nativeBlock = structured.eventStatement(sink, code);
            if (nativeBlock != null) return nativeBlock;
        }
        result.sourceStatements++;
        if (structured != null) code = structured.safeSource(code);
        String text = code.startsWith("@") ? " " + code : code;
        return sink.add("addSourceDirectly", " ", "", "add source directly %s.inputOnly", text);
    }

    private void addRawMember(String code) {
        rawMembers.add(code);
        result.rawMembers++;
    }

    private void finishMembersMoreBlock() {
        if (rawMembers.isEmpty()) return;
        JavaLogicConverter.MoreBlockDef def = new JavaLogicConverter.MoreBlockDef();
        def.name = JavaLogicConverter.MEMBERS_MOREBLOCK;
        def.spec = JavaLogicConverter.MEMBERS_MOREBLOCK;
        JavaLogicConverter.BlockSink sink = new JavaLogicConverter.BlockSink();
        BlockBean previous = null;
        for (String member : rawMembers) {
            String text = member.startsWith("@") ? " " + member : member;
            BlockBean b = sink.add("addCustomVariable", " ", "", "Custom Variable Block: add variable %s", text);
            if (previous != null) previous.nextBlock = Integer.parseInt(b.id);
            previous = b;
        }
        def.blocks = sink.blocks;
        result.moreBlocks.add(def);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    // ------------------------------------------------------------------ lexical helpers

    private static final char LITERAL = '\u0001';

    /**
     * Copy of the source where comments are blanked and the contents of string/char literals are
     * replaced with {@link #LITERAL}. Kotlin string templates stay visible. Same length as the source.
     */
    static char[] mask(String s, boolean kotlin) {
        char[] m = s.toCharArray();
        int n = s.length();
        int i = 0;
        while (i < n) {
            i = maskStep(s, m, i, kotlin);
        }
        return m;
    }

    private static int maskStep(String s, char[] m, int i, boolean kotlin) {
        int n = s.length();
        char c = s.charAt(i);
        if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
            int e = s.indexOf('\n', i);
            if (e < 0) e = n;
            for (int k = i; k < e; k++) m[k] = ' ';
            return e;
        }
        if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
            int e = s.indexOf("*/", i + 2);
            e = e < 0 ? n : e + 2;
            for (int k = i; k < e; k++) m[k] = ' ';
            return e;
        }
        if (c == '"') return maskString(s, m, i, kotlin);
        if (c == '\'') {
            int j = i + 1;
            if (j < n && s.charAt(j) == '\\') j += 2;
            else j++;
            while (j < n && s.charAt(j) != '\'' && s.charAt(j) != '\n' && j - i < 12) j++;
            int e = Math.min(n, j + 1);
            for (int k = i + 1; k < e - 1; k++) m[k] = LITERAL;
            return e;
        }
        return i + 1;
    }

    /** Masks a string literal starting at i, returns the index after it. */
    private static int maskString(String s, char[] m, int i, boolean kotlin) {
        int n = s.length();
        boolean raw = s.startsWith("\"\"\"", i);
        int j = raw ? i + 3 : i + 1;
        while (j < n) {
            char ch = s.charAt(j);
            if (raw && s.startsWith("\"\"\"", j)) {
                int e = j + 3;
                while (e < n && s.charAt(e) == '"') e++;
                return e;
            }
            if (!raw && ch == '"') return j + 1;
            if (!raw && ch == '\n') return j;
            if (!raw && ch == '\\') {
                m[j] = LITERAL;
                if (j + 1 < n) m[j + 1] = LITERAL;
                j += 2;
                continue;
            }
            if (kotlin && ch == '$' && j + 1 < n && s.charAt(j + 1) == '{') {
                m[j] = LITERAL;
                // ${ expression } stays visible (it is code)
                int k = j + 2;
                int depth = 1;
                while (k < n && depth > 0) {
                    char x = s.charAt(k);
                    if (x == '"' || x == '\'' || x == '/') {
                        k = maskStep(s, m, k, true);
                        continue;
                    }
                    if (x == '{') depth++;
                    else if (x == '}') depth--;
                    k++;
                }
                // Hide the template braces so they don't count as blocks
                m[j + 1] = LITERAL;
                if (k - 1 < n && k - 1 > j + 1) m[k - 1] = LITERAL;
                j = k;
                continue;
            }
            if (kotlin && ch == '$' && j + 1 < n && Character.isJavaIdentifierStart(s.charAt(j + 1))) {
                m[j] = LITERAL;
                int k = j + 1;
                while (k < n && Character.isJavaIdentifierPart(s.charAt(k))) k++;
                j = k; // identifier stays visible
                continue;
            }
            m[j] = LITERAL;
            j++;
        }
        return n;
    }

    private static int findBodyStart(char[] m, int from) {
        int depth = 0;
        for (int i = from; i < m.length; i++) {
            char c = m[i];
            if (c == '(' || c == '<' || c == '[') depth++;
            else if (c == ')' || c == '>' || c == ']') depth = Math.max(0, depth - 1);
            else if (c == '{' && depth == 0) return i;
            else if (c == '}') return -1;
        }
        return -1;
    }

    static int matching(char[] m, int open) {
        int depth = 0;
        for (int i = open; i < m.length; i++) {
            char c = m[i];
            if (c == '{' || c == '(' || c == '[') depth++;
            else if (c == '}' || c == ')' || c == ']') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int indexOf(char[] m, char c, int from) {
        for (int i = from; i < m.length; i++) if (m[i] == c) return i;
        return -1;
    }

    private static int lineStart(String masked, int index) {
        int i = masked.lastIndexOf('\n', index - 1) + 1;
        // include annotation lines directly above the declaration
        while (i > 1) {
            int prev = masked.lastIndexOf('\n', i - 2) + 1;
            if (prev >= i - 1) break;
            String line = masked.substring(prev, i - 1).trim();
            if (line.startsWith("@") && !line.startsWith("@file:")) i = prev;
            else break;
        }
        return i;
    }

    /** Replaces the identifier {@code from} (not preceded by '.') with {@code to}, outside literals. */
    String replaceCode(String code, String from, String to) {
        char[] m = mask(code, kotlin);
        Matcher matcher = Pattern.compile("(?<![\\w.$])" + Pattern.quote(from) + "\\b").matcher(code);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            int start = matcher.start();
            if (m[start] != code.charAt(start)) continue;
            // named arguments / labels like "from = " inside calls are left alone only for Kotlin "label@"
            if (matcher.end() < code.length() && code.charAt(matcher.end()) == '@') continue;
            sb.append(code, last, start).append(to);
            last = matcher.end();
        }
        sb.append(code.substring(last));
        return sb.toString();
    }

    /**
     * Splits [start, end) of masked code into top level statements / members.
     */
    List<int[]> split(char[] m, int start, int end) {
        return kotlin ? splitKotlin(m, start, end) : splitJava(m, start, end);
    }

    private static List<int[]> splitJava(char[] m, int start, int end) {
        List<int[]> out = new ArrayList<>();
        int depth = 0;
        int seg = start;
        for (int i = start; i < end; i++) {
            char c = m[i];
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    String next = nextWord(m, i + 1, end);
                    if (next.isEmpty() && i + 1 >= end) {
                        // last member
                    } else if (Set.of(";", ",", ")", ".", "else", "catch", "finally", "while").contains(next)) {
                        continue;
                    }
                    out.add(new int[]{seg, i + 1});
                    seg = i + 1;
                }
            } else if (c == ';' && depth == 0) {
                String next = nextWord(m, i + 1, end);
                if (next.equals("else")) continue;
                out.add(new int[]{seg, i + 1});
                seg = i + 1;
            }
        }
        if (seg < end && !new String(m, seg, end - seg).trim().isEmpty()) out.add(new int[]{seg, end});
        return out;
    }

    private static final Pattern ANNOTATION_ONLY = Pattern.compile("^(?:@[\\w.:]+(?:\\([^)]*\\))?\\s*)+$");
    private static final Set<String> MODIFIER_ONLY = Set.of("override", "private", "public", "protected", "internal",
            "open", "abstract", "final", "suspend", "inline", "operator", "infix", "data", "inner", "companion",
            "lateinit", "const", "sealed", "enum", "annotation", "tailrec", "external", "actual", "expect");

    private static List<int[]> splitKotlin(char[] m, int start, int end) {
        List<int[]> out = new ArrayList<>();
        int depth = 0;
        int seg = start;
        for (int i = start; i < end; i++) {
            char c = m[i];
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ';' && depth == 0) {
                out.add(new int[]{seg, i});
                seg = i + 1;
            } else if (c == '\n' && depth == 0) {
                String cur = new String(m, seg, i - seg).trim();
                if (cur.isEmpty()) {
                    seg = i + 1;
                    continue;
                }
                if (continuesAfter(cur)) continue;
                String next = nextLine(m, i + 1, end);
                if (continuesWith(next)) continue;
                out.add(new int[]{seg, i});
                seg = i + 1;
            }
        }
        if (seg < end && !new String(m, seg, end - seg).trim().isEmpty()) out.add(new int[]{seg, end});
        return out;
    }

    private static boolean continuesAfter(String cur) {
        if (cur.endsWith("++") || cur.endsWith("--") || cur.endsWith("!!")) return false;
        if (ANNOTATION_ONLY.matcher(cur).matches()) return true;
        String lastWord = cur.replaceAll("^.*?(\\w+)$", "$1");
        if (cur.matches(".*\\b\\w+$") && MODIFIER_ONLY.contains(lastWord)
                && cur.split("\\s+").length <= 4) {
            // "override" / "private" alone on a line
            boolean onlyModifiers = true;
            for (String w : cur.split("\\s+")) {
                if (!MODIFIER_ONLY.contains(w) && !w.startsWith("@")) onlyModifiers = false;
            }
            if (onlyModifiers) return true;
        }
        for (String op : new String[]{"=", ".", ",", "(", "[", "+", "-", "*", "/", "%", "&&", "||", "->", ":", "?:",
                "!", "<", ">", "&", "|", "?", " in", " is", " as", " else", " try"}) {
            if (cur.endsWith(op)) {
                // "foo?" is not a continuation in Kotlin types? keep simple: treat '?' at end as continuation only for "?:"
                if (op.equals("?") || op.equals(">")) return false;
                return true;
            }
        }
        return cur.equals("else") || cur.equals("try");
    }

    private static boolean continuesWith(String next) {
        if (next.isEmpty()) return false;
        for (String p : new String[]{".", "?.", "?:", "&&", "||", ")", "]", "{", "->", "=", ":", "+", "*", "/", "%",
                "as ", "as?", "else", "catch", "finally", "where ", "!!"}) {
            if (next.startsWith(p)) {
                if (p.equals("=") && next.startsWith("==")) return true;
                if ((p.equals("else") || p.equals("catch") || p.equals("finally"))
                        && next.length() > p.length() && Character.isJavaIdentifierPart(next.charAt(p.length()))) {
                    return false;
                }
                return true;
            }
        }
        return false;
    }

    private static String nextLine(char[] m, int from, int end) {
        int i = from;
        while (i < end) {
            int e = i;
            while (e < end && m[e] != '\n') e++;
            String line = new String(m, i, e - i).trim();
            if (!line.isEmpty()) return line;
            i = e + 1;
        }
        return "";
    }

    private static String nextWord(char[] m, int from, int end) {
        int i = from;
        while (i < end && Character.isWhitespace(m[i])) i++;
        if (i >= end) return "";
        if (!Character.isJavaIdentifierStart(m[i])) return String.valueOf(m[i]);
        int e = i;
        while (e < end && Character.isJavaIdentifierPart(m[e])) e++;
        return new String(m, i, e - i);
    }

    public static class ConversionException extends Exception {
        public ConversionException(String message) {
            super(message);
        }
    }
}
