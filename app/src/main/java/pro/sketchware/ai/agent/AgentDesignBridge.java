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
    }

    // ------------------------------------------------------------------ sync

    /**
     * Folds edited layouts and block sources into the view / logic copies.
     *
     * @return null if everything converted, else the problems (for the AI)
     */
    @Nullable
    String sync() {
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
                            .append(": no screen uses this layout (screens are listed in the file `file`); new screens need an entry there first\n");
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
                                .append(": no activity named ").append(activityName).append(" (file name = activity class, e.g. MainActivity.java)\n");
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
