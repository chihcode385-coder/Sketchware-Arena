package pro.sketchware.ai.agent;

import android.content.Context;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import a.a.a.wq;
import pro.sketchware.gradle.GradleBuildMode;
import pro.sketchware.history.ProjectHistory;
import pro.sketchware.utility.SketchwarePaths;

/**
 * The folder the AI agent works in.
 * <ul>
 *     <li>{@link Mode#SKETCHWARE}: decrypted, editable copies of the project's data files (logic = blocks,
 *     view = layouts, file = screens, library, resource) in {@code .sketchware/agent/<sc_id>}. Nothing
 *     changes in the project until {@link #apply} encrypts the edited copies back (a version is saved in
 *     the project history first).</li>
 *     <li>{@link Mode#GRADLE}: the Android Studio project {@code mysc/<sc_id>-gradle}, edited in place; a
 *     zip backup is made first so the changes can be undone.</li>
 * </ul>
 */
public final class AgentWorkspace {

    public enum Mode {SKETCHWARE, GRADLE}

    public static final String[] PROJECT_FILES = {"logic", "view", "file", "library", "resource"};
    private static final String ORIGINALS = ".orig";
    private static final String BACKUP = ".sketchware/agent-backup.zip";

    public final String scId;
    public final Mode mode;
    public final File dir;
    /** layouts/*.xml and blocks/*.java ↔ the Designer and the blocks (Sketchware mode). */
    private final AgentDesignBridge design;
    /** no history versions ({@link #prepareQuiet}) */
    private boolean quiet;

    private AgentWorkspace(String scId, Mode mode, File dir) {
        this.scId = scId;
        this.mode = mode;
        this.dir = dir;
        design = mode == Mode.SKETCHWARE ? new AgentDesignBridge(scId, dir) : null;
    }

    public static File gradleDir(String scId) {
        return GradleBuildMode.getGradleProjectDir(scId);
    }

    public static boolean gradleProjectExists(String scId) {
        File d = gradleDir(scId);
        if (GradleBuildMode.isOriginalProject(scId)) return new File(d, GradleBuildMode.appModule(d)).isDirectory();
        return new File(d, "app").isDirectory()
                && (new File(d, "settings.gradle").isFile() || new File(d, "settings.gradle.kts").isFile() || new File(d, "app/build.gradle").isFile());
    }

    public static File dataDir(String scId) {
        return new File(SketchwarePaths.getRoot(), "data/" + scId);
    }

    /** Generated sources of the last build (read-only reference for the agent). */
    public static File generatedDir(String scId) {
        return new File(wq.d(scId), "app/src/main");
    }

