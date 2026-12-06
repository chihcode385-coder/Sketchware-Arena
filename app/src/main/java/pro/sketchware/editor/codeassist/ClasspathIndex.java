package pro.sketchware.editor.codeassist;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Class / package index over a list of JARs (android.jar, libraries), and the byte source of the
 * name environment. Plays the role of CodeAssist's {@code JdtEnvironmentCache} + class-name index:
 * built once per classpath and shared by every completion request.
 */
public final class ClasspathIndex {

    private static final Map<String, ClasspathIndex> CACHE = new HashMap<>();

    /** binary name of every top-level class ("android/widget/Button") → its jar */
    private final Map<String, File> topLevelClasses = new HashMap<>();
    /** simple name → fully-qualified names */
    private final Map<String, List<String>> bySimpleName = new HashMap<>();
    /** package → simple names of its top-level types */
    private final Map<String, List<String>> packageTypes = new HashMap<>();
    private final Set<String> packages = new HashSet<>();
    private final LinkedHashMap<File, ZipFile> openJars = new LinkedHashMap<>(16, 0.75f, true);

    private ClasspathIndex(List<File> jars) {
        for (File jar : jars) index(jar);
        for (List<String> list : bySimpleName.values()) Collections.sort(list);
    }

    public static synchronized ClasspathIndex get(List<File> jars) {
        StringBuilder key = new StringBuilder();
        for (File jar : jars) key.append(jar.getAbsolutePath()).append(':').append(jar.lastModified()).append(';');
        ClasspathIndex index = CACHE.get(key.toString());
        if (index == null) {
            if (CACHE.size() > 3) {
                for (ClasspathIndex old : CACHE.values()) old.close();
                CACHE.clear();
            }
            index = new ClasspathIndex(jars);
            CACHE.put(key.toString(), index);
        }
        return index;
    }

