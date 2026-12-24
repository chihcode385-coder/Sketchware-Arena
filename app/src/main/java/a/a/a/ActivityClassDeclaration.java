package a.a.a;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.EventBean;
import java.util.*;

/** Class-header events contain literal source only; they never run as lifecycle methods. */
public final class ActivityClassDeclaration {
    private ActivityClassDeclaration() { }
    public static boolean isHeader(String event) { return "extends".equals(event) || "implements".equals(event); }

    public static void validateBlocks(List<BlockBean> blocks) {
        if (blocks == null) return;
        for (BlockBean block : blocks) {
            if (!"addSourceDirectly".equals(block.opCode) || block.parameters == null || block.parameters.size() != 1
                    || block.subStack1 >= 0 || block.subStack2 >= 0 || block.parameters.get(0) == null
                    || block.parameters.get(0).matches("@\\d+")) {
                throw new IllegalArgumentException("extends / implements accept Add source directly blocks with literal text only");
            }
        }
        ordered(blocks); // Reject broken/multiple chains instead of silently dropping blocks.
    }

    public static String read(eC model, String screen, String event) {
        List<EventBean> events = model.i.get(screen);
        if (events == null) return "";
        List<String> values = new ArrayList<>();
        for (EventBean item : events) if (item.eventType == EventBean.EVENT_TYPE_ACTIVITY && event.equals(item.eventName)) {
            var map = model.d.get(screen);
            List<BlockBean> blocks = map == null ? null : map.get(item.targetId + "_" + event);
            validateBlocks(blocks);
            if (blocks != null) for (BlockBean block : ordered(blocks)) {
                String value = block.parameters.get(0).trim().replaceFirst("^(?:extends|implements)\\s+", "").trim();
                if (!value.isEmpty()) values.add(value);
            }
        }
        String value = String.join("implements".equals(event) ? ", " : "\n", values);
        if (value.indexOf('{') >= 0 || value.indexOf('}') >= 0 || value.indexOf(';') >= 0)
            throw new IllegalArgumentException(event + ": enter only a superclass/interface declaration, not a class or method body");
        return value;
    }

    public static String javaSuperclass(eC model, String screen, String fallback) {
        String value = read(model, screen, "extends");
        if (value.isEmpty()) return fallback;
        if (value.endsWith("()")) value = value.substring(0, value.length() - 2).trim();
        if (value.contains("(")) throw new IllegalArgumentException("Java extends cannot contain constructor arguments");
        return value;
    }

    public static String javaInterfaces(eC model, String screen) {
        String value = read(model, screen, "implements");
        return value.isEmpty() ? "" : " implements " + value;
    }

    public static String kotlinSupertypes(eC model, String screen, String fallback) {
        String superclass = read(model, screen, "extends");
        if (superclass.isEmpty()) superclass = fallback;
        else if (!superclass.contains("(")) superclass = kotlinType(superclass) + "()";
        String interfaces = read(model, screen, "implements");
        if (interfaces.isEmpty()) return superclass;
        List<String> converted=new ArrayList<>();int depth=0,from=0;
        for(int i=0;i<interfaces.length();i++){
            char c=interfaces.charAt(i);
            if(c=='<'||c=='('||c=='[')depth++;
            else if(c=='>'||c==')'||c==']')depth--;
            else if(c==','&&depth==0){converted.add(kotlinType(interfaces.substring(from,i)));from=i+1;}
        }
        converted.add(kotlinType(interfaces.substring(from)));
        return superclass + ", " + String.join(", ",converted);
    }

    // Class-header text can already be Kotlin. Do not rewrite native read-only Map/List/Set
    // into mutable types: that changes interface method contracts. Only boxed scalar aliases need mapping.
    private static String kotlinType(String source) {
        if(source.matches("(?s).*\\bby\\s+.*"))return source.trim();
        var matcher=java.util.regex.Pattern.compile("(?<![\\w.])(?:java\\.lang\\.)?(Integer|Character|Object|Void)\\b").matcher(source);
        StringBuffer out=new StringBuffer();
        while(matcher.find())matcher.appendReplacement(out,switch(matcher.group(1)){
            case "Integer"->"Int";case "Character"->"Char";case "Object"->"Any";default->"Unit";
        });
        matcher.appendTail(out);return out.toString().trim();
    }

    private static List<BlockBean> ordered(List<BlockBean> blocks) {
        if (blocks.isEmpty()) return Collections.emptyList();
        Map<String, BlockBean> ids = new LinkedHashMap<>(); Set<String> referenced = new HashSet<>();
        for (BlockBean block : blocks) {
            if (ids.put(block.id, block) != null) throw new IllegalArgumentException("Duplicate class-header block ID");
            if (block.nextBlock >= 0) referenced.add(String.valueOf(block.nextBlock));
        }
        List<BlockBean> heads = new ArrayList<>();
        for (BlockBean block : blocks) if (!referenced.contains(block.id)) heads.add(block);
        if (heads.size() != 1) throw new IllegalArgumentException("Connect all class-header source blocks in one chain");
        List<BlockBean> ordered = new ArrayList<>(); Set<String> visited = new HashSet<>(); BlockBean next = heads.get(0);
        while (next != null && visited.add(next.id)) {
            ordered.add(next);
            if (next.nextBlock < 0) { next = null; break; }
            next = ids.get(String.valueOf(next.nextBlock));
            if (next == null) throw new IllegalArgumentException("Missing class-header block");
        }
        if (next != null || ordered.size() != blocks.size()) throw new IllegalArgumentException("Disconnected/cyclic class-header blocks");
        return ordered;
    }
}
