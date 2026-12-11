package pro.sketchware.ai.agent;

import android.content.Context;
import android.util.Pair;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.MapUtils;
import a.a.a.Ox;
import a.a.a.eC;
import a.a.a.hC;
import a.a.a.lC;
import a.a.a.yq;
import pro.sketchware.importer.CodeImportSheet;
import pro.sketchware.importer.JavaLogicConverter;
import pro.sketchware.importer.LayoutXmlConverter;
import pro.sketchware.managers.inject.InjectRootLayoutManager;
import pro.sketchware.tools.ViewBeanParser;

/**
 * Lets the AI agent change a Sketchware project the way a user would:
 * <ul>
 *     <li>{@code layouts/<screen>.xml}: the Designer layout of every screen as Android XML. Edited layouts are loaded
 *     back into the Designer (views keep their ids, so existing blocks keep working) instead of building the UI in code.</li>
 *     <li>{@code blocks/<Activity>.java}: Java logic that is converted into real blocks (events, More Blocks, onCreate,
 *     variables, components) instead of {@code addSourceDirectly} code.</li>
 * </ul>
 * Both are folded into the decrypted {@code view} / {@code logic} copies of the workspace, so they are applied (and can be
 * discarded) together with the rest of the agent's edits.
 */
final class AgentDesignBridge {

    static final String LAYOUTS = "layouts";
    static final String BLOCKS = "blocks";
    private static final String SYNCED = ".orig/synced";
    private static final Pattern CLASS_NAME = Pattern.compile("\\bclass\\s+(\\w+)");
    private static final Pattern ACTIVITY_CLASS = Pattern.compile(
            "\\bclass\\s+(\\w+)\\s+extends\\s+(?:[\\w.]+\\.)?(?:AppCompatActivity|Activity|FragmentActivity|ComponentActivity)\\b");
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern ROOT_TAG = Pattern.compile("<([A-Za-z][\\w.]*)[\\s>/]");
    private static final String LIVE_SNAPSHOT = ".orig/live-snapshot";
    /** Files of the workspace that aren't strays. */
    private static final Set<String> WORKSPACE_FILES = new HashSet<>(java.util.Arrays.asList(
            "logic", "view", "file", "library", "resource", "README.md", "AGENTS.md", LAYOUTS, BLOCKS));
    /** What {@link #adoptStrayFiles()} moved where (shown to the user / the AI). */
    private final List<String> adopted = new ArrayList<>();
    /** live files that didn't exist when the workspace was prepared (the AI created them) */
    private final Set<String> newLiveFiles = new HashSet<>();

    private final String scId;
    private final File dir;
    /** Root layouts of the edited layouts: written to the project only when the edits are applied. */
    private final Map<String, InjectRootLayoutManager.Root> pendingRoots = new LinkedHashMap<>();

    AgentDesignBridge(String scId, File dir) {
        this.scId = scId;
        this.dir = dir;
    }

    // ------------------------------------------------------------------ export

    /** Writes {@code layouts/<xml>} for every activity and custom view (from the decrypted view / file copies). */
    void export(Context context) {
        try {
            File layouts = new File(dir, LAYOUTS);
            if (!layouts.isDirectory() && !layouts.mkdirs()) return;
            File blocks = new File(dir, BLOCKS);
            //noinspection ResultOfMethodCallIgnored
            blocks.mkdirs();
            eC dm = loadData();
            hC files = loadFiles();
            yq project = new yq(context, scId);
            List<ProjectFileBean> screens = new ArrayList<>();
            if (files.b() != null) screens.addAll(files.b());
            if (files.c() != null) screens.addAll(files.c());
            for (ProjectFileBean screen : screens) {
                String xmlName = screen.getXmlName();
                try {
                    ArrayList<ViewBean> views = dm.d(xmlName);
                    Ox generator = new Ox(project.N, screen);
                    generator.setExcludeAppCompat(true);
                    generator.a(eC.a(views == null ? new ArrayList<>() : views), dm.h(xmlName));
                    String xml = generator.b();
                    AgentWorkspace.write(new File(layouts, xmlName), xml);
                    AgentWorkspace.write(new File(dir, SYNCED + "/" + LAYOUTS + "/" + xmlName), xml);
                } catch (Throwable ignored) {
                    // a layout the generator can't write: the agent still has the view file
                }
            }
        } catch (Throwable ignored) {
        }
        snapshotLiveFiles();
    }

