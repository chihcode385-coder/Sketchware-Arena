package pro.sketchware.debugger.jdwp;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.debugger.jdwp.JdwpConnection.JdwpException;
import pro.sketchware.debugger.jdwp.JdwpConnection.Reader;
import pro.sketchware.debugger.jdwp.JdwpConnection.Writer;

/**
 * A small Java debugger on top of JDWP: line breakpoints (also in classes that load later and in their inner /
 * anonymous classes), stopping on uncaught exceptions, pause / resume / step over / into / out, the call stack,
 * local variables and object fields, and changing values.
 * <p>
 * Everything runs on one worker thread ({@link #post}); the getters can be read from any thread.
 * No Android classes, so it can be tested against a desktop JVM.
 */
public final class JdwpDebugger {

    public enum State {RUNNING, PAUSED, DISCONNECTED}

    public interface Listener {
        /** Running / paused / disconnected, or where it is paused, changed (worker thread). */
        void onStateChanged(JdwpDebugger debugger);

        /** Which breakpoints are verified (have code loaded in the app) changed (worker thread). */
        void onBreakpointsChanged(JdwpDebugger debugger);

        /** A line for the debugger's console (worker thread). */
        void onMessage(JdwpDebugger debugger, String message);
    }

    public static final class Location {
        public final byte typeTag;
        public final long classId;
        public final long methodId;
        public final long index;

        public Location(byte typeTag, long classId, long methodId, long index) {
            this.typeTag = typeTag;
            this.classId = classId;
            this.methodId = methodId;
            this.index = index;
        }
    }

    public static final class Value {
        public final byte tag;
        public final long raw;

        public Value(byte tag, long raw) {
            this.tag = tag;
            this.raw = raw;
        }

        public boolean isObject() {
            return tag == 'L' || tag == 's' || tag == '[' || tag == 't' || tag == 'g' || tag == 'l' || tag == 'c';
        }

        public boolean isNull() {
            return isObject() && raw == 0;
        }
    }

    public static final class Frame {
        public final int depth;
        public final long frameId;
        public final Location location;
        /** Binary name, e.g. com.my.app.MainActivity$3 */
        public final String className;
        /** e.g. com.my.app.MainActivity */
        public final String topLevelClass;
        public final String methodName;
        /** 1-based, -1 when unknown (no line info, native) */
        public final int line;
        /** e.g. com/my/app/MainActivity.java */
        public final String sourcePath;

        Frame(int depth, long frameId, Location location, String className, String methodName, int line, String sourcePath) {
            this.depth = depth;
            this.frameId = frameId;
            this.location = location;
            this.className = className;
            int dollar = className.indexOf('$');
            this.topLevelClass = dollar > 0 ? className.substring(0, dollar) : className;
            this.methodName = methodName;
            this.line = line;
            this.sourcePath = sourcePath;
        }

        public String simpleClassName() {
            int dot = className.lastIndexOf('.');
            return dot < 0 ? className : className.substring(dot + 1);
        }
    }

    public static final class Variable {
        public static final int LOCAL = 0, FIELD = 1, ELEMENT = 2, THIS = 3, EXCEPTION = 4, NOTE = 5;

        public final int kind;
        public final String name;
        /** Declared type, simple form (e.g. String, int[], ArrayList) */
        public final String type;
        public final String signature;
        public final Value value;
        public final String display;
        public final boolean expandable;
        public final int depth;
        // where it lives, for changing it
        final long frameId;
        final int slot;
        final long ownerObject;
        final long fieldId;
        final int arrayIndex;
        final boolean isFinal;

        Variable(int kind, String name, String signature, Value value, String display, boolean expandable, int depth,
                 long frameId, int slot, long ownerObject, long fieldId, int arrayIndex, boolean isFinal) {
            this.kind = kind;
            this.name = name;
            this.signature = signature;
            this.type = signature == null ? "" : simpleType(signature);
            this.value = value;
            this.display = display;
            this.expandable = expandable;
            this.depth = depth;
            this.frameId = frameId;
            this.slot = slot;
            this.ownerObject = ownerObject;
            this.fieldId = fieldId;
            this.arrayIndex = arrayIndex;
            this.isFinal = isFinal;
        }

        static Variable note(String text, int depth) {
            return new Variable(NOTE, "", null, null, text, false, depth, 0, 0, 0, 0, 0, true);
        }

        /** Primitives and strings of locals, fields and array elements can be changed. */
        public boolean isEditable() {
            if (kind != LOCAL && kind != FIELD && kind != ELEMENT) return false;
            if (kind == FIELD && isFinal) return false;
            if (signature == null || signature.isEmpty()) return false;
            char c = signature.charAt(0);
            return c != 'L' && c != '[' || signature.equals("Ljava/lang/String;");
        }
    }

    public static final class Stop {
        /** "breakpoint", "step", "exception" or "pause" */
        public final String reason;
        public final long thread;
        public final String threadName;
        /** Only for "exception" */
        public final Value exception;
        public final String exceptionText;

        Stop(String reason, long thread, String threadName, Value exception, String exceptionText) {
            this.reason = reason;
            this.thread = thread;
            this.threadName = threadName;
            this.exception = exception;
            this.exceptionText = exceptionText;
        }
    }

    // ------------------------------------------------------------------ state

