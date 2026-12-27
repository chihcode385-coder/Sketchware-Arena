package pro.sketchware.refactor;

import a.a.a.eC;
import a.a.a.hC;
import a.a.a.uq;
import android.util.Pair;
import com.besome.sketch.beans.*;
import com.google.gson.*;
import java.io.*;
import java.lang.reflect.Type;
import java.util.*;
import java.util.regex.*;
import pro.sketchware.importer.KotlinPropertyDeclaration;
import pro.sketchware.refactor.ProjectUsageIndex.*;
import pro.sketchware.utility.CustomVariableUtil;

/** Detached rename preview and guarded in-memory transaction. Never saves files or rewrites raw source. */
public final class ProjectRenamePlan {
    public static final int MAX_STATE_CHARS=32*1024*1024;
    private static final Pattern NAME=Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,99}");
    private static final Set<String> RESERVED=new HashSet<>(Arrays.asList(("assert enum strictfp record yield sealed permits var val fun object when in is as typealias typeof companion constructor init interface by delegate get set field property receiver param setparam catch finally do while for return throw try package import super this true false null it _ root _fab binding _binding initialize initializeLogic onCreate serialVersionUID").split(" ")));
    private static final Set<String> ANCHORS=Set.of("layout_above","layout_below","layout_toLeftOf","layout_toRightOf","layout_toStartOf","layout_toEndOf","layout_alignLeft","layout_alignRight","layout_alignTop","layout_alignBottom","layout_alignStart","layout_alignEnd","layout_alignBaseline");
    private static final Gson BEANS=new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
    private static final Gson JSON=new GsonBuilder().registerTypeAdapter(ViewBean.class,codec(ViewBean.class)).registerTypeAdapter(BlockBean.class,codec(BlockBean.class))
            .registerTypeAdapter(ComponentBean.class,codec(ComponentBean.class)).registerTypeAdapter(EventBean.class,codec(EventBean.class)).create();
    static {RESERVED.addAll(Arrays.asList(uq.b));RESERVED.addAll(Arrays.asList(uq.a()));}
    private static <T> Object codec(Class<T> type){
        class Codec implements JsonSerializer<T>,JsonDeserializer<T>{
            public JsonElement serialize(T value,Type ignored,JsonSerializationContext context){
                JsonObject json=BEANS.toJsonTree(value,type).getAsJsonObject();
                if(value instanceof ViewBean v){json.addProperty("_runtimeName",v.name);json.addProperty("_customWidget",v.isCustomWidget);}
                if(value instanceof BlockBean b){json.addProperty("_selected",b.isSelected);json.addProperty("_new",b.isNew);json.addProperty("_savedPos",b.savedPos);}
                if(value instanceof CollapsibleBean c){json.addProperty("_collapsed",c.isCollapsed);json.addProperty("_selected",c.isSelected);json.addProperty("_confirmation",c.isConfirmation);json.addProperty("_pressed",c.buttonPressed);}
                return json;
            }
            public T deserialize(JsonElement value,Type ignored,JsonDeserializationContext context){
                T bean=BEANS.fromJson(value,type);JsonObject json=value.getAsJsonObject();
                if(bean instanceof ViewBean v){v.name=json.has("_runtimeName")&&!json.get("_runtimeName").isJsonNull()?json.get("_runtimeName").getAsString():null;v.isCustomWidget=json.get("_customWidget").getAsBoolean();}
                if(bean instanceof BlockBean b){b.isSelected=json.get("_selected").getAsBoolean();b.isNew=json.get("_new").getAsBoolean();b.savedPos=json.get("_savedPos").getAsInt();}
                if(bean instanceof CollapsibleBean c){c.isCollapsed=json.get("_collapsed").getAsBoolean();c.isSelected=json.get("_selected").getAsBoolean();c.isConfirmation=json.get("_confirmation").getAsBoolean();c.buttonPressed=json.get("_pressed").getAsInt();}
                return bean;
            }
        }
        return new Codec();
    }
    private static final class State {
        String project;
        HashMap<String,ArrayList<ViewBean>> views;
        HashMap<String,HashMap<String,ArrayList<BlockBean>>> graphs;
        HashMap<String,ArrayList<Pair<Integer,String>>> variables,lists;
        HashMap<String,ArrayList<Pair<String,String>>> more;
        HashMap<String,ArrayList<ComponentBean>> components;
        HashMap<String,ArrayList<EventBean>> events;
        HashMap<String,ViewBean> fabs;
        static State reference(eC model){
            State s=new State();s.project=model.a;s.views=model.c;s.graphs=model.d;s.variables=model.e;s.lists=model.f;s.more=model.g;s.components=model.h;s.events=model.i;s.fabs=model.j;return s;
        }
        void install(eC model){model.c=views;model.d=graphs;model.e=variables;model.f=lists;model.g=more;model.h=components;model.i=events;model.j=fabs;}
    }
    public static final class Change {
        public final String where,before,after;
        Change(String where,String before,String after){this.where=where;this.before=before;this.after=after;}
    }
    private final eC owner;
    private final String before,after,catalog;
    private final List<Change> changes;
    private final List<String> warnings;
    public final String project,screen,oldName,newName;
    public final Kind kind;
    private boolean used;
    private ProjectRenamePlan(eC model,String catalog,Symbol symbol,String newName,String before,State after,List<Change> changes,List<String> warnings){
        owner=model;project=model.a;screen=symbol.screen;kind=symbol.kind;oldName=symbol.name;this.newName=newName;this.before=before;this.after=encode(after);this.catalog=catalog;
        this.changes=Collections.unmodifiableList(new ArrayList<>(changes));this.warnings=Collections.unmodifiableList(new ArrayList<>(warnings));
    }
    public List<Change> changes(){return changes;}
    public List<String> warnings(){return warnings;}
    public static ProjectRenamePlan prepare(eC model,hC files,Symbol requested,String newName){
        synchronized(model){
            if(files==null||!Objects.equals(model.a,files.e))throw fail("The project/catalog changed; open the project again");
            if(requested.kind==Kind.BLOCK_OPCODE)throw fail("Custom block opcodes cannot be renamed here");
            if(newName==null||!NAME.matcher(newName).matches()||RESERVED.contains(newName))throw fail("Use an unreserved identifier of 1–100 letters, digits or underscores, not starting with a digit");
            if(newName.equals(requested.name))throw fail("That is the current name");
            String before=encode(State.reference(model)),catalogBaseline=catalog(files);State staged=decode(before);
            eC detached=new eC(model.a);staged.install(detached);hC detachedFiles=new hC(model.a);detachedFiles.c.clear();detachedFiles.d.clear();
            for(ProjectFileBean bean:JSON.fromJson(catalogBaseline,ProjectFileBean[].class))detachedFiles.a(bean);
            ProjectUsageIndex index=ProjectUsageIndex.build(ProjectUsageCapture.capture(detached,detachedFiles),()->false);
            Symbol symbol=index.symbol(requested.key);if(symbol==null||!symbol.definitionEventKey.equals(requested.definitionEventKey))throw fail("The declaration changed; refresh the project references");
            ProjectFileBean file=ProjectUsageCapture.files(files).stream().filter(f->ProjectUsageCapture.screenKey(f).equals(symbol.screen)).findFirst().orElseThrow(()->fail("The source screen was removed"));
            ViewLocation view=symbol.kind==Kind.VIEW?locateView(staged,file,symbol):null;
            String physicalNew=view!=null&&view.drawer?drawerName(newName):newName;
            if(RESERVED.contains(physicalNew))throw fail("This view ID is reserved");
            for(Symbol other:index.symbols())if(!other.key.equals(symbol.key)&&other.screen.equals(symbol.screen)){
                String otherName=other.name;
                if(otherName.equals(newName)||otherName.equals(physicalNew)||otherName.equals("_"+newName))throw fail("The new name conflicts with an existing declaration: "+otherName);
            }
            checkArguments(staged,symbol.screen,newName);
            List<Change> changes=new ArrayList<>();List<String> warnings=new ArrayList<>();
            renameDeclaration(staged,file,symbol,newName,view,physicalNew,changes);
            Set<String> visited=new HashSet<>();
            for(Reference ref:index.references(symbol)){
                if(ref.evidence==Evidence.POSSIBLE_TEXT){warnings.add(ref.screen+" / "+ref.eventKey+" / #"+ref.blockId+": possible source-text reference left unchanged");continue;}
                if(ref.evidence!=Evidence.STRUCTURED)continue;
                if(ref.blockId.isEmpty())throw fail("A referenced block has an invalid or duplicate ID; repair it before renaming");
                String identity=ref.screen.length()+":"+ref.screen+":"+ref.eventKey.length()+":"+ref.eventKey+":"+ref.blockId;
                if(!visited.add(identity))continue;
                BlockBean block=findBlock(staged,ref);
                if(symbol.kind==Kind.VARIABLE&&"getVar".equals(block.opCode)&&symbol.name.equals(block.spec)){
                    block.spec=newName;changes.add(new Change(location(ref)+" / variable getter",symbol.name,newName));
                }
                if(symbol.kind==Kind.MORE_BLOCK&&"definedFunc".equals(block.opCode)&&ProjectUsageIndex.calledName(block.spec).equals(symbol.name)){
                    block.spec=renameHead(block.spec,symbol.name,newName);changes.add(new Change(location(ref)+" / MoreBlock call",symbol.name,newName));
                }
                List<String> params=ProjectUsageIndex.parameters(block.spec,block.parameters==null?0:block.parameters.size());
                for(int i=0;i<params.size();i++)if(ProjectUsageIndex.menuKind(params.get(i))==symbol.kind&&symbol.name.equals(block.parameters.get(i))){
                    block.parameters.set(i,newName);changes.add(new Change(location(ref)+" / parameter "+(i+1),symbol.name,newName));
                }
            }
            if(symbol.kind==Kind.MORE_BLOCK)moveGraph(staged,symbol.screen,symbol.definitionEventKey,newName+symbol.definitionEventKey.substring(symbol.name.length()),changes);
            if(symbol.kind==Kind.VIEW||symbol.kind==Kind.COMPONENT)renameEvents(staged,symbol,newName,changes);
            collectWarnings(staged,symbol,view,warnings);
            // No project writers, AI requests, reflection-based raw-code rewrites or file renames are called.
            return new ProjectRenamePlan(model,catalogBaseline,symbol,newName,before,staged,changes,warnings);
        }
    }
    public Undo apply(eC model,hC files,boolean acknowledgeManualReview){return apply(model,files,acknowledgeManualReview,()->{});}
    Undo apply(eC model,hC files,boolean acknowledgeManualReview,Runnable publicationCheck){
        synchronized(model){
            if(used)throw fail("This rename preview has already been used");
            requireCurrent(model,files,before);
            if(!acknowledgeManualReview)throw fail("Acknowledge the manual-review limitations before applying");
            State original=State.reference(model),replacement=decode(after); // allocate everything before publication
            try {replacement.install(model);publicationCheck.run();}
            catch(RuntimeException error){original.install(model);throw error;}
            used=true;return new Undo(this);
        }
    }
    public static final class Undo {
        private final ProjectRenamePlan plan;private boolean used;
        private Undo(ProjectRenamePlan plan){this.plan=plan;}
        public void restore(eC model,hC files){
            synchronized(model){
                if(used)throw fail("This rename has already been undone");plan.requireCurrent(model,files,plan.after);State original=decode(plan.before);original.install(model);used=true;
            }
        }
    }
    private void requireCurrent(eC model,hC files,String expected){
        if(model!=owner||files==null||!project.equals(model.a)||!project.equals(files.e)||!catalog.equals(catalog(files))||!same(expected,encode(State.reference(model))))
            throw fail("The project changed after preview. Preview again; nothing was changed");
    }
    private static void renameDeclaration(State state,ProjectFileBean file,Symbol s,String name,ViewLocation view,String physicalNew,List<Change> changes){
        int matches=0;
        if(s.kind==Kind.VARIABLE||s.kind==Kind.LIST){
            var declarations=(s.kind==Kind.VARIABLE?state.variables:state.lists).get(s.screen);
            if(declarations!=null)for(int i=0;i<declarations.size();i++){
                Pair<Integer,String> p=declarations.get(i);String old=p.first==6&&s.kind==Kind.VARIABLE?CustomVariableUtil.getVariableName(p.second):p.second;
                if(s.name.equals(old)){declarations.set(i,new Pair<>(p.first,p.first==6&&s.kind==Kind.VARIABLE?renameCustom(p.second,s.name,name):name));matches++;}
            }
        }else if(s.kind==Kind.MORE_BLOCK){
            var declarations=state.more.get(s.screen);if(declarations!=null)for(int i=0;i<declarations.size();i++){
                Pair<String,String> p=declarations.get(i);if(ProjectUsageIndex.calledName(p.first).equals(s.name)){
                    declarations.set(i,new Pair<>(renameHead(p.first,s.name,name),renameHead(p.second,s.name,name)));matches++;
                }
            }
        }else if(s.kind==Kind.COMPONENT){
            var declarations=state.components.get(s.screen);if(declarations!=null)for(ComponentBean c:declarations)if(s.name.equals(c.componentId)){c.componentId=name;matches++;}
        }else if(s.kind==Kind.VIEW){
            for(ViewBean candidate:state.views.get(view.xml))if(candidate.id.equals(view.physical)){
                candidate.id=physicalNew;if(Objects.equals(candidate.name,view.physical))candidate.name=physicalNew;
                if(Objects.equals(candidate.preId,view.physical))candidate.preId=physicalNew;matches++;
            }
            for(ViewBean child:state.views.get(view.xml)){
                if(Objects.equals(child.parent,view.physical)){child.parent=physicalNew;changes.add(new Change(view.xml+" / "+child.id+" / parent",view.physical,physicalNew));}
                if(Objects.equals(child.preParent,view.physical)){child.preParent=physicalNew;changes.add(new Change(view.xml+" / "+child.id+" / previous parent",view.physical,physicalNew));}
                renameAnchors(child,view.xml,view.physical,physicalNew,changes);
            }
            ViewBean fab=state.fabs==null?null:state.fabs.get(view.xml);if(fab!=null)renameAnchors(fab,view.xml,view.physical,physicalNew,changes);
        }
        if(matches!=1)throw fail("The declaration is missing or ambiguous; nothing was renamed");
        changes.add(0,new Change(s.screen+" / "+s.kind+" declaration",s.name,name));
    }
    private static final class ViewLocation {String xml,physical;boolean drawer;ViewLocation(String xml,String physical,boolean drawer){this.xml=xml;this.physical=physical;this.drawer=drawer;}}
    private static ViewLocation locateView(State state,ProjectFileBean file,Symbol s){
        if(s.name.equals("root")||s.name.equals("_fab"))throw fail("Synthetic root/FAB IDs cannot be renamed here");
        boolean main=hasView(state,file.getXmlName(),s.name),drawer=s.name.startsWith("_drawer_")&&hasView(state,"_drawer_"+file.getXmlName(),s.name.substring(8));
        if(main&&drawer)throw fail("The main and drawer view identities are ambiguous");
        if(drawer)return new ViewLocation("_drawer_"+file.getXmlName(),s.name.substring(8),true);
        if(main)return new ViewLocation(file.getXmlName(),s.name,false);
        throw fail("The view was removed; refresh the references");
    }
    private static boolean hasView(State state,String xml,String id){var views=state.views.get(xml);return views!=null&&views.stream().anyMatch(v->id.equals(v.id));}
    private static String drawerName(String name){if(!name.startsWith("_drawer_")||name.length()<=8)throw fail("Keep the _drawer_ prefix; change only the drawer view name");return name.substring(8);}
    private static void renameAnchors(ViewBean view,String xml,String old,String name,List<Change> changes){
        if(view.parentAttributes==null)return;
        for(var attr:view.parentAttributes.entrySet()){
            String key=attr.getKey().startsWith("android:")?attr.getKey().substring(8):attr.getKey(),value=attr.getValue();
            if(ANCHORS.contains(key)&&value!=null&&(value.equals(old)||value.equals("@id/"+old)||value.equals("@+id/"+old))){
                String next=value.substring(0,value.length()-old.length())+name;attr.setValue(next);changes.add(new Change(xml+" / "+view.id+" / "+attr.getKey(),value,next));
            }
        }
    }
    private static void renameEvents(State state,Symbol symbol,String name,List<Change> changes){
        var events=state.events.get(symbol.screen);if(events==null)return;Set<String> sourceKeys=new HashSet<>();
        for(EventBean event:events)if(!sourceKeys.add(event.targetId+"_"+event.eventName))throw fail("Duplicate or ambiguous event keys; repair before renaming");
        for(EventBean event:events)if(event.targetId.equals(symbol.name)){
            boolean type=symbol.kind==Kind.COMPONENT?event.eventType==EventBean.EVENT_TYPE_COMPONENT:
                    event.eventType==EventBean.EVENT_TYPE_VIEW||event.eventType==EventBean.EVENT_TYPE_DRAWER_VIEW;
            if(!type)throw fail("The event target kind is ambiguous; repair before renaming");
            String old=event.targetId+"_"+event.eventName,next=name+"_"+event.eventName;
            if(events.stream().anyMatch(e->(e.targetId+"_"+e.eventName).equals(next)))throw fail("The destination event already exists: "+next);
            moveGraph(state,symbol.screen,old,next,changes);event.targetId=name;changes.add(new Change(symbol.screen+" / registered event",old,next));
        }
    }
    private static void moveGraph(State state,String screen,String old,String name,List<Change> changes){
        var graphs=state.graphs.get(screen);if(graphs==null)return;
        if(graphs.containsKey(name))throw fail("The destination Logic graph already exists: "+name);
        if(graphs.containsKey(old)){var body=graphs.remove(old);graphs.put(name,body);changes.add(new Change(screen+" / Logic key",old,name));}
    }
    private static BlockBean findBlock(State state,Reference ref){
        var graphs=state.graphs.get(ref.screen);var blocks=graphs==null?null:graphs.get(ref.eventKey);BlockBean found=null;
        if(blocks!=null)for(BlockBean b:blocks)if(ref.blockId.equals(b.id)){if(found!=null)throw fail("Duplicate referenced block ID");found=b;}
        if(found==null)throw fail("The referenced block disappeared");return found;
    }
    private static String renameHead(String spec,String old,String name){
        if(spec==null)throw fail("Invalid MoreBlock spec");Matcher head=Pattern.compile("^\\s*"+Pattern.quote(old)+"(?=\\s|\\[|$)").matcher(spec);
        if(!head.find())throw fail("The MoreBlock name/spec disagree; repair before renaming");
        int start=head.end()-old.length();return spec.substring(0,start)+name+spec.substring(head.end());
    }
    private static String renameCustom(String stored,String old,String name){
        KotlinPropertyDeclaration property=KotlinPropertyDeclaration.parse(stored);
        if(property!=null){
            Matcher head=Pattern.compile("^(?:(?:private|public|protected|internal|lateinit|const|final)\\s+)*(?:val|var)\\s+("+Pattern.quote(old)+")\\b").matcher(property.source);
            if(!head.find())throw fail("This Kotlin property declaration requires manual renaming");
            String next=property.source.substring(0,head.start(1))+name+property.source.substring(head.end(1));KotlinPropertyDeclaration parsed=KotlinPropertyDeclaration.parse(next);
            if(parsed==null||!parsed.name.equals(name))throw fail("Unsupported Kotlin property declaration");return parsed.storageValue();
        }
        String text=stored.endsWith(";")?stored.substring(0,stored.length()-1):stored;
        Matcher field=CustomVariableUtil.PATTERN_CUSTOM_VARIABLE.matcher(text);
        if(!field.matches()||!Objects.equals(field.group(4),old))throw fail("This custom Variable declaration requires manual renaming");
        String next=stored.substring(0,field.start(4))+name+stored.substring(field.end(4));
        if(!name.equals(CustomVariableUtil.getVariableName(next)))throw fail("Cannot validate the custom Variable name");return next;
    }
    private static void checkArguments(State state,String screen,String name){
        var declarations=state.more.get(screen);if(declarations==null)return;
        for(var m:declarations)if(m.second!=null)for(String token:ProjectUsageIndex.parameters(m.second,10000)){
            int dot=token.lastIndexOf('.');if(dot>0){String arg=token.substring(dot+1);if(name.equals(arg)||name.equals("_"+arg))throw fail("The new name conflicts with a MoreBlock argument: "+arg);}
        }
    }
    private static void collectWarnings(State state,Symbol symbol,ViewLocation view,List<String> warnings){
        for(var variables:state.variables.entrySet())for(var p:variables.getValue())if(p.first==6){KotlinPropertyDeclaration property=KotlinPropertyDeclaration.parse(p.second);if(mentions(property==null?p.second:property.source,symbol.name))warnings.add(variables.getKey()+": custom Variable source may still mention the old name");}
        for(var layout:state.views.entrySet())for(ViewBean v:layout.getValue()){
            if(mentions(v.inject,symbol.name)||mentions(v.convert,symbol.name))warnings.add(layout.getKey()+" / "+v.id+": injected source left unchanged");
            if(view!=null&&layout.getKey().equals(view.xml)&&v.parentAttributes!=null)for(var a:v.parentAttributes.entrySet())if(mentions(a.getValue(),view.physical))warnings.add(layout.getKey()+" / "+v.id+": unrecognized parent attribute left unchanged: "+a.getKey());
        }
    }
    private static boolean mentions(String text,String name){return text!=null&&Pattern.compile("(?<![A-Za-z0-9_$])"+Pattern.quote(name)+"(?![A-Za-z0-9_$])").matcher(text).find();}
    private static String location(Reference r){return r.screen+" / "+r.eventKey+" / #"+r.blockId;}
    private static String catalog(hC files){return encode(ProjectUsageCapture.files(files));}
    private static boolean same(String a,String b){return JsonParser.parseString(a).equals(JsonParser.parseString(b));}
    private static State decode(String json){return JSON.fromJson(json,State.class);}
    private static String encode(Object value){
        StringWriter out=new StringWriter();Writer bounded=new Writer(){int chars;private void count(int n)throws IOException{if(n>MAX_STATE_CHARS-chars)throw new IOException("The project exceeds the rename preview budget");chars+=n;}
            public void write(char[] chars,int off,int len)throws IOException{count(len);out.write(chars,off,len);}public void write(String value,int off,int len)throws IOException{count(len);out.write(value,off,len);}public void flush(){}public void close(){}};
        try{JSON.toJson(value,bounded);return out.toString();}catch(RuntimeException error){throw fail("Cannot create a complete rename snapshot: "+error.getMessage());}
    }
    private static IllegalStateException fail(String message){return new IllegalStateException(message);}
}
