package pro.sketchware.activities.blocksmanager;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.*;
import java.nio.charset.*;
import java.util.*;

/** Strict block-file validation. No source is executed or dependencies downloaded on import. */
public final class BlockJsonImport {
    public static final int MAX_BLOCKS = 2000;
    private BlockJsonImport() {}
    public static String read(InputStream in) throws IOException {
        if (in == null) throw new IOException("Cannot open the selected file");
        // No arbitrary file-size ceiling: large source/attachments are valid blocks too.
        var decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        Reader reader = new InputStreamReader(in, decoder);
        StringBuilder out = new StringBuilder(); char[] buffer = new char[16384]; int count;
        try {
            while ((count = reader.read(buffer)) != -1) out.append(buffer, 0, count);
            return out.toString();
        } catch (CharacterCodingException bad) { throw new IOException("The JSON file must be UTF-8", bad); }
    }
    public static ArrayList<HashMap<String,Object>> parse(String json) throws IOException {
        Object value = decode(json);
        if (value instanceof Map<?,?> map && map.containsKey("blocks")) value = map.get("blocks");
        else if (value instanceof Map<?,?>) value = Collections.singletonList(value);
        if (!(value instanceof List<?> list) || list.isEmpty()) throw new IOException("Expected a block, a block array or an object with a blocks array");
        if (list.size()>MAX_BLOCKS) throw new IOException("Maximum 2000 blocks per import");
        ArrayList<HashMap<String,Object>> out = new ArrayList<>(); Set<String> names = new HashSet<>();
        for(Object item:list) {
            if (!(item instanceof Map<?,?> raw)) throw new IOException("Every block must be an object");
            HashMap<String,Object> block = new HashMap<>(); for(var e:raw.entrySet())block.put((String)e.getKey(),e.getValue());
            String name = text(block,"name",true);
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IOException("Invalid block name: " + name);
            if (!names.add(name)) throw new IOException("Duplicate name in JSON: " + name);
            text(block,"spec",true);
            String type=block.containsKey("type")?text(block,"type",false):" ";
            if (!Arrays.asList("", " ","regular","c","e","s","b","d","v","a","f","l","p","h").contains(type)) throw new IOException(name+": unsupported block type");
            block.put("type",type.isEmpty()||type.equals("regular")?" ":type);
            text(block,"code",!type.equals("h"));
            normalizeLines(block,"imports"); normalizeLines(block,"dependencies");
            text(block,"typeName",false); text(block,"imports",false); text(block,"spec2",false);
            String color=text(block,"color",false);
            if (color.isEmpty())block.put("color",BlockLanguages.DEFAULT_COLOR);
            else if(!color.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?"))throw new IOException(name+": invalid color");
            language(block); attachments(block);
            if(block.containsKey("translations")) {
                if(!(block.get("translations") instanceof Map<?,?> translations))throw new IOException(name+": invalid translations");
                for(var e:translations.entrySet()) {
                    if(!Arrays.asList("java","kotlin","dart").contains(e.getKey()))throw new IOException("Unsupported translation language");
                    if(e.getValue() instanceof String code) {if(code.trim().isEmpty())throw new IOException("Empty translation");}
                    else if(e.getValue() instanceof Map<?,?> t) {text(t,"code",true);text(t,"imports",false);attachments(t);}
                    else throw new IOException("Invalid translation");
                }
            }
            // Imported blocks are independent; untrusted files must not adopt local AI chat identities.
            block.remove("aiId");block.remove("aiChat");block.remove("_folder");block.remove("_replaces");
            out.add(block);
        }
        return out;
    }
    /** Shared strict reader for versioned folder bundles as well as plain block lists. */
    static Object decode(String json) throws IOException { return decode(json,Integer.MAX_VALUE); }
    static Object decode(String json,int maxChars) throws IOException {
        if (json.length() > maxChars) throw new IOException("JSON exceeds the requested character limit");
        Object value;
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setLenient(false); value = readValue(reader,0);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Unexpected content after JSON");
        } catch (RuntimeException bad) { throw new IOException("Invalid JSON: " + bad.getMessage(), bad); }
        return value;
    }
    private static void normalizeLines(Map<String,Object> block,String key)throws IOException {
        if (!(block.get(key) instanceof List<?> lines)) return;
        List<String> out=new ArrayList<>();
        for(Object item:lines){if(!(item instanceof String line))throw new IOException(key+" entries must be strings");out.add(line);}
        block.put(key,String.join("\n",out));
    }
    private static String text(Map<?,?> map,String key,boolean required)throws IOException {
        Object value=map.get(key);
        if(value==null){if(required)throw new IOException("Missing "+key);return "";}
        if(!(value instanceof String s))throw new IOException(key+" must be a string");
        if(required&&s.trim().isEmpty())throw new IOException("Empty "+key);return s;
    }
    private static void language(Map<String,Object> block)throws IOException {
        String l=text(block,"language",false).toLowerCase(Locale.ROOT).trim();
        if(!Arrays.asList("","java","kotlin","kt","dart","flutter").contains(l))throw new IOException("Unsupported language: "+l);
        block.put("language",BlockLanguages.normalize(l));
    }
    private static void attachments(Map<?,?> block)throws IOException {
        Object dependencies=block.get("dependencies");
        if(dependencies!=null && !(dependencies instanceof String))throw new IOException("dependencies must be a string");
        Object files=block.get("files");if(files==null)return;
        if(!(files instanceof List<?> list))throw new IOException("files must be an array");
        Set<String> names=new HashSet<>();
        for(Object item:list){
            if(!(item instanceof Map<?,?> file))throw new IOException("Invalid attached file");
            String name=text(file,"name",true);text(file,"content",false);
            if(name.contains("\\")||name.startsWith("/")||name.contains(":")||Arrays.asList(name.split("/",-1)).contains("..")
                    ||!name.equals(BlockAttachments.safeName(name)))throw new IOException("Unsafe attachment name: "+name);
            if(!names.add(name))throw new IOException("Duplicate attached file: "+name);
        }
    }
    private static Object readValue(JsonReader r,int depth)throws IOException {
        if(depth>40)throw new IOException("JSON nesting is too deep");
        switch(r.peek()) {
            case BEGIN_OBJECT: {
                Map<String,Object> map=new LinkedHashMap<>();r.beginObject();
                while(r.hasNext()){String key=r.nextName();if(map.containsKey(key))throw new IOException("Duplicate JSON key: "+key);map.put(key,readValue(r,depth+1));}
                r.endObject();return map;
            }
            case BEGIN_ARRAY: {
                List<Object> list=new ArrayList<>();r.beginArray();while(r.hasNext())list.add(readValue(r,depth+1));r.endArray();return list;
            }
            case STRING:return r.nextString();
            case NUMBER:return new java.math.BigDecimal(r.nextString());
            case BOOLEAN:return r.nextBoolean();
            case NULL:r.nextNull();return null;
            default:throw new IOException("Invalid JSON value at "+r.getPath());
        }
    }
    public static final class Plan {
        public final ArrayList<HashMap<String,Object>> added=new ArrayList<>();
        public int duplicates;
    }
    public static Plan plan(List<HashMap<String,Object>> imported, Collection<String> existing, String folder) {
        Plan plan=new Plan();Set<String> names=new HashSet<>(existing);
        for(HashMap<String,Object> input:imported){
            if(!names.add((String)input.get("name"))){plan.duplicates++;continue;}
            HashMap<String,Object> block=new HashMap<>(input);block.put("palette",BlockLanguages.DIRECT_PALETTE_VALUE);
            BlockLanguages.setFolder(block,folder);plan.added.add(block);
        }
        return plan;
    }
}
