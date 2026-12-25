package pro.sketchware.activities.main.fragments.projects_store;

import a.a.a.eC;
import com.besome.sketch.beans.*;
import pro.sketchware.importer.*;
import pro.sketchware.activities.main.fragments.projects.ImportAndroidProjectSheet;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Real archives -> production Sketchub router -> existing sheet extraction/scanner/converter/model. No network/UI. */
public final class SketchubProjectArchiveTest {
    static int checks;
    static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    interface Work{void run()throws Exception;}
    static void rejects(Work work,String why)throws Exception{try{work.run();throw new AssertionError("Accepted "+why);}catch(IOException expected){checks++;}}
    static byte[] bytes(String text){return text.getBytes(StandardCharsets.UTF_8);}
    static byte[] zip(Map<String,byte[]> entries)throws IOException {
        var result=new ByteArrayOutputStream();
        try(var out=new ZipOutputStream(result)) {
            for(var entry:entries.entrySet()) {
                var item=new ZipEntry(entry.getKey());CRC32 crc=new CRC32();crc.update(entry.getValue());
                item.setMethod(ZipEntry.STORED);item.setSize(entry.getValue().length);item.setCompressedSize(entry.getValue().length);item.setCrc(crc.getValue());
                out.putNextEntry(item);out.write(entry.getValue());out.closeEntry();
            }
        }
        return result.toByteArray();
    }
    static byte[] swb(boolean libraries)throws IOException {
        var files=new LinkedHashMap<String,byte[]>();files.put("project",bytes("encrypted project metadata"));files.put("data/logic",bytes("saved blocks"));files.put("data/view",bytes("saved Designer"));
        if(libraries)files.put("local_libs/fixture/config",bytes("library"));return zip(files);
    }
    static Map<String,byte[]> android(String prefix,boolean kotlin) {
        var files=new LinkedHashMap<String,byte[]>();
        files.put(prefix+"settings.gradle.kts",bytes("include(\":app\")"));
        files.put(prefix+"app/build.gradle.kts",bytes("plugins { id(\"com.android.application\") }\nandroid { namespace = \"fixture.sketchub\" }"));
        files.put(prefix+"app/src/main/AndroidManifest.xml",bytes("""
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="fixture.sketchub">
                 <application android:label="Sketchub source"><activity android:name=".MainActivity" android:exported="true">
                  <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
                 </activity></application>
                </manifest>
                """));
        files.put(prefix+"app/src/main/res/layout/activity_main.xml",bytes("""
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android" android:id="@+id/linear1" android:orientation="vertical" android:layout_width="match_parent" android:layout_height="match_parent">
                 <TextView android:id="@+id/label" android:layout_width="wrap_content" android:layout_height="wrap_content" android:text="Imported"/>
                </LinearLayout>
                """));
        String code=kotlin?"""
                package fixture.sketchub
                import android.app.Activity
                import android.os.Bundle
                class MainActivity : Activity() {
                  private var caption: String = "ready"
                  override fun onCreate(saved: Bundle?) { super.onCreate(saved); setContentView(R.layout.activity_main); update("start") }
                  override fun onResume() { super.onResume(); caption = "resumed" }
                  private fun update(text: String) { caption = text }
                }
                """:"""
                package fixture.sketchub;
                import android.app.Activity;
                import android.os.Bundle;
                public class MainActivity extends Activity {
                  private String caption = "ready";
                  @Override public void onCreate(Bundle saved) { super.onCreate(saved); setContentView(R.layout.activity_main); update("start"); }
                  @Override public void onResume() { super.onResume(); caption = "resumed"; }
                  private void update(String text) { caption = text; }
                }
                """;
        files.put(prefix+"app/src/main/"+(kotlin?"kotlin":"java")+"/fixture/sketchub/MainActivity."+(kotlin?"kt":"java"),bytes(code));
        files.put(prefix+"app/src/main/assets/sample.zip",bytes("asset, not a nested project"));
        return files;
    }
    static SketchubProjectArchive.Session stage(Path cache,byte[] data)throws IOException {
        var session=SketchubProjectArchive.create(cache.toFile());Files.write(session.download.toPath(),data);return session;
    }
    static void invalid(Path cache,byte[] data,String why)throws Exception {
        var session=stage(cache,data);Path dir=session.download.toPath().getParent();
        rejects(session::inspect,why);check(!Files.exists(dir),"invalid archive staging not cleaned: "+why);
    }
    static void routeAndConvert(Path root,byte[] data,boolean kotlin)throws Exception {
        try(var session=stage(root.resolve("cache"),data)) {
            var candidates=session.inspect();check(candidates.size()==1&&candidates.get(0).kind==SketchubProjectArchive.Kind.ANDROID,"Android source did not route to importer");
            var candidate=candidates.get(0);check(candidate.file.isFile(),"source file removed before importer reads it");
            Path extracted=Files.createTempDirectory(root,"source-");
            var unzip=ImportAndroidProjectSheet.class.getDeclaredMethod("unzip",File.class,File.class);unzip.setAccessible(true);
            try{unzip.invoke(null,candidate.file,extracted.toFile());}catch(java.lang.reflect.InvocationTargetException error){throw new AssertionError(error.getCause());}
            var info=new AndroidProjectScanner(null).scan(extracted.toFile());check(info.activities.size()==1,"source scanner lost Activity");
            var activity=info.activities.get(0);check(activity.isKotlin()==kotlin&&activity.sourceFile!=null,"Java/Kotlin source not preserved");
            check(info.layouts.containsKey("activity_main"),"XML layout not available to Designer converter");
            var options=new AndroidProjectImporter.Options();options.packageName="imported.sketchub";
            var importer=new AndroidProjectImporter((AndroidProjectImporter.Listener)null);
            var review=importer.preview(info,options);check(review.size()==1&&review.get(0).items.stream().anyMatch(i->i.kind.equals("MoreBlock")),"shared pre-import inventory review skipped");
            var context=new JavaLogicConverter.Context();context.activityName="MainActivity";context.targetPackage="imported.sketchub";context.convertBlocks=true;context.views.put("label",4);context.views.put("linear1",0);context.layoutRenames.put("activity_main","main");
            var conversion=ActivityImportPipeline.convertFile(context,activity.sourceFile,activity.simpleName());
            check(conversion.logic.variables.stream().anyMatch(v->v.name.equals("caption")),"Variables lost in Sketchub source conversion");
            check(conversion.logic.events.stream().anyMatch(v->v.bean.eventName.equals("onResume")),"Event lost in Sketchub source conversion");
            check(conversion.logic.moreBlocks.stream().anyMatch(v->v.name.equals("update")),"More Block lost in Sketchub source conversion");
            eC model=new eC("173");ImportedLogicWriter.applyResult(model,"MainActivity.java",conversion.logic,true);
            check(model.k("MainActivity.java").stream().anyMatch(v->v.second.equals("caption")),"converted Variables not stored in real model");
            check(model.i("MainActivity.java").stream().anyMatch(v->v.first.equals("update")),"converted More Block not stored in real model");
            var parser=AndroidProjectImporter.class.getDeclaredMethod("parseLayout",File.class,String.class,pro.sketchware.managers.inject.InjectRootLayoutManager.class);parser.setAccessible(true);
            @SuppressWarnings("unchecked") var views=(ArrayList<ViewBean>)parser.invoke(importer,info.layouts.get("activity_main"),"main.xml",null);
            check(views.stream().anyMatch(v->v.id.equals("label")&&v.type==4),"layout not converted to Designer views");model.c.put("main.xml",views);
            StringBuffer logic=new StringBuffer(),design=new StringBuffer();model.a(logic);model.b(design);eC reopened=new eC("173");reopened.a(new BufferedReader(new StringReader(logic.toString())));reopened.b(new BufferedReader(new StringReader(design.toString())));
            check(reopened.i("MainActivity.java").size()==model.i("MainActivity.java").size()&&reopened.c.get("main.xml").size()==views.size(),"Sketchub converted Logic/Designer save/reopen failed");
        }
    }
    public static void main(String[]args)throws Exception {
        Path root=Files.createTempDirectory("sketchub-source-");Path cache=root.resolve("cache");
        var rootField=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");rootField.setAccessible(true);Object old=rootField.get(null);rootField.set(null,root.toString());
        try {
            byte[] backup=swb(true);
            try(var session=stage(cache,backup)) {
                var choices=session.inspect();check(choices.size()==1&&choices.get(0).kind==SketchubProjectArchive.Kind.SWB,"direct SWB misclassified");
                check(choices.get(0).localLibraries,"SWB library-copy choice lost");check(Arrays.equals(backup,Files.readAllBytes(choices.get(0).file.toPath())),"SWB bytes changed before restore");
            }
            for(String ext:List.of(".swb",".sh",".zip"))try(var session=stage(cache,zip(Map.of("project-wrapper/demo"+ext,backup)))) {
                var c=session.inspect();check(c.size()==1&&c.get(0).kind==SketchubProjectArchive.Kind.SWB,"wrapped backup "+ext);
                check(Arrays.equals(backup,Files.readAllBytes(c.get(0).file.toPath())),"wrapped backup was re-encoded");
            }
            try(var one=stage(cache,backup);var two=stage(cache,backup)){check(!one.download.equals(two.download),"concurrent downloads overwrite each other");}
            routeAndConvert(root,zip(android("",false)),false);
            routeAndConvert(root,zip(android("repository-main/",true)),true);
            // A local-header name must not change the central-directory entries reviewed by the router.
            byte[] centralSource=zip(android("",false));int localNameLength=(centralSource[26]&255)|((centralSource[27]&255)<<8);
            Arrays.fill(centralSource,30,30+localNameLength,(byte)'x');
            routeAndConvert(root,centralSource,false);
            routeAndConvert(root,zip(Map.of("download/AndroidProject.zip",zip(android("nested/",false)))),false);
            var mixed=new LinkedHashMap<>(android("source/",false));mixed.put("Saved.swb",backup);
            try(var session=stage(cache,zip(mixed))){var c=session.inspect();check(c.size()==2&&c.stream().anyMatch(v->v.kind==SketchubProjectArchive.Kind.ANDROID)&&c.stream().anyMatch(v->v.kind==SketchubProjectArchive.Kind.SWB),"mixed download must offer source vs backup choice");}
            try(var session=stage(cache,zip(Map.of("one.swb",swb(false),"two.swb",backup)))){check(session.inspect().size()==2,"multiple backups must not silently choose first");}
            var priority=new LinkedHashMap<String,byte[]>();priority.put("project",bytes("metadata"));priority.put("data/logic",bytes("blocks"));priority.put("resources/assets/random.zip",bytes("not a ZIP"));
            try(var session=stage(cache,zip(priority))){check(session.inspect().get(0).kind==SketchubProjectArchive.Kind.SWB,"SWB internal ZIP assets incorrectly unwrapped");}
            invalid(cache,bytes("<html>captcha or login page</html>"),"HTML response");invalid(cache,new byte[0],"empty response");
            invalid(cache,zip(Map.of("settings.gradle",bytes("include ':app'"))),"Gradle-only file is not a source project");
            invalid(cache,zip(Map.of("AndroidManifest.xml",bytes("binary APK manifest"),"classes.dex",new byte[]{1,2})),"APK is not Android source");
            invalid(cache,zip(Map.of("classes.jar",new byte[]{1},"AndroidManifest.xml",bytes("library"))),"AAR is not Android source");
            invalid(cache,zip(Map.of("project",bytes("missing data"))),"incomplete SWB");
            for(String name:List.of("../escape.txt","/escape.txt","C:/escape.txt","a\\escape.txt","a/./bad","a//bad","a/../../bad","a/evil\u0000name")){
                var files=new LinkedHashMap<>(android("",false));files.put(name,bytes("bad"));invalid(cache,zip(files),"unsafe path "+name);
            }
            invalid(cache,zip(Map.of("same",bytes("file"),"same/child",bytes("child"))),"file/directory prefix collision");
            invalid(cache,zip(Map.of("same",bytes("file"),"same/",new byte[0])),"duplicate normalized file/directory name");
            byte[] corrupt=zip(Map.of("project",bytes("ORIGINAL"),"data/logic",bytes("blocks")));byte[] needle=bytes("ORIGINAL");
            for(int i=0;i<=corrupt.length-needle.length;i++)if(Arrays.equals(Arrays.copyOfRange(corrupt,i,i+needle.length),needle)){corrupt[i]='X';break;}
            invalid(cache,corrupt,"CRC mismatch");
            byte[] truncated=Arrays.copyOf(backup,backup.length-18);invalid(cache,truncated,"truncated central directory");
            byte[] deep=backup;for(int i=0;i<5;i++)deep=zip(Map.of("nested.zip",deep));invalid(cache,deep,"nested archive depth");
            var many=new LinkedHashMap<String,byte[]>();for(int i=0;i<65;i++)many.put("project"+i+".swb",backup);invalid(cache,zip(many),"too many nested archives");
            byte[] oversized=zip(Map.of("project",bytes("metadata"),"data/logic",bytes("blocks")));
            for(int i=0;i<oversized.length-28;i++)if(oversized[i]==0x50&&oversized[i+1]==0x4b&&oversized[i+2]==1&&oversized[i+3]==2){long n=SketchubProjectArchive.MAX_BYTES+1;for(int k=0;k<4;k++)oversized[i+24+k]=(byte)(n>>(8*k));break;}
            invalid(cache,oversized,"oversized declared entry");
            var close=stage(cache,backup);File directory=close.download.getParentFile();close.inspect();close.close();close.close();check(!directory.exists(),"successful/cancelled session cache not cleaned");rejects(close::inspect,"closed session");
            rejects(()->SketchubProjectArchive.copyDownload(new ByteArrayInputStream(new byte[0]),new ByteArrayOutputStream()),"empty streamed download");
            InputStream huge=new InputStream(){long remaining=SketchubProjectArchive.MAX_BYTES+1;public int read(){return remaining-->0?0:-1;}public int read(byte[] b,int off,int length){if(remaining<=0)return -1;int n=(int)Math.min(remaining,length);remaining-=n;return n;}};
            rejects(()->SketchubProjectArchive.copyDownload(huge,new OutputStream(){public void write(int b){}public void write(byte[]b,int o,int n){}}),"oversized streamed download");
            check(SketchubProjectArchive.copyDownload(new ByteArrayInputStream(backup),new ByteArrayOutputStream())==backup.length,"bounded download changed byte count");
            System.out.println("SketchubProjectArchiveTest: "+checks+" checks PASS (real ZIP/router/source-review/Java+Kotlin/XML/model save-reopen)");
        }finally{rootField.set(null,old);}
    }
}
