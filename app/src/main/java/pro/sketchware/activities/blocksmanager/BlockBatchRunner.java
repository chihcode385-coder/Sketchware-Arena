package pro.sketchware.activities.blocksmanager;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
/** Serial and cancellable; keeps each tested snapshot for stale-result checks before AI repair. */
public final class BlockBatchRunner {
    public interface Tester {BlockTester.Result test(Map<String,Object> block)throws Exception;}
    public interface Progress {void accept(int completed,int total,Entry entry);}
    public static final class Entry {
        public HashMap<String,Object> block;public String name,errors,state;
    }
    public static List<Entry> run(List<HashMap<String,Object>> blocks,AtomicBoolean cancel,Tester tester,Progress progress){
        List<Entry> out=new ArrayList<>();
        for(var block:blocks){
            if(cancel.get()||Thread.currentThread().isInterrupted())break;
            Entry entry=new Entry();entry.block=BlockManagerState.copyRow(block);entry.name=String.valueOf(block.get("name"));
            try{var result=tester.test(entry.block);entry.state=result.skipped?"skipped":result.ok?"ok":"errors";entry.errors=result.errors;}
            catch(Exception error){entry.state="skipped";entry.errors="Tester unavailable: "+error.getMessage();}
            if(cancel.get()||Thread.currentThread().isInterrupted())break;out.add(entry);progress.accept(out.size(),blocks.size(),entry);
        }return out;
    }
    public static List<Entry> failedUnchanged(List<Entry> report,List<HashMap<String,Object>> current){
        List<Entry> out=new ArrayList<>();for(var entry:report)if("errors".equals(entry.state))for(var block:current)if(entry.name.equals(block.get("name"))&&BlockManagerState.same(entry.block,block)){out.add(entry);break;}return out;
    }
}
