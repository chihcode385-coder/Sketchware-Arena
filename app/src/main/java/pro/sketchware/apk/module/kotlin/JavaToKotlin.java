package pro.sketchware.apk.module.kotlin;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.comments.BlockComment;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.comments.JavadocComment;
import com.github.javaparser.ast.comments.LineComment;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.CharLiteralExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.DoubleLiteralExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.InstanceOfExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.MarkerAnnotationExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.AssertStmt;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.BreakStmt;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.ContinueStmt;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.EmptyStmt;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.LabeledStmt;
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.SwitchStmt;
import com.github.javaparser.ast.stmt.SynchronizedStmt;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import com.github.javaparser.ast.stmt.YieldStmt;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.PrimitiveType;
import com.github.javaparser.ast.type.ReferenceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import com.github.javaparser.ast.type.UnionType;
import com.github.javaparser.ast.type.UnknownType;
import com.github.javaparser.ast.type.VarType;
import com.github.javaparser.ast.type.VoidType;
import com.github.javaparser.ast.type.WildcardType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline Java → Kotlin converter for decompiled code (rules, no IDE): one Java file in, one Kotlin file out.
 * <p>
 * It covers the Java that jadx writes: classes / interfaces / enums / annotations, nested and inner classes, statics
 * (→ companion object, {@code @JvmField} / {@code @JvmStatic} / {@code const val}), constructors (→ secondary
 * constructors with {@code : super(…)} / {@code : this(…)}), fields (val / var, nullable when they can be null),
 * generics and wildcards (out / in / *), arrays (IntArray, Array&lt;T&gt;, arrayOf…), all operators (and / or / shl…),
 * string concatenation (→ templates), casts (as / toInt()…), instanceof (is), ternaries (if-else), switch (when, with
 * fall-through), for loops (ranges / until / downTo / step, or while), try-with-resources (use), synchronized,
 * labels, lambdas, method references, anonymous classes (object :), Java-only String methods and Kotlin's
 * {@code Intrinsics} null checks (dropped). The result reads like Kotlin; code that relies on Java-only typing may
 * still need a manual touch, as with any converter.
 * <p>
 * {@link #convert} throws when a file can't be parsed: the caller keeps that file as Java (Gradle builds mixed
 * Java / Kotlin source sets).
 */
public final class JavaToKotlin {

    /** What is known about the whole project (from a quick scan of every file): makes the output more exact. */
    public static final class Project {
        /** simple names of the interfaces declared in the project */
        final Set<String> interfaces = Collections.synchronizedSet(new HashSet<>());
        /** simple names of the classes something extends (→ open) */
        final Set<String> extended = Collections.synchronizedSet(new HashSet<>());
        /** simple names of the enums declared in the project */
        final Set<String> enums = Collections.synchronizedSet(new HashSet<>());
        /** "Class.field" → its type, and "Class.method/arity" → the return type, as source text (a cloned node would keep
         * its whole file alive through the token list) */
        final Map<String, String> memberTypes = new java.util.concurrent.ConcurrentHashMap<>();
        private final Map<String, Type> parsedTypes = new java.util.concurrent.ConcurrentHashMap<>();

        private Type parsedType(String text) {
            Type t = parsedTypes.get(text);
            if (t == null) {
                try {
                    t = PARSER.get().parseType(text).getResult().orElse(null);
                } catch (RuntimeException e) {
                    t = null;
                }
                if (t == null) t = new UnknownType();
                if (parsedTypes.size() < 20000) parsedTypes.put(text, t);
            }
            return t instanceof UnknownType ? null : t;
        }
        /** "Class.field" of fields that can be null (set to / compared with null in their class) */
        final Set<String> nullableFields = Collections.synchronizedSet(new HashSet<>());
        /** "Class" → its superclass (simple names) */
        final Map<String, String> superclasses = new java.util.concurrent.ConcurrentHashMap<>();

        Type memberType(String owner, String member) {
            for (int depth = 0; owner != null && depth < 12; depth++) {
                String t = memberTypes.get(owner + "." + member);
                if (t != null) return parsedType(t);
                owner = superclasses.get(owner);
            }
            return null;
        }

        boolean isNullableField(String owner, String field) {
            for (int depth = 0; owner != null && depth < 12; depth++) {
                if (memberTypes.containsKey(owner + "." + field)) return nullableFields.contains(owner + "." + field);
                owner = superclasses.get(owner);
            }
            return false;
        }

        /** simple names of all the classes declared in the project */
        final Set<String> classes = Collections.synchronizedSet(new HashSet<>());
        /** "name/arity/index" of method (or "&lt;init&gt;:Class/arity/index" of constructor) arguments null is passed to */
        final Set<String> nullArgs = Collections.synchronizedSet(new HashSet<>());
        /** "name/arity" of methods that return null somewhere */
        final Set<String> nullReturns = Collections.synchronizedSet(new HashSet<>());
        /** "name/arity" of the methods the project declares (not overrides) → "I" (interface / abstract) or the class name */
        final Map<String, Set<String>> declared = new java.util.concurrent.ConcurrentHashMap<>();

        /** A method the project declares, with T? parameters (it can be overridden: interface / abstract / open class). */
        boolean hasNullableParams(String key) {
            Set<String> owners = declared.get(key);
            if (owners == null) return false;
            synchronized (owners) {
                for (String o : owners) if (o.equals("I") || extended.contains(o)) return true;
            }
            return false;
        }

        private static final Pattern INTERFACE = Pattern.compile("\\binterface\\s+([A-Za-z_$][\\w$]*)");
        private static final Pattern EXTENDS = Pattern.compile("\\b(?:class|object)\\s+[\\w$]+(?:<[^{]*?>)?\\s+extends\\s+([\\w$.]+)");
        private static final Pattern ANON = Pattern.compile("\\bnew\\s+([\\w$.]+)(?:<[^>(]*>)?\\s*\\([^;{]*\\)\\s*\\{");

        /** Adds one Java file to what is known (thread-safe). */
        public void scan(String source) {
            if (source.length() > maxSourceChars()) return;
            Matcher m = INTERFACE.matcher(source);
            while (m.find()) interfaces.add(m.group(1));
            m = EXTENDS.matcher(source);
            while (m.find()) extended.add(simple(m.group(1)));
            m = ANON.matcher(source);
            while (m.find()) extended.add(simple(m.group(1)));
            ParseResult<CompilationUnit> parsed;
            try {
                parsed = PARSER.get().parse(source);
            } catch (RuntimeException | StackOverflowError e) {
                return;
            }
            if (!parsed.getResult().isPresent()) return;
            try {
                parsed.getResult().get().walk(n -> {
                    if (n instanceof TypeDeclaration<?> td) {
                        classes.add(td.getNameAsString());
                        members(td);
                    }
                    if (n instanceof EnumDeclaration e) {
                        enums.add(e.getNameAsString());
                    } else if (n instanceof MethodCallExpr c) {
                        nulls(c.getNameAsString(), c.getArguments());
                    } else if (n instanceof ObjectCreationExpr o) {
                        nulls("<init>:" + o.getType().getNameAsString(), o.getArguments());
                    } else if (n instanceof ExplicitConstructorInvocationStmt e) {
                        Optional<ClassOrInterfaceDeclaration> cls = e.findAncestor(ClassOrInterfaceDeclaration.class);
                        if (cls.isPresent()) {
                            String target = e.isThis() ? cls.get().getNameAsString()
                                    : cls.get().getExtendedTypes().isEmpty() ? "Object" : cls.get().getExtendedTypes().get(0).getNameAsString();
                            nulls("<init>:" + target, e.getArguments());
                        }
                    } else if (n instanceof MethodDeclaration md) {
                        String key = md.getNameAsString() + "/" + md.getParameters().size();
                        if (md.getBody().isPresent() && returnsNull(md.getBody().get())) nullReturns.add(key);
                        Optional<Node> parent = md.getParentNode();
                        if (!hasAnnotation(md.getAnnotations(), "Override") && parent.isPresent() && parent.get() instanceof TypeDeclaration<?> td) {
                            String owner;
                            if (td instanceof ClassOrInterfaceDeclaration cd && (cd.isInterface() || md.isAbstract())) owner = "I";
                            else if (md.isAbstract()) owner = "I";
                            else if (md.isPrivate() || md.isStatic() || md.isFinal() || td instanceof EnumDeclaration) owner = "-";
                            else owner = td.getNameAsString();
                            declared.computeIfAbsent(key, k -> Collections.synchronizedSet(new HashSet<>())).add(owner);
                            declared.computeIfAbsent(td.getNameAsString() + "." + key, k -> Collections.synchronizedSet(new HashSet<>())).add(owner);
                        }
                    }
                });
            } catch (RuntimeException ignored) {
                /* what was collected so far is still right */
            }
        }

        private void members(TypeDeclaration<?> td) {
            String owner = td.getNameAsString();
            if (td instanceof ClassOrInterfaceDeclaration cd && !cd.getExtendedTypes().isEmpty() && !cd.isInterface()) {
                superclasses.put(owner, cd.getExtendedTypes().get(0).getNameAsString());
            }
            Set<String> nullNames = null;
            if (td instanceof EnumDeclaration ed) {
                for (EnumConstantDeclaration c : ed.getEntries()) memberTypes.put(owner + "." + c.getNameAsString(), owner);
            }
            for (BodyDeclaration<?> m : td.getMembers()) {
                if (m instanceof FieldDeclaration f) {
                    for (VariableDeclarator v : f.getVariables()) {
                        memberTypes.put(owner + "." + v.getNameAsString(), v.getType().asString());
                        if (isPrimitive(v.getType())) continue;
                        Optional<Expression> init = v.getInitializer();
                        boolean nullable = isObject(v.getType()) || (v.getType() instanceof ClassOrInterfaceType c && boxed(c))
                                || (init.isPresent() && init.get() instanceof NullLiteralExpr)
                                || hasAnnotation(f.getAnnotations(), "Nullable", "RecentlyNullable", "CheckForNull");
                        if (!nullable) {
                            if (nullNames == null) {
                                nullNames = new HashSet<>();
                                for (BodyDeclaration<?> b : td.getMembers()) if (!(b instanceof TypeDeclaration)) collectNullNames(b, nullNames, true);
                            }
                            nullable = nullNames.contains(v.getNameAsString());
                        }
                        if (nullable) nullableFields.add(owner + "." + v.getNameAsString());
                    }
                } else if (m instanceof MethodDeclaration md) {
                    memberTypes.put(owner + "." + md.getNameAsString() + "/" + md.getParameters().size(), md.getType().asString());
                }
            }
        }

        private void nulls(String name, NodeList<Expression> args) {
            for (int i = 0; i < args.size(); i++) {
                Expression a = args.get(i);
                while (a instanceof CastExpr c) a = c.getExpression();
                if (a instanceof NullLiteralExpr) nullArgs.add(name + "/" + args.size() + "/" + i);
            }
        }

        private static String simple(String name) {
            return name.substring(name.lastIndexOf('.') + 1);
        }
    }

    /** Thrown for Java the converter can't turn into Kotlin (the file stays Java). */
    public static final class ConversionException extends Exception {
        public ConversionException(String message) {
            super(message);
        }
    }

    private static final Set<String> KOTLIN_KEYWORDS = new HashSet<>(Arrays.asList(
            "as", "fun", "in", "is", "object", "typealias", "typeof", "val", "var", "when", "interface"));

    /** Interfaces everybody uses (anonymous classes of these get no constructor call). */
    private static final Set<String> KNOWN_INTERFACES = new HashSet<>(Arrays.asList(
            "Runnable", "Callable", "Comparator", "Comparable", "Iterable", "Iterator", "Closeable", "AutoCloseable",
            "Cloneable", "Serializable", "Parcelable", "CharSequence", "Executor", "ThreadFactory", "Handler.Callback",
            "Callback", "ServiceConnection", "TextWatcher", "Spannable", "Animatable", "Animator.AnimatorListener",
            "AnimatorListener", "ValueAnimator.AnimatorUpdateListener", "AnimatorUpdateListener", "Interpolator",
            "TimeInterpolator", "Function", "Supplier", "Consumer", "BiFunction", "BiConsumer", "Predicate",
            "UncaughtExceptionHandler", "Thread.UncaughtExceptionHandler", "InvocationHandler", "FilenameFilter",
            "FileFilter", "Observer", "LifecycleObserver", "DefaultLifecycleObserver", "LifecycleOwner",
            "ViewModelProvider.Factory", "Factory", "Continuation", "Function0", "Function1", "Function2",
            "Function3", "Map.Entry", "Entry", "Collection", "List", "Set", "Map", "Queue", "Deque",
            "SharedPreferences.OnSharedPreferenceChangeListener", "DialogInterface.OnClickListener",
            "DialogInterface.OnDismissListener", "DialogInterface.OnCancelListener", "OnApplyWindowInsetsListener",
            "MenuItem.OnMenuItemClickListener", "Toolbar.OnMenuItemClickListener", "SensorEventListener",
            "LocationListener", "SurfaceHolder.Callback", "TextureView.SurfaceTextureListener", "ActionMode.Callback",
            "Window.Callback", "KeyEvent.Callback", "Choreographer.FrameCallback", "MessageQueue.IdleHandler"));

    private static final Map<String, String> PRIMITIVE_ARRAYS = new HashMap<>();
    /** "name/arity" of Android SDK callbacks → the parameters the SDK marks @Nullable (the rest are T in overrides) */
    private static final Map<String, int[]> SDK_NULLABLE = new HashMap<>();
    private static final Map<String, String> MAPPED_TYPES = new HashMap<>();
    private static final Map<String, String> RAW_ARGS = new HashMap<>();
    private static final Set<String> DROPPED_IMPORTS = new HashSet<>(Arrays.asList(
            "java.util.List", "java.util.Map", "java.util.Set", "java.util.Collection", "java.util.Iterator",
            "java.util.ListIterator", "java.util.Map.Entry", "java.lang.Iterable", "java.lang.Override",
            "java.lang.Deprecated", "java.lang.String", "java.lang.Object", "java.lang.Integer", "java.lang.Long",
            "java.lang.Boolean", "java.lang.Character", "java.lang.Byte", "java.lang.Short", "java.lang.Float",
            "java.lang.Double", "java.lang.Comparable", "java.lang.CharSequence", "java.lang.Number",
            "java.lang.Throwable", "java.lang.Annotation", "java.lang.annotation.Annotation",
            "kotlin.jvm.internal.Intrinsics", "androidx.annotation.NonNull", "androidx.annotation.Nullable",
            "android.support.annotation.NonNull", "android.support.annotation.Nullable",
            "org.jetbrains.annotations.NotNull", "org.jetbrains.annotations.Nullable", "kotlin.Metadata"));
    private static final Set<String> STRING_TYPES = new HashSet<>(Arrays.asList("String", "java.lang.String"));
    private static final Set<String> CHAR_SEQUENCES = new HashSet<>(Arrays.asList("String", "CharSequence",
            "StringBuilder", "StringBuffer", "java.lang.String", "Editable", "Spannable", "SpannableString",
            "SpannableStringBuilder"));
    private static final Set<String> COLLECTIONS = new HashSet<>(Arrays.asList("List", "ArrayList", "LinkedList",
            "Set", "HashSet", "LinkedHashSet", "TreeSet", "Map", "HashMap", "LinkedHashMap", "TreeMap", "Collection",
            "Vector", "Stack", "Queue", "Deque", "ArrayDeque", "SparseArray", "ConcurrentHashMap",
            "CopyOnWriteArrayList", "MutableList", "MutableMap", "MutableSet", "MutableCollection", "ArrayMap",
            "ArraySet", "SortedMap", "SortedSet", "NavigableMap", "AbstractList", "AbstractMap", "WeakHashMap",
            "IdentityHashMap", "EnumMap", "EnumSet", "PriorityQueue", "LinkedBlockingQueue", "BlockingQueue"));
    private static final Set<String> NULLABILITY_ANNOTATIONS = new HashSet<>(Arrays.asList("Nullable",
            "NonNull", "NotNull", "RecentlyNullable", "RecentlyNonNull", "CheckForNull", "Nonnull"));

