package pro.sketchware.clipboard;

import a.a.a.eC;
import android.util.Pair;
import com.besome.sketch.beans.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Desktop runtime tests against the real model, graph copier, preflight and private JSON store. */
public final class ProjectClipboardTest {
    static int checks;
    static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    interface Work { void run()throws Exception; }
    static void rejects(Work work,String why)throws Exception{
        try{work.run();throw new AssertionError("Accepted: "+why);}catch(IllegalArgumentException|IllegalStateException|IOException expected){checks++;}
    }
    static BlockBean block(int id,String op,String spec,String...params){
        BlockBean b=new BlockBean();b.id=""+id;b.opCode=op;b.spec=spec;b.type=" ";b.typeName="";b.parameters.addAll(List.of(params));return b;
    }
    static ArrayList<BlockBean> list(BlockBean...b){return new ArrayList<>(List.of(b));}
    static ViewBean view(String id,int type,String parent,int index){ViewBean v=new ViewBean(id,type);v.parent=parent;v.parentType=-1;v.index=index;return v;}
    static String state(eC m){StringBuffer b=new StringBuffer();m.a(b);return b.toString();}
    static ClipboardPastePlan plan(eC m,ProjectFileBean f,ProjectClipboard.Entry e,String id,String event,String dest,boolean as){
        return ClipboardPastePlan.prepare(m,f,e,id,event,dest,as,p->true);
    }
    static void graphTests()throws Exception {
        BlockBean a=block(8,"ifElse","if %b"),b=block(9,"getVar","ready"),c=block(10,"repeat","repeat"),d=block(11,"noop","done");
        a.parameters.add("@9");a.subStack1=10;a.nextBlock=11;
        var source=list(a,b,c,d);String before=ProjectClipboard.JSON.toJson(source);
        var out=ClipboardGraphs.renumber(source,99000000);
        check(out.get(0).parameters.get(0).equals("@99000001")&&out.get(0).subStack1==99000002&&out.get(0).nextBlock==99000003,"all edges remapped");
        out.get(0).parameters.add("new");check(before.equals(ProjectClipboard.JSON.toJson(source)),"graph copy aliases original");
        rejects(()->ClipboardGraphs.validate(list(a)),"dangling graph");
        rejects(()->ClipboardGraphs.validate(list(b,b)),"duplicate IDs");
        b.nextBlock=8;rejects(()->ClipboardGraphs.validate(source),"cycle");b.nextBlock=-1;
        d.nextBlock=9;rejects(()->ClipboardGraphs.validate(source),"multiple parents");d.nextBlock=-1;
        rejects(()->ClipboardGraphs.renumber(source,Integer.MAX_VALUE-1),"overflow");
        rejects(()->ClipboardGraphs.validate(list(block(1,"noop","noop","@not_an_id"))),"malformed reporter reference");
        var chain=new ArrayList<BlockBean>();for(int i=0;i<12000;i++){BlockBean v=block(i,"noop","noop");v.nextBlock=i==11999?-1:i+1;chain.add(v);}
        check(ClipboardGraphs.renumber(chain,4).get(11999).id.equals("12003"),"long graph is iterative");
    }
    static void storeTests(Path root,eC m,ProjectFileBean source)throws Exception{
        File privateDir=root.resolve("private").toFile();var store=new ProjectClipboard(privateDir,root.toString(),"123");
        var entry=ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(9,"noop","hello")));
        store.add(entry);entry.blocks.get(0).spec="mutated";
        check(store.entries().get(0).blocks.get(0).spec.equals("hello"),"store isolates source");
        var detached=store.entries();detached.get(0).blocks.clear();check(store.entries().get(0).blocks.size()==1,"store isolates returned history");
        var second=ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(12,"noop","second")));store.add(second);
        check(new ProjectClipboard(privateDir,root.toString(),"123").entries().get(0).id.equals(second.id),"history survives reopened store and keeps ordering");
        check(new ProjectClipboard(privateDir,root.toString(),"456").entries().isEmpty(),"project scope");
        check(new ProjectClipboard(privateDir,root.resolve("other").toString(),"123").entries().isEmpty(),"workspace scope");
        rejects(()->store.add(second),"duplicate entry ID");
        store.remove(second.id);check(store.entries().size()==1,"remove one only");
        List<Thread> writers=new ArrayList<>();List<Throwable> failures=Collections.synchronizedList(new ArrayList<>());
        for(int i=0;i<6;i++){Thread t=new Thread(()->{try{new ProjectClipboard(privateDir,root.toString(),"123").add(ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(1,"noop","thread"))));}catch(Throwable e){failures.add(e);}});writers.add(t);t.start();}
        for(Thread t:writers)t.join();check(failures.isEmpty()&&store.entries().size()==7,"concurrent copies not lost");
        store.clear();check(store.entries().isEmpty(),"clear");
        store.add(second);
        Path path;try(var paths=Files.list(privateDir.toPath().resolve("project-clipboard"))){path=paths.filter(p->p.toString().endsWith(".json")).findFirst().orElseThrow();}
        String valid=Files.readString(path);Files.writeString(path,valid.replace("\"project\":\"123\"","\"project\":\"456\""));
        rejects(store::entries,"scope mismatch");rejects(()->store.add(entry),"copy cannot overwrite unreadable history");
        Files.writeString(path,"{");rejects(store::entries,"malformed persisted clipboard");store.clear();check(store.entries().isEmpty(),"explicit clear recovers corrupt clipboard");
    }
    static void resourceInventory(eC m,ProjectFileBean source)throws Exception {
        String project="172";
        for(String dir:List.of(a.a.a.wq.g(),a.a.a.wq.t(),a.a.a.wq.d())) {
            Path folder=Path.of(dir,project);Files.createDirectories(folder);Files.writeString(folder.resolve("sample.png"),"fixture");
        }
        var entry=ProjectClipboard.xml(m,source,null);
        var capture=ProjectClipboardUi.class.getDeclaredMethod("captureResources",String.class,ProjectClipboard.Entry.class);capture.setAccessible(true);capture.invoke(null,project,entry);
        check(entry.resources.size()==3&&entry.resources.containsKey("images/sample")&&entry.resources.containsKey("sounds/sample")&&entry.resources.containsKey("fonts/sample"),"real resource directories enumerated and namespaces kept");
    }
    static void logicTests(eC m,ProjectFileBean source,ProjectFileBean target)throws Exception{
        String s=source.getJavaName(),t=target.getJavaName();
        m.e.put(s,new ArrayList<>(List.of(new Pair<>(1,"count"),new Pair<>(2,"unrelated"))));
        m.f.put(s,new ArrayList<>(List.of(new Pair<>(2,"names"))));
        m.h.put(s,new ArrayList<>(List.of(new ComponentBean(1,"intent1","","",""))));
        m.g.put(s,new ArrayList<>(List.of(new Pair<>("worker","worker"),new Pair<>("helper","helper"))));
        m.a(s,"worker_moreBlock",list(block(1,"definedFunc","helper")));
        m.a(s,"helper_moreBlock",list(block(1,"definedFunc","worker"),block(2,"getVar","count")));
        var entry=ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(1,"definedFunc","worker"),block(2,"getList","names"),block(3,"intentAction","intent","intent1")));
        String before=state(m);var plan=plan(m,target,entry,"onCreate","initializeLogic",null,false);
        check(before.equals(state(m)),"preflight mutated model");check(plan.review.stream().anyMatch(v->v.contains("worker"))&&plan.review.stream().anyMatch(v->v.contains("helper")),"transitive mutually recursive functions included");
        check(plan.review.stream().anyMatch(v->v.contains("count"))&&plan.review.stream().noneMatch(v->v.contains("unrelated")),"needed variables only");
        int[] calls={0};plan.apply(()->calls[0]++);check(calls[0]==1,"block insertion invoked once");
        check(m.g.get(t).size()==2&&m.f.get(t).size()==1&&m.h.get(t).size()==1,"dependencies actually written");
        check(m.e.get(t).stream().anyMatch(v->v.second.equals("count")),"variable added");
        var failed=plan(m,target,entry,"onCreate","initializeLogic",null,false);String applied=state(m);
        rejects(()->failed.apply(()->{m.e.get(t).clear();throw new IllegalStateException("simulated pane failure");}),"rollback failure");check(applied.equals(state(m)),"all target model maps rolled back");
        var stale=plan(m,target,entry,"onCreate","initializeLogic",null,false);m.c(t,2,"local");String external=state(m);
        rejects(()->stale.apply(()->{}),"stale review");check(external.equals(state(m)),"stale rejection kept later edits");
        m.e.get(t).removeIf(v->v.second.equals("count"));m.e.get(t).add(new Pair<>(2,"count"));
        rejects(()->plan(m,target,entry,"onCreate","initializeLogic",null,false),"variable type conflict");
        m.e.get(t).removeIf(v->v.second.equals("count"));m.e.get(t).add(new Pair<>(1,"count"));
        var more=ProjectClipboard.member(m,source,new EventBean(EventBean.EVENT_TYPE_ETC,-1,"worker","moreBlock"));
        rejects(()->plan(m,target,more,null,null,"worker",false),"existing primary More Block");
        // Renaming the primary updates references from its recursive dependency too; conflicting local helpers stay untouched.
        rejects(()->plan(m,target,more,null,null,"renamed",false),"recursive helper conflict after rename");
        ProjectFileBean fresh=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"fresh");
        rejects(()->plan(m,fresh,more,null,null,"public",false),"reserved Java More Block name");
        var renamed=plan(m,fresh,more,null,null,"renamed",false);renamed.apply(()->{});
        check(m.g.get(fresh.getJavaName()).stream().anyMatch(v->v.first.equals("renamed")),"renamed More Block added");
        check(m.a(fresh.getJavaName(),"helper_moreBlock").get(0).spec.equals("renamed"),"recursive dependency call renamed");
        check(m.a(s,"helper_moreBlock").get(0).spec.equals("worker"),"renaming changed source");
        var missing=ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(1,"definedFunc","missing")));
        rejects(()->plan(m,target,missing,"onCreate","initializeLogic",null,false),"unresolved function in standalone blocks");
        var args=ProjectClipboard.blocks(m,source,"worker","moreBlock",list(block(1,"getArg","message")));args.sourceSpec="worker %s.message";
        rejects(()->plan(m,target,args,"onCreate","initializeLogic",null,false),"event argument scope");
        rejects(()->plan(m,target,args,"worker","moreBlock",null,false),"argument signature mismatch");
        var drawer=ProjectClipboard.blocks(m,source,"text1","onClick",list(block(1,"noop","noop")));drawer.sourceEventType=EventBean.EVENT_TYPE_DRAWER_VIEW;
        rejects(()->plan(m,target,drawer,"text1","onClick",null,false),"drawer context cannot be guessed");
        var sourceOnly=ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(1,"getVar","count")));
        rejects(()->plan(m,target,sourceOnly,"extends","extends",null,false),"class header only accepts literal source");
        var resource=ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(1,"image","set image","icon")));resource.resources.put("images/icon","images/icon.png");
        rejects(()->ClipboardPastePlan.prepare(m,target,resource,"onCreate","initializeLogic",null,false,p->false),"missing resource");
        boolean[] exists={true};var resourcePlan=ClipboardPastePlan.prepare(m,target,resource,"onCreate","initializeLogic",null,false,p->exists[0]);exists[0]=false;
        rejects(()->resourcePlan.apply(()->{}),"resource removed after review");
        String property=pro.sketchware.importer.KotlinPropertyDeclaration.parse("private var caption: String = _formatCaption()").storageValue();
        m.e.get(s).add(new Pair<>(6,property));m.g.get(s).add(new Pair<>("formatCaption[String]","formatCaption[String]"));
        m.a(s,"formatCaption[String]_moreBlock",list(block(1,"addSourceDirectly","add source directly %s.inputOnly","return \"caption\"")));
        var propertyEntry=ProjectClipboard.blocks(m,source,"onCreate","initializeLogic",list(block(1,"getVar","caption")));
        var propertyPlan=plan(m,fresh,propertyEntry,"onCreate","initializeLogic",null,false);
        check(propertyPlan.review.stream().anyMatch(v->v.contains("formatCaption")),"encoded Kotlin initializer helper dependency retained");
        propertyPlan.apply(()->{});check(m.g.get(fresh.getJavaName()).stream().anyMatch(v->v.first.equals("formatCaption[String]")),"initializer helper actually written");
    }
    static void eventTests(eC m,ProjectFileBean source,ProjectFileBean target)throws Exception{
        String s=source.getJavaName(),t=target.getJavaName();
        m.c.put(source.getXmlName(),new ArrayList<>(List.of(view("button1",3,"root",0))));
        m.c.put(target.getXmlName(),new ArrayList<>(List.of(view("button2",3,"root",0))));
        EventBean click=new EventBean(EventBean.EVENT_TYPE_VIEW,3,"button1","onClick");m.i.put(s,new ArrayList<>(List.of(click)));
        m.a(s,"button1_onClick",list(block(1,"setText","set text","button1","hello")));
        var copied=ProjectClipboard.member(m,source,click);var plan=plan(m,target,copied,null,null,"button2",false);plan.apply(()->{});
        check(m.i.get(t).get(0).targetId.equals("button2")&&m.a(t,"button2_onClick").get(0).parameters.get(0).equals("button2"),"event and references retargeted");
        rejects(()->plan(m,target,copied,null,null,"button2",false),"no automatic event replacement");
        rejects(()->plan(m,target,copied,null,null,"missing",false),"missing event target");
        m.c.get(target.getXmlName()).add(view("wrong",4,"root",1));rejects(()->plan(m,target,copied,null,null,"wrong",false),"event target type");
        var args=ProjectClipboard.blocks(m,source,"button1","onClick",list(block(1,"getArg","value")));
        m.c.get(target.getXmlName()).add(view("button1",4,"root",2));rejects(()->plan(m,target,args,"button1","onClick",null,false),"same ID different argument target type");
        m.a(s,"onCreate_initializeLogic",list(block(1,"noop","initialize")));
        var init=ProjectClipboard.member(m,source,new EventBean(EventBean.EVENT_TYPE_ACTIVITY,-1,"onCreate","initializeLogic"));
        var fill=plan(m,target,init,null,null,null,false);check(fill.review.stream().anyMatch(v->v.contains("Fill existing empty")),"empty built-in event fill explicitly reviewed");fill.apply(()->{});
        check(m.a(t,"onCreate_initializeLogic").size()==1,"whole initialize event pasted into empty destination");
        rejects(()->plan(m,target,init,null,null,null,false),"nonempty initialization cannot be replaced");
        copied.blocks.get(0).parameters.set(1,"changed");check(m.a(s,"button1_onClick").get(0).parameters.get(1).equals("hello"),"event copy isolated");
    }
    static void xmlTests(eC m,ProjectFileBean source,ProjectFileBean target)throws Exception{
        var layout=view("linear1",0,"root",0);var child=view("text1",4,"linear1",0);child.parentType=0;
        child.inject="android:layout_below=\"@id/text1\"";child.parentAttributes.put("android:layout_below","text1");
        m.c.put(source.getXmlName(),new ArrayList<>(List.of(child,layout,view("outside",3,"root",1))));
        m.c.put(target.getXmlName(),new ArrayList<>(List.of(view("linear1",0,"root",0),view("text1",4,"root",1))));
        var entry=ProjectClipboard.xml(m,source,"linear1");check(entry.views.size()==2,"selected subtree only");
        String sourceBefore=ProjectClipboard.JSON.toJson(m.c.get(source.getXmlName()));var plan=plan(m,target,entry,null,null,"root",false);
        check(plan.views.get(0).id.equals("linear1_copy2")&&plan.views.get(0).parentType==-1,"fresh root ID and parent type");
        check(plan.views.get(1).parent.equals("linear1_copy2")&&plan.views.get(1).inject.contains("@id/text1_copy2"),"hierarchy and XML refs remapped");
        check(plan.views.get(1).parentAttributes.get("android:layout_below").equals("text1_copy2"),"plain namespaced layout references remapped");
        plan.apply(()->{});check(m.c.get(target.getXmlName()).size()==4,"XML actually added");check(sourceBefore.equals(ProjectClipboard.JSON.toJson(m.c.get(source.getXmlName()))),"source XML changed");
        rejects(()->plan(m,target,entry,null,null,"text1",false),"widget not container");
        m.c.get(target.getXmlName()).add(view("scroll1",12,"root",3));var full=ProjectClipboard.xml(m,source,null);
        rejects(()->plan(m,target,full,null,null,"scroll1",false),"scroll multiple children");
        var broken=ProjectClipboard.xml(m,source,"linear1");broken.views.get(0).inject="android:layout_below=\"@id/missing\"";
        rejects(()->plan(m,target,broken,null,null,"root",false),"missing XML reference");
        var plain=ProjectClipboard.xml(m,source,"linear1");plain.views.get(0).parentAttributes.put("android:layout_below","absent");
        rejects(()->plan(m,target,plain,null,null,"root",false),"missing plain layout reference");
        var cycle=ProjectClipboard.xml(m,source,"linear1");cycle.views.stream().filter(v->v.id.equals("linear1")).findFirst().orElseThrow().parent="text1";
        rejects(()->plan(m,target,cycle,null,null,"root",false),"cyclic hierarchy");
        var internal=ProjectClipboard.xml(m,source,null);
        internal.views.stream().filter(v->v.id.equals("linear1")).findFirst().orElseThrow().type=12;
        internal.views.add(view("extra",4,"linear1",1));
        rejects(()->plan(m,target,internal,null,null,"root",false),"invalid copied scroll hierarchy");
        var duplicate=ProjectClipboard.xml(m,source,"linear1");duplicate.views.add(ProjectClipboard.cloneView(duplicate.views.get(0)));
        rejects(()->plan(m,target,duplicate,null,null,"root",false),"duplicate XML IDs");
    }
    public static void main(String[]args)throws Exception{
        Path root=Files.createTempDirectory("project-clipboard-");var field=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");field.setAccessible(true);Object old=field.get(null);field.set(null,root.toString());
        try {
            eC m=new eC("172");ProjectFileBean s=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"source"),t=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"target");
            graphTests();storeTests(root,m,s);logicTests(m,s,t);eventTests(m,s,t);xmlTests(m,s,t);resourceInventory(m,s);
            StringBuffer savedLogic=new StringBuffer(),savedViews=new StringBuffer();m.a(savedLogic);m.b(savedViews);
            eC reopened=new eC("172");reopened.a(new BufferedReader(new StringReader(savedLogic.toString())));reopened.b(new BufferedReader(new StringReader(savedViews.toString())));
            check(state(m).equals(state(reopened)),"pasted Logic changes survived save/reopen");
            check(m.c.keySet().equals(reopened.c.keySet()),"Designer files survived save/reopen");
            for(var file:m.c.entrySet()) {
                Map<String,ViewBean> beforeViews=new TreeMap<>(),afterViews=new TreeMap<>();
                for(ViewBean v:file.getValue())beforeViews.put(v.id,v);
                for(ViewBean v:reopened.c.get(file.getKey()))afterViews.put(v.id,v);
                check(ProjectClipboard.JSON.toJsonTree(beforeViews).equals(ProjectClipboard.JSON.toJsonTree(afterViews)),"pasted Designer node content survived save/reopen: "+file.getKey());
            }
            System.out.println("PASS project clipboard: "+checks+" checks (real store/model/graphs/review/rollback/XML)");
        }finally{field.set(null,old);}
    }
}
