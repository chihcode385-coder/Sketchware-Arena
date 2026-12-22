package pro.sketchware.inspector;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Best-effort textual references, NOT a runtime event-to-source map. Lines belong to the displayed reconstructed Java or approximate Kotlin. */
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

    /** Recomputed on the displayed language: Java/Kotlin lines are never reused across conversion. */
    static String query(String code, String name, int id) {
        Set<String> parts = new LinkedHashSet<>();
        parts.add(query(name, id));
        Set<String> views = new LinkedHashSet<>();
        Set<String> ids = new LinkedHashSet<>();
        Pattern resource = Pattern.compile(query(name, id));
        Pattern assignment = Pattern.compile("(?<![\\w$])(?:this\\.)?([\\w$]+)(?:\\s*:\\s*[\\w$?.<>]+)?\\s*=\\s*([^;]+)");
        String[] lines = code.split("\n", -1);
        for (String line : lines) {
            if (line.startsWith("// ── Inspector source:")) ids.clear();
            Matcher m = assignment.matcher(line);
            if (!m.find()) continue;
            String variable = m.group(1);
            String value = m.group(2);
            boolean lookup = value.matches(".*(?:findViewById|findChildViewById)\\s*(?:<[^>]+>)?\\s*\\(.*");
            boolean matches = resource.matcher(value).find();
            if (lookup && !matches) for (String alias : ids) {
                if (Pattern.compile("(?<![\\w$])" + Pattern.quote(alias) + "(?![\\w$])").matcher(value).find()) { matches = true; break; }
            }
            if (matches && lookup && views.size() < 64) views.add(variable);
            else if (matches && !lookup && ids.size() < 64) ids.add(variable);
            else ids.remove(variable);
        }
        // Track all direct uses, not only click registration: setText/getText/visibility, callbacks,
        // property reads/writes, and passing a View to another function. Scoping remains best-effort.
        for (String variable : views)
            parts.add("(?<![\\w$.])(?:this\\.)?" + Pattern.quote(variable) + "(?![\\w$])");
        // Provenance comments are generated from the sliced DEX, including constructor parameter -> field mapping.
        // Match real binding fields, not an assumed snake_case -> camelCase resource-name conversion.
        Pattern binding = Pattern.compile("(?m)^// Inspector ViewBinding: " + id + " [\\w.$]+\\.([\\w$]+)$");
        if (id != 0) {
            Matcher m = binding.matcher(code);
            int count = 0;
            while (m.find() && count++ < 64)
                parts.add("\\.\\s*" + Pattern.quote(m.group(1)) + "(?![\\w$])");
        }
        // Simple aliases of the proven View/binding field (not arbitrary function return values).
        for (int pass = 0; pass < 2 && views.size() < 64; pass++) {
            List<String> objectParts = new ArrayList<>(parts);
            objectParts.remove(query(name, id));
            if (objectParts.isEmpty()) break;
            Pattern known = Pattern.compile(String.join("|", objectParts));
            boolean changed = false;
            for (String line : lines) {
                Matcher assignmentMatch = assignment.matcher(line);
                if (!assignmentMatch.find()) continue;
                String variable = assignmentMatch.group(1);
                String value = assignmentMatch.group(2).trim().replaceFirst("^\\([\\w$.<>?]+\\)\\s*", "");
                if (!value.matches("(?:this\\.)?[\\w$]+(?:\\.[\\w$]+)*[!\\s]*") || !known.matcher(value).find()) continue;
                if (views.add(variable)) {
                    parts.add("(?<![\\w$.])(?:this\\.)?" + Pattern.quote(variable) + "(?![\\w$])");
                    changed = true;
                }
                if (views.size() >= 64) break;
            }
            if (!changed) break;
        }
        return String.join("|", parts);
    }

    static List<Match> find(String code, String name, int id) {
        String[] lines = code.split("\n", -1);
        Pattern references = Pattern.compile(query(code, name, id));
        Set<Integer> hits = new LinkedHashSet<>();
        for (int i = 0; i < lines.length; i++) if (references.matcher(lines[i]).find()) hits.add(i);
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