    static {
        SDK_NULLABLE.put("onCreate/1", new int[]{0});
        SDK_NULLABLE.put("onCreate/2", new int[]{0, 1});
        SDK_NULLABLE.put("onPostCreate/1", new int[]{0});
        SDK_NULLABLE.put("onPostCreate/2", new int[]{0, 1});
        SDK_NULLABLE.put("onActivityResult/3", new int[]{2});
        SDK_NULLABLE.put("onCreateView/3", new int[]{1, 2});
        SDK_NULLABLE.put("onViewCreated/2", new int[]{1});
        SDK_NULLABLE.put("onActivityCreated/1", new int[]{0});
        SDK_NULLABLE.put("onViewStateRestored/1", new int[]{0});
        SDK_NULLABLE.put("onCreateDialog/1", new int[]{0});
        SDK_NULLABLE.put("onStartCommand/3", new int[]{0});
        SDK_NULLABLE.put("getView/3", new int[]{1});
        SDK_NULLABLE.put("getDropDownView/3", new int[]{1});
        SDK_NULLABLE.put("onFling/4", new int[]{0});
        SDK_NULLABLE.put("onScroll/4", new int[]{0});
        PRIMITIVE_ARRAYS.put("int", "IntArray");
        PRIMITIVE_ARRAYS.put("long", "LongArray");
        PRIMITIVE_ARRAYS.put("short", "ShortArray");
        PRIMITIVE_ARRAYS.put("byte", "ByteArray");
        PRIMITIVE_ARRAYS.put("char", "CharArray");
        PRIMITIVE_ARRAYS.put("boolean", "BooleanArray");
        PRIMITIVE_ARRAYS.put("float", "FloatArray");
        PRIMITIVE_ARRAYS.put("double", "DoubleArray");

        MAPPED_TYPES.put("Object", "Any");
        MAPPED_TYPES.put("java.lang.Object", "Any");
        MAPPED_TYPES.put("java.lang.String", "String");
        MAPPED_TYPES.put("Integer", "Int");
        MAPPED_TYPES.put("java.lang.Integer", "Int");
        MAPPED_TYPES.put("java.lang.Long", "Long");
        MAPPED_TYPES.put("java.lang.Boolean", "Boolean");
        MAPPED_TYPES.put("Character", "Char");
        MAPPED_TYPES.put("java.lang.Character", "Char");
        MAPPED_TYPES.put("java.lang.Byte", "Byte");
        MAPPED_TYPES.put("java.lang.Short", "Short");
        MAPPED_TYPES.put("java.lang.Float", "Float");
        MAPPED_TYPES.put("java.lang.Double", "Double");
        MAPPED_TYPES.put("java.lang.CharSequence", "CharSequence");
        MAPPED_TYPES.put("java.lang.Number", "Number");
        MAPPED_TYPES.put("java.lang.Throwable", "Throwable");
        MAPPED_TYPES.put("java.lang.Comparable", "Comparable");
        MAPPED_TYPES.put("Void", "Unit");
        MAPPED_TYPES.put("java.lang.Void", "Unit");
        MAPPED_TYPES.put("List", "MutableList");
        MAPPED_TYPES.put("java.util.List", "MutableList");
        MAPPED_TYPES.put("Map", "MutableMap");
        MAPPED_TYPES.put("java.util.Map", "MutableMap");
        MAPPED_TYPES.put("Set", "MutableSet");
        MAPPED_TYPES.put("java.util.Set", "MutableSet");
        MAPPED_TYPES.put("Collection", "MutableCollection");
        MAPPED_TYPES.put("java.util.Collection", "MutableCollection");
        MAPPED_TYPES.put("Iterable", "MutableIterable");
        MAPPED_TYPES.put("java.lang.Iterable", "MutableIterable");
        MAPPED_TYPES.put("Iterator", "MutableIterator");
        MAPPED_TYPES.put("java.util.Iterator", "MutableIterator");
        MAPPED_TYPES.put("ListIterator", "MutableListIterator");
        MAPPED_TYPES.put("java.util.ListIterator", "MutableListIterator");
        MAPPED_TYPES.put("Map.Entry", "MutableMap.MutableEntry");
        MAPPED_TYPES.put("java.util.Map.Entry", "MutableMap.MutableEntry");
        MAPPED_TYPES.put("Entry", "MutableMap.MutableEntry");
        MAPPED_TYPES.put("java.lang.annotation.Annotation", "Annotation");

        RAW_ARGS.put("MutableList", "<Any?>");
        RAW_ARGS.put("MutableSet", "<Any?>");
        RAW_ARGS.put("MutableCollection", "<Any?>");
        RAW_ARGS.put("MutableIterable", "<Any?>");
        RAW_ARGS.put("MutableIterator", "<Any?>");
        RAW_ARGS.put("MutableListIterator", "<Any?>");
        RAW_ARGS.put("MutableMap", "<Any?, Any?>");
        RAW_ARGS.put("MutableMap.MutableEntry", "<Any?, Any?>");
        RAW_ARGS.put("ArrayList", "<Any?>");
        RAW_ARGS.put("LinkedList", "<Any?>");
        RAW_ARGS.put("HashSet", "<Any?>");
        RAW_ARGS.put("LinkedHashSet", "<Any?>");
        RAW_ARGS.put("HashMap", "<Any?, Any?>");
        RAW_ARGS.put("LinkedHashMap", "<Any?, Any?>");
        RAW_ARGS.put("TreeMap", "<Any?, Any?>");
        RAW_ARGS.put("Class", "<*>");
        RAW_ARGS.put("Comparable", "<Any?>");
        RAW_ARGS.put("Comparator", "<Any?>");
        RAW_ARGS.put("Enum", "<*>");
        RAW_ARGS.put("WeakReference", "<Any?>");
        RAW_ARGS.put("SoftReference", "<Any?>");
        RAW_ARGS.put("Constructor", "<*>");
        RAW_ARGS.put("SparseArray", "<Any?>");
        RAW_ARGS.put("ThreadLocal", "<Any?>");
        RAW_ARGS.put("AtomicReference", "<Any?>");
        RAW_ARGS.put("Future", "<*>");
        RAW_ARGS.put("Callable", "<Any?>");
        RAW_ARGS.put("Vector", "<Any?>");
        RAW_ARGS.put("Stack", "<Any?>");
        RAW_ARGS.put("ArrayDeque", "<Any?>");
        RAW_ARGS.put("AdapterView", "<*>");
        RAW_ARGS.put("ArrayAdapter", "<Any?>");
        RAW_ARGS.put("Pair", "<Any?, Any?>");
        RAW_ARGS.put("AsyncTask", "<Any?, Any?, Any?>");
        RAW_ARGS.put("LruCache", "<Any?, Any?>");
        RAW_ARGS.put("ArrayMap", "<Any?, Any?>");
        RAW_ARGS.put("ArraySet", "<Any?>");
        RAW_ARGS.put("Enumeration", "<*>");
        RAW_ARGS.put("ConcurrentHashMap", "<Any?, Any?>");
        RAW_ARGS.put("CopyOnWriteArrayList", "<Any?>");
        RAW_ARGS.put("TreeSet", "<Any?>");
        RAW_ARGS.put("PriorityQueue", "<Any?>");
        RAW_ARGS.put("Queue", "<Any?>");
        RAW_ARGS.put("Deque", "<Any?>");
        RAW_ARGS.put("WeakHashMap", "<Any?, Any?>");
        RAW_ARGS.put("Loader", "<Any?>");
        RAW_ARGS.put("TypeToken", "<Any?>");
        RAW_ARGS.put("Observer", "<Any?>");
        RAW_ARGS.put("LiveData", "<Any?>");
        RAW_ARGS.put("MutableLiveData", "<Any?>");
        RAW_ARGS.put("Continuation", "<Any?>");
        RAW_ARGS.put("Function0", "<Any?>");
        RAW_ARGS.put("Function1", "<Any?, Any?>");
        RAW_ARGS.put("Function2", "<Any?, Any?, Any?>");
    }

