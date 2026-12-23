package pro.sketchware.importer;

import com.besome.sketch.beans.BlockBean;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Typed, Unit-returning ActivityResult callback. A parameterless MoreBlock returns a lambda, so
 * arguments remain local to each invocation (never shared fields / lossy String conversions).
 * Its first source block is a versioned signature comment, also visible in the block editor. */
public final class KotlinCallbackBody {
    public static final String CONDITION_PREFIX = "/*@sw.kotlin.condition.v1*/";
    private static final String PREFIX = "/*@sw.kotlin.callback.v1 ";
    public final String name, type, body, before, parameter;
    private KotlinCallbackBody(String name, String type, String body, String before, String parameter) {
        this.name=name; this.type=type; this.body=body; this.before=before; this.parameter=parameter;
    }
    public static KotlinCallbackBody parse(KotlinPropertyDeclaration property) {
        if (property == null || property.initializer == null) return null;
        String s=property.source, mask=new String(SourceActivityConverter.mask(s,true));
        Matcher start=Pattern.compile("\\bregisterForActivityResult\\s*\\(").matcher(mask);
        if (!start.find()) return null;
        int close=SourceActivityConverter.matching(mask.toCharArray(),start.end()-1);
        if(close<0) return null;
        if(!Pattern.compile("\\bActivityResultContracts\\.(?:OpenDocumentTree|OpenDocument|CreateDocument|GetContent|GetMultipleContents|OpenMultipleDocuments|RequestPermission|RequestMultiplePermissions|StartActivityForResult|TakePicture|TakePicturePreview|CaptureVideo)\\s*\\(")
                .matcher(mask.substring(start.end(),close)).find())return null;
        int open=close+1; while(open<mask.length()&&Character.isWhitespace(mask.charAt(open)))open++;
        if(open>=mask.length()||mask.charAt(open)!='{')return null;
        int end=SourceActivityConverter.matching(mask.toCharArray(),open);
        if(end<0||!mask.substring(end+1).trim().replace(";", "").isEmpty())return null;
        String lambda=s.substring(open+1,end), lm=new String(SourceActivityConverter.mask(lambda,true));
        Matcher p=Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*:\\s*([A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*\\??)\\s*->").matcher(lm);
        if(!p.find())return null; // implicit/generic/destructured parameters stay exact source
        String body=lambda.substring(p.end());
        String bm=new String(SourceActivityConverter.mask(body,true));
        if(Pattern.compile("\\b(?:return|break|continue|super|suspend)\\b").matcher(bm).find())return null;
        return new KotlinCallbackBody("importCallback_"+property.name,p.group(2),body,s.substring(0,open),p.group(1));
    }
    public String propertySource() {
        return before+"{ "+parameter+": "+type+" -> _"+name+"().invoke("+parameter+") }";
    }
    public String marker() {
        return PREFIX+Base64.getEncoder().encodeToString((parameter+":"+type).getBytes(StandardCharsets.UTF_8))+"*/";
    }
    /** Only accept the exact signature grammar written above; malformed metadata remains ordinary source. */
    public static String[] signature(List<BlockBean> blocks) {
        if(blocks==null||blocks.isEmpty())return null;
        BlockBean b=blocks.get(0);
        if(!"addSourceDirectly".equals(b.opCode)||b.parameters==null||b.parameters.size()!=1)return null;
        String s=b.parameters.get(0).trim();
        if(!s.startsWith(PREFIX)||!s.endsWith("*/"))return null;
        try {
            String decoded=new String(Base64.getDecoder().decode(s.substring(PREFIX.length(),s.length()-2)),StandardCharsets.UTF_8);
            if(!decoded.matches("[A-Za-z_]\\w*:[A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*\\??"))return null;
            return decoded.split(":",2);
        }catch(IllegalArgumentException invalid){return null;}
    }
}
