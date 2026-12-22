package pro.sketchware.importer;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.EventBean;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.CharLiteralExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.DoubleLiteralExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.Name;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.BreakStmt;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.ContinueStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Converts the Java source of an Android Activity into Sketchware's logic model:
 * variables, lists, components, view events, activity events, More Blocks and
 * the blocks of "onCreate" (initializeLogic).
 * <p>
 * Statements that have a matching Sketchware block become real blocks (if/else, loops,
 * Toast, setText, intents, variables, More Block calls, ...). Everything else is kept
 * 1:1 as "add source directly" blocks, so the generated code stays equivalent to the
 * original. Class members that have no Sketchware representation (complex fields,
 * overridden methods, inner classes, ...) are kept with "Custom Variable" blocks.
 * <p>
 * Pure Java + JavaParser, no Android APIs.
 */
public class JavaLogicConverter {

    // ---------------------------------------------------------------- public model

    public static final int VAR_BOOLEAN = 0;
    public static final int VAR_NUMBER = 1;
    public static final int VAR_STRING = 2;
    public static final int VAR_MAP = 3;
    public static final int VAR_CUSTOM = 6;
    public static final int VAR_IMPORT = 9;

    public static final int LIST_NUMBER = 1;
    public static final int LIST_STRING = 2;
    public static final int LIST_MAP = 3;

    public static final int COMPONENT_INTENT = 1;
    public static final int COMPONENT_SHAREDPREF = 2;
    public static final int COMPONENT_CALENDAR = 3;
    public static final int COMPONENT_VIBRATOR = 4;

    /** Name of the More Block that holds class members without a block representation. */
    public static final String MEMBERS_MOREBLOCK = "importedMembers";

    public static class VarDef {
        public final int type;
        public final String name;

        VarDef(int type, String name) {
            this.type = type;
            this.name = name;
        }
    }

    public static class ComponentDef {
        public final int type;
        public final String id;
        public final String param1;

        ComponentDef(int type, String id, String param1) {
            this.type = type;
            this.id = id;
            this.param1 = param1;
        }
    }

    public static class MoreBlockDef {
        /** Name incl. return type, e.g. "calc[double]" */
        public String name;
        /** Spec incl. return type, e.g. "calc[double] %d.a %s.b" */
        public String spec;
        public ArrayList<BlockBean> blocks = new ArrayList<>();
    }

    public static class EventDef {
        public EventBean bean;
        public ArrayList<BlockBean> blocks = new ArrayList<>();

        public String key() {
            return bean.targetId + "_" + bean.eventName;
        }
    }

    public static class Result {
        public final List<VarDef> variables = new ArrayList<>();
        public final List<VarDef> lists = new ArrayList<>();
        public final List<ComponentDef> components = new ArrayList<>();
        public final List<MoreBlockDef> moreBlocks = new ArrayList<>();
        public final List<EventDef> events = new ArrayList<>();
        public ArrayList<BlockBean> initializeLogic = new ArrayList<>();
        public final List<String> warnings = new ArrayList<>();
        public final List<String> notes = new ArrayList<>();
        /** Layout passed to setContentView / ViewBinding inflate, if detected. */
        public String detectedLayout;
        public int blockStatements;
        public int sourceStatements;
        public int rawMembers;
    }

    /** Everything the converter has to know about the target Sketchware screen. */
    public static class Context {
        /** New Sketchware activity class name, e.g. MainActivity */
        public String activityName;
        /** Package the activity will be generated in. */
        public String targetPackage;
        /** View id -> Sketchware view type of the layout used by this activity. */
        public Map<String, Integer> views = new HashMap<>();
        /** Old simple class name -> new simple class name (for renamed activities) */
        public Map<String, String> classRenames = new HashMap<>();
        /** Old FQCN -> new FQCN (for imports) */
        public Map<String, String> fqcnRenames = new HashMap<>();
        /** Old layout name -> new layout name */
        public Map<String, String> layoutRenames = new HashMap<>();
        /** Names of the converted Sketchware activities (for "setScreen" blocks). */
        public Set<String> screenNames = new HashSet<>();
        /** Packages (other than targetPackage) that still contain copied classes. */
        public Set<String> packagesWithSources = new HashSet<>();
        /** Whether statements should be turned into real blocks (otherwise source blocks only). */
        public boolean convertBlocks = true;
    }

    // ---------------------------------------------------------------- state

    private static final Set<String> SKETCHWARE_RESERVED_METHODS = Set.of(
            "onCreate", "initialize", "initializeLogic", "showMessage", "getLocationX", "getLocationY",
            "getRandom", "getCheckedItemPositionsToArray", "getDip", "getDisplayWidthPixels",
            "getDisplayHeightPixels", "getAllKeysFromMap");

    private static final Set<String> LIFECYCLE_EVENTS = Set.of(
            "onBackPressed", "onPostCreate", "onStart", "onResume", "onPause", "onStop", "onDestroy",
            "onActivityResult", "onSaveInstanceState", "onRestoreInstanceState");

    private static final Set<Integer> CHECKABLE_VIEW_TYPES = Set.of(11, 13);
    private static final Set<Integer> TEXT_INPUT_VIEW_TYPES = Set.of(5, 23, 24);

    private final Context ctx;
    private final Result result = new Result();

    /** Sketchware variable name -> 'b' / 'd' / 's' / 'a' */
    private final Map<String, Character> varTypes = new HashMap<>();
    /** Sketchware list name -> list type */
    private final Map<String, Integer> listTypes = new HashMap<>();
    /** component id -> component type */
    private final Map<String, Integer> componentTypes = new HashMap<>();
    /** method name (after rename, e.g. _calc) -> signature */
    private final Map<String, MoreBlockSig> moreBlockSigs = new HashMap<>();
    /** More Block argument names in the body currently being converted ("_x" -> 's'/'d'/'b') */
    private Map<String, Character> currentArgs = Collections.emptyMap();
    /** Return type char of the More Block currently being converted (' ' for void) */
    private char currentReturn = ' ';

    private BlockSink sink;
    private boolean bindingConverted;
    private ClassOrInterfaceDeclaration sourceClass;
    private final List<Statement> fieldAssignments = new ArrayList<>();

    public JavaLogicConverter(Context ctx) {
        this.ctx = ctx;
    }

    // ---------------------------------------------------------------- entry point

