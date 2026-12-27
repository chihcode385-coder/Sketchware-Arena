package pro.sketchware.refactor;

import a.a.a.eC;
import a.a.a.hC;
import android.util.Pair;
import com.besome.sketch.beans.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import pro.sketchware.importer.KotlinPropertyDeclaration;
import pro.sketchware.refactor.ProjectUsageIndex.*;

/** Real production plans/models. No device UI, provider requests or generated application runtime. */
public final class ProjectRenameTest {
    static int checks;
    interface Work {void run()throws Exception;}
    static void check(boolean condition,String why){checks++;if(!condition)throw new AssertionError(why);}
    static void reject(Work work,String why)throws Exception {try{work.run();throw new AssertionError("Accepted "+why);}catch(IllegalStateException expected){checks++;}}
    static BlockBean b(int id,String op,String spec,String... args){BlockBean b=new BlockBean();b.id=""+id;b.opCode=op;b.spec=spec;b.type=" ";b.parameters.addAll(Arrays.asList(args));return b;}
    static ViewBean v(String id){ViewBean v=new ViewBean(id,3);v.parent="root";v.parentType=-1;v.index=0;return v;}
    static final class Fixture {
        eC model=new eC("177");hC files=new hC("177");
        ProjectFileBean main=new ProjectFileBean(0,"main"),second=new ProjectFileBean(0,"second"),cell=new ProjectFileBean(1,"cell"),otherCell=new ProjectFileBean(1,"other_cell");
        String java=main.getJavaName(),other=second.getJavaName();
        Fixture(){
            files.c.clear();files.d.clear();files.a(main);files.a(second);files.a(cell);files.a(otherCell);
            model.e.put(java,new ArrayList<>(List.of(new Pair<>(1,"count"),new Pair<>(2,"title"))));model.e.put(other,new ArrayList<>(List.of(new Pair<>(1,"count"))));
            model.f.put(java,new ArrayList<>(List.of(new Pair<>(2,"items"))));
            model.g.put(java,new ArrayList<>(List.of(new Pair<>("worker[d]","worker[d] %d.amount"),new Pair<>("otherWorker","otherWorker"))));
            model.h.put(java,new ArrayList<>(List.of(new ComponentBean(1,"intent1","untouched-param"))));
            model.i.put(java,new ArrayList<>(List.of(new EventBean(1,3,"button1","onClick"),new EventBean(2,1,"intent1","onResult"),new EventBean(1,9,"list1","onBindCustomView"),new EventBean(4,3,"_drawer_button1","onClick"))));
            ViewBean button=v("button1"),list=v("list1");list.customView="cell";ViewBean text=v("label");text.text.text="button1 count items worker intent1";
            model.c.put(main.getXmlName(),new ArrayList<>(List.of(button,list,text)));
            model.c.put("_drawer_"+main.getXmlName(),new ArrayList<>(List.of(v("button1"))));
            model.c.put(cell.getXmlName(),new ArrayList<>(List.of(v("label"))));model.c.put(otherCell.getXmlName(),new ArrayList<>(List.of(v("label"))));
            model.a(java,"onCreate_initializeLogic",new ArrayList<>(List.of(b(1,"getVar","count"),b(2,"setVarInt","set %m.varInt.value to %d","count","3"),b(3,"lengthList","length %m.listStr.input","items"),
                    b(4,"setText","set %m.textview.target to %s","button1","count"),b(5,"startActivity","start %m.intent.target","intent1"),b(6,"definedFunc","worker %d.amount","@1"),
                    b(7,"addSourceDirectly","code %s","count++; _worker(); button1.setText(\"count\"); intent1 = null; items.clear();"),b(8,"literal","text %s","count"),b(9,"getArg","count"),b(10,"custom","custom %m.varUnresolved","count"))));
            model.a(java,"worker[d]_moreBlock",new ArrayList<>(List.of(b(11,"definedFunc","worker %d.amount","1"),b(12,"getArg","amount"))));
            model.a(java,"otherWorker_moreBlock",new ArrayList<>(List.of(b(13,"getVar","count"))));
            model.a(java,"button1_onClick",new ArrayList<>(List.of(b(14,"setText","set %m.textview.target","button1"))));
            model.a(java,"intent1_onResult",new ArrayList<>(List.of(b(15,"startActivity","start %m.intent","intent1"))));
            model.a(java,"list1_onBindCustomView",new ArrayList<>(List.of(b(16,"setText","set %m.textview.target","label"))));
            model.a(java,"_drawer_button1_onClick",new ArrayList<>(List.of(b(17,"setText","set %m.textview.target","_drawer_button1"))));
            model.a(other,"onCreate_initializeLogic",new ArrayList<>(List.of(b(1,"getVar","count"))));
        }
        Symbol symbol(Kind kind,String name){return symbol(java,kind,name);}
        Symbol symbol(String scope,Kind kind,String name){ProjectUsageIndex index=ProjectUsageIndex.build(ProjectUsageCapture.capture(model,files),()->false);return index.symbols().stream().filter(s->s.screen.equals(scope)&&s.kind==kind&&s.name.equals(name)).findFirst().orElseThrow();}
        ProjectRenamePlan plan(Kind kind,String name,String next){return ProjectRenamePlan.prepare(model,files,symbol(kind,name),next);}
        BlockBean block(String screen,String graph,int id){return model.d.get(screen).get(graph).stream().filter(b->b.id.equals(""+id)).findFirst().orElseThrow();}
        BlockBean block(int id){return block(java,"onCreate_initializeLogic",id);}
        ViewBean view(String xml,String id){return model.c.get(xml).stream().filter(v->v.id.equals(id)).findFirst().orElseThrow();}
    }
    static String[] serialized(eC model,hC files){StringBuffer l=new StringBuffer(),v=new StringBuffer(),f=new StringBuffer();model.a(l);model.b(v);files.a(f);return new String[]{l.toString(),v.toString(),f.toString()};}
    static void variable(Path root)throws Exception {
        Fixture f=new Fixture();BlockBean getter=f.block(1);getter.isSelected=true;getter.isNew=true;getter.savedPos=2;
        ViewBean view=f.view(f.main.getXmlName(),"button1");view.isCustomWidget=true;view.name="runtime-view-name";
        f.model.h.get(f.java).get(0).isCollapsed=false;f.model.i.get(f.java).get(0).isCollapsed=false;f.model.i.get(f.java).get(0).buttonPressed=3;f.model.j.put(f.main.getXmlName(),v("_fab"));
        String[] original=serialized(f.model,f.files);ProjectRenamePlan plan=f.plan(Kind.VARIABLE,"count","total");
        check(Arrays.equals(original,serialized(f.model,f.files)),"preview never mutates serialized Logic/Designer/catalog");
        check(f.model.e.get(f.java).get(0).second.equals("count"),"declaration unchanged before approval");
        check(plan.changes().size()==4,"declaration plus getter/setter and another MoreBlock-body getter planned");
        check(plan.warnings().stream().anyMatch(w->w.contains("source-text")),"raw code references appear in review warnings");
        try{plan.changes().clear();throw new AssertionError("mutable changes");}catch(UnsupportedOperationException expected){checks++;}
        reject(()->plan.apply(f.model,f.files,false),"unacknowledged unresolved references");
        check(f.model.e.get(f.java).get(0).second.equals("count"),"failed approval does not partially edit declaration");
        ProjectRenamePlan.Undo undo=plan.apply(f.model,f.files,true);
        check(f.model.e.get(f.java).get(0).first==1&&f.model.e.get(f.java).get(0).second.equals("total")&&f.model.e.get(f.java).get(1).second.equals("title"),"Variable type/order retained");
        check(f.block(1).spec.equals("total")&&f.block(2).parameters.get(0).equals("total"),"getter and named typed variable setter changed");
        check(f.block(f.java,"otherWorker_moreBlock",13).spec.equals("total"),"all events and MoreBlock bodies on declaration screen updated");
        check(f.block(f.other,"onCreate_initializeLogic",1).spec.equals("count"),"same-name Variable on another screen untouched");
        check(f.block(8).parameters.get(0).equals("count")&&f.block(9).spec.equals("count")&&f.block(10).parameters.get(0).equals("count"),"literal, MoreBlock argument and unresolved custom menu are not rewritten");
        check(f.block(7).parameters.get(0).contains("count++;"),"raw source remains exactly manual-review work, not regex-rewritten");
        check(f.block(1).isSelected&&f.block(1).isNew&&f.block(1).savedPos==2,"runtime Block selection metadata preserved");
        check(f.view(f.main.getXmlName(),"button1").isCustomWidget&&f.view(f.main.getXmlName(),"button1").name.equals("runtime-view-name"),"runtime View identity/custom-widget metadata preserved");
        check(!f.model.h.get(f.java).get(0).isCollapsed&&f.model.j.get(f.main.getXmlName()).id.equals("_fab"),"component UI metadata and FAB state retained");
        check(!f.model.i.get(f.java).get(0).isCollapsed&&f.model.i.get(f.java).get(0).buttonPressed==3,"event UI metadata preserved");
        reject(()->plan.apply(f.model,f.files,true),"replayed rename plan");
        undo.restore(f.model,f.files);check(Arrays.equals(original,serialized(f.model,f.files)),"guarded immediate Undo restores byte-identical serialized source state");
        reject(()->undo.restore(f.model,f.files),"replayed Undo");
        try(var paths=Files.walk(root)){check(paths.noneMatch(Files::isRegularFile),"planning/apply/Undo core writes no files or caches");}
    }
    static void listsAndMore()throws Exception {
        Fixture f=new Fixture();String[] original=serialized(f.model,f.files);var p=f.plan(Kind.LIST,"items","entries");var undo=p.apply(f.model,f.files,true);
        check(f.model.f.get(f.java).get(0).second.equals("entries")&&f.model.f.get(f.java).get(0).first==2,"list name changes with element type retained");
        check(f.block(3).parameters.get(0).equals("entries"),"named list menu changed");check(f.block(7).parameters.get(0).contains("items.clear()"),"list raw code left unchanged");undo.restore(f.model,f.files);check(Arrays.equals(original,serialized(f.model,f.files)),"list Undo restores model");
        p=f.plan(Kind.MORE_BLOCK,"worker","calculate");undo=p.apply(f.model,f.files,true);
        check(f.model.g.get(f.java).get(0).first.equals("calculate[d]")&&f.model.g.get(f.java).get(0).second.equals("calculate[d] %d.amount"),"MoreBlock return annotation and argument spec preserved");
        check(!f.model.d.get(f.java).containsKey("worker[d]_moreBlock")&&f.model.d.get(f.java).containsKey("calculate[d]_moreBlock"),"exact annotated definition graph moved, not replaced by empty body");
        check(f.block(6).spec.equals("calculate %d.amount")&&f.block(f.java,"calculate[d]_moreBlock",11).spec.equals("calculate %d.amount"),"normal and self calls renamed together");
        check(f.block(6).parameters.get(0).equals("@1")&&f.block(f.java,"calculate[d]_moreBlock",12).spec.equals("amount"),"call arguments and getArg names preserved");
        check(f.block(7).parameters.get(0).contains("_worker()"),"textual MoreBlock call explicitly unchanged");undo.restore(f.model,f.files);check(Arrays.equals(original,serialized(f.model,f.files)),"MoreBlock Undo restores exact original body/key");
        f.model.a(f.java,"calculate[d]_moreBlock",new ArrayList<>(List.of(b(99,"keep","keep"))));reject(()->f.plan(Kind.MORE_BLOCK,"worker","calculate"),"existing orphan destination graph");
        check(f.block(f.java,"calculate[d]_moreBlock",99).opCode.equals("keep")&&f.model.g.get(f.java).get(0).first.equals("worker[d]"),"graph conflict never overwrites body/declaration");
    }
    static void viewsAndComponents()throws Exception {
        Fixture f=new Fixture();ViewBean child=v("child");child.parent="button1";child.preParent="button1";child.parentAttributes.put("android:layout_below","@id/button1");child.parentAttributes.put("layout_alignStart","button1");child.parentAttributes.put("unsupported_anchor","@id/button1");child.inject="button1.setEnabled(true);";f.model.c.get(f.main.getXmlName()).add(child);
        String[] original=serialized(f.model,f.files);var p=f.plan(Kind.VIEW,"button1","submit");var undo=p.apply(f.model,f.files,true);
        check(f.view(f.main.getXmlName(),"submit").name.equals("submit"),"Designer ID and matching runtime display name updated");
        ViewBean renamedChild=f.view(f.main.getXmlName(),"child");check(renamedChild.parent.equals("submit")&&renamedChild.preParent.equals("submit"),"child and prior parent links preserved under renamed container");
        check(renamedChild.parentAttributes.get("android:layout_below").equals("@id/submit")&&renamedChild.parentAttributes.get("layout_alignStart").equals("submit"),"recognized relative anchors retargeted with original ID syntax");
        check(renamedChild.parentAttributes.get("unsupported_anchor").equals("@id/button1")&&renamedChild.inject.contains("button1"),"unknown anchors and injected source left unchanged");
        check(p.warnings().stream().anyMatch(w->w.contains("unsupported_anchor"))&&p.warnings().stream().anyMatch(w->w.contains("injected")),"unsupported anchor/source locations disclosed");
        check(f.model.i.get(f.java).get(0).targetId.equals("submit")&&f.model.d.get(f.java).containsKey("submit_onClick")&&!f.model.d.get(f.java).containsKey("button1_onClick"),"registered View event and full Logic graph moved together");
        check(f.block(4).parameters.get(0).equals("submit")&&f.block(f.java,"submit_onClick",14).parameters.get(0).equals("submit"),"View menus inside and outside renamed event changed");
        check(f.view("_drawer_"+f.main.getXmlName(),"button1").id.equals("button1")&&f.model.d.get(f.java).containsKey("_drawer_button1_onClick"),"same-named drawer View/event remains distinct");
        check(f.view(f.main.getXmlName(),"label").text.text.contains("button1")&&f.block(4).parameters.get(1).equals("count"),"Designer literal text and other block arguments untouched");
        undo.restore(f.model,f.files);check(Arrays.equals(original,serialized(f.model,f.files)),"View Undo restores Designer, parent links, events and graph contents");
        p=f.plan(Kind.COMPONENT,"intent1","navigation");undo=p.apply(f.model,f.files,true);
        check(f.model.h.get(f.java).get(0).componentId.equals("navigation")&&f.model.h.get(f.java).get(0).param1.equals("untouched-param"),"component ID changes without rewriting component parameters");
        check(f.model.i.get(f.java).get(1).targetId.equals("navigation")&&f.model.d.get(f.java).containsKey("navigation_onResult"),"component event/graph keys move together");
        check(f.block(5).parameters.get(0).equals("navigation")&&f.block(f.java,"navigation_onResult",15).parameters.get(0).equals("navigation"),"component menus in all event bodies updated");undo.restore(f.model,f.files);
        p=f.plan(Kind.VIEW,"_drawer_button1","_drawer_submit");undo=p.apply(f.model,f.files,true);
        check(f.view("_drawer_"+f.main.getXmlName(),"submit").id.equals("submit")&&f.model.i.get(f.java).get(3).targetId.equals("_drawer_submit"),"drawer physical ID and namespaced target handled separately");
        check(f.model.d.get(f.java).containsKey("_drawer_submit_onClick")&&f.block(f.java,"_drawer_submit_onClick",17).parameters.get(0).equals("_drawer_submit"),"drawer graph and namespaced parameter updated");
        check(f.view(f.main.getXmlName(),"button1").id.equals("button1"),"drawer rename does not change same-named main view");undo.restore(f.model,f.files);
        reject(()->f.plan(Kind.VIEW,"_drawer_button1","submit"),"drawer prefix removed");
        ProjectRenamePlan custom=ProjectRenamePlan.prepare(f.model,f.files,f.symbol(ProjectUsageCapture.screenKey(f.cell),Kind.VIEW,"label"),"caption");undo=custom.apply(f.model,f.files,true);
        check(f.view(f.cell.getXmlName(),"caption").id.equals("caption")&&f.block(f.java,"list1_onBindCustomView",16).parameters.get(0).equals("caption"),"Custom View child declaration and Activity binding retargeted together");
        check(f.view(f.otherCell.getXmlName(),"label").id.equals("label")&&f.view(f.main.getXmlName(),"label").id.equals("label"),"same child ID in other custom/main layouts unchanged");undo.restore(f.model,f.files);
        check(Arrays.equals(original,serialized(f.model,f.files)),"all structural rename paths return to exact initial model after Undo");
    }
    static void customVariables()throws Exception {
        Fixture f=new Fixture();String java="private final String custom = \"custom value\";";
        String kotlin=KotlinPropertyDeclaration.parse("private val welcome: String = \"welcome value\"").storageValue();
        f.model.e.get(f.java).add(new Pair<>(6,java));f.model.e.get(f.java).add(new Pair<>(6,kotlin));
        f.model.a(f.java,"custom_event",new ArrayList<>(List.of(b(20,"getVar","custom"),b(21,"getVar","welcome"))));
        String[] before=serialized(f.model,f.files);var p=f.plan(Kind.VARIABLE,"custom","customName");var undo=p.apply(f.model,f.files,true);
        check(f.model.e.get(f.java).get(2).second.equals("private final String customName = \"custom value\";"),"Java custom declaration changes declaration token only, initializer retained");
        check(f.block(f.java,"custom_event",20).spec.equals("customName"),"getter in unregistered graph safely updated by exact key/ID without guessing a navigation route");undo.restore(f.model,f.files);
        p=f.plan(Kind.VARIABLE,"welcome","greeting");undo=p.apply(f.model,f.files,true);KotlinPropertyDeclaration parsed=KotlinPropertyDeclaration.parse(f.model.e.get(f.java).get(3).second);
        check(parsed!=null&&parsed.name.equals("greeting")&&parsed.source.equals("private val greeting: String = \"welcome value\""),"encoded Kotlin property retains val/type/initializer and changes only declaration name");
        check(f.block(f.java,"custom_event",21).spec.equals("greeting"),"Kotlin property getter updated");undo.restore(f.model,f.files);check(Arrays.equals(before,serialized(f.model,f.files)),"custom declaration Undo preserves exact encoded/plain original representations");
        f.model.e.get(f.java).add(new Pair<>(6,"private String odd = \"semi;colon\";"));reject(()->f.plan(Kind.VARIABLE,"odd","nextOdd"),"unsupported custom declaration is not heuristically rewritten");
    }
    static void safeguards()throws Exception {
        for(String bad:List.of("","1name","a b","a-b","class","when","root","_fab","_","R","onCreate","x".repeat(101))){Fixture f=new Fixture();reject(()->f.plan(Kind.VARIABLE,"count",bad),"invalid/reserved destination "+bad);}
        for(String existing:List.of("title","items","button1","intent1","worker","amount","_amount")){Fixture f=new Fixture();reject(()->f.plan(Kind.VARIABLE,"count",existing),"declaration/argument name collision "+existing);}
        Fixture f=new Fixture();Fixture sameName=f;reject(()->sameName.plan(Kind.VARIABLE,"count","count"),"same destination");
        var p=f.plan(Kind.VARIABLE,"count","total");f.block(1).spec="edited";String[] edited=serialized(f.model,f.files);ProjectRenamePlan stale=p;
        ProjectRenamePlan firstStale=stale;Fixture firstTarget=f;reject(()->firstStale.apply(firstTarget.model,firstTarget.files,true),"changed referenced block after preview");check(Arrays.equals(edited,serialized(f.model,f.files)),"stale apply leaves all latest project content unchanged");
        f=new Fixture();p=f.plan(Kind.VARIABLE,"count","total");f.view(f.otherCell.getXmlName(),"label").text.text="new unrelated edit";stale=p;Fixture target=f;ProjectRenamePlan designerStale=stale;Fixture designerTarget=target;reject(()->designerStale.apply(designerTarget.model,designerTarget.files,true),"unrelated Designer edit after preview");
        f=new Fixture();p=f.plan(Kind.VARIABLE,"count","total");f.files.a(new ProjectFileBean(0,"added"));stale=p;target=f;Fixture added=target;ProjectRenamePlan changedCatalog=stale;reject(()->changedCatalog.apply(added.model,added.files,true),"catalog changed after preview");
        f=new Fixture();p=f.plan(Kind.VARIABLE,"count","total");ProjectRenamePlan owner=p;Fixture wrong=new Fixture();reject(()->owner.apply(wrong.model,wrong.files,true),"equal-valued different live model owner");
        f=new Fixture();p=f.plan(Kind.VARIABLE,"count","total");String[] before=serialized(f.model,f.files);ProjectRenamePlan rollback=p;Fixture failed=f;
        reject(()->rollback.apply(failed.model,failed.files,true,()->{throw new IllegalStateException("injected publication failure");}),"publication failure");check(Arrays.equals(before,serialized(f.model,f.files)),"reported publication failure restores every original model map");
        var undo=p.apply(f.model,f.files,true);f.block(8).parameters.set(0,"later");String[] later=serialized(f.model,f.files);ProjectRenamePlan.Undo staleUndo=undo;Fixture newer=f;
        reject(()->staleUndo.restore(newer.model,newer.files),"Undo over subsequent project edit");check(Arrays.equals(later,serialized(f.model,f.files)),"stale Undo never clobbers subsequent edits");
        f=new Fixture();f.model.d.get(f.java).get("onCreate_initializeLogic").add(b(1,"getVar","count"));Fixture duplicates=f;reject(()->duplicates.plan(Kind.VARIABLE,"count","total"),"duplicate referenced block ID");
        f=new Fixture();f.model.e.get(f.java).add(new Pair<>(1,"count"));Fixture repeated=f;reject(()->repeated.plan(Kind.VARIABLE,"count","total"),"duplicate declarations");
        f=new Fixture();f.model.a(f.java,"submit_onClick",new ArrayList<>(List.of(b(99,"keep","keep"))));Fixture graph=f;reject(()->graph.plan(Kind.VIEW,"button1","submit"),"View destination graph collision");
        f=new Fixture();f.model.i.get(f.java).add(new EventBean(1,3,"button1","onClick"));Fixture events=f;reject(()->events.plan(Kind.VIEW,"button1","submit"),"duplicate event registration");
        f=new Fixture();f.model.c.get(f.main.getXmlName()).add(v("_drawer_button1"));Fixture ambiguous=f;reject(()->ambiguous.plan(Kind.VIEW,"_drawer_button1","_drawer_submit"),"ambiguous main/drawer identity");
        f=new Fixture();ProjectUsageIndex all=ProjectUsageIndex.build(ProjectUsageCapture.capture(f.model,f.files),()->false);Symbol opcode=all.symbols().stream().filter(s->s.kind==Kind.BLOCK_OPCODE).findFirst().orElseThrow();Fixture finalF=f;reject(()->ProjectRenamePlan.prepare(finalF.model,finalF.files,opcode,"newOpcode"),"global opcode rename");
    }
    static void budgets()throws Exception {
        Fixture f=new Fixture();f.view(f.main.getXmlName(),"button1").inject="x".repeat(ProjectRenamePlan.MAX_STATE_CHARS+1);
        reject(()->f.plan(Kind.VARIABLE,"count","total"),"oversized complete-state rename snapshot");
        check(f.model.e.get(f.java).get(0).second.equals("count")&&f.block(1).spec.equals("count"),"snapshot budget rejection leaves declaration/references unchanged");
    }
    static void histories(){
        var blocks=a.a.a.bC.d("177");var views=a.a.a.cC.c("177");
        blocks.b.put("old_event",0);blocks.c.put("old_event",new ArrayList<>());views.b.put("main",0);views.c.put("main",new ArrayList<>());
        ProjectRenameUi.clearHistory("177");
        check(blocks==a.a.a.bC.d("177")&&views==a.a.a.cC.c("177"),"history reset retains active Designer/Logic history instances");
        check(blocks.b.isEmpty()&&blocks.c.isEmpty()&&views.b.isEmpty()&&views.c.isEmpty(),"old named block/view Undo and Redo positions and entries cleared in place");
    }
    static void reopen()throws Exception {
        Fixture f=new Fixture();f.plan(Kind.MORE_BLOCK,"worker","calculate").apply(f.model,f.files,true);String[] saved=serialized(f.model,f.files);
        eC reopened=new eC("177");hC files=new hC("177");try(BufferedReader r=new BufferedReader(new StringReader(saved[0]))){reopened.a(r);}try(BufferedReader r=new BufferedReader(new StringReader(saved[1]))){reopened.b(r);}try(BufferedReader r=new BufferedReader(new StringReader(saved[2]))){files.a(r);}
        check(reopened.g.get(f.java).get(0).first.equals("calculate[d]")&&reopened.d.get(f.java).get("calculate[d]_moreBlock").size()==2,"renamed MoreBlock identity and body survive real eC/hC serialization/reopen");
        ProjectUsageIndex index=ProjectUsageIndex.build(ProjectUsageCapture.capture(reopened,files),()->false);Symbol symbol=index.symbols().stream().filter(s->s.kind==Kind.MORE_BLOCK&&s.name.equals("calculate")).findFirst().orElseThrow();check(index.walk(symbol,true,true,1000).calls.size()==2,"usage/call hierarchy refresh resolves renamed normal/self calls after saved-model reopen");
    }
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("project-rename-");var field=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");field.setAccessible(true);Object old=field.get(null);field.set(null,root.toString());
        try{variable(root);listsAndMore();viewsAndComponents();customVariables();safeguards();budgets();histories();reopen();}
        finally{field.set(null,old);try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);}}
        System.out.println("ProjectRenameTest: "+checks+" checks PASS (real detached plans/eC/hC, structural references, conflicts, stale guards, rollback and Undo; not device UI)");
    }
}
