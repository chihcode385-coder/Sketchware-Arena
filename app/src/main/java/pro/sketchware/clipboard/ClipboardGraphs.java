package pro.sketchware.clipboard;

import com.besome.sketch.beans.BlockBean;
import java.util.*;

/** Complete graph copies, with fresh IDs for flow, substacks AND reporter references. Never edits source beans. */
public final class ClipboardGraphs {
    private ClipboardGraphs() { }
    public static ArrayList<BlockBean> copy(List<BlockBean> source) {
        ArrayList<BlockBean> out=new ArrayList<>();for(BlockBean b:source)out.add(b.clone());return out;
    }
    public static void validate(List<BlockBean> blocks) {
        Map<Integer,BlockBean> ids=new LinkedHashMap<>();Map<Integer,Integer> parents=new HashMap<>();
        for(BlockBean b:blocks) {
            int id=number(b.id);
            if(b.opCode==null||b.spec==null||b.type==null||b.parameters==null||ids.put(id,b)!=null)
                throw new IllegalArgumentException("Invalid/duplicate clipboard block");
            for(String parameter:b.parameters)if(parameter!=null&&parameter.startsWith("@")&&!isReference(parameter))
                throw new IllegalArgumentException("Invalid reporter reference");
        }
        for(BlockBean b:blocks)for(int ref:refs(b)) {
            if(!ids.containsKey(ref))throw new IllegalArgumentException("Incomplete block selection: "+ref);
            if(parents.merge(ref,1,Integer::sum)>1)throw new IllegalArgumentException("A clipboard block has multiple parents");
        }
        Map<Integer,Integer> state=new HashMap<>();
        // Iterative traversal avoids overflowing the Java stack on long chains.
        for(int id:ids.keySet())if(!state.containsKey(id)) {
            ArrayDeque<int[]> stack=new ArrayDeque<>();stack.push(new int[]{id,0});
            while(!stack.isEmpty()) {
                int[] frame=stack.pop();
                if(frame[1]==1){state.put(frame[0],2);continue;}
                if(state.getOrDefault(frame[0],0)==1)throw new IllegalArgumentException("Cyclic clipboard blocks");
                if(state.getOrDefault(frame[0],0)==2)continue;
                state.put(frame[0],1);stack.push(new int[]{frame[0],1});
                for(int ref:refs(ids.get(frame[0])))stack.push(new int[]{ref,0});
            }
        }
    }
    public static ArrayList<BlockBean> renumber(List<BlockBean> source,int first) {
        validate(source);
        if(first<0 || (long)first+source.size()>Integer.MAX_VALUE)throw new IllegalArgumentException("Block ID range exhausted");
        Map<Integer,Integer> ids=new HashMap<>();int next=first;
        for(BlockBean b:source)ids.put(number(b.id),next++);
        ArrayList<BlockBean> out=copy(source);
        for(BlockBean b:out) {
            b.id=String.valueOf(ids.get(number(b.id)));
            if(b.nextBlock>=0)b.nextBlock=ids.get(b.nextBlock);
            if(b.subStack1>=0)b.subStack1=ids.get(b.subStack1);
            if(b.subStack2>=0)b.subStack2=ids.get(b.subStack2);
            for(int i=0;i<b.parameters.size();i++)if(isReference(b.parameters.get(i)))
                b.parameters.set(i,"@"+ids.get(number(b.parameters.get(i).substring(1))));
        }
        return out;
    }
    private static boolean isReference(String value){return value!=null&&value.matches("@[0-9]+");}
    private static List<Integer> refs(BlockBean b) {
        List<Integer> refs=new ArrayList<>();
        if(b.nextBlock>=0)refs.add(b.nextBlock);if(b.subStack1>=0)refs.add(b.subStack1);if(b.subStack2>=0)refs.add(b.subStack2);
        for(String p:b.parameters)if(isReference(p))refs.add(number(p.substring(1)));
        return refs;
    }
    private static int number(String value) {
        try{if(value==null||!value.matches("0|[1-9][0-9]*"))throw new NumberFormatException();return Integer.parseInt(value);}
        catch(NumberFormatException bad){throw new IllegalArgumentException("Invalid block ID",bad);}
    }
}