    public Result convert(String source, String originalSimpleName) throws ConversionException {
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17);
        ParseResult<CompilationUnit> parsed = new JavaParser(configuration).parse(source);
        if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
            String problem = parsed.getProblems().isEmpty() ? "unknown error" : parsed.getProblems().get(0).getVerboseMessage();
            throw new ConversionException("Couldn't parse " + originalSimpleName + ".java: " + problem);
        }
        CompilationUnit cu = parsed.getResult().get();

        ClassOrInterfaceDeclaration clazz = null;
        for (TypeDeclaration<?> type : cu.getTypes()) {
            if (type instanceof ClassOrInterfaceDeclaration c && c.getNameAsString().equals(originalSimpleName)) {
                clazz = c;
                break;
            }
        }
        if (clazz == null) {
            throw new ConversionException("Class " + originalSimpleName + " not found in its source file");
        }

        String originalPackage = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        convertImports(cu, originalPackage);
        // Other top level types in the same file are kept as members
        for (TypeDeclaration<?> type : cu.getTypes()) {
            if (type != clazz) {
                addRawMember(stripPublic(type).toString());
                result.warnings.add("Extra top-level type " + type.getNameAsString() + " moved inside " + ctx.activityName);
            }
        }

        if (!clazz.getImplementedTypes().isEmpty()) {
            result.warnings.add(originalSimpleName + " implements " + clazz.getImplementedTypes()
                    + " - Sketchware activities can't implement interfaces, code using \"this\" as a listener must be adjusted");
        }

        MethodDeclaration onCreate = findOnCreate(clazz);

        // 1) Work out which fields/locals are views and rename them to their Sketchware view id
        Map<String, String> viewRenames = new HashMap<>();
        Set<String> viewFieldNames = new HashSet<>();
        String bindingField = findBindingField(clazz, onCreate);
        if (onCreate != null && onCreate.getBody().isPresent()) {
            collectViewAssignments(clazz, onCreate.getBody().get(), viewRenames, viewFieldNames);
        }
        if (bindingField != null) {
            convertBindingAccess(clazz, bindingField);
            if (isOnlyUsedForSetup(clazz, bindingField)) {
                viewFieldNames.add(bindingField);
                bindingConverted = true;
                // The binding class of the original layout doesn't exist in Sketchware
                result.variables.removeIf(v -> v.type == VAR_IMPORT && v.name.contains(".databinding."));
            } else {
                result.warnings.add("ViewBinding field \"" + bindingField + "\" is still used for more than views, kept as custom code");
            }
        }

        // 2) Global renames (views, classes, layouts, reserved methods)
        applyViewRenames(clazz, viewRenames);
        applyClassRenames(clazz, originalSimpleName);
        applyLayoutRenames(clazz);

        sourceClass = clazz;
        // 3) Fields -> variables, lists, components or custom variables
        Map<String, String> pendingComponentFields = new HashMap<>();
        boolean orderedInitialization = clazz.getMembers().stream().anyMatch(m -> m instanceof com.github.javaparser.ast.body.InitializerDeclaration);
        if (orderedInitialization) result.warnings.add("Fields and initializer blocks kept together as source to preserve construction order");
        else for (FieldDeclaration field : clazz.getFields()) {
            convertField(field, viewFieldNames, pendingComponentFields);
        }

        // 4) Method classification
        Map<String, Integer> nameCounts = new HashMap<>();
        for (MethodDeclaration m : clazz.getMethods()) {
            nameCounts.merge(m.getNameAsString(), 1, Integer::sum);
        }
        List<MethodDeclaration> moreBlockMethods = new ArrayList<>();
        List<MethodDeclaration> lifecycleMethods = new ArrayList<>();
        List<MethodDeclaration> rawMethods = new ArrayList<>();
        for (MethodDeclaration m : clazz.getMethods()) {
            if (m == onCreate) continue;
            String name = m.getNameAsString();
            if (LIFECYCLE_EVENTS.contains(name) && isLifecycleOverride(m)) {
                lifecycleMethods.add(m);
            } else if (!LIFECYCLE_EVENTS.contains(name) && nameCounts.get(name) == 1 && !SKETCHWARE_RESERVED_METHODS.contains(name)
                    && MoreBlockSig.from(m) != null) {
                moreBlockMethods.add(m);
            } else {
                rawMethods.add(m);
            }
        }
        // Register More Block signatures and rename calls (foo(...) -> _foo(...))
        Map<String, String> methodRenames = new HashMap<>();
        for (MethodDeclaration m : moreBlockMethods) {
            MoreBlockSig sig = MoreBlockSig.from(m);
            moreBlockSigs.put("_" + m.getNameAsString(), sig);
            methodRenames.put(m.getNameAsString(), "_" + m.getNameAsString());
        }
        for (MethodDeclaration m : rawMethods) {
            if (SKETCHWARE_RESERVED_METHODS.contains(m.getNameAsString())) {
                methodRenames.put(m.getNameAsString(), m.getNameAsString() + "Imported");
                result.notes.add("Method " + m.getNameAsString() + "() renamed to " + m.getNameAsString()
                        + "Imported() (name is used by Sketchware)");
            }
        }
        applyMethodRenames(clazz, methodRenames);

        // 5) onCreate -> initializeLogic + view events + components
        if (onCreate != null && onCreate.getBody().isPresent()) {
            convertOnCreate(onCreate, pendingComponentFields);
        } else {
            result.warnings.add(originalSimpleName + " has no onCreate(Bundle) method");
            if (!fieldAssignments.isEmpty()) {
                sink = new BlockSink();
                convertStatements(fieldAssignments);
                result.initializeLogic = sink.blocks;
            }
        }
        // Components declared but never initialized in onCreate stay custom variables
        for (Map.Entry<String, String> pending : pendingComponentFields.entrySet()) {
            addCustomField(pending.getValue());
        }

        // 6) Lifecycle events
        for (MethodDeclaration m : lifecycleMethods) {
            convertLifecycle(m);
        }

        // 7) More Blocks
        for (MethodDeclaration m : moreBlockMethods) {
            convertMoreBlock(m);
        }

        // 8) Everything else is kept as-is
        for (MethodDeclaration m : rawMethods) {
            m.getAnnotations().removeIf(a -> a.getNameAsString().equals("Override"));
            result.warnings.add("Method " + m.getNameAsString() + " kept as source: override, overload, super-call order, modifiers or signature has no safe event/MoreBlock representation");
            addRawMember(m.toString());
        }
        for (BodyDeclaration<?> member : clazz.getMembers()) {
            if (member instanceof MethodDeclaration) continue;
            if (member instanceof FieldDeclaration field) {
                if (!orderedInitialization) continue;
                FieldDeclaration copy = field.clone();
                copy.getVariables().removeIf(v -> viewFieldNames.contains(v.getNameAsString()) || ctx.views.containsKey(v.getNameAsString()));
                if (!copy.getVariables().isEmpty()) addRawMember(copy.toString());
                continue;
            }
            if (member instanceof ConstructorDeclaration c) {
                c.setName(ctx.activityName);
                result.warnings.add("Constructor of " + originalSimpleName + " kept as custom code");
            }
            addRawMember(member.toString());
        }
        finishMembersMoreBlock();
        return result;
    }

    // ---------------------------------------------------------------- imports

    private void convertImports(CompilationUnit cu, String originalPackage) {
        Set<String> added = new HashSet<>();
        for (ImportDeclaration imp : cu.getImports()) {
            String name = imp.getNameAsString();
            if (!imp.isStatic() && !imp.isAsterisk() && ctx.fqcnRenames.containsKey(name)) {
                String renamed = ctx.fqcnRenames.get(name);
                int dot = renamed.lastIndexOf('.');
                if (dot > 0 && renamed.substring(0, dot).equals(ctx.targetPackage)) continue;
                name = renamed;
            }
            String value = (imp.isStatic() ? "static " : "") + name + (imp.isAsterisk() ? ".*" : "");
            if (!imp.isStatic() && !imp.isAsterisk()) {
                int dot = name.lastIndexOf('.');
                if (dot > 0 && name.substring(0, dot).equals(ctx.targetPackage)) continue;
            }
            if (added.add(value)) {
                result.variables.add(new VarDef(VAR_IMPORT, value));
            }
        }
        if (!originalPackage.isEmpty() && !originalPackage.equals(ctx.targetPackage)
                && ctx.packagesWithSources.contains(originalPackage)) {
            String value = originalPackage + ".*";
            if (added.add(value)) result.variables.add(new VarDef(VAR_IMPORT, value));
        }
    }

    // ---------------------------------------------------------------- views

    private static MethodDeclaration findOnCreate(ClassOrInterfaceDeclaration clazz) {
        for (MethodDeclaration m : clazz.getMethodsByName("onCreate")) {
            if (m.getParameters().size() == 1 && m.getParameter(0).getTypeAsString().endsWith("Bundle")) {
                return m;
            }
        }
        return null;
    }

    /** R.id.foo -> "foo" */
    private static String idReference(Expression e) {
        if (e instanceof FieldAccessExpr fa && fa.getScope() instanceof FieldAccessExpr scope
                && scope.getNameAsString().equals("id") && scope.getScope().toString().endsWith("R")) {
            return fa.getNameAsString();
        }
        return null;
    }

    /** findViewById(R.id.foo) / (Button) findViewById(R.id.foo) -> "foo" */
    private static String findViewByIdTarget(Expression value) {
        Expression e = value;
        while (e instanceof CastExpr cast) e = cast.getExpression();
        while (e instanceof EnclosedExpr enc) e = enc.getInner();
        if (e instanceof MethodCallExpr call && (call.getNameAsString().equals("findViewById")
                || call.getNameAsString().equals("requireViewById"))
                && call.getArguments().size() == 1
                && (call.getScope().isEmpty() || call.getScope().get() instanceof ThisExpr)) {
            return idReference(call.getArgument(0));
        }
        return null;
    }

    private void collectViewAssignments(ClassOrInterfaceDeclaration clazz, BlockStmt body,
                                        Map<String, String> renames, Set<String> viewFields) {
        Set<String> fieldNames = new HashSet<>();
        for (FieldDeclaration f : clazz.getFields()) {
            for (VariableDeclarator v : f.getVariables()) fieldNames.add(v.getNameAsString());
        }
        Set<String> usedTargets = new HashSet<>();
        for (Statement stmt : body.getStatements()) {
            if (!(stmt instanceof ExpressionStmt es)) continue;
            Expression expr = es.getExpression();
            if (expr instanceof AssignExpr assign && assign.getOperator() == AssignExpr.Operator.ASSIGN) {
                String target = simpleTarget(assign.getTarget());
                String id = findViewByIdTarget(assign.getValue());
                if (target != null && id != null && ctx.views.containsKey(id) && fieldNames.contains(target)) {
                    if (!target.equals(id)) {
                        if (fieldNames.contains(id) || !usedTargets.add(id)) continue;
                        renames.put(target, id);
                    } else {
                        usedTargets.add(id);
                    }
                    viewFields.add(target);
                }
            } else if (expr instanceof VariableDeclarationExpr decl && decl.getVariables().size() == 1) {
                VariableDeclarator v = decl.getVariable(0);
                String id = v.getInitializer().map(JavaLogicConverter::findViewByIdTarget).orElse(null);
                if (id != null && ctx.views.containsKey(id) && !fieldNames.contains(id)) {
                    if (!v.getNameAsString().equals(id)) {
                        // Local variable: rename only inside onCreate
                        renameNameInside(body, v.getNameAsString(), id);
                    }
                }
            }
        }
    }

    private static String simpleTarget(Expression target) {
        if (target instanceof NameExpr n) return n.getNameAsString();
        if (target instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr) return fa.getNameAsString();
        return null;
    }

    private String findBindingField(ClassOrInterfaceDeclaration clazz, MethodDeclaration onCreate) {
        if (onCreate == null || onCreate.getBody().isEmpty()) return null;
        for (Statement stmt : onCreate.getBody().get().getStatements()) {
            if (stmt instanceof ExpressionStmt es && es.getExpression() instanceof AssignExpr assign) {
                String target = simpleTarget(assign.getTarget());
                if (target != null && assign.getValue() instanceof MethodCallExpr call
                        && call.getNameAsString().equals("inflate") && call.getScope().isPresent()
                        && call.getScope().get().toString().endsWith("Binding")) {
                    result.detectedLayout = bindingClassToLayout(call.getScope().get().toString());
                    return target;
                }
            }
        }
        return null;
    }

    /** True if the binding field is only assigned and passed to setContentView(binding.getRoot()). */
    private static boolean isOnlyUsedForSetup(ClassOrInterfaceDeclaration clazz, String bindingField) {
        for (NameExpr n : clazz.findAll(NameExpr.class)) {
            if (!n.getNameAsString().equals(bindingField)) continue;
            Optional<Node> parent = n.getParentNode();
            if (parent.isPresent() && parent.get() instanceof AssignExpr a && a.getTarget() == n) continue;
            if (parent.isPresent() && parent.get() instanceof MethodCallExpr getRoot
                    && getRoot.getNameAsString().equals("getRoot") && getRoot.getParentNode().isPresent()
                    && getRoot.getParentNode().get() instanceof MethodCallExpr scv
                    && scv.getNameAsString().equals("setContentView")) {
                continue;
            }
            return false;
        }
        return true;
    }

    static String bindingClassToLayout(String bindingClass) {
        String simple = bindingClass.substring(bindingClass.lastIndexOf('.') + 1);
        simple = simple.substring(0, simple.length() - "Binding".length());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < simple.length(); i++) {
            char c = simple.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0) sb.append('_');
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** binding.btnLogin -> btn_login (the Sketchware view field) */
    private void convertBindingAccess(ClassOrInterfaceDeclaration clazz, String bindingField) {
        Map<String, String> camelToId = new HashMap<>();
        for (String id : ctx.views.keySet()) {
            camelToId.put(snakeToCamel(id), id);
        }
        for (FieldAccessExpr fa : clazz.findAll(FieldAccessExpr.class)) {
            Expression scope = fa.getScope();
            boolean isBinding = (scope instanceof NameExpr n && n.getNameAsString().equals(bindingField))
                    || (scope instanceof FieldAccessExpr sfa && sfa.getScope() instanceof ThisExpr
                    && sfa.getNameAsString().equals(bindingField));
            if (isBinding && camelToId.containsKey(fa.getNameAsString())) {
                fa.replace(new NameExpr(camelToId.get(fa.getNameAsString())));
            }
        }
    }

    static String snakeToCamel(String id) {
        StringBuilder sb = new StringBuilder();
        boolean upper = false;
        for (char c : id.toCharArray()) {
            if (c == '_') {
                upper = true;
            } else {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        return sb.toString();
    }

    private static void renameNameInside(Node root, String from, String to) {
        for (NameExpr n : root.findAll(NameExpr.class)) {
            if (n.getNameAsString().equals(from)) n.setName(to);
        }
        for (VariableDeclarator v : root.findAll(VariableDeclarator.class)) {
            if (v.getNameAsString().equals(from)) v.setName(to);
        }
    }

    private void applyViewRenames(ClassOrInterfaceDeclaration clazz, Map<String, String> renames) {
        if (renames.isEmpty()) return;
        for (NameExpr n : clazz.findAll(NameExpr.class)) {
            String to = renames.get(n.getNameAsString());
            if (to != null) n.setName(to);
        }
        for (FieldAccessExpr fa : clazz.findAll(FieldAccessExpr.class)) {
            if (fa.getScope() instanceof ThisExpr t && t.getTypeName().isEmpty()) {
                String to = renames.get(fa.getNameAsString());
                if (to != null) fa.setName(to);
            }
        }
    }

    private void applyClassRenames(ClassOrInterfaceDeclaration clazz, String originalSimpleName) {
        Map<String, String> renames = new HashMap<>(ctx.classRenames);
        if (!originalSimpleName.equals(ctx.activityName)) renames.put(originalSimpleName, ctx.activityName);
        if (renames.isEmpty()) return;
        for (ClassOrInterfaceType t : clazz.findAll(ClassOrInterfaceType.class)) {
            String to = renames.get(t.getNameAsString());
            if (to != null && t.getScope().isEmpty()) t.setName(to);
        }
        for (NameExpr n : clazz.findAll(NameExpr.class)) {
            String to = renames.get(n.getNameAsString());
            if (to != null) n.setName(to);
        }
        for (ThisExpr t : clazz.findAll(ThisExpr.class)) {
            if (t.getTypeName().isPresent()) {
                String to = renames.get(t.getTypeName().get().asString());
                if (to != null) t.setTypeName(new Name(to));
            }
        }
        for (SuperExpr s : clazz.findAll(SuperExpr.class)) {
            if (s.getTypeName().isPresent()) {
                String to = renames.get(s.getTypeName().get().asString());
                if (to != null) s.setTypeName(new Name(to));
            }
        }
    }

    private void applyLayoutRenames(ClassOrInterfaceDeclaration clazz) {
        if (ctx.layoutRenames.isEmpty()) return;
        for (FieldAccessExpr fa : clazz.findAll(FieldAccessExpr.class)) {
            if (fa.getScope() instanceof FieldAccessExpr scope && scope.getNameAsString().equals("layout")
                    && scope.getScope().toString().endsWith("R")) {
                String to = ctx.layoutRenames.get(fa.getNameAsString());
                if (to != null) fa.setName(to);
            }
        }
    }

    private void applyMethodRenames(ClassOrInterfaceDeclaration clazz, Map<String, String> renames) {
        if (renames.isEmpty()) return;
        for (MethodCallExpr call : clazz.findAll(MethodCallExpr.class)) {
            String to = renames.get(call.getNameAsString());
            if (to == null) continue;
            if (call.getScope().isEmpty() || (call.getScope().get() instanceof ThisExpr t
                    && (t.getTypeName().isEmpty() || t.getTypeName().get().asString().equals(ctx.activityName)))) {
                call.setName(to);
            }
        }
        for (MethodReferenceExpr ref : clazz.findAll(MethodReferenceExpr.class)) {
            String to = renames.get(ref.getIdentifier());
            if (to != null && ref.getScope() instanceof ThisExpr) ref.setIdentifier(to);
        }
        for (MethodDeclaration m : clazz.getMethods()) {
            String to = renames.get(m.getNameAsString());
            if (to != null && !to.startsWith("_")) m.setName(to);
        }
    }

    // ---------------------------------------------------------------- fields

    private static String normalizeType(String type) {
        return type.replace(" ", "").replace("java.util.", "").replace("java.lang.", "");
    }

    private void convertField(FieldDeclaration field, Set<String> viewFieldNames, Map<String, String> pendingComponents) {
        boolean plain = !field.isStatic() && !field.isFinal() && !field.isTransient() && !field.isVolatile()
                && field.getAnnotations().isEmpty();
        for (VariableDeclarator v : field.getVariables()) {
            String name = v.getNameAsString();
            if (viewFieldNames.contains(name) || ctx.views.containsKey(name)) {
                // Sketchware declares a field for every view of the layout
                continue;
            }
            String type = normalizeType(v.getTypeAsString());
            Optional<Expression> init = v.getInitializer();
            String initText = init.map(e -> e.toString().replace(" ", "")).orElse(null);

            if (plain && init.isPresent() && canMoveLiteralInitializer(v)) {
                int nativeType = type.equals("double") ? VAR_NUMBER : type.equals("String") ? VAR_STRING : type.equals("boolean") ? VAR_BOOLEAN : -1;
                if (nativeType >= 0) {
                    addVariable(nativeType, name, nativeType == VAR_NUMBER ? 'd' : nativeType == VAR_STRING ? 's' : 'b');
                    fieldAssignments.add(parseStatement(name + " = " + init.get() + ";"));
                    result.notes.add("Variable " + name + " imported with its initial value at the start of onCreate");
                    continue;
                }
            }
            if (plain) {
                switch (type) {
                    case "boolean" -> {
                        if (initText == null || initText.equals("false")) {
                            addVariable(VAR_BOOLEAN, name, 'b');
                            continue;
                        }
                    }
                    case "double" -> {
                        if (initText == null || initText.matches("0(\\.0*)?d?")) {
                            addVariable(VAR_NUMBER, name, 'd');
                            continue;
                        }
                    }
                    case "String" -> {
                        if (initText == null || initText.equals("\"\"")) {
                            addVariable(VAR_STRING, name, 's');
                            continue;
                        }
                    }
                    case "HashMap<String,Object>" -> {
                        if (initText != null && (initText.equals("newHashMap<>()") || initText.equals("newHashMap<String,Object>()"))) {
                            addVariable(VAR_MAP, name, 'a');
                            continue;
                        }
                    }
                    case "ArrayList<String>", "ArrayList<Double>", "ArrayList<HashMap<String,Object>>" -> {
                        if (initText != null && initText.startsWith("newArrayList<") && initText.endsWith(">()")) {
                            int listType = type.equals("ArrayList<String>") ? LIST_STRING
                                    : type.equals("ArrayList<Double>") ? LIST_NUMBER : LIST_MAP;
                            result.lists.add(new VarDef(listType, name));
                            listTypes.put(name, listType);
                            continue;
                        }
                    }
                    case "Intent" -> {
                        if (initText != null && initText.equals("newIntent()")) {
                            addComponent(COMPONENT_INTENT, name, "");
                            continue;
                        }
                    }
                    case "Calendar" -> {
                        if (initText != null && initText.equals("Calendar.getInstance()")) {
                            addComponent(COMPONENT_CALENDAR, name, "");
                            continue;
                        }
                    }
                    case "SharedPreferences", "Vibrator" -> {
                        if (initText == null) {
                            // Becomes a component if onCreate initializes it the Sketchware way
                            pendingComponents.put(name, fieldText(field, v));
                            continue;
                        }
                    }
                    default -> {
                    }
                }
            }
            addCustomField(fieldText(field, v));
        }
    }

    private boolean canMoveLiteralInitializer(VariableDeclarator variable) {
        Expression init = variable.getInitializer().orElse(null);
        if (!(init instanceof StringLiteralExpr || init instanceof BooleanLiteralExpr || init instanceof DoubleLiteralExpr
                || init instanceof IntegerLiteralExpr || init instanceof UnaryExpr u && (u.getExpression() instanceof DoubleLiteralExpr || u.getExpression() instanceof IntegerLiteralExpr))) return false;
        if (sourceClass == null || !sourceClass.getConstructors().isEmpty()
                || sourceClass.getMembers().stream().anyMatch(m -> m instanceof com.github.javaparser.ast.body.InitializerDeclaration)) return false;
        String name = variable.getNameAsString();
        for (FieldDeclaration field : sourceClass.getFields()) for (VariableDeclarator other : field.getVariables()) {
            if (other == variable || other.getInitializer().isEmpty()) continue;
            Expression expression = other.getInitializer().get();
            if (!expression.findAll(MethodCallExpr.class).isEmpty() || !expression.findAll(ObjectCreationExpr.class).isEmpty()) return false;
            if (other.getInitializer().get().findAll(NameExpr.class).stream().anyMatch(n -> n.getNameAsString().equals(name))
                    || other.getInitializer().get().findAll(FieldAccessExpr.class).stream().anyMatch(n -> n.getNameAsString().equals(name))) return false;
        }
        // Overrides outside the known post-onCreate lifecycle may observe a field during construction.
        for (MethodDeclaration method : sourceClass.getMethods())
            if (method.getAnnotations().stream().anyMatch(a -> a.getNameAsString().equals("Override"))
                    && !method.getNameAsString().equals("onCreate") && !LIFECYCLE_EVENTS.contains(method.getNameAsString())) return false;
        return true;
    }

    private void addVariable(int type, String name, char typeChar) {
        result.variables.add(new VarDef(type, name));
        varTypes.put(name, typeChar);
    }

    private void addComponent(int type, String id, String param1) {
        result.components.add(new ComponentDef(type, id, param1));
        componentTypes.put(id, type);
    }

    private static String fieldText(FieldDeclaration field, VariableDeclarator v) {
        StringBuilder sb = new StringBuilder();
        for (AnnotationExpr a : field.getAnnotations()) sb.append(a).append(' ');
        for (Modifier m : field.getModifiers()) sb.append(m.getKeyword().asString()).append(' ');
        sb.append(v.getType()).append(' ').append(v.getNameAsString());
        v.getInitializer().ifPresent(e -> sb.append(" = ").append(e));
        return sb.toString();
    }

    /** Single line fields become Sketchware "custom variables", multi-line ones custom variable blocks. */
    private void addCustomField(String declaration) {
        String text = declaration.trim();
        if (text.endsWith(";")) text = text.substring(0, text.length() - 1);
        if (!text.contains("\n") && !text.contains("\r")) {
            result.variables.add(new VarDef(VAR_CUSTOM, text));
        } else {
            addRawMember(text + ";");
        }
    }

    // ---------------------------------------------------------------- raw members

    private final List<String> rawMembers = new ArrayList<>();
    private final List<String> rawInitializers = new ArrayList<>();

    private void addRawMember(String code) {
        rawMembers.add(code);
        result.rawMembers++;
    }

    private void finishMembersMoreBlock() {
        if (rawMembers.isEmpty() && rawInitializers.isEmpty()) return;
        MoreBlockDef def = new MoreBlockDef();
        def.name = MEMBERS_MOREBLOCK;
        def.spec = MEMBERS_MOREBLOCK;
        sink = new BlockSink();
        int previous = -1;
        for (String member : rawMembers) {
            BlockBean b = sink.add("addCustomVariable", " ", "", "Custom Variable Block: add variable %s", rawParam(member));
            if (previous >= 0) sink.get(previous).nextBlock = Integer.parseInt(b.id);
            previous = sink.indexOf(b);
        }
        for (String init : rawInitializers) {
            BlockBean b = sink.add("addInitializer", " ", "", "Initializer Block: add initializer %s", rawParam(init));
            if (previous >= 0) sink.get(previous).nextBlock = Integer.parseInt(b.id);
            previous = sink.indexOf(b);
        }
        def.blocks = sink.blocks;
        result.moreBlocks.add(def);
    }

    private static <T extends Node> T stripPublic(T node) {
        if (node instanceof TypeDeclaration<?> t) {
            t.getModifiers().removeIf(m -> m.getKeyword() == Modifier.Keyword.PUBLIC);
        }
        return node;
    }

    // ---------------------------------------------------------------- onCreate

    private void convertOnCreate(MethodDeclaration onCreate, Map<String, String> pendingComponents) {
        BlockStmt body = onCreate.getBody().get();
        String savedStateName = onCreate.getParameter(0).getNameAsString();
        List<Statement> logic = new ArrayList<>(fieldAssignments);
        boolean superCalled = false;
        for (Statement stmt : body.getStatements()) {
            if (stmt instanceof ExpressionStmt es) {
                Expression expr = es.getExpression();
                if (expr instanceof MethodCallExpr call) {
                    if (call.getNameAsString().equals("onCreate") && call.getScope().isPresent()
                            && call.getScope().get() instanceof SuperExpr) {
                        superCalled = true;
                        continue;
                    }
                    if (call.getNameAsString().equals("setContentView") && (call.getScope().isEmpty()
                            || call.getScope().get() instanceof ThisExpr)
                            && (bindingConverted || !call.toString().contains(".getRoot()"))) {
                        if (call.getArguments().size() == 1 && call.getArgument(0) instanceof FieldAccessExpr fa
                                && fa.getScope().toString().endsWith("R.layout")) {
                            result.detectedLayout = fa.getNameAsString();
                        }
                        continue;
                    }
                    if (extractListener(call)) continue;
                } else if (expr instanceof AssignExpr assign && assign.getOperator() == AssignExpr.Operator.ASSIGN) {
                    String target = simpleTarget(assign.getTarget());
                    if (target != null) {
                        if (findViewByIdTarget(assign.getValue()) != null && ctx.views.containsKey(target)) {
                            continue;
                        }
                        if (bindingConverted && assign.getValue() instanceof MethodCallExpr call && call.getNameAsString().equals("inflate")
                                && call.getScope().isPresent() && call.getScope().get().toString().endsWith("Binding")) {
                            continue;
                        }
                        if (pendingComponents.containsKey(target) && extractComponentInit(target, assign.getValue())) {
                            pendingComponents.remove(target);
                            continue;
                        }
                    }
                } else if (expr instanceof VariableDeclarationExpr decl && decl.getVariables().size() == 1) {
                    VariableDeclarator v = decl.getVariable(0);
                    String id = v.getInitializer().map(JavaLogicConverter::findViewByIdTarget).orElse(null);
                    if (id != null && v.getNameAsString().equals(id) && ctx.views.containsKey(id)) {
                        continue;
                    }
                }
            }
            if (!superCalled) {
                result.warnings.add("Statement before super.onCreate() moved after it: " + firstLine(stmt));
            }
            logic.add(stmt);
        }

        boolean usesSavedState = false;
        for (Statement stmt : logic) {
            for (NameExpr n : stmt.findAll(NameExpr.class)) {
                if (n.getNameAsString().equals(savedStateName)) usesSavedState = true;
            }
        }
        if (usesSavedState) {
            addCustomField("private Bundle " + savedStateName);
            rawInitializers.add(savedStateName + " = _savedInstanceState;");
        }

        sink = new BlockSink();
        currentArgs = Collections.emptyMap();
        currentReturn = ' ';
        convertStatements(logic);
        result.initializeLogic = sink.blocks;
    }

    private boolean extractComponentInit(String field, Expression value) {
        Expression e = value;
        while (e instanceof CastExpr cast) e = cast.getExpression();
        if (e instanceof MethodCallExpr call) {
            String scope = call.getScope().map(Object::toString).orElse("");
            boolean ownScope = scope.isEmpty() || scope.equals("this") || scope.equals("getApplicationContext()");
            if (call.getNameAsString().equals("getSharedPreferences") && ownScope && call.getArguments().size() == 2
                    && call.getArgument(0) instanceof StringLiteralExpr name
                    && call.getArgument(1).toString().matches("(Context\\.|Activity\\.)?MODE_PRIVATE|0")
                    && name.asString().matches("[\\w.\\- ]*")) {
                addComponent(COMPONENT_SHAREDPREF, field, name.asString());
                return true;
            }
            if (call.getNameAsString().equals("getSystemService") && ownScope && call.getArguments().size() == 1
                    && call.getArgument(0).toString().endsWith("VIBRATOR_SERVICE") && value instanceof CastExpr) {
                addComponent(COMPONENT_VIBRATOR, field, "");
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- view events

    /** Turns "view.setOnClickListener(...)" etc. into Sketchware view events. */
    private boolean extractListener(MethodCallExpr call) {
        if (call.getScope().isEmpty() || !(call.getScope().get() instanceof NameExpr scope)) return false;
        String viewId = scope.getNameAsString();
        Integer viewType = ctx.views.get(viewId);
        if (viewType == null || call.getArguments().size() != 1) return false;
        Expression listener = call.getArgument(0);
        String method = call.getNameAsString();

        String eventName;
        List<String> paramRenames;
        BlockStmt body;
        boolean fromLambda = listener instanceof LambdaExpr;
        switch (method) {
            case "setOnClickListener" -> {
                eventName = "onClick";
                paramRenames = List.of("_view");
                body = listenerBody(listener, "onClick", 1);
            }
            case "setOnCheckedChangeListener" -> {
                if (!CHECKABLE_VIEW_TYPES.contains(viewType)) return false;
                eventName = "onCheckedChange";
                paramRenames = List.of("_param1", "_isChecked");
                body = listenerBody(listener, "onCheckedChanged", 2);
            }
            case "addTextChangedListener" -> {
                if (!TEXT_INPUT_VIEW_TYPES.contains(viewType)) return false;
                eventName = "onTextChanged";
                paramRenames = List.of("_param1", "_param2", "_param3", "_param4");
                body = textWatcherBody(listener);
            }
            default -> {
                return false;
            }
        }
        if (body == null) return false;
        for (EventDef existing : result.events) {
            if (existing.bean.targetId.equals(viewId) && existing.bean.eventName.equals(eventName)) return false;
        }

        List<String> paramNames = listenerParamNames(listener, method.equals("addTextChangedListener") ? "onTextChanged" : null);
        for (int i = 0; i < paramNames.size() && i < paramRenames.size(); i++) {
            String from = paramNames.get(i);
            if (!from.equals(paramRenames.get(i))) renameNameInside(body, from, paramRenames.get(i));
        }
        if (fromLambda) {
            // "this" inside a lambda is the activity, inside Sketchware's anonymous listener it isn't
            for (ThisExpr t : body.findAll(ThisExpr.class)) {
                if (t.getTypeName().isEmpty()) t.setTypeName(new Name(ctx.activityName));
            }
        }

        EventDef def = new EventDef();
        def.bean = new EventBean(EventBean.EVENT_TYPE_VIEW, viewType, viewId, eventName);
        sink = new BlockSink();
        currentArgs = switch (eventName) {
            case "onCheckedChange" -> Map.of("_isChecked", 'b');
            case "onTextChanged" -> Map.of("_charSeq", 's');
            default -> Collections.emptyMap();
        };
        currentReturn = ' ';
        convertStatements(body.getStatements());
        currentArgs = Collections.emptyMap();
        def.blocks = sink.blocks;
        result.events.add(def);
        return true;
    }

    private static BlockStmt listenerBody(Expression listener, String methodName, int paramCount) {
        if (listener instanceof LambdaExpr lambda) {
            if (lambda.getParameters().size() != paramCount) return null;
            Statement body = lambda.getBody();
            if (body instanceof BlockStmt block) return block;
            if (body instanceof ExpressionStmt es) return new BlockStmt(new NodeList<>(es));
            return null;
        }
        if (listener instanceof ObjectCreationExpr creation && creation.getAnonymousClassBody().isPresent()) {
            NodeList<BodyDeclaration<?>> members = creation.getAnonymousClassBody().get();
            if (members.size() != 1 || !(members.get(0) instanceof MethodDeclaration m)) return null;
            if (!m.getNameAsString().equals(methodName) || m.getParameters().size() != paramCount) return null;
            return m.getBody().orElse(null);
        }
        return null;
    }

    private static BlockStmt textWatcherBody(Expression listener) {
        if (!(listener instanceof ObjectCreationExpr creation) || creation.getAnonymousClassBody().isEmpty()) return null;
        BlockStmt onTextChanged = null;
        for (BodyDeclaration<?> member : creation.getAnonymousClassBody().get()) {
            if (!(member instanceof MethodDeclaration m)) return null;
            String name = m.getNameAsString();
            BlockStmt body = m.getBody().orElse(null);
            if (body == null) return null;
            if (name.equals("onTextChanged") && m.getParameters().size() == 4) {
                onTextChanged = body;
            } else if ((name.equals("beforeTextChanged") || name.equals("afterTextChanged")) && body.getStatements().isEmpty()) {
                // nothing to keep
            } else {
                return null;
            }
        }
        return onTextChanged;
    }

    private static List<String> listenerParamNames(Expression listener, String methodName) {
        List<String> names = new ArrayList<>();
        NodeList<Parameter> params = null;
        if (listener instanceof LambdaExpr lambda) {
            params = lambda.getParameters();
        } else if (listener instanceof ObjectCreationExpr creation && creation.getAnonymousClassBody().isPresent()) {
            for (BodyDeclaration<?> member : creation.getAnonymousClassBody().get()) {
                if (member instanceof MethodDeclaration m && (methodName == null || m.getNameAsString().equals(methodName))) {
                    params = m.getParameters();
                    break;
                }
            }
        }
        if (params != null) {
            for (Parameter p : params) names.add(p.getNameAsString());
        }
        return names;
    }

    // ---------------------------------------------------------------- lifecycle events

    private static boolean isLifecycleOverride(MethodDeclaration m) {
        if (!m.getType().isVoidType() || m.isStatic() || m.getBody().isEmpty() || !lifecycleSuperFits(m)) return false;
        if (m.getNameAsString().equals("onActivityResult")) {
            return m.getParameters().size() == 3 && m.getParameter(0).getTypeAsString().equals("int")
                    && m.getParameter(1).getTypeAsString().equals("int") && m.getParameter(2).getTypeAsString().endsWith("Intent");
        }
        if (Set.of("onPostCreate", "onSaveInstanceState", "onRestoreInstanceState").contains(m.getNameAsString())) {
            return m.getParameters().size() == 1 && m.getParameter(0).getTypeAsString().endsWith("Bundle");
        }
        return m.getParameters().isEmpty();
    }

    private static boolean lifecycleSuperFits(MethodDeclaration m) {
        String name = m.getNameAsString();
        if (name.equals("onBackPressed")) return true; // Its template does not inject super.
        NodeList<Statement> statements = m.getBody().get().getStatements();
        if (statements.isEmpty()) return false;
        int edge = Set.of("onSaveInstanceState", "onRestoreInstanceState").contains(name) ? statements.size() - 1 : 0;
        Statement stmt = statements.get(edge);
        if (!(stmt instanceof ExpressionStmt es) || !(es.getExpression() instanceof MethodCallExpr call)
                || !call.getNameAsString().equals(name) || call.getScope().isEmpty() || !(call.getScope().get() instanceof SuperExpr)
                || call.getArguments().size() != m.getParameters().size()) return false;
        for (int i = 0; i < call.getArguments().size(); i++)
            if (!(call.getArgument(i) instanceof NameExpr n) || !n.getNameAsString().equals(m.getParameter(i).getNameAsString())) return false;
        return m.getBody().get().findAll(MethodCallExpr.class).stream().filter(c -> c.getNameAsString().equals(name)
                && c.getScope().isPresent() && c.getScope().get() instanceof SuperExpr).count() == 1;
    }

    private void convertLifecycle(MethodDeclaration m) {
        String name = m.getNameAsString();
        BlockStmt body = m.getBody().get();
        String[] eventParams = switch (name) {
            case "onPostCreate" -> new String[]{"_savedInstanceState"};
            case "onSaveInstanceState" -> new String[]{"outState"};
            case "onRestoreInstanceState" -> new String[]{"savedInstanceState"};
            case "onActivityResult" -> new String[]{"_requestCode", "_resultCode", "_data"};
            default -> new String[0];
        };
        for (int i = 0; i < eventParams.length; i++) renameNameInside(body, m.getParameter(i).getNameAsString(), eventParams[i]);
        List<Statement> statements = new ArrayList<>(body.getStatements());
        if (!name.equals("onBackPressed")) {
            // Sketchware's template already calls super.<name>(...)
            statements.removeIf(s -> s instanceof ExpressionStmt es && es.getExpression() instanceof MethodCallExpr call
                    && call.getNameAsString().equals(name) && call.getScope().isPresent()
                    && call.getScope().get() instanceof SuperExpr);
        }
        EventDef def = new EventDef();
        def.bean = new EventBean(EventBean.EVENT_TYPE_ACTIVITY, 0, name, name);
        sink = new BlockSink();
        currentArgs = Collections.emptyMap();
        currentReturn = ' ';
        convertStatements(statements);
        def.blocks = sink.blocks;
        result.events.add(def);
    }

    // ---------------------------------------------------------------- More Blocks

    /** A Java method signature that maps 1:1 to a Sketchware More Block. */
    static class MoreBlockSig {
        /** ' ' void, 's', 'd', 'b', or "a|Map", "l|List String", "l|List Map", "v|View" */
        String returnType;
        final List<Character> paramKinds = new ArrayList<>();
        /** For 'm' params the Sketchware type, e.g. varMap */
        final List<String> paramMTypes = new ArrayList<>();
        final List<String> paramNames = new ArrayList<>();
        /** Java type when the param needs a cast copy (int/long/...), else null */
        final List<String> castTypes = new ArrayList<>();

        static MoreBlockSig from(MethodDeclaration m) {
            if (m.isStatic() || m.isAbstract() || m.isNative() || m.isSynchronized() || m.getBody().isEmpty()
                    || !m.getTypeParameters().isEmpty() || !m.getThrownExceptions().isEmpty()
                    || !m.getAnnotations().isEmpty()) {
                return null;
            }
            MoreBlockSig sig = new MoreBlockSig();
            String ret = normalizeType(m.getTypeAsString());
            sig.returnType = switch (ret) {
                case "void" -> " ";
                case "String" -> "s";
                case "double" -> "d";
                case "int", "float", "short", "byte" -> "d|" + ret;
                case "boolean" -> "b";
                case "HashMap<String,Object>" -> "a|Map";
                case "ArrayList<String>" -> "l|List String";
                case "ArrayList<HashMap<String,Object>>" -> "l|List Map";
                case "View" -> "v|View";
                default -> null;
            };
            if (sig.returnType == null) return null;
            for (Parameter p : m.getParameters()) {
                if (p.isVarArgs() || !p.getAnnotations().isEmpty()) return null;
                String type = normalizeType(p.getTypeAsString());
                char kind;
                String mType = null;
                String cast = null;
                switch (type) {
                    case "String" -> kind = 's';
                    case "double" -> kind = 'd';
                    case "boolean" -> kind = 'b';
                    // Long -> Double loses integer precision above 2^53; retain such methods as source.
                    case "int", "float", "short", "byte" -> {
                        kind = 'd';
                        cast = type;
                    }
                    case "HashMap<String,Object>" -> {
                        kind = 'm';
                        mType = "varMap";
                    }
                    case "ArrayList<String>" -> {
                        kind = 'm';
                        mType = "listStr";
                    }
                    case "ArrayList<HashMap<String,Object>>" -> {
                        kind = 'm';
                        mType = "listMap";
                    }
                    case "ArrayList<Double>" -> {
                        kind = 'm';
                        mType = "listInt";
                    }
                    case "View" -> {
                        kind = 'm';
                        mType = "view";
                    }
                    case "TextView" -> {
                        kind = 'm';
                        mType = "textview";
                    }
                    case "EditText" -> {
                        kind = 'm';
                        mType = "edittext";
                    }
                    case "ImageView" -> {
                        kind = 'm';
                        mType = "imageview";
                    }
                    case "Intent" -> {
                        kind = 'm';
                        mType = "intent";
                    }
                    default -> {
                        return null;
                    }
                }
                sig.paramKinds.add(kind);
                sig.paramMTypes.add(mType);
                sig.paramNames.add(p.getNameAsString());
                sig.castTypes.add(cast);
            }
            return sig;
        }

        String typeSuffix() {
            return switch (returnType) {
                case " " -> "";
                case "s" -> "[String]";
                case "d" -> "[double]";
                case "b" -> "[boolean]";
                default -> "[" + returnType + "]";
            };
        }

        /** Spec without return type, used by "definedFunc" blocks. */
        String callSpec(String methodName) {
            StringBuilder sb = new StringBuilder(methodName);
            for (int i = 0; i < paramKinds.size(); i++) {
                sb.append(' ');
                char kind = paramKinds.get(i);
                if (kind == 'm') {
                    sb.append("%m.").append(paramMTypes.get(i)).append('.').append(paramNames.get(i));
                } else {
                    sb.append('%').append(kind).append('.').append(paramNames.get(i));
                }
            }
            return sb.toString();
        }

        String blockType() {
            return returnType.contains("|") ? returnType.substring(0, returnType.indexOf('|')) : returnType;
        }

        String blockTypeName() {
            return returnType.contains("|") ? returnType.substring(returnType.indexOf('|') + 1) : "";
        }
    }

    private void convertMoreBlock(MethodDeclaration m) {
        String javaName = m.getNameAsString();
        MoreBlockSig sig = moreBlockSigs.get("_" + javaName);
        BlockStmt body = m.getBody().get();

        Map<String, Character> args = new HashMap<>();
        List<Statement> prologue = new ArrayList<>();
        for (int i = 0; i < sig.paramNames.size(); i++) {
            String p = sig.paramNames.get(i);
            String sw = "_" + p;
            String cast = sig.castTypes.get(i);
            if (cast != null) {
                prologue.add(parseStatement(cast + " " + p + " = (" + cast + ") " + sw + ";"));
            } else if (isReassignedOrShadowed(body, p)) {
                String javaType = javaTypeOf(m.getParameter(i).getType());
                prologue.add(parseStatement(javaType + " " + p + " = " + sw + ";"));
            } else {
                renameNameInside(body, p, sw);
                char kind = sig.paramKinds.get(i);
                if (kind != 'm') args.put(sw, kind);
            }
        }

        MoreBlockDef def = new MoreBlockDef();
        String nameWithType = javaName + sig.typeSuffix();
        def.name = nameWithType;
        def.spec = sig.callSpec(javaName).replaceFirst(java.util.regex.Pattern.quote(javaName), nameWithType.replace("$", "\\$"));

        sink = new BlockSink();
        currentArgs = args;
        currentReturn = sig.returnType.length() == 1 ? sig.returnType.charAt(0) : 'x';
        List<Statement> statements = new ArrayList<>(prologue);
        statements.addAll(body.getStatements());
        convertStatements(statements);
        def.blocks = sink.blocks;
        result.moreBlocks.add(def);
        currentArgs = Collections.emptyMap();
        currentReturn = ' ';
    }

    private static String javaTypeOf(Type type) {
        return type.toString();
    }

    private static boolean isReassignedOrShadowed(BlockStmt body, String name) {
        for (AssignExpr a : body.findAll(AssignExpr.class)) {
            if (a.getTarget() instanceof NameExpr n && n.getNameAsString().equals(name)) return true;
        }
        for (UnaryExpr u : body.findAll(UnaryExpr.class)) {
            if (u.getExpression() instanceof NameExpr n && n.getNameAsString().equals(name)
                    && (u.getOperator() == UnaryExpr.Operator.POSTFIX_INCREMENT || u.getOperator() == UnaryExpr.Operator.POSTFIX_DECREMENT
                    || u.getOperator() == UnaryExpr.Operator.PREFIX_INCREMENT || u.getOperator() == UnaryExpr.Operator.PREFIX_DECREMENT)) {
                return true;
            }
        }
        for (VariableDeclarator v : body.findAll(VariableDeclarator.class)) {
            if (v.getNameAsString().equals(name)) return true;
        }
        for (Parameter p : body.findAll(Parameter.class)) {
            if (p.getNameAsString().equals(name)) return true;
        }
        return false;
    }

    static BlockBean nativeStatement(Context ctx, Result environment, BlockSink target, String code,
                                     Map<String, Character> arguments, char returns, Set<String> shadowed,
                                     Map<String, MoreBlockSig> functions) {
        if (!ctx.convertBlocks) return null;
        JavaLogicConverter converter = new JavaLogicConverter(ctx);
        for (VarDef v : environment.variables) {
            char kind = v.type == VAR_STRING ? 's' : v.type == VAR_NUMBER ? 'd' : v.type == VAR_BOOLEAN ? 'b' : '?';
            if (kind != '?' && !shadowed.contains(v.name)) converter.varTypes.put(v.name, kind);
        }
        for (ComponentDef c : environment.components) converter.componentTypes.put(c.id, c.type);
        for (VarDef l : environment.lists) converter.listTypes.put(l.name, l.type);
        converter.moreBlockSigs.putAll(functions);
        converter.currentArgs = arguments;
        converter.currentReturn = returns;
        converter.sink = target;
        int size = target.blocks.size(), next = target.nextId;
        try {
            BlockBean root = converter.tryConvertStatement(parseStatement(code.endsWith(";") || code.endsWith("}") ? code : code + ";"));
            if (root != null && target.blocks.subList(size, target.blocks.size()).stream()
                    .noneMatch(b -> b.opCode.equals("addSourceDirectly") || b.opCode.startsWith("asd"))) return root;
        } catch (RuntimeException ignored) { }
        while (target.blocks.size() > size) target.blocks.remove(target.blocks.size() - 1);
        target.nextId = next;
        return null;
    }

    private static Statement parseStatement(String code) {
        return new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
                .parseStatement(code).getResult().orElseThrow();
    }

    // ---------------------------------------------------------------- blocks

    /** Collects blocks of one event, in creation order (the first block is the event's first statement). */
    static class BlockSink {
        final ArrayList<BlockBean> blocks = new ArrayList<>();
        int nextId = 10;

        BlockBean add(String opCode, String type, String typeName, String spec, String... params) {
            BlockBean b = new BlockBean();
            b.id = String.valueOf(nextId++);
            b.opCode = opCode;
            b.type = type;
            b.typeName = typeName;
            b.spec = spec;
            b.parameters = new ArrayList<>();
            for (String p : params) b.parameters.add(p);
            blocks.add(b);
            return b;
        }

        BlockBean get(int index) {
            return blocks.get(index);
        }

        int indexOf(BlockBean b) {
            return blocks.indexOf(b);
        }
    }

    /** Raw code for a parameter; must never start with '@' (that means "block reference"). */
    private static String rawParam(String code) {
        return code.startsWith("@") ? " " + code : code;
    }

    private static String ref(BlockBean b) {
        return "@" + b.id;
    }

    /** Converts statements into a chain, returns the id of the first block or -1. */
    private int convertStatements(List<Statement> statements) {
        int first = -1;
        BlockBean previous = null;
        for (Statement stmt : statements) {
            BlockBean b = convertStatement(stmt);
            if (b == null) continue;
            if (previous == null) {
                first = Integer.parseInt(b.id);
            } else {
                previous.nextBlock = Integer.parseInt(b.id);
            }
            previous = b;
        }
        return first;
    }

    private int convertBody(Statement body) {
        if (body instanceof BlockStmt block) return convertStatements(block.getStatements());
        return convertStatements(List.of(body));
    }

    private BlockBean asd(Statement stmt) {
        result.sourceStatements++;
        return sink.add("addSourceDirectly", " ", "", "add source directly %s.inputOnly", rawParam(stmt.toString()));
    }

    private BlockBean convertStatement(Statement stmt) {
        if (!ctx.convertBlocks) return asd(stmt);
        BlockBean b;
        try {
            b = tryConvertStatement(stmt);
        } catch (RuntimeException e) {
            b = null;
        }
        if (b == null) return asd(stmt);
        result.blockStatements++;
        return b;
    }

    /** Returns null when the statement has no block equivalent (caller falls back to a source block). */
    private BlockBean tryConvertStatement(Statement stmt) {
        int mark = sink.blocks.size();
        int markId = sink.nextId;
        BlockBean b = convertStatementInner(stmt);
        if (b == null) {
            // Drop partially created blocks
            while (sink.blocks.size() > mark) sink.blocks.remove(sink.blocks.size() - 1);
            sink.nextId = markId;
        }
        return b;
    }

    private BlockBean convertStatementInner(Statement stmt) {
        if (stmt instanceof IfStmt ifStmt) {
            boolean hasElse = ifStmt.getElseStmt().isPresent();
            BlockBean b = hasElse
                    ? sink.add("ifElse", "e", "", "if %b then")
                    : sink.add("if", "c", "", "if %b then");
            b.parameters.add(bool(ifStmt.getCondition()));
            b.subStack1 = convertBody(ifStmt.getThenStmt());
            if (hasElse) b.subStack2 = convertBody(ifStmt.getElseStmt().get());
            return b;
        }
        if (stmt instanceof WhileStmt whileStmt) {
            if (whileStmt.getCondition() instanceof BooleanLiteralExpr lit && lit.getValue()) {
                BlockBean b = sink.add("forever", "c", "", "forever");
                b.subStack1 = convertBody(whileStmt.getBody());
                return b;
            }
            BlockBean b = sink.add("whileLoop", "c", "", "while %b");
            b.parameters.add(bool(whileStmt.getCondition()));
            b.subStack1 = convertBody(whileStmt.getBody());
            return b;
        }
        if (stmt instanceof ForStmt forStmt) {
            String loopVar = simpleCountingLoopVar(forStmt);
            if (loopVar == null) return null;
            Expression limit = ((BinaryExpr) forStmt.getCompare().get()).getRight();
            if (!isIntegralLimit(limit)) return null;
            BlockBean b = sink.add("repeatKnownNum", "c", "", "repeat %d: %s.inputOnly ++");
            b.parameters.add(number(limit));
            b.parameters.add(loopVar);
            b.subStack1 = convertBody(forStmt.getBody());
            return b;
        }
        if (stmt instanceof TryStmt tryStmt) {
            if (!tryStmt.getResources().isEmpty() || tryStmt.getFinallyBlock().isPresent()
                    || tryStmt.getCatchClauses().size() != 1) {
                return null;
            }
            CatchClause clause = tryStmt.getCatchClauses().get(0);
            Parameter p = clause.getParameter();
            if (!p.getTypeAsString().equals("Exception")) return null;
            if (!p.getNameAsString().equals("e")) {
                for (NameExpr n : clause.getBody().findAll(NameExpr.class)) {
                    if (n.getNameAsString().equals("e")) return null;
                }
                renameNameInside(clause.getBody(), p.getNameAsString(), "e");
            }
            BlockBean b = sink.add("tryCatch", "e", "", "try");
            b.subStack1 = convertStatements(tryStmt.getTryBlock().getStatements());
            b.subStack2 = convertStatements(clause.getBody().getStatements());
            return b;
        }
        if (stmt instanceof BreakStmt br && br.getLabel().isEmpty()) {
            return sink.add("break", "f", "", "stop");
        }
        if (stmt instanceof ContinueStmt cont && cont.getLabel().isEmpty()) {
            return sink.add("continue", "f", "", "continue");
        }
        if (stmt instanceof ReturnStmt ret && ret.getExpression().isPresent()) {
            Expression value = ret.getExpression().get();
            return switch (currentReturn) {
                case 's' -> {
                    BlockBean b = sink.add("returnString", " ", "", "return %s");
                    b.parameters.add(string(value));
                    yield b;
                }
                case 'd' -> {
                    BlockBean b = sink.add("returnNumber", " ", "", "return %d");
                    b.parameters.add(number(value));
                    yield b;
                }
                case 'b' -> {
                    BlockBean b = sink.add("returnBoolean", " ", "", "return %b");
                    b.parameters.add(bool(value));
                    yield b;
                }
                default -> null;
            };
        }
        if (stmt instanceof ExpressionStmt es) {
            return convertExpressionStatement(es.getExpression());
        }
        return null;
    }

    private static String simpleCountingLoopVar(ForStmt f) {
        if (f.getInitialization().size() != 1 || f.getUpdate().size() != 1 || f.getCompare().isEmpty()) return null;
        if (!(f.getInitialization().get(0) instanceof VariableDeclarationExpr decl) || decl.getVariables().size() != 1) {
            return null;
        }
        VariableDeclarator v = decl.getVariable(0);
        if (!v.getTypeAsString().equals("int") || v.getInitializer().isEmpty()
                || !v.getInitializer().get().toString().equals("0")) {
            return null;
        }
        String name = v.getNameAsString();
        if (!(f.getCompare().get() instanceof BinaryExpr cmp) || cmp.getOperator() != BinaryExpr.Operator.LESS
                || !(cmp.getLeft() instanceof NameExpr left) || !left.getNameAsString().equals(name)) {
            return null;
        }
        Expression update = f.getUpdate().get(0);
        boolean increments = update instanceof UnaryExpr u && u.getExpression() instanceof NameExpr un
                && un.getNameAsString().equals(name)
                && (u.getOperator() == UnaryExpr.Operator.POSTFIX_INCREMENT || u.getOperator() == UnaryExpr.Operator.PREFIX_INCREMENT);
        if (!increments) return null;
        // The loop variable must not be modified inside the body
        for (AssignExpr a : f.getBody().findAll(AssignExpr.class)) {
            if (a.getTarget() instanceof NameExpr n && n.getNameAsString().equals(name)) return null;
        }
        for (UnaryExpr u : f.getBody().findAll(UnaryExpr.class)) {
            if (u.getExpression() instanceof NameExpr n && n.getNameAsString().equals(name)
                    && u.getOperator() != UnaryExpr.Operator.MINUS && u.getOperator() != UnaryExpr.Operator.PLUS
                    && u.getOperator() != UnaryExpr.Operator.LOGICAL_COMPLEMENT && u.getOperator() != UnaryExpr.Operator.BITWISE_COMPLEMENT) {
                return null;
            }
        }
        return name;
    }

    /** "(int)(limit)" must not change the loop's meaning. */
    private boolean isIntegralLimit(Expression limit) {
        if (limit instanceof IntegerLiteralExpr) return true;
        if (limit instanceof MethodCallExpr call && call.getArguments().isEmpty()
                && (call.getNameAsString().equals("size") || call.getNameAsString().equals("length")
                || call.getNameAsString().equals("getCount") || call.getNameAsString().equals("getChildCount"))) {
            return true;
        }
        if (limit instanceof FieldAccessExpr fa && fa.getNameAsString().equals("length")) return true;
        return limit instanceof NameExpr n && !varTypes.containsKey(n.getNameAsString())
                && !currentArgs.containsKey(n.getNameAsString());
    }

    private BlockBean convertExpressionStatement(Expression expr) {
        if (expr instanceof MethodCallExpr call) return convertCallStatement(call);
        if (expr instanceof AssignExpr assign && assign.getOperator() == AssignExpr.Operator.ASSIGN
                && assign.getTarget() instanceof NameExpr target) {
            Character type = varTypes.get(target.getNameAsString());
            if (type == null) return null;
            switch (type) {
                case 's' -> {
                    BlockBean b = sink.add("setVarString", " ", "", "set %m.varStr to %s");
                    b.parameters.add(target.getNameAsString());
                    b.parameters.add(string(assign.getValue()));
                    return b;
                }
                case 'd' -> {
                    BlockBean b = sink.add("setVarInt", " ", "", "set %m.varInt to %d");
                    b.parameters.add(target.getNameAsString());
                    b.parameters.add(number(assign.getValue()));
                    return b;
                }
                case 'b' -> {
                    BlockBean b = sink.add("setVarBoolean", " ", "", "set %m.varBool to %b");
                    b.parameters.add(target.getNameAsString());
                    b.parameters.add(bool(assign.getValue()));
                    return b;
                }
                default -> {
                    return null;
                }
            }
        }
        if (expr instanceof UnaryExpr unary && unary.getExpression() instanceof NameExpr target
                && Character.valueOf('d').equals(varTypes.get(target.getNameAsString()))) {
            switch (unary.getOperator()) {
                case POSTFIX_INCREMENT, PREFIX_INCREMENT -> {
                    return sink.add("increaseInt", " ", "", "%m.varInt increase 1", target.getNameAsString());
                }
                case POSTFIX_DECREMENT, PREFIX_DECREMENT -> {
                    return sink.add("decreaseInt", " ", "", "%m.varInt decrease 1", target.getNameAsString());
                }
                default -> {
                    return null;
                }
            }
        }
        return null;
    }

    private BlockBean convertCallStatement(MethodCallExpr call) {
        String name = call.getNameAsString();
        NodeList<Expression> args = call.getArguments();
        Optional<Expression> scope = call.getScope();
        boolean unscoped = scope.isEmpty() || (scope.get() instanceof ThisExpr t && t.getTypeName().isEmpty());

        // More Block calls
        if (unscoped && moreBlockSigs.containsKey(name)) {
            MoreBlockSig sig = moreBlockSigs.get(name);
            if (!sig.returnType.equals(" ") || sig.paramKinds.size() != args.size()) return null;
            BlockBean b = sink.add("definedFunc", " ", "", sig.callSpec(name.substring(1)));
            addMoreBlockArgs(b, sig, args);
            return b;
        }
        if (unscoped) {
            switch (name) {
                case "finish" -> {
                    if (args.isEmpty()) return sink.add("finishActivity", " ", "", "Finish Activity");
                }
                case "setTitle" -> {
                    if (args.size() == 1) {
                        BlockBean b = sink.add("setTitle", " ", "", "Activity set title %s");
                        b.parameters.add(string(args.get(0)));
                        return b;
                    }
                }
                case "startActivity" -> {
                    if (args.size() == 1 && args.get(0) instanceof NameExpr intent
                            && Integer.valueOf(COMPONENT_INTENT).equals(componentTypes.get(intent.getNameAsString()))) {
                        return sink.add("startActivity", " ", "", "StartActivity %m.intent", intent.getNameAsString());
                    }
                }
                default -> {
                }
            }
            return null;
        }

        Expression target = scope.get();
        // Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        if (name.equals("show") && args.isEmpty() && target instanceof MethodCallExpr make
                && make.getNameAsString().equals("makeText") && make.getScope().map(Object::toString).orElse("").equals("Toast")
                && make.getArguments().size() == 3 && make.getArgument(2).toString().equals("Toast.LENGTH_SHORT")) {
            BlockBean b = sink.add("doToast", " ", "", "Toast %s");
            b.parameters.add(string(make.getArgument(1)));
            return b;
        }
        if (!(target instanceof NameExpr targetName)) return null;
        String id = targetName.getNameAsString();

        if (ctx.views.containsKey(id)) {
            switch (name) {
                case "setText" -> {
                    if (args.size() == 1) {
                        BlockBean b = sink.add("setText", " ", "", "%m.textview setText %s", id);
                        b.parameters.add(string(args.get(0)));
                        return b;
                    }
                }
                case "setVisibility" -> {
                    if (args.size() == 1) {
                        String v = args.get(0).toString();
                        String constant = switch (v) {
                            case "View.VISIBLE" -> "VISIBLE";
                            case "View.INVISIBLE" -> "INVISIBLE";
                            case "View.GONE" -> "GONE";
                            default -> null;
                        };
                        if (constant != null) {
                            return sink.add("setVisible", " ", "", "%m.view setVisible %m.visible", id, constant);
                        }
                    }
                }
                case "setEnabled" -> {
                    if (args.size() == 1) {
                        BlockBean b = sink.add("setEnable", " ", "", "%m.view setEnable %b", id);
                        b.parameters.add(bool(args.get(0)));
                        return b;
                    }
                }
                case "setChecked" -> {
                    if (args.size() == 1 && CHECKABLE_VIEW_TYPES.contains(ctx.views.get(id))) {
                        BlockBean b = sink.add("setChecked", " ", "", "%m.checkbox setChecked %b", id);
                        b.parameters.add(bool(args.get(0)));
                        return b;
                    }
                }
                case "requestFocus" -> {
                    if (args.isEmpty()) return sink.add("requestFocus", " ", "", "%m.view request focus", id);
                }
                case "setHint" -> {
                    if (args.size() == 1 && TEXT_INPUT_VIEW_TYPES.contains(ctx.views.get(id))) {
                        BlockBean b = sink.add("setHint", " ", "", "%m.edittext set hint text to %s", id);
                        b.parameters.add(string(args.get(0)));
                        return b;
                    }
                }
                default -> {
                }
            }
            return null;
        }

        Integer componentType = componentTypes.get(id);
        if (componentType != null && componentType == COMPONENT_INTENT) {
            if (name.equals("setClass") && args.size() == 2 && args.get(1) instanceof ClassExpr cls
                    && ctx.screenNames.contains(cls.getType().asString())) {
                return sink.add("intentSetScreen", " ", "", "%m.intent setScreen %m.activity", id, cls.getType().asString());
            }
            if (name.equals("putExtra") && args.size() == 2) {
                BlockBean b = sink.add("intentPutExtra", " ", "", "%m.intent putExtra key %s value %s", id);
                b.parameters.add(string(args.get(0)));
                b.parameters.add(string(args.get(1)));
                return b;
            }
            return null;
        }

        Character varType = varTypes.get(id);
        if (varType != null && varType == 'a' && name.equals("put") && args.size() == 2) {
            BlockBean b = sink.add("mapPut", " ", "", "%m.varMap put key %s value %s", id);
            b.parameters.add(string(args.get(0)));
            b.parameters.add(string(args.get(1)));
            return b;
        }
        return null;
    }

    private void addMoreBlockArgs(BlockBean b, MoreBlockSig sig, NodeList<Expression> args) {
        for (int i = 0; i < args.size(); i++) {
            Expression arg = args.get(i);
            switch (sig.paramKinds.get(i)) {
                case 's' -> b.parameters.add(string(arg));
                case 'd' -> b.parameters.add(number(arg));
                case 'b' -> b.parameters.add(bool(arg));
                default -> b.parameters.add(rawParam(wrap(arg)));
            }
        }
    }

    // ---------------------------------------------------------------- expressions

    /** Source code of an expression, parenthesized unless it's a primary expression. */
    private static String wrap(Expression e) {
        if (e instanceof NameExpr || e instanceof MethodCallExpr || e instanceof FieldAccessExpr
                || e instanceof ArrayAccessExpr || e instanceof ObjectCreationExpr || e instanceof ThisExpr
                || e instanceof ClassExpr || e instanceof EnclosedExpr || e instanceof StringLiteralExpr
                || e instanceof IntegerLiteralExpr || e instanceof LongLiteralExpr || e instanceof DoubleLiteralExpr
                || e instanceof BooleanLiteralExpr || e instanceof CharLiteralExpr || e instanceof NullLiteralExpr
                || e instanceof ArrayCreationExpr || e instanceof TextBlockLiteralExpr) {
            return e.toString();
        }
        return "(" + e + ")";
    }

    private char typeOf(Expression e) {
        if (e instanceof EnclosedExpr enc) return typeOf(enc.getInner());
        if (e instanceof StringLiteralExpr || e instanceof TextBlockLiteralExpr) return 's';
        if (e instanceof IntegerLiteralExpr || e instanceof DoubleLiteralExpr || e instanceof LongLiteralExpr) return 'd';
        if (e instanceof BooleanLiteralExpr) return 'b';
        if (e instanceof NameExpr n) {
            Character t = varTypes.get(n.getNameAsString());
            if (t == null) t = currentArgs.get(n.getNameAsString());
            return t == null ? '?' : t;
        }
        if (e instanceof CastExpr cast) {
            String t = cast.getType().asString();
            if (t.equals("String")) return 's';
            if (t.equals("double") || t.equals("int") || t.equals("long") || t.equals("float")) return 'd';
            return '?';
        }
        if (e instanceof UnaryExpr u) {
            if (u.getOperator() == UnaryExpr.Operator.LOGICAL_COMPLEMENT) return 'b';
            if (u.getOperator() == UnaryExpr.Operator.MINUS || u.getOperator() == UnaryExpr.Operator.PLUS) {
                return typeOf(u.getExpression()) == 'd' ? 'd' : '?';
            }
            return '?';
        }
        if (e instanceof BinaryExpr b) {
            switch (b.getOperator()) {
                case AND, OR, LESS, GREATER, LESS_EQUALS, GREATER_EQUALS, EQUALS, NOT_EQUALS -> {
                    return 'b';
                }
                case PLUS -> {
                    char l = typeOf(b.getLeft()), r = typeOf(b.getRight());
                    if (l == 's' || r == 's') return 's';
                    if (l == 'd' && r == 'd') return 'd';
                    return '?';
                }
                case MINUS, MULTIPLY, DIVIDE, REMAINDER -> {
                    return typeOf(b.getLeft()) == 'd' && typeOf(b.getRight()) == 'd' ? 'd' : '?';
                }
                default -> {
                    return '?';
                }
            }
        }
        if (e instanceof MethodCallExpr call) {
            String name = call.getNameAsString();
            MoreBlockSig sig = moreBlockSigs.get(name);
            if (sig != null && call.getScope().isEmpty() && sig.returnType.length() == 1 && !sig.returnType.equals(" ")) {
                return sig.returnType.charAt(0);
            }
            return switch (name) {
                case "equals", "equalsIgnoreCase", "contains", "isEmpty", "startsWith", "endsWith", "isChecked" -> 'b';
                case "toString", "trim", "toUpperCase", "toLowerCase", "substring", "getStringExtra", "concat",
                     "getString" -> 's';
                case "length", "size", "parseDouble", "parseInt", "indexOf", "lastIndexOf" -> 'd';
                default -> '?';
            };
        }
        return '?';
    }

    private String getVarOrArg(String name, char type) {
        if (Character.valueOf(type).equals(varTypes.get(name))) {
            return ref(sink.add("getVar", String.valueOf(type), "", name));
        }
        if (Character.valueOf(type).equals(currentArgs.get(name))) {
            return ref(sink.add("getArg", String.valueOf(type), "", name.substring(1)));
        }
        return null;
    }

    private String moreBlockReporter(Expression e, char type) {
        if (e instanceof MethodCallExpr call && call.getScope().isEmpty()) {
            MoreBlockSig sig = moreBlockSigs.get(call.getNameAsString());
            if (sig != null && sig.returnType.equals(String.valueOf(type)) && sig.paramKinds.size() == call.getArguments().size()) {
                BlockBean b = sink.add("definedFunc", String.valueOf(type), "", sig.callSpec(call.getNameAsString().substring(1)));
                addMoreBlockArgs(b, sig, call.getArguments());
                return ref(b);
            }
        }
        return null;
    }

    /** Param for a %s slot. */
    private String string(Expression e) {
        if (e instanceof StringLiteralExpr lit) {
            String value = lit.asString();
            if (isSafeStringLiteral(value)) return value;
        }
        if (e instanceof NameExpr n) {
            String v = getVarOrArg(n.getNameAsString(), 's');
            if (v != null) return v;
        }
        String mb = moreBlockReporter(e, 's');
        if (mb != null) return mb;
        if (e instanceof MethodCallExpr call) {
            String name = call.getNameAsString();
            Optional<Expression> scope = call.getScope();
            // view.getText().toString()
            if (name.equals("toString") && call.getArguments().isEmpty() && scope.isPresent()
                    && scope.get() instanceof MethodCallExpr inner && inner.getNameAsString().equals("getText")
                    && inner.getArguments().isEmpty() && inner.getScope().isPresent()
                    && inner.getScope().get() instanceof NameExpr view && ctx.views.containsKey(view.getNameAsString())) {
                return ref(sink.add("getText", "s", "", "%m.textview getText", view.getNameAsString()));
            }
            if (name.equals("getStringExtra") && call.getArguments().size() == 1 && scope.isPresent()
                    && scope.get() instanceof MethodCallExpr gi && gi.getNameAsString().equals("getIntent")
                    && gi.getArguments().isEmpty() && gi.getScope().isEmpty()) {
                BlockBean b = sink.add("intentGetString", "s", "", "Activity getExtra key %s");
                b.parameters.add(string(call.getArgument(0)));
                return ref(b);
            }
            if (scope.isPresent() && call.getArguments().isEmpty() && typeOf(scope.get()) == 's') {
                String op = switch (name) {
                    case "trim" -> "trim";
                    case "toUpperCase" -> "toUpperCase";
                    case "toLowerCase" -> "toLowerCase";
                    default -> null;
                };
                if (op != null) {
                    BlockBean b = sink.add(op, "s", "", op + " %s");
                    b.parameters.add(string(scope.get()));
                    return ref(b);
                }
            }
        }
        return ref(sink.add("asdString", "s", "", "string %s.inputOnly", rawParam(wrap(e))));
    }

    private static boolean isSafeStringLiteral(String value) {
        if (value.startsWith("@") || value.contains("\\")) return false;
        for (char c : value.toCharArray()) {
            if (c < 0x20 && c != '\n') return false;
        }
        return true;
    }

    /** Param for a %d slot. */
    private String number(Expression e) {
        if (e instanceof IntegerLiteralExpr || e instanceof DoubleLiteralExpr) {
            String text = e.toString();
            if (text.matches("\\d+(\\.\\d+)?")) return text;
        }
        if (e instanceof UnaryExpr u && u.getOperator() == UnaryExpr.Operator.MINUS
                && (u.getExpression() instanceof IntegerLiteralExpr || u.getExpression() instanceof DoubleLiteralExpr)
                && u.getExpression().toString().matches("\\d+(\\.\\d+)?")) {
            return "-" + u.getExpression();
        }
        if (e instanceof NameExpr n) {
            String v = getVarOrArg(n.getNameAsString(), 'd');
            if (v != null) return v;
        }
        String mb = moreBlockReporter(e, 'd');
        if (mb != null) return mb;
        if (e instanceof BinaryExpr b && typeOf(b.getLeft()) == 'd' && typeOf(b.getRight()) == 'd') {
            String op = switch (b.getOperator()) {
                case PLUS -> "+";
                case MINUS -> "-";
                case MULTIPLY -> "*";
                case DIVIDE -> "/";
                case REMAINDER -> "%";
                default -> null;
            };
            if (op != null) {
                BlockBean block = sink.add(op, "d", "", "%d " + op + " %d");
                block.parameters.add(number(b.getLeft()));
                block.parameters.add(number(b.getRight()));
                return ref(block);
            }
        }
        if (e instanceof MethodCallExpr call) {
            if (call.getNameAsString().equals("length") && call.getArguments().isEmpty() && call.getScope().isPresent()
                    && typeOf(call.getScope().get()) == 's') {
                BlockBean b = sink.add("stringLength", "d", "", "length of %s");
                b.parameters.add(string(call.getScope().get()));
                return ref(b);
            }
            if (call.getNameAsString().equals("parseDouble") && call.getArguments().size() == 1
                    && call.getScope().map(Object::toString).orElse("").equals("Double")) {
                BlockBean b = sink.add("toNumber", "d", "", "toNumber %s");
                b.parameters.add(string(call.getArgument(0)));
                return ref(b);
            }
        }
        return ref(sink.add("asdNumber", "d", "", "number %s.inputOnly", rawParam(wrap(e))));
    }

    /** Param for a %b slot. */
    private String bool(Expression e) {
        if (e instanceof BooleanLiteralExpr lit) {
            return ref(sink.add(lit.getValue() ? "true" : "false", "b", "", lit.getValue() ? "true" : "false"));
        }
        if (e instanceof NameExpr n) {
            String v = getVarOrArg(n.getNameAsString(), 'b');
            if (v != null) return v;
        }
        String mb = moreBlockReporter(e, 'b');
        if (mb != null) return mb;
        if (e instanceof UnaryExpr u && u.getOperator() == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            BlockBean b = sink.add("not", "b", "", "not %b");
            b.parameters.add(bool(u.getExpression()));
            return ref(b);
        }
        if (e instanceof BinaryExpr b) {
            switch (b.getOperator()) {
                case AND, OR -> {
                    String op = b.getOperator() == BinaryExpr.Operator.AND ? "&&" : "||";
                    BlockBean block = sink.add(op, "b", "", "%b " + (op.equals("&&") ? "and" : "or") + " %b");
                    block.parameters.add(bool(b.getLeft()));
                    block.parameters.add(bool(b.getRight()));
                    return ref(block);
                }
                case LESS, GREATER, EQUALS -> {
                    if (typeOf(b.getLeft()) == 'd' && typeOf(b.getRight()) == 'd') {
                        String op = b.getOperator() == BinaryExpr.Operator.LESS ? "<"
                                : b.getOperator() == BinaryExpr.Operator.GREATER ? ">" : "=";
                        BlockBean block = sink.add(op, "b", "", "%d " + op + " %d");
                        block.parameters.add(number(b.getLeft()));
                        block.parameters.add(number(b.getRight()));
                        return ref(block);
                    }
                }
                case NOT_EQUALS -> {
                    if (typeOf(b.getLeft()) == 'd' && typeOf(b.getRight()) == 'd') {
                        BlockBean not = sink.add("not", "b", "", "not %b");
                        BlockBean eq = sink.add("=", "b", "", "%d = %d");
                        eq.parameters.add(number(b.getLeft()));
                        eq.parameters.add(number(b.getRight()));
                        not.parameters.add(ref(eq));
                        return ref(not);
                    }
                }
                default -> {
                }
            }
        }
        if (e instanceof MethodCallExpr call && call.getScope().isPresent()) {
            String name = call.getNameAsString();
            Expression scope = call.getScope().get();
            if ((name.equals("equals") || name.equals("contains")) && call.getArguments().size() == 1
                    && !(scope instanceof ThisExpr) && !(scope instanceof SuperExpr)) {
                boolean equals = name.equals("equals");
                BlockBean block = sink.add(equals ? "stringEquals" : "stringContains", "b", "",
                        equals ? "%s equals %s" : "%s contains %s");
                block.parameters.add(string(scope));
                block.parameters.add(string(call.getArgument(0)));
                return ref(block);
            }
            if (name.equals("isChecked") && call.getArguments().isEmpty() && scope instanceof NameExpr view
                    && CHECKABLE_VIEW_TYPES.contains(ctx.views.getOrDefault(view.getNameAsString(), -1))) {
                return ref(sink.add("getChecked", "b", "", "%m.checkbox getChecked", view.getNameAsString()));
            }
        }
        return ref(sink.add("asdBoolean", "b", "", "boolean %s.inputOnly", rawParam(wrap(e))));
    }

    private static String firstLine(Node node) {
        String s = node.toString().trim();
        int nl = s.indexOf('\n');
        return nl > 0 ? s.substring(0, nl) + " ..." : s;
    }

    public static class ConversionException extends Exception {
        public ConversionException(String message) {
            super(message);
        }
    }

    // ---------------------------------------------------------------- helpers for other classes

    /**
     * Rewrites references to renamed activities in a source file that is copied as-is
     * (adapters, models, fragments, ...).
     */
    public static String rewriteReferences(String source, Map<String, String> fqcnRenames, Map<String, String> simpleRenames) {
        String out = source;
        for (Map.Entry<String, String> e : fqcnRenames.entrySet()) {
            out = out.replaceAll("\\b" + java.util.regex.Pattern.quote(e.getKey()) + "\\b",
                    java.util.regex.Matcher.quoteReplacement(e.getValue()));
        }
        for (Map.Entry<String, String> e : simpleRenames.entrySet()) {
            if (e.getKey().equals(e.getValue())) continue;
            out = out.replaceAll("(?<![\\w.])" + java.util.regex.Pattern.quote(e.getKey()) + "\\b",
                    java.util.regex.Matcher.quoteReplacement(e.getValue()));
        }
        return out;
    }

    static Map<String, String> orderedMap() {
        return new LinkedHashMap<>();
    }

}
