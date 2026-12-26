package pro.sketchware.refactor;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.regex.*;

/** Read-only, detached project index. Text evidence is NEVER a rename/delete safety proof. */
public final class ProjectUsageIndex {
    public enum Kind { VARIABLE, LIST, MORE_BLOCK, VIEW, COMPONENT, BLOCK_OPCODE }
    public enum Evidence { STRUCTURED, EVENT_TARGET, POSSIBLE_TEXT }
    public static final int MAX_BLOCKS=40000, MAX_GRAPHS=40000, MAX_SYMBOLS=20000, MAX_CHARS=16000000, MAX_REFERENCES=300000;
    private static final Pattern TOKEN=Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}_$]*");
    private static final Set<String> VARIABLE_MENUS=Set.of("varInt","varBool","varStr","varMap","String");
    private static final Set<String> LIST_MENUS=Set.of("list","listInt","listStr","listMap","listBool");
    private static final Set<String> VIEW_MENUS=Set.of("view","textview","edittext","checkbox","imageview","seekbar","calendarview","adview",
            "listview","spinner","webview","switch","progressbar","mapview","radiobutton","ratingbar","videoview","searchview",
            "actv","mactv","gridview","tablayout","viewpager","bottomnavigation","badgeview","patternview","sidebar","recyclerview");
    private static final Set<String> COMPONENT_MENUS=Set.of("intent","file","calendar","timer","vibrator","dialog","mediaplayer",
            "soundpool","objectanimator","firebase","firebaseauth","firebasestorage","gyroscope","interstitialad","requestnetwork",
            "texttospeech","speechtotext","bluetoothconnect","locationmanager","videoad","progressdialog","datepickerdialog",
            "timepickerdialog","notification","cloudmessage","camera","filepicker","asynctask","fragmentAdapter","phoneauth","googlelogin");

    public static final class Symbol {
        public final String key,screen,name,definitionEventKey;
        public final Kind kind;
        Symbol(String screen,Kind kind,String name){this(screen,kind,name,name+"_moreBlock");}
        Symbol(String screen,Kind kind,String name,String eventKey){this.screen=screen;this.kind=kind;this.name=name;this.key=key(screen,kind,name);definitionEventKey=kind==Kind.MORE_BLOCK?eventKey:"";}
    }
    public static final class Block {
        public final String id,opcode,spec,preview;
        public final List<String> parameters;
        public Block(String id,String opcode,String spec,List<String> parameters){
            this.id=text(id);this.opcode=text(opcode);this.spec=text(spec);this.preview=preview(this.spec,this.opcode);
            this.parameters=Collections.unmodifiableList(new ArrayList<>(parameters==null?Collections.emptyList():parameters));
        }
    }
    public static final class Graph {
        public final String screen,key,target,event,viewScreen;
        public final boolean navigable;
        public final List<Block> blocks;
        public Graph(String screen,String key,String target,String event,boolean navigable,List<Block> blocks){
            this(screen,key,target,event,navigable,blocks,screen);
        }
        public Graph(String screen,String key,String target,String event,boolean navigable,List<Block> blocks,String viewScreen){
            this.screen=text(screen);this.key=text(key);this.target=text(target);this.event=text(event);this.navigable=navigable;this.viewScreen=text(viewScreen);
            this.blocks=Collections.unmodifiableList(new ArrayList<>(blocks));
        }
        public String node(){return nodeKey(screen,key);}
    }
    /** Only this builder is mutable; build() freezes its collections. No live model references are retained. */
    public static final class Snapshot {
        private final Map<String,Symbol> symbols=new LinkedHashMap<>();
        private final long capturedAt=System.currentTimeMillis();
        private final List<Graph> graphs=new ArrayList<>();
        private final Map<String,String> moreDeclarations=new HashMap<>();
        private final Set<String> screens=new LinkedHashSet<>(),nodes=new HashSet<>();
        private int blocks,chars;
        public void screen(String screen){screens.add(text(screen));budget(screen);if(screens.size()>2000)throw limit();}
        public void symbol(String screen,Kind kind,String name){
            if(name==null||name.isEmpty())return;
            String scope=kind==Kind.BLOCK_OPCODE?"":text(screen),key=key(scope,kind,name);
            if(!symbols.containsKey(key)){budget(scope);budget(name);symbols.put(key,new Symbol(scope,kind,name));}
            if(symbols.size()>MAX_SYMBOLS)throw limit();
        }
        public void moreBlock(String screen,String storedName){
            String name=calledName(storedName);if(name.isEmpty())throw new IllegalArgumentException("Unnamed MoreBlock");symbol(screen,Kind.MORE_BLOCK,name);
            String key=key(screen,Kind.MORE_BLOCK,name),old=moreDeclarations.putIfAbsent(key,storedName);
            if(old!=null&&!old.equals(storedName))throw new IllegalArgumentException("Ambiguous MoreBlock declaration: "+name);
            budget(storedName);
            symbols.put(key,new Symbol(screen,Kind.MORE_BLOCK,name,storedName+"_moreBlock"));
        }
        public void graph(Graph graph){
            if(graphs.size()>=MAX_GRAPHS)throw limit();
            if(!nodes.add(graph.node()))throw new IllegalArgumentException("Duplicate Logic event: "+graph.key);
            budget(graph.key);budget(graph.screen);budget(graph.target);budget(graph.event);budget(graph.viewScreen);
            for(Block b:graph.blocks){if(++blocks>MAX_BLOCKS)throw limit();budget(b.id);budget(b.opcode);budget(b.spec);for(String p:b.parameters)budget(p);}
            graphs.add(graph);
        }
        private void budget(String s){int n=s==null?0:s.length();if(n>MAX_CHARS-chars)throw limit();chars+=n;}
    }
    public static final class Reference {
        public final String symbolKey,screen,eventKey,target,event,blockId,snippet;
        final String viewScreen;
        public final Evidence evidence;
        public final boolean navigable;
        final Block expected;
        Reference(Symbol s,Graph g,Block b,Evidence e,boolean uniqueId){
            symbolKey=s.key;viewScreen=g.viewScreen;screen=g.screen;eventKey=g.key;target=g.target;event=g.event;navigable=g.navigable&&(b==null||uniqueId);expected=b;
            blockId=b==null||!uniqueId?"":b.id;evidence=e;snippet=b==null?g.key:b.preview;
        }
    }
    public static final class Call {
        public final String from,to,calleeKey;
        public final Reference site;
        Call(Graph graph,Symbol symbol,Reference site){from=graph.node();to=nodeKey(symbol.screen,symbol.definitionEventKey);calleeKey=symbol.key;this.site=site;}
    }
    public static final class Walk {
        public final List<Call> calls;public final boolean limited;
        Walk(List<Call> calls,boolean limited){this.calls=Collections.unmodifiableList(calls);this.limited=limited;}
    }
    private final List<Symbol> symbols;
    private final Map<String,Symbol> symbolLookup;
    private final List<String> screens;
    private final Map<String,List<Reference>> references;
    private final List<Call> calls;
    private final Map<String,List<Call>> incoming,outgoing;
    public final int screenCount,blockCount,referenceCount;
    public final long capturedAt;
    private ProjectUsageIndex(Snapshot source,Map<String,Symbol> all,Map<String,List<Reference>> refs,List<Call> calls,int refCount){
        List<Symbol> ordered=new ArrayList<>(all.values());ordered.sort(Comparator.comparing((Symbol s)->s.screen).thenComparing(s->s.kind).thenComparing(s->s.name));
        symbolLookup=Collections.unmodifiableMap(new HashMap<>(all));symbols=Collections.unmodifiableList(ordered);List<String> names=new ArrayList<>(source.screens);Collections.sort(names);screens=Collections.unmodifiableList(names);Map<String,List<Reference>> frozen=new HashMap<>();
        for(var e:refs.entrySet())frozen.put(e.getKey(),Collections.unmodifiableList(e.getValue()));references=Collections.unmodifiableMap(frozen);
        this.calls=Collections.unmodifiableList(calls);incoming=edges(calls,true);outgoing=edges(calls,false);
        screenCount=source.screens.size();blockCount=source.blocks;referenceCount=refCount;capturedAt=source.capturedAt;
    }
    public List<Symbol> symbols(){return symbols;}
    public Symbol symbol(String key){return symbolLookup.get(key);}
    public List<String> screens(){return screens;}
    public List<Reference> references(Symbol symbol){return references.getOrDefault(symbol.key,Collections.emptyList());}
    public List<Call> calls(){return calls;}
    public static ProjectUsageIndex build(Snapshot source,BooleanSupplier cancelled){
        Map<String,Symbol> all=new LinkedHashMap<>(source.symbols);Map<String,List<Reference>> refs=new HashMap<>();List<Call> calls=new ArrayList<>();
        Map<String,Map<String,List<Symbol>>> textSymbols=new HashMap<>();
        for(Symbol s:all.values())if(s.kind!=Kind.BLOCK_OPCODE){
            String token=s.kind==Kind.MORE_BLOCK?"_"+s.name:s.name;
            textSymbols.computeIfAbsent(s.screen,k->new HashMap<>()).computeIfAbsent(token,k->new ArrayList<>()).add(s);
        }
        int total=0;
        for(Graph g:source.graphs){
            check(cancelled);
            if(g.navigable&&!g.event.equals("moreBlock"))for(Kind kind:List.of(Kind.VIEW,Kind.COMPONENT)){
                Symbol s=all.get(key(g.screen,kind,g.target));
                if(s!=null){add(refs,new Reference(s,g,null,Evidence.EVENT_TARGET,false));if(++total>MAX_REFERENCES)throw limit();}
            }
            Map<String,Integer> ids=new HashMap<>();for(Block b:g.blocks)ids.merge(b.id,1,Integer::sum);
            for(Block b:g.blocks){
                check(cancelled);boolean unique=b.id.matches("0|[1-9][0-9]*")&&ids.get(b.id)==1;
                Map<String,Symbol> structured=new LinkedHashMap<>();
                if(!b.opcode.isEmpty()){
                    String k=key("",Kind.BLOCK_OPCODE,b.opcode);Symbol opcode=all.get(k);
                    if(opcode==null){opcode=new Symbol("",Kind.BLOCK_OPCODE,b.opcode);all.put(k,opcode);if(all.size()>MAX_SYMBOLS)throw limit();}
                    structured.put(k,opcode);
                }
                if(b.opcode.equals("getVar"))match(all,structured,g.screen,Kind.VARIABLE,b.spec);
                if(b.opcode.equals("definedFunc"))match(all,structured,g.screen,Kind.MORE_BLOCK,calledName(b.spec));
                List<String> menus=parameters(b.spec,b.parameters.size());
                for(int i=0;i<menus.size()&&i<b.parameters.size();i++){
                    String token=menus.get(i),value=b.parameters.get(i);Kind kind=null;
                    // %m.menu.label carries an argument label, not a different menu kind.
                    String menu=token.startsWith("%m.")?token.substring(3):"";int label=menu.indexOf('.');if(label>=0)menu=menu.substring(0,label);
                    if(VARIABLE_MENUS.contains(menu))kind=Kind.VARIABLE;
                    else if(LIST_MENUS.contains(menu))kind=Kind.LIST;
                    else if(VIEW_MENUS.contains(menu))kind=Kind.VIEW;
                    else if(COMPONENT_MENUS.contains(menu))kind=Kind.COMPONENT;
                    if(kind!=null)match(all,structured,kind==Kind.VIEW?g.viewScreen:g.screen,kind,value);
                }
                for(Symbol s:structured.values()){
                    Reference ref=new Reference(s,g,b,Evidence.STRUCTURED,unique);add(refs,ref);if(++total>MAX_REFERENCES)throw limit();
                    if(s.kind==Kind.MORE_BLOCK&&b.opcode.equals("definedFunc"))calls.add(new Call(g,s,ref));
                }
                if(isCode(b.opcode)){
                    Set<String> found=new HashSet<>();Map<String,List<Symbol>> byToken=textSymbols.getOrDefault(g.screen,Collections.emptyMap());
                    for(String p:b.parameters){
                        if(p==null)continue;Matcher matcher=TOKEN.matcher(p);
                        while(matcher.find()){
                            check(cancelled);List<Symbol> matches=byToken.get(matcher.group());if(matches==null)continue;
                            for(Symbol s:matches)if(!structured.containsKey(s.key)&&found.add(s.key)){
                                add(refs,new Reference(s,g,b,Evidence.POSSIBLE_TEXT,unique));if(++total>MAX_REFERENCES)throw limit();
                            }
                        }
                    }
                }
            }
        }
        check(cancelled);return new ProjectUsageIndex(source,all,refs,calls,total);
    }
    public List<Symbol> filter(String query,String screen,Kind kind){
        String q=text(query).trim().toLowerCase(Locale.ROOT);List<Symbol> out=new ArrayList<>();
        for(Symbol s:symbols){
            if(kind!=null&&s.kind!=kind)continue;
            if(screen!=null&&!s.screen.equals(screen)){
                if(s.kind!=Kind.BLOCK_OPCODE||references(s).stream().noneMatch(r->r.screen.equals(screen)))continue;
            }
            if(!q.isEmpty()&&!s.name.toLowerCase(Locale.ROOT).contains(q))continue;out.add(s);
        }
        return out;
    }
    /** All reachable call sites, breadth first; no recursion, so self/mutual recursion always terminates. */
    public Walk walk(Symbol root,boolean callers,boolean transitive,int maxEdges){
        if(root.kind!=Kind.MORE_BLOCK)throw new IllegalArgumentException("Select a MoreBlock");
        if(maxEdges<1||maxEdges>5000)throw new IllegalArgumentException("Invalid hierarchy limit");
        Map<String,List<Call>> graph=callers?incoming:outgoing;Set<String> visited=new HashSet<>();ArrayDeque<String> queue=new ArrayDeque<>();
        queue.add(nodeKey(root.screen,root.definitionEventKey));List<Call> out=new ArrayList<>();
        while(!queue.isEmpty()){
            String node=queue.remove();if(!visited.add(node))continue;
            for(Call c:graph.getOrDefault(node,Collections.emptyList())){
                if(out.size()==maxEdges)return new Walk(out,true);out.add(c);
                if(transitive)queue.add(callers?c.from:c.to);
            }
            if(!transitive)break;
        }
        return new Walk(out,false);
    }
    private static Map<String,List<Call>> edges(List<Call> calls,boolean incoming){
        Map<String,List<Call>> out=new HashMap<>();for(Call c:calls)out.computeIfAbsent(incoming?c.to:c.from,k->new ArrayList<>()).add(c);return out;
    }
    private static void match(Map<String,Symbol> all,Map<String,Symbol> found,String screen,Kind kind,String name){Symbol s=all.get(key(screen,kind,text(name)));if(s!=null)found.put(s.key,s);}
    private static void add(Map<String,List<Reference>> map,Reference r){map.computeIfAbsent(r.symbolKey,k->new ArrayList<>()).add(r);}
    private static void check(BooleanSupplier cancelled){if(Thread.currentThread().isInterrupted()||cancelled.getAsBoolean())throw new CancellationException();}
    private static IllegalArgumentException limit(){return new IllegalArgumentException("Project is too large for a complete usage snapshot; no partial results were returned");}
    static String key(String screen,Kind kind,String name){return screen.length()+":"+screen+":"+kind+":"+name;}
    static String nodeKey(String screen,String graph){return screen.length()+":"+screen+":"+graph;}
    static String calledName(String spec){String n=text(spec).trim();int space=n.indexOf(' ');if(space>=0)n=n.substring(0,space);int bracket=n.indexOf('[');return bracket>=0?n.substring(0,bracket):n;}
    private static List<String> parameters(String spec,int max){
        List<String> out=new ArrayList<>();if(max==0)return out;Matcher tokens=Pattern.compile("\\S+").matcher(spec);
        while(out.size()<max&&tokens.find())if(spec.charAt(tokens.start())=='%')out.add(tokens.group());return out;
    }
    private static boolean isCode(String opcode){String op=opcode.toLowerCase(Locale.ROOT);return op.contains("addsourcedirectly")||op.startsWith("asd")||op.equals("addcustomcode");}
    private static String preview(String spec,String opcode){
        StringBuilder out=new StringBuilder();boolean space=false;
        for(int i=0;i<spec.length();i++){
            char c=spec.charAt(i);if(Character.isWhitespace(c)){space=out.length()>0;continue;}
            if(out.length()>=280)return out+"…";if(space){out.append(' ');space=false;}out.append(c);
        }
        return out.length()==0?opcode:out.toString();
    }
    private static String text(String value){return value==null?"":value;}
}
