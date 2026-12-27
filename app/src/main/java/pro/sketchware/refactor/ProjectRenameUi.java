package pro.sketchware.refactor;

import android.app.Activity;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import a.a.a.jC;
import pro.sketchware.R;
import pro.sketchware.projects.manager.PmUi;
import pro.sketchware.refactor.ProjectUsageIndex.Symbol;

/** Explicit input -> detached preview -> acknowledgement -> guarded apply -> immediate guarded undo. */
public final class ProjectRenameUi {
    private ProjectRenameUi() { }
    public static boolean current(String project){return project!=null&&jC.a!=null&&jC.b!=null&&project.equals(jC.a.a)&&project.equals(jC.b.e);}
    private static boolean allowed(String project){return current(project)&&com.besome.sketch.design.DesignActivity.isProjectRenameAllowed(project);}
    private static boolean alive(Activity activity){return !activity.isFinishing()&&!activity.isDestroyed();}
    public static void show(Activity activity,String project,Symbol symbol,Runnable changed){
        if(!allowed(project)){error(activity,new IllegalStateException(activity.getString(R.string.rename_wait)));return;}
        LinearLayout box=PmUi.vertical(activity,16);box.addView(PmUi.secondary(activity,activity.getString(R.string.rename_scope,symbol.screen,symbol.name)));
        TextInputLayout input=PmUi.input(activity,activity.getString(R.string.refactor_new_name),symbol.name,false);box.addView(input);
        AlertDialog dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.rename_title).setView(box)
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.rename_preview,null).create();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button->{
            String name=PmUi.value(input);if(!allowed(project)){input.setError(activity.getString(R.string.usage_reopen));return;}
            input.setError(null);var model=jC.a;var files=jC.b;AtomicBoolean cancelled=new AtomicBoolean();
            AlertDialog progress=new MaterialAlertDialogBuilder(activity).setMessage(R.string.rename_preparing).setNegativeButton(android.R.string.cancel,(d,w)->cancelled.set(true)).create();
            progress.setOnCancelListener(d->cancelled.set(true));progress.show();
            PmUi.EXECUTOR.execute(()->{
                try {
                    ProjectRenamePlan plan=ProjectRenamePlan.prepare(model,files,symbol,name);
                    activity.runOnUiThread(()->{
                        if(!alive(activity))return;progress.dismiss();if(cancelled.get()||!dialog.isShowing())return;
                        if(!allowed(project)||jC.a!=model||jC.b!=files){input.setError(activity.getString(R.string.usage_reopen));return;}
                        preview(activity,project,plan,()->{dialog.dismiss();changed.run();});
                    });
                }catch(Exception e){activity.runOnUiThread(()->{if(!alive(activity))return;progress.dismiss();if(!cancelled.get()&&dialog.isShowing())input.setError(String.valueOf(e.getMessage()));});}
            });
        }));dialog.show();
    }
    private static void preview(Activity activity,String project,ProjectRenamePlan plan,Runnable changed){
        LinearLayout box=PmUi.vertical(activity,12);box.addView(PmUi.secondary(activity,activity.getString(R.string.rename_preview_scope,plan.oldName,plan.newName,plan.changes().size(),plan.warnings().size())));
        TextView safety=PmUi.secondary(activity,activity.getString(R.string.rename_limits));box.addView(safety);
        MaterialCheckBox acknowledge=new MaterialCheckBox(activity);acknowledge.setText(R.string.rename_acknowledge);box.addView(acknowledge);
        List<String> entries=new ArrayList<>();for(var change:plan.changes())entries.add(change.where+"\n"+change.before+" → "+change.after);
        for(String warning:plan.warnings())entries.add(activity.getString(R.string.rename_manual)+"\n"+warning);
        LinearLayout paging=new LinearLayout(activity);MaterialButton previous=new MaterialButton(activity),next=new MaterialButton(activity);previous.setText(R.string.rename_previous);next.setText(R.string.rename_next);
        TextView page=PmUi.secondary(activity,"");paging.addView(previous);paging.addView(page,new LinearLayout.LayoutParams(0,-2,1));paging.addView(next);box.addView(paging);
        TextView detail=PmUi.text(activity,"",13,false);detail.setTextIsSelectable(true);box.addView(detail);
        int[] current={0};int pages=Math.max(1,(entries.size()+19)/20);
        Runnable render=()->{StringBuilder text=new StringBuilder();for(int n=current[0]*20;n<Math.min(entries.size(),(current[0]+1)*20);n++)text.append(n+1).append(". ").append(entries.get(n)).append("\n\n");detail.setText(text.toString());page.setText(activity.getString(R.string.rename_page,current[0]+1,pages));previous.setEnabled(current[0]>0);next.setEnabled(current[0]+1<pages);};
        previous.setOnClickListener(v->{current[0]--;render.run();});next.setOnClickListener(v->{current[0]++;render.run();});render.run();
        AlertDialog dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.rename_preview).setView(PmUi.scroll(box))
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.rename_apply,null).create();
        dialog.setOnShowListener(v->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);acknowledge.setOnCheckedChangeListener((button,checked)->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(checked));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button->{
                try {
                    if(!allowed(project))throw new IllegalStateException(activity.getString(R.string.rename_wait));
                    ProjectRenamePlan.Undo undo=plan.apply(jC.a,jC.b,acknowledge.isChecked());dialog.dismiss();maintain(project);
                    applied(activity,project,undo,changed);
                }catch(Exception e){error(activity,e);}
            });
        });dialog.show();
    }
    private static void applied(Activity activity,String project,ProjectRenamePlan.Undo undo,Runnable changed){
        AtomicBoolean finished=new AtomicBoolean();
        Runnable notify=()->{if(finished.compareAndSet(false,true)&&alive(activity))changed.run();};
        AlertDialog dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.rename_done).setMessage(R.string.rename_done_hint)
                .setPositiveButton(R.string.common_word_close,null).setNeutralButton(R.string.rename_undo,null).create();
        dialog.setOnDismissListener(d->notify.run());
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(button->{
            try {
                if(!allowed(project))throw new IllegalStateException(activity.getString(R.string.rename_wait));undo.restore(jC.a,jC.b);maintain(project);dialog.dismiss();
            }catch(Exception e){error(activity,e);}
        }));dialog.show();
    }
    private static void maintain(String project){
        try {clearHistory(project);}catch(Exception e){mod.jbk.util.LogUtil.e("ProjectRename","Old editor history reset failed",e);}
        try {cache(project);}catch(Exception e){mod.jbk.util.LogUtil.e("ProjectRename","Unsaved cache scheduling failed; in-memory change remains applied",e);}
    }
    /** Clear in place: an already-created Designer may still hold the history instance. */
    static void clearHistory(String project){
        var blocks=a.a.a.bC.d(project);if(blocks.b!=null)blocks.b.clear();if(blocks.c!=null)blocks.c.clear();
        var views=a.a.a.cC.c(project);if(views.b!=null)views.b.clear();if(views.c!=null)views.c.clear();
    }
    private static void cache(String project){
        var model=jC.a;PmUi.EXECUTOR.execute(()->{try{synchronized(model){if(current(project)&&jC.a==model)model.k();}}
            catch(Exception e){mod.jbk.util.LogUtil.e("ProjectRename","Unsaved cache update failed; the in-memory rename remains applied",e);}});
    }
    private static void error(Activity activity,Exception e){if(!alive(activity))return;new MaterialAlertDialogBuilder(activity).setTitle(R.string.rename_title).setMessage(String.valueOf(e.getMessage())).setPositiveButton(android.R.string.ok,null).show();}
}
