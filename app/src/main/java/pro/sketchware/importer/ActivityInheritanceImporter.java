package pro.sketchware.importer;

import com.besome.sketch.beans.EventBean;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import java.util.*;
import java.util.regex.*;

/** Preserve class inheritance as editable, literal-source class-header events. */
final class ActivityInheritanceImporter {
    private ActivityInheritanceImporter() { }
    static void javaTypes(ClassOrInterfaceDeclaration type, JavaLogicConverter.Result result, JavaLogicConverter.Context context) {
        if (!type.getExtendedTypes().isEmpty()) add(result, "extends", JavaLogicConverter.rewriteReferences(type.getExtendedTypes().get(0).toString(), context.fqcnRenames, context.classRenames));
        if (!type.getImplementedTypes().isEmpty()) add(result, "implements", JavaLogicConverter.rewriteReferences(String.join(", ", type.getImplementedTypes().stream().map(Object::toString).toList()), context.fqcnRenames, context.classRenames));
    }
    static void header(String header, boolean kotlin, JavaLogicConverter.Result result) {
        if (!kotlin) {
            Matcher parent = Pattern.compile("\\bextends\\s+(.+?)(?=\\bimplements\\b|$)", Pattern.DOTALL).matcher(header);
            if (parent.find()) add(result, "extends", parent.group(1).trim());
            Matcher interfaces = Pattern.compile("\\bimplements\\s+(.+)$", Pattern.DOTALL).matcher(header);
            if (interfaces.find()) add(result, "implements", interfaces.group(1).trim());
            return;
        }
        String masked = new String(SourceActivityConverter.mask(header, true));
        int colon = topLevelColon(masked);
        if (colon < 0) return;
        String types = header.substring(colon + 1).trim();
        Matcher where = Pattern.compile("\\s+where\\s+").matcher(new String(SourceActivityConverter.mask(types, true)));
        if (where.find()) {
            result.warnings.add("Activity generic where constraints require manual class-header review");
            types = types.substring(0, where.start()).trim();
        }
        List<String> interfaces = new ArrayList<>(); boolean parent = false;
        for (String entry : splitTypes(types)) {
            if (!parent && constructor(entry)) {
                // The Designer/onCreate now owns layout inflation; do not inflate the old resource again.
                entry = entry.replaceFirst("^((?:[\\w.]+\\.)?(?:Activity|AppCompatActivity|ComponentActivity|FragmentActivity))\\s*\\(\\s*(?:[\\w.]+\\.)?R\\s*\\.\\s*layout\\s*\\.\\s*\\w+\\s*\\)$", "$1()");
                add(result, "extends", entry); parent = true;
            } else interfaces.add(entry);
        }
        if (!interfaces.isEmpty()) add(result, "implements", String.join(", ", interfaces));
    }
    private static boolean constructor(String type) {
        int generic = 0;
        for (char c : new String(SourceActivityConverter.mask(type, true)).toCharArray()) {
            if (c == '<') generic++;
            else if (c == '>') generic--;
            else if (c == '(' && generic == 0) return true;
        }
        return false;
    }
    private static int topLevelColon(String code) {
        int parens = 0, generic = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') parens++; else if (c == ')') parens--;
            else if (c == '<') generic++; else if (c == '>') generic--;
            else if (c == ':' && parens == 0 && generic == 0) return i;
        }
        return -1;
    }
    private static List<String> splitTypes(String types) {
        String code = new String(SourceActivityConverter.mask(types, true));
        List<String> out = new ArrayList<>(); int parens = 0, generic = 0, brackets = 0, from = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') parens++; else if (c == ')') parens--;
            else if (c == '<') generic++; else if (c == '>') generic--;
            else if (c == '[') brackets++; else if (c == ']') brackets--;
            else if (c == ',' && parens == 0 && generic == 0 && brackets == 0) { out.add(types.substring(from, i).trim()); from = i + 1; }
        }
        if (!types.substring(from).trim().isEmpty()) out.add(types.substring(from).trim());
        return out;
    }
    private static void add(JavaLogicConverter.Result result, String event, String source) {
        JavaLogicConverter.EventDef item = new JavaLogicConverter.EventDef();
        item.bean = new EventBean(EventBean.EVENT_TYPE_ACTIVITY, -1, event, event);
        var sink = new JavaLogicConverter.BlockSink();
        sink.add("addSourceDirectly", " ", "", "add source directly %s.inputOnly", source.startsWith("@") ? " " + source : source);
        item.blocks = sink.blocks; result.events.add(item);
        result.notes.add("Activity " + event + " retained in Logic > " + event);
    }
}