    // ------------------------------------------------------------------ stray files (opencode & co.)

    /**
     * The live folders (Java manager, layouts of the Resource manager): which
     * files exist (size + date), so files the AI creates or changes there can be found ({@link #adoptStrayFiles()}).
     */
    void snapshotLiveFiles() {
        StringBuilder sb = new StringBuilder();
        for (File root : liveRoots()) listFiles(root, sb);
        try {
            AgentWorkspace.write(new File(dir, LIVE_SNAPSHOT), sb.toString());
        } catch (IOException ignored) {
        }
    }

    private List<File> liveRoots() {
        List<File> roots = new ArrayList<>();
        File data = AgentWorkspace.dataDir(scId);
        roots.add(new File(data, "files/java"));
        roots.add(new File(data, "files/resource/layout"));
        // not the generated sources: every build rewrites them
        return roots;
    }

    private static void listFiles(File f, StringBuilder sb) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) listFiles(c, sb);
        } else if (f.isFile()) {
            sb.append(f.getAbsolutePath()).append('\t').append(f.length()).append('\t').append(f.lastModified()).append('\n');
        }
    }

    /** @return what was adopted since the last call (one line each), empty if nothing */
    List<String> takeAdopted() {
        List<String> out = new ArrayList<>(adopted);
        adopted.clear();
        return out;
    }

    /**
     * Agents like opencode often write an Android Studio project instead of the Sketchware files: Activity classes
     * (in the workspace, the Java manager or the generated sources), layouts (activity_main.xml, res/layout/…), value
     * resources. Those are moved where Sketchware uses them, so the design reaches the Designer and the code becomes
     * blocks:
     * <ul>
     *     <li>an Activity class → {@code blocks/<Activity>.java} (a NEW activity becomes a new screen of the project);</li>
     *     <li>a layout of a screen ({@code main.xml} or {@code activity_main.xml}) → {@code layouts/<screen>.xml};</li>
     *     <li>other layouts / values / drawables written in the workspace → the Resource manager, other Java classes
     *     written in the workspace → the Java manager.</li>
     * </ul>
     */
    void adoptStrayFiles() {
        try {
            List<File> javaFiles = new ArrayList<>();
            List<File> xmlFiles = new ArrayList<>();
            List<File> live = new ArrayList<>();
            newLiveFiles.clear();
            collectWorkspaceStrays(dir, "", javaFiles, xmlFiles);
            collectChangedLiveFiles(live);
            for (File f : live) {
                if (f.getName().endsWith(".java")) javaFiles.add(f);
                else if (f.getName().endsWith(".xml")) xmlFiles.add(f);
            }
            if (javaFiles.isEmpty() && xmlFiles.isEmpty()) throw new NothingToAdopt();
            File generated = AgentWorkspace.generatedDir(scId);
            File data = AgentWorkspace.dataDir(scId);
            String generatedPath = generated.getAbsolutePath() + File.separator;
            String livePath = data.getAbsolutePath() + File.separator;

            hC files = loadFiles();
            Set<String> newScreens = new HashSet<>();
            // 1. Activities → blocks/ (new ones become screens)
            for (File f : javaFiles) {
                String java = AgentWorkspace.read(f);
                Matcher m = ACTIVITY_CLASS.matcher(java);
                boolean inGenerated = f.getAbsolutePath().startsWith(generatedPath);
                boolean inLive = !inGenerated && f.getAbsolutePath().startsWith(livePath);
                if (!m.find()) {
                    if (!inGenerated && !inLive) moveToJavaManager(f, java, data);
                    continue;
                }
                String className = m.group(1);
                ProjectFileBean screen = findScreenByJava(files, className + ".java");
                if (screen == null) screen = findScreenByJava(files, ProjectFileBean.getJavaName(toFileName(className)));
                if (screen == null) {
                    // a leftover of an old build / a custom activity the Java manager already had (registered in the manifest)
                    if (inGenerated || (inLive && !newLiveFiles.contains(f.getAbsolutePath()))) continue;
                    String fileName = toFileName(className);
                    if (!fileName.matches("[a-z][a-z0-9_]*")) continue;
                    screen = new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY, fileName);
                    addScreen(screen);
                    files = loadFiles();
                    newScreens.add(screen.getXmlName());
                    adopted.add("new screen " + screen.getJavaName() + " (" + screen.getXmlName() + ") for the class " + className);
                }
                String activityName = screen.getJavaName().replaceFirst("\\.java$", "");
                AgentWorkspace.write(new File(dir, BLOCKS + "/" + activityName + ".java"), java);
                adopted.add(rel(f) + " → " + BLOCKS + "/" + activityName + ".java (converted into blocks)");
                if (!inGenerated) {
                    // a copy in the Java manager would clash with the class Sketchware generates for the screen
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
            // 2. Layouts of screens → layouts/
            for (File f : xmlFiles) {
                String xml = AgentWorkspace.read(f);
                String root = rootTag(xml);
                if (root == null) continue;
                boolean inGenerated = f.getAbsolutePath().startsWith(generatedPath);
                boolean inLive = !inGenerated && f.getAbsolutePath().startsWith(livePath);
                boolean isLayout = !root.equals("resources") && !root.equals("manifest") && !root.equals("vector")
                        && !root.equals("selector") && !root.equals("shape") && !root.equals("layer-list")
                        && !root.equals("ripple") && !root.equals("menu") && !root.equals("animated-vector")
                        && !root.equals("set") && !root.equals("adaptive-icon") && !root.equals("network-security-config")
                        && !root.equals("PreferenceScreen") && !root.equals("navigation");
                if (isLayout) {
                    String name = f.getName();
                    String screenXml = name.startsWith("activity_") ? name.substring("activity_".length()) : name;
                    ProjectFileBean screen = findScreenByXml(files, screenXml);
                    if (screen == null) screen = findScreenByXml(files, name);
                    if (screen != null) {
                        AgentWorkspace.write(new File(dir, LAYOUTS + "/" + screen.getXmlName()), xml);
                        newScreens.remove(screen.getXmlName());
                        adopted.add(rel(f) + " → " + LAYOUTS + "/" + screen.getXmlName() + " (loaded into the Designer)");
                        if (!inGenerated) //noinspection ResultOfMethodCallIgnored
                            f.delete();
                        continue;
                    }
                }
                if (inGenerated || inLive) continue;
                // another resource written in the workspace: the Resource manager uses it
                String folder = isLayout ? "layout" : root.equals("resources") ? "values"
                        : root.equals("menu") ? "menu" : root.equals("network-security-config") ? "xml"
                        : root.equals("PreferenceScreen") ? "xml" : root.equals("navigation") ? "navigation" : "drawable";
                if (root.equals("manifest")) {
                    adopted.add(rel(f) + " ignored: the manifest is generated (use the Injection folder / AndroidManifest manager)");
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    continue;
                }
                File target = new File(data, "files/resource/" + folder + "/" + f.getName());
                AgentWorkspace.write(target, xml);
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                adopted.add(rel(f) + " → Resource manager res/" + folder + "/" + f.getName());
            }
            // 3. New screens without a layout: an empty one, so the screen exists in the Designer
            for (String xmlName : newScreens) {
                File layout = new File(dir, LAYOUTS + "/" + xmlName);
                if (!layout.isFile()) {
                    AgentWorkspace.write(layout, EMPTY_LAYOUT);
                }
            }
            snapshotLiveFiles();
        } catch (Throwable ignored) {
            // adoption is best effort: the normal checks still run
        }
        try {
            createMissingScreens();
        } catch (Throwable ignored) {
            // adoption is best effort: the normal checks still run
        }
    }

    private static final class NothingToAdopt extends RuntimeException {
    }

    private void collectWorkspaceStrays(File folder, String relative, List<File> javaFiles, List<File> xmlFiles) {
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File c : children) {
            String name = c.getName();
            if (name.startsWith(".")) continue;
            if (relative.isEmpty() && WORKSPACE_FILES.contains(name)) continue;
            if (c.isDirectory()) {
                if (name.equals("build") || name.equals("node_modules")) continue;
                collectWorkspaceStrays(c, relative + name + "/", javaFiles, xmlFiles);
            } else if (name.endsWith(".java")) {
                javaFiles.add(c);
            } else if (name.endsWith(".xml")) {
                xmlFiles.add(c);
            }
        }
    }

    private void collectChangedLiveFiles(List<File> out) {
        Map<String, String> before = new HashMap<>();
        try {
            File snapshot = new File(dir, LIVE_SNAPSHOT);
            if (!snapshot.isFile()) return;
            for (String line : AgentWorkspace.read(snapshot).split("\n")) {
                int tab = line.indexOf('\t');
                if (tab > 0) before.put(line.substring(0, tab), line.substring(tab + 1));
            }
        } catch (IOException e) {
            return;
        }
        StringBuilder now = new StringBuilder();
        for (File root : liveRoots()) listFiles(root, now);
        for (String line : now.toString().split("\n")) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            String path = line.substring(0, tab);
            if (!line.substring(tab + 1).equals(before.get(path))) {
                out.add(new File(path));
                if (!before.containsKey(path)) newLiveFiles.add(path);
            }
        }
    }

    /** A helper class written in the workspace: the Java manager (files/java/<package>/Name.java) compiles it. */
    private void moveToJavaManager(File f, String java, File data) throws IOException {
        Matcher p = PACKAGE.matcher(java);
        String pkg = p.find() ? p.group(1) : packageName();
        File target = new File(data, "files/java/" + pkg.replace('.', '/') + "/" + f.getName());
        AgentWorkspace.write(target, java);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        adopted.add(rel(f) + " → Java manager " + pkg.replace('.', '/') + "/" + f.getName());
    }

    /** Adds a screen (activity) or a custom view to the workspace's {@code file}, written the way Sketchware writes it. */
    private void addScreen(ProjectFileBean screen) throws IOException {
        hC files = loadFiles();
        files.a(screen);
        StringBuffer sb = new StringBuffer();
        files.a(sb);
        AgentWorkspace.write(new File(dir, "file"), sb.toString());
    }

    /** list rows, dialogs, … written into layouts/ are custom views, not screens */
    private static boolean looksLikeCustomView(String fileName) {
        return fileName.matches("(item|row|cell|list|custom|card|dialog|grid|spinner|header|footer|cv)_.*")
                || fileName.endsWith("_item") || fileName.endsWith("_row") || fileName.endsWith("_dialog");
    }

    /**
     * {@code layouts/<new>.xml} and {@code blocks/<New>Activity.java} for screens the project doesn't have yet: the
     * screens (or custom views for list rows / dialogs) are created instead of rejecting the files.
     */
    private void createMissingScreens() throws IOException {
        hC files = loadFiles();
        File[] blocks = new File(dir, BLOCKS).listFiles((d, n) -> n.endsWith(".java"));
        Set<String> created = new HashSet<>();
        if (blocks != null) for (File f : blocks) {
            String activityName = f.getName().replaceFirst("\\.java$", "");
            if (findScreenByJava(files, activityName + ".java") != null) continue;
            String fileName = toFileName(activityName);
            if (!fileName.matches("[a-z][a-z0-9_]*")) continue;
            ProjectFileBean existing = findScreenByJava(files, ProjectFileBean.getJavaName(fileName));
            if (existing != null) {
                // e.g. blocks/Mainactivity.java: use the real name
                String real = existing.getJavaName();
                File target = new File(dir, BLOCKS + "/" + real);
                if (!target.exists() && f.renameTo(target)) adopted.add(BLOCKS + "/" + f.getName() + " → " + BLOCKS + "/" + real);
                continue;
            }
            ProjectFileBean screen = new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY, fileName);
            addScreen(screen);
            files = loadFiles();
            created.add(screen.getXmlName());
            if (!screen.getJavaName().equals(f.getName())) {
                File target = new File(dir, BLOCKS + "/" + screen.getJavaName());
                if (!target.exists()) //noinspection ResultOfMethodCallIgnored
                    f.renameTo(target);
            }
            adopted.add("new screen " + screen.getJavaName() + " + layouts/" + screen.getXmlName());
        }
        File[] layouts = new File(dir, LAYOUTS).listFiles((d, n) -> n.endsWith(".xml"));
        if (layouts != null) for (File f : layouts) {
            if (findScreenByXml(files, f.getName()) != null) continue;
            String fileName = f.getName().replaceFirst("\\.xml$", "");
            if (fileName.startsWith("activity_")) {
                // activity_main.xml → the layout of the screen main
                ProjectFileBean screen = findScreenByXml(files, fileName.substring("activity_".length()) + ".xml");
                File target = screen == null ? null : new File(dir, LAYOUTS + "/" + screen.getXmlName());
                if (target != null) {
                    AgentWorkspace.write(target, AgentWorkspace.read(f));
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    adopted.add(LAYOUTS + "/" + f.getName() + " → " + LAYOUTS + "/" + screen.getXmlName());
                    continue;
                }
            }
            if (!fileName.matches("[a-z][a-z0-9_]*")) continue;
            boolean customView = looksLikeCustomView(fileName);
            ProjectFileBean bean = new ProjectFileBean(customView ? ProjectFileBean.PROJECT_FILE_TYPE_CUSTOM_VIEW
                    : ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY, fileName);
            addScreen(bean);
            files = loadFiles();
            adopted.add(customView ? "new custom view " + bean.getXmlName()
                    : "new screen " + bean.getJavaName() + " for layouts/" + bean.getXmlName());
        }
        // a new screen from blocks/ without a layout: an empty one so it exists in the Designer
        for (String xmlName : created) {
            File layout = new File(dir, LAYOUTS + "/" + xmlName);
            if (!layout.isFile()) {
                AgentWorkspace.write(layout, EMPTY_LAYOUT);
            }
        }
    }

    private static final String EMPTY_LAYOUT = "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
            + "    android:layout_width=\"match_parent\"\n    android:layout_height=\"match_parent\"\n"
            + "    android:orientation=\"vertical\" />\n";

    /** "ProductDetailActivity" → "product_detail" (the screen name Sketchware derives the class / layout from). */
    static String toFileName(String className) {
        String base = className.endsWith("Activity") && className.length() > "Activity".length()
                ? className.substring(0, className.length() - "Activity".length()) : className;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0 && base.charAt(i - 1) != '_') sb.append('_');
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    @Nullable
    private static String rootTag(String xml) {
        String body = xml.replaceAll("(?s)<\\?.*?\\?>", "").replaceAll("(?s)<!--.*?-->", "");
        Matcher m = ROOT_TAG.matcher(body);
        return m.find() ? m.group(1) : null;
    }

    private String rel(File f) {
        String path = f.getAbsolutePath();
        String base = dir.getAbsolutePath() + File.separator;
        return path.startsWith(base) ? path.substring(base.length()) : path;
    }

    // ------------------------------------------------------------------ sync

    /**
     * Folds edited layouts and block sources into the view / logic copies.
     *
     * @return null if everything converted, else the problems (for the AI)
     */
    @Nullable
    String sync() {
        adoptStrayFiles();
        List<File> changedLayouts = changed(LAYOUTS, ".xml");
        List<File> changedBlocks = changed(BLOCKS, ".java");
        if (changedLayouts.isEmpty() && changedBlocks.isEmpty()) return null;
        StringBuilder problems = new StringBuilder();
        try {
            eC dm = loadData();
            hC files = loadFiles();
            boolean viewChanged = false;
            for (File layout : changedLayouts) {
                String xmlName = layout.getName();
                if (findScreenByXml(files, xmlName) == null) {
                    problems.append(LAYOUTS).append('/').append(xmlName)
                            .append(": no screen uses this layout and it couldn't be added as a new screen (use a lowercase name like details.xml)\n");
                    continue;
                }
                try {
                    String xml = AgentWorkspace.read(layout);
                    ParsedLayout parsed = parseLayout(xml);
                    dm.c.put(xmlName, parsed.views);
                    pendingRoots.put(xmlName, InjectRootLayoutManager.toRoot(parsed.root));
                    markSynced(LAYOUTS, layout);
                    viewChanged = true;
                } catch (Throwable e) {
                    problems.append(LAYOUTS).append('/').append(xmlName).append(": couldn't load it into the Designer: ")
                            .append(e.getMessage() == null ? e.toString() : e.getMessage()).append('\n');
                }
            }

            boolean logicChanged = false;
            for (File source : changedBlocks) {
                try {
                    String java = AgentWorkspace.read(source);
                    String activityName = source.getName().replaceFirst("\\.java$", "");
                    ProjectFileBean screen = findScreenByJava(files, activityName + ".java");
                    if (screen == null) {
                        problems.append(BLOCKS).append('/').append(source.getName())
                                .append(": no activity named ").append(activityName).append(" and it couldn't be added as a new screen (file name = activity class, e.g. DetailsActivity.java)\n");
                        continue;
                    }
                    JavaLogicConverter.Context ctx = new JavaLogicConverter.Context();
                    ctx.activityName = activityName;
                    ctx.targetPackage = packageName();
                    ctx.convertBlocks = true;
                    ArrayList<ViewBean> views = dm.d(screen.getXmlName());
                    if (views != null) for (ViewBean view : views) ctx.views.put(view.id, view.type);
                    for (ProjectFileBean activity : files.b()) {
                        String name = activity.getJavaName();
                        ctx.screenNames.add(name.endsWith(".java") ? name.substring(0, name.length() - 5) : name);
                    }
                    Matcher m = CLASS_NAME.matcher(java);
                    String simpleName = m.find() ? m.group(1) : activityName;
                    ctx.classRenames.put(simpleName, activityName);
                    JavaLogicConverter.Result result = new JavaLogicConverter(ctx).convert(java, simpleName);
                    CodeImportSheet.applyResult(dm, screen.getJavaName(), result, true);
                    markSynced(BLOCKS, source);
                    logicChanged = true;
                } catch (Throwable e) {
                    problems.append(BLOCKS).append('/').append(source.getName()).append(": couldn't convert it into blocks: ")
                            .append(e.getMessage() == null ? e.toString() : e.getMessage()).append('\n');
                }
            }

            if (viewChanged) {
                StringBuffer view = new StringBuffer();
                dm.b(view);
                AgentWorkspace.write(new File(dir, "view"), view.toString());
            }
            if (logicChanged) {
                StringBuffer logic = new StringBuffer();
                dm.a(logic);
                AgentWorkspace.write(new File(dir, "logic"), logic.toString());
            }
        } catch (Throwable e) {
            problems.append("layouts/blocks: ").append(e.getMessage() == null ? e.toString() : e.getMessage()).append('\n');
        }
        return problems.length() == 0 ? null : problems.toString();
    }

    /** Writes the root layouts of the edited layouts (when the edits are applied). */
    void applyRoots() {
        if (pendingRoots.isEmpty()) return;
        InjectRootLayoutManager manager = new InjectRootLayoutManager(scId);
        for (Map.Entry<String, InjectRootLayoutManager.Root> root : pendingRoots.entrySet()) {
            manager.set(root.getKey(), root.getValue());
        }
        pendingRoots.clear();
    }

    boolean hasPendingRoots() {
        return !pendingRoots.isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    static final class ParsedLayout {
        ArrayList<ViewBean> views;
        Pair<String, Map<String, String>> root;
    }

    /** Android XML → Designer views (ConstraintLayout, Material views, fragments, … are converted first). */
    static ParsedLayout parseLayout(String xml) throws Exception {
        String source = xml;
        boolean needsConversion = xml.contains("ConstraintLayout") || xml.contains("MotionLayout") || xml.contains("<layout")
                || xml.contains("<merge") || xml.contains("<fragment") || xml.contains("FragmentContainerView")
                || xml.contains("tools:");
        if (needsConversion) {
            source = new LayoutXmlConverter().keepStringReferences().convert(xml).xml;
        }
        ViewBeanParser parser = new ViewBeanParser(source);
        parser.setSkipRoot(true);
        ArrayList<ViewBean> views = parser.parse();
        Pair<String, Map<String, String>> root = parser.getRootAttributes();
        if (root == null) throw new IOException("the layout has no root view");
        Set<String> ids = new HashSet<>();
        for (ViewBean view : views) {
            if (!ids.add(view.id)) throw new IOException("duplicate android:id \"" + view.id + "\"");
        }
        ParsedLayout parsed = new ParsedLayout();
        parsed.views = views;
        parsed.root = root;
        return parsed;
    }

    private List<File> changed(String folder, String extension) {
        List<File> out = new ArrayList<>();
        File[] files = new File(dir, folder).listFiles((d, n) -> n.endsWith(extension));
        if (files == null) return out;
        for (File f : files) {
            try {
                String now = AgentWorkspace.read(f);
                File synced = new File(dir, SYNCED + "/" + folder + "/" + f.getName());
                if (!synced.isFile() || !AgentWorkspace.read(synced).equals(now)) {
                    if (!now.trim().isEmpty()) out.add(f);
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private void markSynced(String folder, File f) throws IOException {
        AgentWorkspace.write(new File(dir, SYNCED + "/" + folder + "/" + f.getName()), AgentWorkspace.read(f));
    }

    private eC loadData() throws IOException {
        eC dm = new eC(scId);
        try (BufferedReader logic = new BufferedReader(new StringReader(AgentWorkspace.read(new File(dir, "logic"))))) {
            dm.a(logic);
        }
        try (BufferedReader view = new BufferedReader(new StringReader(AgentWorkspace.read(new File(dir, "view"))))) {
            dm.b(view);
        }
        return dm;
    }

    private hC loadFiles() throws IOException {
        hC files = new hC(scId);
        try (BufferedReader reader = new BufferedReader(new StringReader(AgentWorkspace.read(new File(dir, "file"))))) {
            files.a(reader);
        }
        return files;
    }

    @Nullable
    private static ProjectFileBean findScreenByXml(hC files, String xmlName) {
        List<ProjectFileBean> all = new ArrayList<>();
        if (files.b() != null) all.addAll(files.b());
        if (files.c() != null) all.addAll(files.c());
        for (ProjectFileBean f : all) if (xmlName.equals(f.getXmlName())) return f;
        return null;
    }

    @Nullable
    private static ProjectFileBean findScreenByJava(hC files, String javaName) {
        if (files.b() == null) return null;
        for (ProjectFileBean f : files.b()) if (javaName.equals(f.getJavaName())) return f;
        return null;
    }

    private String packageName() {
        try {
            HashMap<String, Object> metadata = lC.b(scId);
            String pkg = metadata == null ? null : MapUtils.c(metadata, "my_sc_pkg_name");
            if (pkg != null && !pkg.isEmpty()) return pkg;
        } catch (Throwable ignored) {
        }
        return "com.my.newproject";
    }
}
