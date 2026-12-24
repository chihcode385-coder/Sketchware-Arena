package pro.sketchware.importer;

import a.a.a.eC;
import com.besome.sketch.beans.ViewBean;
import com.google.gson.Gson;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import pro.sketchware.activities.main.fragments.projects.ImportAndroidProjectSheet;
import pro.sketchware.managers.inject.InjectRootLayoutManager;
import pro.sketchware.tools.ViewBeanParser;

/** Real device folder/ZIP scanner -> layout selection -> converter/parser -> Designer model reload. */
public final class LayoutDesignImportTest {
    private static int checks;
    static boolean widgetInitialized;
    private static final Gson JSON = new com.google.gson.GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
    private static final String NS = " xmlns:android=\"http://schemas.android.com/apk/res/android\"";
    private static final String SIZE = " android:layout_width=\"match_parent\" android:layout_height=\"wrap_content\"";
    private static final AndroidProjectImporter.Listener LISTENER = new AndroidProjectImporter.Listener() {
        public void onLog(String message) { }
        public void onWarning(String message) { }
        public void onProgress(int percent, String step) { }
    };
    private static void check(boolean value, String why) { checks++; if (!value) throw new AssertionError(why); }
    private static void write(Path root, String path, String text) throws IOException {
        Path target = root.resolve(path); Files.createDirectories(target.getParent()); Files.writeString(target, text);
    }
    private static void detection() {
        Set<String> layouts = Set.of("special_screen", "activity_home", "activity_u_r_l", "dialog_box", "row_item");
        String[][] cases = {
            {"setContentView(R.layout.special_screen);", "special_screen"},
            {"this . setContentView ( com.example.R . layout . special_screen );", "special_screen"},
            {"DataBindingUtil.setContentView(this, R.layout.special_screen);", "special_screen"},
            {"DataBindingUtil.setContentView<SpecialScreenBinding>(this, R.layout.special_screen)", "special_screen"},
            {"setContentView(layoutInflater.inflate(R.layout.special_screen, null))", "special_screen"},
            {"View content = getLayoutInflater().inflate(R.layout.special_screen, null); setContentView(content);", "special_screen"},
            {"val content = layoutInflater.inflate(\n R.layout.special_screen, null\n)\nsetContentView(content)", "special_screen"},
            {"SpecialScreenBinding binding; setContentView(binding.getRoot());", "special_screen"},
            {"lateinit var binding: SpecialScreenBinding\nsetContentView(binding.root)", "special_screen"},
            {"val binding = SpecialScreenBinding.inflate(layoutInflater)\nsetContentView(binding.root)", "special_screen"},
            {"val binding by viewBinding(SpecialScreenBinding::inflate)\nsetContentView(binding.root)", "special_screen"},
            {"val binding by viewBinding<SpecialScreenBinding>()\nsetContentView(binding.root)", "special_screen"},
            {"ActivityURLBinding binding; setContentView(binding.getRoot());", "activity_u_r_l"},
            {"class OddActivity : AppCompatActivity(R.layout.special_screen)", "special_screen"},
            {"// setContentView(R.layout.dialog_box)\nsetContentView(R.layout.special_screen)", "special_screen"},
            {"/* setContentView(R.layout.dialog_box); */ setContentView(R.layout.special_screen)", "special_screen"},
            {"String s = \"setContentView(R.layout.dialog_box)\"; setContentView(R.layout.special_screen);", "special_screen"},
            {"val s = \"\"\"setContentView(R.layout.dialog_box)\"\"\"\nsetContentView(R.layout.special_screen)", "special_screen"},
            {"dialog.setContentView(R.layout.dialog_box); setContentView(R.layout.special_screen);", "special_screen"},
            {"RowItemBinding row = RowItemBinding.inflate(inflater); SpecialScreenBinding binding; setContentView(binding.getRoot());", "special_screen"},
            {"val binding = SpecialScreenBinding.inflate(layoutInflater)\nsetContentView(binding!!.root)", "special_screen"},
            {"var binding: SpecialScreenBinding? = null\nsetContentView(binding?.root)", "special_screen"},
            {"SpecialScreenBinding binding; setContentView(binding.getRoot(), new LayoutParams(-1, -1));", "special_screen"},
            {"setContentView(SpecialScreenBinding.inflate(layoutInflater).root)", "special_screen"},
            {"val content = R.layout.special_screen\nsetContentView(content)", "special_screen"},
            {"val binding = DataBindingUtil.inflate<SpecialScreenBinding>(layoutInflater, R.layout.special_screen, null, false)\nsetContentView(binding.root)", "special_screen"},
            {"class OddActivity : AppCompatActivity(R.layout.missing_resource)", "missing_resource"},
            {"setContentView(R.layout.missing_resource);", "missing_resource"},
            {"val x = inflater.inflate(R.layout.row_item, null)", null},
            {"dialog.setContentView(R.layout.dialog_box)", null},
            {"// setContentView(R.layout.special_screen)", null},
            {"val s = \"setContentView(R.layout.special_screen)\"", null},
            {"RowItemBinding row = RowItemBinding.inflate(inflater);", null},
            {"val content = if (night) inflate(R.layout.special_screen) else inflate(R.layout.dialog_box)\nsetContentView(content)", null}
        };
        for (String[] c : cases) check(Objects.equals(c[1], ActivityLayoutDetector.detect(c[0], layouts, "odd", "OddActivity")), "layout detection: " + c[0]);
        check("activity_home".equals(ActivityLayoutDetector.detect("", layouts, "main", "HomeActivity")), "Activity-name guess lost");
        check("odd".equals(ActivityLayoutDetector.detect("", Set.of("odd"), "main", "OddActivity")), "plain filename fallback");
    }
    @SuppressWarnings("unchecked")
    private static ArrayList<ViewBean> parse(AndroidProjectImporter importer, File xml, String screen, InjectRootLayoutManager roots) throws Exception {
        Method method = AndroidProjectImporter.class.getDeclaredMethod("parseLayout", File.class, String.class, InjectRootLayoutManager.class);
        method.setAccessible(true);
        try { return (ArrayList<ViewBean>) method.invoke(importer, xml, screen, roots); }
        catch (InvocationTargetException e) { if (e.getCause() instanceof Exception x) throw x; throw e; }
    }
    private static void saved(ArrayList<ViewBean> views, String screen) throws Exception {
        eC model = new eC("xml-design"); model.c.put(screen, views); model.a(screen);
        StringBuffer serialized = new StringBuffer(); model.b(serialized);
        eC reopened = new eC("xml-design"); reopened.b(new BufferedReader(new StringReader(serialized.toString())));
        check(JSON.toJson(views).equals(JSON.toJson(reopened.c.get(screen))), "Designer views changed on save/reopen: " + screen);
    }
    private static Map<String, String> pipeline(Path project, String sc) throws Exception {
        var info = new AndroidProjectScanner(null).scan(project.toFile());
        check(info.layouts.size() == 4, "default + qualified-only resources not all collected: " + info.layouts);
        check(info.layouts.get("special_screen").getParentFile().getName().equals("layout"), "qualified layout replaced default");
        check(info.layouts.get("only_land").getParentFile().getName().equals("layout-land"), "qualified fallback not deterministic");
        check(info.activities.size() == 3, "fixture Activities not scanned");
        var importer = new AndroidProjectImporter(LISTENER);
        var roots = new InjectRootLayoutManager(sc);
        Method detect = AndroidProjectImporter.class.getDeclaredMethod("detectLayout", String.class, AndroidProjectScanner.ProjectInfo.class, String.class, String.class);
        detect.setAccessible(true);
        Map<String, String> designs = new TreeMap<>();
        for (var activity : info.activities) {
            String source = AndroidProjectScanner.readText(activity.sourceFile);
            String name = (String) detect.invoke(null, source, info, activity.launcher ? "main" : "other", activity.simpleName());
            check(name != null && info.layouts.containsKey(name), "Activity has no matched XML: " + activity.className);
            var views = parse(importer, info.layouts.get(name), name + ".xml", roots);
            check(!views.isEmpty(), "layout became empty: " + name);
            check(views.stream().anyMatch(v -> v.id.equals(name.equals("special_screen") ? "content_root" : name.equals("only_land") ? "land_label" : "single_label")), "original root ID lost: " + name);
            check(roots.getLayoutByFileName(name + ".xml").getClassName().equals("FrameLayout"), "safe root not saved");
            saved(views, name + ".xml"); designs.put(name, JSON.toJson(views));
        }
        var restoredRoots = new InjectRootLayoutManager(sc);
        check(restoredRoots.get().size() == 3, "root configuration did not persist");
        // Exact preview route must now parse root IDs too, instead of emitting an empty view context.
        var options = new AndroidProjectImporter.Options(); options.packageName = "fixture.imported";
        check(importer.preview(info, options).size() == 3, "full preview missed screens");
        Method verify = AndroidProjectImporter.class.getDeclaredMethod("verifyPreparedInputs"); verify.setAccessible(true);
        verify.invoke(importer);
        Path selected = info.layouts.get("only_land").toPath(); String original = Files.readString(selected);
        boolean stale = false;
        try {
            Files.writeString(selected, original.replace("Landscape", "Changed after review"));
            try { verify.invoke(importer); } catch (InvocationTargetException expected) {
                stale = expected.getCause() instanceof IOException && expected.getCause().getMessage().contains("changed after preview");
            }
        } finally { Files.writeString(selected, original); }
        check(stale, "qualified XML change bypassed the prepared-preview stale guard");
        verify.invoke(importer);
        return designs;
    }
    private static void roots(Path temp) throws Exception {
        var importer = new AndroidProjectImporter(LISTENER);
        String[][] examples = {
            {"<TextView" + NS + SIZE + " android:id=\"@+id/single\" android:text=\"Hello XML\"/>", "single", "TextView"},
            {"<WebView" + NS + SIZE + " android:id=\"@+id/web\"/>", "web", "WebView"},
            {"<LinearLayout" + NS + SIZE + " android:id=\"@+id/container\"><TextView" + SIZE + " android:id=\"@+id/child\"/></LinearLayout>", "container", "LinearLayout"},
            {"<layout" + NS + "><data/><TextView" + SIZE + " android:id=\"@+id/bound\" android:text=\"@{vm.text}\"/></layout>", "bound", "TextView"},
            {"<androidx.constraintlayout.widget.ConstraintLayout" + NS + SIZE + " android:id=\"@+id/constrained\"><TextView" + SIZE + " android:id=\"@+id/child\"/></androidx.constraintlayout.widget.ConstraintLayout>", "constrained", "RelativeLayout"},
            {"<com.example.CustomView" + NS + SIZE + " android:id=\"@+id/custom\"/>", "custom", "com.example.CustomView"},
            {"<merge" + NS + "><TextView" + SIZE + " android:id=\"@+id/merged\"/></merge>", "merged", "TextView"},
            {"<com.google.android.material.card.MaterialCardView" + NS + SIZE + " android:id=\"@+id/card\"><TextView" + SIZE + " android:id=\"@+id/child\"/></com.google.android.material.card.MaterialCardView>", "card", "com.google.android.material.card.MaterialCardView"}
        };
        int i = 0;
        for (String[] example : examples) {
            Path file = temp.resolve("roots/res/layout/example" + i++ + ".xml"); Files.createDirectories(file.getParent()); Files.writeString(file, example[0]);
            var views = parse(importer, file.toFile(), "root.xml", null);
            check(views.stream().anyMatch(v -> v.id.equals(example[1]) && v.convert.equals(example[2])), "root not retained: " + example[0]);
            for (ViewBean view : views) check(view.parent.equals("root") || views.stream().anyMatch(p -> p.id.equals(view.parent)), "orphan child");
            if (example[1].equals("single")) check(views.get(0).text.text.equals("Hello XML"), "root text lost");
            saved(views, "root.xml");
        }
        String metadataOnly = "pro.sketchware.importer.LayoutMetadataOnlyView";
        check(ViewBeanParser.getViewTypeByClassName(metadataOnly) == ViewBean.VIEW_TYPE_LAYOUT_LINEAR, "metadata hierarchy lookup failed");
        var metadataParser = new ViewBeanParser("<" + metadataOnly + NS + SIZE + "><TextView" + SIZE + " android:id=\"@+id/metadata_child\"/></" + metadataOnly + ">");
        metadataParser.setSkipRoot(true);
        check(metadataParser.parse().size() == 1, "metadata-only root not parsed");
        check(!widgetInitialized, "type lookup initialized/constructed a custom Android widget");
        // Existing single-screen conversion must not acquire an extra root automatically.
        String text = examples[0][0];
        check(!new LayoutXmlConverter().convert(text).xml.contains("FrameLayout"), "code-import converter behavior changed");
        var parser = new ViewBeanParser(LayoutXmlConverter.wrapForDesigner(text)); parser.setSkipRoot(true);
        check(parser.parse().size() == 1, "unconverted fallback loses leaf root");
        boolean failed = false;
        Path broken = temp.resolve("broken.xml"); Files.writeString(broken, "<LinearLayout><TextView></LinearLayout>");
        try { parse(importer, broken.toFile(), "broken.xml", null); } catch (Exception expected) { failed = true; }
        check(failed, "malformed XML silently accepted as an empty layout");
    }
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("xml-design-import-");
        var field = pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot"); field.setAccessible(true);
        Object before = field.get(null); field.set(null, temp.resolve("storage").toString());
        try {
            detection(); roots(temp);
            Path project = temp.resolve("phone");
            write(project, "app/build.gradle", "plugins { id 'com.android.application' }\nandroid { namespace 'fixture.xml' }\n");
            write(project, "app/src/main/AndroidManifest.xml", "<manifest" + NS + " package=\"fixture.xml\"><application android:label=\"XML fixture\"><activity android:name=\".OddActivity\"><intent-filter><action android:name=\"android.intent.action.MAIN\"/><category android:name=\"android.intent.category.LAUNCHER\"/></intent-filter></activity><activity android:name=\".LandscapeActivity\"/><activity android:name=\".BoundActivity\"/></application></manifest>");
            write(project, "app/src/main/java/fixture/xml/OddActivity.java", "package fixture.xml; class OddActivity extends Activity { void onCreate(Bundle b){super.onCreate(b); setContentView(fixture.xml.R . layout . special_screen);}} ");
            write(project, "app/src/main/kotlin/fixture/xml/LandscapeActivity.kt", "package fixture.xml\nclass LandscapeActivity : AppCompatActivity(R.layout.only_land) { }\n");
            write(project, "app/src/main/kotlin/fixture/xml/BoundActivity.kt", "package fixture.xml\nclass BoundActivity : Activity() {\nval binding = SingleLabelBinding.inflate(layoutInflater)\nfun onCreate() { setContentView(binding.root) }\n}");
            write(project, "app/src/main/res/layout/special_screen.xml", "<LinearLayout" + NS + SIZE + " android:id=\"@+id/content_root\"><TextView" + SIZE + " android:id=\"@+id/label\" android:text=\"Default\"/></LinearLayout>");
            write(project, "app/src/main/res/layout-land/special_screen.xml", "<TextView" + NS + SIZE + " android:text=\"Wrong variant\"/>");
            write(project, "app/src/main/res/layout-land/only_land.xml", "<TextView" + NS + SIZE + " android:id=\"@+id/land_label\" android:text=\"Landscape\"/>");
            write(project, "app/src/main/res/layout-night/only_land.xml", "<TextView" + NS + SIZE + " android:text=\"Night\"/>");
            write(project, "app/src/main/res/layout/single_label.xml", "<TextView" + NS + SIZE + " android:id=\"@+id/single_label\" android:text=\"Binding root\"/>");
            write(project, "app/src/main/res/layout/dialog_box.xml", "<TextView" + NS + SIZE + " android:text=\"Unassigned custom view\"/>");
            var folder = pipeline(project, "folder");
            Path archive = temp.resolve("phone.zip");
            try (var out = new ZipOutputStream(Files.newOutputStream(archive)); var files = Files.walk(project)) {
                for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                    out.putNextEntry(new ZipEntry("downloaded-project/" + project.relativize(file).toString().replace('\\', '/'))); Files.copy(file, out); out.closeEntry();
                }
            }
            Method unzip = ImportAndroidProjectSheet.class.getDeclaredMethod("unzip", File.class, File.class); unzip.setAccessible(true);
            Path extracted = temp.resolve("unzipped"); unzip.invoke(null, archive.toFile(), extracted.toFile());
            check(folder.equals(pipeline(extracted, "zip")), "device ZIP/folder design results differ");
            System.out.println("LayoutDesignImportTest: " + checks + " checks PASS (real parser/model; device folder + ZIP)");
        } finally {
            field.set(null, before);
            try (var files = Files.walk(temp)) { for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
        }
    }
}

/** Package-level XML tag (nested Java class names contain '$', which isn't an XML name). */
final class LayoutMetadataOnlyView extends android.widget.LinearLayout {
    static { LayoutDesignImportTest.widgetInitialized = true; }
    public LayoutMetadataOnlyView(android.content.Context context) {
        super(context);
        throw new AssertionError("Parser constructed an Android widget");
    }
}
