package pro.sketchware.importer;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.EventBean;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;

import java.util.*;
import java.util.regex.*;

/** Structural model extraction for Kotlin and Java source fallback. Unsupported syntax stays source with a warning.
 * Local variables stay local. Integral fields stay typed Variables (type 6), NOT class-member source blocks:
 * Sketchware's Number is a double and silently widening an Int breaks indexing, overloads and overflow. */
final class StructuredMemberImporter {
    private final JavaLogicConverter.Context ctx;
    private final JavaLogicConverter.Result result;
    private final SourceActivityConverter parser;
    private final boolean kotlin;
    private final Map<String, JavaLogicConverter.MoreBlockSig> functions = new LinkedHashMap<>();
    private final Map<String, String> renamed = new LinkedHashMap<>();
    private final List<String> initialValues = new ArrayList<>();
    private final Set<String> callbackShadows = new HashSet<>();
    private Set<String> eventShadows = new HashSet<>();
    private static final Set<String> SIMPLE_EVENTS = Set.of("onResume", "onPause", "onStart", "onStop", "onDestroy", "onBackPressed");

    StructuredMemberImporter(JavaLogicConverter.Context ctx, JavaLogicConverter.Result result, SourceActivityConverter parser, boolean kotlin) {
        this.ctx = ctx; this.result = result; this.parser = parser; this.kotlin = kotlin;
    }

    private static final class Function {
        String name, returns, body;
        List<String> names = new ArrayList<>(), types = new ArrayList<>();
        JavaLogicConverter.MoreBlockSig sig;
        boolean override;
    }

