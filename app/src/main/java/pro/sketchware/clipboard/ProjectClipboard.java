package pro.sketchware.clipboard;

import a.a.a.eC;
import com.besome.sketch.beans.*;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import pro.sketchware.importer.ImportReviewModel;
import pro.sketchware.importer.ImportReviewModel.Item;

/** App-private, workspace + project-scoped clipboard history. Copy/delete/clear never change project data. */
public final class ProjectClipboard {
    private static final Gson BEANS=new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
    public static final Gson JSON=new GsonBuilder()
            .registerTypeAdapter(BlockBean.class,adapter(BlockBean.class))
            .registerTypeAdapter(ViewBean.class,adapter(ViewBean.class))
            .registerTypeAdapter(EventBean.class,adapter(EventBean.class))
            .registerTypeAdapter(ComponentBean.class,adapter(ComponentBean.class)).create();
    private static final Map<String,Object> LOCKS=new HashMap<>();
    private final File file;private final String project,workspace;private final Object lock;
    private static <T> Object adapter(Class<T> type) {
        class Codec implements JsonSerializer<T>,JsonDeserializer<T> {
            @Override public JsonElement serialize(T value,java.lang.reflect.Type ignored,JsonSerializationContext context){return BEANS.toJsonTree(value,type);}
            @Override public T deserialize(JsonElement value,java.lang.reflect.Type ignored,JsonDeserializationContext context){return BEANS.fromJson(value,type);}
        }
        return new Codec();
    }
    public static final class Entry {
        public String id=UUID.randomUUID().toString(),kind,title,sourceJava,sourceXml,sourceId,sourceEvent,sourceSpec;
        public long copiedAt=System.currentTimeMillis();
        public int sourceEventType=-1,sourceTargetType=-1;
        public Item member;
        public ArrayList<BlockBean> blocks=new ArrayList<>();
        public List<Item> inventory=new ArrayList<>();
        public ArrayList<ViewBean> views=new ArrayList<>(),sourceViews=new ArrayList<>();
        public Map<String,String> resources=new LinkedHashMap<>();
        public String detail() {
            StringBuilder out=new StringBuilder(kind+" · "+title+"\n"+sourceJava+" / "+sourceXml);
            for(BlockBean b:blocks)out.append('\n').append(b.opCode).append(" · ").append(b.spec).append(' ').append(b.parameters);
            for(ViewBean v:views)out.append('\n').append(v.id).append(" → ").append(v.parent);
            return out.toString();
        }
    }
    private static final class History {
        int version=1;String project,workspace;List<Entry> entries=new ArrayList<>();
    }
    public ProjectClipboard(File privateDirectory,String workspace,String project)throws IOException {
        if(workspace==null||project==null||project.isEmpty())throw new IOException("Invalid clipboard scope");
        this.project=project;this.workspace=new File(workspace).getCanonicalPath();
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest((this.workspace+"\n"+project).getBytes(StandardCharsets.UTF_8));
            StringBuilder key=new StringBuilder();for(byte b:digest)key.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
            file=new File(privateDirectory,"project-clipboard/"+key+".json");
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IOException(impossible);}
        synchronized(LOCKS){lock=LOCKS.computeIfAbsent(file.getAbsolutePath(),k->new Object());}
    }
    public List<Entry> entries()throws IOException {synchronized(lock){return read().entries;}}
    public void add(Entry entry)throws IOException {
        validate(entry);
        synchronized(lock){History history=read();
            if(history.entries.stream().anyMatch(e->e.id.equals(entry.id)))throw new IOException("Clipboard item already exists");
            history.entries.add(0,JSON.fromJson(JSON.toJson(entry),Entry.class));write(history);}
    }
    public void remove(String id)throws IOException {synchronized(lock){History history=read();history.entries.removeIf(e->e.id.equals(id));write(history);}}
    public void clear()throws IOException {synchronized(lock){History history=new History();history.project=project;history.workspace=workspace;write(history);}}
    private History read()throws IOException {
        if(!file.exists()){History h=new History();h.project=project;h.workspace=workspace;return h;}
        try {
            History h=JSON.fromJson(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8),History.class);
            if(h==null||h.version!=1||!project.equals(h.project)||!workspace.equals(h.workspace)||h.entries==null)
                throw new IOException("Clipboard scope or format mismatch; existing history was kept");
            Set<String> ids=new HashSet<>();for(Entry entry:h.entries){validate(entry);if(!ids.add(entry.id))throw new IOException("Duplicate clipboard entry");}
            return h;
        }catch(RuntimeException error){throw new IOException("Clipboard cannot be read; existing history was kept",error);}
    }
    private void write(History history)throws IOException {
        Files.createDirectories(file.getParentFile().toPath());Path temp=Files.createTempFile(file.getParentFile().toPath(),"clipboard-", ".tmp");
        try {
            try(FileOutputStream out=new FileOutputStream(temp.toFile())){out.write(JSON.toJson(history).getBytes(StandardCharsets.UTF_8));out.getFD().sync();}
            try{Files.move(temp,file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException ignored){Files.move(temp,file.toPath(),StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(temp);}
    }
    public static void validate(Entry entry) {
        if(entry==null||entry.id==null||entry.title==null||entry.kind==null||!Set.of("BLOCKS","EVENT","MORE_BLOCK","XML").contains(entry.kind)
                ||entry.blocks==null||entry.views==null||entry.inventory==null||entry.sourceViews==null||entry.resources==null)
            throw new IllegalArgumentException("Invalid clipboard entry");
        ClipboardGraphs.validate(entry.blocks);
        if(entry.blocks.stream().anyMatch(b->b.parameters.stream().anyMatch(p->p!=null&&p.startsWith("@")&&!p.matches("@[0-9]+"))))
            throw new IllegalArgumentException("Invalid reporter reference");
        if((entry.kind.equals("EVENT")||entry.kind.equals("MORE_BLOCK"))&&entry.member==null)throw new IllegalArgumentException("Missing copied member");
        if(entry.kind.equals("BLOCKS")&&entry.blocks.isEmpty())throw new IllegalArgumentException("No blocks selected");
        if(entry.kind.equals("XML")&&entry.views.isEmpty())throw new IllegalArgumentException("No design elements selected");
    }
    public static Entry blocks(eC model,ProjectFileBean file,String id,String event,List<BlockBean> blocks) {
        Entry entry=base(model,file);entry.kind="BLOCKS";entry.title=id+" · "+event;entry.sourceId=id;entry.sourceEvent=event;
        entry.blocks=ClipboardGraphs.copy(blocks);context(model,file,entry,id,event);validate(entry);return entry;
    }
    public static Entry member(eC model,ProjectFileBean file,EventBean event) {
        Entry entry=base(model,file);entry.sourceId=event.targetId;entry.sourceEvent=event.eventName;
        entry.sourceEventType=event.eventType;entry.sourceTargetType=event.targetType;
        String key=event.targetId+"_"+event.eventName;
        String wanted=event.eventName.equals("moreBlock")?"MoreBlock:"+ImportReviewModel.baseName(event.targetId):
                key.equals("onCreate_initializeLogic")?"Initialize:"+key:"Event:"+key;
        entry.member=entry.inventory.stream().filter(i->i.id.equals(wanted)).findFirst().orElseThrow(()->new IllegalArgumentException("Member no longer exists"));
        entry.kind=event.eventName.equals("moreBlock")?"MORE_BLOCK":"EVENT";entry.title=event.targetId+" · "+event.eventName;
        entry.blocks=ClipboardGraphs.copy(entry.member.blocks);context(model,file,entry,event.targetId,event.eventName);validate(entry);return entry;
    }
    private static void context(eC model,ProjectFileBean file,Entry entry,String id,String event) {
        if(event.equals("moreBlock"))entry.sourceSpec=model.b(file.getJavaName(),id);
        else if(event.equals("initializeLogic")){entry.sourceEventType=EventBean.EVENT_TYPE_ACTIVITY;entry.sourceTargetType=-1;}
        else for(Item item:entry.inventory)if(item.event!=null&&item.event.targetId.equals(id)&&item.event.eventName.equals(event)){
            entry.sourceEventType=item.event.eventType;entry.sourceTargetType=item.event.targetType;break;
        }
    }
    public static Entry xml(eC model,ProjectFileBean file,String selected) {
        Entry entry=base(model,file);entry.kind="XML";entry.title=selected==null?file.getXmlName():selected;
        Set<String> include=new LinkedHashSet<>();
        if(selected==null)for(ViewBean v:entry.sourceViews)include.add(v.id);else include.add(selected);
        boolean changed;do{changed=false;for(ViewBean v:entry.sourceViews)if(include.contains(v.parent))changed|=include.add(v.id);}while(changed);
        for(ViewBean v:entry.sourceViews)if(include.contains(v.id))entry.views.add(cloneView(v));
        validate(entry);return entry;
    }
    private static Entry base(eC model,ProjectFileBean file) {
        Entry entry=new Entry();entry.sourceJava=file.getJavaName();entry.sourceXml=file.getXmlName();
        entry.inventory=ImportReviewModel.capture(model,file.getJavaName());
        var views=model.c.get(file.getXmlName());if(views!=null)for(ViewBean view:views)entry.sourceViews.add(cloneView(view));
        return entry;
    }
    public static ViewBean cloneView(ViewBean view){return BEANS.fromJson(BEANS.toJson(view),ViewBean.class);}
}
