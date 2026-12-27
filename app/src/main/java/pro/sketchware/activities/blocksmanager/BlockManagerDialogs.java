package pro.sketchware.activities.blocksmanager;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.*;
import java.util.function.Consumer;
import pro.sketchware.R;

/** Detailed local import review and code diff. Checking an active collision always opens its comparison. */
public final class BlockManagerDialogs {
    private BlockManagerDialogs(){}
    static int dp(Activity a,int n){return (int)(n*a.getResources().getDisplayMetrics().density+.5f);}
    static LinearLayout column(Activity a){var box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(a,16),dp(a,8),dp(a,16),dp(a,8));return box;}
    public static void review(Activity a,List<BlockImportSelection.Item> items,boolean folder,Consumer<Map<String,String>> commit){
        LinearLayout box=column(a);TextView hint=new TextView(a);hint.setText(R.string.block_review_hint);box.addView(hint);
        EditText search=new EditText(a);search.setSingleLine(true);search.setHint(R.string.block_review_filter);box.addView(search);
        TextView summary=new TextView(a);box.addView(summary);ListView list=new ListView(a);box.addView(list,new LinearLayout.LayoutParams(-1,dp(a,360)));
        List<BlockImportSelection.Item> shown=new ArrayList<>(items);
        Runnable count=()->summary.setText(a.getString(R.string.block_review_selected,BlockImportSelection.decisions(items).size(),items.size()));
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return shown.size();}public Object getItem(int i){return shown.get(i);}public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                var item=shown.get(i);LinearLayout row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(a,6),0,dp(a,6));
                CheckBox check=new CheckBox(a);check.setChecked(!BlockImportSelection.SKIP.equals(item.action));check.setEnabled(!item.protectedName&&!item.ambiguousName);row.addView(check);
                TextView text=new TextView(a);text.setText(item.name+"\n"+status(a,item)+" · "+action(a,item.action)+(item.path.isEmpty()?"":"\n"+item.path));text.setPadding(dp(a,6),0,0,0);row.addView(text,new LinearLayout.LayoutParams(0,-2,1));
                Runnable inspect=()->{
                    if(item.ambiguousName){new MaterialAlertDialogBuilder(a).setTitle(item.name).setMessage(a.getString(R.string.block_review_ambiguous_hint,item.matches)).setPositiveButton(android.R.string.ok,null).show();return;}
                    if(item.protectedName){compare(a,item.current==null?Map.of():item.current,item.incoming,null,null);return;}
                    compare(a,item.current==null?Map.of():item.current,item.incoming,()->{item.action="existing".equals(item.status)?BlockImportSelection.UPDATE:BlockImportSelection.IMPORT;notifyDataSetChanged();count.run();},
                            folder&&"existing".equals(item.status)?()->{item.action=BlockImportSelection.MOVE;notifyDataSetChanged();count.run();}:null);
                };
                row.setOnClickListener(v->inspect.run());
                check.setOnCheckedChangeListener((v,on)->{
                    if(!on)item.action=BlockImportSelection.SKIP;
                    else if("existing".equals(item.status)){check.setOnCheckedChangeListener(null);check.setChecked(false);inspect.run();}
                    else item.action=BlockImportSelection.IMPORT;
                    count.run();
                });return row;
            }
        };
        list.setAdapter(adapter);search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int af){}public void onTextChanged(CharSequence s,int st,int before,int count){String q=s.toString().toLowerCase(Locale.ROOT);shown.clear();for(var item:items)if((item.name+" "+item.path+" "+item.status).toLowerCase(Locale.ROOT).contains(q))shown.add(item);adapter.notifyDataSetChanged();}public void afterTextChanged(Editable e){}});
        AlertDialog dialog=new MaterialAlertDialogBuilder(a).setTitle(R.string.block_review_title).setView(box)
                .setNegativeButton(R.string.common_word_cancel,null).setNeutralButton(R.string.block_review_safe_all,null)
                .setPositiveButton(R.string.common_word_import,null).create();
        dialog.setOnShowListener(d->{
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{for(var item:items)if(!item.protectedName&&!item.ambiguousName&&!"existing".equals(item.status))item.action=BlockImportSelection.IMPORT;adapter.notifyDataSetChanged();count.run();});
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{var actions=BlockImportSelection.decisions(items);if(actions.isEmpty()&&!items.isEmpty()){Toast.makeText(a,R.string.block_review_none,Toast.LENGTH_SHORT).show();return;}commit.accept(actions);dialog.dismiss();});
        });count.run();dialog.show();
    }
    private static String status(Activity a,BlockImportSelection.Item item){return a.getString(switch(item.status){case "new"->R.string.block_review_new;case "restore"->R.string.block_review_restore;case "protected"->R.string.block_review_protected;case "ambiguous"->R.string.block_review_ambiguous;default->R.string.block_review_existing;});}
    private static String action(Activity a,String action){return a.getString(switch(action){case BlockImportSelection.UPDATE->R.string.block_review_update;case BlockImportSelection.MOVE->R.string.block_folder_restore_existing;case BlockImportSelection.IMPORT->R.string.common_word_import;default->R.string.block_review_skip;});}
    public static void compare(Activity a,Map<String,Object> current,Map<String,Object> incoming,Runnable useImported,Runnable useExisting){
        TextView text=new TextView(a);text.setTypeface(Typeface.MONOSPACE);text.setTextIsSelectable(true);text.setTextSize(12);text.setPadding(dp(a,12),dp(a,8),dp(a,12),dp(a,8));text.setText(R.string.block_diff_loading);
        ScrollView scroll=new ScrollView(a);HorizontalScrollView horizontal=new HorizontalScrollView(a);horizontal.addView(text);scroll.addView(horizontal);
        MaterialAlertDialogBuilder builder=new MaterialAlertDialogBuilder(a).setTitle(R.string.block_diff_title).setView(scroll).setNegativeButton(R.string.common_word_cancel,null);
        if(useImported!=null)builder.setPositiveButton(R.string.block_diff_use_imported,(d,w)->useImported.run());else builder.setPositiveButton(android.R.string.ok,null);
        if(useExisting!=null)builder.setNeutralButton(R.string.block_folder_restore_existing,(d,w)->new MaterialAlertDialogBuilder(a)
                .setTitle(R.string.block_folder_restore_existing).setMessage(R.string.block_folder_move_existing_warning)
                .setNegativeButton(R.string.common_word_cancel,null).setPositiveButton(R.string.common_word_import,(dd,ww)->useExisting.run()).show());
        AlertDialog dialog=builder.show();if(useImported!=null)dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        new Thread(()->{String diff=BlockManagerTools.diff(current,incoming);a.runOnUiThread(()->{
            if(a.isFinishing()||a.isDestroyed()||!dialog.isShowing())return;SpannableString colored=new SpannableString(diff);int start=0;
            for(String line:diff.split("\n",-1)){if(line.startsWith("+")||line.startsWith("-"))colored.setSpan(new ForegroundColorSpan(line.startsWith("+")?0xff258a45:0xffce4545),start,start+line.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);start+=line.length()+1;}
            text.setText(colored);if(useImported!=null)dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
        });},"block-local-diff").start();
    }
}
