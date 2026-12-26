package pro.sketchware.activities.blocksmanager;

import java.io.IOException;
import java.util.*;

/** Pure plan: only compiled project-extraction blocks may be added/updated in their new folder. */
public final class ProjectBlockPublication {
    public static final class Candidate {
        public String key,savedName,test,chat;
        public HashMap<String,Object> block;
    }
    public static final class Plan {
        public BlockManagerState state;
        public Map<String,HashMap<String,Object>> saved=new LinkedHashMap<>();
        public Map<String,String> rejected=new LinkedHashMap<>();
    }
    private ProjectBlockPublication() { }
    public static Plan plan(BlockManagerState before,String folder,List<Candidate> candidates,
                            Map<String,HashMap<String,Object>> expected,Set<String> reserved)throws IOException {
        before.validate();
        if(folder==null||folder.isEmpty()||before.folders.stream().noneMatch(f->folder.equals(f.get("id"))))throw new IOException("Destination folder was deleted; nothing was published");
        Plan plan=new Plan();plan.state=before.copy();Set<String> names=new HashSet<>(reserved);
        for(var b:before.blocks)names.add(String.valueOf(b.get("name")));
        for(Candidate candidate:candidates) {
            if(!"ok".equals(candidate.test)){plan.rejected.put(candidate.key,"Not published: compilation has not passed");continue;}
            int at=-1;
            if(candidate.savedName!=null) {
                for(int i=0;i<before.blocks.size();i++)if(candidate.savedName.equals(before.blocks.get(i).get("name"))){at=i;break;}
                if(at<0 || !BlockManagerState.same(before.blocks.get(at),expected.get(candidate.savedName))) {
                    plan.rejected.put(candidate.key,"Saved block changed or was deleted; existing data was kept");continue;
                }
            }
            var parsed=BlockJsonImport.parse(new com.google.gson.Gson().toJson(List.of(candidate.block))).get(0);
            String name=candidate.savedName;
            if(name==null){String base=String.valueOf(parsed.get("name"));name=base;for(int n=2;names.contains(name);n++)name=base+n;names.add(name);}
            parsed.put("name",name);parsed.put("palette",BlockLanguages.DIRECT_PALETTE_VALUE);parsed.put("folder",folder);
            parsed.put("aiId",candidate.key);parsed.put("aiChat",candidate.chat);
            if(at<0)plan.state.blocks.add(parsed);else plan.state.blocks.set(at,parsed);
            plan.saved.put(candidate.key,BlockManagerState.copyRow(parsed));
        }
        plan.state.validate();return plan;
    }
}