    private static final ThreadLocal<JavaParser> PARSER = ThreadLocal.withInitial(() -> new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)));

    private final Project project;
    private final StringBuilder out = new StringBuilder();
    private int indent;
    private int labelCounter;

    /* the type being written, and the variables in scope */
    private TypeCtx type;
    private Scope scope;
    private Deque<Frame> frames = new ArrayDeque<>();
    /** return type of the method being written (null in lambdas / constructors), and whether it is T? */
    private Type returnType;
    private boolean returnNullable;
    private boolean inAnnotation;
    /** label of the lambda being written whose returns become return@label */
    private String lambdaLabel;

    private JavaToKotlin(Project project) {
        this.project = project == null ? new Project() : project;
    }

    /** Biggest source converted: the syntax tree takes ~150 bytes of heap per character (multi-MB generated files stay Java). */
    public static int maxSourceChars() {
        return (int) Math.min(2_000_000L, Runtime.getRuntime().maxMemory() / 250);
    }

    /** jadx's generated R / BuildConfig, and sources too big for the heap, stay Java (Gradle builds mixed source sets). */
    public static boolean keepAsJava(String fileName, String javaSource) {
        if (javaSource.length() > maxSourceChars()) return true;
        String n = fileName.substring(Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\')) + 1);
        if (n.equals("R.java") || n.equals("BuildConfig.java") || n.equals("package-info.java") || n.equals("module-info.java")) return true;
        return javaSource.contains("This class is generated by JADX");
    }

    /** Converts one Java source file. */
    public static String convert(String javaSource, Project project) throws ConversionException {
        if (javaSource.length() > maxSourceChars()) throw new ConversionException("too big: " + javaSource.length() + " characters");
        ParseResult<CompilationUnit> parsed = PARSER.get().parse(javaSource);
        if (!parsed.isSuccessful() || !parsed.getResult().isPresent()) {
            String problem = parsed.getProblems().isEmpty() ? "parse error" : parsed.getProblems().get(0).getMessage();
            throw new ConversionException(problem);
        }
        JavaToKotlin c = new JavaToKotlin(project);
        try {
            c.compilationUnit(parsed.getResult().get());
        } catch (ConversionException e) {
            throw e;
        } catch (RuntimeException | StackOverflowError e) {
            throw new ConversionException(e.toString());
        }
        return c.out.toString();
    }

    // ================================================================== context

    private static final class TypeCtx {
        final String name;
        final TypeCtx outer;
        final boolean isInterface;
        final boolean isEnum;
        final boolean isStaticContext;
        final Map<String, Type> fields = new HashMap<>();
        final Set<String> nullableFields = new HashSet<>();
        final Set<String> staticFields = new HashSet<>();
        final Set<String> methodNames = new HashSet<>();
        final Set<String> typeParams = new HashSet<>();

        TypeCtx(String name, TypeCtx outer, boolean isInterface, boolean isEnum, boolean isStaticContext) {
            this.name = name;
            this.outer = outer;
            this.isInterface = isInterface;
            this.isEnum = isEnum;
            this.isStaticContext = isStaticContext;
        }
    }

    private static final class Scope {
        final Scope parent;
        final Map<String, Type> vars = new HashMap<>();
        final Set<String> nullable = new HashSet<>();

        Scope(Scope parent) {
            this.parent = parent;
        }
    }

    /** A loop / switch / labelled block: how break and continue inside it are written. */
    private static final class Frame {
        final boolean loop;
        final String javaLabel;
        String breakAs;
        String continueAs;
        boolean switchBreakUsed;

        Frame(boolean loop, String javaLabel, String breakAs, String continueAs) {
            this.loop = loop;
            this.javaLabel = javaLabel;
            this.breakAs = breakAs;
            this.continueAs = continueAs;
        }
    }

    private Type lookupType(String name) {
        for (Scope s = scope; s != null; s = s.parent) {
            if (s.vars.containsKey(name)) return s.vars.get(name);
        }
        for (TypeCtx t = type; t != null; t = t.outer) {
            if (t.fields.containsKey(name)) return t.fields.get(name);
        }
        return null;
    }

    private boolean isNullableName(String name) {
        for (Scope s = scope; s != null; s = s.parent) {
            if (s.vars.containsKey(name)) return s.nullable.contains(name);
        }
        for (TypeCtx t = type; t != null; t = t.outer) {
            if (t.fields.containsKey(name)) return t.nullableFields.contains(name);
        }
        return false;
    }

    private boolean isLocal(String name) {
        for (Scope s = scope; s != null; s = s.parent) if (s.vars.containsKey(name)) return true;
        return false;
    }

    private void declare(String name, Type t, boolean nullable) {
        if (scope == null) scope = new Scope(null);
        if (isObject(t) || (t instanceof ClassOrInterfaceType c && boxed(c))) nullable = true;
        scope.vars.put(name, t);
        if (nullable) scope.nullable.add(name);
        else scope.nullable.remove(name);
    }

    private void push() {
        scope = new Scope(scope);
    }

    private void pop() {
        scope = scope.parent;
    }

    // ================================================================== output

    private void line(String s) {
        for (int i = 0; i < indent; i++) out.append("    ");
        out.append(s).append('\n');
    }

    private void blank() {
        if (out.length() > 1 && !(out.charAt(out.length() - 1) == '\n' && out.charAt(out.length() - 2) == '\n')
                && !endsWithOpenBrace()) {
            out.append('\n');
        }
    }

    private boolean endsWithOpenBrace() {
        int i = out.length() - 1;
        while (i >= 0 && out.charAt(i) == '\n') i--;
        return i >= 0 && out.charAt(i) == '{';
    }

    private void comment(Node n) {
        Optional<Comment> c = n.getComment();
        c.ifPresent(this::writeComment);
    }

    private void writeComment(Comment c) {
        String content = c.getContent();
        if (c instanceof LineComment) {
            line("//" + content);
        } else {
            /* Kotlin block comments nest: an inner opener would swallow the rest of the file */
            String body = content.replace("/*", "/ *").replace("*/", "* /");
            String open = c instanceof JavadocComment ? "/**" : "/*";
            String[] lines = body.split("\n", -1);
            if (lines.length == 1) {
                line(open + body + "*/");
            } else {
                StringBuilder sb = new StringBuilder(open);
                for (int i = 0; i < lines.length; i++) {
                    if (i > 0) {
                        for (int k = 0; k < indent; k++) sb.append("    ");
                    }
                    sb.append(i == 0 ? lines[i] : lines[i].replaceFirst("^\\s*", " ").replaceFirst("^ $", ""));
                    if (i < lines.length - 1) sb.append('\n');
                }
                String text = sb.toString().replaceAll("\\s+$", "");
                line(text.endsWith("*") ? text + "/" : text + " */");
            }
        }
    }

    private void orphans(Node n) {
        for (Comment c : n.getOrphanComments()) writeComment(c);
    }

    // ================================================================== names and literals

    static String id(String name) {
        if (KOTLIN_KEYWORDS.contains(name) || name.indexOf('$') >= 0) return "`" + name + "`";
        return name;
    }

    private static String qualified(String dotted) {
        StringBuilder sb = new StringBuilder();
        for (String part : dotted.split("\\.")) {
            if (sb.length() > 0) sb.append('.');
            sb.append(part.equals("*") ? "*" : id(part));
        }
        return sb.toString();
    }

    /** Java string / char literal content → Kotlin (no octal or \f escapes there, and $ starts a template). */
    static String escape(String javaEscaped) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < javaEscaped.length(); i++) {
            char ch = javaEscaped.charAt(i);
            if (ch == '$') {
                sb.append("\\$");
            } else if (ch == '\\' && i + 1 < javaEscaped.length()) {
                char next = javaEscaped.charAt(i + 1);
                if (next >= '0' && next <= '7') {
                    int j = i + 1;
                    int value = 0;
                    int max = next <= '3' ? 3 : 2;
                    while (j < javaEscaped.length() && j - i - 1 < max && javaEscaped.charAt(j) >= '0' && javaEscaped.charAt(j) <= '7') {
                        value = value * 8 + (javaEscaped.charAt(j) - '0');
                        j++;
                    }
                    sb.append(String.format(Locale.US, "\\u%04x", value));
                    i = j - 1;
                } else if (next == 'f') {
                    sb.append("\\u000c");
                    i++;
                } else if (next == 's') {
                    sb.append(' ');
                    i++;
                } else if (next == 'u') {
                    /* \\uuuu0041 is legal Java */
                    int j = i + 1;
                    while (j < javaEscaped.length() && javaEscaped.charAt(j) == 'u') j++;
                    sb.append("\\u");
                    i = j - 1;
                } else {
                    sb.append(ch).append(next);
                    i++;
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String intLiteral(String value) {
        String v = value.replace("_", "");
        if (v.length() > 1 && v.startsWith("0") && !v.startsWith("0x") && !v.startsWith("0X") && !v.startsWith("0b")
                && !v.startsWith("0B")) {
            /* octal */
            try {
                return String.valueOf(Integer.parseUnsignedInt(v.substring(1), 8) | 0);
            } catch (NumberFormatException ignored) {
                return v;
            }
        }
        if (v.startsWith("0x") || v.startsWith("0X")) {
            long l = Long.parseLong(v.substring(2), 16);
            if (l > Integer.MAX_VALUE) return v + ".toInt()";
        }
        if (v.startsWith("0b") || v.startsWith("0B")) {
            long l = Long.parseLong(v.substring(2), 2);
            if (l > Integer.MAX_VALUE) return v + ".toInt()";
        }
        return v;
    }

    private static String longLiteral(String value) {
        String v = value.replace("_", "");
        if (v.endsWith("l")) v = v.substring(0, v.length() - 1) + "L";
        if (v.length() > 2 && v.startsWith("0") && Character.isDigit(v.charAt(1))) {
            try {
                return Long.parseUnsignedLong(v.substring(1, v.length() - 1), 8) + "L";
            } catch (NumberFormatException ignored) {
                return v;
            }
        }
        if ((v.startsWith("0x") || v.startsWith("0X")) && v.length() > 3) {
            String digits = v.substring(2, v.length() - 1);
            if (digits.length() == 16 && Character.digit(digits.charAt(0), 16) >= 8) {
                /* doesn't fit a signed Long literal in Kotlin */
                return Long.parseUnsignedLong(digits, 16) + "L";
            }
        }
        return v;
    }

    private static String doubleLiteral(String value) {
        String v = value.replace("_", "");
        boolean isFloat = v.endsWith("f") || v.endsWith("F");
        if (v.endsWith("d") || v.endsWith("D") || isFloat) v = v.substring(0, v.length() - 1);
        if (v.startsWith("0x") || v.startsWith("0X")) {
            /* hex float: no Kotlin syntax */
            double d = Double.parseDouble(v + (v.contains("p") || v.contains("P") ? "" : "p0"));
            v = Double.toString(d);
        }
        if (v.startsWith(".")) v = "0" + v;
        if (v.endsWith(".")) v = v + "0";
        if (!isFloat && !v.contains(".") && !v.contains("e") && !v.contains("E")) v = v + ".0";
        if (v.contains(".") && (v.indexOf('e') > 0 || v.indexOf('E') > 0)) {
            int e = Math.max(v.indexOf('e'), v.indexOf('E'));
            if (v.charAt(e - 1) == '.') v = v.substring(0, e) + "0" + v.substring(e);
        }
        if (isFloat) {
            if (v.equals("Infinity") || v.contains("NaN")) return "Float.NaN";
            return v + "f";
        }
        return v;
    }

    // ================================================================== types

    private static boolean isPrimitive(Type t) {
        return t instanceof PrimitiveType;
    }

    private static String primitive(PrimitiveType p) {
        switch (p.getType()) {
            case BOOLEAN:
                return "Boolean";
            case CHAR:
                return "Char";
            case BYTE:
                return "Byte";
            case SHORT:
                return "Short";
            case INT:
                return "Int";
            case LONG:
                return "Long";
            case FLOAT:
                return "Float";
            default:
                return "Double";
        }
    }

    private String type(Type t, boolean nullable) {
        if (t instanceof PrimitiveType p) return primitive(p);
        if (t instanceof VoidType) return "Unit";
        if (t instanceof ArrayType a) {
            Type component = a.getComponentType();
            String s;
            if (component instanceof PrimitiveType) s = PRIMITIVE_ARRAYS.get(component.asString());
            else s = "Array<" + typeArg(component) + ">";
            return nullable ? s + "?" : s;
        }
        if (t instanceof ClassOrInterfaceType c) {
            String s = classType(c, false);
            if (nullable || boxed(c) || isObject(c)) return s + "?";
            return s;
        }
        if (t instanceof WildcardType w) return wildcard(w);
        if (t instanceof UnionType u) return type(u.getElements().get(0), false);
        if (t instanceof VarType || t instanceof UnknownType) return "Any";
        return t.asString();
    }

    /** Object: anything, null too (→ Any?). */
    static boolean isObject(Type t) {
        return t instanceof ClassOrInterfaceType c && !c.getTypeArguments().isPresent()
                && (c.getNameWithScope().equals("Object") || c.getNameWithScope().equals("java.lang.Object"));
    }

    private static boolean boxed(ClassOrInterfaceType c) {
        switch (c.getNameAsString()) {
            case "Integer":
            case "Character":
            case "Void":
                return !c.getScope().isPresent() || c.getScope().get().asString().equals("java.lang");
            default:
                return false;
        }
    }

    /** A type as a type argument: never boxed-nullable, wildcards → out / in / *. */
    private String typeArg(Type t) {
        if (t instanceof WildcardType w) return wildcard(w);
        if (t instanceof ClassOrInterfaceType c) return classType(c, true);
        if (t instanceof PrimitiveType p) return primitive(p);
        return type(t, false);
    }

    private String wildcard(WildcardType w) {
        if (w.getExtendedType().isPresent()) return "out " + typeArg(w.getExtendedType().get());
        if (w.getSuperType().isPresent()) return "in " + typeArg(w.getSuperType().get());
        return "*";
    }

    private String classType(ClassOrInterfaceType c, boolean asArgument) {
        String full = c.getNameWithScope();
        String mapped = MAPPED_TYPES.get(full);
        String name;
        if (mapped != null) {
            name = mapped;
        } else {
            name = qualified(full);
        }
        if (c.getTypeArguments().isPresent()) {
            NodeList<Type> args = c.getTypeArguments().get();
            if (args.isEmpty()) return name; // diamond
            StringBuilder sb = new StringBuilder(name).append('<');
            for (int i = 0; i < args.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(typeArg(args.get(i)));
            }
            return sb.append('>').toString();
        }
        String raw = RAW_ARGS.get(name);
        return raw != null ? name + raw : name;
    }

    private String typeParameters(NodeList<TypeParameter> params, List<String> where) {
        if (params.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("<");
        for (int i = 0; i < params.size(); i++) {
            TypeParameter p = params.get(i);
            if (i > 0) sb.append(", ");
            sb.append(id(p.getNameAsString()));
            NodeList<ClassOrInterfaceType> bounds = p.getTypeBound();
            if (bounds.size() == 1) {
                sb.append(" : ").append(typeArg(bounds.get(0)));
            } else if (bounds.size() > 1) {
                for (ClassOrInterfaceType b : bounds) where.add(id(p.getNameAsString()) + " : " + typeArg(b));
            }
        }
        return sb.append('>').toString();
    }

    private static String simpleName(Type t) {
        if (t == null) return null;
        if (t instanceof ClassOrInterfaceType c) return c.getNameAsString();
        if (t instanceof PrimitiveType p) return p.asString();
        if (t instanceof ArrayType) return "[]";
        return t.asString();
    }

    // ================================================================== file

    private void compilationUnit(CompilationUnit cu) throws ConversionException {
        orphans(cu);
        cu.getPackageDeclaration().ifPresent(p -> {
            comment(p);
            line("package " + qualified(p.getNameAsString()));
            line("");
        });
        boolean any = false;
        for (ImportDeclaration imp : cu.getImports()) {
            String name = imp.getNameAsString();
            if (!imp.isAsterisk() && !imp.isStatic() && DROPPED_IMPORTS.contains(name)) continue;
            if (imp.isStatic() && name.startsWith("kotlin.jvm.internal.Intrinsics")) continue;
            line("import " + qualified(name) + (imp.isAsterisk() ? ".*" : ""));
            any = true;
        }
        if (any) line("");
        boolean first = true;
        for (TypeDeclaration<?> t : cu.getTypes()) {
            if (!first) line("");
            first = false;
            typeDeclaration(t, null, false);
        }
    }

    // ================================================================== types

    private void annotations(NodeList<AnnotationExpr> list, boolean sameLine, StringBuilder prefix) {
        for (AnnotationExpr a : list) {
            String name = a.getNameAsString();
            if (name.equals("Override") || name.equals("java.lang.Override") || NULLABILITY_ANNOTATIONS.contains(simple(name))
                    || name.equals("Metadata") || name.equals("kotlin.Metadata") || name.equals("SafeVarargs")
                    || name.equals("FunctionalInterface")) {
                continue;
            }
            String text = annotation(a);
            if (sameLine) prefix.append(text).append(' ');
            else line(text);
        }
    }

    private static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private static boolean hasAnnotation(NodeList<AnnotationExpr> list, String... names) {
        for (AnnotationExpr a : list) {
            String s = simple(a.getNameAsString());
            for (String n : names) if (s.equals(n)) return true;
        }
        return false;
    }

    private String annotation(AnnotationExpr a) {
        String name = a.getNameAsString();
        if (name.equals("Deprecated") || name.equals("java.lang.Deprecated")) return "@Deprecated(\"Deprecated in Java\")";
        boolean saved = inAnnotation;
        inAnnotation = true;
        try {
            if (a instanceof MarkerAnnotationExpr) return "@" + qualified(name);
            if (a instanceof SingleMemberAnnotationExpr s) return "@" + qualified(name) + "(" + annotationValue(s.getMemberValue(), true) + ")";
            if (a instanceof NormalAnnotationExpr n) {
                StringBuilder sb = new StringBuilder("@").append(qualified(name)).append('(');
                boolean first = true;
                for (MemberValuePair p : n.getPairs()) {
                    if (!first) sb.append(", ");
                    first = false;
                    sb.append(id(p.getNameAsString())).append(" = ").append(annotationValue(p.getValue(), false));
                }
                return sb.append(')').toString();
            }
            return "@" + qualified(name);
        } finally {
            inAnnotation = saved;
        }
    }

    private String annotationValue(Expression e, boolean single) {
        if (e instanceof ArrayInitializerExpr arr) {
            StringBuilder sb = new StringBuilder(single ? "" : "[");
            for (int i = 0; i < arr.getValues().size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(annotationValue(arr.getValues().get(i), false));
            }
            return sb.append(single ? "" : "]").toString();
        }
        if (e instanceof AnnotationExpr a) return annotation(a).substring(1);
        return expr(e);
    }

    private String visibility(NodeList<Modifier> modifiers, boolean member) {
        for (Modifier m : modifiers) {
            switch (m.getKeyword()) {
                case PRIVATE:
                    return "private ";
                case PROTECTED:
                    return "protected ";
                default:
                    break;
            }
        }
        return "";
    }

    private static boolean has(NodeList<Modifier> modifiers, Modifier.Keyword k) {
        for (Modifier m : modifiers) if (m.getKeyword() == k) return true;
        return false;
    }

    private void typeDeclaration(TypeDeclaration<?> t, TypeCtx outer, boolean local) throws ConversionException {
        comment(t);
        if (t instanceof ClassOrInterfaceDeclaration c) classDeclaration(c, outer, local);
        else if (t instanceof EnumDeclaration e) enumDeclaration(e, outer);
        else if (t instanceof AnnotationDeclaration a) annotationDeclaration(a, outer);
        else throw new ConversionException("unsupported type declaration " + t.getClass().getSimpleName());
    }

    private void collectFields(TypeCtx ctx, NodeList<BodyDeclaration<?>> members) {
        TypeCtx savedType = type;
        type = ctx;
        try {
            collectFieldsIn(ctx, members);
        } finally {
            type = savedType;
        }
    }

    private void collectFieldsIn(TypeCtx ctx, NodeList<BodyDeclaration<?>> members) {
        for (BodyDeclaration<?> m : members) {
            if (m instanceof FieldDeclaration f) {
                boolean isStatic = f.isStatic() || ctx.isInterface;
                for (VariableDeclarator v : f.getVariables()) {
                    ctx.fields.put(v.getNameAsString(), v.getType());
                    if (isStatic) ctx.staticFields.add(v.getNameAsString());
                    if (isObject(v.getType()) || (v.getType() instanceof ClassOrInterfaceType bc && boxed(bc))) {
                        ctx.nullableFields.add(v.getNameAsString());
                    } else if (!isPrimitive(v.getType())) {
                        boolean isFinal = f.isFinal() || ctx.isInterface;
                        boolean init = v.getInitializer().isPresent();
                        if ((!isFinal && !init && (isTypeVariable(v.getType()) || has(f.getModifiers(), Modifier.Keyword.VOLATILE)))
                                || (init && v.getInitializer().get() instanceof NullLiteralExpr)
                                || hasAnnotation(f.getAnnotations(), "Nullable", "RecentlyNullable", "CheckForNull")) {
                            ctx.nullableFields.add(v.getNameAsString());
                        }
                    }
                }
            } else if (m instanceof MethodDeclaration md) {
                ctx.methodNames.add(md.getNameAsString());
            }
        }
        /* fields set to null / compared with null anywhere in the class */
        Set<String> nulls = new HashSet<>();
        for (BodyDeclaration<?> m : members) {
            if (m instanceof TypeDeclaration) continue;
            collectNullNames(m, nulls, true);
        }
        for (String n : nulls) if (ctx.fields.containsKey(n) && !isPrimitive(ctx.fields.get(n))) ctx.nullableFields.add(n);
    }

    /** A class / method type parameter (lateinit can't hold one). */
    private boolean isTypeVariable(Type t) {
        if (!(t instanceof ClassOrInterfaceType c) || c.getScope().isPresent() || c.getTypeArguments().isPresent()) return false;
        String n = c.getNameAsString();
        for (TypeCtx x = type; x != null; x = x.outer) if (x.typeParams.contains(n)) return true;
        return n.length() == 1 && Character.isUpperCase(n.charAt(0));
    }

    /** Names (plain or this.name) assigned null, initialised with null or compared with null under {@code node}. */
    private static void collectNullNames(Node node, Set<String> names, boolean fieldsToo) {
        node.walk(n -> {
            if (n instanceof BinaryExpr b && (b.getOperator() == BinaryExpr.Operator.EQUALS || b.getOperator() == BinaryExpr.Operator.NOT_EQUALS)) {
                if (b.getRight() instanceof NullLiteralExpr) addName(b.getLeft(), names, fieldsToo);
                else if (b.getLeft() instanceof NullLiteralExpr) addName(b.getRight(), names, fieldsToo);
            } else if (n instanceof AssignExpr a && a.getOperator() == AssignExpr.Operator.ASSIGN && a.getValue() instanceof NullLiteralExpr) {
                addName(a.getTarget(), names, fieldsToo);
            } else if (n instanceof VariableDeclarator v && v.getInitializer().isPresent() && v.getInitializer().get() instanceof NullLiteralExpr) {
                names.add(v.getNameAsString());
            } else if (n instanceof ReturnStmt r && r.getExpression().isPresent() && isNameOrThisField(r.getExpression().get())) {
                /* nothing: returning a value doesn't make it nullable */
            }
        });
    }

    private static boolean isNameOrThisField(Expression e) {
        return e instanceof NameExpr || (e instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr);
    }

    private static void addName(Expression e, Set<String> names, boolean fieldsToo) {
        while (e instanceof EnclosedExpr en) e = en.getInner();
        if (e instanceof AssignExpr a) {
            addName(a.getTarget(), names, fieldsToo);
            return;
        }
        if (e instanceof NameExpr n) names.add(n.getNameAsString());
        else if (fieldsToo && e instanceof FieldAccessExpr f) {
            names.add(f.getNameAsString());
        }
    }

    private void classDeclaration(ClassOrInterfaceDeclaration c, TypeCtx outer, boolean local) throws ConversionException {
        boolean isInterface = c.isInterface();
        boolean nestedStatic = outer == null || c.isStatic() || isInterface || outer.isInterface || local;
        TypeCtx ctx = new TypeCtx(c.getNameAsString(), outer, isInterface, false, nestedStatic && outer != null);
        TypeCtx savedType = type;
        Scope savedScope = scope;
        type = ctx;
        if (outer == null || nestedStatic) scope = local ? scope : null;
        for (TypeParameter tp : c.getTypeParameters()) ctx.typeParams.add(tp.getNameAsString());
        collectFields(ctx, c.getMembers());

        StringBuilder head = new StringBuilder();
        annotations(c.getAnnotations(), false, head);
        head.append(visibility(c.getModifiers(), outer != null));
        if (isInterface && isFunctional(c)) {
            head.append("fun interface ");
        } else if (isInterface) {
            head.append("interface ");
        } else {
            if (c.isAbstract()) head.append("abstract ");
            else if (!c.isFinal() && project.extended.contains(c.getNameAsString())) head.append("open ");
            if (!nestedStatic) head.append("inner ");
            head.append("class ");
        }
        head.append(id(c.getNameAsString()));
        List<String> where = new ArrayList<>();
        head.append(typeParameters(c.getTypeParameters(), where));
        boolean hasConstructors = false;
        for (BodyDeclaration<?> m : c.getMembers()) if (m instanceof ConstructorDeclaration) hasConstructors = true;
        List<String> supers = new ArrayList<>();
        if (isInterface) {
            for (ClassOrInterfaceType t : c.getExtendedTypes()) supers.add(typeArg(t));
        } else {
            for (ClassOrInterfaceType t : c.getExtendedTypes()) supers.add(typeArg(t) + (hasConstructors ? "" : "()"));
            for (ClassOrInterfaceType t : c.getImplementedTypes()) supers.add(typeArg(t));
        }
        if (!supers.isEmpty()) head.append(" : ").append(String.join(", ", supers));
        if (!where.isEmpty()) head.append(" where ").append(String.join(", ", where));
        line(head + " {");
        indent++;
        members(c.getMembers(), ctx, c.getNameAsString());
        indent--;
        line("}");
        type = savedType;
        scope = savedScope;
    }

    /** One abstract method (Java lambdas implement it): a Kotlin fun interface. */
    private static boolean isFunctional(ClassOrInterfaceDeclaration c) {
        if (!c.getExtendedTypes().isEmpty()) return false;
        int abstractMethods = 0;
        for (BodyDeclaration<?> m : c.getMembers()) {
            if (m instanceof MethodDeclaration md && !md.isStatic() && !md.isDefault() && !md.getBody().isPresent()) {
                if (!md.getTypeParameters().isEmpty()) return false;
                abstractMethods++;
            }
        }
        return abstractMethods == 1;
    }

    private void enumDeclaration(EnumDeclaration e, TypeCtx outer) throws ConversionException {
        TypeCtx ctx = new TypeCtx(e.getNameAsString(), outer, false, true, outer != null);
        TypeCtx savedType = type;
        Scope savedScope = scope;
        type = ctx;
        scope = null;
        collectFields(ctx, e.getMembers());
        for (EnumConstantDeclaration c : e.getEntries()) ctx.fields.put(c.getNameAsString(), new ClassOrInterfaceType(null, e.getNameAsString()));
        StringBuilder head = new StringBuilder();
        annotations(e.getAnnotations(), false, head);
        head.append(visibility(e.getModifiers(), outer != null)).append("enum class ").append(id(e.getNameAsString()));
        List<String> supers = new ArrayList<>();
        for (ClassOrInterfaceType t : e.getImplementedTypes()) supers.add(typeArg(t));
        if (!supers.isEmpty()) head.append(" : ").append(String.join(", ", supers));
        line(head + " {");
        indent++;
        NodeList<EnumConstantDeclaration> entries = e.getEntries();
        for (int i = 0; i < entries.size(); i++) {
            EnumConstantDeclaration c = entries.get(i);
            comment(c);
            StringBuilder sb = new StringBuilder();
            annotations(c.getAnnotations(), true, sb);
            sb.append(id(c.getNameAsString()));
            if (!c.getArguments().isEmpty()) sb.append('(').append(args(c.getArguments())).append(')');
            String end = i == entries.size() - 1 ? ";" : ",";
            if (c.getClassBody().isEmpty()) {
                line(sb + end);
            } else {
                line(sb + " {");
                indent++;
                TypeCtx body = new TypeCtx(c.getNameAsString(), ctx, false, false, false);
                TypeCtx saved = type;
                type = body;
                collectFields(body, c.getClassBody());
                members(c.getClassBody(), body, null);
                type = saved;
                indent--;
                line("}" + end);
            }
        }
        if (entries.isEmpty()) line(";");
        if (!e.getMembers().isEmpty()) line("");
        members(e.getMembers(), ctx, e.getNameAsString());
        indent--;
        line("}");
        type = savedType;
        scope = savedScope;
    }

    private void annotationDeclaration(AnnotationDeclaration a, TypeCtx outer) throws ConversionException {
        StringBuilder head = new StringBuilder();
        annotations(a.getAnnotations(), false, head);
        head.append(visibility(a.getModifiers(), outer != null)).append("annotation class ").append(id(a.getNameAsString()));
        List<String> params = new ArrayList<>();
        List<BodyDeclaration<?>> others = new ArrayList<>();
        for (BodyDeclaration<?> m : a.getMembers()) {
            if (m instanceof AnnotationMemberDeclaration am) {
                String t = annotationParamType(am.getType());
                String p = "val " + id(am.getNameAsString()) + ": " + t;
                if (am.getDefaultValue().isPresent()) {
                    boolean saved = inAnnotation;
                    inAnnotation = true;
                    p += " = " + annotationValue(am.getDefaultValue().get(), false);
                    inAnnotation = saved;
                }
                params.add(p);
            } else {
                others.add(m);
            }
        }
        if (!params.isEmpty()) head.append('(').append(String.join(", ", params)).append(')');
        if (others.isEmpty()) {
            line(head.toString());
            return;
        }
        line(head + " {");
        indent++;
        TypeCtx ctx = new TypeCtx(a.getNameAsString(), outer, true, false, true);
        TypeCtx saved = type;
        type = ctx;
        NodeList<BodyDeclaration<?>> list = new NodeList<>();
        list.addAll(others);
        collectFields(ctx, list);
        members(list, ctx, a.getNameAsString());
        type = saved;
        indent--;
        line("}");
    }

    private String annotationParamType(Type t) {
        if (t instanceof ArrayType a) {
            Type comp = a.getComponentType();
            if (comp instanceof PrimitiveType) return PRIMITIVE_ARRAYS.get(comp.asString());
            return "Array<" + annotationParamType(comp) + ">";
        }
        if (t instanceof ClassOrInterfaceType c && c.getNameAsString().equals("Class")) {
            if (c.getTypeArguments().isPresent() && !c.getTypeArguments().get().isEmpty()) {
                Type arg = c.getTypeArguments().get().get(0);
                if (arg instanceof WildcardType w && w.getExtendedType().isPresent()) {
                    return "kotlin.reflect.KClass<out " + typeArg(w.getExtendedType().get()) + ">";
                }
            }
            return "kotlin.reflect.KClass<*>";
        }
        return type(t, false);
    }

    /** Members of a class body: instance ones in place, static ones into a companion object. */
    private void members(NodeList<BodyDeclaration<?>> members, TypeCtx ctx, String className) throws ConversionException {
        List<BodyDeclaration<?>> statics = new ArrayList<>();
        boolean first = true;
        for (BodyDeclaration<?> m : members) {
            if (isStaticMember(m, ctx)) {
                statics.add(m);
                continue;
            }
            if (!first && !(m instanceof FieldDeclaration)) blank();
            first = false;
            member(m, ctx, false);
        }
        if (!statics.isEmpty()) {
            blank();
            line("companion object {");
            indent++;
            boolean f = true;
            for (BodyDeclaration<?> m : statics) {
                if (!f && !(m instanceof FieldDeclaration)) blank();
                f = false;
                member(m, ctx, true);
            }
            indent--;
            line("}");
        }
    }

    private static boolean isStaticMember(BodyDeclaration<?> m, TypeCtx ctx) {
        if (m instanceof FieldDeclaration f) return f.isStatic() || ctx.isInterface;
        if (m instanceof MethodDeclaration md) return md.isStatic();
        if (m instanceof InitializerDeclaration i) return i.isStatic();
        return false;
    }

    private void member(BodyDeclaration<?> m, TypeCtx ctx, boolean inCompanion) throws ConversionException {
        if (m instanceof FieldDeclaration f) field(f, ctx, inCompanion);
        else if (m instanceof MethodDeclaration md) method(md, ctx, inCompanion);
        else if (m instanceof ConstructorDeclaration cd) constructor(cd, ctx);
        else if (m instanceof InitializerDeclaration i) {
            comment(i);
            line("init {");
            indent++;
            push();
            blockContent(i.getBody());
            pop();
            indent--;
            line("}");
        } else if (m instanceof TypeDeclaration<?> t) {
            typeDeclaration(t, ctx, false);
        } else {
            comment(m);
            line("/* not converted: " + m.getClass().getSimpleName() + " */");
        }
    }

    private void field(FieldDeclaration f, TypeCtx ctx, boolean inCompanion) {
        comment(f);
        boolean isFinal = f.isFinal() || ctx.isInterface;
        for (VariableDeclarator v : f.getVariables()) {
            StringBuilder sb = new StringBuilder();
            annotations(f.getAnnotations(), false, sb);
            String name = v.getNameAsString();
            Type t = v.getType();
            boolean nullable = ctx.nullableFields.contains(name);
            boolean isPrivate = has(f.getModifiers(), Modifier.Keyword.PRIVATE);
            Optional<Expression> init = v.getInitializer();
            boolean constant = inCompanion && isFinal && init.isPresent() && isConstantType(t) && isConstant(init.get());
            boolean lateinit = !isFinal && !init.isPresent() && !nullable && !isPrimitive(t);
            String vis = ctx.isInterface ? "" : visibility(f.getModifiers(), true);
            StringBuilder decl = new StringBuilder(vis);
            if (constant) {
                decl.append("const val ");
            } else {
                boolean clash = !isPrivate && (ctx.methodNames.contains(accessor("get", name))
                        || ctx.methodNames.contains(accessor("set", name)) || ctx.methodNames.contains(accessor("is", name)));
                if (((inCompanion && !isPrivate) || clash) && !lateinit) decl.insert(0, "@JvmField ");
                if (has(f.getModifiers(), Modifier.Keyword.VOLATILE)) decl.insert(0, "@Volatile ");
                if (has(f.getModifiers(), Modifier.Keyword.TRANSIENT)) decl.insert(0, "@Transient ");
                decl.append(lateinit ? "lateinit var " : isFinal ? "val " : "var ");
            }
            decl.append(id(name)).append(": ").append(type(t, nullable && !constant));
            if (init.isPresent()) {
                push();
                decl.append(" = ").append(initializer(init.get(), t));
                pop();
            } else if (!isFinal && !lateinit) {
                decl.append(" = ").append(defaultValue(t, nullable));
            }
            line(decl.toString());
        }
    }

    private static String accessor(String prefix, String name) {
        if (name.isEmpty()) return prefix;
        return prefix + Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static boolean isConstantType(Type t) {
        return t instanceof PrimitiveType || (t instanceof ClassOrInterfaceType c && STRING_TYPES.contains(c.getNameWithScope()));
    }

    private static boolean isConstant(Expression e) {
        if (e instanceof IntegerLiteralExpr || e instanceof LongLiteralExpr || e instanceof DoubleLiteralExpr
                || e instanceof CharLiteralExpr || e instanceof StringLiteralExpr || e instanceof BooleanLiteralExpr) {
            return true;
        }
        if (e instanceof UnaryExpr u && (u.getOperator() == UnaryExpr.Operator.MINUS || u.getOperator() == UnaryExpr.Operator.PLUS)) {
            return isConstant(u.getExpression());
        }
        if (e instanceof EnclosedExpr en) return isConstant(en.getInner());
        return false;
    }

    private String defaultValue(Type t, boolean nullable) {
        if (t instanceof PrimitiveType p) {
            switch (p.getType()) {
                case BOOLEAN:
                    return "false";
                case CHAR:
                    return "'\\u0000'";
                case LONG:
                    return "0L";
                case FLOAT:
                    return "0.0f";
                case DOUBLE:
                    return "0.0";
                default:
                    return "0";
            }
        }
        return "null";
    }

    // ================================================================== methods

    private String parameters(NodeList<Parameter> params, Set<String> nullableNames, boolean equalsMethod, boolean nullableByDefault,
                              String key) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < params.size(); i++) {
            Parameter p = params.get(i);
            if (i > 0) sb.append(", ");
            StringBuilder ann = new StringBuilder();
            annotations(p.getAnnotations(), true, ann);
            sb.append(ann);
            boolean nullable = !isPrimitive(p.getType()) && (nullableByDefault || nullableNames.contains(p.getNameAsString())
                    || project.nullArgs.contains(key + "/" + params.size() + "/" + i)
                    || hasAnnotation(p.getAnnotations(), "Nullable", "RecentlyNullable", "CheckForNull"));
            if (p.isVarArgs()) {
                sb.append("vararg ").append(id(p.getNameAsString())).append(": ").append(typeArg(p.getType()));
                declare(p.getNameAsString(), new ArrayType(p.getType()), false);
            } else {
                String t = equalsMethod ? "Any?" : type(p.getType(), nullable);
                sb.append(id(p.getNameAsString())).append(": ").append(t);
                declare(p.getNameAsString(), p.getType(), nullable || equalsMethod);
            }
        }
        return sb.toString();
    }

    private static boolean returnsNull(Node body) {
        boolean[] found = {false};
        body.walk(n -> {
            if (n instanceof ReturnStmt r && r.getExpression().isPresent() && r.getExpression().get() instanceof NullLiteralExpr) {
                /* only returns of this method, not of a lambda / anonymous class inside it */
                Node p = r.getParentNode().orElse(null);
                while (p != null && p != body && !(p instanceof LambdaExpr) && !(p instanceof ObjectCreationExpr)) p = p.getParentNode().orElse(null);
                if (p == body) found[0] = true;
            }
        });
        return found[0];
    }

    /** equals / hashCode / toString / finalize: overrides even when jadx leaves out @Override. */
    private static boolean isObjectMethod(MethodDeclaration m) {
        if (m.isStatic()) return false;
        String n = m.getNameAsString();
        int args = m.getParameters().size();
        return (n.equals("equals") && args == 1 && isObject(m.getParameters().get(0).getType()))
                || (n.equals("hashCode") && args == 0) || (n.equals("toString") && args == 0);
    }

    private void method(MethodDeclaration m, TypeCtx ctx, boolean inCompanion) throws ConversionException {
        comment(m);
        StringBuilder head = new StringBuilder();
        annotations(m.getAnnotations(), false, head);
        boolean override = hasAnnotation(m.getAnnotations(), "Override") || isObjectMethod(m);
        if (!m.getThrownExceptions().isEmpty()) {
            List<String> ex = new ArrayList<>();
            for (ReferenceType t : m.getThrownExceptions()) ex.add(typeArg(t) + "::class");
            line("@Throws(" + String.join(", ", ex) + ")");
        }
        if (inCompanion && !has(m.getModifiers(), Modifier.Keyword.PRIVATE)) line("@JvmStatic");
        if (has(m.getModifiers(), Modifier.Keyword.SYNCHRONIZED)) line("@Synchronized");
        String vis = ctx.isInterface ? "" : visibility(m.getModifiers(), true);
        if (override && vis.equals("protected ")) vis = "";
        head.append(vis);
        Optional<BlockStmt> body = m.getBody();
        if (m.isAbstract() && !ctx.isInterface) head.append("abstract ");
        else if (override) head.append("override ");
        else if (!ctx.isInterface && !inCompanion && !m.isFinal() && !m.isPrivate() && !m.isStatic()
                && project.extended.contains(ctx.name) && body.isPresent()) {
            head.append("open ");
        }
        if (m.isNative()) head.append("external ");
        head.append("fun ");
        List<String> where = new ArrayList<>();
        String tp = typeParameters(m.getTypeParameters(), where);
        if (!tp.isEmpty()) head.append(tp).append(' ');
        head.append(id(m.getNameAsString())).append('(');

        Scope saved = scope;
        push();
        Set<String> nullNames = new HashSet<>();
        if (body.isPresent()) collectNullNames(body.get(), nullNames, false);
        boolean equalsMethod = m.getNameAsString().equals("equals") && m.getParameters().size() == 1
                && simpleName(m.getParameters().get(0).getType()).equals("Object");
        /* overridable signatures: Java SDK parameters are platform types (T? always fits), and the overriding /
         * overridden pairs inside the project have to agree, so these all take T? */
        String key = m.getNameAsString() + "/" + m.getParameters().size();
        boolean overridable = override ? project.hasNullableParams(key)
                : ctx.isInterface || m.isAbstract() || (!m.isPrivate() && !m.isStatic() && !m.isFinal() && project.extended.contains(ctx.name));
        if (override && !overridable) {
            /* an Android SDK method: its parameters are T unless the SDK marks them @Nullable */
            int[] nullableIndexes = SDK_NULLABLE.get(key);
            if (nullableIndexes != null) for (int i : nullableIndexes) nullNames.add(m.getParameters().get(i).getNameAsString());
        }
        head.append(parameters(m.getParameters(), nullNames, equalsMethod, overridable, m.getNameAsString())).append(')');
        Type rt = m.getType();
        boolean returnsNullable = false;
        if (!(rt instanceof VoidType)) {
            boolean nullable = !isPrimitive(rt) && ((body.isPresent() && returnsNull(body.get()))
                    || (!body.isPresent() && project.nullReturns.contains(m.getNameAsString() + "/" + m.getParameters().size()))
                    || hasAnnotation(m.getAnnotations(), "Nullable", "RecentlyNullable", "CheckForNull"));
            head.append(": ").append(type(rt, nullable));
            returnsNullable = nullable || isObject(rt) || (rt instanceof ClassOrInterfaceType bc && boxed(bc));
        }
        if (!where.isEmpty()) head.append(" where ").append(String.join(", ", where));
        Type savedReturn = returnType;
        boolean savedReturnNullable = returnNullable;
        returnType = rt;
        returnNullable = returnsNullable;
        if (!body.isPresent()) {
            line(head.toString());
        } else {
            line(head + " {");
            indent++;
            reassignedParameters(m.getParameters(), body.get());
            blockContent(body.get());
            indent--;
            line("}");
        }
        returnType = savedReturn;
        returnNullable = savedReturnNullable;
        scope = saved;
    }

    /** Kotlin parameters are read-only: a parameter the body assigns becomes a local var of the same name. */
    private void reassignedParameters(NodeList<Parameter> params, Node body) {
        for (Parameter p : params) {
            if (isAssigned(body, p.getNameAsString())) {
                line("var " + id(p.getNameAsString()) + " = " + id(p.getNameAsString()));
            }
        }
    }

    private static boolean isAssigned(Node body, String name) {
        boolean[] found = {false};
        body.walk(n -> {
            if (found[0]) return;
            if (n instanceof AssignExpr a && targetName(a.getTarget()).equals(name)) found[0] = true;
            else if (n instanceof UnaryExpr u && (u.getOperator() == UnaryExpr.Operator.POSTFIX_INCREMENT
                    || u.getOperator() == UnaryExpr.Operator.POSTFIX_DECREMENT || u.getOperator() == UnaryExpr.Operator.PREFIX_INCREMENT
                    || u.getOperator() == UnaryExpr.Operator.PREFIX_DECREMENT) && targetName(u.getExpression()).equals(name)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static int assignments(Node body, String name) {
        int[] count = {0};
        body.walk(n -> {
            if (n instanceof AssignExpr a && targetName(a.getTarget()).equals(name)) count[0]++;
            else if (n instanceof UnaryExpr u && (u.getOperator() == UnaryExpr.Operator.POSTFIX_INCREMENT
                    || u.getOperator() == UnaryExpr.Operator.POSTFIX_DECREMENT || u.getOperator() == UnaryExpr.Operator.PREFIX_INCREMENT
                    || u.getOperator() == UnaryExpr.Operator.PREFIX_DECREMENT) && targetName(u.getExpression()).equals(name)) {
                count[0]++;
            }
        });
        return count[0];
    }

    private static String targetName(Expression e) {
        while (e instanceof EnclosedExpr en) e = en.getInner();
        return e instanceof NameExpr n ? n.getNameAsString() : "";
    }

    private void constructor(ConstructorDeclaration c, TypeCtx ctx) throws ConversionException {
        comment(c);
        StringBuilder head = new StringBuilder();
        annotations(c.getAnnotations(), false, head);
        if (!c.getThrownExceptions().isEmpty()) {
            List<String> ex = new ArrayList<>();
            for (ReferenceType t : c.getThrownExceptions()) ex.add(typeArg(t) + "::class");
            line("@Throws(" + String.join(", ", ex) + ")");
        }
        head.append(ctx.isEnum ? "" : visibility(c.getModifiers(), true)).append("constructor(");
        Scope saved = scope;
        push();
        Set<String> nullNames = new HashSet<>();
        collectNullNames(c.getBody(), nullNames, false);
        head.append(parameters(c.getParameters(), nullNames, false, false, "<init>:" + ctx.name)).append(')');
        NodeList<Statement> stmts = c.getBody().getStatements();
        int start = 0;
        if (!stmts.isEmpty() && stmts.get(0) instanceof ExplicitConstructorInvocationStmt call) {
            if (!call.isThis() && call.getArguments().isEmpty() && !call.getExpression().isPresent()) {
                /* plain super(): implicit */
            } else {
                head.append(" : ").append(call.isThis() ? "this" : "super").append('(').append(args(call.getArguments())).append(')');
            }
            start = 1;
        }
        Type savedReturn = returnType;
        returnType = null;
        if (stmts.size() == start && c.getBody().getOrphanComments().isEmpty() && !reassignsAny(c.getParameters(), c.getBody())) {
            line(head.toString());
        } else {
            line(head + " {");
            indent++;
            reassignedParameters(c.getParameters(), c.getBody());
            orphans(c.getBody());
            for (int i = start; i < stmts.size(); i++) statement(stmts.get(i));
            indent--;
            line("}");
        }
        returnType = savedReturn;
        scope = saved;
    }

    private static boolean reassignsAny(NodeList<Parameter> params, Node body) {
        for (Parameter p : params) if (isAssigned(body, p.getNameAsString())) return true;
        return false;
    }

    // ================================================================== statements

    private void block(Statement s) throws ConversionException {
        push();
        if (s instanceof BlockStmt b) blockContent(b);
        else statement(s);
        pop();
    }

    private void blockContent(BlockStmt b) throws ConversionException {
        orphans(b);
        for (Statement s : b.getStatements()) statement(s);
    }

    private void statement(Statement s) throws ConversionException {
        if (!(s instanceof BlockStmt)) comment(s);
        if (s instanceof BlockStmt b) {
            comment(b);
            line("run {");
            indent++;
            push();
            blockContent(b);
            pop();
            indent--;
            line("}");
        } else if (s instanceof ExpressionStmt e) {
            expressionStatement(e.getExpression());
        } else if (s instanceof IfStmt i) {
            ifStatement(i, "");
        } else if (s instanceof WhileStmt w) {
            loop("while (" + expr(w.getCondition()) + ")", w.getBody(), null, null);
        } else if (s instanceof DoStmt d) {
            Frame f = new Frame(true, null, null, null);
            frames.push(f);
            line("do {");
            indent++;
            block(d.getBody());
            indent--;
            frames.pop();
            line("} while (" + expr(d.getCondition()) + ")");
        } else if (s instanceof ForStmt f) {
            forStatement(f, null);
        } else if (s instanceof ForEachStmt f) {
            forEach(f, null);
        } else if (s instanceof ReturnStmt r) {
            returnStatement(r);
        } else if (s instanceof ThrowStmt t) {
            line("throw " + (t.getExpression() instanceof NullLiteralExpr ? "NullPointerException()" : expr(t.getExpression())));
        } else if (s instanceof BreakStmt b) {
            line(breakText(b.getLabel().map(l -> l.asString()).orElse(null)));
        } else if (s instanceof ContinueStmt c) {
            line(continueText(c.getLabel().map(l -> l.asString()).orElse(null)));
        } else if (s instanceof SwitchStmt sw) {
            switchStatement(sw.getSelector(), sw.getEntries(), null);
        } else if (s instanceof TryStmt t) {
            tryStatement(t);
        } else if (s instanceof SynchronizedStmt sy) {
            line("synchronized(" + expr(sy.getExpression()) + ") {");
            indent++;
            block(sy.getBody());
            indent--;
            line("}");
        } else if (s instanceof LabeledStmt l) {
            labeled(l);
        } else if (s instanceof LocalClassDeclarationStmt lc) {
            typeDeclaration(lc.getClassDeclaration(), type, true);
        } else if (s instanceof AssertStmt a) {
            if (a.getMessage().isPresent()) line("assert(" + expr(a.getCheck()) + ") { " + expr(a.getMessage().get()) + " }");
            else line("assert(" + expr(a.getCheck()) + ")");
        } else if (s instanceof EmptyStmt) {
            /* nothing */
        } else if (s instanceof ExplicitConstructorInvocationStmt) {
            /* statements before super()/this() (Java 25 flexible constructor bodies, jadx output): no Kotlin form */
            throw new ConversionException("statements before " + s.toString().trim());
        } else if (s instanceof YieldStmt y) {
            line(expr(y.getExpression()));
        } else {
            throw new ConversionException("unsupported statement " + s.getClass().getSimpleName());
        }
    }

    private void expressionStatement(Expression e) throws ConversionException {
        if (e instanceof VariableDeclarationExpr v) {
            localVariables(v);
            return;
        }
        if (e instanceof MethodCallExpr call && isIntrinsicsCheck(call)) return;
        if (e instanceof AssignExpr a) {
            line(assignment(a));
            return;
        }
        if (e instanceof UnaryExpr u && (u.getOperator() == UnaryExpr.Operator.PREFIX_INCREMENT || u.getOperator() == UnaryExpr.Operator.POSTFIX_INCREMENT)) {
            line(derefTarget(u.getExpression()) + "++");
            return;
        }
        if (e instanceof UnaryExpr u && (u.getOperator() == UnaryExpr.Operator.PREFIX_DECREMENT || u.getOperator() == UnaryExpr.Operator.POSTFIX_DECREMENT)) {
            line(derefTarget(u.getExpression()) + "--");
            return;
        }
        if (e instanceof SwitchExpr sw) {
            switchStatement(sw.getSelector(), sw.getEntries(), null);
            return;
        }
        line(expr(e));
    }

    /** Kotlin's compiler-generated null checks in decompiled Kotlin code: not needed in Kotlin source. */
    private static boolean isIntrinsicsCheck(MethodCallExpr call) {
        if (!call.getScope().isPresent()) return false;
        String scope = call.getScope().get().toString();
        if (!scope.equals("Intrinsics") && !scope.equals("kotlin.jvm.internal.Intrinsics")) return false;
        String n = call.getNameAsString();
        return n.startsWith("checkNotNull") || n.equals("checkParameterIsNotNull") || n.equals("checkExpressionValueIsNotNull")
                || n.equals("checkFieldIsNotNull") || n.equals("checkReturnedValueIsNotNull");
    }

    private void localVariables(VariableDeclarationExpr v) {
        Node body = enclosingBody(v);
        for (VariableDeclarator d : v.getVariables()) {
            String name = d.getNameAsString();
            Type t = d.getType();
            Set<String> nulls = new HashSet<>();
            if (body != null) collectNullNames(body, nulls, false);
            boolean nullable = !isPrimitive(t) && (nulls.contains(name)
                    || hasAnnotation(v.getAnnotations(), "Nullable", "RecentlyNullable")
                    || (d.getInitializer().isPresent() && isNullableExpr(d.getInitializer().get()))
                    || (!d.getInitializer().isPresent() && isTypeVariable(t)));
            boolean isVal = d.getInitializer().isPresent() && (body == null || assignments(body, name) == 0);
            StringBuilder sb = new StringBuilder(isVal ? "val " : "var ");
            sb.append(id(name));
            if (d.getInitializer().isPresent()) {
                Expression init = d.getInitializer().get();
                String value = initializer(init, t);
                boolean explicit = needsExplicitType(init, t, nullable);
                if (explicit && !(t instanceof VarType)) sb.append(": ").append(type(t, nullable));
                sb.append(" = ").append(value);
            } else if (isPrimitive(t)) {
                sb.append(": ").append(type(t, false)).append(" = ").append(defaultValue(t, false));
            } else if (nullable) {
                sb.append(": ").append(type(t, true)).append(" = null");
            } else {
                /* Java's definite assignment is looser than Kotlin's: no check, like Java */
                sb.insert(0, "lateinit ");
                sb.append(": ").append(type(t, false));
            }
            line(sb.toString());
            declare(name, t, nullable);
        }
    }

    /** Can this expression be null as far as the converter knows (a nullable variable / field, a method that returns null…)? */
    private boolean isNullableExpr(Expression e) {
        while (e instanceof EnclosedExpr en) e = en.getInner();
        if (e instanceof NullLiteralExpr) return true;
        if (isNullableRef(e)) return true;
        if (e instanceof MethodCallExpr m) {
            return project.nullReturns.contains(m.getNameAsString() + "/" + m.getArguments().size());
        }
        if (e instanceof ConditionalExpr c) return isNullableExpr(c.getThenExpr()) || isNullableExpr(c.getElseExpr());
        if (e instanceof CastExpr c) return isNullableExpr(c.getExpression());
        if (e instanceof FieldAccessExpr f) return isNullableField(f);
        return false;
    }

    private static Node enclosingBody(Node n) {
        Node p = n.getParentNode().orElse(null);
        while (p != null && !(p instanceof MethodDeclaration) && !(p instanceof ConstructorDeclaration)
                && !(p instanceof LambdaExpr) && !(p instanceof InitializerDeclaration)) {
            p = p.getParentNode().orElse(null);
        }
        return p;
    }

    /** Kotlin infers the type from the initializer; it has to be written when that would give another type. */
    private boolean needsExplicitType(Expression init, Type t, boolean nullable) {
        if (nullable) return true;
        if (init instanceof ObjectCreationExpr oc) {
            if (oc.getAnonymousClassBody().isPresent()) return true;
            if (oc.getType().getTypeArguments().map(NodeList::isEmpty).orElse(false)) return true; // diamond
            if (oc.getType().getTypeArguments().isPresent()) return false;
            return !(t instanceof ClassOrInterfaceType c) || !c.getNameAsString().equals(oc.getType().getNameAsString())
                    || c.getTypeArguments().isPresent();
        }
        if (init instanceof StringLiteralExpr || init instanceof BooleanLiteralExpr) return false;
        if (init instanceof IntegerLiteralExpr) return !(t instanceof PrimitiveType p && p.getType() == PrimitiveType.Primitive.INT);
        if (init instanceof LongLiteralExpr) return !(t instanceof PrimitiveType p && p.getType() == PrimitiveType.Primitive.LONG);
        if (init instanceof CharLiteralExpr) return !(t instanceof PrimitiveType p && p.getType() == PrimitiveType.Primitive.CHAR);
        if (init instanceof DoubleLiteralExpr) return false;
        if (init instanceof ArrayCreationExpr || init instanceof ArrayInitializerExpr) return false;
        if (init instanceof CastExpr c) return !c.getType().equals(t);
        if (init instanceof MethodCallExpr m && !isPrimitive(t) && !(t instanceof ArrayType) && !isObject(t)
                && !(t instanceof ClassOrInterfaceType c && c.getTypeArguments().isPresent())
                && !m.getNameAsString().equals("findViewById") && !m.getNameAsString().equals("requireViewById")
                && enclosingVal(init)) {
            /* the call's own type (a library's @Nullable / platform type stays what it is, as in Java) */
            return false;
        }
        if (init instanceof LambdaExpr || init instanceof MethodReferenceExpr) return false;
        if (init instanceof NullLiteralExpr) return true;
        if (init instanceof ConditionalExpr) return true;
        return true;
    }

    /** Is the variable declared by {@code init}'s declarator never reassigned (a val)? */
    private static boolean enclosingVal(Expression init) {
        Node d = init.getParentNode().orElse(null);
        if (!(d instanceof VariableDeclarator vd)) return false;
        Node body = enclosingBody(d);
        return body != null && assignments(body, vd.getNameAsString()) == 0;
    }

    private String initializer(Expression init, Type target) {
        if (init instanceof ArrayInitializerExpr arr) return arrayInitializer(arr, target);
        if (init instanceof LambdaExpr && target instanceof ClassOrInterfaceType c) {
            return typeArg(c) + " " + expr(init);
        }
        return adapt(init, target);
    }

    /** Java's implicit widening of literals / variables, which Kotlin doesn't do. */
    private String adapt(Expression e, Type target) {
        String s = expr(e);
        if (!(target instanceof PrimitiveType p)) return s;
        Expression inner = e;
        boolean negative = false;
        while (inner instanceof EnclosedExpr en) inner = en.getInner();
        if (inner instanceof UnaryExpr u && u.getOperator() == UnaryExpr.Operator.MINUS) {
            negative = true;
            inner = u.getExpression();
        }
        if (inner instanceof IntegerLiteralExpr lit) {
            String v = lit.getValue().replace("_", "");
            boolean plainDecimal = v.chars().allMatch(Character::isDigit) && !(v.length() > 1 && v.startsWith("0"));
            switch (p.getType()) {
                case DOUBLE:
                    return plainDecimal ? (negative ? "-" : "") + v + ".0" : "(" + s + ").toDouble()";
                case FLOAT:
                    return plainDecimal ? (negative ? "-" : "") + v + "f" : "(" + s + ").toFloat()";
                case CHAR:
                    return "(" + s + ").toChar()";
                case LONG:
                    return s.endsWith(".toInt()") ? s.substring(0, s.length() - 8) : s;
                default:
                    return s;
            }
        }
        if (inner instanceof LongLiteralExpr && (p.getType() == PrimitiveType.Primitive.DOUBLE || p.getType() == PrimitiveType.Primitive.FLOAT)) {
            return "(" + s + ").to" + primitive(p) + "()";
        }
        if (inner instanceof CharLiteralExpr && p.getType() != PrimitiveType.Primitive.CHAR) {
            return s + ".code" + (p.getType() == PrimitiveType.Primitive.INT ? "" : ".to" + primitive(p) + "()");
        }
        Type from = typeOf(e);
        if (from == null && (p.getType() == PrimitiveType.Primitive.LONG || p.getType() == PrimitiveType.Primitive.FLOAT
                || p.getType() == PrimitiveType.Primitive.DOUBLE)
                && (inner instanceof MethodCallExpr || inner instanceof FieldAccessExpr || inner instanceof NameExpr)
                && !looksLikeObject(inner) && !isNullableExpr(inner)) {
            /* maybe an Int / Float Java widens on its own: Number.toX() is a no-op on an X */
            return wrapPostfix(e, s) + ".to" + primitive(p) + "()";
        }
        if (from instanceof PrimitiveType fp && fp.getType() != p.getType() && widens(fp, p)) {
            if (fp.getType() == PrimitiveType.Primitive.CHAR) return wrapPostfix(e, s) + ".code" + (p.getType() == PrimitiveType.Primitive.INT ? "" : ".to" + primitive(p) + "()");
            return wrapPostfix(e, s) + ".to" + primitive(p) + "()";
        }
        return s;
    }

    private static boolean widens(PrimitiveType from, PrimitiveType to) {
        int f = rank(from.getType());
        int t = rank(to.getType());
        return f >= 0 && t >= 0 && t > f;
    }

    private static int rank(PrimitiveType.Primitive p) {
        switch (p) {
            case BYTE:
                return 1;
            case SHORT:
            case CHAR:
                return 2;
            case INT:
                return 3;
            case LONG:
                return 4;
            case FLOAT:
                return 5;
            case DOUBLE:
                return 6;
            default:
                return -1;
        }
    }

    private String arrayInitializer(ArrayInitializerExpr arr, Type target) {
        Type component = target instanceof ArrayType a ? a.getComponentType() : null;
        StringBuilder sb = new StringBuilder();
        if (component instanceof PrimitiveType p) {
            sb.append(p.asString()).append("ArrayOf(");
        } else if (component != null) {
            sb.append("arrayOf<").append(typeArg(component)).append(">(");
        } else {
            sb.append("arrayOf(");
        }
        for (int i = 0; i < arr.getValues().size(); i++) {
            if (i > 0) sb.append(", ");
            Expression v = arr.getValues().get(i);
            if (v instanceof ArrayInitializerExpr inner) sb.append(arrayInitializer(inner, component));
            else sb.append(component != null ? adapt(v, component) : expr(v));
        }
        return sb.append(')').toString();
    }

    private void ifStatement(IfStmt i, String prefix) throws ConversionException {
        line(prefix + "if (" + expr(i.getCondition()) + ") {");
        indent++;
        block(i.getThenStmt());
        indent--;
        if (i.getElseStmt().isPresent()) {
            Statement e = i.getElseStmt().get();
            if (e instanceof IfStmt elseIf) {
                elseIfChain(elseIf);
                return;
            }
            line("} else {");
            indent++;
            block(e);
            indent--;
        }
        line("}");
    }

    private void elseIfChain(IfStmt i) throws ConversionException {
        comment(i);
        line("} else if (" + expr(i.getCondition()) + ") {");
        indent++;
        block(i.getThenStmt());
        indent--;
        if (i.getElseStmt().isPresent()) {
            Statement e = i.getElseStmt().get();
            if (e instanceof IfStmt elseIf) {
                elseIfChain(elseIf);
                return;
            }
            line("} else {");
            indent++;
            block(e);
            indent--;
        }
        line("}");
    }

    private void loop(String head, Statement body, String javaLabel, String kotlinLabel) throws ConversionException {
        Frame f = new Frame(true, javaLabel, null, null);
        frames.push(f);
        line((kotlinLabel != null ? kotlinLabel + "@ " : "") + head + " {");
        indent++;
        block(body);
        indent--;
        line("}");
        frames.pop();
    }

    private void forEach(ForEachStmt f, String label) throws ConversionException {
        VariableDeclarator v = f.getVariable().getVariables().get(0);
        push();
        declare(v.getNameAsString(), v.getType(), false);
        loop("for (" + id(v.getNameAsString()) + " in " + expr(f.getIterable()) + ")", f.getBody(), label, label);
        pop();
    }

    private void forStatement(ForStmt f, String label) throws ConversionException {
        push();
        String range = rangeFor(f);
        if (range != null) {
            VariableDeclarator v = ((VariableDeclarationExpr) f.getInitialization().get(0)).getVariables().get(0);
            declare(v.getNameAsString(), v.getType(), false);
            loop("for (" + id(v.getNameAsString()) + " in " + range + ")", f.getBody(), label, label);
            pop();
            return;
        }
        /* general for: init; while (cond) { body; update } */
        for (Expression init : f.getInitialization()) expressionStatement(init);
        String cond = f.getCompare().map(this::expr).orElse("true");
        boolean continues = hasOwnContinue(f.getBody(), label);
        String loopLabel = label != null ? label : (continues && hasOwnBreak(f.getBody()) ? "loop" + (++labelCounter) : null);
        Frame frame = new Frame(true, label, null, null);
        if (continues) {
            /* continue has to run the update: the body goes in do { } while (false), where continue ends it */
            frame.breakAs = "break@" + loopLabel;
            frame.continueAs = "continue";
        }
        frames.push(frame);
        line((loopLabel != null ? loopLabel + "@ " : "") + "while (" + cond + ") {");
        indent++;
        if (continues) {
            line("do {");
            indent++;
            block(f.getBody());
            indent--;
            line("} while (false)");
        } else {
            block(f.getBody());
        }
        for (Expression u : f.getUpdate()) expressionStatement(u);
        indent--;
        line("}");
        frames.pop();
        pop();
    }

    /** for (int i = a; i < b; i++) → a until b (and the like), when the body leaves i alone. */
    private String rangeFor(ForStmt f) {
        if (f.getInitialization().size() != 1 || !(f.getInitialization().get(0) instanceof VariableDeclarationExpr v)) return null;
        if (v.getVariables().size() != 1) return null;
        VariableDeclarator d = v.getVariables().get(0);
        if (!(d.getType() instanceof PrimitiveType pt) || !d.getInitializer().isPresent()) return null;
        if (pt.getType() != PrimitiveType.Primitive.INT && pt.getType() != PrimitiveType.Primitive.LONG) return null;
        String name = d.getNameAsString();
        if (!f.getCompare().isPresent() || !(f.getCompare().get() instanceof BinaryExpr cmp)) return null;
        if (!(cmp.getLeft() instanceof NameExpr left) || !left.getNameAsString().equals(name)) return null;
        if (f.getUpdate().size() != 1) return null;
        if (isAssigned(f.getBody(), name)) return null;
        Expression bound = cmp.getRight();
        if (!isStableBound(bound, name)) return null;
        Expression u = f.getUpdate().get(0);
        long step;
        if (u instanceof UnaryExpr un && targetName(un.getExpression()).equals(name)) {
            step = (un.getOperator() == UnaryExpr.Operator.POSTFIX_INCREMENT || un.getOperator() == UnaryExpr.Operator.PREFIX_INCREMENT) ? 1 : -1;
        } else if (u instanceof AssignExpr a && targetName(a.getTarget()).equals(name) && a.getValue() instanceof IntegerLiteralExpr lit
                && (a.getOperator() == AssignExpr.Operator.PLUS || a.getOperator() == AssignExpr.Operator.MINUS)) {
            step = Long.parseLong(lit.getValue().replace("_", ""));
            if (step <= 0) return null;
            if (a.getOperator() == AssignExpr.Operator.MINUS) step = -step;
        } else {
            return null;
        }
        String from = expr(d.getInitializer().get());
        String to = operand(bound);
        String range;
        BinaryExpr.Operator op = cmp.getOperator();
        if (step > 0 && op == BinaryExpr.Operator.LESS) range = from + " until " + to;
        else if (step > 0 && op == BinaryExpr.Operator.LESS_EQUALS) range = from + ".." + to;
        else if (step < 0 && op == BinaryExpr.Operator.GREATER_EQUALS) range = from + " downTo " + to;
        else if (step < 0 && op == BinaryExpr.Operator.GREATER) {
            range = from + " downTo " + (bound instanceof IntegerLiteralExpr lit && lit.asNumber() instanceof Integer n ? String.valueOf(n + 1) : operand(bound) + " + 1");
        }
        else return null;
        if (Math.abs(step) != 1) range += " step " + Math.abs(step);
        return range;
    }

    private static boolean isStableBound(Expression e, String loopVar) {
        if (e instanceof IntegerLiteralExpr || e instanceof LongLiteralExpr) return true;
        if (e instanceof NameExpr n) return !n.getNameAsString().equals(loopVar);
        if (e instanceof FieldAccessExpr f) return f.getNameAsString().equals("length") && (f.getScope() instanceof NameExpr || f.getScope() instanceof ThisExpr || f.getScope() instanceof FieldAccessExpr);
        if (e instanceof MethodCallExpr m) return m.getArguments().isEmpty() && (m.getNameAsString().equals("size") || m.getNameAsString().equals("length") || m.getNameAsString().equals("getChildCount") || m.getNameAsString().equals("getCount")) && m.getScope().isPresent() && m.getScope().get() instanceof NameExpr;
        if (e instanceof BinaryExpr b) return (b.getOperator() == BinaryExpr.Operator.MINUS || b.getOperator() == BinaryExpr.Operator.PLUS) && isStableBound(b.getLeft(), loopVar) && isStableBound(b.getRight(), loopVar);
        return false;
    }

    /** Is there a continue (unlabelled, or with {@code label}) that belongs to this loop? */
    private static boolean hasOwnContinue(Statement body, String label) {
        boolean[] found = {false};
        visitOwn(body, n -> {
            if (n instanceof ContinueStmt c && (!c.getLabel().isPresent() || c.getLabel().get().asString().equals(label))) found[0] = true;
        }, true);
        return found[0];
    }

    private static boolean hasOwnBreak(Statement body) {
        boolean[] found = {false};
        visitOwn(body, n -> {
            if (n instanceof BreakStmt b && !b.getLabel().isPresent()) found[0] = true;
        }, false);
        return found[0];
    }

    /** Walks {@code root} without entering nested loops (and switches, unless {@code intoSwitch}), lambdas or classes. */
    private static void visitOwn(Node root, java.util.function.Consumer<Node> visitor, boolean intoSwitch) {
        visitor.accept(root);
        for (Node child : root.getChildNodes()) {
            if (child instanceof WhileStmt || child instanceof DoStmt || child instanceof ForStmt || child instanceof ForEachStmt
                    || child instanceof LambdaExpr || child instanceof ObjectCreationExpr || child instanceof LocalClassDeclarationStmt) {
                if (child instanceof ObjectCreationExpr) continue;
                continue;
            }
            if (!intoSwitch && (child instanceof SwitchStmt || child instanceof SwitchExpr)) continue;
            visitOwn(child, visitor, intoSwitch);
        }
    }

    private String breakText(String label) {
        if (label == null) {
            for (Frame f : frames) {
                if (f.loop) return f.breakAs != null ? f.breakAs : "break";
                if (f.breakAs != null) {
                    f.switchBreakUsed = true;
                    return f.breakAs;
                }
            }
            return "break";
        }
        for (Frame f : frames) {
            if (label.equals(f.javaLabel)) {
                if (!f.loop) return "return@" + label;
                return "break@" + label;
            }
        }
        return "break@" + label;
    }

    private String continueText(String label) {
        if (label == null) {
            for (Frame f : frames) {
                if (f.loop) return f.continueAs != null ? f.continueAs : "continue";
            }
            return "continue";
        }
        return "continue@" + label;
    }

    private void returnStatement(ReturnStmt r) {
        String label = lambdaLabel != null ? "@" + lambdaLabel : "";
        if (!r.getExpression().isPresent()) {
            line("return" + label);
            return;
        }
        Expression e = r.getExpression().get();
        String value = returnType != null && lambdaLabel == null ? adapt(e, returnType) : expr(e);
        if (returnType != null && lambdaLabel == null && !returnNullable && !isPrimitive(returnType) && isNullableRef(e)) value += "!!";
        line("return" + label + " " + value);
    }

    private void labeled(LabeledStmt l) throws ConversionException {
        String label = l.getLabel().asString();
        Statement s = l.getStatement();
        if (s instanceof ForStmt f) {
            forStatement(f, label);
        } else if (s instanceof ForEachStmt f) {
            forEach(f, label);
        } else if (s instanceof WhileStmt w) {
            loop("while (" + expr(w.getCondition()) + ")", w.getBody(), label, label);
        } else if (s instanceof DoStmt d) {
            Frame f = new Frame(true, label, null, null);
            frames.push(f);
            line(label + "@ do {");
            indent++;
            block(d.getBody());
            indent--;
            frames.pop();
            line("} while (" + expr(d.getCondition()) + ")");
        } else {
            /* a labelled block: break label → return@label from run */
            Frame f = new Frame(false, label, null, null);
            frames.push(f);
            line("run " + label + "@{");
            indent++;
            block(s);
            indent--;
            line("}");
            frames.pop();
        }
    }

    private void tryStatement(TryStmt t) throws ConversionException {
        boolean hasHandlers = !t.getCatchClauses().isEmpty() || t.getFinallyBlock().isPresent();
        if (hasHandlers) {
            line("try {");
            indent++;
        }
        int opened = 0;
        push();
        for (Expression r : t.getResources()) {
            if (r instanceof VariableDeclarationExpr v) {
                VariableDeclarator d = v.getVariables().get(0);
                line(operand(d.getInitializer().get()) + ".use { " + id(d.getNameAsString()) + " ->");
                declare(d.getNameAsString(), d.getType(), false);
            } else {
                line(operand(r) + ".use {");
            }
            indent++;
            opened++;
        }
        if (!hasHandlers && opened == 0) {
            line("run {");
            indent++;
            opened++;
        }
        block(t.getTryBlock());
        for (int i = 0; i < opened; i++) {
            indent--;
            line("}");
        }
        pop();
        if (!hasHandlers) return;
        indent--;
        for (CatchClause c : t.getCatchClauses()) {
            Parameter p = c.getParameter();
            List<Type> types = new ArrayList<>();
            if (p.getType() instanceof UnionType u) types.addAll(u.getElements());
            else types.add(p.getType());
            for (Type ct : types) {
                line("} catch (" + id(p.getNameAsString()) + ": " + type(ct, false) + ") {");
                indent++;
                push();
                declare(p.getNameAsString(), ct, false);
                block(c.getBody());
                pop();
                indent--;
            }
        }
        if (t.getFinallyBlock().isPresent()) {
            line("} finally {");
            indent++;
            block(t.getFinallyBlock().get());
            indent--;
        }
        line("}");
    }

    // ------------------------------------------------------------------ switch → when

    private void switchStatement(Expression selector, NodeList<SwitchEntry> entries, String unused) throws ConversionException {
        /* groups of labels with their statements; fall-through copies the following statements */
        List<List<Expression>> labels = new ArrayList<>();
        List<List<Statement>> bodies = new ArrayList<>();
        List<Expression> pending = new ArrayList<>();
        boolean pendingDefault = false;
        List<Boolean> isDefault = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            SwitchEntry e = entries.get(i);
            pending.addAll(e.getLabels());
            if (e.getLabels().isEmpty()) pendingDefault = true;
            NodeList<Statement> stmts = e.getStatements();
            if (stmts.isEmpty() && i < entries.size() - 1 && e.getType() == SwitchEntry.Type.STATEMENT_GROUP) continue;
            List<Statement> body = new ArrayList<>(stmts);
            /* fall through into the next groups until something leaves */
            int j = i;
            while (e.getType() == SwitchEntry.Type.STATEMENT_GROUP && !endsAbruptly(body) && j + 1 < entries.size()) {
                j++;
                body.addAll(entries.get(j).getStatements());
            }
            labels.add(new ArrayList<>(pending));
            bodies.add(body);
            isDefault.add(pendingDefault);
            pending.clear();
            pendingDefault = false;
        }
        /* a trailing break just ends the case */
        boolean midBreak = false;
        for (List<Statement> body : bodies) {
            if (!body.isEmpty() && body.get(body.size() - 1) instanceof BreakStmt b && !b.getLabel().isPresent()) body.remove(body.size() - 1);
            for (Statement s : body) if (hasOwnBreak(s)) midBreak = true;
        }
        String label = null;
        Frame frame = new Frame(false, null, null, null);
        if (midBreak) {
            label = "sw" + (++labelCounter);
            frame.breakAs = "return@" + label;
            line("run " + label + "@{");
            indent++;
        }
        int elseAt = isDefault.indexOf(Boolean.TRUE);
        if (elseAt >= 0 && elseAt < labels.size() - 1) {
            /* no fall-through between when branches: the else branch can go last */
            labels.add(labels.remove(elseAt));
            bodies.add(bodies.remove(elseAt));
            isDefault.add(isDefault.remove(elseAt));
        }
        frames.push(frame);
        line("when (" + whenSelector(selector, labels) + ") {");
        indent++;
        for (int i = 0; i < labels.size(); i++) {
            String cond;
            if (isDefault.get(i)) {
                cond = "else";
            } else {
                List<String> l = new ArrayList<>();
                for (Expression e : labels.get(i)) l.add(caseLabel(e, selector));
                cond = String.join(", ", l);
            }
            List<Statement> body = bodies.get(i);
            if (body.isEmpty()) {
                line(cond + " -> {}");
                continue;
            }
            line(cond + " -> {");
            indent++;
            push();
            for (Statement s : body) {
                if (s instanceof BlockStmt b) blockContent(b);
                else statement(s);
            }
            pop();
            indent--;
            line("}");
        }
        boolean hasElse = isDefault.contains(Boolean.TRUE);
        if (!hasElse) line("else -> {}");
        indent--;
        line("}");
        frames.pop();
        if (midBreak) {
            indent--;
            line("}");
        }
    }

    /** Kotlin compares a Byte / Short / Char selector only with values of that type: Java's int labels need Int. */
    private String whenSelector(Expression selector, List<List<Expression>> labels) {
        Type t = typeOf(selector);
        if (!(t instanceof PrimitiveType p)) return expr(selector);
        boolean intLabels = false;
        for (List<Expression> l : labels) for (Expression e : l) if (!(e instanceof CharLiteralExpr)) intLabels = true;
        switch (p.getType()) {
            case BYTE:
            case SHORT:
                return operandForCall(selector) + ".toInt()";
            case CHAR:
                return intLabels ? operandForCall(selector) + ".code" : expr(selector);
            default:
                return expr(selector);
        }
    }

    private String caseLabel(Expression e, Expression selector) {
        if (e instanceof CharLiteralExpr) {
            Type t = typeOf(selector);
            if (t instanceof PrimitiveType p && p.getType() != PrimitiveType.Primitive.CHAR) return expr(e) + ".code";
        }
        if (e instanceof NameExpr n && !isLocal(n.getNameAsString())) {
            /* enum constant: Kotlin needs it qualified */
            Type t = typeOf(selector);
            if (t instanceof ClassOrInterfaceType c && lookupType(n.getNameAsString()) == null) return typeArg(c) + "." + id(n.getNameAsString());
        }
        return expr(e);
    }

    private static boolean endsAbruptly(List<Statement> body) {
        if (body.isEmpty()) return false;
        Statement last = body.get(body.size() - 1);
        while (last instanceof BlockStmt b && !b.getStatements().isEmpty()) last = b.getStatements().get(b.getStatements().size() - 1);
        return last instanceof BreakStmt || last instanceof ReturnStmt || last instanceof ThrowStmt || last instanceof ContinueStmt
                || last instanceof YieldStmt;
    }

    // ================================================================== expressions

    /** Arguments of a call to {@code key} ("name" / "&lt;init&gt;:Class"): a nullable value passed to a project method
     * whose parameter is T gets !! (Java would pass null and fail later; Kotlin needs it said). */
    private String argsFor(String key, NodeList<Expression> args) {
        return argsFor(null, key, args);
    }

    private String argsFor(String owner, String key, NodeList<Expression> args) {
        String arity = key + "/" + args.size();
        if (owner != null && project.declared.containsKey(owner + "." + arity)) {
            if (project.hasNullableParams(owner + "." + arity)) return args(args);
            return bangArgs(arity, args);
        }
        if (!project.declared.containsKey(arity) && !key.startsWith("<init>:")) return args(args);
        if (key.startsWith("<init>:") && !project.extended.contains(key.substring(7)) && !projectClass(key.substring(7))) return args(args);
        if (project.hasNullableParams(arity)) return args(args);
        return bangArgs(arity, args);
    }

    private String bangArgs(String arity, NodeList<Expression> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            Expression a = args.get(i);
            sb.append(expr(a));
            if (isNullableRef(a) && !project.nullArgs.contains(arity + "/" + i)) sb.append("!!");
        }
        return sb.toString();
    }

    private boolean projectClass(String simpleName) {
        return project.classes.contains(simpleName);
    }

    private String args(NodeList<Expression> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(expr(args.get(i)));
        }
        return sb.toString();
    }

    /** An expression as the operand of an operator / receiver of a call: in parentheses unless it is simple. */
    private String operand(Expression e) {
        String s = expr(e);
        if (isSimple(e)) return s;
        return "(" + s + ")";
    }

    private static boolean isSimple(Expression e) {
        return e instanceof NameExpr || e instanceof FieldAccessExpr || e instanceof MethodCallExpr || e instanceof ArrayAccessExpr
                || e instanceof ThisExpr || e instanceof SuperExpr || e instanceof StringLiteralExpr || e instanceof CharLiteralExpr
                || e instanceof BooleanLiteralExpr || e instanceof NullLiteralExpr || e instanceof EnclosedExpr || e instanceof ClassExpr
                || (e instanceof IntegerLiteralExpr i && !i.getValue().startsWith("-")) || e instanceof LongLiteralExpr
                || (e instanceof DoubleLiteralExpr) || e instanceof ObjectCreationExpr && !((ObjectCreationExpr) e).getAnonymousClassBody().isPresent()
                || e instanceof ArrayCreationExpr;
    }

    private String wrapPostfix(Expression e, String s) {
        if (isSimple(e) && !(e instanceof IntegerLiteralExpr) && !(e instanceof DoubleLiteralExpr) && !(e instanceof LongLiteralExpr)) return s;
        if (s.startsWith("(") && s.endsWith(")") && balanced(s)) return s;
        return "(" + s + ")";
    }

    private static boolean balanced(String s) {
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0 && i < s.length() - 1) return false;
            }
        }
        return depth == 0;
    }

    /** A receiver that may be null in Kotlin: name!! */
    private String receiver(Expression scope) {
        String s = operandForCall(scope);
        if (isNullableRef(scope)) return s + "!!";
        return s;
    }

    private String operandForCall(Expression e) {
        String s = expr(e);
        if (e instanceof IntegerLiteralExpr || e instanceof DoubleLiteralExpr || e instanceof LongLiteralExpr) return "(" + s + ")";
        if (isSimple(e)) return s;
        return "(" + s + ")";
    }

    private boolean isNullableRef(Expression e) {
        while (e instanceof EnclosedExpr en) e = en.getInner();
        if (e instanceof NameExpr n) return isNullableName(n.getNameAsString());
        if (e instanceof FieldAccessExpr f) return isNullableField(f);
        return false;
    }

    /** this.x, Outer.this.x or obj.x where obj is of a class being written, and x is a nullable field of it. */
    private boolean isNullableField(FieldAccessExpr f) {
        Expression scope = f.getScope();
        String owner = null;
        if (scope instanceof ThisExpr t) {
            if (!t.getTypeName().isPresent()) return type != null && type.nullableFields.contains(f.getNameAsString());
            owner = simple(t.getTypeName().get().asString());
        } else if (scope instanceof NameExpr n && isLocalOrField(n.getNameAsString())) {
            Type st = lookupType(n.getNameAsString());
            if (st instanceof ClassOrInterfaceType c) owner = c.getNameAsString();
        } else if (scope instanceof NameExpr n) {
            owner = n.getNameAsString(); // static field Class.x
        }
        else if (scope instanceof FieldAccessExpr || scope instanceof MethodCallExpr || scope instanceof EnclosedExpr || scope instanceof CastExpr) {
            Type st = typeOf(scope);
            if (st instanceof ClassOrInterfaceType c) owner = c.getNameAsString();
        }
        if (owner == null) return false;
        for (TypeCtx t = type; t != null; t = t.outer) {
            if (t.name.equals(owner) && t.fields.containsKey(f.getNameAsString())) return t.nullableFields.contains(f.getNameAsString());
        }
        return project.isNullableField(owner, f.getNameAsString());
    }

    private boolean isLocalOrField(String name) {
        return lookupType(name) != null;
    }

    private String derefTarget(Expression target) {
        return expr(target);
    }

    private String expr(Expression e) {
        if (e instanceof NameExpr n) return id(n.getNameAsString());
        if (e instanceof StringLiteralExpr s) return "\"" + escape(s.getValue()) + "\"";
        if (e instanceof TextBlockLiteralExpr tb) return "\"\"\"" + tb.getValue().replace("$", "\\${'$'}") + "\"\"\"";
        if (e instanceof CharLiteralExpr c) return "'" + escape(c.getValue()) + "'";
        if (e instanceof IntegerLiteralExpr i) return intLiteral(i.getValue());
        if (e instanceof LongLiteralExpr l) return longLiteral(l.getValue());
        if (e instanceof DoubleLiteralExpr d) return doubleLiteral(d.getValue());
        if (e instanceof BooleanLiteralExpr b) return String.valueOf(b.getValue());
        if (e instanceof NullLiteralExpr) return "null";
        if (e instanceof EnclosedExpr en) {
            String inner = expr(en.getInner());
            return inner.startsWith("(") && inner.endsWith(")") && balanced(inner) ? inner : "(" + inner + ")";
        }
        if (e instanceof ThisExpr t) return t.getTypeName().isPresent() ? "this@" + id(simple(t.getTypeName().get().asString())) : "this";
        if (e instanceof SuperExpr s) {
            if (!s.getTypeName().isPresent()) return "super";
            String n = simple(s.getTypeName().get().asString());
            if (project.interfaces.contains(n) || KNOWN_INTERFACES.contains(n)) return "super<" + id(n) + ">";
            return "super@" + id(n);
        }
        if (e instanceof FieldAccessExpr f) return fieldAccess(f);
        if (e instanceof MethodCallExpr m) return methodCall(m);
        if (e instanceof ObjectCreationExpr o) return objectCreation(o);
        if (e instanceof ArrayCreationExpr a) return arrayCreation(a);
        if (e instanceof ArrayInitializerExpr a) return arrayInitializer(a, null);
        if (e instanceof ArrayAccessExpr a) return receiver(a.getName()) + "[" + expr(a.getIndex()) + "]";
        if (e instanceof AssignExpr a) return assignmentExpression(a);
        if (e instanceof BinaryExpr b) return binary(b);
        if (e instanceof UnaryExpr u) return unary(u);
        if (e instanceof ConditionalExpr c) return "if (" + expr(c.getCondition()) + ") " + expr(c.getThenExpr()) + " else " + expr(c.getElseExpr());
        if (e instanceof CastExpr c) return cast(c);
        if (e instanceof InstanceOfExpr i) return operand(i.getExpression()) + " is " + instanceType(i.getType());
        if (e instanceof ClassExpr c) return classLiteral(c.getType());
        if (e instanceof LambdaExpr l) return lambda(l);
        if (e instanceof MethodReferenceExpr m) return methodReference(m);
        if (e instanceof TypeExpr t) return typeArg(t.getType());
        if (e instanceof VariableDeclarationExpr v) {
            VariableDeclarator d = v.getVariables().get(0);
            return id(d.getNameAsString());
        }
        if (e instanceof SwitchExpr sw) return switchExpression(sw);
        if (e instanceof AnnotationExpr a) return annotation(a);
        throw new IllegalStateException("unsupported expression " + e.getClass().getSimpleName());
    }

    private String instanceType(Type t) {
        if (t instanceof ClassOrInterfaceType c) {
            String s = classType(c, true);
            if (c.getTypeArguments().isPresent() && !c.getTypeArguments().get().isEmpty()) {
                return s.substring(0, s.indexOf('<')) + starArgs(c.getTypeArguments().get().size());
            }
            return s.replace("<Any?>", "<*>").replace("<Any?, Any?>", "<*, *>");
        }
        return type(t, false);
    }

    private static String starArgs(int n) {
        StringBuilder sb = new StringBuilder("<");
        for (int i = 0; i < n; i++) sb.append(i > 0 ? ", *" : "*");
        return sb.append('>').toString();
    }

    private String classLiteral(Type t) {
        if (t instanceof PrimitiveType p) return primitive(p) + "::class.javaPrimitiveType";
        if (t instanceof VoidType) return "Void.TYPE";
        String name;
        if (t instanceof ClassOrInterfaceType c) {
            String mapped = MAPPED_TYPES.get(c.getNameWithScope());
            name = mapped != null ? mapped.replace("Mutable", "").replace("Map.Entry", "Map.Entry") : qualified(c.getNameWithScope());
        } else {
            name = type(t, false);
        }
        return inAnnotation ? name + "::class" : name + "::class.java";
    }

    private String fieldAccess(FieldAccessExpr f) {
        String name = f.getNameAsString();
        Expression scope = f.getScope();
        if (name.equals("length")) {
            Type t = typeOf(scope);
            if (t == null || t instanceof ArrayType) return receiver(scope) + ".size";
        }
        if (scope instanceof ThisExpr t && !t.getTypeName().isPresent()) return "this." + id(name);
        String scopeText = scope.toString();
        String box = BOXES.get(scopeText);
        if (box != null && !isLocalOrField(scopeText)) {
            if (box.equals("Boolean") && name.equals("TRUE")) return "true";
            if (box.equals("Boolean") && name.equals("FALSE")) return "false";
            if (name.equals("TYPE")) return "java.lang." + box + ".TYPE";
        }
        return receiver(scope) + "." + id(name);
    }

    private String methodCall(MethodCallExpr m) {
        String name = m.getNameAsString();
        Optional<Expression> scopeOpt = m.getScope();
        NodeList<Expression> a = m.getArguments();
        String typeArgs = "";
        if (m.getTypeArguments().isPresent() && !m.getTypeArguments().get().isEmpty()) {
            List<String> ta = new ArrayList<>();
            for (Type t : m.getTypeArguments().get()) ta.add(typeArg(t));
            typeArgs = "<" + String.join(", ", ta) + ">";
        }
        if (scopeOpt.isPresent()) {
            Expression scope = scopeOpt.get();
            String scopeText = scope.toString();
            /* Kotlin's own null-check helpers in decompiled Kotlin */
            if (scopeText.equals("Intrinsics") || scopeText.equals("kotlin.jvm.internal.Intrinsics")) {
                if (name.equals("areEqual") && a.size() == 2) return operand(a.get(0)) + " == " + operand(a.get(1));
                if (name.equals("checkNotNull") && a.size() >= 1) return operand(a.get(0)) + "!!";
                if (name.startsWith("checkNotNull") && a.size() >= 1) return expr(a.get(0));
                if (name.equals("stringPlus") && a.size() == 2) return operand(a.get(0)) + " + " + operand(a.get(1));
            }
            String boxedType = BOXES.get(scopeText);
            if (boxedType != null && !isLocalOrField(scopeText)) {
                String mapped = boxStatic(boxedType, scopeText, name, a);
                if (mapped != null) return mapped;
            }
            if (scopeText.equals("String") || scopeText.equals("java.lang.String")) {
                if (name.equals("valueOf") && a.size() == 1) {
                    Type t = typeOf(a.get(0));
                    if (t instanceof ArrayType) return "String(" + expr(a.get(0)) + ")";
                    return operandForCall(a.get(0)) + ".toString()";
                }
                if (name.equals("format")) return "String.format(" + args(a) + ")";
                return "java.lang.String." + id(name) + typeArgs + "(" + args(a) + ")";
            }
            Type st = typeOf(scope);
            String sn = simpleName(st);
            boolean isString = scope instanceof StringLiteralExpr || (sn != null && STRING_TYPES.contains(sn));
            boolean isCharSeq = isString || (sn != null && CHAR_SEQUENCES.contains(sn));
            String recv = receiver(scope);
            if (a.isEmpty()) {
                switch (name) {
                    case "intValue":
                        return recv + ".toInt()";
                    case "longValue":
                        return recv + ".toLong()";
                    case "floatValue":
                        return recv + ".toFloat()";
                    case "doubleValue":
                        return recv + ".toDouble()";
                    case "shortValue":
                        return recv + ".toShort()";
                    case "byteValue":
                        return recv + ".toByte()";
                    case "booleanValue":
                        return "(" + expr(scope) + " as Boolean)";
                    case "charValue":
                        return "(" + expr(scope) + " as Char)";
                    case "ordinal":
                        return recv + ".ordinal";
                    case "name":
                        if (sn != null && project.enums.contains(sn)) return recv + ".name";
                        break;
                    case "keySet":
                        if (isStaticScope(scope)) break;
                        return recv + ".keys";
                    case "entrySet":
                        if (isStaticScope(scope)) break;
                        return recv + ".entries";
                    case "values":
                        if (isStaticScope(scope)) break;
                        if (st == null || (sn != null && COLLECTIONS.contains(sn))) return recv + ".values";
                        break;
                    case "getKey":
                    case "getValue":
                        if (sn != null && (sn.equals("Entry") || sn.equals("Map.Entry"))) return recv + (name.equals("getKey") ? ".key" : ".value");
                        break;
                    case "getMessage":
                    case "getCause":
                    case "getLocalizedMessage":
                    case "getStackTrace":
                        if (sn != null && (sn.endsWith("Exception") || sn.endsWith("Error") || sn.equals("Throwable"))) {
                            return recv + "." + Character.toLowerCase(name.charAt(3)) + name.substring(4);
                        }
                        break;
                    case "toLowerCase":
                        if (st == null || isString) return recv + ".lowercase()";
                        break;
                    case "toUpperCase":
                        if (st == null || isString) return recv + ".uppercase()";
                        break;
                    case "isEmpty":
                        break;
                    case "getClass":
                        return recv + ".javaClass";
                    case "length":
                        if (isCharSeq) return recv + ".length";
                        break;
                    case "size":
                        if (st == null || (sn != null && COLLECTIONS.contains(sn))) return recv + ".size";
                        break;
                    case "getBytes":
                        if (isString) return recv + ".toByteArray()";
                        break;
                    case "intern":
                        if (isString) return "(" + recv + " as java.lang.String).intern()";
                        break;
                    default:
                        break;
                }
            }
            if (isCharSeq && name.equals("charAt") && a.size() == 1) return recv + "[" + expr(a.get(0)) + "]";
            if ((isString || st == null) && a.size() == 1 && (name.equals("toLowerCase") || name.equals("toUpperCase"))
                    && !(a.get(0) instanceof StringLiteralExpr)) {
                return recv + (name.equals("toLowerCase") ? ".lowercase(" : ".uppercase(") + expr(a.get(0)) + ")";
            }
            if ((isString || st == null) && (name.equals("indexOf") || name.equals("lastIndexOf")) && !a.isEmpty()
                    && a.get(0) instanceof IntegerLiteralExpr lit) {
                int code = Integer.decode(lit.getValue().replace("_", ""));
                String ch = code >= 32 && code < 127 && code != '\'' && code != '\\' && code != '$' ? "'" + (char) code + "'"
                        : String.format(Locale.US, "'\\u%04x'", code);
                StringBuilder sb = new StringBuilder(recv).append('.').append(name).append('(').append(ch);
                for (int i = 1; i < a.size(); i++) sb.append(", ").append(expr(a.get(i)));
                return sb.append(')').toString();
            }
            if (isString) {
                switch (name) {
                    case "split":
                        if (a.size() == 1) return recv + ".split(" + operandForCall(a.get(0)) + ".toRegex()).toTypedArray()";
                        if (a.size() == 2) return recv + ".split(" + operandForCall(a.get(0)) + ".toRegex(), " + expr(a.get(1)) + ").toTypedArray()";
                        break;
                    case "replaceAll":
                        if (a.size() == 2) return recv + ".replace(" + operandForCall(a.get(0)) + ".toRegex(), " + expr(a.get(1)) + ")";
                        break;
                    case "replaceFirst":
                        if (a.size() == 2) return recv + ".replaceFirst(" + operandForCall(a.get(0)) + ".toRegex(), " + expr(a.get(1)) + ")";
                        break;
                    case "matches":
                        if (a.size() == 1) return recv + ".matches(" + operandForCall(a.get(0)) + ".toRegex())";
                        break;
                    case "equalsIgnoreCase":
                        if (a.size() == 1) return recv + ".equals(" + expr(a.get(0)) + ", ignoreCase = true)";
                        break;
                    case "getBytes":
                        if (a.size() == 1) return recv + ".toByteArray(" + expr(a.get(0)) + ")";
                        break;
                    case "concat":
                        if (a.size() == 1) return recv + " + " + operand(a.get(0));
                        break;
                    case "getChars":
                        if (a.size() == 4) return "(" + recv + " as java.lang.String).getChars(" + args(a) + ")";
                        break;
                    case "compareToIgnoreCase":
                        if (a.size() == 1) return recv + ".compareTo(" + expr(a.get(0)) + ", ignoreCase = true)";
                        break;
                    default:
                        break;
                }
            }
            if (typeArgs.isEmpty() && a.size() == 1 && name.equals("findViewById")) {
                boolean underCast = m.getParentNode().orElse(null) instanceof CastExpr;
                String base = scope instanceof SuperExpr || scope instanceof ThisExpr ? expr(scope) : recv;
                return base + ".findViewById<android.view.View>(" + args(a) + ")" + (underCast ? "" : "!!");
            }
            if (scope instanceof SuperExpr || scope instanceof ThisExpr) return expr(scope) + "." + id(name) + typeArgs + "(" + argsFor(name, a) + ")";
            String owner = sn;
            if (owner == null && isStaticScope(scope)) owner = simple(scope.toString());
            return recv + "." + id(name) + typeArgs + "(" + argsFor(owner, name, a) + ")";
        }
        if (name.equals("getClass") && a.isEmpty()) return "javaClass";
        if (typeArgs.isEmpty() && a.size() == 1 && (name.equals("findViewById") || name.equals("requireViewById"))
                && !type.methodNames.contains(name)) {
            boolean underCast = m.getParentNode().orElse(null) instanceof CastExpr;
            return name + "<android.view.View>(" + args(a) + ")" + (underCast || name.startsWith("require") ? "" : "!!");
        }
        return id(name) + typeArgs + "(" + argsFor(type != null && type.methodNames.contains(name) ? type.name : null, name, a) + ")";
    }

    private static final Map<String, String> BOXES = new HashMap<>();

    static {
        for (String n : new String[]{"Integer", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Character"}) {
            BOXES.put(n, n);
            BOXES.put("java.lang." + n, n);
        }
    }

    /** Static members of the box classes: Kotlin's Int / Long… have other ones. */
    private String boxStatic(String box, String scopeText, String name, NodeList<Expression> a) {
        String kt = box.equals("Integer") ? "Int" : box.equals("Character") ? "Char" : box;
        if (name.equals("valueOf") && a.size() == 1) {
            Type t = typeOf(a.get(0));
            if (t instanceof ClassOrInterfaceType c && STRING_TYPES.contains(c.getNameWithScope())) {
                return box.equals("Character") ? "java.lang.Character.valueOf(" + expr(a.get(0)) + ")"
                        : operandForCall(a.get(0)) + ".to" + kt + "()";
            }
            if (a.get(0) instanceof StringLiteralExpr) return operandForCall(a.get(0)) + ".to" + kt + "()";
            return adapt(a.get(0), primitiveOf(box));
        }
        if ((name.equals("isNaN") || name.equals("isInfinite")) && a.size() == 1 && (box.equals("Float") || box.equals("Double"))) {
            return operandForCall(a.get(0)) + "." + name + "()";
        }
        if (name.equals("compare") && a.size() == 2 && !box.equals("Character") && !box.equals("Boolean")) {
            return operandForCall(a.get(0)) + ".compareTo(" + expr(a.get(1)) + ")";
        }
        if (box.equals("Integer") || box.equals("Character")) return null; // java.lang.Integer / Character resolve in Kotlin
        return "java.lang." + box + "." + id(name) + "(" + args(a) + ")";
    }

    private static PrimitiveType primitiveOf(String box) {
        switch (box) {
            case "Long":
                return PrimitiveType.longType();
            case "Short":
                return PrimitiveType.shortType();
            case "Byte":
                return PrimitiveType.byteType();
            case "Float":
                return PrimitiveType.floatType();
            case "Double":
                return PrimitiveType.doubleType();
            case "Boolean":
                return PrimitiveType.booleanType();
            case "Character":
                return PrimitiveType.charType();
            default:
                return PrimitiveType.intType();
        }
    }

    /** Class.member: a type name, not a variable. */
    private boolean isStaticScope(Expression scope) {
        if (scope instanceof NameExpr n) {
            String s = n.getNameAsString();
            return !isLocalOrField(s) && !s.isEmpty() && Character.isUpperCase(s.charAt(0));
        }
        if (scope instanceof FieldAccessExpr f) {
            String s = f.getNameAsString();
            return !s.isEmpty() && Character.isUpperCase(s.charAt(0)) && typeOf(scope) == null;
        }
        return false;
    }

    private String objectCreation(ObjectCreationExpr o) {
        ClassOrInterfaceType t = o.getType();
        String scope = o.getScope().map(s -> receiver(s) + ".").orElse("");
        if (o.getAnonymousClassBody().isPresent()) {
            String n = t.getNameAsString();
            String full = t.getNameWithScope();
            boolean isInterface = (project.interfaces.contains(n) || KNOWN_INTERFACES.contains(full)
                    || KNOWN_INTERFACES.contains(n) || n.endsWith("Listener") || n.endsWith("Callback") || n.endsWith("Watcher")
                    || n.endsWith("Handler") && !n.equals("Handler"));
            String superType = typeArg(t) + (isInterface ? "" : "(" + args(o.getArguments()) + ")");
            return anonymousObject(superType, o.getAnonymousClassBody().get());
        }
        String typeText;
        String full = t.getNameWithScope();
        String mapped = MAPPED_TYPES.get(full);
        if (t.getTypeArguments().isPresent() && t.getTypeArguments().get().isEmpty()) {
            typeText = mapped != null ? mapped : qualified(full);
        } else if (t.getTypeArguments().isPresent()) {
            typeText = typeArg(t);
        } else {
            typeText = mapped != null ? mapped : qualified(full);
            String raw = RAW_ARGS.get(typeText);
            Node parent = o.getParentNode().orElse(null);
            boolean typedTarget = parent instanceof VariableDeclarator vd && vd.getType() instanceof ClassOrInterfaceType ct
                    && ct.getTypeArguments().isPresent();
            if (raw != null && !typeText.equals("Class") && !typedTarget) typeText += raw;
        }
        if (full.equals("String") && o.getArguments().isEmpty()) return "\"\"";
        return scope + typeText + "(" + argsFor("<init>:" + t.getNameAsString(), o.getArguments()) + ")";
    }

    private String anonymousObject(String superType, NodeList<BodyDeclaration<?>> body) {
        /* the members are written into a separate buffer at the current indentation */
        int mark = out.length();
        int savedIndent = indent;
        TypeCtx savedType = type;
        TypeCtx ctx = new TypeCtx("", type, false, false, false);
        type = ctx;
        collectFields(ctx, body);
        indent = savedIndent + 1;
        try {
            members(body, ctx, null);
        } catch (ConversionException ex) {
            throw new IllegalStateException(ex.getMessage());
        }
        String inner = out.substring(mark);
        out.setLength(mark);
        indent = savedIndent;
        type = savedType;
        StringBuilder sb = new StringBuilder("object : ").append(superType).append(" {\n").append(inner);
        for (int i = 0; i < indent; i++) sb.append("    ");
        return sb.append('}').toString();
    }

    private String arrayCreation(ArrayCreationExpr a) {
        Type element = a.getElementType();
        if (a.getInitializer().isPresent()) {
            Type t = element;
            for (int i = 0; i < a.getLevels().size(); i++) t = new ArrayType(t);
            return arrayInitializer(a.getInitializer().get(), t);
        }
        List<Expression> dims = new ArrayList<>();
        int levels = a.getLevels().size();
        for (int i = 0; i < levels; i++) {
            Optional<Expression> d = a.getLevels().get(i).getDimension();
            if (d.isPresent()) dims.add(d.get());
        }
        return arrayOfDims(element, dims, 0, levels);
    }

    private String arrayOfDims(Type element, List<Expression> dims, int level, int levels) {
        int remaining = levels - level;
        Type inner = element;
        for (int i = 1; i < remaining; i++) inner = new ArrayType(inner);
        if (level >= dims.size()) return "null";
        String size = expr(dims.get(level));
        if (remaining == 1) {
            if (element instanceof PrimitiveType p) return PRIMITIVE_ARRAYS.get(p.asString()) + "(" + size + ")";
            return "arrayOfNulls<" + typeArg(element) + ">(" + size + ")";
        }
        if (level + 1 < dims.size()) return "Array(" + size + ") { " + arrayOfDims(element, dims, level + 1, levels) + " }";
        return "arrayOfNulls<" + type(inner, false) + ">(" + size + ")";
    }

    private String assignment(AssignExpr a) {
        String target = expr(a.getTarget());
        Type tt = typeOf(a.getTarget());
        String op;
        switch (a.getOperator()) {
            case ASSIGN:
                if (a.getValue() instanceof ArrayInitializerExpr arr) return target + " = " + arrayInitializer(arr, tt);
                if (a.getValue() instanceof AssignExpr chained) {
                    /* a = b = c */
                    String inner = assignmentExpression(chained);
                    return target + " = " + inner;
                }
                String value = tt != null ? adapt(a.getValue(), tt) : expr(a.getValue());
                if (isNullableRef(a.getValue()) && !isNullableRef(a.getTarget()) && tt != null && !isPrimitive(tt)
                        && !(a.getTarget() instanceof ArrayAccessExpr)) {
                    value += "!!";
                }
                return target + " = " + value;
            case PLUS:
                op = "+=";
                break;
            case MINUS:
                op = "-=";
                break;
            case MULTIPLY:
                op = "*=";
                break;
            case DIVIDE:
                op = "/=";
                break;
            case REMAINDER:
                op = "%=";
                break;
            default:
                return target + " = " + operand(a.getTarget()) + " " + infix(a.getOperator()) + " " + operand(a.getValue());
        }
        return target + " " + op + " " + expr(a.getValue());
    }

    private static String infix(AssignExpr.Operator op) {
        switch (op) {
            case BINARY_AND:
                return "and";
            case BINARY_OR:
                return "or";
            case XOR:
                return "xor";
            case LEFT_SHIFT:
                return "shl";
            case SIGNED_RIGHT_SHIFT:
                return "shr";
            default:
                return "ushr";
        }
    }

    /** An assignment used as a value (Kotlin assignments aren't expressions). */
    private String assignmentExpression(AssignExpr a) {
        String target = expr(a.getTarget());
        if (a.getOperator() == AssignExpr.Operator.ASSIGN) {
            String value = a.getValue() instanceof AssignExpr inner ? assignmentExpression(inner) : expr(a.getValue());
            return "(" + value + ").also { " + target + " = it }";
        }
        return "run { " + assignment(a) + "; " + target + " }";
    }

    private static int precedence(BinaryExpr.Operator op) {
        switch (op) {
            case OR:
                return 1;
            case AND:
                return 2;
            case BINARY_OR:
                return 3;
            case XOR:
                return 4;
            case BINARY_AND:
                return 5;
            case EQUALS:
            case NOT_EQUALS:
                return 6;
            case LESS:
            case GREATER:
            case LESS_EQUALS:
            case GREATER_EQUALS:
                return 7;
            case LEFT_SHIFT:
            case SIGNED_RIGHT_SHIFT:
            case UNSIGNED_RIGHT_SHIFT:
                return 8;
            case PLUS:
            case MINUS:
                return 9;
            default:
                return 10;
        }
    }

    private static boolean isBitwise(BinaryExpr.Operator op) {
        switch (op) {
            case BINARY_OR:
            case BINARY_AND:
            case XOR:
            case LEFT_SHIFT:
            case SIGNED_RIGHT_SHIFT:
            case UNSIGNED_RIGHT_SHIFT:
                return true;
            default:
                return false;
        }
    }

    private static String kotlinOp(BinaryExpr.Operator op) {
        switch (op) {
            case OR:
                return "||";
            case AND:
                return "&&";
            case BINARY_OR:
                return "or";
            case BINARY_AND:
                return "and";
            case XOR:
                return "xor";
            case EQUALS:
                return "==";
            case NOT_EQUALS:
                return "!=";
            case LESS:
                return "<";
            case GREATER:
                return ">";
            case LESS_EQUALS:
                return "<=";
            case GREATER_EQUALS:
                return ">=";
            case LEFT_SHIFT:
                return "shl";
            case SIGNED_RIGHT_SHIFT:
                return "shr";
            case UNSIGNED_RIGHT_SHIFT:
                return "ushr";
            case PLUS:
                return "+";
            case MINUS:
                return "-";
            case MULTIPLY:
                return "*";
            case DIVIDE:
                return "/";
            default:
                return "%";
        }
    }

    private String binary(BinaryExpr b) {
        BinaryExpr.Operator op = b.getOperator();
        if (op == BinaryExpr.Operator.PLUS && isStringConcat(b)) return template(b);
        /* reference comparison of objects stays a comparison (== in Kotlin calls equals, fine for decompiled code) */
        String left = binaryOperand(b.getLeft(), op, false);
        String right = binaryOperand(b.getRight(), op, true);
        if (precedence(op) >= 9 || isBitwise(op)) {
            /* Java promotes char to int in arithmetic; Kotlin's Char + Int is a Char, and Int + Char doesn't exist */
            boolean lc = isCharTyped(b.getLeft());
            boolean rc = isCharTyped(b.getRight());
            if (lc && !(rc && op == BinaryExpr.Operator.MINUS)) left = wrapPostfix(b.getLeft(), left) + ".code";
            if (rc && !(lc && op == BinaryExpr.Operator.MINUS)) right = wrapPostfix(b.getRight(), right) + ".code";
        }
        /* Kotlin doesn't compare Char with Int */
        if ((op == BinaryExpr.Operator.EQUALS || op == BinaryExpr.Operator.NOT_EQUALS || precedence(op) == 7)) {
            boolean leftChar = isCharTyped(b.getLeft());
            boolean rightChar = isCharTyped(b.getRight());
            if (leftChar && b.getRight() instanceof IntegerLiteralExpr) left = left + ".code";
            else if (rightChar && b.getLeft() instanceof IntegerLiteralExpr) right = right + ".code";
            else if (b.getRight() instanceof IntegerLiteralExpr || isNegativeInt(b.getRight())) right = literalAs(b.getRight(), typeOf(b.getLeft()), right);
            else if (b.getLeft() instanceof IntegerLiteralExpr || isNegativeInt(b.getLeft())) left = literalAs(b.getLeft(), typeOf(b.getRight()), left);
        }
        return left + " " + kotlinOp(op) + " " + right;
    }

    private static boolean isNegativeInt(Expression e) {
        return e instanceof UnaryExpr u && u.getOperator() == UnaryExpr.Operator.MINUS && u.getExpression() instanceof IntegerLiteralExpr;
    }

    /** An int literal compared with a Long / Float / Double: Kotlin's == needs the same type. */
    private String literalAs(Expression literal, Type other, String text) {
        if (!(other instanceof PrimitiveType p)) return text;
        switch (p.getType()) {
            case LONG:
            case FLOAT:
            case DOUBLE:
                return adapt(literal, p);
            default:
                return text;
        }
    }

    private boolean isCharTyped(Expression e) {
        if (e instanceof CharLiteralExpr) return true;
        Type t = typeOf(e);
        return t instanceof PrimitiveType p && p.getType() == PrimitiveType.Primitive.CHAR;
    }

    private String binaryOperand(Expression e, BinaryExpr.Operator parent, boolean right) {
        Expression inner = e;
        String s = expr(e);
        if (inner instanceof BinaryExpr child) {
            BinaryExpr.Operator op = child.getOperator();
            if (child.getOperator() == BinaryExpr.Operator.PLUS && isStringConcat(child)) return s;
            boolean wrap;
            if (isBitwise(parent) || isBitwise(op)) wrap = true;
            else if (precedence(op) < precedence(parent)) wrap = true;
            else if (precedence(op) == precedence(parent)) wrap = right;
            else wrap = false;
            return wrap ? "(" + s + ")" : s;
        }
        if (inner instanceof ConditionalExpr || inner instanceof AssignExpr || inner instanceof LambdaExpr
                || inner instanceof InstanceOfExpr || inner instanceof CastExpr && !isPrimitive(((CastExpr) inner).getType())) {
            return "(" + s + ")";
        }
        return s;
    }

    private static boolean isStringConcat(BinaryExpr b) {
        if (b.getOperator() != BinaryExpr.Operator.PLUS) return false;
        Expression l = b.getLeft();
        Expression r = b.getRight();
        if (l instanceof StringLiteralExpr || r instanceof StringLiteralExpr) return true;
        if (l instanceof BinaryExpr lb && isStringConcat(lb)) return true;
        return false;
    }

    /** "a" + b + "c" → "a${b}c" (only from the first string on: 1 + 2 + "x" is "3x" in Java). */
    private String template(BinaryExpr b) {
        List<Expression> parts = new ArrayList<>();
        flattenPlus(b, parts);
        int first = -1;
        for (int i = 0; i < parts.size(); i++) {
            if (parts.get(i) instanceof StringLiteralExpr) {
                first = i;
                break;
            }
        }
        StringBuilder sb = new StringBuilder("\"");
        if (first > 1) {
            List<String> prefix = new ArrayList<>();
            for (int i = 0; i < first; i++) prefix.add(binaryOperand(parts.get(i), BinaryExpr.Operator.PLUS, i > 0));
            sb.append("${").append(String.join(" + ", prefix)).append('}');
        } else if (first == 1) {
            sb.append(templatePart(parts.get(0)));
        }
        for (int i = Math.max(first, 0); i < parts.size(); i++) {
            Expression p = parts.get(i);
            if (p instanceof StringLiteralExpr s) sb.append(escape(s.getValue()));
            else if (p instanceof CharLiteralExpr c) sb.append(escape(c.getValue()).replace("\\'", "'").replace("\"", "\\\""));
            else sb.append(templatePart(p));
        }
        return sb.append('"').toString();
    }

    private String templatePart(Expression p) {
        if (p instanceof CharLiteralExpr c) {
            String v = escape(c.getValue());
            return v.equals("\\'") ? "'" : v.equals("\"") ? "\\\"" : v;
        }
        String s = expr(p);
        if (p instanceof NameExpr n && !n.getNameAsString().contains("$") && !KOTLIN_KEYWORDS.contains(n.getNameAsString())) {
            return "$" + s;
        }
        return "${" + s + "}";
    }

    private static void flattenPlus(Expression e, List<Expression> parts) {
        if (e instanceof BinaryExpr b && b.getOperator() == BinaryExpr.Operator.PLUS && isStringConcat(b)) {
            flattenPlus(b.getLeft(), parts);
            parts.add(b.getRight());
        } else if (e instanceof BinaryExpr b && b.getOperator() == BinaryExpr.Operator.PLUS && parts.isEmpty()) {
            /* numeric prefix of a concatenation */
            parts.add(e);
        } else {
            parts.add(e);
        }
    }

    private String unary(UnaryExpr u) {
        Expression e = u.getExpression();
        switch (u.getOperator()) {
            case LOGICAL_COMPLEMENT:
                return "!" + operand(e);
            case MINUS:
                if (e instanceof UnaryExpr inner && (inner.getOperator() == UnaryExpr.Operator.MINUS || inner.getOperator() == UnaryExpr.Operator.PREFIX_DECREMENT)) {
                    return "-(" + expr(e) + ")";
                }
                return "-" + operand(e);
            case PLUS:
                return "+" + operand(e);
            case BITWISE_COMPLEMENT:
                return operandForCall(e) + ".inv()";
            case PREFIX_INCREMENT:
                return "++" + expr(e);
            case PREFIX_DECREMENT:
                return "--" + expr(e);
            case POSTFIX_INCREMENT:
                return expr(e) + "++";
            default:
                return expr(e) + "--";
        }
    }

    private String cast(CastExpr c) {
        Type t = c.getType();
        Expression e = c.getExpression();
        if (t instanceof PrimitiveType p) {
            Type from = typeOf(e);
            String recv = operandForCall(e);
            if (from instanceof PrimitiveType fp) {
                if (fp.getType() == p.getType()) return expr(e);
                if (fp.getType() == PrimitiveType.Primitive.CHAR) {
                    return p.getType() == PrimitiveType.Primitive.INT ? recv + ".code" : recv + ".code.to" + primitive(p) + "()";
                }
                if (p.getType() == PrimitiveType.Primitive.CHAR && fp.getType() != PrimitiveType.Primitive.INT) {
                    return recv + ".toInt().toChar()";
                }
            }
            if (e instanceof CharLiteralExpr) return p.getType() == PrimitiveType.Primitive.INT ? recv + ".code" : recv + ".code.to" + primitive(p) + "()";
            if (p.getType() == PrimitiveType.Primitive.BOOLEAN) return "(" + expr(e) + " as Boolean)";
            if (from == null && !(e instanceof IntegerLiteralExpr) && !(e instanceof LongLiteralExpr) && !(e instanceof DoubleLiteralExpr)
                    && !(e instanceof BinaryExpr) && !(e instanceof UnaryExpr) && looksLikeObject(e)) {
                /* unboxing cast of an Object: (int) obj → obj as Int */
                return "(" + expr(e) + " as " + primitive(p) + ")";
            }
            return recv + ".to" + primitive(p) + "()";
        }
        String target = t instanceof ClassOrInterfaceType ct && boxed(ct) ? classType(ct, true) : type(t, false);
        return "(" + operand(e) + " as " + target + ")";
    }

    /** A value whose static type is probably a reference (a call of get / getValue / next…). */
    private boolean looksLikeObject(Expression e) {
        if (e instanceof MethodCallExpr m) {
            String n = m.getNameAsString();
            return n.equals("get") || n.equals("getValue") || n.equals("next") || n.equals("invoke") || n.equals("getKey")
                    || n.equals("poll") || n.equals("peek") || n.equals("pop") || n.equals("remove") || n.equals("getTag")
                    || n.equals("getAnimatedValue") || n.equals("call") || n.equals("readObject") || n.equals("getObject");
        }
        if (e instanceof NameExpr n) {
            Type t = lookupType(n.getNameAsString());
            return t instanceof ClassOrInterfaceType;
        }
        return false;
    }

    private String lambda(LambdaExpr l) {
        List<String> params = new ArrayList<>();
        Scope saved = scope;
        push();
        for (Parameter p : l.getParameters()) {
            if (p.getType() instanceof UnknownType) params.add(id(p.getNameAsString()));
            else params.add(id(p.getNameAsString()) + ": " + type(p.getType(), false));
            declare(p.getNameAsString(), p.getType() instanceof UnknownType ? null : p.getType(), false);
        }
        String head = params.isEmpty() ? "{" : "{ " + String.join(", ", params) + " ->";
        String result;
        Statement body = l.getBody();
        if (body instanceof ExpressionStmt es) {
            Expression e = es.getExpression();
            String inner = e instanceof AssignExpr a ? assignment(a) : expr(e);
            result = head + " " + inner + " }";
        } else {
            BlockStmt b = (BlockStmt) body;
            /* the last return becomes the lambda's value; other returns need a label */
            NodeList<Statement> stmts = b.getStatements();
            boolean otherReturns = false;
            for (int i = 0; i < stmts.size(); i++) {
                boolean last = i == stmts.size() - 1;
                Statement s = stmts.get(i);
                if (last && s instanceof ReturnStmt) continue;
                if (containsOwnReturn(s)) otherReturns = true;
            }
            String label = otherReturns ? "lambda" + (++labelCounter) : null;
            int mark = out.length();
            int savedIndent = indent;
            String savedLabel = lambdaLabel;
            Type savedReturn = returnType;
            Deque<Frame> savedFrames = frames;
            frames = new ArrayDeque<>();
            lambdaLabel = label;
            returnType = null;
            indent = savedIndent + 1;
            try {
                orphans(b);
                for (int i = 0; i < stmts.size(); i++) {
                    Statement s = stmts.get(i);
                    if (i == stmts.size() - 1 && s instanceof ReturnStmt r) {
                        comment(r);
                        if (r.getExpression().isPresent()) line(expr(r.getExpression().get()));
                    } else {
                        statement(s);
                    }
                }
            } catch (ConversionException ex) {
                throw new IllegalStateException(ex.getMessage());
            }
            String inner = out.substring(mark);
            out.setLength(mark);
            indent = savedIndent;
            lambdaLabel = savedLabel;
            returnType = savedReturn;
            frames = savedFrames;
            StringBuilder sb = new StringBuilder(label != null ? label + "@" : "").append(head).append('\n').append(inner);
            for (int i = 0; i < indent; i++) sb.append("    ");
            result = sb.append('}').toString();
        }
        scope = saved;
        return result;
    }

    private static boolean containsOwnReturn(Node n) {
        boolean[] found = {false};
        visitOwnReturns(n, found);
        return found[0];
    }

    private static void visitOwnReturns(Node n, boolean[] found) {
        if (n instanceof ReturnStmt) {
            found[0] = true;
            return;
        }
        for (Node c : n.getChildNodes()) {
            if (c instanceof LambdaExpr || c instanceof ObjectCreationExpr && ((ObjectCreationExpr) c).getAnonymousClassBody().isPresent()
                    || c instanceof LocalClassDeclarationStmt) {
                continue;
            }
            visitOwnReturns(c, found);
        }
    }

    private String methodReference(MethodReferenceExpr m) {
        Expression scope = m.getScope();
        String id = m.getIdentifier();
        String recv;
        if (scope instanceof TypeExpr t) recv = typeArg(t.getType()).replaceAll("<.*>", "");
        else recv = expr(scope);
        if (id.equals("new")) {
            if (scope instanceof TypeExpr t && t.getType() instanceof ArrayType a) {
                Type comp = a.getComponentType();
                if (comp instanceof PrimitiveType p) return "{ n -> " + PRIMITIVE_ARRAYS.get(p.asString()) + "(n) }";
                return "{ n -> arrayOfNulls<" + typeArg(comp) + ">(n) }";
            }
            return "::" + recv;
        }
        return recv + "::" + id(id);
    }

    private String switchExpression(SwitchExpr sw) {
        StringBuilder sb = new StringBuilder("when (").append(expr(sw.getSelector())).append(") {\n");
        boolean hasElse = false;
        for (SwitchEntry e : sw.getEntries()) {
            for (int i = 0; i <= indent; i++) sb.append("    ");
            String cond;
            if (e.getLabels().isEmpty()) {
                cond = "else";
                hasElse = true;
            } else {
                List<String> l = new ArrayList<>();
                for (Expression x : e.getLabels()) l.add(caseLabel(x, sw.getSelector()));
                cond = String.join(", ", l);
            }
            NodeList<Statement> stmts = e.getStatements();
            if (stmts.size() == 1 && stmts.get(0) instanceof ExpressionStmt es) {
                sb.append(cond).append(" -> ").append(expr(es.getExpression())).append('\n');
            } else if (stmts.size() == 1 && stmts.get(0) instanceof ThrowStmt t) {
                sb.append(cond).append(" -> throw ").append(expr(t.getExpression())).append('\n');
            } else {
                /* block with yield: run { …; value } */
                int mark = out.length();
                int savedIndent = indent;
                indent = savedIndent + 2;
                try {
                    for (Statement s : stmts) {
                        if (s instanceof BlockStmt b) blockContent(b);
                        else statement(s);
                    }
                } catch (ConversionException ex) {
                    throw new IllegalStateException(ex.getMessage());
                }
                String inner = out.substring(mark);
                out.setLength(mark);
                indent = savedIndent;
                sb.append(cond).append(" -> {\n").append(inner);
                for (int i = 0; i <= indent; i++) sb.append("    ");
                sb.append("}\n");
            }
        }
        if (!hasElse) {
            for (int i = 0; i <= indent; i++) sb.append("    ");
            sb.append("else -> throw IllegalStateException()\n");
        }
        for (int i = 0; i < indent; i++) sb.append("    ");
        return sb.append('}').toString();
    }

    // ================================================================== types of expressions

    /** The Java type of an expression when it is easy to tell (variables, fields, literals, a few calls), else null. */
    private Type typeOf(Expression e) {
        while (e instanceof EnclosedExpr en) e = en.getInner();
        if (e instanceof NameExpr n) return lookupType(n.getNameAsString());
        if (e instanceof StringLiteralExpr) return new ClassOrInterfaceType(null, "String");
        if (e instanceof CharLiteralExpr) return PrimitiveType.charType();
        if (e instanceof IntegerLiteralExpr) return PrimitiveType.intType();
        if (e instanceof LongLiteralExpr) return PrimitiveType.longType();
        if (e instanceof BooleanLiteralExpr) return PrimitiveType.booleanType();
        if (e instanceof DoubleLiteralExpr d) {
            String v = d.getValue();
            return v.endsWith("f") || v.endsWith("F") ? PrimitiveType.floatType() : PrimitiveType.doubleType();
        }
        if (e instanceof FieldAccessExpr f) {
            if (f.getScope() instanceof ThisExpr t && !t.getTypeName().isPresent() && type != null) {
                Type own = type.fields.get(f.getNameAsString());
                return own != null ? own : project.memberType(type.name, f.getNameAsString());
            }
            Type st = f.getScope() instanceof NameExpr n && !isLocalOrField(n.getNameAsString())
                    ? new ClassOrInterfaceType(null, n.getNameAsString()) : typeOf(f.getScope());
            if (st instanceof ClassOrInterfaceType c) {
                Type ft = project.memberType(c.getNameAsString(), f.getNameAsString());
                if (ft != null) return ft;
            }
            if (f.getNameAsString().equals("length") && st instanceof ArrayType) return PrimitiveType.intType();
            return null;
        }
        if (e instanceof ArrayAccessExpr a) {
            Type t = typeOf(a.getName());
            return t instanceof ArrayType at ? at.getComponentType() : null;
        }
        if (e instanceof CastExpr c) return c.getType();
        if (e instanceof ObjectCreationExpr o) return o.getType();
        if (e instanceof MethodCallExpr m) {
            String key = m.getNameAsString() + "/" + m.getArguments().size();
            Type owner = !m.getScope().isPresent() ? (type != null ? new ClassOrInterfaceType(null, type.name) : null)
                    : m.getScope().get() instanceof NameExpr n && !isLocalOrField(n.getNameAsString())
                    ? new ClassOrInterfaceType(null, n.getNameAsString()) : typeOf(m.getScope().get());
            if (owner instanceof ClassOrInterfaceType c) {
                Type rt = project.memberType(c.getNameAsString(), key);
                if (rt != null && !(rt instanceof VoidType)) return rt;
            }
            switch (m.getNameAsString()) {
                case "toString":
                case "substring":
                case "trim":
                case "toLowerCase":
                case "toUpperCase":
                case "concat":
                    return m.getArguments().size() <= 2 && !m.getNameAsString().equals("toString") || m.getArguments().isEmpty()
                            ? new ClassOrInterfaceType(null, "String") : null;
                case "length":
                case "size":
                case "indexOf":
                case "lastIndexOf":
                case "ordinal":
                case "hashCode":
                    return PrimitiveType.intType();
                case "charAt":
                    return PrimitiveType.charType();
                case "equals":
                case "isEmpty":
                case "contains":
                case "startsWith":
                case "endsWith":
                    return PrimitiveType.booleanType();
                default:
                    return null;
            }
        }
        if (e instanceof BinaryExpr b) {
            switch (b.getOperator()) {
                case EQUALS:
                case NOT_EQUALS:
                case LESS:
                case GREATER:
                case LESS_EQUALS:
                case GREATER_EQUALS:
                case AND:
                case OR:
                    return PrimitiveType.booleanType();
                case PLUS:
                    if (isStringConcat(b)) return new ClassOrInterfaceType(null, "String");
                    return numericResult(typeOf(b.getLeft()), typeOf(b.getRight()));
                case MINUS:
                case MULTIPLY:
                case DIVIDE:
                case REMAINDER:
                case BINARY_AND:
                case BINARY_OR:
                case XOR:
                    return numericResult(typeOf(b.getLeft()), typeOf(b.getRight()));
                default:
                    return typeOf(b.getLeft());
            }
        }
        if (e instanceof UnaryExpr u) {
            if (u.getOperator() == UnaryExpr.Operator.LOGICAL_COMPLEMENT) return PrimitiveType.booleanType();
            return typeOf(u.getExpression());
        }
        if (e instanceof ArrayCreationExpr a) {
            Type t = a.getElementType();
            for (int i = 0; i < a.getLevels().size(); i++) t = new ArrayType(t);
            return t;
        }
        return null;
    }

    private static Type numericResult(Type a, Type b) {
        if (!(a instanceof PrimitiveType pa) || !(b instanceof PrimitiveType pb)) return null;
        int r = Math.max(Math.max(rank(pa.getType()), rank(pb.getType())), 3);
        switch (r) {
            case 4:
                return PrimitiveType.longType();
            case 5:
                return PrimitiveType.floatType();
            case 6:
                return PrimitiveType.doubleType();
            default:
                return PrimitiveType.intType();
        }
    }
}
