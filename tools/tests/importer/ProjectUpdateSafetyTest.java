package pro.sketchware.importer;

import a.a.a.*;
import com.besome.sketch.beans.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static pro.sketchware.importer.ImportReviewModel.*;

/** Regression: a logic-only source update must not save an incomplete Designer model or discard .bak/view. */
public final class ProjectUpdateSafetyTest {
    private static int checks;
    private static void check(boolean yes,String why){checks++;if(!yes)throw new AssertionError(why);}
    private static File data(String sc,String name){return new File(wq.b(sc),name);}
    private static File recovery(String sc,String name){return new File(wq.a(sc),name);}
    private static void text(File path,String value)throws IOException{Files.createDirectories(path.getParentFile().toPath());Files.writeString(path.toPath(),value);}
    private static ArrayList<BlockBean> blocks(String source){var sink=new JavaLogicConverter.BlockSink();sink.add("addSourceDirectly"," ","","add source directly %s.inputOnly",source);return sink.blocks;}
    private static JavaLogicConverter.Result result(String version){
        var result=new JavaLogicConverter.Result();result.variables.add(new JavaLogicConverter.VarDef(2,"caption"));
        result.initializeLogic=blocks("caption = \""+version+"\";");
        var event=new JavaLogicConverter.EventDef();event.bean=new EventBean(EventBean.EVENT_TYPE_ACTIVITY,-1,"onResume","onResume");event.blocks=blocks("log(\""+version+"\");");result.events.add(event);return result;
    }
    private static Set<String> defaults(ImportReviewStore.Screen screen){Set<String> out=new HashSet<>();for(Change c:screen.changes)if(c.selectedByDefault())out.add(c.item().id);return out;}
    private static eC initial(String sc)throws Exception{
        Files.createDirectories(Path.of(wq.b(sc)));Files.createDirectories(Path.of(wq.a(sc)));
        eC model=new eC(sc);var view=new ViewBean("label",ViewBean.VIEW_TYPE_WIDGET_TEXTVIEW);view.parent="root";view.parentType=0;view.text.text="Saved design";
        model.c.put("main.xml",new ArrayList<>(List.of(view)));model.a("main.xml");model.n(data(sc,"view").getPath());
        var pending=new ViewBean("pending",ViewBean.VIEW_TYPE_WIDGET_TEXTVIEW);pending.parent="root";pending.parentType=0;
        eC draft=new eC(sc);draft.c.put("main.xml",new ArrayList<>(List.of(view,pending)));draft.a("main.xml");draft.n(recovery(sc,"view").getPath());
        ImportedLogicWriter.applyResult(model,"MainActivity.java",result("old"),true);
        model.a("OtherActivity.java","unregistered_local_graph",blocks("keepLocalGraph();"));
        model.c("OtherActivity.java",2,"untouched");model.m(data(sc,"logic").getPath());model.m(recovery(sc,"logic").getPath());
        text(data(sc,"view_root"),"original root settings");text(data(sc,"file"),"original screen list");text(recovery(sc,"file"),"pending screen list");
        text(data(sc,"files/resource/values/colors.xml"),"original resource");text(data(sc,"files/java/Local.java"),"class Local {}");return model;
    }
    public static void main(String[] args)throws Exception{
        Path temp=Files.createTempDirectory("source-update-safety-");var field=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");field.setAccessible(true);Object old=field.get(null);field.set(null,temp.toString());
        try{
            String sc="preserve";eC model=initial(sc);var file=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"main");
            Map<File,byte[]> protectedData=new LinkedHashMap<>();for(File f:List.of(data(sc,"view"),recovery(sc,"view"),data(sc,"view_root"),data(sc,"file"),recovery(sc,"file"),data(sc,"files/resource/values/colors.xml"),data(sc,"files/java/Local.java")))protectedData.put(f,Files.readAllBytes(f.toPath()));
            byte[] oldLogic=Files.readAllBytes(data(sc,"logic").toPath());
            var store=new ImportReviewStore(sc);store.recordInitial(file.getJavaName(),"source.MainActivity",result("old"),model);
            var preview=store.screen(file,result("new"),"source.MainActivity",model,Map.of());
            // Simulate a partially/unloaded Designer cache, precisely the dangerous case for eC.j().
            model.c.clear();model.j.clear();
            String other=logicState(LogicOnlyProjectSave.read(sc,data(sc,"logic")));
            File backup=store.commit(model,List.of(preview),Map.of(file.getJavaName(),defaults(preview)),true);
            for(var entry:protectedData.entrySet())check(Arrays.equals(entry.getValue(),Files.readAllBytes(entry.getKey().toPath())),"source update modified Designer/settings/resources: "+entry.getKey());
            check(backup.isDirectory()&&new File(backup,"original-project-data/0-logic").isFile(),"raw recovery copy missing");
            check(Files.readString(new File(backup,"original-project-data/index.json").toPath()).contains(data(sc,"view").getAbsolutePath()),"raw recovery manifest does not identify original paths");
            check(Arrays.equals(oldLogic,Files.readAllBytes(new File(backup,"original-project-data/0-logic").toPath())),"old Logic backup changed");
            eC disk=LogicOnlyProjectSave.read(sc,data(sc,"logic"));
            check(logicState(disk).equals(logicState(model)),"full model did not survive save/reload");
            check(logicState(LogicOnlyProjectSave.read(sc,recovery(sc,"logic"))).equals(logicState(model)),"recovery Logic is stale and would hide the update on reopen");
            check(disk.d.get("OtherActivity.java").get("unregistered_local_graph").get(0).parameters.get(0).equals("keepLocalGraph();"),"unregistered/unrelated graph lost");
            check(!other.equals(logicState(disk)),"source update was not actually persisted");
            eC design=new eC(sc);design.g();check(design.c.get("main.xml").size()==1,"saved design no longer opens");
            eC pending=new eC(sc);pending.h();check(pending.c.get("main.xml").size()==2,"unsaved Designer recovery was discarded");
            eC active=jC.a;try{jC.a=null;check(ImportProjectAccess.model(sc).c.get("main.xml").size()==2,"source update conversion ignores newer Designer recovery views");}finally{jC.a=active;}

            // No onCreate in an incoming/partial source must not clear a previously nonempty initializeLogic by default.
            var empty=new JavaLogicConverter.Result();var emptyPreview=new ImportReviewStore(sc).screen(file,empty,"source.MainActivity",model,Map.of());
            Change clearing=emptyPreview.changes.stream().filter(c->c.item().id.equals("Initialize:onCreate_initializeLogic")).findFirst().orElseThrow();
            check(clearing.status==Status.CONFLICT&&!clearing.selectedByDefault(),"empty incoming event auto-clears existing Logic");
            String unchanged=logicState(model);apply(model,file.getJavaName(),emptyPreview.changes,defaults(emptyPreview));check(unchanged.equals(logicState(model)),"partial source removed local Logic");

            // A disk change during the review must be refused without rolling over the external change.
            var staleStore=new ImportReviewStore(sc);var stale=staleStore.screen(file,result("later"),"source.MainActivity",model,Map.of());
            byte[] oldView=Files.readAllBytes(data(sc,"view").toPath());Files.writeString(data(sc,"view").toPath(),"external Designer write");
            boolean refused=false;try{staleStore.commit(model,List.of(stale),Map.of(file.getJavaName(),defaults(stale)),true);}catch(IOException expected){refused=expected.getMessage().contains("after preview");}
            check(refused,"stale Designer/disk state was accepted");check(Files.readString(data(sc,"view").toPath()).equals("external Designer write"),"stale guard rolled back someone else's data");check(unchanged.equals(logicState(model)),"stale review mutated Logic");Files.write(data(sc,"view").toPath(),oldView);

            // Stage/verify failure before any replacement must never restore over somebody else's latest Logic.
            var guard=new LogicOnlyProjectSave(sc);byte[] logic=Files.readAllBytes(data(sc,"logic").toPath());Files.writeString(data(sc,"logic").toPath(),"external Logic write");
            try{guard.save(model);throw new AssertionError("late disk change accepted");}catch(IOException expected){}guard.restore();
            check(Files.readString(data(sc,"logic").toPath()).equals("external Logic write"),"unstarted transaction overwrote external Logic");Files.write(data(sc,"logic").toPath(),logic);

            // Real reported IO failure after the primary Logic replacement restores its exact original bytes.
            String broken="blocked";eC blocked=initial(broken);Files.delete(recovery(broken,"logic").toPath());Files.delete(recovery(broken,"view").toPath());Files.delete(recovery(broken,"file").toPath());Files.delete(Path.of(wq.a(broken)));Files.writeString(Path.of(wq.a(broken)),"blocked recovery directory");
            byte[] before=Files.readAllBytes(data(broken,"logic").toPath()),viewBefore=Files.readAllBytes(data(broken,"view").toPath());String modelBefore=logicState(blocked);
            var brokenStore=new ImportReviewStore(broken);brokenStore.recordInitial(file.getJavaName(),"source.MainActivity",result("old"),blocked);var change=brokenStore.screen(file,result("failed"),"source.MainActivity",blocked,Map.of());
            boolean rolled=false;try{brokenStore.commit(blocked,List.of(change),Map.of(file.getJavaName(),defaults(change)),true);}catch(IOException expected){rolled=expected.getMessage().contains("rolled back");}
            check(rolled,"reported IO failure not surfaced");check(Arrays.equals(before,Files.readAllBytes(data(broken,"logic").toPath())),"primary Logic not restored after partial write");check(Arrays.equals(viewBefore,Files.readAllBytes(data(broken,"view").toPath())),"rollback wrote Designer data");check(modelBefore.equals(logicState(blocked)),"in-memory Logic rollback failed");
            System.out.println("ProjectUpdateSafetyTest: "+checks+" checks PASS (real project files/codec, Logic-only save, Designer recovery, conflicts, stale guards, IO rollback)");
        }finally{field.set(null,old);try(var paths=Files.walk(temp)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
}