    private void index(File jar) {
        if (!jar.isFile()) return;
        try (ZipFile zip = new ZipFile(jar)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                String binary = name.substring(0, name.length() - 6);
                int slash = binary.lastIndexOf('/');
                String pkg = slash < 0 ? "" : binary.substring(0, slash).replace('/', '.');
                addPackage(pkg);
                String simple = binary.substring(slash + 1);
                if (simple.indexOf('$') >= 0 || simple.equals("package-info") || simple.equals("module-info")) continue;
                if (topLevelClasses.containsKey(binary)) continue;
                topLevelClasses.put(binary, jar);
                if (isHiddenPackage(pkg)) continue;
                String fqn = pkg.isEmpty() ? simple : pkg + "." + simple;
                bySimpleName.computeIfAbsent(simple, k -> new ArrayList<>(1)).add(fqn);
                packageTypes.computeIfAbsent(pkg, k -> new ArrayList<>()).add(simple);
            }
        } catch (IOException ignored) {
        }
    }

    private static boolean isHiddenPackage(String pkg) {
        return pkg.startsWith("com.android.internal") || pkg.startsWith("sun.") || pkg.startsWith("jdk.internal")
                || pkg.startsWith("kotlin.jvm.internal") || pkg.contains(".internal.") || pkg.endsWith(".internal");
    }

    private void addPackage(String pkg) {
        while (!pkg.isEmpty() && packages.add(pkg)) {
            int dot = pkg.lastIndexOf('.');
            pkg = dot < 0 ? "" : pkg.substring(0, dot);
        }
    }

    public boolean isEmpty() {
        return topLevelClasses.isEmpty();
    }

    public boolean isPackage(String pkg) {
        return packages.contains(pkg);
    }

    public boolean hasType(String fqn) {
        return topLevelClasses.containsKey(fqn.replace('.', '/'));
    }

    /**
     * @param binaryName e.g. {@code android/view/View$OnClickListener}
     */
    public synchronized byte[] classBytes(String binaryName) {
        int dollar = binaryName.indexOf('$');
        File jar = topLevelClasses.get(dollar > 0 ? binaryName.substring(0, dollar) : binaryName);
        if (jar == null) return null;
        try {
            ZipFile zip = openJars.get(jar);
            if (zip == null) {
                zip = new ZipFile(jar);
                openJars.put(jar, zip);
                if (openJars.size() > 24) {
                    Map.Entry<File, ZipFile> eldest = openJars.entrySet().iterator().next();
                    if (eldest.getKey() != jar) {
                        try {
                            eldest.getValue().close();
                        } catch (IOException ignored) {
                        }
                        openJars.remove(eldest.getKey());
                    }
                }
            }
            ZipEntry entry = zip.getEntry(binaryName + ".class");
            if (entry == null) return null;
            try (InputStream in = zip.getInputStream(entry)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(256, entry.getSize()));
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                return out.toByteArray();
            }
        } catch (IOException e) {
            return null;
        }
    }

    /** Fully-qualified names of public types whose simple name matches {@code prefix} (prefix / camel hump). */
    public List<String> findTypes(String prefix, int limit) {
        List<String> exact = new ArrayList<>();
        List<String> starts = new ArrayList<>();
        List<String> fuzzy = new ArrayList<>();
        PrefixMatcher matcher = new PrefixMatcher(prefix);
        for (Map.Entry<String, List<String>> e : bySimpleName.entrySet()) {
            String simple = e.getKey();
            int grade = matcher.grade(simple);
            if (grade == PrefixMatcher.NONE || grade == PrefixMatcher.SUBSTRING) continue;
            if (grade == PrefixMatcher.HUMP && prefix.length() < 2) continue;
            List<String> target = grade == PrefixMatcher.EXACT ? exact
                    : grade == PrefixMatcher.PREFIX || grade == PrefixMatcher.PREFIX_CI ? starts : fuzzy;
            target.addAll(e.getValue());
        }
        Collections.sort(starts, (a, b) -> {
            int cmp = Integer.compare(simpleName(a).length(), simpleName(b).length());
            return cmp != 0 ? cmp : Integer.compare(packageRank(a), packageRank(b));
        });
        Collections.sort(fuzzy, (a, b) -> Integer.compare(simpleName(a).length(), simpleName(b).length()));
        List<String> out = new ArrayList<>();
        for (List<String> group : java.util.Arrays.asList(exact, starts, fuzzy)) {
            for (String fqn : group) {
                if (out.size() >= limit) return out;
                if (isPublic(fqn)) out.add(fqn);
            }
        }
        return out;
    }

    /** android / androidx / java.util first */
    private static int packageRank(String fqn) {
        if (fqn.startsWith("android.widget.") || fqn.startsWith("android.view.") || fqn.startsWith("java.util.")
                || fqn.startsWith("android.content.") || fqn.startsWith("android.os.") || fqn.startsWith("java.lang.")) return 0;
        if (fqn.startsWith("android.") || fqn.startsWith("androidx.") || fqn.startsWith("com.google.android.material.")) return 1;
        if (fqn.startsWith("java.")) return 2;
        return 3;
    }

    private final Map<String, Boolean> publicCache = new HashMap<>();

    /** Top-level type is public (package-private classes can't be used from another package). */
    public boolean isPublic(String fqn) {
        synchronized (publicCache) {
            Boolean cached = publicCache.get(fqn);
            if (cached != null) return cached;
        }
        boolean result = true;
        byte[] bytes = classBytes(fqn.replace('.', '/'));
        if (bytes != null && bytes.length > 10) {
            // access_flags follow the constant pool: walk it
            try {
                result = (accessFlags(bytes) & 0x0001) != 0;
            } catch (RuntimeException ignored) {
            }
        }
        synchronized (publicCache) {
            publicCache.put(fqn, result);
        }
        return result;
    }

    private static int accessFlags(byte[] b) {
        int count = u2(b, 8);
        int i = 10;
        for (int k = 1; k < count; k++) {
            int tag = b[i] & 0xff;
            switch (tag) {
                case 1 -> i += 3 + u2(b, i + 1);
                case 3, 4, 9, 10, 11, 12, 17, 18 -> i += 5;
                case 5, 6 -> {
                    i += 9;
                    k++;
                }
                case 7, 8, 16, 19, 20 -> i += 3;
                case 15 -> i += 4;
                default -> throw new IllegalStateException("bad constant pool tag " + tag);
            }
        }
        return u2(b, i);
    }

    private static int u2(byte[] b, int i) {
        return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff);
    }

    public List<String> typesNamed(String simpleName) {
        List<String> list = bySimpleName.get(simpleName);
        return list == null ? Collections.emptyList() : list;
    }

    public List<String> typesInPackage(String pkg) {
        List<String> list = packageTypes.get(pkg);
        return list == null ? Collections.emptyList() : list;
    }

    public List<String> subPackages(String pkg) {
        List<String> out = new ArrayList<>();
        String prefix = pkg.isEmpty() ? "" : pkg + ".";
        for (String p : packages) {
            if (p.startsWith(prefix) && p.indexOf('.', prefix.length()) < 0 && p.length() > prefix.length()) {
                out.add(p.substring(prefix.length()));
            }
        }
        Collections.sort(out);
        return out;
    }

    static String simpleName(String fqn) {
        return fqn.substring(fqn.lastIndexOf('.') + 1);
    }

    private synchronized void close() {
        for (ZipFile zip : openJars.values()) {
            try {
                zip.close();
            } catch (IOException ignored) {
            }
        }
        openJars.clear();
    }
}
