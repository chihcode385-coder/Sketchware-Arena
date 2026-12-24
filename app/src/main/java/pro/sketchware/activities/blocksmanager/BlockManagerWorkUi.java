package pro.sketchware.activities.blocksmanager;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.text.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import pro.sketchware.R;

/** Search and serial folder testing are local. Sending chosen failures to AI is a separate explicit action. */
public final class BlockManagerWorkUi {
    public interface Reader {BlockManagerState read()throws Exception;}
    private static final Map<Activity,List<Runnable>> CANCEL=new WeakHashMap<>();
    private static void register(Activity a,Runnable r){CANCEL.computeIfAbsent(a,k->new ArrayList<>()).add(r);}
    public static void destroy(Activity a){var jobs=CANCEL.remove(a);if(jobs!=null)for(var cancel:jobs)cancel.run();}
    private static boolean alive(Activity a){return !a.isFinishing()&&!a.isDestroyed();}
    private static void error(Activity a,Exception e){if(alive(a))new MaterialAlertDialogBuilder(a).setMessage(String.valueOf(e.getMessage())).setPositiveButton(android.R.string.ok,null).show();}
    public static void search(Activity a,BlockManagerState snapshot,Consumer<String> edit){
        var box=BlockManagerDialogs.column(a);EditText input=new EditText(a);input.setHint(R.string.block_search_hint);input.setSingleLine(true);box.addView(input);
        CheckBox recycle=new CheckBox(a);recycle.setText(R.string.block_search_recycle);box.addView(recycle);TextView count=new TextView(a);count.setText(R.string.block_search_limit);box.addView(count);
        ListView list=new ListView(a);box.addView(list,new LinearLayout.LayoutParams(-1,BlockManagerDialogs.dp(a,360)));
        ArrayList<BlockManagerTools.Hit> hits=new ArrayList<>();ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,new ArrayList<>());list.setAdapter(adapter);
        AtomicInteger generation=new AtomicInteger();AtomicReference<Thread> worker=new AtomicReference<>();Handler handler=new Handler(Looper.getMainLooper());
        AlertDialog dialog=new MaterialAlertDialogBuilder(a).setTitle(R.string.block_search_title).setView(box).setNegativeButton(R.string.common_word_cancel,null).show();
        Runnable cancel=()->{generation.incrementAndGet();handler.removeCallbacksAndMessages(null);Thread thread=worker.get();if(thread!=null)thread.interrupt();};register(a,cancel);
        Runnable request=()->{int turn=generation.incrementAndGet();Thread old=worker.get();if(old!=null)old.interrupt();handler.removeCallbacksAndMessages(null);
            String query=input.getText().toString();boolean include=recycle.isChecked();handler.postDelayed(()->{
                Thread thread=new Thread(()->{var result=BlockManagerTools.search(snapshot.blocks,query,include,200);a.runOnUiThread(()->{
                    if(!alive(a)||!dialog.isShowing()||generation.get()!=turn)return;hits.clear();hits.addAll(result);adapter.clear();for(var hit:hits)adapter.add(hit.toString());adapter.notifyDataSetChanged();count.setText(a.getString(R.string.block_search_count,hits.size()));
                });},"block-content-search");worker.set(thread);thread.start();
            },250);
        };
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int af){}public void onTextChanged(CharSequence s,int st,int b,int c){request.run();}public void afterTextChanged(Editable e){}});recycle.setOnCheckedChangeListener((v,on)->request.run());
        list.setOnItemClickListener((p,v,i,id)->{String name=hits.get(i).name;dialog.dismiss();edit.accept(name);});dialog.setOnDismissListener(d->{cancel.run();var jobs=CANCEL.get(a);if(jobs!=null)jobs.remove(cancel);});
    }
    public static void testFolder(Activity a,String blocksPath,List<HashMap<String,Object>> blocks,Reader reader){
        if(blocks.isEmpty()){Toast.makeText(a,R.string.block_batch_empty,Toast.LENGTH_SHORT).show();return;}
        var box=BlockManagerDialogs.column(a);TextView status=new TextView(a);status.setText(a.getString(R.string.block_batch_progress,0,blocks.size()));box.addView(status);ProgressBar progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(blocks.size());box.addView(progress);
        AtomicBoolean cancel=new AtomicBoolean();AtomicReference<Thread> worker=new AtomicReference<>();
        AlertDialog dialog=new MaterialAlertDialogBuilder(a).setTitle(R.string.block_batch_title).setView(box).setCancelable(false)
                .setNegativeButton(R.string.block_batch_stop,null).show();
        Runnable stop=()->{cancel.set(true);Thread thread=worker.get();if(thread!=null)thread.interrupt();};register(a,stop);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{stop.run();dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);status.setText(R.string.block_batch_stopping);});
        android.content.Context app=a.getApplicationContext();
        Thread thread=new Thread(()->{
            var report=BlockBatchRunner.run(blocks,cancel,b->BlockTester.test(app,b,null),(done,total,entry)->a.runOnUiThread(()->{if(alive(a)&&dialog.isShowing()){progress.setProgress(done);status.setText(a.getString(R.string.block_batch_progress,done,total)+"\n"+entry.name+" · "+entry.state);}}));
            a.runOnUiThread(()->{var jobs=CANCEL.get(a);if(jobs!=null)jobs.remove(stop);if(!alive(a))return;dialog.dismiss();showReport(a,blocksPath,report,blocks.size(),cancel.get(),reader);});
        },"folder-block-tests");worker.set(thread);thread.start();
    }
    private static void showReport(Activity a,String path,List<BlockBatchRunner.Entry> report,int total,boolean cancelled,Reader reader){
        int ok=0,errors=0,skipped=0;List<String> rows=new ArrayList<>();for(var e:report){if("ok".equals(e.state))ok++;else if("errors".equals(e.state))errors++;else skipped++;rows.add(e.name+" · "+e.state);}
        String title=a.getString(R.string.block_batch_result,ok,errors,skipped)+(cancelled?" · "+a.getString(R.string.block_batch_cancelled):"");
        new MaterialAlertDialogBuilder(a).setTitle(title).setItems(rows.toArray(new String[0]),(d,i)->{
            var e=report.get(i);new MaterialAlertDialogBuilder(a).setTitle(e.name+" · "+e.state).setMessage(e.errors.isEmpty()?a.getString(R.string.block_batch_compile_only):e.errors).setPositiveButton(android.R.string.ok,(dd,w)->showReport(a,path,report,total,cancelled,reader)).show();
        }).setNegativeButton(android.R.string.ok,null).setNeutralButton(R.string.block_batch_fix_selected,(d,w)->selectFailures(a,path,report,reader)).show();
    }
    private static void selectFailures(Activity a,String path,List<BlockBatchRunner.Entry> report,Reader reader){
        try{
            var failures=BlockBatchRunner.failedUnchanged(report,reader.read().blocks);
            if(failures.isEmpty()){Toast.makeText(a,R.string.block_batch_no_current_failures,Toast.LENGTH_LONG).show();return;}
            boolean[] selected=new boolean[failures.size()];Arrays.fill(selected,false);
            new MaterialAlertDialogBuilder(a).setTitle(R.string.block_batch_fix_selected).setMultiChoiceItems(failures.stream().map(e->e.name).toArray(String[]::new),selected,(d,i,on)->selected[i]=on)
                    .setNegativeButton(R.string.common_word_cancel,null).setPositiveButton(R.string.block_ai_fix_with_ai,(d,w)->{
                        try{List<BlockBatchRunner.Entry> chosen=new ArrayList<>();for(int i=0;i<selected.length;i++)if(selected[i])chosen.add(failures.get(i));
                            chosen=BlockBatchRunner.failedUnchanged(chosen,reader.read().blocks);if(chosen.isEmpty()){Toast.makeText(a,R.string.block_batch_no_current_failures,Toast.LENGTH_LONG).show();return;}
                            AiBlockChatActivity.startBatchFix(a,path,chosen);
                        }catch(Exception e){error(a,e);}
                    }).show();
        }catch(Exception e){error(a,e);}
    }
}
