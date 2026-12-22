package pro.sketchware.inspector;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Best-effort textual references, NOT a runtime event-to-source map. Lines are decompiled Java lines. */
final class CodeReferences {
    static final class Match {
        final int line;
        final String excerpt;
        Match(int line, String excerpt) { this.line = line; this.excerpt = excerpt; }
    }

    static String query(String name, int id) {
        List<String> parts = new ArrayList<>();
        if (name != null && name.matches("[a-zA-Z_][a-zA-Z_0-9]*"))
            parts.add("\\bR\\.id\\." + Pattern.quote(name) + "\\b");
        if (id != 0) {
            parts.add("(?<![\\w.])" + id + "(?![\\w.])");
            parts.add("(?i)(?<![\\w.])0x0*" + Integer.toHexString(id) + "(?![\\w.])");
        }
        return parts.isEmpty() ? "(?!)" : String.join("|", parts);
    }

    static List<Match> find(String code, String name, int id) {
        String[] lines = code.split("\n", -1);
        Pattern resource = Pattern.compile(query(name, id));
        Set<String> variables = new LinkedHashSet<>();
        Set<Integer> hits = new LinkedHashSet<>();
        Pattern assignment = Pattern.compile("(?:this\\.)?([\\w$]+)\\s*=\\s*[^;]*findViewById\\s*\\(");
        for (int i = 0; i < lines.length; i++) {
            if (!resource.matcher(lines[i]).find()) continue;
            hits.add(i);
            Matcher m = assignment.matcher(lines[i]);
            if (m.find()) variables.add(m.group(1));
        }
        // Follow simple fields/locals bound by findViewById. ViewBinding, aliases, reflection, and code in
        // other classes cannot be resolved reliably here; the UI explicitly calls these candidate contexts.
        for (String variable : variables) {
            Pattern listener = Pattern.compile("(?<![\\w$])(?:this\\.)?" + Pattern.quote(variable)
                    + "\\s*\\.\\s*setOn\\w*Listener\\s*\\(");
            for (int i = 0; i < lines.length; i++) if (listener.matcher(lines[i]).find()) hits.add(i);
        }
        List<Integer> ordered = new ArrayList<>(hits);
        java.util.Collections.sort(ordered);
        List<Match> result = new ArrayList<>();
        int covered = -1;
        for (int hit : ordered) {
            if (hit <= covered) continue;
            int start = Math.max(0, hit - 3);
            int end = Math.min(lines.length - 1, hit + 5);
            // Include inline lambdas/anonymous click listeners, with a strict display bound.
            if (lines[hit].contains("Listener") || lines[hit].contains("->")) {
                int depth = 0;
                boolean opened = false;
                for (int j = hit; j < lines.length && j <= hit + 100; j++) {
                    // Braces in string literals can defeat this heuristic; the full class is always available.
                    for (char c : lines[j].toCharArray()) {
                        if (c == '{') { depth++; opened = true; }
                        if (c == '}') depth--;
                    }
                    end = Math.max(end, j);
                    if (opened && depth <= 0 || !opened && lines[j].trim().endsWith(";")) break;
                }
            }
            StringBuilder excerpt = new StringBuilder();
            for (int j = start; j <= end && excerpt.length() < 32000; j++) {
                String line = lines[j].length() > 4000 ? lines[j].substring(0, 4000) + " …" : lines[j];
                excerpt.append(j + 1).append(hits.contains(j) ? "  ▶ " : "    ").append(line).append('\n');
            }
            result.add(new Match(hit + 1, excerpt.toString()));
            covered = end;
            if (result.size() >= 20) break;
        }
        return result;
    }
}
