package pro.sketchware.activities.blocksmanager;

import java.util.*;

/** Local-only search, bounded presentation diff and folder block inventory. No imported source is executed. */
public final class BlockManagerTools {
    private BlockManagerTools(){}
    public static LinkedHashMap<String,String> fields(Map<String,Object> block){
        LinkedHashMap<String,String> out=new LinkedHashMap<>();
        for(String key:List.of("name","spec","spec2","type","typeName","language","color","code","imports","dependencies"))
            if(block.containsKey(key))out.put(key,String.valueOf(block.get(key)));
        flattenFiles(out,"files/",block.get("files"));
        Object translations=block.get("translations");
        if(translations instanceof Map<?,?> map)for(var entry:map.entrySet()){
            String prefix="translations/"+entry.getKey()+"/";Object value=entry.getValue();
            if(value instanceof Map<?,?> t){for(String key:List.of("code","imports","dependencies"))if(t.containsKey(key))out.put(prefix+key,String.valueOf(t.get(key)));flattenFiles(out,prefix+"files/",t.get("files"));}
            else out.put(prefix+"code",String.valueOf(value));
        }
        return out;
    }
    private static void flattenFiles(Map<String,String> out,String prefix,Object raw){
        if(raw instanceof List<?> files)for(Object item:files)if(item instanceof Map<?,?> f)out.put(prefix+f.get("name"),String.valueOf(f.get("content")));
    }
    public static final class Hit {
        public String name,field,snippet;public int line;
        public String toString(){return name+" · "+field+":"+line+"\n"+snippet;}
    }
    public static List<Hit> search(List<HashMap<String,Object>> blocks,String query,boolean recycle,int limit){
        List<Hit> hits=new ArrayList<>();String needle=query.trim().toLowerCase(Locale.ROOT);if(needle.isEmpty()||limit<1)return hits;
        for(var block:blocks){
            if(Thread.currentThread().isInterrupted())return hits;
            if(!recycle&&BlockManagerState.paletteIndex(block.get("palette"))==-1)continue;
            for(var entry:fields(block).entrySet()){
                String value=entry.getValue();int at=indexIgnoreCase(value,query.trim());if(at<0)continue;
                Hit hit=new Hit();hit.name=String.valueOf(block.get("name"));hit.field=entry.getKey();hit.line=1;
                for(int i=0;i<at;i++)if(value.charAt(i)=='\n')hit.line++;
                int start=Math.max(0,value.lastIndexOf('\n',at)+1),end=value.indexOf('\n',at);if(end<0)end=value.length();
                hit.snippet=value.substring(start,Math.min(end,start+240));hits.add(hit);if(hits.size()>=limit)return hits;
            }
        }return hits;
    }
    private static int indexIgnoreCase(String text,String needle){
        int max=text.length()-needle.length();for(int i=0;i<=max;i++){
            if((i&4095)==0&&Thread.currentThread().isInterrupted())return -1;
            if(text.regionMatches(true,i,needle,0,needle.length()))return i;
        }return -1;
    }
    public static String diff(Map<String,Object> current,Map<String,Object> incoming){
        var before=fields(current);var after=fields(incoming);Set<String> keys=new LinkedHashSet<>(before.keySet());keys.addAll(after.keySet());
        StringBuilder out=new StringBuilder("--- current\n+++ imported\n");boolean changed=false;
        for(String key:keys){String a=before.get(key),b=after.get(key);if(Objects.equals(a,b))continue;changed=true;
            out.append("\n@@ ").append(key).append(" @@\n");lineDiff(out,a==null?"":a,b==null?"":b);
            if(out.length()>90000){out.append("\n… display truncated; original data is NOT truncated.\n");break;}
        }
        if(!changed)out.append("\nIdentical block content.\n");return out.toString();
    }
    private static void lineDiff(StringBuilder out,String before,String after){
        boolean clipped=before.length()>16000||after.length()>16000;
        String[] a=before.substring(0,Math.min(before.length(),16000)).split("\n",-1),b=after.substring(0,Math.min(after.length(),16000)).split("\n",-1);
        if(a.length>240||b.length>240){out.append("- ").append(before.substring(0,Math.min(before.length(),6000)).replace("\n","\n- ")).append('\n');out.append("+ ").append(after.substring(0,Math.min(after.length(),6000)).replace("\n","\n+ ")).append('\n');clipped=true;}
        else{
            int[][] lcs=new int[a.length+1][b.length+1];for(int i=a.length-1;i>=0;i--)for(int j=b.length-1;j>=0;j--)lcs[i][j]=a[i].equals(b[j])?1+lcs[i+1][j+1]:Math.max(lcs[i+1][j],lcs[i][j+1]);
            int i=0,j=0;while(i<a.length||j<b.length){if(i<a.length&&j<b.length&&a[i].equals(b[j])){out.append("  ").append(a[i++]).append('\n');j++;}
                else if(j<b.length&&(i==a.length||lcs[i][j+1]>=lcs[i+1][j]))out.append("+ ").append(b[j++]).append('\n');else out.append("- ").append(a[i++]).append('\n');}
        }
        if(clipped)out.append("… display truncated; compare full source in the editor before replacing.\n");
    }
    public static ArrayList<HashMap<String,Object>> inventory(String folder,BlockManagerState state){
        Set<String> ids=new HashSet<>();ids.add(folder);boolean added;
        do{added=false;for(var row:state.folders)if(ids.contains(String.valueOf(row.getOrDefault("parent",""))))added|=ids.add(String.valueOf(row.get("id")));}while(added);
        Set<Integer> palettes=new HashSet<>();for(int i=0;i<state.palettes.size();i++)if(ids.contains(String.valueOf(state.palettes.get(i).getOrDefault("folder",""))))palettes.add(i+9);
        ArrayList<HashMap<String,Object>> out=new ArrayList<>();for(var b:state.blocks)if((BlockLanguages.isDirect(b)&&ids.contains(String.valueOf(b.getOrDefault("folder",""))))||palettes.contains(BlockManagerState.paletteIndex(b.get("palette"))))out.add(b);return out;
    }
}
