package pro.sketchware.importer;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Locates the Activity's content layout, not an arbitrary dialog/adapter resource in its source. */
final class ActivityLayoutDetector {
    private static final String RESOURCE = "(?<![\\w$])(?:[\\w$]+\\s*\\.\\s*)*R\\s*\\.\\s*layout\\s*\\.\\s*(\\w+)";
    private static final Pattern LAYOUT = Pattern.compile(RESOURCE);
    private static final Pattern CONTENT = Pattern.compile("\\bsetContentView\\s*(?:<[^;{}()]+>)?\\s*\\(");
    private static final Pattern BINDING = Pattern.compile("\\b(\\w+)Binding\\b");

    private ActivityLayoutDetector() { }

    static String detect(String source, Set<String> available, String fileName, String simpleName) {
        // Keep offsets and punctuation, but ignore comments and Java/Kotlin strings (including raw strings).
        String code = new String(SourceActivityConverter.mask(source == null ? "" : source, true));
        Matcher content = CONTENT.matcher(code);
        while (content.find()) {
            // A dialog's setContentView is not the Activity's layout.
            String before = code.substring(0, content.start()).replaceAll("\\s+$", "");
            Matcher receiver = Pattern.compile("([\\w$.]+)\\s*\\.\\s*$").matcher(before);
            if (before.endsWith(".") && !receiver.find()) continue;
            receiver.reset();
            if (receiver.find()) {
                String owner = receiver.group(1);
                if (!owner.equals("this") && !owner.equals("super") && !owner.endsWith("DataBindingUtil")) continue;
            }
            int end = closingParen(code, content.end() - 1);
            if (end < 0) continue;
            String expression = code.substring(content.end(), end);
            String found = uniqueResource(expression);
            if (LAYOUT.matcher(expression).find()) return found; // Ambiguous content IDs must not become a naming guess.
            // View overloads may pass a second LayoutParams argument; it is not part of the view expression.
            expression = firstArgument(expression);
            Set<String> inlineBindings = new LinkedHashSet<>();
            Matcher inline = Pattern.compile("\\b(\\w+Binding)\\s*\\.\\s*(?:inflate|bind)\\s*\\(").matcher(expression);
            while (inline.find()) addBinding(inlineBindings, inline.group(1), available);
            if (inlineBindings.size() == 1) return inlineBindings.iterator().next();
            // setContentView(binding.root), setContentView(binding.getRoot()), or an inflated View variable.
            Matcher variable = Pattern.compile("^\\s*(?:this\\s*\\.\\s*)?(\\w+)\\s*(?:!!\\s*)?(?:\\??\\.\\s*(?:root|getRoot\\s*\\(\\s*\\)))?\\s*$").matcher(expression);
            if (variable.matches()) {
                found = variableLayout(code, variable.group(1), available);
                if (found != null) return found;
            }
        }
        // Kotlin Activity(R.layout.foo) constructor, scoped to this class's header.
        Matcher header = Pattern.compile("\\bclass\\s+" + Pattern.quote(simpleName) + "\\b([^{};]*)").matcher(code);
        if (header.find()) {
            Matcher constructor = Pattern.compile("\\b\\w*Activity\\s*\\(\\s*(" + RESOURCE + ")\\s*\\)").matcher(header.group(1));
            if (constructor.find()) {
                String found = uniqueResource(constructor.group(1));
                if (found != null) return found;
            }
        }
        String base = AndroidProjectScanner.toSketchwareFileName(simpleName);
        for (String guess : new String[]{"activity_" + base, "activity_" + fileName, base, fileName}) {
            if (available.contains(guess)) return guess;
        }
        return null;
    }

    private static String variableLayout(String code, String variable, Set<String> available) {
        String name = Pattern.quote(variable);
        Set<String> candidates = new LinkedHashSet<>();
        // Java typed fields/locals and Kotlin explicit property types.
        Matcher typed = Pattern.compile("\\b(\\w+Binding)\\s+" + name + "\\b|\\b" + name + "\\s*:\\s*([\\w.]+Binding)\\b").matcher(code);
        while (typed.find()) addBinding(candidates, typed.group(1) == null ? typed.group(2) : typed.group(1), available);
        // Java assignment, Kotlin inferred/delegated property, generic viewBinding<T>(), and Binding::inflate.
        Matcher assignment = Pattern.compile("\\b" + name + "\\s*(?::\\s*[\\w.<>?]+\\s*)?(?:=(?!=)|by\\b)\\s*").matcher(code);
        while (assignment.find()) {
            int end = expressionEnd(code, assignment.end());
            String expression = code.substring(assignment.end(), end);
            String resource = uniqueResource(expression);
            // A bare resource ID or inflation result may be passed to setContentView.
            if (resource != null && (LAYOUT.matcher(expression.trim()).matches()
                    || Pattern.compile("\\binflate\\s*(?:<[^;{}()]+>)?\\s*\\(").matcher(expression).find())) candidates.add(resource);
            Matcher binding = BINDING.matcher(expression);
            while (binding.find()) addBinding(candidates, binding.group(), available);
        }
        return candidates.size() == 1 ? candidates.iterator().next() : null;
    }

    private static void addBinding(Set<String> candidates, String type, Set<String> available) {
        int dot = type.lastIndexOf('.');
        if (dot >= 0) type = type.substring(dot + 1);
        if (!type.endsWith("Binding")) return;
        type = type.substring(0, type.length() - "Binding".length());
        // Android's binding class generation collapses underscores/capitalizes words. Compare that
        // direction instead of splitting capitals (which loses names such as activity_u_r_l).
        for (String layout : available) {
            StringBuilder binding = new StringBuilder();
            for (String word : layout.split("_")) if (!word.isEmpty()) {
                binding.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
            }
            if (type.contentEquals(binding)) candidates.add(layout);
        }
    }

    private static String uniqueResource(String expression) {
        Set<String> names = new LinkedHashSet<>();
        Matcher resource = LAYOUT.matcher(expression);
        while (resource.find()) names.add(resource.group(1));
        return names.size() == 1 ? names.iterator().next() : null;
    }

    private static String firstArgument(String expression) {
        int depth = 0;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == ',' && depth == 0) return expression.substring(0, i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
        }
        return expression;
    }

    private static int closingParen(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }

    private static int expressionEnd(String code, int start) {
        int depth = 0;
        for (int i = start; i < code.length(); i++) {
            char c = code.charAt(i);
            if (depth == 0 && (c == ';' || c == '\n' || c == '\r' || c == '}')) return i;
            if (c == '(' || c == '[' || c == '{' || c == '<') depth++;
            else if (c == ')' || c == ']' || c == '}' || c == '>') depth = Math.max(0, depth - 1);
        }
        return code.length();
    }
}
