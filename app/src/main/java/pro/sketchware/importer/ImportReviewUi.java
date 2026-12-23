package pro.sketchware.importer;

import android.app.Activity;
import a.a.a.jC;
import android.content.Intent;
import android.view.View;
import android.widget.*;
import com.besome.sketch.beans.ProjectFileBean;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.*;
import pro.sketchware.R;
import static pro.sketchware.importer.ImportReviewModel.*;

/** Shared phone/GitHub/code-import review, per-member selection and actionable report. */
public final class ImportReviewUi {
    private ImportReviewUi(){}
    public interface Apply { void run(Map<String,Set<String>> choices)throws Exception; }
    public static final class ReportScreen {
        public final ProjectFileBean file;
        public final List<Item> items;
        public final List<String> warnings;
        public ReportScreen(ProjectFileBean file,List<Item> items,List<String> warnings){this.file=file;this.items=items;this.warnings=warnings;}
    }
    private static LinearLayout content(Activity a){LinearLayout c=new LinearLayout(a);c.setOrientation(LinearLayout.VERTICAL);int p=(int)(16*a.getResources().getDisplayMetrics().density);c.setPadding(p,p,p,p);return c;}
    private static ScrollView scroll(Activity a,LinearLayout c){ScrollView s=new ScrollView(a);s.addView(c);return s;}
    private static void text(Activity a,LinearLayout c,String s){TextView t=new TextView(a);t.setText(s);t.setTextIsSelectable(true);t.setPadding(0,12,0,8);c.addView(t);}
    private static void detail(Activity a,String title,String value){TextView t=new TextView(a);t.setText(value);t.setTextIsSelectable(true);t.setPadding(24,16,24,16);ScrollView s=new ScrollView(a);s.addView(t);new MaterialAlertDialogBuilder(a).setTitle(title).setView(s).setPositiveButton(android.R.string.ok,null).show();}
    private static String status(Activity a,Status s){return a.getString(switch(s){case ADD->R.string.import_review_add;case UPDATE->R.string.import_review_update;case CONFLICT->R.string.import_review_conflict;case LOCAL_ONLY->R.string.import_review_local;case SAME->R.string.import_review_same;case REMOVED->R.string.import_review_removed;});}
    public static void review(Activity a,List<ImportReviewStore.Screen> screens,Apply apply){
        LinearLayout c=content(a);text(a,c,a.getString(R.string.import_review_explanation));
        Map<String,Set<String>> choices=new LinkedHashMap<>();
        for(var screen:screens){
            String name=screen.file.getJavaName();Set<String> selected=new LinkedHashSet<>();choices.put(name,selected);
            text(a,c,name);
            for(Change change:screen.changes){
                Item item=change.item();LinearLayout row=new LinearLayout(a);row.setOrientation(LinearLayout.VERTICAL);
                MaterialCheckBox check=new MaterialCheckBox(a);check.setText(status(a,change.status)+" · "+item.label());check.setEnabled(change.selectable());
                if(change.selectedByDefault())selected.add(item.id);check.setChecked(change.selectedByDefault());
                check.setOnCheckedChangeListener((b,on)->{if(on)selected.add(item.id);else selected.remove(item.id);});row.addView(check);
                MaterialButton details=new MaterialButton(a,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);details.setText(R.string.import_review_diff);
                details.setOnClickListener(v->detail(a,item.label(),change.detail()));row.addView(details);c.addView(row);
            }
            for(String warning:screen.result.warnings)text(a,c,"⚠ "+warning);
        }
        var dialog=new MaterialAlertDialogBuilder(a).setTitle(R.string.import_review_title).setView(scroll(a,c))
                .setNegativeButton(R.string.common_word_cancel,null).setPositiveButton(R.string.import_review_apply,null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(-1).setOnClickListener(v->{
            int count=0,conflicts=0;for(var screen:screens)for(Change x:screen.changes)if(choices.get(screen.file.getJavaName()).contains(x.item().id)){count++;if(x.status==Status.CONFLICT)conflicts++;}
            if(count==0){
                try{apply.run(choices);dialog.dismiss();}catch(Exception error){detail(a,a.getString(R.string.import_review_failed),String.valueOf(error.getMessage()));}
                return;
            }
            new MaterialAlertDialogBuilder(a).setTitle(R.string.import_review_apply)
                    .setMessage(a.getString(R.string.import_review_confirm,count,conflicts))
                    .setNegativeButton(R.string.common_word_cancel,null).setPositiveButton(R.string.import_review_apply,(d,w)->{
                        try{apply.run(choices);dialog.dismiss();}catch(Exception error){detail(a,a.getString(R.string.import_review_failed),String.valueOf(error.getMessage()));}
                    }).show();
        }));dialog.show();
    }
    /** Before import: read-only destinations/reasons. After import: rows open the actual editor target. */
    public static androidx.appcompat.app.AlertDialog inventory(Activity a,String scId,List<ReportScreen> screens,Runnable proceed){
        LinearLayout c=content(a);text(a,c,a.getString(scId==null?R.string.import_review_preview_note:R.string.import_review_report_note));
        for(ReportScreen screen:screens){
            text(a,c,screen.file.getJavaName());
            for(Item item:screen.items){
                LinearLayout row=new LinearLayout(a);row.setOrientation(LinearLayout.VERTICAL);
                MaterialButton open=new MaterialButton(a);open.setText(item.label());row.addView(open);
                open.setOnClickListener(v->{if(scId==null||item.kind.equals("SourceFile")||item.kind.equals("Import")||item.kind.equals("VariableOrder"))detail(a,item.label(),item.reason+"\n\n"+item.detail());else jump(a,scId,screen.file,item,null);});
                MaterialButton info=new MaterialButton(a,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);info.setText(R.string.import_review_reason);
                info.setOnClickListener(v->detail(a,item.label(),item.reason+"\n\n"+item.detail()));row.addView(info);c.addView(row);
                if(item.kind.equals("MoreBlock")&&baseName(item.name).equals(JavaLogicConverter.MEMBERS_MOREBLOCK))for(var b:item.blocks){
                    String source=b.parameters==null||b.parameters.isEmpty()?b.spec:b.parameters.get(0);String first=source.split("\n",2)[0];if(first.length()>120)first=first.substring(0,120)+"…";
                    MaterialButton raw=new MaterialButton(a,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);raw.setText(a.getString(R.string.import_review_source)+" · "+first);c.addView(raw);
                    String blockId=b.id;raw.setOnClickListener(v->{if(scId==null)detail(a,a.getString(R.string.import_review_source),source+"\n\n"+item.reason);else jump(a,scId,screen.file,item,blockId);});
                }
            }
            for(String warning:screen.warnings)text(a,c,"⚠ "+warning);
        }
        var builder=new MaterialAlertDialogBuilder(a).setTitle(scId==null?R.string.import_review_preview:R.string.import_review_report).setView(scroll(a,c)).setNegativeButton(R.string.common_word_cancel,null);
        if(proceed!=null)builder.setPositiveButton(R.string.common_word_import,(d,w)->proceed.run());return builder.show();
    }
    public static void savedReport(Activity a,String scId,ProjectFileBean only){
        try{
            ImportReviewStore store=new ImportReviewStore(scId);List<ReportScreen> screens=new ArrayList<>();
            for(ProjectFileBean f:ImportProjectAccess.files(scId))if((only==null||only.getJavaName().equals(f.getJavaName()))&&store.state.reports.containsKey(f.getJavaName()))screens.add(new ReportScreen(f,store.state.reports.get(f.getJavaName()),store.state.warnings.getOrDefault(f.getJavaName(),Collections.emptyList())));
            if(screens.isEmpty()){detail(a,a.getString(R.string.import_review_report),a.getString(R.string.import_review_no_report));return;}inventory(a,scId,screens,null);
        }catch(Exception e){detail(a,a.getString(R.string.import_review_failed),String.valueOf(e.getMessage()));}
    }
    private static void jump(Activity activity,String sc,ProjectFileBean file,Item item,String blockId){
        Item actual;
        try { actual=index(capture(ImportProjectAccess.model(sc),file.getJavaName())).get(item.id); }
        catch(Exception error){detail(activity,item.label(),String.valueOf(error.getMessage()));return;}
        if(actual==null){detail(activity,item.label(),activity.getString(R.string.import_review_not_applied)+"\n\n"+item.detail());return;}
        if(blockId!=null){
            String wanted=null;
            for(var b:item.blocks)if(blockId.equals(b.id))wanted=JSON.toJson(b.parameters);
            blockId=null;
            for(var b:actual.blocks)if(wanted!=null&&wanted.equals(JSON.toJson(b.parameters))){blockId=b.id;break;}
        }
        item=actual;
        Target target=destination(item);
        if(target==null)return;
        // Reports also open from the project list/GitHub importer. Load/reuse the Design project
        // before opening LogicEditor, so its managers, save lifecycle and resource scope exist.
        android.os.Bundle open=new android.os.Bundle();
        open.putString("java",file.getJavaName());open.putString("target",target.id);open.putString("event",target.event);
        open.putString("error",item.label());
        if(target.variableTag!=null){open.putString("import_focus_value",target.variableTag);open.putString("import_focus_item",item.label());open.putInt("import_focus_category",target.paletteCategory);}
        if(blockId!=null)open.putString("block",blockId);
        Intent intent=new Intent(activity,com.besome.sketch.design.DesignActivity.class).putExtra("sc_id",sc)
                .putExtra(com.besome.sketch.design.DesignActivity.EXTRA_OPEN_BLOCK,open)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        activity.startActivity(intent);
    }
}
