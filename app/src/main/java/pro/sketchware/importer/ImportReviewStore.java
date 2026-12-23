package pro.sketchware.importer;

import a.a.a.eC;
import a.a.a.wq;
import com.besome.sketch.beans.ProjectFileBean;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static pro.sketchware.importer.ImportReviewModel.*;

/** Local project-owned baseline/report, atomic JSON writes and a pre-update recovery copy.
 * Full-project source updates intentionally update LOGIC + explicitly reviewed helper source files only;
 * Designer layouts/resources, project settings and the original Gradle tree are not overwritten. */
public final class ImportReviewStore {
    public static final class State {
        public int version=1;
        public Map<String,List<Item>> screens=new LinkedHashMap<>();
        public Map<String,String> sourceScreens=new LinkedHashMap<>();
        public Map<String,String> layoutRenames=new LinkedHashMap<>();
        public Map<String,List<Item>> reports=new LinkedHashMap<>();
        public Map<String,List<String>> warnings=new LinkedHashMap<>();
    }
    public static final class Screen {
        public final ProjectFileBean file;
        public final JavaLogicConverter.Result result;
        public final List<Item> incoming;
        public final List<Change> changes;
        public final String sourceClass;
        public Screen(ProjectFileBean file,JavaLogicConverter.Result r,String sourceClass,eC dm,State state,File root,Map<String,String> extraFiles)throws IOException {
            this.file=file;result=r;this.sourceClass=sourceClass;
            incoming=fromResult(r);
            for(var f:extraFiles.entrySet())incoming.add(sourceFile(f.getKey(),f.getValue()));
            String name=file.getJavaName();
            List<Item> base=state.screens.getOrDefault(name,Collections.emptyList());
            List<Item> current=capture(dm,name);current.addAll(readFiles(root,incoming,base));
            changes=compare(incoming,current,base);
        }
    }
    private final File root,history;
    private String diskState;
    public final State state;
    public ImportReviewStore(String sc)throws IOException{this(new File(wq.b(sc)));}
    public ImportReviewStore(File projectRoot)throws IOException{
        root=projectRoot;history=new File(root,"files/import-review/state-v1.json");
        if(history.isFile()){
            try{state=JSON.fromJson(read(history),State.class);
                if(state==null||state.version!=1||state.screens==null||state.sourceScreens==null||state.layoutRenames==null||state.reports==null||state.warnings==null)throw new IOException("Unsupported/corrupt import history; restore its backup before updating");
            }catch(RuntimeException bad){throw new IOException("Invalid import history; no update was applied",bad);}
        }else state=new State();
        diskState=history.isFile()?read(history):null;
    }
    public Screen screen(ProjectFileBean f,JavaLogicConverter.Result r,String original,eC dm,Map<String,String> extras)throws IOException{return new Screen(f,r,original,dm,state,root,extras);}
    public void recordInitial(String screen,String sourceClass,JavaLogicConverter.Result r,eC dm)throws IOException{
        List<Item> imported=fromResult(r),current=capture(dm,screen),owned=new ArrayList<>();var map=index(current);
        for(Item i:imported)if(map.containsKey(i.id)&&i.canonical().equals(map.get(i.id).canonical()))owned.add(i);
        state.screens.put(screen,owned);state.reports.put(screen,imported);state.warnings.put(screen,new ArrayList<>(r.warnings));
        if(sourceClass!=null)state.sourceScreens.put(sourceClass,screen);save();
    }
    /** The caller cannot update an unknown screen, and every selected change is revalidated immediately
     * before commit. Backup contains model, history and all touched helper files. */
    public File commit(eC dm,List<Screen> screens,Map<String,Set<String>> selected,boolean persistModel)throws IOException{
        String currentHistory=history.isFile()?read(history):null;
        if(!Objects.equals(diskState,currentHistory))throw new IOException("Import history changed after preview. Preview again; nothing was changed.");
        StringBuffer serialized=new StringBuffer();dm.a(serialized);
        String before=serialized.toString(),oldState=JSON.toJson(state);
        Map<String,String> previousFiles=new LinkedHashMap<>();
        for(Screen screen:screens)for(Change c:screen.changes)if("SourceFile".equals(c.item().kind)&&selected.getOrDefault(screen.file.getJavaName(),Collections.emptySet()).contains(c.item().id)){
            File f=sourcePath(root,c.item().name);previousFiles.put(c.item().name,f.isFile()?read(f):null);
        }
        File backup=new File(root,"files/import-review/backups/"+System.currentTimeMillis()+"-"+UUID.randomUUID());
        Files.createDirectories(backup.toPath());
        atomic(new File(backup,"logic.txt"),before);atomic(new File(backup,"state.json"),oldState);atomic(new File(backup,"source-files.json"),JSON.toJson(previousFiles));
        try{
            for(Screen screen:screens){
                String name=screen.file.getJavaName();Set<String> choices=selected.getOrDefault(name,Collections.emptySet());
                List<Item> base=state.screens.getOrDefault(name,Collections.emptyList());
                List<Item> accepted=apply(dm,name,screen.changes,choices,readFiles(root,screen.incoming,base));
                for(Change c:screen.changes)if(choices.contains(c.item().id)&&"SourceFile".equals(c.item().kind))atomic(sourcePath(root,c.item().name),c.incoming.sourceText);
                state.screens.put(name,accepted);state.reports.put(name,cloneItems(screen.incoming));state.warnings.put(name,new ArrayList<>(screen.result.warnings));
                if(screen.sourceClass!=null)state.sourceScreens.put(screen.sourceClass,name);
            }
            if(persistModel){
                dm.j(); // Project data, not merely eC.k()'s discard/recovery copy in .bak.
                eC disk=new eC(dm.a);disk.e();
                for(Screen screen:screens)if(!modelState(dm,screen.file.getJavaName()).equals(modelState(disk,screen.file.getJavaName())))throw new IOException("Model save verification failed: "+screen.file.getJavaName());
                dm.k();
            }
            save();return backup;
        }catch(Exception error){
            eC rollback=new eC(dm.a);rollback.a(new BufferedReader(new StringReader(before)));
            dm.d=rollback.d;dm.e=rollback.e;dm.f=rollback.f;dm.g=rollback.g;dm.h=rollback.h;dm.i=rollback.i;
            State previous=JSON.fromJson(oldState,State.class);state.screens=previous.screens;state.sourceScreens=previous.sourceScreens;state.layoutRenames=previous.layoutRenames;state.reports=previous.reports;state.warnings=previous.warnings;
            IOException failure=new IOException("Update cancelled/rolled back. Recovery copy: "+backup,error);
            try{for(var f:previousFiles.entrySet()){File out=sourcePath(root,f.getKey());if(f.getValue()==null)Files.deleteIfExists(out.toPath());else atomic(out,f.getValue());}if(persistModel){dm.j();dm.k();}save();}catch(Exception restore){failure.addSuppressed(restore);}
            throw failure;
        }
    }
    private void save()throws IOException{String text=JSON.toJson(state);atomic(history,text);diskState=text;}
    public static Item sourceFile(String name,String text){Item i=new Item();i.id="SourceFile:"+name;i.kind="SourceFile";i.name=name;i.sourceText=text;i.reason="Java manager helper file; existing local changes are conflicts, never silently overwritten";return i;}
    private static List<Item> readFiles(File root,List<Item> incoming,List<Item> baseline)throws IOException{
        Set<String> names=new LinkedHashSet<>();for(Item i:incoming)if(i.kind.equals("SourceFile"))names.add(i.name);for(Item i:baseline)if(i.kind.equals("SourceFile"))names.add(i.name);
        List<Item> out=new ArrayList<>();for(String n:names){File f=sourcePath(root,n);if(f.isFile())out.add(sourceFile(n,read(f)));}return out;
    }
    private static File sourcePath(File root,String name)throws IOException{
        File dir=new File(root,"files/java");File out=new File(dir,name);
        if(!name.matches("[A-Za-z_$][\\w$]*\\.(?:java|kt)")||!out.getCanonicalPath().startsWith(dir.getCanonicalPath()+File.separator))throw new IOException("Unsafe helper filename: "+name);
        return out;
    }
    private static String read(File file)throws IOException{return new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8);}
    private static String modelState(eC dm,String screen){Map<String,String> value=new TreeMap<>();for(Item i:capture(dm,screen))value.put(i.id,i.canonical());return JSON.toJson(value);}
    private static void atomic(File file,String text)throws IOException{
        Files.createDirectories(file.getParentFile().toPath());Path tmp=Files.createTempFile(file.getParentFile().toPath(),"import-",".tmp");
        try{Files.write(tmp,text.getBytes(StandardCharsets.UTF_8));try{Files.move(tmp,file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException unsupported){Files.move(tmp,file.toPath(),StandardCopyOption.REPLACE_EXISTING);}}finally{Files.deleteIfExists(tmp);}
    }
}
