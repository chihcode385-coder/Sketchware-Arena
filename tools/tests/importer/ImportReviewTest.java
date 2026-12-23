package pro.sketchware.importer;

import a.a.a.eC;
import a.a.a.wq;
import com.besome.sketch.beans.*;
import java.nio.file.*;
import java.util.*;
import static pro.sketchware.importer.ImportReviewModel.*;

/** Real model + local filesystem tests: preview, three-way selection, save/reopen, rollback. */
public final class ImportReviewTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static BlockBean source(String id,String text){BlockBean b=new BlockBean();b.id=id;b.opCode="addSourceDirectly";b.type=" ";b.typeName="";b.spec="add source directly %s.inputOnly";b.parameters.add(text);return b;}
    static JavaLogicConverter.Result result(String initial,String body){
        var r=new JavaLogicConverter.Result();r.variables.add(new JavaLogicConverter.VarDef(6,KotlinPropertyDeclaration.parse("private var caption: String = \""+initial+"\"").storageValue()));
        var mb=new JavaLogicConverter.MoreBlockDef();mb.name="setup";mb.spec="setup";mb.blocks.add(source("1",body));r.moreBlocks.add(mb);
        var event=new JavaLogicConverter.EventDef();event.bean=new EventBean(EventBean.EVENT_TYPE_ACTIVITY,0,"onResume","onResume");event.blocks.add(source("2",body));r.events.add(event);return r;
    }
    static Set<String> defaults(ImportReviewStore.Screen s){Set<String> ids=new LinkedHashSet<>();for(Change c:s.changes)if(c.selectedByDefault())ids.add(c.item().id);return ids;}
    static Change change(ImportReviewStore.Screen s,String id){return s.changes.stream().filter(c->c.item().id.equals(id)).findFirst().orElseThrow();}
    static String serial(eC dm){StringBuffer b=new StringBuffer();dm.a(b);return b.toString();}
    public static void main(String[] args)throws Exception{
        Path temp=Files.createTempDirectory("import-review-");var root=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");root.setAccessible(true);Object old=root.get(null);root.set(null,temp.toString());
        try{
            eC dm=new eC("fixture");ProjectFileBean file=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"main");String name=file.getJavaName();
            var store=new ImportReviewStore(temp.toFile());var r=result("first","println(\"one\")");
            String before=serial(dm);var preview=store.screen(file,r,"fixture.MainActivity",dm,Map.of("Helper.kt","class Helper"));
            check(before.equals(serial(dm))&&!Files.exists(temp.resolve("files")),"preview mutated project/storage");
            var backup=store.commit(dm,List.of(preview),Map.of(name,defaults(preview)),false);
            check(Files.exists(backup.toPath().resolve("logic.txt")),"no recovery model");
            check(dm.k(name).size()==1&&dm.i(name).size()==1,"new members not written");
            check(Files.readString(temp.resolve("files/java/Helper.kt")).equals("class Helper"),"helper file omitted");
            store=new ImportReviewStore(temp.toFile());var same=store.screen(file,r,"fixture.MainActivity",dm,Map.of("Helper.kt","class Helper"));
            check(same.changes.stream().allMatch(c->c.status==Status.SAME),"reimport not idempotent: "+same.changes.stream().map(c->c.item().id+"="+c.status).toList());
            // Numbering changes must not be mistaken for edits; graph edges still matter.
            Item a=fromResult(r).stream().filter(i->i.kind.equals("MoreBlock")).findFirst().orElseThrow();Item b=cloneItems(List.of(a)).get(0);b.blocks.get(0).id="99";
            check(a.canonical().equals(b.canonical()),"block renumbering appears as conflict");b.blocks.get(0).nextBlock=999;check(!a.canonical().equals(b.canonical()),"dangling graph edge ignored");
            dm.a(name,"setup_moreBlock").get(0).parameters.set(0,"println(\"local\")");
            var next=result("second","println(\"source\")");var update=store.screen(file,next,"fixture.MainActivity",dm,Map.of("Helper.kt","class Helper2"));
            check(change(update,"Variable:caption").status==Status.UPDATE,"clean source change not recognized");
            check(change(update,"MoreBlock:setup").status==Status.CONFLICT&&!change(update,"MoreBlock:setup").selectedByDefault(),"local MoreBlock edit selected for overwrite");
            store.commit(dm,List.of(update),Map.of(name,defaults(update)),false);
            check(dm.k(name).size()==1&&dm.i(name).size()==1,"update duplicated members");
            check(dm.a(name,"setup_moreBlock").get(0).parameters.get(0).contains("local"),"local edit overwritten");
            check(Files.readString(temp.resolve("files/java/Helper.kt")).equals("class Helper2"),"clean helper update omitted");
            check(new ImportReviewStore(temp.toFile()).state.sourceScreens.get("fixture.MainActivity").equals(name),"source mapping lost");
            var localOnly=store.screen(file,r,"fixture.MainActivity",dm,Map.of());
            check(change(localOnly,"MoreBlock:setup").status==Status.LOCAL_ONLY,"old baseline advanced over skipped conflict");
            // Local deletion stays a deletion if the source hasn't changed.
            dm.g.get(name).clear();dm.d.get(name).remove("setup_moreBlock");
            var deleted=store.screen(file,r,"fixture.MainActivity",dm,Map.of());
            check(change(deleted,"MoreBlock:setup").status==Status.LOCAL_ONLY,"locally deleted function was re-added by default");
            // Explicitly accept conflict, including a changed return tag/spec and an empty body.
            var changed=result("third","new body");changed.moreBlocks.get(0).name="setup[String]";changed.moreBlocks.get(0).spec="setup[String] %s.message";changed.moreBlocks.get(0).blocks.clear();
            var signature=store.screen(file,changed,"fixture.MainActivity",dm,Map.of());Set<String> choices=defaults(signature);choices.add("MoreBlock:setup");
            store.commit(dm,List.of(signature),Map.of(name,choices),false);
            check(dm.i(name).size()==1&&dm.i(name).get(0).first.equals("setup[String]")&&dm.i(name).get(0).second.contains("%s.message"),"signature/spec not replaced");
            check(dm.a(name,"setup[String]_moreBlock").isEmpty(),"empty function lost");
            // Removed source members are reported, not deleted (may still be referenced by local code).
            var removed=store.screen(file,new JavaLogicConverter.Result(),"fixture.MainActivity",dm,Map.of());
            check(change(removed,"Variable:caption").status==Status.REMOVED&&!change(removed,"Variable:caption").selectable(),"removal auto-selected");
            // External changes after preview invalidate the review, but rollback must retain that new local state.
            var stale=store.screen(file,result("fourth","new"),"fixture.MainActivity",dm,Map.of());dm.a(name,"setup[String]_moreBlock").add(source("77","external"));String external=serial(dm);
            try{store.commit(dm,List.of(stale),Map.of(name,defaults(stale)),false);throw new AssertionError("stale preview applied");}catch(java.io.IOException expected){}
            check(serial(dm).equals(external),"stale-review rollback lost later local edit");
            // A later-screen failure rolls back earlier-screen members, helper files and history too.
            ProjectFileBean other=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"other");
            var one=store.screen(file,result("five","one"),"fixture.MainActivity",dm,Map.of("Helper.kt","changed helper"));
            var two=store.screen(other,result("two","two"),"fixture.OtherActivity",dm,Map.of());dm.c(other.getJavaName(),6,KotlinPropertyDeclaration.parse("private var caption: String = \"external\"").storageValue());
            String prior=serial(dm),history=Files.readString(temp.resolve("files/import-review/state-v1.json"));Set<String> oneChoices=defaults(one);oneChoices.add("SourceFile:Helper.kt");
            try{store.commit(dm,List.of(one,two),Map.of(name,oneChoices,other.getJavaName(),defaults(two)),false);throw new AssertionError("batch stale update applied");}catch(java.io.IOException expected){}
            if(!serial(dm).equals(prior)){
                throw new AssertionError("batch not rolled back");
            }
            check(Files.readString(temp.resolve("files/java/Helper.kt")).equals("class Helper2"),"helper rollback failed");
            check(Files.readString(temp.resolve("files/import-review/state-v1.json")).equals(history),"history rollback failed");
            // Save through the real eC project-data path, not only its .bak path.
            Files.createDirectories(Path.of(wq.b("fixture")));Files.createDirectories(Path.of(wq.a("fixture")));
            var persisted=store.screen(file,result("persisted","body"),"fixture.MainActivity",dm,Map.of());
            store.commit(dm,List.of(persisted),Map.of(name,defaults(persisted)),true);
            eC disk=new eC("fixture");disk.e();
            check(index(capture(disk,name)).get("Variable:caption").name.contains("@sw.kotlin.property.v1"),"actual project-data save missing");
            // UI-only collapsed/selection state is not a source conflict.
            dm.i.get(name).get(0).isCollapsed=false;
            var uiState=store.screen(file,result("persisted","body"),"fixture.MainActivity",dm,Map.of());
            check(change(uiState,"Event:onResume_onResume").status!=Status.CONFLICT,"event collapse became a source conflict");
            Item variable=index(capture(dm,name)).get("Variable:caption");
            check(destination(variable).variableTag.equals(variable.name)&&destination(variable).paletteCategory==0,"Variable jump does not focus its palette tag");
            Item method=index(capture(dm,name)).get("MoreBlock:setup");check(destination(method).id.equals(method.name)&&destination(method).event.equals("moreBlock"),"MoreBlock return tag lost in jump");
            Item eventItem=index(capture(dm,name)).get("Event:onResume_onResume");check(destination(eventItem).id.equals("onResume")&&destination(eventItem).event.equals("onResume"),"event jump key wrong");
            var historyReader=new ImportReviewStore(temp.toFile());var oldPreview=historyReader.screen(file,result("concurrent","body"),"fixture.MainActivity",dm,Map.of());
            Files.writeString(temp.resolve("files/import-review/state-v1.json"),Files.readString(temp.resolve("files/import-review/state-v1.json"))+" ");
            String unchanged=serial(dm);try{historyReader.commit(dm,List.of(oldPreview),Map.of(name,defaults(oldPreview)),false);throw new AssertionError("concurrent history update overwritten");}catch(java.io.IOException expected){}
            check(unchanged.equals(serial(dm)),"history race mutated model");
            eC reopened=new eC("fixture");reopened.a(new java.io.BufferedReader(new java.io.StringReader(serial(dm))));check(capture(reopened,name).size()==capture(dm,name).size(),"saved model inventory changed");
            try{store.screen(file,r,"fixture.MainActivity",dm,Map.of("../bad.kt","bad"));throw new AssertionError("path traversal accepted");}catch(java.io.IOException expected){}
            // Declaration order is executable Kotlin semantics, not cosmetic metadata.
            var ordered=new JavaLogicConverter.Result();ordered.variables.add(new JavaLogicConverter.VarDef(6,"private String a = mark(\"a\")"));ordered.variables.add(new JavaLogicConverter.VarDef(6,"private String b = mark(\"b\")"));
            eC orderModel=new eC("order");ImportedLogicWriter.applyResult(orderModel,"Order.java",ordered,true);
            var reverse=new JavaLogicConverter.Result();reverse.variables.add(ordered.variables.get(1));reverse.variables.add(ordered.variables.get(0));
            var ordering=compare(fromResult(reverse),capture(orderModel,"Order.java"),fromResult(ordered));
            check(ordering.stream().anyMatch(c->c.item().kind.equals("VariableOrder")&&c.status==Status.UPDATE),"source field reorder not detected");
            apply(orderModel,"Order.java",ordering,Set.of("VariableOrder:fields"));
            check(orderModel.k("Order.java").get(0).second.contains("String b"),"source field order not applied");
            orderModel.e.get("Order.java").add(1,new android.util.Pair<>(6,"private String local = mark(\"local\")"));
            var orderConflict=compare(fromResult(ordered),capture(orderModel,"Order.java"),fromResult(reverse));
            check(orderConflict.stream().anyMatch(c->c.item().kind.equals("VariableOrder")&&c.status==Status.CONFLICT&&!c.selectedByDefault()),"local field order overwritten by default");
            apply(orderModel,"Order.java",orderConflict,Set.of("VariableOrder:fields"));
            check(orderModel.k("Order.java").get(1).second.contains("String local"),"unrelated local field slot moved");
            var missingCallback=new JavaLogicConverter.Result();missingCallback.variables.add(new JavaLogicConverter.VarDef(6,KotlinPropertyDeclaration.parse("private val launcher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? -> _importCallback_launcher().invoke(uri) }").storageValue()));
            eC empty=new eC("missing");String noChange=serial(empty);var dependencies=compare(fromResult(missingCallback),capture(empty,"Main.java"),List.of());Set<String> deps=new HashSet<>();for(Change c:dependencies)if(c.selectedByDefault())deps.add(c.item().id);
            try{apply(empty,"Main.java",dependencies,deps);throw new AssertionError("missing callback body accepted");}catch(IllegalArgumentException expected){}
            check(noChange.equals(serial(empty)),"dependency failure partially wrote Variables");
            Files.writeString(temp.resolve("files/import-review/state-v1.json"),"{bad");try{new ImportReviewStore(temp.toFile());throw new AssertionError("corrupt baseline accepted");}catch(java.io.IOException expected){}
            System.out.println("PASS import review: no-write preview, idempotent update, local conflicts/deletions, specs, baseline reopen, source files, stale/batch rollback and recovery copies");
        }finally{root.set(null,old);try(var paths=Files.walk(temp)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
}
