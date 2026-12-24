package pro.sketchware.importer;

import a.a.a.eC;
import android.util.Pair;
import com.besome.sketch.beans.*;
import com.google.gson.Gson;
import java.util.*;
import pro.sketchware.utility.CustomVariableUtil;

/** Read-only inventory + conservative three-way member update. No append, automatic deletions,
 * or ownership claims over locally different members. The baseline is the last accepted SOURCE,
 * not the last observed project. */
public final class ImportReviewModel {
    public static final Gson JSON = new Gson();
    public static final class Item {
        public String id, kind, name, spec, reason, sourceText;
        public int type;
        public EventBean event;
        public ComponentBean component;
        public ArrayList<BlockBean> blocks = new ArrayList<>();
        public String label() { return kind + " · " + displayName(); }
        public String displayName() {
            if (kind.equals("Variable") && type == 6) {
                String n=CustomVariableUtil.getVariableName(name); return n==null?name:n;
            }
            return name;
        }
        public String detail() {
            KotlinPropertyDeclaration p=kind.equals("Variable")&&type==6?KotlinPropertyDeclaration.parse(name):null;
            StringBuilder out=new StringBuilder(p==null?name:p.source);
            if(sourceText!=null)out.append("\n").append(sourceText);
            if(spec!=null)out.append("\n").append(spec);
            if(component!=null)out.append("\n").append(JSON.toJson(component));
            if(event!=null)out.append("\n").append(JSON.toJson(event));
            for(BlockBean b:blocks)out.append("\n").append(b.opCode).append(" · ").append(b.spec).append(" ").append(b.parameters);
            return out.toString();
        }
        public String canonical() {
            Map<String,Object> v=new LinkedHashMap<>();
            v.put("sourceText",sourceText);v.put("kind",kind);v.put("name",name);v.put("spec",spec);v.put("type",type);
            v.put("event",event==null?null:Arrays.asList(event.eventType,event.targetType,event.targetId,event.eventName));
            v.put("component",component==null?null:Arrays.asList(component.type,component.componentId,component.param1,component.param2,component.param3));v.put("blocks",canonicalBlocks(blocks));
            return JSON.toJson(v);
        }
    }
    public enum Status { ADD, UPDATE, CONFLICT, LOCAL_ONLY, SAME, REMOVED }
    public static final class Change {
        public final Item incoming, current, base;
        public final Status status;
        Change(Item n,Item c,Item b) {
            incoming=n;current=c;base=b;
            if(n==null)status=Status.REMOVED;
            else if(equal(n,c))status=Status.SAME;
            else if(c!=null&&!c.blocks.isEmpty()&&n.blocks.isEmpty()
                    &&Set.of("Initialize","Event","MoreBlock").contains(n.kind))status=Status.CONFLICT;
            else if(b==null)status=c==null?Status.ADD:Status.CONFLICT;
            else if(equal(b,n))status=Status.LOCAL_ONLY;
            else if(equal(b,c))status=c==null?Status.ADD:Status.UPDATE;
            else status=Status.CONFLICT;
        }
        public Item item(){return incoming==null?base:incoming;}
        public boolean selectable(){return status==Status.ADD||status==Status.UPDATE||status==Status.CONFLICT;}
        public boolean selectedByDefault(){return status==Status.ADD||status==Status.UPDATE;}
        public String detail(){return status+"\n\n"+item().reason+"\n\nPREVIOUS SOURCE\n"+(base==null?"—":base.detail())
                +"\n\nCURRENT PROJECT\n"+(current==null?"—":current.detail())+"\n\nNEW SOURCE\n"+(incoming==null?"Removed from source; kept in project. Delete manually after checking usages.":incoming.detail());}
    }
    public static List<Change> compare(List<Item> incoming,List<Item> current,List<Item> baseline) {
        Map<String,Item> n=index(incoming),c=index(current),b=index(baseline);
        List<Change> out=new ArrayList<>();
        for(Item i:n.values())out.add(new Change(i,c.get(i.id),b.get(i.id)));
        for(Item i:b.values())if(!n.containsKey(i.id))out.add(new Change(null,c.get(i.id),i));
        return out;
    }
    private static boolean equal(Item a,Item b){return a==null?b==null:b!=null&&a.canonical().equals(b.canonical());}
    public static Map<String,Item> index(List<Item> items) {
        Map<String,Item> out=new LinkedHashMap<>();
        for(Item i:items)if(out.put(i.id,i)!=null)throw new IllegalArgumentException("Duplicate member: "+i.id);
        return out;
    }
    private static Item item(String kind,String name) {
        Item i=new Item();i.kind=kind;i.name=name;i.id=kind+":"+name;i.reason="Editable "+kind+" in the target screen";return i;
    }
    private static Item variable(String kind,int type,String name) {
        Item i=item(kind,name);i.type=type;
        if(kind.equals("Variable")&&type==JavaLogicConverter.VAR_IMPORT){i.kind="Import";i.id="Import:"+name;i.reason="Source import required by the declarations; not a user Variable";}
        else if(kind.equals("Variable")&&type==6){i.id=kind+":"+i.displayName();i.reason="Custom typed Variable; declaration/initializer retained at its original timing";}
        return i;
    }
    public static List<Item> fromResult(JavaLogicConverter.Result r) {
        List<Item> out=new ArrayList<>();
        for(var v:r.variables)out.add(variable("Variable",v.type,v.name));
        for(var v:r.lists)out.add(variable("List",v.type,v.name));
        for(var v:r.components){Item i=item("Component",v.id);i.component=new ComponentBean(v.type,v.id,v.param1);out.add(i);}
        for(var v:r.events){Item i=item("Event",v.key());i.event=v.bean;i.blocks=v.blocks;out.add(i);}
        for(var v:r.moreBlocks){Item i=item("MoreBlock",v.name);i.id="MoreBlock:"+baseName(v.name);i.spec=v.spec;i.blocks=v.blocks;
            if(baseName(v.name).equals(JavaLogicConverter.MEMBERS_MOREBLOCK))i.reason="Unsupported declarations retained as source. "+String.join("\n",r.warnings);
            else if(KotlinCallbackBody.signature(v.blocks)!=null)i.reason="Callback body: typed, per-invocation local argument; supported statements become blocks, the rest stay source";
            out.add(i);}
        Item init=item("Initialize","onCreate_initializeLogic");init.blocks=r.initializeLogic;out.add(init);
        Item order=fieldOrder(out);if(order!=null)out.add(order);
        // Some parser paths repeat an identical import; collapse only that exact case.
        Map<String,Item> unique=new LinkedHashMap<>();
        for(Item i:out){Item old=unique.put(i.id,i);if(old!=null&&!equal(old,i))throw new IllegalArgumentException("Duplicate imported member: "+i.id);}
        return cloneItems(new ArrayList<>(unique.values()));
    }
    public static List<Item> capture(eC dm,String screen) {
        List<Item> out=new ArrayList<>();
        if(dm.e.get(screen)!=null)for(var v:dm.e.get(screen))out.add(variable("Variable",v.first,v.second));
        if(dm.f.get(screen)!=null)for(var v:dm.f.get(screen))out.add(variable("List",v.first,v.second));
        if(dm.h.get(screen)!=null)for(var c:dm.h.get(screen)){Item i=item("Component",c.componentId);i.component=c;out.add(i);}
        if(dm.i.get(screen)!=null)for(var e:dm.i.get(screen)){Item i=item("Event",e.targetId+"_"+e.eventName);i.event=e;i.blocks=readBlocks(dm,screen,i.name);out.add(i);}
        if(dm.g.get(screen)!=null)for(var m:dm.g.get(screen)){Item i=item("MoreBlock",m.first);i.id="MoreBlock:"+baseName(m.first);i.spec=m.second;i.blocks=readBlocks(dm,screen,m.first+"_moreBlock");out.add(i);}
        Item init=item("Initialize","onCreate_initializeLogic");init.blocks=readBlocks(dm,screen,init.name);out.add(init);
        Item order=fieldOrder(out);if(order!=null)out.add(order);
        return cloneItems(out);
    }
    /** Complete Logic invariant, including graphs not registered as an Event/MoreBlock. */
    static String logicState(eC dm) {
        Set<String> screens=new TreeSet<>();screens.addAll(dm.d.keySet());screens.addAll(dm.e.keySet());
        screens.addAll(dm.f.keySet());screens.addAll(dm.g.keySet());screens.addAll(dm.h.keySet());screens.addAll(dm.i.keySet());
        Map<String,Object> out=new TreeMap<>();
        for(String screen:screens){
            Map<String,String> members=new TreeMap<>();
            for(Item i:capture(dm,screen))if(!i.kind.equals("Initialize")||!i.blocks.isEmpty())members.put(i.id,i.canonical());
            var graphs=dm.d.get(screen);
            if(graphs!=null)for(var graph:graphs.entrySet())if(graph.getValue()!=null&&!graph.getValue().isEmpty()){
                Item i=item("Graph",graph.getKey());i.blocks=graph.getValue();members.put(i.id,i.canonical());
            }
            if(!members.isEmpty())out.put(screen,members);
        }
        return JSON.toJson(out);
    }
    private static Item fieldOrder(List<Item> items){
        List<String> ids=new ArrayList<>();for(Item i:items)if(i.kind.equals("Variable"))ids.add(i.id);
        if(ids.isEmpty())return null;
        Item order=item("VariableOrder","fields");order.sourceText=JSON.toJson(ids);
        order.reason="Field initialization order. Selected source fields are reordered in their slots; unrelated/local or source-removed fields are retained. Review before accepting a local-order conflict.";return order;
    }
    private static ArrayList<BlockBean> readBlocks(eC dm,String s,String key){
        var map=dm.d.get(s);return map==null||map.get(key)==null?new ArrayList<>():map.get(key);
    }
    private static final Gson BEANS=new com.google.gson.GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
    public static List<Item> cloneItems(List<Item> source){
        List<Item> out=new ArrayList<>();
        for(Item original:source){
            Item i=new Item();i.id=original.id;i.kind=original.kind;i.name=original.name;i.spec=original.spec;i.reason=original.reason;i.type=original.type;i.sourceText=original.sourceText;
            if(original.event!=null){var e=original.event;i.event=new EventBean(e.eventType,e.targetType,e.targetId,e.eventName);}
            if(original.component!=null){var c=original.component;i.component=new ComponentBean(c.type,c.componentId,c.param1,c.param2,c.param3);}
            i.blocks=new ArrayList<>(Arrays.asList(BEANS.fromJson(BEANS.toJson(original.blocks),BlockBean[].class)));
            out.add(i);
        }
        return out;
    }
    public static final class Target {
        public String id="onCreate",event="initializeLogic",variableTag;
        public int paletteCategory;
    }
    public static Target destination(Item item){
        if(item==null||item.kind.equals("SourceFile")||item.kind.equals("Import")||item.kind.equals("VariableOrder"))return null;
        Target t=new Target();
        if(item.kind.equals("MoreBlock")){t.id=item.name;t.event="moreBlock";}
        else if(item.kind.equals("Event")){t.id=item.event.targetId;t.event=item.event.eventName;}
        else if(item.kind.equals("Variable")||item.kind.equals("List")||item.kind.equals("Component")){t.variableTag=item.name;t.paletteCategory=item.kind.equals("List")?1:0;}
        return t;
    }
    public static String baseName(String s){int n=s.indexOf('[');return n<0?s:s.substring(0,n);}

