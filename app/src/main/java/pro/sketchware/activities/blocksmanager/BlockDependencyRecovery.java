package pro.sketchware.activities.blocksmanager;

import java.util.*;
import java.util.regex.*;

/** Pure policy shared by dependency checking and the AI repair loop. A missing library is a request
 * to rewrite the implementation, NOT permission to silently drop coordinates and keep broken imports. */
public final class BlockDependencyRecovery {
    private static final Pattern MAVEN=Pattern.compile("[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.+\\-]+");
    private BlockDependencyRecovery(){}
    public static List<String> coordinates(String input) {
        LinkedHashSet<String> out=new LinkedHashSet<>();
        for(String line:input.split("\\R")){
            String value=line.trim();
            if(value.isEmpty()||value.startsWith("#")||value.startsWith("//"))continue;
            if(!MAVEN.matcher(value).matches())throw new IllegalArgumentException("Invalid Maven dependency: "+value+". Expected group:artifact:version, one per line.");
            out.add(value);
        }
        return new ArrayList<>(out);
    }
    public static boolean stillUses(String dependencies,Set<String> unavailable){
        Set<String> banned=new HashSet<>();for(String c:unavailable)banned.add(ga(c));
        for(String c:coordinates(dependencies))if(banned.contains(ga(c)))return true;
        return false;
    }
    private static String ga(String c){String[] p=c.split(":");return p.length<2?c:p[0]+":"+p[1];}
    public static boolean canPublish(String test, boolean recovery) {
        return !"errors".equals(test) && !"pending".equals(test) && (!recovery || "ok".equals(test));
    }
    public static String prompt(Set<String> unavailable){
        return "DEPENDENCY RECOVERY REQUIRED. These dependencies could not be resolved: "+String.join(", ",unavailable)
                +". The user wants the block to work WITHOUT them. Rewrite the actual implementation using Android/Java/Kotlin platform APIs or self-contained helper source. "
                +"If a dependency is indispensable, use a genuinely different available alternative, not another invented version of the same unavailable artifact. "
                +"Preserve the requested behavior, block name, programming language, type, spec and placeholder contract. "
                +"Update code, imports, helper files and dependencies consistently. Do not merely clear dependencies while retaining references to the missing classes. "
                +"Do not replace the behavior with a no-op, constant fake success, TODO, or an exception. Explain any unavoidable feature limitation honestly. "
                +"Return the complete rewritten block in the existing JSON format. It will be compiled again before publishing.";
    }
}
