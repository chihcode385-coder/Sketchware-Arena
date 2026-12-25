package pro.sketchware.clipboard;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.besome.sketch.beans.*;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import a.a.a.eC;
import a.a.a.jC;
import java.io.*;
import java.util.*;
import pro.sketchware.R;
import pro.sketchware.projects.manager.PmUi;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;

/** One shared bottom sheet across Designer/Logic/screens; no system clipboard, overlay or remote service. */
public final class ProjectClipboardUi {
    private ProjectClipboardUi() { }
    public interface Host {
        String project();ProjectFileBean file();
        default eC model(){return jC.a(project());}
        default String openId(){return null;}
        default String openEvent(){return null;}
        default String selectedView(){return null;}
        default void sync(){ }
        default void insert(ArrayList<BlockBean> blocks){throw new IllegalArgumentException("Open a Logic event to paste blocks");}
        void changed(ClipboardPastePlan plan);
    }
    private static ProjectClipboard store(Activity activity,Host host)throws IOException {
        return new ProjectClipboard(activity.getFilesDir(),SketchwarePaths.getRootPath(),host.project());
    }
    public static void show(Activity activity,Host host) {
        try {
            host.sync();if(host.file()==null)throw new IllegalArgumentException(activity.getString(R.string.clipboard_open_screen));
            ProjectClipboard store=store(activity,host);
            PmUi.background(activity,activity.getString(R.string.clipboard_loading),store::entries,entries->sheet(activity,host,entries));
        }catch(Exception error){PmUi.showError(activity,error);}
    }
    public static void copy(Activity activity,Host host,ProjectClipboard.Entry entry) {
        try {
            captureResources(host.project(),entry);
            ProjectClipboard store=store(activity,host);
            PmUi.background(activity,activity.getString(R.string.clipboard_loading),()->{store.add(entry);return store.entries();},entries->{
                SketchwareUtil.toast(activity.getString(R.string.clipboard_copied));sheet(activity,host,entries);
            });
        }catch(Exception error){PmUi.showError(activity,error);}
    }
    public static void copyMember(Activity activity,Host host,EventBean event) {
        try{host.sync();copy(activity,host,ProjectClipboard.member(host.model(),host.file(),event));}
        catch(Exception error){PmUi.showError(activity,error);}
    }
    private static void sheet(Activity activity,Host host,List<ProjectClipboard.Entry> entries) {
        if(activity.isFinishing()||activity.isDestroyed())return;
        BottomSheetDialog dialog=new BottomSheetDialog(activity);LinearLayout box=PmUi.vertical(activity,16);
        box.addView(PmUi.text(activity,activity.getString(R.string.clipboard_title),22,true));
        box.addView(PmUi.secondary(activity,host.file().getXmlName()+" · "+activity.getString(R.string.clipboard_scope)));
        button(box,activity.getString(R.string.clipboard_copy_actions),()->{dialog.dismiss();copyActions(activity,host);});
        if(entries.isEmpty())box.addView(PmUi.secondary(activity,activity.getString(R.string.clipboard_empty)));
        for(ProjectClipboard.Entry entry:entries) {
            LinearLayout row=PmUi.vertical(activity,12);row.setBackgroundResource(R.drawable.project_item_shape_alone);
            row.addView(PmUi.text(activity,label(activity,entry)+" · "+entry.title,16,true));
            row.addView(PmUi.secondary(activity,entry.sourceXml+" · "+entry.blocks.size()+" / "+entry.views.size()));
            TextView preview=PmUi.secondary(activity,preview(entry));preview.setMaxLines(3);row.addView(preview);
            row.setClickable(true);row.setFocusable(true);row.setOnClickListener(v->{dialog.dismiss();details(activity,host,entry);});
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=PmUi.dp(activity,8);box.addView(row,params);
        }
        if(!entries.isEmpty())button(box,activity.getString(R.string.clipboard_clear),()->new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.clipboard_clear).setMessage(R.string.clipboard_clear_confirm)
                .setPositiveButton(R.string.common_word_delete,(d,w)->{try{store(activity,host).clear();dialog.dismiss();show(activity,host);}catch(Exception error){PmUi.showError(activity,error);}})
                .setNegativeButton(R.string.common_word_cancel,null).show());
        dialog.setContentView(PmUi.scroll(box));dialog.show();
    }
    private static String label(Activity activity,ProjectClipboard.Entry entry){return activity.getString(switch(entry.kind){
        case "EVENT"->R.string.clipboard_event;case "MORE_BLOCK"->R.string.clipboard_moreblock;case "XML"->R.string.clipboard_xml;default->R.string.clipboard_blocks;});}
    private static String preview(ProjectClipboard.Entry entry) {
        StringBuilder out=new StringBuilder();int count=0;
        for(BlockBean b:entry.blocks){if(count++==3)break;out.append(b.spec).append('\n');}
        for(ViewBean view:entry.views){if(count++==3)break;out.append(view.id).append(" → ").append(view.parent).append('\n');}
        return out.toString();
    }
    private static void details(Activity activity,Host host,ProjectClipboard.Entry entry) {
        LinearLayout box=PmUi.vertical(activity,16);TextView text=PmUi.secondary(activity,entry.detail());text.setTextIsSelectable(true);box.addView(text);
        var builder=new MaterialAlertDialogBuilder(activity).setTitle(label(activity,entry)).setView(PmUi.scroll(box))
                .setPositiveButton(R.string.clipboard_paste,(d,w)->paste(activity,host,entry,false))
                .setNegativeButton(R.string.common_word_cancel,(d,w)->show(activity,host))
                .setNeutralButton(R.string.common_word_delete,(d,w)->{
                    try{store(activity,host).remove(entry.id);show(activity,host);}catch(Exception error){PmUi.showError(activity,error);}
                });
        if(host.openEvent()!=null&&(entry.kind.equals("EVENT")||entry.kind.equals("MORE_BLOCK")))
            button(box,activity.getString(R.string.clipboard_paste_blocks),()->paste(activity,host,entry,true));
        builder.show();
    }
    private static void paste(Activity activity,Host host,ProjectClipboard.Entry entry,boolean asBlocks) {
        try {
            if(entry.kind.equals("XML")&&host.openEvent()!=null)throw new IllegalArgumentException(activity.getString(R.string.clipboard_open_designer));
            String destination=null;
            if(!asBlocks&&entry.kind.equals("MORE_BLOCK"))destination=pro.sketchware.importer.ImportReviewModel.baseName(entry.member.name);
            else if(!asBlocks&&entry.member!=null&&entry.member.event!=null&&entry.member.event.eventType!=EventBean.EVENT_TYPE_ACTIVITY)destination=entry.sourceId;
            else if(entry.kind.equals("XML")) {
                destination=host.selectedView();ViewBean selected=null;
                if(destination!=null)selected=host.model().c(host.file().getXmlName(),destination);
                if(selected==null||!ClipboardPastePlan.container(selected.type))destination="root";
            }
            if(destination!=null) {
                var input=PmUi.input(activity,activity.getString(entry.kind.equals("XML")?R.string.clipboard_container:R.string.clipboard_target),destination,false);
                var dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.clipboard_paste).setView(input)
                        .setPositiveButton(R.string.common_word_continue,null).setNegativeButton(R.string.common_word_cancel,null).create();
                dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
                    if(review(activity,host,entry,asBlocks,PmUi.value(input)))dialog.dismiss();
                }));dialog.show();
            } else review(activity,host,entry,asBlocks,null);
        }catch(Exception error){PmUi.showError(activity,error);}
    }
    private static boolean review(Activity activity,Host host,ProjectClipboard.Entry entry,boolean asBlocks,String destination) {
        try {
            host.sync();ProjectFileBean target=host.file();String targetJava=target.getJavaName(),targetXml=target.getXmlName();
            ClipboardPastePlan plan=ClipboardPastePlan.prepare(host.model(),target,entry,host.openId(),host.openEvent(),destination,asBlocks,
                    path->resource(host.project(),path).isFile());
            String text=activity.getString(R.string.clipboard_review_hint)+"\n\n"+String.join("\n",plan.review);
            if(!plan.warnings.isEmpty())text+="\n\n"+activity.getString(R.string.clipboard_manual_review)+"\n"+String.join("\n",new LinkedHashSet<>(plan.warnings));
            new MaterialAlertDialogBuilder(activity).setTitle(R.string.clipboard_review).setMessage(text)
                    .setPositiveButton(R.string.clipboard_paste,(d,w)->{
                        try {
                            host.sync();
                            if(!host.file().getJavaName().equals(targetJava)||!host.file().getXmlName().equals(targetXml))throw new IllegalStateException(activity.getString(R.string.clipboard_changed));
                            plan.apply(()->host.insert(plan.blocks));host.changed(plan);SketchwareUtil.toast(activity.getString(R.string.clipboard_pasted));
                        }catch(Exception error){PmUi.showError(activity,error);}
                    }).setNegativeButton(R.string.common_word_cancel,null).show();return true;
        }catch(Exception error){PmUi.showError(activity,error);return false;}
    }
    private static void copyActions(Activity activity,Host host) {
        List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        if(host.openEvent()!=null) {
            labels.add(activity.getString(R.string.clipboard_copy_blocks));actions.add(()->{
                try{host.sync();copy(activity,host,ProjectClipboard.blocks(host.model(),host.file(),host.openId(),host.openEvent(),host.model().a(host.file().getJavaName(),host.openId()+"_"+host.openEvent())));}
                catch(Exception error){PmUi.showError(activity,error);}
            });
        } else {
            labels.add(activity.getString(R.string.clipboard_copy_selected));actions.add(()->{
                try{if(host.selectedView()==null)throw new IllegalArgumentException(activity.getString(R.string.clipboard_select_view));copy(activity,host,ProjectClipboard.xml(host.model(),host.file(),host.selectedView()));}
                catch(Exception error){PmUi.showError(activity,error);}
            });
            labels.add(activity.getString(R.string.clipboard_copy_design));actions.add(()->{
                try{copy(activity,host,ProjectClipboard.xml(host.model(),host.file(),null));}catch(Exception error){PmUi.showError(activity,error);}
            });
        }
        labels.add(activity.getString(R.string.clipboard_copy_member));actions.add(()->memberPicker(activity,host));
        new MaterialAlertDialogBuilder(activity).setTitle(R.string.clipboard_copy_actions).setItems(labels.toArray(new String[0]),(d,w)->actions.get(w).run())
                .setNegativeButton(R.string.common_word_cancel,null).show();
    }
    private static void memberPicker(Activity activity,Host host) {
        try {
            host.sync();List<EventBean> members=new ArrayList<>();members.add(new EventBean(EventBean.EVENT_TYPE_ACTIVITY,-1,"onCreate","initializeLogic"));
            var events=host.model().i.get(host.file().getJavaName());if(events!=null)members.addAll(events);
            var more=host.model().g.get(host.file().getJavaName());if(more!=null)for(var item:more)members.add(new EventBean(EventBean.EVENT_TYPE_ETC,-1,item.first,"moreBlock"));
            String[] labels=members.stream().map(e->e.targetId+" · "+e.eventName).toArray(String[]::new);
            new MaterialAlertDialogBuilder(activity).setTitle(R.string.clipboard_copy_member).setItems(labels,(d,w)->copyMember(activity,host,members.get(w)))
                    .setNegativeButton(R.string.common_word_cancel,null).show();
        }catch(Exception error){PmUi.showError(activity,error);}
    }
    private static void button(LinearLayout box,String title,Runnable action) {
        MaterialButton button=new MaterialButton(box.getContext(),null,com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(title);button.setOnClickListener(v->action.run());box.addView(button,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    }
    private static void captureResources(String project,ProjectClipboard.Entry entry) {
        for(String type:List.of("images","sounds","fonts")) {
            File dir=resource(project,type+"/");File[] files=dir.listFiles();if(files==null)continue;
            for(File file:files)if(file.isFile()) {
                String name=file.getName();int dot=name.lastIndexOf('.');if(dot>0)name=name.substring(0,dot);
                entry.resources.put(type+"/"+name,type+"/"+file.getName());
            }
        }
    }
    private static File resource(String project,String relative) {
        if(relative==null||!relative.matches("(?:images|sounds|fonts)/[^/\\\\]*")||relative.contains(".."))return new File("/invalid-clipboard-resource");
        String[] parts=relative.split("/",2);File root=switch(parts[0]){
            case "images"->new File(a.a.a.wq.g(),project);case "sounds"->new File(a.a.a.wq.t(),project);default->new File(a.a.a.wq.d(),project);};
        return parts.length==1?root:new File(root,parts[1]);
    }
}
