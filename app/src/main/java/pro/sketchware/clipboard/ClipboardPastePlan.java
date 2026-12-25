package pro.sketchware.clipboard;

import a.a.a.ActivityClassDeclaration;
import a.a.a.eC;
import com.besome.sketch.beans.*;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.*;
import pro.sketchware.importer.ImportReviewModel;
import pro.sketchware.importer.ImportReviewModel.Item;

/** Read-only preflight. Missing symbols/type conflicts never silently overwrite an existing member. */
public final class ClipboardPastePlan {
    public final List<String> review=new ArrayList<>(),warnings=new ArrayList<>();
    public final ArrayList<BlockBean> blocks=new ArrayList<>();
    public final ArrayList<ViewBean> views=new ArrayList<>();
    private final List<Item> additions=new ArrayList<>();
    private final eC model;private final ProjectFileBean file;private final String before;
    private final ProjectClipboard.Entry entry;private final Predicate<String> resourceExists;
    private final Set<String> requiredResources=new LinkedHashSet<>();
    private static final Pattern WORD=Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Pattern XML_ID=Pattern.compile("@\\+?id/([A-Za-z_][A-Za-z0-9_]*)");
    private ClipboardPastePlan(eC model,ProjectFileBean file,ProjectClipboard.Entry entry,Predicate<String> resources) {
        this.model=model;this.file=file;this.entry=entry;resourceExists=resources;before=snapshot(model,file);
    }
    public static ClipboardPastePlan prepare(eC model,ProjectFileBean target,ProjectClipboard.Entry original,
            String openId,String openEvent,String destination,boolean asBlocks,Predicate<String> resources) {
        ProjectClipboard.validate(original);
        ProjectClipboard.Entry entry=ProjectClipboard.JSON.fromJson(ProjectClipboard.JSON.toJson(original),ProjectClipboard.Entry.class);
        ClipboardPastePlan plan=new ClipboardPastePlan(model,target,entry,resources);
        if(entry.kind.equals("XML")) {plan.xml(destination);plan.resources(ProjectClipboard.JSON.toJson(plan.views));return plan;}
        List<Item> source=ImportReviewModel.cloneItems(entry.inventory);
        Item primary=entry.member==null?null:ImportReviewModel.cloneItems(List.of(entry.member)).get(0);
        ArrayList<BlockBean> payload=ClipboardGraphs.copy(entry.blocks);
        if(asBlocks||entry.kind.equals("BLOCKS")) {
            if(openEvent==null)throw new IllegalArgumentException("Open a Logic event to paste blocks");
            if(entry.sourceEventType==EventBean.EVENT_TYPE_DRAWER_VIEW
                    &&(!Objects.equals(entry.sourceJava,target.getJavaName())||!Objects.equals(entry.sourceId,openId)||!Objects.equals(entry.sourceEvent,openEvent)))
                throw new IllegalArgumentException("Drawer blocks require their original drawer event; references are not guessed across drawers");
            plan.arguments(payload,openId,openEvent);
            if(ActivityClassDeclaration.isHeader(openEvent))ActivityClassDeclaration.validateBlocks(payload);
            plan.blocks.addAll(ClipboardGraphs.renumber(payload,0));
            plan.review.add("Blocks → "+openId+" · "+openEvent+" ("+payload.size()+")");
        } else if(entry.kind.equals("MORE_BLOCK")) {
            String old=ImportReviewModel.baseName(primary.name),name=destination==null||destination.isBlank()?old:destination.trim();
            if(!name.matches("[A-Za-z_][A-Za-z0-9_]*")||Arrays.asList(a.a.a.uq.b).contains(name)||Set.of("fun","val","var","when","object","in","is","as","typealias").contains(name))throw new IllegalArgumentException("Invalid More Block name");
            if(!old.equals(name)) {
                rename(payload,old,name);for(Item i:source)rename(i.blocks,old,name);
                primary.name=name+primary.name.substring(old.length());primary.id="MoreBlock:"+name;
                if(primary.spec!=null)primary.spec=renameSpec(primary.spec,old,name);
                String oldId="MoreBlock:"+old;source.removeIf(i->i.id.equals(oldId));
                primary.blocks=payload;source.add(primary);
            }
            primary.blocks=ClipboardGraphs.renumber(payload,0);plan.additions.add(primary);
            plan.review.add(primary.label());
        } else {
            if(primary==null)throw new IllegalArgumentException("Missing Event");
            if(primary.event!=null) {
                EventBean event=primary.event;
                if(event.eventType==EventBean.EVENT_TYPE_VIEW||event.eventType==EventBean.EVENT_TYPE_DRAWER_VIEW||event.eventType==EventBean.EVENT_TYPE_COMPONENT) {
                    if(event.eventType==EventBean.EVENT_TYPE_DRAWER_VIEW)throw new IllegalArgumentException("Drawer events require their drawer context; paste their blocks into an opened drawer event");
                    String newId=destination==null||destination.isBlank()?event.targetId:destination.trim();
                    if(!newId.matches("[A-Za-z_][A-Za-z0-9_]*"))throw new IllegalArgumentException("Invalid event target");
                    if(!newId.equals(event.targetId))retarget(payload,event.targetId,newId);
                    event.targetId=newId;primary.name=newId+"_"+event.eventName;primary.id="Event:"+primary.name;
                    if(event.eventType==EventBean.EVENT_TYPE_VIEW) {
                        ViewBean view=findView(model.c.get(target.getXmlName()),newId);
                        if(view==null||view.type!=event.targetType)throw new IllegalArgumentException("Create a matching target view first: "+newId);
                    } else {
                        var components=model.h.get(target.getJavaName());
                        if(components==null||components.stream().noneMatch(c->c.componentId.equals(newId)&&c.type==event.targetType))
                            throw new IllegalArgumentException("Create a matching target component first: "+newId);
                    }
                }
                if(ActivityClassDeclaration.isHeader(event.eventName))ActivityClassDeclaration.validateBlocks(payload);
            }
            primary.blocks=ClipboardGraphs.renumber(payload,0);plan.additions.add(primary);plan.review.add(primary.label());
        }
        // Walk referenced source members to a fixed point (includes mutually recursive More Blocks).
        Map<String,Item> required=new LinkedHashMap<>();for(Item i:plan.additions)required.put(i.id,i);
        Set<String> tokens=tokens(payload);for(Item i:source)if(i.kind.equals("Import"))required.putIfAbsent(i.id,i);
        boolean changed;
        do {
            changed=false;
            for(Item item:source)if(Set.of("Variable","List","Component","MoreBlock").contains(item.kind)
                    && !required.containsKey(item.id) && refers(tokens,item)) {
                required.put(item.id,item);tokens.addAll(tokens(item.blocks));tokens.addAll(tokens(item.detail()));if(item.component!=null)tokens.addAll(tokens(ProjectClipboard.JSON.toJson(item.component)));changed=true;
            }
        }while(changed);
        Set<String> primaryIds=new HashSet<>();for(Item i:plan.additions)primaryIds.add(i.id);
        plan.additions.clear();Map<String,Item> current=ImportReviewModel.index(ImportReviewModel.capture(model,target.getJavaName()));
        for(Item item:required.values()) {
            Item existing=current.get(item.id);
            if(existing!=null) {
                if(primaryIds.contains(item.id)) {
                    if(Set.of("Initialize","Event").contains(item.kind)&&existing.blocks.isEmpty()&&!item.blocks.isEmpty()) {
                        plan.additions.add(item);plan.review.add("Fill existing empty event (no blocks to replace): "+item.displayName());continue;
                    }
                    throw new IllegalArgumentException("Already exists: "+item.label()+". Rename the More Block, choose another event target, or open the event and paste as blocks.");
                }
                if(!compatible(existing,item))throw new IllegalArgumentException("Conflicting dependency: "+item.label()+". Existing data was kept.");
            } else {
                String name=item.displayName();
                for(Item local:current.values())if(Set.of("Variable","List","Component","MoreBlock").contains(local.kind)&&!local.kind.equals(item.kind)
                        &&ImportReviewModel.baseName(local.displayName()).equals(ImportReviewModel.baseName(name)))
                    throw new IllegalArgumentException("Name used by another member: "+name);
                if(findView(model.c.get(target.getXmlName()),ImportReviewModel.baseName(name))!=null&&Set.of("Variable","List","Component","MoreBlock").contains(item.kind))
                    throw new IllegalArgumentException("Name used by a view: "+name);
                ClipboardGraphs.validate(item.blocks);plan.additions.add(item);
                if(!primaryIds.contains(item.id))plan.review.add("+ "+item.label());
            }
        }
        Map<String,Item> available=new LinkedHashMap<>(current);available.putAll(required);
        ArrayList<BlockBean> allBlocks=ClipboardGraphs.copy(payload);
        for(Item dependency:required.values())allBlocks.addAll(dependency.blocks);
        for(BlockBean block:allBlocks)if("definedFunc".equals(block.opCode)) {
            String name=ImportReviewModel.baseName(block.spec.split(" ",2)[0]);
            if(!available.containsKey("MoreBlock:"+name))throw new IllegalArgumentException("Missing More Block: "+name);
        }
        for(ViewBean sourceView:entry.sourceViews)if(tokens.contains(sourceView.id)) {
            ViewBean local=findView(model.c.get(target.getXmlName()),sourceView.id);
            if(local==null||local.type!=sourceView.type)throw new IllegalArgumentException("Missing/different view: "+sourceView.id+". Paste its XML or create it first.");
        }
        for(Item item:required.values()) {
            if(item.kind.equals("Variable")&&item.type==6)plan.warnings.add("Custom variable declaration: "+item.displayName());
        }
        for(BlockBean b:allBlocks)if("addSourceDirectly".equals(b.opCode)){
            plan.warnings.add("Raw source is retained unchanged. Review local names, helper files, custom blocks and library requirements.");break;
        }
        StringBuilder text=new StringBuilder(ProjectClipboard.JSON.toJson(payload));for(Item i:required.values())text.append(ProjectClipboard.JSON.toJson(i)).append(i.detail());
        plan.warnings.add("Review custom blocks, libraries, helper source files and any event-specific context; these are not copied by the clipboard.");
        plan.resources(text.toString());return plan;
    }
    private static boolean compatible(Item a,Item b) {
        // Variables reuse the destination's live value; declarations/types/signatures must still agree.
        return a.canonical().equals(b.canonical());
    }
    private static boolean refers(Set<String> tokens,Item item) {
        String name=ImportReviewModel.baseName(item.displayName());return tokens.contains(name)||(item.kind.equals("MoreBlock")&&tokens.contains("_"+name));
    }
    private void arguments(List<BlockBean> blocks,String id,String event) {
        if(blocks.stream().noneMatch(b->"getArg".equals(b.opCode)))return;
        if(!Objects.equals(entry.sourceEvent,event))throw new IllegalArgumentException("Event/More Block arguments require the same signature");
        if("moreBlock".equals(event)) {
            String target=model.b(file.getJavaName(),id);
            if(!signature(entry.sourceSpec).equals(signature(target)))throw new IllegalArgumentException("More Block argument signatures differ");
        } else {
            if(event==null)throw new IllegalArgumentException("Arguments require an opened event");
            if(entry.sourceTargetType>=0) {
                ViewBean view=findView(model.c.get(file.getXmlName()),id);
                boolean component=model.h.get(file.getJavaName())!=null&&model.h.get(file.getJavaName()).stream().anyMatch(c->c.componentId.equals(id)&&c.type==entry.sourceTargetType);
                if((view==null||view.type!=entry.sourceTargetType)&&!component)throw new IllegalArgumentException("Event argument target types differ");
            }
        }
    }
    private static String signature(String spec){return spec==null?"":spec.replaceFirst("^\\S+","");}
    private static void rename(List<BlockBean> blocks,String old,String name) {
        for(BlockBean b:blocks) {
            if("definedFunc".equals(b.opCode))b.spec=renameSpec(b.spec,old,name);
            if("addSourceDirectly".equals(b.opCode)&&b.parameters.stream().anyMatch(p->tokens(p).contains(old)||tokens(p).contains("_"+old)))
                throw new IllegalArgumentException("Raw source references the old More Block name; review/edit it before renaming");
        }
    }
    private static String renameSpec(String spec,String old,String name) {
        return spec.replaceFirst("^"+Pattern.quote(old)+"(?=\\s|\\[|$)",Matcher.quoteReplacement(name));
    }
    private static void retarget(List<BlockBean> blocks,String old,String name) {
        for(BlockBean b:blocks) {
            if("addSourceDirectly".equals(b.opCode)&&b.parameters.stream().anyMatch(p->tokens(p).contains(old)))
                throw new IllegalArgumentException("Raw source names the old target; paste its blocks and review the source manually");
            for(int i=0;i<b.parameters.size();i++)if(old.equals(b.parameters.get(i)))b.parameters.set(i,name);
        }
    }
    private void resources(String source) {
        Set<String> tokens=tokens(source);
        for(var item:entry.resources.entrySet())if(tokens.contains(item.getKey().substring(item.getKey().lastIndexOf('/')+1))) {
            if(!resourceExists.test(item.getValue()))throw new IllegalArgumentException("Missing project resource: "+item.getValue());
            requiredResources.add(item.getValue());
        }
    }
    public void apply(Runnable insertBlocks) {
        if(!before.equals(snapshot(model,file)))throw new IllegalStateException("The destination changed after review. Preview again; nothing was pasted.");
        for(String resource:requiredResources)if(!resourceExists.test(resource))throw new IllegalStateException("Resource changed after review: "+resource);
        State old=new State(model,file);
        try {
            var changes=ImportReviewModel.compare(additions,ImportReviewModel.capture(model,file.getJavaName()),List.of());
            Set<String> selected=new HashSet<>();for(Item i:additions)selected.add(i.id);
            ImportReviewModel.apply(model,file.getJavaName(),changes,selected);
            if(!views.isEmpty()) {
                ArrayList<ViewBean> updated=new ArrayList<>(model.c.getOrDefault(file.getXmlName(),new ArrayList<>()));
                for(ViewBean view:views)updated.add(ProjectClipboard.cloneView(view));model.c.put(file.getXmlName(),updated);
            }
            if(!blocks.isEmpty())insertBlocks.run();
        }catch(RuntimeException failed){old.restore(model,file);throw failed;}
    }
    private void xml(String destination) {
        List<ViewBean> existing=model.c.getOrDefault(file.getXmlName(),new ArrayList<>());
        String parent=destination==null||destination.isBlank()?"root":destination;
        ViewBean container=findView(existing,parent);
        if(!parent.equals("root")&&(container==null||!container(container.type)))throw new IllegalArgumentException("Choose a layout container, not a widget");
        Set<String> existingIds=new HashSet<>();for(ViewBean v:existing)existingIds.add(v.id);
        Set<String> used=new HashSet<>(existingIds);
        for(Item i:ImportReviewModel.capture(model,file.getJavaName()))used.add(ImportReviewModel.baseName(i.displayName()));
        Map<String,String> ids=new LinkedHashMap<>();Map<String,ViewBean> originals=new LinkedHashMap<>();
        for(ViewBean view:entry.views) {
            if(view.id==null||!view.id.matches("[A-Za-z][A-Za-z0-9_]*")||originals.put(view.id,view)!=null)throw new IllegalArgumentException("Invalid copied view ID");
            String name=view.id;for(int n=2;used.contains(name);n++)name=view.id+"_copy"+n;used.add(name);ids.put(view.id,name);
            if(!name.equals(view.id))review.add(view.id+" → "+name);
        }
        for(ViewBean v:entry.views)if(Set.of(2,12,38,39).contains(v.type)
                &&entry.views.stream().filter(child->v.id.equals(child.parent)).count()>1)
            throw new IllegalArgumentException("Copied container accepts only one direct child: "+v.id);
        List<ViewBean> pending=new ArrayList<>(entry.views);Set<String> done=new HashSet<>();int roots=0;
        for(ViewBean v:pending)if(!originals.containsKey(v.parent))roots++;
        if(parent.equals("root")&&used.contains("root"))throw new IllegalArgumentException("Invalid target root");
        if(container!=null&&Set.of(2,12,38,39).contains(container.type)) {
            long children=existing.stream().filter(v->parent.equals(v.parent)).count();
            if(children+roots>1)throw new IllegalArgumentException("This container accepts only one direct child");
        }
        int nextIndex=existing.stream().filter(v->parent.equals(v.parent)).mapToInt(v->v.index).max().orElse(-1)+1;
        pending.sort(Comparator.comparingInt(v->v.index));
        while(!pending.isEmpty()) {
            boolean progress=false;
            for(var iterator=pending.iterator();iterator.hasNext();) {
                ViewBean source=iterator.next();
                if(originals.containsKey(source.parent)&&!done.contains(source.parent))continue;
                ViewBean v=ProjectClipboard.cloneView(source);v.id=ids.get(v.id);v.preId="";v.preParent="";v.preIndex=-1;v.preParentType=-1;
                if(originals.containsKey(source.parent))v.parent=ids.get(source.parent);
                else {v.parent=parent;v.parentType=container==null?-1:container.type;v.index=nextIndex++;}
                if(originals.containsKey(source.parent)&&!container(originals.get(source.parent).type))throw new IllegalArgumentException("Copied view parent is not a layout");
                v.inject=xmlReferences(v.inject,ids,existingIds);
                if(v.parentAttributes!=null)for(var attribute:v.parentAttributes.entrySet()) {
                    String value=attribute.getValue();
                    if(attribute.getKey().substring(attribute.getKey().lastIndexOf(':')+1).startsWith("layout_")&&ids.containsKey(value))attribute.setValue(ids.get(value));
                    else {
                        String key=attribute.getKey().substring(attribute.getKey().lastIndexOf(':')+1);
                        if(Set.of("layout_above","layout_below","layout_toLeftOf","layout_toRightOf","layout_toStartOf","layout_toEndOf","layout_alignLeft","layout_alignRight","layout_alignStart","layout_alignEnd","layout_alignTop","layout_alignBottom","layout_alignBaseline","layout_anchor").contains(key)
                                &&value!=null&&value.matches("[A-Za-z][A-Za-z0-9_]*")&&!existingIds.contains(value))
                            throw new IllegalArgumentException("Missing layout ID reference: "+value);
                        attribute.setValue(xmlReferences(value,ids,existingIds));
                    }
                }
                views.add(v);done.add(source.id);iterator.remove();progress=true;
            }
            if(!progress)throw new IllegalArgumentException("Cyclic copied XML hierarchy");
        }
        review.add("XML → "+parent+" ("+views.size()+")");
        warnings.add("Design elements only: events are not copied automatically. Raw XML/custom widgets and shared project resources require review.");
    }
    private static String xmlReferences(String source,Map<String,String> ids,Set<String> available) {
        if(source==null)return null;Matcher matcher=XML_ID.matcher(source);StringBuffer out=new StringBuffer();
        while(matcher.find()) {
            String id=matcher.group(1);
            if(!ids.containsKey(id)&&!available.contains(id))throw new IllegalArgumentException("Missing XML ID reference: "+id);
            matcher.appendReplacement(out,Matcher.quoteReplacement(matcher.group().substring(0,matcher.group().lastIndexOf('/')+1)+ids.getOrDefault(id,id)));
        }
        matcher.appendTail(out);return out.toString();
    }
    public static boolean container(int type){return Set.of(0,1,2,12,36,37,38,39,40).contains(type);}
    private static ViewBean findView(List<ViewBean> views,String id){if(views!=null)for(ViewBean view:views)if(Objects.equals(view.id,id))return view;return null;}
    private static Set<String> tokens(List<BlockBean> blocks) {
        Set<String> out=new HashSet<>();for(BlockBean b:blocks){out.addAll(tokens(b.spec));for(String p:b.parameters)out.addAll(tokens(p));}return out;
    }
    private static Set<String> tokens(String source) {Set<String> out=new HashSet<>();if(source!=null){Matcher matcher=WORD.matcher(source);while(matcher.find())out.add(matcher.group());}return out;}
    private static String snapshot(eC model,ProjectFileBean file){return ProjectClipboard.JSON.toJson(new State(model,file));}
    private static final class State {
        Object variables,lists,more,components,events,graphs,views;
        boolean hadVariables,hadLists,hadMore,hadComponents,hadEvents,hadGraphs,hadViews;
        State(eC m,ProjectFileBean f){String j=f.getJavaName(),x=f.getXmlName();
            hadVariables=m.e.containsKey(j);hadLists=m.f.containsKey(j);hadMore=m.g.containsKey(j);hadComponents=m.h.containsKey(j);hadEvents=m.i.containsKey(j);hadGraphs=m.d.containsKey(j);hadViews=m.c.containsKey(x);
            variables=m.e.get(j);lists=m.f.get(j);more=m.g.get(j);components=m.h.get(j);events=m.i.get(j);graphs=m.d.get(j);views=m.c.get(x);
            // Snapshot bytes, not references: apply may update existing collections.
            variables=freeze(variables);lists=freeze(lists);more=freeze(more);components=freeze(components);events=freeze(events);graphs=freeze(graphs);views=freeze(views);
        }
        private static String freeze(Object value){return ProjectClipboard.JSON.toJson(value);}
        @SuppressWarnings({"unchecked","rawtypes"}) void restore(eC m,ProjectFileBean f){String j=f.getJavaName(),x=f.getXmlName();
            restore(m.e,j,hadVariables,(String)variables,new com.google.gson.reflect.TypeToken<ArrayList<android.util.Pair<Integer,String>>>(){}.getType());
            restore(m.f,j,hadLists,(String)lists,new com.google.gson.reflect.TypeToken<ArrayList<android.util.Pair<Integer,String>>>(){}.getType());
            restore(m.g,j,hadMore,(String)more,new com.google.gson.reflect.TypeToken<ArrayList<android.util.Pair<String,String>>>(){}.getType());
            restore(m.h,j,hadComponents,(String)components,new com.google.gson.reflect.TypeToken<ArrayList<ComponentBean>>(){}.getType());
            restore(m.i,j,hadEvents,(String)events,new com.google.gson.reflect.TypeToken<ArrayList<EventBean>>(){}.getType());
            restore(m.d,j,hadGraphs,(String)graphs,new com.google.gson.reflect.TypeToken<HashMap<String,ArrayList<BlockBean>>>(){}.getType());
            restore(m.c,x,hadViews,(String)views,new com.google.gson.reflect.TypeToken<ArrayList<ViewBean>>(){}.getType());
        }
        @SuppressWarnings({"unchecked","rawtypes"}) static void restore(Map map,String key,boolean existed,String json,java.lang.reflect.Type type){if(existed)map.put(key,ProjectClipboard.JSON.fromJson(json,type));else map.remove(key);}
    }
}