    /** Creates the workspace. Call from a background thread. */
    /**
     * History snapshots hash and copy the whole project, which takes a while on big projects. They run one after
     * another on this thread, so leaving the agent doesn't wait for the "AI Agent: …" version to be written.
     */
    private static final ExecutorService SNAPSHOTS = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ai-agent-history");
        t.setDaemon(true);
        return t;
    });

    private static Future<?> snapshotLater(Context context, String scId, String label, boolean afterChange) {
        Context app = context.getApplicationContext();
        return SNAPSHOTS.submit(() -> {
            try {
                ProjectHistory.snapshot(app, scId, label, false, afterChange);
            } catch (Exception ignored) {
            }
        });
    }

    public static AgentWorkspace prepare(Context context, String scId, Mode mode) throws IOException {
        return prepare(context, scId, mode, true);
    }

    /** A workspace without the history versions (a brand-new project, see {@link ProjectSeeder}). */
    static AgentWorkspace prepareQuiet(Context context, String scId) throws IOException {
        AgentWorkspace ws = prepare(context, scId, Mode.SKETCHWARE, false);
        ws.quiet = true;
        return ws;
    }

    private static AgentWorkspace prepare(Context context, String scId, Mode mode, boolean snapshot) throws IOException {
        if (mode == Mode.GRADLE) {
            File d = gradleDir(scId);
            if (!gradleProjectExists(scId)) throw new IOException("No Gradle project in " + d);
            AgentWorkspace ws = new AgentWorkspace(scId, mode, d);
            ws.backupGradle();
            return ws;
        }
        File d = new File(SketchwarePaths.getRoot(), "agent/" + scId);
        deleteRecursive(d);
        // the README points the AI at these: a project that never used them doesn't have them yet
        //noinspection ResultOfMethodCallIgnored
        new File(dataDir(scId), "Injection").mkdirs();
        //noinspection ResultOfMethodCallIgnored
        new File(dataDir(scId), "files").mkdirs();
        File originals = new File(d, ORIGINALS);
        if (!originals.mkdirs()) throw new IOException("Can't create " + originals);
        for (String name : PROJECT_FILES) {
            File source = new File(dataDir(scId), name);
            String text = "";
            if (source.isFile()) {
                String plain = ProjectHistory.decrypt(Files.readAllBytes(source.toPath()));
                if (plain == null) throw new IOException("Couldn't decrypt " + source);
                text = plain;
            }
            write(new File(d, name), text);
            write(new File(originals, name), text);
        }
        AgentWorkspace ws = new AgentWorkspace(scId, mode, d);
        ws.design.export(context);
        write(new File(d, "README.md"), ws.readme());
        // A version in the history: the files of the Java / Resource managers are edited in place
        // (waits for an "AI Agent: …" version that is still being written: the agent edits these files in place)
        if (snapshot) {
            try {
                snapshotLater(context, scId, "Before AI Agent", false).get(3, TimeUnit.MINUTES);
            } catch (Exception ignored) {
            }
        }
        return ws;
    }

    /** Folders the shell must see besides the workspace. */
    public List<File> binds() {
        List<File> out = new ArrayList<>();
        out.add(SketchwarePaths.getRoot());
        return out;
    }

    // ------------------------------------------------------------------ description for the AI

    public String readme() {
        if (mode == Mode.GRADLE) {
            return "# Gradle project of Sketchware project " + scId + "\n\n"
                    + "Workspace: " + dir.getAbsolutePath() + " — a normal Android Studio project (app/src/main/java, "
                    + "app/src/main/res, app/src/main/AndroidManifest.xml, app/build.gradle, settings.gradle).\n"
                    + "Edit the files directly. A backup was made (" + BACKUP + "), the user can undo everything.\n"
                    + (new File(dir, ".sketchware/terminal-build.sh").isFile()
                    ? "To build it with real Gradle (slow, downloads the SDK the first time): bash .sketchware/terminal-build.sh\n" : "")
                    + (GradleBuildMode.isOriginalProject(scId)
                    ? "This is the ORIGINAL Android Studio project the user imported (app module: " + GradleBuildMode.appModule(dir)
                    + "). Sketchware never copies its generated files into it: it's built as it is with real Gradle "
                    + "(Terminal / GitHub). Dependencies go in its Gradle scripts as usual.\n"
                    : "Sketchware copies files it generates into app/src/main when the user builds again with the Gradle build "
                    + "system, but only files whose generated content changed — edits to other files are kept.\n");
        }
        return webReadme()
                + "# Sketchware project " + scId + " (decrypted data files)\n\n"
                + "You edit these files; Sketchware encrypts them back into the project when you are done:\n"
                + "- logic    : blocks. Sections start with a line `@<Activity>.java_<suffix>`:\n"
                + "    `_var` lines `type:name` (variables), `_list` lines `type:name` (lists), `_func` lines `name:spec` (More Blocks),\n"
                + "    `_components` and `_events` one JSON object per line,\n"
                + "    `_<target>_<event>` the blocks of an event, e.g. `@MainActivity.java_button1_onClick`,\n"
                + "    `@MainActivity.java_onCreate_initializeLogic` (onCreate), `@MainActivity.java_<name>_moreBlock` (More Block body).\n"
                + "    Block = one JSON object per line: {\"color\":..,\"id\":\"12\",\"nextBlock\":13,\"opCode\":\"setText\",\n"
                + "    \"parameters\":[\"%textview1\",\"Hello\"],\"spec\":\"%m.textview setText %s\",\"subStack1\":-1,\"subStack2\":-1,\"type\":\" \",\"typeName\":\"\"}.\n"
                + "    nextBlock = id of the next block in the chain (-1 = last); subStack1/subStack2 = first block inside if/else/loops;\n"
                + "    a parameter \"@15\" means the value comes from block 15 (a reporter block on its own line in the same section).\n"
                + "    Block ids are unique numbers inside a section. Keep the existing style: copy similar existing blocks.\n"
                + "    The block `addSourceDirectly` (parameters[0] = raw Java code, JSON-escaped) is often where Java errors come from.\n"
                + "- view     : layouts. `@main.xml` = views of main.xml (one JSON per view, \"parent\" = parent view id), `@main.xml_fab`.\n"
                + "- file     : screens (`@activity`, `@customview`, `@drawer`), one JSON per line.\n"
                + "- library  : Firebase / AdMob / AppCompat / Google Maps settings.\n"
                + "- layouts/<screen>.xml : the Designer layout of each screen as normal Android XML (main.xml = MainActivity).\n"
                + "    DESIGN CHANGES GO HERE: edit the XML (add/move/restyle views, colors, sizes, texts). It is loaded back into the\n"
                + "    Designer when you finish (it replaces the screen's `@<screen>.xml` section of `view`; don't edit both).\n"
                + "    Reuse the views that already exist (keep their android:id so their blocks keep working) instead of adding copies.\n"
                + "    Use LinearLayout/RelativeLayout/FrameLayout/ScrollView/CardView and normal widgets; every view needs an android:id.\n"
                + "- blocks/<Activity>.java : write Java logic here to have it converted into REAL BLOCKS (e.g. blocks/MainActivity.java).\n"
                + "    Format: class MainActivity extends AppCompatActivity { private TextView textview1; ... private void initialize(Bundle\n"
                + "    _savedInstanceState) { textview1 = findViewById(R.id.textview1); button1.setOnClickListener(new View.OnClickListener() {\n"
                + "    @Override public void onClick(View _view) { ... } }); } private void initializeLogic() { ... } private void _myBlock() { ... } }\n"
                + "    Only write the events / More Blocks (`_name` methods) / initializeLogic you add or change: each one replaces the\n"
                + "    same event / More Block / onCreate of the screen, the others stay. Fields become variables / components.\n"
                + "    Use the ids of views that exist in layouts/. Prefer this over `addSourceDirectly` blocks.\n"
                + "- NEW SCREEN: just create blocks/<Name>Activity.java and/or layouts/<name>.xml (e.g. blocks/DetailsActivity.java +\n"
                + "    layouts/details.xml): the screen is added to the project automatically. List rows / dialogs: layouts/item_<name>.xml\n"
                + "    (item_/row_/dialog_/card_ names become custom views).\n"
                + "- resource : images, sounds and fonts of the project.\n\n"
                + "IMPORTANT: this is NOT an Android Studio / Gradle project. Never create app/, src/main/, build.gradle, settings.gradle,\n"
                + "AndroidManifest.xml or res/layout/activity_*.xml here: Sketchware only uses the files listed above. Screen design ONLY in\n"
                + "layouts/, screen logic ONLY in blocks/. (Activity classes / layouts written elsewhere are moved into blocks/ and\n"
                + "layouts/ when possible, but write them in the right place.)\n\n"
                + "Edited live (no copy, changes apply immediately): " + new File(dataDir(scId), "files").getAbsolutePath()
                + " — java/ (Java manager), resource/ (Resource manager: res files), assets/, plus "
                + new File(dataDir(scId), "Injection").getAbsolutePath() + " (AndroidManifest / AppCompat injections).\n"
                + "Sub-folders there that don't exist yet are normal (the project never used them): create them with mkdir -p.\n\n"
                + "Read-only: the code Sketchware generated from the blocks at the last build: " + generatedDir(scId).getAbsolutePath()
                + " (java/…, res/layout/…, AndroidManifest.xml). Use it to understand which block produces which line; never edit it,\n"
                + "fix the blocks / files above instead (it is regenerated on every build).\n\n"
                + "Rules: every JSON line must stay valid JSON on ONE line, keep the section headers, don't reorder sections, keep ids unique.\n"
                + "Tools: grep -n, sed -n 'a,bp', and to edit, python3 if available, otherwise sed or rewriting a whole section with a heredoc.\n";
    }

    /** Sketchware Arena: what is different in a web project (the logic is JavaScript, not blocks). */
    private String webReadme() {
        if (!pro.sketchware.project.ProjectLanguage.isWeb(scId)) return "";
        File code = pro.sketchware.web.WebProject.codeDir(scId);
        return "# THIS IS A WEB PROJECT (HTML / CSS / JavaScript website)\n\n"
                + "Sketchware converts every screen of the Designer (layouts/<screen>.xml, `view`) to <screen>.html + <screen>.css:\n"
                + "plain web elements whose HTML id is the view's id (button1, textview1, edittext1…). Blocks are NOT used: never write\n"
                + "blocks/ or the `logic` file for this project.\n"
                + "THE LOGIC IS JAVASCRIPT, edited live in " + code.getAbsolutePath() + ":\n"
                + "- <screen>.js : the code of <screen>.html (main.js = main.html), loaded at the end of <body>, so\n"
                + "    document.getElementById(\"button1\") works right away. Other screens: location.href = \"second.html\".\n"
                + "- style.css (optional): linked by every page after the generated CSS. common.js (optional): loaded before <screen>.js.\n"
                + "- any other file there (JSON, images, libraries) is copied into the website as it is.\n"
                + "CheckBox / Switch / RadioButton: the <input> has the id, its label is <id>-label. Spinner = <select>, SeekBar =\n"
                + "<input type=range>, ListView/GridView = <div class=sw-list> + <template id=\"sw-item-<custom view>\"> (views in it\n"
                + "have class=<id>). The generated website (read-only, rebuilt on every Run): "
                + pro.sketchware.web.WebProject.outputDir(scId).getAbsolutePath() + "\n\n";
    }

    // ------------------------------------------------------------------ changes

    /** For agents that work on their own (opencode): where Sketchware edits go, so they don't write a Gradle project. */
    public static final String SKETCHWARE_EDIT_RULES = "THE PROJECT IS A SKETCHWARE PROJECT, NOT AN ANDROID STUDIO PROJECT. "
            + "Never create app/, src/, build.gradle, settings.gradle, AndroidManifest.xml, res/layout/activity_*.xml or *.java files "
            + "outside blocks/: Sketchware ignores them and the user sees nothing in the editor. Put every design change in "
            + "layouts/<screen>.xml (main.xml = MainActivity; it is loaded into the Designer) and every piece of screen logic in "
            + "blocks/<Activity>.java (it becomes real blocks). For a new screen create blocks/<Name>Activity.java + layouts/<name>.xml; "
            + "Sketchware adds the screen itself. Helper classes without a screen go to the Java manager folder named in README.md.\n";

    /**
     * Files the AI wrote in the wrong place (an Android Studio style project, the Java manager, …) and that were moved
     * into layouts/ / blocks/ / the managers since the last call, one line each.
     */
    public List<String> takeAdoptedFiles() {
        if (mode != Mode.SKETCHWARE) return new ArrayList<>();
        return design.takeAdopted();
    }

    /** Data files whose decrypted copy was edited (Sketchware mode). */
    public List<String> changedFiles() {
        List<String> out = new ArrayList<>();
        if (mode != Mode.SKETCHWARE) return out;
        design.sync();
        for (String name : PROJECT_FILES) {
            try {
                String now = read(new File(dir, name));
                String before = read(new File(dir, ORIGINALS + "/" + name));
                if (!now.equals(before)) out.add(name);
            } catch (IOException e) {
                out.add(name);
            }
        }
        return out;
    }

    /** Short line diff of an edited file (for the transcript). */
    public String diffStat(String name) {
        try {
            String[] now = read(new File(dir, name)).split("\n", -1);
            String[] before = read(new File(dir, ORIGINALS + "/" + name)).split("\n", -1);
            Set<String> a = new HashSet<>(java.util.Arrays.asList(before));
            Set<String> b = new HashSet<>(java.util.Arrays.asList(now));
            int added = 0, removed = 0;
            for (String l : now) if (!a.contains(l)) added++;
            for (String l : before) if (!b.contains(l)) removed++;
            return name + ": +" + added + " −" + removed + " lines";
        } catch (IOException e) {
            return name;
        }
    }

    /**
     * Checks the edited data files: valid JSON lines, unique block ids, block references that exist.
     *
     * @return null if everything is fine, else the problems (for the AI)
     */
    @Nullable
    public String validate() {
        if (mode != Mode.SKETCHWARE) return null;
        StringBuilder problems = new StringBuilder();
        String designProblems = design.sync();
        if (designProblems != null) problems.append(designProblems);
        for (String name : changedFiles()) {
            String text;
            try {
                text = read(new File(dir, name));
            } catch (IOException e) {
                problems.append(name).append(": can't read: ").append(e.getMessage()).append('\n');
                continue;
            }
            validateFile(name, text, problems);
        }
        if (problems.length() == 0) return null;
        String p = problems.toString();
        return p.length() > 6000 ? p.substring(0, 6000) + "\n…" : p;
    }

    static void validateFile(String name, String text, StringBuilder problems) {
        String[] lines = text.split("\n", -1);
        String section = null;
        int sectionStart = 0;
        List<JSONObject> blocks = new ArrayList<>();
        List<Integer> blockLines = new ArrayList<>();
        for (int i = 0; i <= lines.length; i++) {
            String line = i < lines.length ? lines[i].trim() : "@";
            if (line.startsWith("@")) {
                if (section != null && "logic".equals(name) && isBlockSection(section)) {
                    checkBlocks(name, section, blocks, blockLines, problems);
                }
                section = line.substring(1);
                sectionStart = i + 1;
                blocks.clear();
                blockLines.clear();
                continue;
            }
            if (line.isEmpty() || section == null) continue;
            if (section.endsWith("_var") || section.endsWith("_list") || section.endsWith("_func")) {
                if (line.indexOf(':') <= 0) {
                    problems.append(name).append(" line ").append(i + 1).append(" (@").append(section)
                            .append("): expected `type:name`, got: ").append(cut(line)).append('\n');
                }
                continue;
            }
            try {
                JSONObject json = new JSONObject(line);
                if ("logic".equals(name) && isBlockSection(section)) {
                    blocks.add(json);
                    blockLines.add(i + 1);
                }
            } catch (Exception e) {
                problems.append(name).append(" line ").append(i + 1).append(" (@").append(section)
                        .append("): invalid JSON (").append(e.getMessage()).append("): ").append(cut(line)).append('\n');
            }
        }
    }

    private static boolean isBlockSection(String section) {
        return !(section.endsWith("_var") || section.endsWith("_list") || section.endsWith("_func")
                || section.endsWith("_components") || section.endsWith("_events"));
    }

    private static void checkBlocks(String name, String section, List<JSONObject> blocks, List<Integer> lines, StringBuilder problems) {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < blocks.size(); i++) {
            String id = blocks.get(i).optString("id", "");
            if (id.isEmpty()) {
                problems.append(name).append(" line ").append(lines.get(i)).append(" (@").append(section).append("): block without \"id\"\n");
            } else if (!ids.add(id)) {
                problems.append(name).append(" line ").append(lines.get(i)).append(" (@").append(section).append("): duplicate block id ").append(id).append('\n');
            }
        }
        for (int i = 0; i < blocks.size(); i++) {
            JSONObject b = blocks.get(i);
            for (String key : new String[]{"nextBlock", "subStack1", "subStack2"}) {
                int ref = b.optInt(key, -1);
                if (ref >= 0 && !ids.contains(String.valueOf(ref))) {
                    problems.append(name).append(" line ").append(lines.get(i)).append(" (@").append(section).append("): ")
                            .append(key).append(" ").append(ref).append(" doesn't exist\n");
                }
            }
            JSONArray params = b.optJSONArray("parameters");
            if (params != null) for (int k = 0; k < params.length(); k++) {
                String p = params.optString(k);
                if (p.matches("@\\d+") && !ids.contains(p.substring(1))) {
                    problems.append(name).append(" line ").append(lines.get(i)).append(" (@").append(section).append("): parameter ")
                            .append(p).append(" refers to a missing block\n");
                }
            }
        }
    }

    private static String cut(String s) {
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    // ------------------------------------------------------------------ apply / undo

    /** Encrypts the edited data files back into the project (Sketchware mode). Background thread. */
    public List<String> apply(Context context) throws IOException {
        List<String> changed = changedFiles();
        if (mode != Mode.SKETCHWARE) return changed;
        if (changed.isEmpty()) {
            if (design.hasPendingRoots()) {
                design.applyRoots();
                changed.add("view");
                deleteRecursive(new File(wq.a(scId)));
            }
            return changed;
        }
        for (String name : changed) {
            byte[] data = encrypt(read(new File(dir, name)));
            File target = new File(dataDir(scId), name);
            File tmp = new File(dataDir(scId), name + ".agent-tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (!tmp.renameTo(target)) {
                Files.copy(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            // what is applied becomes the new "original"
            write(new File(dir, ORIGINALS + "/" + name), read(new File(dir, name)));
        }
        // root layouts of the layouts edited as XML
        design.applyRoots();
        // unsaved editor copies would be loaded over the new files
        deleteRecursive(new File(wq.a(scId)));
        if (!quiet) snapshotLater(context, scId, "AI Agent: " + String.join(", ", changed), true);
        return changed;
    }

    public static byte[] encrypt(String plain) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            byte[] key = "sketchwaresecure".getBytes(StandardCharsets.UTF_8);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(key));
            return cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("Encryption failed: " + e.getMessage(), e);
        }
    }

    public boolean hasGradleBackup() {
        return mode == Mode.GRADLE && new File(dir, BACKUP).isFile();
    }

    private static boolean excluded(String rel) {
        return rel.equals("build") || rel.startsWith("build/") || rel.startsWith(".gradle") || rel.startsWith(".sketchware")
                || rel.startsWith(".idea") || rel.contains("/build/") || rel.equals("app/build") || rel.startsWith("app/build/");
    }

    private void backupGradle() throws IOException {
        File zip = new File(dir, BACKUP);
        File parent = zip.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            zipDir(dir, "", out);
        }
    }

    private static void zipDir(File folder, String prefix, ZipOutputStream out) throws IOException {
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File c : children) {
            String rel = prefix.isEmpty() ? c.getName() : prefix + "/" + c.getName();
            if (excluded(rel)) continue;
            if (c.isDirectory()) {
                zipDir(c, rel, out);
            } else if (c.isFile() && c.length() < 50L * 1024 * 1024) {
                out.putNextEntry(new ZipEntry(rel));
                try (InputStream in = new FileInputStream(c)) {
                    copy(in, out);
                }
                out.closeEntry();
            }
        }
    }

    /** Puts the Gradle project back as it was before the agent started (files it created are deleted). */
    public void restoreGradleBackup() throws IOException {
        File zip = new File(dir, BACKUP);
        if (!zip.isFile()) throw new IOException("No backup");
        Set<String> inBackup = new HashSet<>();
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) inBackup.add(e.getName());
        }
        deleteNotIn(dir, "", inBackup);
        String root = dir.getCanonicalPath() + File.separator;
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                File target = new File(dir, e.getName());
                if (!target.getCanonicalPath().startsWith(root)) continue;
                File p = target.getParentFile();
                if (p != null && !p.isDirectory() && !p.mkdirs()) throw new IOException("Can't create " + p);
                try (OutputStream out = new FileOutputStream(target)) {
                    copy(in, out);
                }
            }
        }
    }

    private static void deleteNotIn(File folder, String prefix, Set<String> keep) {
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File c : children) {
            String rel = prefix.isEmpty() ? c.getName() : prefix + "/" + c.getName();
            if (excluded(rel)) continue;
            if (c.isDirectory()) {
                deleteNotIn(c, rel, keep);
                String[] left = c.list();
                if (left != null && left.length == 0) //noinspection ResultOfMethodCallIgnored
                    c.delete();
            } else if (!keep.contains(rel)) {
                //noinspection ResultOfMethodCallIgnored
                c.delete();
            }
        }
    }

    // ------------------------------------------------------------------ io

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static void write(File f, String text) throws IOException {
        File p = f.getParentFile();
        if (p != null && !p.isDirectory() && !p.mkdirs()) throw new IOException("Can't create " + p);
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
    }

    static void deleteRecursive(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursive(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
