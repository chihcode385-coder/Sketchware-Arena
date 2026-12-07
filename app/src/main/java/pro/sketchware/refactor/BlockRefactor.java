package pro.sketchware.refactor;

import android.util.Pair;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.EventBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.eC;
import a.a.a.jC;
import mod.hey.studios.moreblock.ReturnMoreblockManager;

/**
 * Block refactoring for one screen (Java file): usages of variables, lists and More Blocks, renaming a
 * variable / list everywhere (getters, setters, list blocks and optionally inside code blocks) and
 * finding what isn't used.
 */
public final class BlockRefactor {

    public static final int KIND_VARIABLE = 0;
    public static final int KIND_LIST = 1;
    public static final int KIND_MOREBLOCK = 2;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final java.util.Set<String> JAVA_KEYWORDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "var",
            "record", "yield", "sealed", "permits", "it", "fun", "val", "object", "when", "in", "is", "as"));

    /** A symbol of the screen. */
    public static final class Symbol {
        public final int kind;
        public final String name;
        /** Variable / list type (0 boolean, 1 number, 2 string, 3 map, ...) or the More Block spec */
        public final int type;
        public final String spec;
        public final List<Usage> usages = new ArrayList<>();

        Symbol(int kind, String name, int type, String spec) {
            this.kind = kind;
            this.name = name;
            this.type = type;
            this.spec = spec;
        }

        public boolean isUnused() {
            return usages.isEmpty();
        }

        public int codeUsages() {
            int n = 0;
            for (Usage u : usages) if (u.inCode) n++;
            return n;
        }
    }

    /** One block that uses a symbol. */
    public static final class Usage {
        public final String eventKey;
        public final String target;
        public final String event;
        public final BlockBean block;
        public final boolean inCode;

        Usage(String eventKey, String target, String event, BlockBean block, boolean inCode) {
            this.eventKey = eventKey;
            this.target = target;
            this.event = event;
            this.block = block;
            this.inCode = inCode;
        }
    }

    private final String scId;
    private final String javaName;
    private final String xmlName;
    private final eC data;
    /** event key → (target, event) */
    private final Map<String, Pair<String, String>> events = new LinkedHashMap<>();

    public BlockRefactor(String scId, String javaName, String xmlName) {
        this.scId = scId;
        this.javaName = javaName;
        this.xmlName = xmlName;
        this.data = jC.a(scId);
        events.put("onCreate_initializeLogic", Pair.create("onCreate", "initializeLogic"));
        ArrayList<EventBean> beans = data.g(javaName);
        if (beans != null) {
            for (EventBean e : beans) events.put(e.targetId + "_" + e.eventName, Pair.create(e.targetId, e.eventName));
        }
        for (Pair<String, String> mb : moreBlocks()) {
            events.put(mb.first + "_moreBlock", Pair.create(mb.first, "moreBlock"));
        }
    }

    public String getJavaName() {
        return javaName;
    }

    private ArrayList<Pair<String, String>> moreBlocks() {
        ArrayList<Pair<String, String>> list = data.i(javaName);
        return list == null ? new ArrayList<>() : list;
    }

    /** All blocks of the screen by event key. */
    private Map<String, ArrayList<BlockBean>> blocks() {
        HashMap<String, ArrayList<BlockBean>> map = data.b(javaName);
        return map == null ? new HashMap<>() : map;
    }

    private Pair<String, String> eventOf(String key) {
        Pair<String, String> known = events.get(key);
        if (known != null) return known;
        int i = key.lastIndexOf('_');
        return i > 0 ? Pair.create(key.substring(0, i), key.substring(i + 1)) : Pair.create(key, "");
    }

    // ------------------------------------------------------------------ analysis

    public List<Symbol> analyze() {
        List<Symbol> symbols = new ArrayList<>();
        ArrayList<Pair<Integer, String>> variables = data.k(javaName);
        if (variables != null) for (Pair<Integer, String> v : variables) symbols.add(new Symbol(KIND_VARIABLE, v.second, v.first, null));
        ArrayList<Pair<Integer, String>> lists = data.j(javaName);
        if (lists != null) for (Pair<Integer, String> l : lists) symbols.add(new Symbol(KIND_LIST, l.second, l.first, null));
        for (Pair<String, String> mb : moreBlocks()) symbols.add(new Symbol(KIND_MOREBLOCK, mb.first, -1, mb.second));

        Map<String, Symbol> byName = new HashMap<>();
        for (Symbol s : symbols) if (s.kind != KIND_MOREBLOCK) byName.put(s.name, s);
        Map<String, Symbol> mbByName = new HashMap<>();
        for (Symbol s : symbols) if (s.kind == KIND_MOREBLOCK) mbByName.put(s.name, s);

        for (Map.Entry<String, ArrayList<BlockBean>> entry : blocks().entrySet()) {
            Pair<String, String> ev = eventOf(entry.getKey());
            if (entry.getValue() == null) continue;
            for (BlockBean block : entry.getValue()) {
                /* Variables and lists */
                if ("getVar".equals(block.opCode) && byName.containsKey(block.spec)) {
                    byName.get(block.spec).usages.add(new Usage(entry.getKey(), ev.first, ev.second, block, false));
                }
                List<String> menus = paramTypes(block.spec);
                if (block.parameters != null) {
                    for (int i = 0; i < block.parameters.size() && i < menus.size(); i++) {
                        if (isSymbolMenu(menus.get(i))) {
                            Symbol s = byName.get(block.parameters.get(i));
                            if (s != null) s.usages.add(new Usage(entry.getKey(), ev.first, ev.second, block, false));
                        }
                    }
                    if (isCodeBlock(block)) {
                        for (String p : block.parameters) {
                            if (p == null) continue;
                            for (Symbol s : symbols) {
                                if (s.kind != KIND_MOREBLOCK && containsWord(p, s.name)) {
                                    s.usages.add(new Usage(entry.getKey(), ev.first, ev.second, block, true));
                                } else if (s.kind == KIND_MOREBLOCK && containsWord(p, "_" + s.name)) {
                                    s.usages.add(new Usage(entry.getKey(), ev.first, ev.second, block, true));
                                }
                            }
                        }
                    }
                }
                /* More Block calls */
                if ("definedFunc".equals(block.opCode) && block.spec != null) {
                    String called = ReturnMoreblockManager.getMbName(block.spec).trim();
                    int space = called.indexOf(' ');
                    String calledName = space > 0 ? called.substring(0, space) : called;
                    Symbol s = mbByName.get(calledName);
                    /* A More Block that only calls itself is still unused */
                    if (s != null && !entry.getKey().equals(s.name + "_moreBlock")) {
                        s.usages.add(new Usage(entry.getKey(), ev.first, ev.second, block, false));
                    }
                }
            }
        }
        /* Double-check More Blocks with Sketchware's own check */
        for (Symbol s : symbols) {
            if (s.kind == KIND_MOREBLOCK && s.usages.isEmpty()) {
                try {
                    if (data.f(javaName, s.name)) {
                        s.usages.add(new Usage("", "", "", null, false));
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return symbols;
    }

    /** The parameter tokens of a spec ("set %m.varInt to %d" → [%m.varInt, %d]). */
    static List<String> paramTypes(String spec) {
        List<String> list = new ArrayList<>();
        if (spec == null) return list;
        for (String token : spec.split(" ")) {
            if (token.startsWith("%")) list.add(token);
        }
        return list;
    }

    private static boolean isSymbolMenu(String token) {
        return token.startsWith("%m.var") || token.startsWith("%m.list") && !token.startsWith("%m.listview")
                && !token.startsWith("%m.listscroll");
    }

    private static boolean isCodeBlock(BlockBean block) {
        String op = block.opCode == null ? "" : block.opCode.toLowerCase(Locale.ROOT);
        return op.contains("addsourcedirectly") || op.startsWith("asd") || op.equals("addcustomcode");
    }

    private static boolean containsWord(String text, String word) {
        return Pattern.compile("(?<![A-Za-z0-9_$])" + Pattern.quote(word) + "(?![A-Za-z0-9_$])").matcher(text).find();
    }

    /** "set %m.varInt to %d" + [count, 1] → "set count to 1". */
    public static String blockText(BlockBean block) {
        if (block == null) return "";
        if ("getVar".equals(block.opCode)) return block.spec;
        StringBuilder sb = new StringBuilder();
        int param = 0;
        String spec = block.spec == null ? block.opCode : block.spec;
        for (String token : spec.split(" ")) {
            if (sb.length() > 0) sb.append(' ');
            if (token.startsWith("%")) {
                String value = block.parameters != null && param < block.parameters.size() ? block.parameters.get(param) : "";
                param++;
                if (value == null || value.isEmpty()) value = "_";
                if (value.length() > 40) value = value.substring(0, 40) + "…";
                sb.append('[').append(value.replace('\n', ' ')).append(']');
            } else {
                sb.append(token);
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ rename

    /** @return null if {@code newName} can be used, else the reason */
    public String validateNewName(String newName, Symbol symbol) {
        if (newName == null || !IDENTIFIER.matcher(newName).matches()) return "Use letters, digits and _ (not starting with a digit)";
        if (JAVA_KEYWORDS.contains(newName)) return "\"" + newName + "\" is a reserved word";
        if (newName.equals(symbol.name)) return "That's the current name";
        for (Symbol s : analyzeNamesOnly()) {
            if (s.name.equals(newName)) return "\"" + newName + "\" already exists on this screen";
        }
        try {
            if (xmlName != null && data.c(xmlName, newName) != null) return "A view is already called \"" + newName + "\"";
        } catch (Throwable ignored) {
        }
        return null;
    }

    private List<Symbol> analyzeNamesOnly() {
        List<Symbol> symbols = new ArrayList<>();
        ArrayList<Pair<Integer, String>> variables = data.k(javaName);
        if (variables != null) for (Pair<Integer, String> v : variables) symbols.add(new Symbol(KIND_VARIABLE, v.second, v.first, null));
        ArrayList<Pair<Integer, String>> lists = data.j(javaName);
        if (lists != null) for (Pair<Integer, String> l : lists) symbols.add(new Symbol(KIND_LIST, l.second, l.first, null));
        for (Pair<String, String> mb : moreBlocks()) symbols.add(new Symbol(KIND_MOREBLOCK, mb.first, -1, mb.second));
        return symbols;
    }

    /**
     * Renames a variable or list in its declaration and in every block of the screen.
     *
     * @return number of changed blocks
     */
    public int rename(Symbol symbol, String newName, boolean inCode) {
        if (symbol.kind == KIND_MOREBLOCK) throw new IllegalArgumentException("More Blocks can't be renamed here");
        int changed = 0;
        for (ArrayList<BlockBean> list : blocks().values()) {
            if (list == null) continue;
            for (BlockBean block : list) {
                boolean touched = false;
                if ("getVar".equals(block.opCode) && symbol.name.equals(block.spec)) {
                    block.spec = newName;
                    touched = true;
                }
                List<String> menus = paramTypes(block.spec);
                if (block.parameters != null) {
                    for (int i = 0; i < block.parameters.size() && i < menus.size(); i++) {
                        if (isSymbolMenu(menus.get(i)) && symbol.name.equals(block.parameters.get(i))) {
                            block.parameters.set(i, newName);
                            touched = true;
                        }
                    }
                    if (inCode && isCodeBlock(block)) {
                        for (int i = 0; i < block.parameters.size(); i++) {
                            String p = block.parameters.get(i);
                            if (p != null && containsWord(p, symbol.name)) {
                                block.parameters.set(i, replaceWord(p, symbol.name, newName));
                                touched = true;
                            }
                        }
                    }
                }
                if (touched) changed++;
            }
        }
        /* Declaration: keep the position when the list is the stored one, else re-add */
        ArrayList<Pair<Integer, String>> declarations = symbol.kind == KIND_VARIABLE ? data.k(javaName) : data.j(javaName);
        boolean replaced = false;
        if (declarations != null) {
            for (int i = 0; i < declarations.size(); i++) {
                if (symbol.name.equals(declarations.get(i).second)) {
                    declarations.set(i, Pair.create(declarations.get(i).first, newName));
                    replaced = true;
                    break;
                }
            }
        }
        ArrayList<Pair<Integer, String>> check = symbol.kind == KIND_VARIABLE ? data.k(javaName) : data.j(javaName);
        boolean stored = false;
        if (check != null) for (Pair<Integer, String> p : check) if (newName.equals(p.second)) stored = true;
        if (!replaced || !stored) {
            if (symbol.kind == KIND_VARIABLE) {
                data.p(javaName, symbol.name);
                data.c(javaName, symbol.type, newName);
            } else {
                data.o(javaName, symbol.name);
                data.b(javaName, symbol.type, newName);
            }
        }
        data.k();
        return changed;
    }

    private static String replaceWord(String text, String word, String replacement) {
        return Pattern.compile("(?<![A-Za-z0-9_$])" + Pattern.quote(word) + "(?![A-Za-z0-9_$])")
                .matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
    }

    // ------------------------------------------------------------------ delete

    public void delete(Symbol symbol) {
        switch (symbol.kind) {
            case KIND_VARIABLE -> data.p(javaName, symbol.name);
            case KIND_LIST -> data.o(javaName, symbol.name);
            default -> data.n(javaName, symbol.name);
        }
        data.k();
    }

    public static String typeName(Symbol symbol) {
        if (symbol.kind == KIND_MOREBLOCK) {
            String type = ReturnMoreblockManager.getMbType(symbol.spec == null ? "" : symbol.spec);
            return "More Block" + ("void".equals(type) ? "" : " → " + type);
        }
        String base = switch (symbol.type) {
            case 0 -> "Boolean";
            case 1 -> "Number";
            case 2 -> "String";
            case 3 -> "Map";
            default -> "Custom";
        };
        return symbol.kind == KIND_LIST ? "List " + base : base;
    }
}
