package pro.sketchware.importer;

import a.a.a.eC;
import com.besome.sketch.beans.BlockBean;
import com.google.gson.Gson;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import pro.sketchware.activities.github.GitHubImportRouteTest;

/** Real scanner -> file conversion -> real eC model writer. No Activity/UI/network/Gradle build. */
public final class ProjectImportPipelineTest {
    private static final Gson JSON = new Gson();
    private static void check(boolean condition, String why) { if (!condition) throw new AssertionError(why); }
    private static void write(Path root, String name, String text) throws IOException {
        Path path=root.resolve(name); Files.createDirectories(path.getParent()); Files.writeString(path,text);
    }
    private static JavaLogicConverter.Context context(String name, boolean blocks) {
        JavaLogicConverter.Context c = new JavaLogicConverter.Context();
        c.activityName=name; c.targetPackage="imported.demo"; c.convertBlocks=blocks;
        c.classRenames.put("PhoneActivity","MainActivity"); c.classRenames.put("DetailsActivity","DetailsActivity");
        c.fqcnRenames.put("fixture.phone.PhoneActivity","imported.demo.MainActivity");
        c.fqcnRenames.put("fixture.phone.DetailsActivity","imported.demo.DetailsActivity");
        c.layoutRenames.put("activity_phone","main"); c.views.put("label",4);
        c.screenNames.addAll(List.of("MainActivity","DetailsActivity")); return c;
    }
    private static Map<String,ActivityImportPipeline.Conversion> scanAndConvert(Path root) throws Exception {
        var info=new AndroidProjectScanner(null).scan(root.toFile());
        check(info.activities.size()==2,"scanner did not discover both Java/Kotlin screens: "+info.activities.size());
        Map<String,ActivityImportPipeline.Conversion> out=new TreeMap<>();
        for(var a:info.activities) {
            check(a.sourceFile!=null,"Activity source missing: "+a.className);
            String name=a.launcher?"MainActivity":"DetailsActivity";
            var c=context(name,true); String before=JSON.toJson(c);
            var converted=ActivityImportPipeline.convertFile(c,a.sourceFile,a.simpleName());
            check(before.equals(JSON.toJson(c)),"project context/options/renames were mutated");
            var pasted=ActivityImportPipeline.convert(c,AndroidProjectScanner.readText(a.sourceFile),a.simpleName(),a.isKotlin());
            check(JSON.toJson(converted.logic).equals(JSON.toJson(pasted.logic)),"file and single-screen import diverged: "+name);
            check(Objects.equals(converted.extrasSource(c.targetPackage),pasted.extrasSource(c.targetPackage)),"Kotlin extras diverged");
            assertStructure(converted.logic,name);
            assertModelPersistence(converted.logic,name);
            out.put(name,converted);
        }
        return out;
    }
    private static void assertStructure(JavaLogicConverter.Result r,String name) {
        check(r.variables.stream().anyMatch(v->v.type==1&&v.name.equals("score")),name+": initialized Number missing");
        check(r.variables.stream().anyMatch(v->v.type==2&&v.name.equals("caption")),name+": initialized String missing");
        check(r.variables.stream().anyMatch(v->v.type==6&&v.name.contains("int count")),name+": Int type lost");
        check(r.events.stream().anyMatch(e->e.bean.eventName.equals("onResume")),name+": lifecycle event missing");
        check(r.moreBlocks.stream().anyMatch(m->m.name.equals("update")),name+": separate MoreBlock missing");
        check(r.moreBlocks.stream().anyMatch(m->m.name.equals("next[d|int]")),name+": typed return missing");
        check(r.moreBlocks.stream().noneMatch(m->m.name.equals("importedMembers")),name+": supported members still grouped as source "+r.warnings);
        check(r.initializeLogic.stream().anyMatch(b->b.opCode.equals("definedFunc")),name+": rewritten call not native");
        check(r.blockStatements>0,name+": whole screen downgraded to source");
    }
    private static void assertModelPersistence(JavaLogicConverter.Result r,String name) {
        String screen=name+".java"; eC model=new eC("jvm-project-import-regression");
        int added=ImportedLogicWriter.applyResult(model,screen,r,true);
        check(added==r.events.size()+r.moreBlocks.size()+1,"wrong model write count");
        check(model.k(screen).stream().anyMatch(v->v.first==1&&v.second.equals("score")),"Number not stored in Variables");
        check(model.k(screen).stream().anyMatch(v->v.first==6&&v.second.contains("int count")),"typed Variable not stored");
        for(var e:r.events) {
            check(model.g(screen).stream().anyMatch(v->v.eventType==e.bean.eventType&&v.targetId.equals(e.bean.targetId)&&v.eventName.equals(e.bean.eventName)),"event registration lost");
            check(JSON.toJson(model.a(screen,e.key())).equals(JSON.toJson(e.blocks)),"event graph not saved under correct key");
        }
        for(var m:r.moreBlocks) {
            check(model.i(screen).stream().anyMatch(p->p.first.equals(m.name)&&p.second.equals(m.spec)),"MoreBlock name/spec/return tag lost: "+m.name);
            check(JSON.toJson(model.a(screen,m.name+"_moreBlock")).equals(JSON.toJson(m.blocks)),"MoreBlock graph lost");
        }
        check(JSON.toJson(model.a(screen,"onCreate_initializeLogic")).equals(JSON.toJson(r.initializeLogic)),"onCreate graph lost");
        int vars=model.k(screen).size(),events=model.g(screen).size(),functions=model.i(screen).size();
        ImportedLogicWriter.applyResult(model,screen,r,true);
        check(model.k(screen).size()==vars&&model.g(screen).size()==events&&model.i(screen).size()==functions,"duplicate declarations on replacement");
        ArrayList<BlockBean> current=model.a(screen,"onCreate_initializeLogic"); int previous=current.size();
        ImportedLogicWriter.applyResult(model,screen,r,false);
        var merged=model.a(screen,"onCreate_initializeLogic");
        check(merged.size()==previous+r.initializeLogic.size(),"append mode broke");
        check(merged.stream().map(b->b.id).distinct().count()==merged.size(),"merged block IDs clash");
        check(model.k("UnrelatedActivity.java").isEmpty(),"logic leaked to a different screen");
    }
    public static void main(String[] args) throws Exception {
        Path temp=Files.createTempDirectory("project-import-parity-");
        // BlockBean.clone builds parameter class info using the custom-components registry.
        // Redirect its file lookup to our empty temporary root, without invoking Android storage APIs.
        var rootField=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");
        rootField.setAccessible(true); Object previousRoot=rootField.get(null); rootField.set(null,temp.toString());
        try {
            Path phone=temp.resolve("phone");
            write(phone,"settings.gradle","include ':app'\n");
            write(phone,"app/build.gradle","plugins { id 'com.android.application' }\nandroid { namespace 'fixture.phone' }\n");
            write(phone,"app/src/main/AndroidManifest.xml","""
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="fixture.phone">
                  <application android:label="Phone fixture">
                    <activity android:name=".PhoneActivity" android:exported="true">
                      <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
                    </activity><activity android:name=".DetailsActivity"/>
                  </application>
                </manifest>
                """);
            write(phone,"app/src/main/res/layout/activity_phone.xml","""
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android" android:layout_width="match_parent" android:layout_height="match_parent">
                  <TextView android:id="@+id/label" android:layout_width="wrap_content" android:layout_height="wrap_content"/>
                </LinearLayout>
                """);
            write(phone,"app/src/main/java/fixture/phone/PhoneActivity.java","""
                package fixture.phone;
                import android.app.Activity;
                import android.os.Bundle;
                public class PhoneActivity extends Activity {
                  private double score = 3.5;
                  private String caption = "ready";
                  private int count = 4;
                  @Override public void onCreate(Bundle saved) { super.onCreate(saved); setContentView(R.layout.activity_phone); update("start"); }
                  @Override public void onResume() { super.onResume(); score = score + 1; }
                  private void update(String text) { caption = text; }
                  private int next(int value) { return value + 1; }
                }
                """);
            write(phone,"app/src/main/kotlin/fixture/phone/DetailsActivity.kt","""
                package fixture.phone
                import android.app.Activity
                import android.os.Bundle
                const val IMPORT_MARK = "kept"
                class DetailsActivity : Activity() {
                  private var score: Double = 3.5
                  private var caption: String = "ready"
                  private var count: Int = 4
                  override fun onCreate(saved: Bundle?) {
                    super.onCreate(saved)
                    setContentView(R.layout.activity_phone)
                    update("start")
                  }
                  override fun onResume() {
                    super.onResume()
                    score = score + 1.0
                  }
                  private fun update(text: String) { caption = text }
                  private fun next(value: Int): Int { return value + 1 }
                }
                """);
            var local=scanAndConvert(phone);
            check(local.get("DetailsActivity").extrasSource("imported.demo").contains("IMPORT_MARK"),"Kotlin top-level declarations lost");
            Path zip=temp.resolve("repository.zip");
            try(ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(zip));var paths=Files.walk(phone)) {
                for(Path f:paths.filter(Files::isRegularFile).toList()) {
                    out.putNextEntry(new ZipEntry("sample-main/"+phone.relativize(f).toString().replace(File.separatorChar,'/')));
                    Files.copy(f,out);out.closeEntry();
                }
            }
            GitHubImportRouteTest.check(zip.toFile());
            Path unpack=temp.resolve("downloaded");Files.createDirectories(unpack);
            try(ZipInputStream in=new ZipInputStream(Files.newInputStream(zip))) {
                for(ZipEntry e;(e=in.getNextEntry())!=null;) {
                    Path out=unpack.resolve(e.getName()).normalize();check(out.startsWith(unpack),"unsafe fixture ZIP path");
                    Files.createDirectories(out.getParent());Files.copy(in,out);
                }
            }
            var github=scanAndConvert(unpack);
            for(String name:local.keySet())check(JSON.toJson(local.get(name).logic).equals(JSON.toJson(github.get(name).logic)),"phone/GitHub archive conversion mismatch: "+name);
            var disabled=context("DetailsActivity",false);
            var disabledResult=ActivityImportPipeline.convertFile(disabled,phone.resolve("app/src/main/kotlin/fixture/phone/DetailsActivity.kt").toFile(),"DetailsActivity");
            check(!disabled.convertBlocks&&disabledResult.logic.blockStatements==0,"explicit source-statement option ignored");
            check(disabledResult.logic.moreBlocks.stream().anyMatch(m->m.name.equals("update")),"source option reverted structural members to the old grouping");
            var fallback=context("MainActivity",true);
            var recovered=ActivityImportPipeline.convert(fallback,"""
                class PhoneActivity extends Activity {
                  void onCreate(Bundle saved) { super.onCreate(saved); int unsupported = ; closeScreen(); }
                  void onResume() { super.onResume(); finish(); }
                  private void closeScreen() { finish(); }
                }
                ""","PhoneActivity",false);
            check(!recovered.logic.warnings.isEmpty()&&recovered.logic.sourceStatements>0,"Java parser fallback not reported/preserved");
            check(recovered.logic.blockStatements>0&&fallback.convertBlocks,"fallback disabled native conversion globally");
            System.out.println("PASS phone directory / GitHub-wrapped ZIP / single-screen parity; Java+Kotlin Variables, lifecycle, MoreBlocks, extras; real eC writer/read-back, replace/append graphs; fallback/options isolation");
        } finally { rootField.set(null,previousRoot); try(var paths=Files.walk(temp)) { for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p); } }
    }
}
