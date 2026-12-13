package pro.sketchware.libraries.resolver;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds classes that two libraries of a project both contain (Gradle's "Duplicate class … found in modules …"). Two
 * copies either break the DEX merge ("Type … is defined multiple times") or, when they end up in different DEX files,
 * one of them is silently ignored at runtime.
 */
public final class DuplicateClasses {

    /** Two libraries with the same classes. */
    public static final class Clash {
        public final String first;
        public final String second;
        public final List<String> classes = new ArrayList<>();

        Clash(String first, String second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public String toString() {
            return first + " ⟷ " + second + ": " + classes.size() + " classes, e.g. " + classes.get(0);
        }
    }

    private DuplicateClasses() {
    }

    /**
     * @param jars library name → its classes.jar (iteration order = priority, e.g. local libraries before built-in ones)
     */
    public static List<Clash> find(Map<String, File> jars) {
        Map<String, String> owner = new HashMap<>();
        Map<String, Clash> clashes = new LinkedHashMap<>();
        for (Map.Entry<String, File> library : jars.entrySet()) {
            File jar = library.getValue();
            if (jar == null || !jar.isFile()) continue;
            try (ZipFile zip = new ZipFile(jar)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("module-info.class")
                            || name.endsWith("package-info.class")) {
                        continue;
                    }
                    String className = name.substring(0, name.length() - ".class".length()).replace('/', '.');
                    String previous = owner.putIfAbsent(className, library.getKey());
                    if (previous != null && !previous.equals(library.getKey())) {
                        String key = previous + "\n" + library.getKey();
                        Clash clash = clashes.get(key);
                        if (clash == null) {
                            clash = new Clash(previous, library.getKey());
                            clashes.put(key, clash);
                        }
                        clash.classes.add(className);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return new ArrayList<>(clashes.values());
    }

    /** "Duplicate class x.y.Z found in libraries a and b (+N more)" lines for the build log. */
    public static String describe(List<Clash> clashes) {
        StringBuilder sb = new StringBuilder();
        for (Clash c : clashes) {
            sb.append("Duplicate class ").append(c.classes.get(0)).append(" found in libraries ").append(c.first)
                    .append(" and ").append(c.second);
            if (c.classes.size() > 1) sb.append(" (+").append(c.classes.size() - 1).append(" more classes)");
            sb.append('\n');
        }
        return sb.toString();
    }
}