    List<String> organize(List<String> members, List<String> logic) {
        Map<String, Integer> counts = new HashMap<>();
        Map<Integer, Function> parsed = new LinkedHashMap<>();
        for (int i = 0; i < members.size(); i++) {
            Function f = function(members.get(i));
            if (f != null) { parsed.put(i, f); counts.merge(f.name, 1, Integer::sum); }
        }
        // Count every declaration, including unsupported overloads with default/generic parameters.
        counts.clear();
        for (String member : members) {
            Matcher declaration = Pattern.compile(kotlin ? "\\bfun\\s+(\\w+)\\s*\\(" : "\\b(\\w+)\\s*\\(")
                    .matcher(new String(SourceActivityConverter.mask(member, kotlin)));
            if (declaration.find()) counts.merge(declaration.group(1), 1, Integer::sum);
        }
        String all = String.join("\n", members) + "\n" + String.join("\n", logic);
        for (Function f : parsed.values()) {
            if (eventParams(f) != null || SIMPLE_EVENTS.contains(f.name) || Set.of("onPostCreate", "onSaveInstanceState", "onRestoreInstanceState", "onActivityResult").contains(f.name)) continue;
            if (f.override || counts.getOrDefault(f.name, 0) != 1 || counts.containsKey("_" + f.name)
                    || kotlin && (Pattern.compile("\\b(?:fun|class|object)\\b").matcher(new String(SourceActivityConverter.mask(f.body, true))).find()) || Pattern.compile("::\\s*" + Pattern.quote(f.name) + "\\b").matcher(new String(SourceActivityConverter.mask(all, kotlin))).find()) continue;
            try {
                StringBuilder sig = new StringBuilder("private ").append(javaType(f.returns)).append(' ').append(f.name).append('(');
                for (int i = 0; i < f.names.size(); i++) {
                    if (i > 0) sig.append(',');
                    if (kotlin && Pattern.compile("\\b" + Pattern.quote(f.names.get(i)) + "\\s*=(?!=)")
                            .matcher(new String(SourceActivityConverter.mask(f.body, true))).find()) throw new IllegalArgumentException("named parameter label");
                    sig.append(javaType(f.types.get(i))).append(' ').append(f.names.get(i));
                    if (Pattern.compile("\\b(?:val|var)\\s+" + Pattern.quote(f.names.get(i)) + "\\b|\\b" + Pattern.quote(f.names.get(i)) + "\\s*->")
                            .matcher(new String(SourceActivityConverter.mask(f.body, kotlin))).find()) throw new IllegalArgumentException("shadowed parameter");
                }
                sig.append(") {}");
                MethodDeclaration method = new JavaParser().parseMethodDeclaration(sig.toString()).getResult().orElseThrow();
                f.sig = JavaLogicConverter.MoreBlockSig.from(method);
                if (f.sig == null) continue;
                functions.put("_" + f.name, f.sig);
                renamed.put(f.name, "_" + f.name);
            } catch (RuntimeException ignored) { }
        }
        Set<Integer> fields = new HashSet<>();
        for (int i = 0; i < members.size(); i++) if (!parsed.containsKey(i) && field(safeSource(members.get(i)), members)) fields.add(i);
        List<String> remaining = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            if (fields.contains(i)) continue;
            String member = members.get(i);
            Function f = parsed.get(i);
            if (f != null) {
                f.body = calls(f.body);
                String[] event = eventParams(f);
                if (event != null) {
                    for (int p = 0; p < event.length; p++) f.body = parser.replaceCode(f.body, f.names.get(p), event[p]);
                    List<String> body = statements(f.body);
                    if (!f.name.equals("onBackPressed")) body.removeIf(s -> s.trim().matches("(?s)super\\s*\\.\\s*" + f.name + "\\s*\\(.*\\)\\s*;?"));
                    JavaLogicConverter.EventDef def = new JavaLogicConverter.EventDef();
                    def.bean = new EventBean(EventBean.EVENT_TYPE_ACTIVITY, 0, f.name, f.name);
                    def.blocks = blocks(body, Collections.emptyMap(), ' ');
                    result.events.add(def);
                    continue;
                }
                if (f.sig != null) {
                    Map<String, Character> args = new HashMap<>();
                    List<String> prologue = new ArrayList<>();
                    for (int p = 0; p < f.names.size(); p++) {
                        String name = f.names.get(p), sw = "_" + name;
                        String cast = f.sig.castTypes.get(p);
                        if (cast != null) {
                            if (kotlin) prologue.add("val " + name + ": " + f.types.get(p) + " = " + sw + ".to" + f.types.get(p) + "()");
                            else prologue.add(cast + " " + name + " = (" + cast + ") " + sw + ";");
                        } else if (kotlin && f.body.contains("$")) {
                            // Keep Kotlin string-template identifiers and named scopes intact.
                            prologue.add("val " + name + " = " + sw);
                        } else {
                            f.body = parser.replaceCode(f.body, name, sw);
                            if (f.sig.paramKinds.get(p) != 'm') args.put(sw, f.sig.paramKinds.get(p));
                        }
                    }
                    prologue.addAll(statements(f.body));
                    JavaLogicConverter.MoreBlockDef def = new JavaLogicConverter.MoreBlockDef();
                    def.name = f.name + f.sig.typeSuffix();
                    def.spec = f.sig.callSpec(def.name);
                    def.blocks = blocks(prologue, args, f.sig.returnType.length() == 1 ? f.sig.returnType.charAt(0) : 'x');
                    result.moreBlocks.add(def);
                    continue;
                }
                result.warnings.add("Method " + f.name + " kept as source: override/overload, super-call order, reference or signature cannot safely become an event/MoreBlock");
            } else result.warnings.add("Class member kept as source (unsupported declaration/accessor): " + firstLine(member));
            remaining.add(safeSource(member));
        }
        for (int i = 0; i < logic.size(); i++) logic.set(i, calls(logic.get(i)));
        logic.addAll(0, initialValues);
        eventShadows = shadows(String.join("\n", logic));
        return remaining;
    }

    BlockBean eventStatement(JavaLogicConverter.BlockSink sink, String code) {
        return nativeBlock(sink, code, Collections.emptyMap(), ' ', eventShadows);
    }

    private BlockBean nativeBlock(JavaLogicConverter.BlockSink sink, String code, Map<String, Character> args, char returns, Set<String> shadowed) {
        if (kotlin && ctx.convertBlocks && !callbackShadows.isEmpty()) {
            BlockBean conditional = callbackConditional(sink, code, args, returns, shadowed);
            if (conditional != null) return conditional;
        }
        if (kotlin && (code.contains("$") || new String(SourceActivityConverter.mask(code, true)).matches("(?s).*\\b(?:val|var|fun|when|is|as)\\b.*"))) return null;
        BlockBean block = JavaLogicConverter.nativeStatement(ctx, result, sink, code.trim(), args, returns, shadowed, functions);
        if (block != null) result.blockStatements++;
        return block;
    }

    private ArrayList<BlockBean> blocks(List<String> statements, Map<String, Character> args, char returns) {
        JavaLogicConverter.BlockSink sink = new JavaLogicConverter.BlockSink();
        Set<String> shadowed = shadows(String.join("\n", statements));
        shadowed.addAll(callbackShadows);
        chain(sink, statements, args, returns, shadowed);
        return sink.blocks;
    }

    private int callbackDepth;
    private int chain(JavaLogicConverter.BlockSink sink, List<String> statements, Map<String, Character> args,
                      char returns, Set<String> shadowed) {
        BlockBean previous = null;
        int first = -1;
        for (String text : statements) {
            BlockBean b = nativeBlock(sink, text, args, returns, shadowed);
            if (b == null) {
                result.sourceStatements++;
                b = sink.add("addSourceDirectly", " ", "", "add source directly %s.inputOnly", safeSource(text).startsWith("@") ? " " + safeSource(text) : safeSource(text));
            }
            if (first < 0) first = Integer.parseInt(b.id);
            if (previous != null) previous.nextBlock = Integer.parseInt(b.id);
            previous = b;
        }
        return first;
    }

    /** Keep Kotlin conditions exact (including nullable-argument smart casts), while allowing supported
     * statements inside either branch to become editable blocks. Ambiguous dangling-else syntax stays source. */
    private BlockBean callbackConditional(JavaLogicConverter.BlockSink sink, String code, Map<String, Character> args,
                                          char returns, Set<String> shadowed) {
        if (callbackDepth >= 24) return null;
        String text = code.trim(), mask = new String(SourceActivityConverter.mask(text, true));
        Matcher header = Pattern.compile("^if\\s*\\(").matcher(mask);
        if (!header.find()) return null;
        int close = SourceActivityConverter.matching(mask.toCharArray(), header.end() - 1);
        if (close < 0) return null;
        int otherwise = -1;
        for (int i = close + 1; i < mask.length(); i++) {
            char c = mask.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                int end = SourceActivityConverter.matching(mask.toCharArray(), i);
                if (end < 0) return null;
                i = end;
            } else if (mask.startsWith("else", i) && (i == 0 || !Character.isJavaIdentifierPart(mask.charAt(i - 1)))
                    && (i + 4 == mask.length() || !Character.isJavaIdentifierPart(mask.charAt(i + 4)))) { otherwise = i; break; }
        }
        String thenPart = text.substring(close + 1, otherwise < 0 ? text.length() : otherwise).trim();
        if (new String(SourceActivityConverter.mask(thenPart, true)).trim().startsWith("if")) return null;
        List<String> yes = callbackBranch(thenPart);
        List<String> no = otherwise < 0 ? Collections.emptyList() : callbackBranch(text.substring(otherwise + 4).trim());
        if (yes == null || no == null) return null;
        BlockBean root = otherwise < 0 ? sink.add("if", "c", "", "if %b then") : sink.add("ifElse", "e", "", "if %b then");
        String condition = safeSource(text.substring(header.end(), close));
        BlockBean predicate = sink.add("asdBoolean", "b", "", "boolean %s.inputOnly", KotlinCallbackBody.CONDITION_PREFIX + condition);
        root.parameters.add("@" + predicate.id);
        result.blockStatements++; result.sourceStatements++;
        callbackDepth++;
        try {
            root.subStack1 = chain(sink, yes, args, returns, shadowed);
            if (otherwise >= 0) root.subStack2 = chain(sink, no, args, returns, shadowed);
        } finally { callbackDepth--; }
        return root;
    }

    private List<String> callbackBranch(String source) {
        String masked = new String(SourceActivityConverter.mask(source, true)).trim();
        if (masked.isEmpty()) return null;
        if (masked.charAt(0) == '{') {
            int begin = source.indexOf('{'), end = SourceActivityConverter.matching(SourceActivityConverter.mask(source, true), begin);
            if (end < 0 || !new String(SourceActivityConverter.mask(source.substring(end + 1), true)).trim().isEmpty()) return null;
            return statements(source.substring(begin + 1, end));
        }
        return Collections.singletonList(source);
    }

    private Set<String> shadows(String code) {
        Set<String> names = new HashSet<>();
        Matcher m = Pattern.compile(kotlin ? "\\b(?:val|var)\\s+(\\w+)" : "\\b(?:String|double|int|boolean|long|float)\\s+(\\w+)\\s*=")
                .matcher(new String(SourceActivityConverter.mask(code, kotlin)));
        while (m.find()) names.add(m.group(1));
        return names;
    }

    private List<String> statements(String body) {
        List<String> lines = new ArrayList<>();
        for (int[] span : parser.split(SourceActivityConverter.mask(body, kotlin), 0, body.length())) {
            String s = body.substring(span[0], span[1]).trim();
            if (!s.isEmpty()) lines.add(s);
        }
        return lines;
    }

    private Function function(String member) {
        try {
            Function f = new Function();
            if (!kotlin) {
                MethodDeclaration method = new JavaParser().parseBodyDeclaration(member).getResult().filter(n -> n instanceof MethodDeclaration)
                        .map(n -> (MethodDeclaration) n).orElse(null);
                if (method == null || method.getBody().isEmpty()) return null;
                // Do not drop static/synchronized/generic/throws contracts in the fallback parser.
                if (method.isStatic() || method.isSynchronized() || !method.getTypeParameters().isEmpty() || !method.getThrownExceptions().isEmpty()) return null;
                f.name = method.getNameAsString(); f.returns = method.getTypeAsString();
                f.body = method.getBody().get().toString(); f.body = f.body.substring(1, f.body.length() - 1);
                f.override = !method.getAnnotations().isEmpty();
                for (com.github.javaparser.ast.body.Parameter p : method.getParameters()) {
                    if (p.isVarArgs() || !p.getAnnotations().isEmpty()) return null;
                    f.names.add(p.getNameAsString()); f.types.add(p.getTypeAsString());
                }
                return f;
            }
            String masked = new String(SourceActivityConverter.mask(member, true));
            Matcher sig = Pattern.compile("^(?:(?:public|private|protected|internal|override|final|open)\\s+)*fun\\s+(\\w+)\\s*\\(").matcher(masked.trim());
            // Use the untrimmed positions below; leading comments/whitespace are ignored by mask.
            int trim = 0; while (trim < masked.length() && Character.isWhitespace(masked.charAt(trim))) trim++;
            if (!sig.find()) return null;
            f.name = sig.group(1); f.override = masked.substring(0, trim + sig.end()).contains("override");
            int open = trim + sig.end() - 1;
            int close = SourceActivityConverter.matching(masked.toCharArray(), open);
            if (close < 0) return null;
            String params = member.substring(open + 1, close).trim();
            if (!params.isEmpty()) for (String param : params.split(",")) {
                Matcher p = Pattern.compile("\\s*(\\w+)\\s*:\\s*([\\w.]+\\??)\\s*").matcher(param);
                if (!p.matches()) return null;
                f.names.add(p.group(1)); f.types.add(p.group(2));
            }
            String tail = member.substring(close + 1).trim();
            if (tail.startsWith(":")) {
                Matcher ret = Pattern.compile("^:\\s*([\\w.]+)\\s*").matcher(tail);
                if (!ret.find()) return null;
                f.returns = ret.group(1); tail = tail.substring(ret.end()).trim();
            }
            if (tail.startsWith("{")) {
                int end = SourceActivityConverter.matching(SourceActivityConverter.mask(tail, true), 0);
                if (end < 0 || !tail.substring(end + 1).trim().isEmpty()) return null;
                f.body = tail.substring(1, end);
                if (f.returns == null) f.returns = "Unit";
            } else if (tail.startsWith("=")) {
                String value = tail.substring(1).trim();
                if (f.returns == null) f.returns = infer(value);
                if (f.returns == null) return null;
                f.body = f.returns.equals("Unit") ? value : "return " + value;
            } else return null;
            return f;
        } catch (RuntimeException error) { return null; }
    }

    private String[] eventParams(Function f) {
        if (!(f.returns.equals("Unit") || f.returns.equals("void"))) return null;
        if (!f.name.equals("onBackPressed")) {
            List<String> body = statements(f.body);
            if (body.isEmpty()) return null;
            int edge = Set.of("onSaveInstanceState", "onRestoreInstanceState").contains(f.name) ? body.size() - 1 : 0;
            String expected = "super." + f.name + "(" + String.join(",", f.names) + ")";
            if (!new String(SourceActivityConverter.mask(body.get(edge), kotlin)).replaceAll("[\\s;]", "").equals(expected)) return null;
        }
        if (SIMPLE_EVENTS.contains(f.name) && f.names.isEmpty()) return new String[0];
        if (Set.of("onPostCreate", "onSaveInstanceState", "onRestoreInstanceState").contains(f.name) && f.names.size() == 1
                && f.types.get(0).replace("?", "").endsWith("Bundle"))
            return new String[]{f.name.equals("onPostCreate") ? (kotlin ? "savedInstanceState" : "_savedInstanceState") : f.name.equals("onSaveInstanceState") ? "outState" : "savedInstanceState"};
        if (f.name.equals("onActivityResult") && f.names.size() == 3 && javaType(f.types.get(0)).equals("int")
                && javaType(f.types.get(1)).equals("int") && f.types.get(2).replace("?", "").endsWith("Intent"))
            return new String[]{"_requestCode", "_resultCode", "_data"};
        return null;
    }

    private boolean field(String member, List<String> members) {
        // Splitting fields away from init blocks changes declaration-order execution, even for literals.
        for (String other : members) {
            String flat = new String(SourceActivityConverter.mask(other, kotlin)).trim();
            if (kotlin ? flat.matches("(?s)^(?:init\\s*\\{|constructor\\s*\\().*")
                    : flat.startsWith("{") || flat.matches("(?s)^static\\s*\\{.*")) return false;
        }
        if (!kotlin) {
            try {
                FieldDeclaration declaration = new JavaParser().parseBodyDeclaration(member).getResult()
                        .filter(n -> n instanceof FieldDeclaration).map(n -> (FieldDeclaration)n).orElse(null);
                if (declaration == null) return false;
                for (com.github.javaparser.ast.body.VariableDeclarator v : declaration.getVariables()) {
                    FieldDeclaration single = declaration.clone(); single.getVariables().clear(); single.getVariables().add(v.clone());
                    String value = single.toString().trim(); if (value.endsWith(";")) value = value.substring(0, value.length() - 1);
                    result.variables.add(new JavaLogicConverter.VarDef(JavaLogicConverter.VAR_CUSTOM, value));
                }
                return true;
            } catch (RuntimeException error) { return false; }
        }
        KotlinPropertyDeclaration property = KotlinPropertyDeclaration.parse(member);
        if (property == null) return false;
        if (simpleKotlinField(member, members)) return true;
        KotlinCallbackBody callback = ctx.convertBlocks ? KotlinCallbackBody.parse(property) : null;
        if (callback != null && members.stream().noneMatch(m -> Pattern.compile("\\b_?" + Pattern.quote(callback.name) + "\\b").matcher(m).find())) {
            JavaLogicConverter.MoreBlockDef def = new JavaLogicConverter.MoreBlockDef();
            def.name = callback.name;
            def.spec = callback.name;
            List<String> body = new ArrayList<>();
            body.add(callback.marker());
            // Parameter shadowing must never bind a callback argument to a same-named class Variable.
            Set<String> prior = new HashSet<>(callbackShadows);
            callbackShadows.add(callback.parameter);
            body.addAll(statements(calls(callback.body)));
            def.blocks = blocks(body, Collections.emptyMap(), ' ');
            callbackShadows.clear(); callbackShadows.addAll(prior);
            result.moreBlocks.add(def);
            property = KotlinPropertyDeclaration.parse(callback.propertySource());
            result.notes.add("Callback " + callback.name + ": editable MoreBlock returning (" + callback.type
                    + ") -> Unit; argument " + callback.parameter + " stays local. Unsupported statements remain source.");
        }
        result.variables.add(new JavaLogicConverter.VarDef(JavaLogicConverter.VAR_CUSTOM, property.storageValue()));
        result.notes.add("Kotlin variable " + property.name + " keeps its original declaration/initializer at construction time"
                + (property.declaredType == null ? "; Kotlin infers its type (generic object slot in the palette)" : "; type: " + property.declaredType));
        return true;
    }

    private boolean simpleKotlinField(String member, List<String> members) {
        Matcher m = Pattern.compile("(?s)^(?:(?:private|public|protected|internal|lateinit|const|final)\\s+)*(val|var)\\s+(\\w+)\\s*(?::\\s*([\\w.<>?, ]+?))?\\s*(?:=\\s*(.+))?$").matcher(member.trim());
        if (!m.matches()) return false;
        String name = m.group(2), value = m.group(4), type = m.group(3) == null ? null : m.group(3).trim();
        if (value != null) value = value.trim().replaceFirst(";\\s*$", "");
        if (type == null) type = value == null ? null : infer(value);
        if (type == null || type.contains("?") || type.contains(" ") || type.contains("<")
                || value != null && (value.contains("$") || new String(SourceActivityConverter.mask(value, true)).matches("(?s).*[{}].*"))) return false;
        // Type-6 Variables go through the Java declaration parser before Kotlin generation.
        // Never feed arbitrary Kotlin expressions/accessors into that parser.
        if (!Set.of("String", "Double", "Boolean", "Int", "Long", "Float", "Short", "Byte").contains(type)
                || value == null || infer(value) == null) return false;
        String jType = javaType(type);
        int nativeType = type.equals("String") ? JavaLogicConverter.VAR_STRING : type.equals("Double") ? JavaLogicConverter.VAR_NUMBER : type.equals("Boolean") ? JavaLogicConverter.VAR_BOOLEAN : -1;
        boolean movable = value == null || infer(value) != null;
        for (String other : members) {
            if (other.equals(member)) continue;
            String mask = new String(SourceActivityConverter.mask(other, true)).trim();
            if (mask.contains("override ") && !mask.matches("(?s).*\\bfun\\s+(?:onCreate|onResume|onPause|onStart|onStop|onDestroy|onBackPressed|onPostCreate|onActivityResult|onSaveInstanceState|onRestoreInstanceState)\\s*\\(.*")) movable = false;
            if (!mask.contains("fun ") && mask.contains("=") && infer(other.substring(other.indexOf('=') + 1).trim().replaceFirst(";\\s*$", "")) == null) movable = false;
            if (mask.startsWith("init") || mask.startsWith("constructor") || !mask.contains("fun ")
                    && Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(mask).find()) movable = false;
        }
        if (m.group(1).equals("var") && nativeType >= 0 && movable) {
            result.variables.add(new JavaLogicConverter.VarDef(nativeType, name));
            if (value != null) initialValues.add(name + " = " + value);
            return true;
        }
        // Preserve integral types and field-construction timing as editable Variables, never a Custom Variable block.
        String visibility = member.trim().startsWith("public ") ? "public " : member.trim().startsWith("protected ") ? "protected " : "private ";
        String declaration = visibility + (m.group(1).equals("val") ? "final " : "") + jType + " " + name + (value == null ? "" : " = " + value);
        result.variables.add(new JavaLogicConverter.VarDef(JavaLogicConverter.VAR_CUSTOM, declaration));
        result.notes.add("Typed variable " + name + " kept as " + type + " to preserve its type/initialization");
        return true;
    }

    String safeSource(String code) {
        String renamedCode = calls(code);
        return kotlin ? numericArguments(renamedCode, 0) : renamedCode;
    }

    private String numericArguments(String code, int depth) {
        if (depth > 16 || functions.isEmpty()) return code;
        String names = String.join("|", functions.keySet().stream().map(Pattern::quote).toArray(String[]::new));
        Matcher matcher = Pattern.compile("(?<![\\w$])(?:" + names + ")\\s*\\(").matcher(code);
        char[] masked = SourceActivityConverter.mask(code, true);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() < last || masked[matcher.start()] != code.charAt(matcher.start())) continue;
            int open = matcher.end() - 1;
            int close = SourceActivityConverter.matching(masked, open);
            if (close < 0) continue;
            String name = code.substring(matcher.start(), open).trim();
            JavaLogicConverter.MoreBlockSig sig = functions.get(name);
            if (sig == null) continue;
            List<String> args = new ArrayList<>();
            int nesting = 0, start = open + 1;
            for (int i = start; i < close; i++) {
                char c = masked[i];
                if (c == '(' || c == '[' || c == '{') nesting++;
                if (c == ')' || c == ']' || c == '}') nesting--;
                if (c == ',' && nesting == 0) { args.add(code.substring(start, i)); start = i + 1; }
            }
            if (start < close || close > open + 1) args.add(code.substring(start, close));
            if (args.size() != sig.paramKinds.size()) continue;
            out.append(code, last, open + 1);
            for (int i = 0; i < args.size(); i++) {
                if (i > 0) out.append(", ");
                String arg = args.get(i).trim();
                Matcher named = Pattern.compile("^(\\w+)\\s*=\\s*([^=].*)$", Pattern.DOTALL).matcher(arg);
                int param = i;
                String prefix = "";
                if (named.matches() && sig.paramNames.contains(named.group(1))) {
                    param = sig.paramNames.indexOf(named.group(1));
                    prefix = "_" + named.group(1) + " = "; arg = named.group(2);
                }
                arg = numericArguments(arg, depth + 1);
                if (sig.paramKinds.get(param) == 'd' && !arg.endsWith(".toDouble()")) arg = "(" + arg + ").toDouble()";
                out.append(prefix).append(arg);
            }
            out.append(')'); last = close + 1;
        }
        out.append(code.substring(last));
        return out.toString();
    }

    private String calls(String code) {
        for (Map.Entry<String, String> rename : renamed.entrySet()) {
            char[] masked = SourceActivityConverter.mask(code, kotlin);
            Matcher m = Pattern.compile("(?<![\\w$.])(?:this\\.)?" + Pattern.quote(rename.getKey()) + "(?=\\s*\\()").matcher(code);
            StringBuilder out = new StringBuilder(); int last = 0;
            while (m.find()) {
                if (masked[m.start()] != code.charAt(m.start())) continue;
                out.append(code, last, m.start()).append(m.group().startsWith("this.") ? "this." : "").append(rename.getValue());
                last = m.end();
            }
            out.append(code.substring(last)); code = out.toString();
        }
        return code;
    }

    private static String javaType(String type) {
        return switch (type) {
            case "Unit" -> "void"; case "Double" -> "double"; case "Boolean" -> "boolean"; case "Int" -> "int";
            case "Long" -> "long"; case "Float" -> "float"; case "Short" -> "short"; case "Byte" -> "byte";
            default -> type;
        };
    }
    private static String infer(String value) {
        if (value.matches("true|false")) return "Boolean";
        if (value.matches("\"(?:[^\"\\\\]|\\\\.)*\"")) return "String";
        if (value.matches("[-+]?\\d+[lL]")) return "Long";
        if (value.matches("[-+]?\\d+")) return "Int";
        if (value.matches("[-+]?\\d+(?:\\.\\d+)?[fF]")) return "Float";
        if (value.matches("[-+]?\\d+\\.\\d+(?:[eE][-+]?\\d+)?")) return "Double";
        return null;
    }
    private static String firstLine(String member) { return member.split("\\n", 2)[0]; }
}