    private static final String[] STEP_EXCLUDES = {"java.*", "javax.*", "sun.*", "jdk.*", "android.*", "androidx.*",
            "com.android.*", "dalvik.*", "libcore.*", "kotlin.*", "kotlinx.*", "com.google.android.material.*", "org.apache.*"};

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "JDWP-Debugger");
        t.setDaemon(true);
        return t;
    });
    private final Listener listener;
    private JdwpConnection connection;
    private volatile State state = State.RUNNING;
    private volatile Stop stop;
    private volatile List<Frame> frames = Collections.emptyList();
    private volatile String vmDescription = "";
    private volatile Set<String> verified = Collections.emptySet();

    // worker-thread state
    private boolean ready;
    private final List<Reader> queuedEvents = new ArrayList<>();
    private final Map<String, TreeSet<Integer>> wanted = new LinkedHashMap<>();
    private final Map<String, List<Integer>> prepareRequests = new HashMap<>();
    private final Map<String, Set<Long>> classesOf = new HashMap<>();
    private final Map<String, List<Integer>> installed = new HashMap<>();
    private final Set<String> verifiedNow = new HashSet<>();
    private final Map<Long, ClassInfo> classes = new HashMap<>();
    private int stepRequest = -1;
    private int exceptionRequest = -1;
    private boolean breakOnCaught;

    private static final class MethodInfo {
        long id;
        String name;
        String signature;
        int modifiers;
        long[] lineIndexes; // sorted by index
        int[] lineNumbers;
        boolean linesLoaded;
        List<VarInfo> vars;
        boolean varsAbsent;
    }

    private static final class VarInfo {
        long start;
        String name;
        String signature;
        int length;
        int slot;
    }

    private static final class FieldInfo {
        long id;
        String name;
        String signature;
        int modifiers;
    }

    private static final class ClassInfo {
        long id;
        String signature;
        List<MethodInfo> methods;
        List<FieldInfo> fields;
        String sourceFile;
        boolean sourceLoaded;
        Long superclass;
    }

    private JdwpDebugger(Listener listener) {
        this.listener = listener;
    }

    /**
     * Connects (handshake) on the calling thread. Events are held back until {@link #ready()}, so breakpoints set
     * right after connecting are in place before the app continues.
     */
    public static JdwpDebugger connect(InputStream in, OutputStream out, Closeable close, Listener listener) throws IOException {
        JdwpDebugger d = new JdwpDebugger(listener);
        d.connection = new JdwpConnection(in, out, close, new JdwpConnection.EventSink() {
            @Override
            public void onEvent(Reader data) {
                d.worker.execute(() -> d.queueEvent(data));
            }

            @Override
            public void onClosed(Throwable reason) {
                d.worker.execute(() -> d.disconnected(reason));
            }
        });
        d.connection.start();
        try {
            Reader version = d.connection.command(1, 1, d.connection.writer());
            String description = version.str();
            version.readInt();
            version.readInt();
            String vmVersion = version.str();
            String vmName = version.str();
            d.vmDescription = (vmName + " " + vmVersion).trim();
            if (d.vmDescription.isEmpty()) d.vmDescription = description;
        } catch (IOException ignored) {
        }
        return d;
    }

    public void post(Runnable task) {
        try {
            worker.execute(() -> {
                try {
                    task.run();
                } catch (Throwable t) {
                    message("⚠ " + describe(t));
                }
            });
        } catch (Exception ignored) {
            // shut down
        }
    }

    public State getState() {
        return state;
    }

    public Stop getStop() {
        return stop;
    }

    /** The call stack of the paused thread (empty while running). */
    public List<Frame> getFrames() {
        return frames;
    }

    public String getVmDescription() {
        return vmDescription;
    }

    /** "fqcn:line" of the breakpoints that have code in the app */
    public Set<String> getVerified() {
        return verified;
    }

    // ------------------------------------------------------------------ worker-thread API

    /** Lets events through (call after the initial breakpoints are set). */
    public void ready() {
        if (ready) return;
        ready = true;
        List<Reader> events = new ArrayList<>(queuedEvents);
        queuedEvents.clear();
        boolean anyStopped = false;
        for (Reader r : events) {
            if (handleEvent(r)) anyStopped = true;
        }
        if (!anyStopped && state == State.RUNNING) {
            // e.g. a JVM started with suspend=y: let it run
            try {
                connection.command(1, 9, connection.writer());
            } catch (IOException ignored) {
            }
        }
    }

    /** Uncaught exceptions always stop; caught ones only when asked. */
    public void setBreakOnExceptions(boolean caughtToo) throws IOException {
        breakOnCaught = caughtToo;
        if (exceptionRequest >= 0) clearRequest(4, exceptionRequest);
        exceptionRequest = connection.command(15, 1, connection.writer()
                .b(4).b(2).i(1)
                .b(8).type(0).bool(caughtToo).bool(true)).readInt();
    }

    /** The wanted breakpoint lines (1-based) of a class (binary top-level name); empty removes them. */
    public void setBreakpoints(String fqcn, Set<Integer> lines) throws IOException {
        TreeSet<Integer> now = new TreeSet<>(lines);
        TreeSet<Integer> before = wanted.containsKey(fqcn) ? wanted.get(fqcn) : new TreeSet<>();
        if (now.isEmpty()) wanted.remove(fqcn);
        else wanted.put(fqcn, now);
        for (Integer line : before) {
            if (!now.contains(line)) uninstall(fqcn, line);
        }
        if (!now.isEmpty() && !prepareRequests.containsKey(fqcn)) {
            List<Integer> ids = new ArrayList<>();
            for (String pattern : new String[]{fqcn, fqcn + "$*"}) {
                ids.add(connection.command(15, 1, connection.writer()
                        .b(8).b(1).i(1)
                        .b(5).str(pattern)).readInt());
            }
            prepareRequests.put(fqcn, ids);
            findLoadedClasses(fqcn);
        }
        for (Integer line : now) {
            if (!before.contains(line)) {
                Set<Long> loaded = classesOf(fqcn);
                int placed = 0;
                for (Long cls : loaded) placed += install(fqcn, line, cls);
                // Sketchware Arena: say in the Console what happened to each breakpoint
                String name = shortName(fqcn) + ":" + line;
                if (placed > 0) message("✓ Breakpoint " + name);
                else if (loaded.isEmpty()) message("… Breakpoint " + name + " — waiting for " + shortName(fqcn) + " to load");
                else message("… Breakpoint " + name + " — not in the loaded code yet: it is set when that code loads (if it never shows ✓, the line has no code: pick a line with a statement)");
            }
        }
        publishVerified();
    }

    private static String shortName(String fqcn) {
        return fqcn.substring(fqcn.lastIndexOf('.') + 1);
    }

    public void resume() throws IOException {
        if (state != State.PAUSED) return;
        clearStep();
        running();
        connection.command(1, 9, connection.writer());
    }

    public void pause() throws IOException {
        if (state != State.RUNNING) return;
        connection.command(1, 8, connection.writer());
        long main = 0;
        String mainName = "";
        Reader threads = connection.command(1, 4, connection.writer());
        int n = threads.readInt();
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) ids.add(threads.object());
        for (long t : ids) {
            String name = threadName(t);
            if (main == 0 || name.equals("main")) {
                main = t;
                mainName = name;
                if (name.equals("main")) break;
            }
        }
        paused(new Stop("pause", main, mainName, null, null));
    }

    public void stepOver() throws IOException {
        step(1);
    }

    public void stepInto() throws IOException {
        step(0);
    }

    public void stepOut() throws IOException {
        step(2);
    }

    /** Stops the app. */
    public void exit() throws IOException {
        try {
            connection.command(1, 10, connection.writer().i(0));
        } finally {
            connection.close();
        }
    }

    /** Leaves the app running without the debugger. */
    public void detach() {
        try {
            connection.command(15, 3, connection.writer());
            for (List<Integer> ids : prepareRequests.values()) for (int id : ids) clearRequest(8, id);
            if (exceptionRequest >= 0) clearRequest(4, exceptionRequest);
            clearStep();
            connection.command(1, 6, connection.writer());
        } catch (IOException ignored) {
        } finally {
            connection.close();
        }
    }

    /** Locals (and {@code this}) of a frame of the paused thread. */
    public List<Variable> variables(Frame frame) throws IOException {
        List<Variable> out = new ArrayList<>();
        Stop s = stop;
        if (s == null) return out;
        if (frame.depth == 0 && s.exception != null) {
            out.add(variable(Variable.EXCEPTION, "exception", "Ljava/lang/Throwable;", s.exception, 0, 0, 0, 0, 0, -1, true));
        }
        try {
            Value self = connection.command(16, 3, connection.writer().object(s.thread).frame(frame.frameId)).value();
            if (!self.isNull()) {
                out.add(variable(Variable.THIS, "this", classInfo(objectType(self.raw)).signature, self, 0, frame.frameId, 0, 0, 0, -1, true));
            }
        } catch (JdwpException ignored) {
            // static or native method
        }
        ClassInfo cls = classInfo(frame.location.classId);
        MethodInfo method = method(cls, frame.location.methodId);
        if (method == null) return out;
        loadVariables(cls, method);
        if (method.varsAbsent) {
            out.add(Variable.note("No variable names in this class (built without debug info).", 0));
            return out;
        }
        // the variables in scope at this point, the innermost one of each name
        Map<String, VarInfo> visible = new LinkedHashMap<>();
        for (VarInfo v : method.vars) {
            if (v.name.equals("this")) continue;
            if (frame.location.index >= v.start && frame.location.index < v.start + v.length) {
                VarInfo old = visible.get(v.name);
                if (old == null || v.start > old.start) visible.put(v.name, v);
            }
        }
        List<VarInfo> list = new ArrayList<>(visible.values());
        Collections.sort(list, (a, b) -> Integer.compare(a.slot, b.slot));
        Value[] values = new Value[list.size()];
        try {
            Writer w = connection.writer().object(s.thread).frame(frame.frameId).i(list.size());
            for (VarInfo v : list) w.i(v.slot).b(v.signature.charAt(0));
            Reader r = connection.command(16, 1, w);
            int n = r.readInt();
            for (int i = 0; i < n && i < values.length; i++) values[i] = r.value();
        } catch (JdwpException e) {
            // one of them isn't readable here: ask one by one
            for (int i = 0; i < list.size(); i++) {
                try {
                    Reader r = connection.command(16, 1, connection.writer().object(s.thread).frame(frame.frameId).i(1)
                            .i(list.get(i).slot).b(list.get(i).signature.charAt(0)));
                    r.readInt();
                    values[i] = r.value();
                } catch (JdwpException ignored) {
                }
            }
        }
        for (int i = 0; i < list.size(); i++) {
            if (values[i] == null) continue;
            VarInfo v = list.get(i);
            out.add(variable(Variable.LOCAL, v.name, v.signature, values[i], 0, frame.frameId, v.slot, 0, 0, -1, false));
        }
        return out;
    }

    /** Fields of an object / elements of an array / items of a list. */
    public List<Variable> children(Variable parent) throws IOException {
        List<Variable> out = new ArrayList<>();
        if (parent.value == null || parent.value.isNull()) return out;
        int depth = parent.depth + 1;
        long object = parent.value.raw;
        try {
            if (parent.value.tag == '[') {
                int length = connection.command(13, 1, connection.writer().object(object)).readInt();
                int count = Math.min(length, 100);
                String elementSig = elementSignature(classInfo(objectType(object)).signature);
                List<Value> values = arrayValues(object, 0, count);
                for (int i = 0; i < values.size(); i++) {
                    out.add(variable(Variable.ELEMENT, "[" + i + "]", elementSig, values.get(i), depth, 0, 0, object, 0, i, false));
                }
                if (length > count) out.add(Variable.note("… " + (length - count) + " more", depth));
                return out;
            }
            long type = objectType(object);
            String sig = classInfo(type).signature;
            if (sig.equals("Ljava/util/ArrayList;") || sig.equals("Ljava/util/Vector;")) {
                Map<String, Value> f = fieldValues(object, type, "size", "elementCount", "elementData");
                Value data = f.get("elementData");
                Value size = f.containsKey("size") ? f.get("size") : f.get("elementCount");
                if (data != null && size != null && !data.isNull()) {
                    int count = (int) Math.min(size.raw, 100);
                    List<Value> values = arrayValues(data.raw, 0, count);
                    for (int i = 0; i < values.size(); i++) {
                        out.add(variable(Variable.ELEMENT, "[" + i + "]", "Ljava/lang/Object;", values.get(i), depth, 0, 0, data.raw, 0, i, false));
                    }
                    if (size.raw > count) out.add(Variable.note("… " + (size.raw - count) + " more", depth));
                    return out;
                }
            }
            // all instance fields, the class's own first
            int shown = 0;
            for (long t = type; t != 0 && shown < 300; t = superclass(t)) {
                ClassInfo c = classInfo(t);
                if (c.signature.equals("Ljava/lang/Object;")) break;
                List<FieldInfo> fields = new ArrayList<>();
                for (FieldInfo fi : fields(c)) {
                    if ((fi.modifiers & 0x0008) != 0 || fi.name.startsWith("shadow$")) continue;
                    fields.add(fi);
                }
                if (fields.isEmpty()) continue;
                Writer w = connection.writer().object(object).i(fields.size());
                for (FieldInfo fi : fields) w.field(fi.id);
                Reader r = connection.command(9, 2, w);
                int n = r.readInt();
                for (int i = 0; i < n; i++) {
                    FieldInfo fi = fields.get(i);
                    out.add(variable(Variable.FIELD, fi.name, fi.signature, r.value(), depth, 0, 0, object, fi.id, -1,
                            (fi.modifiers & 0x0010) != 0));
                    shown++;
                }
            }
        } catch (JdwpException e) {
            out.add(Variable.note(e.errorCode == JdwpConnection.ERROR_INVALID_OBJECT ? "(object no longer exists)" : describe(e), depth));
        }
        return out;
    }

    /** Changes a local / field / element; returns the new variable (same place), or throws with a message. */
    public Variable setValue(Variable v, String text) throws IOException {
        if (!v.isEditable()) throw new IOException("This value can't be changed");
        Stop s = stop;
        if (s == null) throw new IOException("Not paused");
        char sig = v.signature.charAt(0);
        String t = text.trim();
        byte tag;
        long raw;
        try {
            switch (sig) {
                case 'Z':
                    if (!t.equals("true") && !t.equals("false")) throw new NumberFormatException();
                    tag = 'Z';
                    raw = t.equals("true") ? 1 : 0;
                    break;
                case 'B':
                    tag = 'B';
                    raw = Byte.parseByte(t);
                    break;
                case 'S':
                    tag = 'S';
                    raw = Short.parseShort(t);
                    break;
                case 'C':
                    String ch = t.length() >= 3 && t.startsWith("'") && t.endsWith("'") ? t.substring(1, t.length() - 1) : t;
                    if (ch.length() != 1) throw new NumberFormatException();
                    tag = 'C';
                    raw = ch.charAt(0);
                    break;
                case 'I':
                    tag = 'I';
                    raw = Integer.parseInt(t);
                    break;
                case 'J':
                    tag = 'J';
                    raw = Long.parseLong(t.endsWith("L") || t.endsWith("l") ? t.substring(0, t.length() - 1) : t);
                    break;
                case 'F':
                    tag = 'F';
                    raw = Float.floatToIntBits(Float.parseFloat(t));
                    break;
                case 'D':
                    tag = 'D';
                    raw = Double.doubleToLongBits(Double.parseDouble(t));
                    break;
                default:
                    tag = 's';
                    if (t.equals("null")) {
                        raw = 0;
                    } else {
                        String str = text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")
                                ? unescape(text.substring(1, text.length() - 1)) : text;
                        raw = connection.command(1, 11, connection.writer().str(str)).object();
                    }
            }
        } catch (NumberFormatException e) {
            throw new IOException("Not a valid " + v.type + ": " + text);
        }
        if (v.kind == Variable.LOCAL) {
            connection.command(16, 2, connection.writer().object(s.thread).frame(v.frameId).i(1).i(v.slot).value(tag, raw));
        } else if (v.kind == Variable.FIELD) {
            connection.command(9, 3, connection.writer().object(v.ownerObject).i(1).field(v.fieldId).untagged(tag, raw));
        } else {
            connection.command(13, 3, connection.writer().object(v.ownerObject).i(v.arrayIndex).i(1).untagged(tag, raw));
        }
        return variable(v.kind, v.name, v.signature, new Value(tag, raw), v.depth, v.frameId, v.slot, v.ownerObject,
                v.fieldId, v.arrayIndex, v.isFinal);
    }

    // ------------------------------------------------------------------ events

    private void queueEvent(Reader r) {
        if (!ready) {
            queuedEvents.add(r);
            return;
        }
        handleEvent(r);
    }

    /** @return true when the app is now paused for the user */
    private boolean handleEvent(Reader r) {
        try {
            int policy = r.b();
            int count = r.readInt();
            Stop newStop = null;
            Location stopLocation = null;
            List<Long> resumeThreads = new ArrayList<>();
            boolean death = false;
            for (int i = 0; i < count; i++) {
                int kind = r.b();
                int request = r.readInt();
                switch (kind) {
                    case 90: { // VM_START
                        r.object();
                        break;
                    }
                    case 1: // SINGLE_STEP
                    case 2: { // BREAKPOINT
                        long thread = r.object();
                        Location loc = r.location();
                        if (newStop == null || kind == 2) {
                            newStop = new Stop(kind == 2 ? "breakpoint" : "step", thread, null, null, null);
                            stopLocation = loc;
                        }
                        break;
                    }
                    case 4: { // EXCEPTION
                        long thread = r.object();
                        Location loc = r.location();
                        Value exception = r.value();
                        r.location(); // catch location
                        newStop = new Stop("exception", thread, null, exception, null);
                        stopLocation = loc;
                        break;
                    }
                    case 8: { // CLASS_PREPARE
                        long thread = r.object();
                        r.b();
                        long type = r.type();
                        String signature = r.str();
                        r.readInt();
                        classPrepared(type, signature);
                        if (policy == 1) resumeThreads.add(thread);
                        break;
                    }
                    case 6:
                    case 7: // THREAD_START / DEATH
                        r.object();
                        break;
                    case 9: // CLASS_UNLOAD
                        r.str();
                        break;
                    case 99: // VM_DEATH
                        death = true;
                        break;
                    default:
                        // not requested: can't parse the rest
                        i = count;
                }
            }
            if (death) {
                message("The app's process ended.");
                return false;
            }
            if (newStop != null) {
                if (state == State.PAUSED) {
                    // already paused on another thread: let this one go
                    connection.command(1, 9, connection.writer());
                    return false;
                }
                clearStep();
                String threadName = threadName(newStop.thread);
                String exceptionText = null;
                if (newStop.exception != null) exceptionText = valueText(newStop.exception, "Ljava/lang/Throwable;");
                paused(new Stop(newStop.reason, newStop.thread, threadName, newStop.exception, exceptionText));
                if (exceptionText != null) message("⚠ Uncaught " + exceptionText);
                return true;
            }
            for (long t : resumeThreads) connection.command(11, 3, connection.writer().object(t));
            if (policy == 2 && state != State.PAUSED) connection.command(1, 9, connection.writer());
        } catch (IOException e) {
            message("⚠ " + describe(e));
        }
        return false;
    }

    private void classPrepared(long type, String signature) throws IOException {
        if (!signature.startsWith("L") || !signature.endsWith(";")) return;
        String binary = signature.substring(1, signature.length() - 1).replace('/', '.');
        int dollar = binary.indexOf('$');
        String top = dollar > 0 ? binary.substring(0, dollar) : binary;
        TreeSet<Integer> lines = wanted.get(top);
        ClassInfo info = classes.get(type);
        if (info == null) {
            info = new ClassInfo();
            info.id = type;
            info.signature = signature;
            classes.put(type, info);
        }
        classesOf(top).add(type);
        if (lines == null) return;
        for (Integer line : lines) {
            if (install(top, line, type) > 0) message("✓ Breakpoint " + shortName(top) + ":" + line + " (" + shortName(binary) + " loaded)");
        }
        publishVerified();
    }

    private void disconnected(Throwable reason) {
        state = State.DISCONNECTED;
        stop = null;
        frames = Collections.emptyList();
        if (reason != null) message("Debugger disconnected: " + describe(reason));
        else message("Debugger disconnected.");
        listener.onStateChanged(this);
        worker.shutdown();
    }

    private void paused(Stop s) throws IOException {
        stop = s;
        state = State.PAUSED;
        frames = loadFrames(s.thread);
        listener.onStateChanged(this);
    }

    private void running() {
        stop = null;
        frames = Collections.emptyList();
        state = State.RUNNING;
        listener.onStateChanged(this);
    }

    private void step(int depth) throws IOException {
        Stop s = stop;
        if (state != State.PAUSED || s == null || s.thread == 0) return;
        clearStep();
        Writer w = connection.writer().b(1).b(2).i(1 + STEP_EXCLUDES.length)
                .b(10).object(s.thread).i(1).i(depth);
        for (String exclude : STEP_EXCLUDES) w.b(6).str(exclude);
        stepRequest = connection.command(15, 1, w).readInt();
        running();
        connection.command(1, 9, connection.writer());
    }

    private void clearStep() {
        if (stepRequest >= 0) {
            try {
                clearRequest(1, stepRequest);
            } catch (IOException ignored) {
            }
            stepRequest = -1;
        }
    }

    private void clearRequest(int kind, int id) throws IOException {
        connection.command(15, 2, connection.writer().b(kind).i(id));
    }

    // ------------------------------------------------------------------ breakpoints

    private Set<Long> classesOf(String top) {
        Set<Long> set = classesOf.get(top);
        if (set == null) {
            set = new HashSet<>();
            classesOf.put(top, set);
        }
        return set;
    }

    /** The already loaded class and its inner classes. */
    private void findLoadedClasses(String top) throws IOException {
        String prefix = "L" + top.replace('.', '/');
        Reader r = connection.command(1, 3, connection.writer());
        int n = r.readInt();
        for (int i = 0; i < n; i++) {
            r.b();
            long id = r.type();
            String sig = r.str();
            int status = r.readInt();
            if ((sig.equals(prefix + ";") || sig.startsWith(prefix + "$")) && (status & 2) != 0) {
                ClassInfo info = classes.get(id);
                if (info == null) {
                    info = new ClassInfo();
                    info.id = id;
                    info.signature = sig;
                    classes.put(id, info);
                }
                classesOf(top).add(id);
            }
        }
    }

    /** @return how many places got the breakpoint */
    private int install(String top, int line, long classId) throws IOException {
        int placed = 0;
        ClassInfo cls = classInfo(classId);
        String key = top + ":" + line;
        for (MethodInfo m : methods(cls)) {
            loadLines(cls, m);
            if (m.lineNumbers == null) continue;
            long best = -1;
            for (int i = 0; i < m.lineNumbers.length; i++) {
                if (m.lineNumbers[i] == line && (best < 0 || m.lineIndexes[i] < best)) best = m.lineIndexes[i];
            }
            if (best < 0) continue;
            int id = connection.command(15, 1, connection.writer()
                    .b(2).b(2).i(1)
                    .b(7).location(new Location((byte) 1, classId, m.id, best))).readInt();
            List<Integer> ids = installed.get(key);
            if (ids == null) {
                ids = new ArrayList<>();
                installed.put(key, ids);
            }
            ids.add(id);
            verifiedNow.add(key);
            placed++;
        }
        return placed;
    }

    private void uninstall(String top, int line) throws IOException {
        String key = top + ":" + line;
        List<Integer> ids = installed.remove(key);
        if (ids != null) for (int id : ids) clearRequest(2, id);
        verifiedNow.remove(key);
    }

    private void publishVerified() {
        Set<String> snapshot = Collections.unmodifiableSet(new HashSet<>(verifiedNow));
        if (!snapshot.equals(verified)) {
            verified = snapshot;
            listener.onBreakpointsChanged(this);
        }
    }

    // ------------------------------------------------------------------ type info

    private ClassInfo classInfo(long id) throws IOException {
        ClassInfo c = classes.get(id);
        if (c == null) {
            c = new ClassInfo();
            c.id = id;
            c.signature = connection.command(2, 1, connection.writer().type(id)).str();
            classes.put(id, c);
        }
        return c;
    }

    private List<MethodInfo> methods(ClassInfo c) throws IOException {
        if (c.methods == null) {
            List<MethodInfo> list = new ArrayList<>();
            Reader r = connection.command(2, 5, connection.writer().type(c.id));
            int n = r.readInt();
            for (int i = 0; i < n; i++) {
                MethodInfo m = new MethodInfo();
                m.id = r.method();
                m.name = r.str();
                m.signature = r.str();
                m.modifiers = r.readInt();
                list.add(m);
            }
            c.methods = list;
        }
        return c.methods;
    }

    private MethodInfo method(ClassInfo c, long methodId) throws IOException {
        for (MethodInfo m : methods(c)) if (m.id == methodId) return m;
        return null;
    }

    private void loadLines(ClassInfo c, MethodInfo m) throws IOException {
        if (m.linesLoaded) return;
        m.linesLoaded = true;
        if ((m.modifiers & (0x0100 | 0x0400)) != 0) return; // native / abstract
        try {
            Reader r = connection.command(6, 1, connection.writer().type(c.id).method(m.id));
            r.l();
            r.l();
            int n = r.readInt();
            long[] idx = new long[n];
            int[] lines = new int[n];
            for (int i = 0; i < n; i++) {
                idx[i] = r.l();
                lines[i] = r.readInt();
            }
            // sort by code index
            Integer[] order = new Integer[n];
            for (int i = 0; i < n; i++) order[i] = i;
            java.util.Arrays.sort(order, (a, b) -> Long.compare(idx[a], idx[b]));
            m.lineIndexes = new long[n];
            m.lineNumbers = new int[n];
            for (int i = 0; i < n; i++) {
                m.lineIndexes[i] = idx[order[i]];
                m.lineNumbers[i] = lines[order[i]];
            }
        } catch (JdwpException e) {
            // no line info
        }
    }

    private void loadVariables(ClassInfo c, MethodInfo m) throws IOException {
        if (m.vars != null || m.varsAbsent) return;
        try {
            Reader r = connection.command(6, 2, connection.writer().type(c.id).method(m.id));
            r.readInt();
            int n = r.readInt();
            List<VarInfo> list = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                VarInfo v = new VarInfo();
                v.start = r.l();
                v.name = r.str();
                v.signature = r.str();
                v.length = r.readInt();
                v.slot = r.readInt();
                list.add(v);
            }
            m.vars = list;
        } catch (JdwpException e) {
            m.varsAbsent = true;
        }
    }

    private List<FieldInfo> fields(ClassInfo c) throws IOException {
        if (c.fields == null) {
            List<FieldInfo> list = new ArrayList<>();
            Reader r = connection.command(2, 4, connection.writer().type(c.id));
            int n = r.readInt();
            for (int i = 0; i < n; i++) {
                FieldInfo f = new FieldInfo();
                f.id = r.field();
                f.name = r.str();
                f.signature = r.str();
                f.modifiers = r.readInt();
                list.add(f);
            }
            c.fields = list;
        }
        return c.fields;
    }

    private long superclass(long type) throws IOException {
        ClassInfo c = classInfo(type);
        if (c.superclass == null) {
            if (c.signature.startsWith("[") || c.signature.equals("Ljava/lang/Object;")) {
                c.superclass = 0L;
            } else {
                try {
                    c.superclass = connection.command(3, 1, connection.writer().type(type)).type();
                } catch (JdwpException e) {
                    c.superclass = 0L; // an interface
                }
            }
        }
        return c.superclass;
    }

    private String sourceFile(ClassInfo c) throws IOException {
        if (!c.sourceLoaded) {
            c.sourceLoaded = true;
            try {
                c.sourceFile = connection.command(2, 7, connection.writer().type(c.id)).str();
            } catch (JdwpException ignored) {
            }
        }
        return c.sourceFile;
    }

    private long objectType(long object) throws IOException {
        Reader r = connection.command(9, 1, connection.writer().object(object));
        r.b();
        return r.type();
    }

    private String threadName(long thread) {
        if (thread == 0) return "";
        try {
            return connection.command(11, 1, connection.writer().object(thread)).str();
        } catch (IOException e) {
            return "";
        }
    }

    private List<Frame> loadFrames(long thread) throws IOException {
        List<Frame> out = new ArrayList<>();
        if (thread == 0) return out;
        Reader r = connection.command(11, 6, connection.writer().object(thread).i(0).i(-1));
        int n = r.readInt();
        long[] ids = new long[n];
        Location[] locations = new Location[n];
        for (int i = 0; i < n; i++) {
            ids[i] = r.frame();
            locations[i] = r.location();
        }
        for (int i = 0; i < n && i < 200; i++) {
            Location loc = locations[i];
            ClassInfo c = classInfo(loc.classId);
            String binary = binaryName(c.signature);
            MethodInfo m = method(c, loc.methodId);
            int line = -1;
            String methodName = "?";
            if (m != null) {
                methodName = m.name;
                loadLines(c, m);
                if (m.lineNumbers != null) {
                    for (int k = 0; k < m.lineIndexes.length && m.lineIndexes[k] <= loc.index; k++) line = m.lineNumbers[k];
                }
            }
            String source = sourceFile(c);
            String top = binary.indexOf('$') > 0 ? binary.substring(0, binary.indexOf('$')) : binary;
            int dot = top.lastIndexOf('.');
            String pkgPath = dot < 0 ? "" : top.substring(0, dot).replace('.', '/') + "/";
            if (source == null || source.isEmpty()) source = top.substring(dot + 1) + ".java";
            out.add(new Frame(i, ids[i], loc, binary, methodName, line, pkgPath + source));
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------------ values

    private Variable variable(int kind, String name, String declaredSig, Value value, int depth, long frameId, int slot,
                              long owner, long field, int index, boolean isFinal) throws IOException {
        String display;
        boolean expandable = false;
        String sig = declaredSig;
        try {
            display = valueText(value, declaredSig);
            if (value.isObject() && !value.isNull()) {
                String actual = classInfo(objectType(value.raw)).signature;
                if (sig == null || sig.equals("Ljava/lang/Object;") || kind == Variable.THIS || kind == Variable.EXCEPTION) sig = actual;
                expandable = value.tag != 's' && !isBoxed(actual) && !actual.equals("Ljava/lang/Class;");
                if (value.tag == '[') {
                    expandable = connection.command(13, 1, connection.writer().object(value.raw)).readInt() > 0;
                }
            }
        } catch (JdwpException e) {
            display = e.errorCode == JdwpConnection.ERROR_INVALID_OBJECT ? "(collected)" : describe(e);
        }
        return new Variable(kind, name, sig, value, display, expandable, depth, frameId, slot, owner, field, index, isFinal);
    }

    /** What a value looks like: 42, "text", 'c', ArrayList (size = 3), int[5], MainActivity@4f2. */
    public String valueText(Value v, String declaredSig) throws IOException {
        switch (v.tag) {
            case 'Z':
                return v.raw != 0 ? "true" : "false";
            case 'B':
            case 'S':
            case 'I':
            case 'J':
                return String.valueOf(v.raw);
            case 'C':
                return "'" + escape(String.valueOf((char) v.raw)) + "'";
            case 'F':
                return Float.intBitsToFloat((int) v.raw) + "";
            case 'D':
                return Double.longBitsToDouble(v.raw) + "";
            case 'V':
                return "void";
            default:
                break;
        }
        if (v.raw == 0) return "null";
        if (v.tag == 's') return "\"" + escape(stringValue(v.raw, 300)) + "\"";
        long type = objectType(v.raw);
        String sig = classInfo(type).signature;
        if (v.tag == '[') {
            int length = connection.command(13, 1, connection.writer().object(v.raw)).readInt();
            String element = simpleType(elementSignature(sig));
            int bracket = element.indexOf('[');
            String base = bracket < 0 ? element : element.substring(0, bracket);
            String rest = bracket < 0 ? "" : element.substring(bracket);
            return base + "[" + length + "]" + rest;
        }
        String simple = simpleType(sig);
        String id = "@" + Long.toHexString(v.raw);
        if (isBoxed(sig)) {
            Map<String, Value> f = fieldValues(v.raw, type, "value");
            Value inner = f.get("value");
            if (inner != null) return valueText(inner, null);
        }
        // useful summaries
        Map<String, Value> summary = fieldValues(v.raw, type, "size", "mSize", "count", "detailMessage", "mText");
        if (summary.containsKey("detailMessage")) {
            Value msg = summary.get("detailMessage");
            return simple + (msg != null && !msg.isNull() && msg.tag == 's' ? ": " + stringValue(msg.raw, 200) : "");
        }
        if (summary.containsKey("mText")) {
            Value text = summary.get("mText");
            if (text != null && text.tag == 's' && !text.isNull()) return simple + id + " text = \"" + escape(stringValue(text.raw, 100)) + "\"";
        }
        for (String name : new String[]{"size", "mSize", "count"}) {
            Value size = summary.get(name);
            if (size != null && size.tag == 'I') return simple + id + " (size = " + size.raw + ")";
        }
        return simple + id;
    }

    /** Field values by name, from the class and its superclasses (only those found). */
    private Map<String, Value> fieldValues(long object, long type, String... names) throws IOException {
        Map<String, Value> out = new HashMap<>();
        Set<String> wantedNames = new HashSet<>();
        Collections.addAll(wantedNames, names);
        for (long t = type; t != 0 && !wantedNames.isEmpty(); t = superclass(t)) {
            ClassInfo c = classInfo(t);
            if (c.signature.equals("Ljava/lang/Object;")) break;
            List<FieldInfo> found = new ArrayList<>();
            for (FieldInfo f : fields(c)) {
                if ((f.modifiers & 0x0008) == 0 && wantedNames.contains(f.name)) found.add(f);
            }
            if (found.isEmpty()) continue;
            Writer w = connection.writer().object(object).i(found.size());
            for (FieldInfo f : found) w.field(f.id);
            Reader r = connection.command(9, 2, w);
            int n = r.readInt();
            for (int i = 0; i < n; i++) {
                out.put(found.get(i).name, r.value());
                wantedNames.remove(found.get(i).name);
            }
        }
        return out;
    }

    private List<Value> arrayValues(long array, int first, int count) throws IOException {
        List<Value> out = new ArrayList<>();
        if (count <= 0) return out;
        Reader r = connection.command(13, 2, connection.writer().object(array).i(first).i(count));
        byte tag = (byte) r.b();
        int n = r.readInt();
        boolean primitive = tag != 'L' && tag != 's' && tag != '[' && tag != 't' && tag != 'g' && tag != 'l' && tag != 'c';
        for (int i = 0; i < n; i++) out.add(primitive ? new Value(tag, r.untagged(tag)) : r.value());
        return out;
    }

    private String stringValue(long object, int max) throws IOException {
        String s = connection.command(10, 1, connection.writer().object(object)).str();
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    private static boolean isBoxed(String sig) {
        switch (sig) {
            case "Ljava/lang/Integer;":
            case "Ljava/lang/Long;":
            case "Ljava/lang/Short;":
            case "Ljava/lang/Byte;":
            case "Ljava/lang/Character;":
            case "Ljava/lang/Boolean;":
            case "Ljava/lang/Float;":
            case "Ljava/lang/Double;":
                return true;
            default:
                return false;
        }
    }

    private static String elementSignature(String arraySig) {
        return arraySig.startsWith("[") ? arraySig.substring(1) : "Ljava/lang/Object;";
    }

    static String binaryName(String sig) {
        if (sig.startsWith("L") && sig.endsWith(";")) return sig.substring(1, sig.length() - 1).replace('/', '.');
        return simpleType(sig);
    }

    /** int, String, int[], Map.Entry → "Map$Entry" shown as Entry */
    public static String simpleType(String sig) {
        if (sig == null || sig.isEmpty()) return "";
        int dims = 0;
        while (dims < sig.length() && sig.charAt(dims) == '[') dims++;
        String base = sig.substring(dims);
        String name;
        switch (base.isEmpty() ? 'V' : base.charAt(0)) {
            case 'Z': name = "boolean"; break;
            case 'B': name = "byte"; break;
            case 'C': name = "char"; break;
            case 'S': name = "short"; break;
            case 'I': name = "int"; break;
            case 'J': name = "long"; break;
            case 'F': name = "float"; break;
            case 'D': name = "double"; break;
            case 'V': name = "void"; break;
            default:
                String cls = base.substring(1, base.length() - (base.endsWith(";") ? 1 : 0));
                int slash = cls.lastIndexOf('/');
                name = cls.substring(slash + 1);
                int dollar = name.lastIndexOf('$');
                if (dollar >= 0 && dollar < name.length() - 1 && !Character.isDigit(name.charAt(dollar + 1))) name = name.substring(dollar + 1);
        }
        StringBuilder sb = new StringBuilder(name);
        for (int i = 0; i < dims; i++) sb.append("[]");
        return sb.toString();
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\n': sb.append("\\n"); break;
                case '\t': sb.append("\\t"); break;
                case '\r': sb.append("\\r"); break;
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    default: sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void message(String text) {
        listener.onMessage(this, text);
    }

    static String describe(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }
}
