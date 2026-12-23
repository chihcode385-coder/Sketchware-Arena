package pro.sketchware.importer;

import android.app.Activity;
import a.a.a.*;
import com.besome.sketch.beans.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.*;
import pro.sketchware.R;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.utility.SketchwareUtil;

/** Phone folders and GitHub archives share this explicit existing-project, logic-only update. */
public final class ProjectSourceUpdate {
    private ProjectSourceUpdate(){}
    public static void choose(Activity activity,AndroidProjectScanner.ProjectInfo info,boolean blocks,Runnable finished){
        List<HashMap<String,Object>> projects=new ArrayList<>();List<String> labels=new ArrayList<>();
        for(var project:lC.a()){
            String sc=String.valueOf(project.get("sc_id"));String lang=ProjectLanguage.get(sc);
            if(!ProjectLanguage.JAVA.equals(lang)&&!ProjectLanguage.KOTLIN.equals(lang))continue;
            projects.add(project);labels.add("#"+sc+" · "+project.get("my_ws_name"));
        }
        new MaterialAlertDialogBuilder(activity).setTitle(R.string.import_review_existing)
                .setItems(labels.toArray(new String[0]),(d,n)->prepare(activity,info,blocks,projects.get(n),finished))
                .setNegativeButton(R.string.common_word_cancel,(d,w)->finished.run()).setOnCancelListener(d->finished.run()).show();
    }
    private static void prepare(Activity activity,AndroidProjectScanner.ProjectInfo info,boolean blocks,HashMap<String,Object> project,Runnable finished){
        String sc=String.valueOf(project.get("sc_id"));
        var busy=new MaterialAlertDialogBuilder(activity).setMessage(R.string.import_review_busy).setCancelable(false).show();
        new Thread(()->{
            try{
                ImportReviewStore store=new ImportReviewStore(sc);eC dm=ImportProjectAccess.model(sc);
                Map<String,ProjectFileBean> files=new LinkedHashMap<>();for(ProjectFileBean f:ImportProjectAccess.files(sc))files.put(f.getJavaName(),f);
                Map<AndroidProjectScanner.ActivityInfo,ProjectFileBean> matched=new LinkedHashMap<>();Set<String> used=new HashSet<>();List<String> skipped=new ArrayList<>();
                for(var source:info.activities){
                    String target=store.state.sourceScreens.get(source.className);
                    if(target==null&&files.containsKey(source.simpleName()+".java"))target=source.simpleName()+".java";
                    ProjectFileBean file=target==null?null:files.get(target);
                    if(file==null||source.sourceFile==null||source.isKotlin()&&!ProjectLanguage.isKotlin(sc)){skipped.add(source.className);continue;}
                    if(!used.add(target))throw new IllegalArgumentException("Ambiguous source mapping for "+target);
                    matched.put(source,file);
                }
                if(matched.isEmpty())throw new IllegalArgumentException(activity.getString(R.string.import_review_no_matching));
                Map<String,String> renames=new LinkedHashMap<>(),fqcn=new LinkedHashMap<>();Set<String> screens=new HashSet<>(),packages=new HashSet<>();
                String pkg=String.valueOf(project.get("my_sc_pkg_name"));
                for(var m:matched.entrySet()){String cls=m.getValue().getJavaName().replaceFirst("\\.java$","");renames.put(m.getKey().simpleName(),cls);fqcn.put(m.getKey().className,pkg+"."+cls);}
                for(String name:files.keySet())screens.add(name.replaceFirst("\\.java$",""));
                for(String source:info.sourceFiles.keySet())if(!fqcn.containsKey(source)){int dot=source.lastIndexOf('.');if(dot>0)packages.add(source.substring(0,dot));}
                List<ImportReviewStore.Screen> reviews=new ArrayList<>();
                for(var m:matched.entrySet()){
                    JavaLogicConverter.Context ctx=new JavaLogicConverter.Context();ctx.activityName=m.getValue().getJavaName().replaceFirst("\\.java$","");ctx.targetPackage=pkg;ctx.convertBlocks=blocks;
                    ctx.classRenames=renames;ctx.fqcnRenames=fqcn;ctx.layoutRenames=new LinkedHashMap<>(store.state.layoutRenames);ctx.screenNames=screens;ctx.packagesWithSources=packages;
                    var views=dm.c.get(m.getValue().getXmlName());if(views!=null)for(ViewBean v:views)ctx.views.put(v.id,v.type);
                    var converted=ActivityImportPipeline.convertFile(ctx,m.getKey().sourceFile,m.getKey().simpleName());
                    converted.logic.warnings.add(0,activity.getString(R.string.import_review_update_scope));
                    if(!skipped.isEmpty())converted.logic.warnings.add("Not updated (missing/unmatched/language mismatch): "+String.join(", ",skipped));
                    Map<String,String> extras=new LinkedHashMap<>();String extra=converted.extrasSource(pkg);if(extra!=null)extras.put(ctx.activityName+"Extras.kt",extra);
                    reviews.add(store.screen(m.getValue(),converted.logic,m.getKey().className,dm,extras));
                }
                activity.runOnUiThread(()->{
                    busy.dismiss();finished.run();
                    if(activity.isFinishing()||activity.isDestroyed())return;
                    ImportReviewUi.review(activity,reviews,choices->{
                        var backup=store.commit(dm,reviews,choices,true);
                        SketchwareUtil.toast(activity.getString(R.string.import_review_backup,backup.getAbsolutePath()));
                        ImportReviewUi.savedReport(activity,sc,null);
                    });
                });
            }catch(Exception error){activity.runOnUiThread(()->{busy.dismiss();finished.run();new MaterialAlertDialogBuilder(activity).setTitle(R.string.import_review_failed).setMessage(String.valueOf(error.getMessage())).setPositiveButton(android.R.string.ok,null).show();});}
        },"project-source-review").start();
    }
}
