package pro.sketchware.refactor;

import a.a.a.eC;
import a.a.a.hC;
import com.besome.sketch.beans.*;
import java.util.*;
import pro.sketchware.refactor.ProjectUsageIndex.*;
import pro.sketchware.utility.CustomVariableUtil;

/** Call on the editor's UI thread. Copies primitive values only; never invokes jC loaders or model writers. */
public final class ProjectUsageCapture {
    private ProjectUsageCapture() { }
    public static Snapshot capture(eC model,hC catalog){
        if(model==null||catalog==null||!Objects.equals(model.a,catalog.e))throw new IllegalArgumentException("Open the project again before indexing");
        Snapshot snapshot=new Snapshot();Set<String> screens=new HashSet<>();int count=0;long chars=0;
        for(ProjectFileBean file:files(catalog)){
            String java=screenKey(file);if(!screens.add(java))continue;snapshot.screen(java);
            var views=model.c.get(file.getXmlName());if(views!=null)for(ViewBean v:views)if(v!=null&&v.id!=null&&!v.id.equals("root"))snapshot.symbol(java,Kind.VIEW,v.id);
            // Custom Views have no standalone Java name or Logic graph. Use a unique layout namespace,
            // never the empty string shared by all custom layouts (and unknown view bindings).
            if(file.getJavaName().isEmpty())continue;
            var variables=model.e.get(java);
            if(variables!=null)for(var v:variables){
                if(v==null||v.second==null||v.first==null||v.first==9)continue;
                snapshot.symbol(java,Kind.VARIABLE,v.first==6?CustomVariableUtil.getVariableName(v.second):v.second);
            }
            var lists=model.f.get(java);if(lists!=null)for(var l:lists)if(l!=null)snapshot.symbol(java,Kind.LIST,l.second);
            var components=model.h.get(java);if(components!=null)for(ComponentBean c:components)if(c!=null)snapshot.symbol(java,Kind.COMPONENT,c.componentId);
            var drawer=model.c.get("_drawer_"+file.getXmlName());if(drawer!=null)for(ViewBean v:drawer)if(v!=null&&v.id!=null&&!v.id.equals("root"))snapshot.symbol(java,Kind.VIEW,"_drawer_"+v.id);
            Map<String,String[]> routes=new HashMap<>();routes.put("onCreate_initializeLogic",new String[]{"onCreate","initializeLogic"});
            var events=model.i.get(java);if(events!=null&&events.size()>ProjectUsageIndex.MAX_GRAPHS)throw tooLarge();
            if(events!=null)for(EventBean e:events)if(e!=null&&e.targetId!=null&&e.eventName!=null)
                route(routes,e.targetId+"_"+e.eventName,new String[]{e.targetId,e.eventName});
            var more=model.g.get(java);if(more!=null)for(var m:more)if(m!=null&&m.first!=null){
                snapshot.moreBlock(java,m.first);route(routes,m.first+"_moreBlock",new String[]{m.first,"moreBlock"});
            }
            Map<String,ArrayList<BlockBean>> graphs=model.d.get(java);if(graphs==null)graphs=Collections.emptyMap();
            if(graphs.size()>ProjectUsageIndex.MAX_GRAPHS)throw tooLarge();
            Set<String> keys=new TreeSet<>(routes.keySet());keys.addAll(graphs.keySet());
            for(String key:keys){
                List<Block> blocks=new ArrayList<>();var source=graphs.get(key);
                if(source!=null)for(BlockBean b:source){
                    if(b==null)throw new IllegalArgumentException("Invalid null block in "+java+" / "+key);
                    if(++count>ProjectUsageIndex.MAX_BLOCKS)throw tooLarge();
                    chars+=length(b.id)+length(b.spec)+length(b.opCode);
                    if(b.parameters!=null)for(String p:b.parameters)chars+=length(p);
                    if(chars>ProjectUsageIndex.MAX_CHARS)throw tooLarge();
                    blocks.add(new Block(b.id,b.opCode,b.spec,b.parameters));
                }
                String[] route=routes.get(key);
                snapshot.graph(new Graph(java,key,route==null?"":route[0],route==null?"":route[1],route!=null,blocks,
                        route==null?"":viewScreen(model,catalog,file,route[0],route[1])));
            }
        }
        return snapshot;
    }
    public static List<ProjectFileBean> files(hC catalog){
        var activities=catalog.b();var layouts=catalog.c();
        if((activities==null?0:activities.size())+(long)(layouts==null?0:layouts.size())>2000)throw tooLarge();
        List<ProjectFileBean> files=new ArrayList<>();if(activities!=null)files.addAll(activities);if(layouts!=null)files.addAll(layouts);return files;
    }
    /** Revalidate the exact call site before jumping; never opens a guessed event or a reused block ID. */
    public static ProjectFileBean resolve(Reference ref,eC model,hC catalog){
        if(!ref.navigable||model==null||catalog==null||!Objects.equals(model.a,catalog.e))throw new IllegalArgumentException("Refresh the project references before opening this location");
        ProjectFileBean file=null;for(ProjectFileBean candidate:files(catalog))if(screenKey(candidate).equals(ref.screen)){file=candidate;break;}
        if(file==null)throw new IllegalArgumentException("The source screen no longer exists");
        boolean registered=ref.target.equals("onCreate")&&ref.event.equals("initializeLogic")&&ref.eventKey.equals("onCreate_initializeLogic");
        if(ref.event.equals("moreBlock")){
            var more=model.g.get(ref.screen);if(more!=null)for(var m:more)if(m.first.equals(ref.target)&&ref.eventKey.equals(m.first+"_moreBlock"))registered=true;
        }else{
            var events=model.i.get(ref.screen);if(events!=null)for(EventBean e:events)if(e.targetId.equals(ref.target)&&e.eventName.equals(ref.event)&&ref.eventKey.equals(e.targetId+"_"+e.eventName))registered=true;
        }
        if(!registered)throw new IllegalArgumentException("The source event changed; refresh the references");
        if(!Objects.equals(ref.viewScreen,viewScreen(model,catalog,file,ref.target,ref.event)))throw new IllegalArgumentException("The Custom View binding changed; refresh the references");
        if(ref.expected!=null){
            var graphs=model.d.get(ref.screen);List<BlockBean> blocks=graphs==null?null:graphs.get(ref.eventKey);BlockBean found=null;
            if(blocks!=null)for(BlockBean block:blocks)if(block!=null&&Objects.equals(block.id,ref.blockId)){
                if(found!=null)throw new IllegalArgumentException("Duplicate block ID; the location cannot be highlighted safely");found=block;
            }
            Block expected=ref.expected;
            if(found==null||!Objects.equals(expected.id,found.id)||!Objects.equals(expected.opcode,found.opCode==null?"":found.opCode)
                    ||!Objects.equals(expected.spec,found.spec==null?"":found.spec)||!Objects.equals(expected.parameters,found.parameters==null?Collections.emptyList():found.parameters))
                throw new IllegalArgumentException("The source block changed; refresh the references");
        }
        return file;
    }
    public static String screenKey(ProjectFileBean file){String java=file.getJavaName();return java.isEmpty()?"layout:"+file.getXmlName():java;}
    private static void route(Map<String,String[]> routes,String key,String[] value){
        if(routes.containsKey(key)&&!Arrays.equals(routes.get(key),value))routes.put(key,null);
        else if(!routes.containsKey(key))routes.put(key,value);
    }
    private static String viewScreen(eC model,hC catalog,ProjectFileBean screen,String target,String event){
        if(!event.equals("onBindCustomView"))return screenKey(screen);
        boolean drawer=target.startsWith("_drawer_");String id=drawer?target.substring(8):target;
        var views=model.c.get((drawer?"_drawer_":"")+screen.getXmlName());
        if(views!=null)for(ViewBean view:views)if(view!=null&&Objects.equals(id,view.id)&&view.customView!=null){
            String xml=ProjectFileBean.getXmlName(view.customView);
            for(ProjectFileBean file:files(catalog))if(file.getXmlName().equals(xml))return screenKey(file);
        }
        // Unknown binding: do not count a same-named main-layout child as a confirmed reference.
        return "";
    }
    private static int length(String text){return text==null?0:text.length();}
    private static IllegalArgumentException tooLarge(){return new IllegalArgumentException("Project exceeds the complete usage snapshot budget; no partial results were returned");}
}