    /** Recheck the exact preview before mutating, and validate callback/MoreBlock dependencies first. */
    public static List<Item> apply(eC dm,String screen,List<Change> review,Set<String> selected) {
        return apply(dm,screen,review,selected,Collections.emptyList());
    }
    public static List<Item> apply(eC dm,String screen,List<Change> review,Set<String> selected,List<Item> files) {
        List<Item> snapshot=capture(dm,screen);snapshot.addAll(files);
        Map<String,Item> current=index(snapshot);
        for(Change c:review)if(!equal(c.current,current.get(c.item().id)))throw new IllegalStateException("Project changed after preview: "+c.item().label()+". Preview again.");
        Map<String,Item> after=new LinkedHashMap<>(current);
        for(Change c:review)if(selected.contains(c.item().id)){
            if(!c.selectable())throw new IllegalArgumentException("Not an applicable change: "+c.item().id);
            after.put(c.item().id,c.incoming);
        }
        Change order=review.stream().filter(c->c.item().kind.equals("VariableOrder")).findFirst().orElse(null);
        if(order!=null&&order.selectable()&&!selected.contains(order.item().id))for(Change c:review)
            if(selected.contains(c.item().id)&&c.incoming.kind.equals("Variable"))throw new IllegalArgumentException("Field order changed too. Review/select VariableOrder:fields, or keep those Variables unchanged.");
        for(Change c:review)if(selected.contains(c.item().id))validateDependencies(c.incoming,after);
        for(Change c:review)if(selected.contains(c.item().id))write(dm,screen,cloneItems(Collections.singletonList(c.incoming)).get(0));
        List<Item> baseline=new ArrayList<>();
        for(Change c:review){
            if(selected.contains(c.item().id)||c.status==Status.SAME)baseline.add(c.incoming);
            else if(c.base!=null)baseline.add(c.base);
        }
        return cloneItems(baseline);
    }
    private static void validateDependencies(Item i,Map<String,Item> after){
        if(i.kind.equals("VariableOrder"))for(String id:JSON.fromJson(i.sourceText,String[].class))if(!after.containsKey(id))throw new IllegalArgumentException("Field order requires selecting the new Variable too: "+id);
        for(BlockBean b:i.blocks)if("definedFunc".equals(b.opCode)){
            String fn=b.spec.split(" ",2)[0];if(!after.containsKey("MoreBlock:"+baseName(fn)))throw new IllegalArgumentException("Select required MoreBlock: "+fn);
        }
        KotlinPropertyDeclaration p=i.kind.equals("Variable")&&i.type==6?KotlinPropertyDeclaration.parse(i.name):null;
        if(p!=null){var m=java.util.regex.Pattern.compile("_(importCallback_\\w+)\\(\\)").matcher(p.source);
            while(m.find())if(!after.containsKey("MoreBlock:"+m.group(1)))throw new IllegalArgumentException("Select callback body too: "+m.group(1));}
    }
    private static void write(eC dm,String s,Item i){
        switch(i.kind){
            case "Variable","Import" -> {var a=dm.e.computeIfAbsent(s,k->new ArrayList<>());int pos=-1;for(int n=0;n<a.size();n++)if(variable("Variable",a.get(n).first,a.get(n).second).id.equals(i.id)){pos=n;break;}var pair=new Pair<>(i.type,i.name);if(pos<0)a.add(pair);else a.set(pos,pair);}
            case "List" -> {var a=dm.f.computeIfAbsent(s,k->new ArrayList<>());a.removeIf(v->v.second.equals(i.name));a.add(new Pair<>(i.type,i.name));}
            case "Component" -> {var a=dm.h.computeIfAbsent(s,k->new ArrayList<>());a.removeIf(v->v.componentId.equals(i.name));a.add(i.component);}
            case "Event" -> {var a=dm.i.computeIfAbsent(s,k->new ArrayList<>());a.removeIf(v->(v.targetId+"_"+v.eventName).equals(i.name));a.add(i.event);dm.a(s,i.name,i.blocks);}
            case "MoreBlock" -> {var a=dm.g.computeIfAbsent(s,k->new ArrayList<>());for(var old:new ArrayList<>(a))if(baseName(old.first).equals(baseName(i.name))){a.remove(old);if(!old.first.equals(i.name)&&dm.d.get(s)!=null)dm.d.get(s).remove(old.first+"_moreBlock");}a.add(new Pair<>(i.name,i.spec));dm.a(s,i.name+"_moreBlock",i.blocks);}
            case "Initialize" -> dm.a(s,i.name,i.blocks);
            case "VariableOrder" -> {
                var values=dm.e.computeIfAbsent(s,k->new ArrayList<>());Map<String,Pair<Integer,String>> byName=new LinkedHashMap<>();
                for(var v:values)byName.put(variable("Variable",v.first,v.second).id,v);
                List<String> ids=Arrays.asList(JSON.fromJson(i.sourceText,String[].class));Set<String> ordered=new HashSet<>(ids);
                ArrayDeque<Pair<Integer,String>> queue=new ArrayDeque<>();for(String id:ids)queue.add(byName.get(id));
                ArrayList<Pair<Integer,String>> sorted=new ArrayList<>();for(var old:values)sorted.add(ordered.contains(variable("Variable",old.first,old.second).id)?queue.remove():old);
                sorted.addAll(queue);dm.e.put(s,sorted);
            }
            case "SourceFile" -> { /* Files are committed/rolled back by ImportReviewStore. */ }
            default -> throw new IllegalArgumentException("Unknown import item "+i.kind);
        }
    }
    /** Coordinates, palette color, and renumbered block IDs are not user code edits. */
    private static Object canonicalBlocks(List<BlockBean> blocks){
        Map<String,BlockBean> byId=new LinkedHashMap<>();Set<String> referenced=new HashSet<>();
        for(BlockBean b:blocks){byId.put(b.id,b);if(b.nextBlock>=0)referenced.add(""+b.nextBlock);if(b.subStack1>=0)referenced.add(""+b.subStack1);if(b.subStack2>=0)referenced.add(""+b.subStack2);if(b.parameters!=null)for(String p:b.parameters)if(p!=null&&p.startsWith("@"))referenced.add(p.substring(1));}
        LinkedHashMap<String,Integer> ids=new LinkedHashMap<>();
        for(BlockBean b:blocks)if(!referenced.contains(b.id))visit(b.id,byId,ids);
        for(BlockBean b:blocks)visit(b.id,byId,ids);
        List<Object> out=new ArrayList<>();
        for(String id:ids.keySet()){BlockBean b=byId.get(id);List<Object> v=new ArrayList<>();
            Collections.addAll(v,b.opCode,b.spec,b.type,b.typeName,ref(b.nextBlock,ids),ref(b.subStack1,ids),ref(b.subStack2,ids));
            List<String> params=new ArrayList<>();if(b.parameters!=null)for(String p:b.parameters)params.add(p!=null&&p.startsWith("@")&&ids.containsKey(p.substring(1))?"@"+ids.get(p.substring(1)):p);v.add(params);out.add(v);}
        return out;
    }
    private static Object ref(int id,Map<String,Integer> ids){return id<0?id:ids.containsKey(""+id)?ids.get(""+id):"missing:"+id;}
    private static void visit(String id,Map<String,BlockBean> blocks,Map<String,Integer> ids){
        if(!blocks.containsKey(id)||ids.containsKey(id))return;ids.put(id,ids.size());BlockBean b=blocks.get(id);
        visit(""+b.subStack1,blocks,ids);visit(""+b.subStack2,blocks,ids);if(b.parameters!=null)for(String p:b.parameters)if(p!=null&&p.startsWith("@"))visit(p.substring(1),blocks,ids);visit(""+b.nextBlock,blocks,ids);
    }
}
