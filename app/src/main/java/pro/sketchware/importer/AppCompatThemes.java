package pro.sketchware.importer;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Screens imported from Android Studio become Sketchware activities, which are AppCompatActivity subclasses. New
 * Android Studio projects (Compose template) use a framework theme ({@code parent="android:Theme.Material.Light.NoActionBar"}),
 * which makes AppCompatActivity crash with "You need to use a Theme.AppCompat theme". The app / activity themes of the
 * manifest (and the styles they extend) that end in a framework theme are switched to the matching
 * {@code Theme.AppCompat.*} theme; their items (android:statusBarColor, ...) stay valid.
 * <p>
 * Pure Java (no Android APIs) so it can be tested on the JVM.
 */
public final class AppCompatThemes {

    private static final Pattern STYLE_TAG = Pattern.compile("<style\\b[^>]*>");
    private static final Pattern NAME = Pattern.compile("\\bname\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern PARENT = Pattern.compile("\\bparent\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern THEME_ATTR = Pattern.compile("android:theme\\s*=\\s*\"([^\"]+)\"");

    private AppCompatThemes() {
    }

    /**
     * Fixes the copied resources ({@code resDir} with values / values-night / ... folders).
     *
     * @return how many style definitions were changed
     */
    public static int fix(File manifest, List<AndroidProjectScanner.ActivityInfo> activities, File resDir) throws IOException {
        Set<String> referenced = new LinkedHashSet<>();
        if (manifest != null && manifest.isFile()) {
            Matcher m = THEME_ATTR.matcher(read(manifest));
            while (m.find()) addStyle(referenced, m.group(1));
        }
        if (activities != null) {
            for (AndroidProjectScanner.ActivityInfo a : activities) addStyle(referenced, a.theme);
        }
        return fix(referenced, resDir);
    }

    static int fix(Set<String> referenced, File resDir) throws IOException {
        if (referenced.isEmpty() || resDir == null || !resDir.isDirectory()) return 0;
        File[] dirs = resDir.listFiles(f -> f.isDirectory() && f.getName().startsWith("values"));
        if (dirs == null) return 0;
        /* style name → files defining it, and every parent it is declared with */
        Map<String, List<File>> files = new LinkedHashMap<>();
        Map<String, Set<String>> parents = new LinkedHashMap<>();
        Map<File, String> texts = new LinkedHashMap<>();
        for (File dir : dirs) {
            File[] xmls = dir.listFiles(f -> f.isFile() && f.getName().endsWith(".xml"));
            if (xmls == null) continue;
            for (File xml : xmls) {
                String text = read(xml);
                if (!text.contains("<style")) continue;
                texts.put(xml, text);
                Matcher tag = STYLE_TAG.matcher(text);
                while (tag.find()) {
                    Matcher name = NAME.matcher(tag.group());
                    if (!name.find()) continue;
                    Matcher parent = PARENT.matcher(tag.group());
                    files.computeIfAbsent(name.group(1), k -> new ArrayList<>()).add(xml);
                    parents.computeIfAbsent(name.group(1), k -> new LinkedHashSet<>()).add(parent.find() ? parent.group(1) : "");
                }
            }
        }

        Set<String> toFix = new LinkedHashSet<>();
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>(referenced);
        while (!queue.isEmpty()) {
            String style = queue.poll();
            if (!visited.add(style) || !parents.containsKey(style)) continue;
            for (String parent : parents.get(style)) {
                if (parent.isEmpty()) {
                    int dot = style.lastIndexOf('.');
                    if (dot > 0 && parents.containsKey(style.substring(0, dot))) queue.add(style.substring(0, dot));
                } else if (appCompatParent(parent) != null) {
                    toFix.add(style);
                } else if (!parent.startsWith("@android:") && !parent.startsWith("android:")) {
                    queue.add(parent.startsWith("@style/") ? parent.substring("@style/".length()) : parent);
                }
            }
        }

        int changed = 0;
        for (Map.Entry<File, String> entry : texts.entrySet()) {
            String text = entry.getValue();
            StringBuilder out = new StringBuilder();
            Matcher tag = STYLE_TAG.matcher(text);
            int last = 0;
            boolean fileChanged = false;
            while (tag.find()) {
                String t = tag.group();
                Matcher name = NAME.matcher(t);
                Matcher parent = PARENT.matcher(t);
                if (name.find() && toFix.contains(name.group(1)) && parent.find()) {
                    String replacement = appCompatParent(parent.group(1));
                    if (replacement != null) {
                        out.append(text, last, tag.start());
                        out.append(t, 0, parent.start(1)).append(replacement).append(t.substring(parent.end(1)));
                        last = tag.end();
                        fileChanged = true;
                        changed++;
                    }
                }
            }
            if (fileChanged) {
                out.append(text.substring(last));
                Files.write(entry.getKey().toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        return changed;
    }

    /**
     * The AppCompat theme for a framework theme parent ("android:Theme.Material.Light.NoActionBar" →
     * "Theme.AppCompat.Light.NoActionBar"), null if it isn't a framework theme.
     */
    public static String appCompatParent(String parent) {
        if (parent == null) return null;
        String p = parent.trim();
        if (p.startsWith("@android:style/")) p = p.substring("@android:style/".length());
        else if (p.startsWith("android:style/")) p = p.substring("android:style/".length());
        else if (p.startsWith("android:")) p = p.substring("android:".length());
        else return null;
        if (!p.equals("Theme") && !p.startsWith("Theme.")) return null;
        String base = p.contains("DayNight") ? "Theme.AppCompat.DayNight"
                : p.contains(".Light") ? "Theme.AppCompat.Light" : "Theme.AppCompat";
        if (p.contains("Dialog")) return base + ".Dialog";
        if (p.contains("NoActionBar") || p.contains("NoTitleBar") || p.contains("Fullscreen") || p.contains("Translucent")
                || p.contains("Wallpaper") || p.contains("NoDisplay")) {
            return base + ".NoActionBar";
        }
        return base;
    }

    /** A manifest android:theme value with a framework theme → the AppCompat one ("@style/Theme.AppCompat..."), else unchanged. */
    public static String manifestTheme(String value) {
        if (value == null) return null;
        String fixed = value.startsWith("@android:style/") ? appCompatParent(value) : null;
        return fixed == null ? value : "@style/" + fixed;
    }

    private static void addStyle(Set<String> styles, String reference) {
        if (reference == null) return;
        String r = reference.trim();
        if (r.startsWith("@style/")) styles.add(r.substring("@style/".length()));
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
