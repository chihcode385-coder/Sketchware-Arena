package pro.sketchware.refactor;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.editor.LogicEditorActivity;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;
import java.io.File;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import a.a.a.jC;
import pro.sketchware.R;
import pro.sketchware.projects.manager.PmUi;
import pro.sketchware.refactor.ProjectUsageIndex.*;
import pro.sketchware.utility.SketchwarePaths;

/** Project-wide, offline reference explorer hosted by the already-unlocked editor. No model loaders or writes. */
public final class ProjectUsageUi {
    private ProjectUsageUi() { }
    public static void show(Activity activity,String project){new Session(activity,project).show();}
    public static void showForSymbol(Activity activity,String project,String screen,Kind kind,String name){
        Session session=new Session(activity,project);session.screen=screen;session.kind=kind;session.initialQuery=name==null?"":name;
        session.initialSymbol=ProjectUsageIndex.key(screen,kind,session.initialQuery);session.show();
    }
    private static final class Row {
        final String title,detail;final Runnable open;
        Row(String title,String detail,Runnable open){this.title=title;this.detail=detail;this.open=open;}
    }
    private static final class Rows extends RecyclerView.Adapter<Rows.Holder>{
        List<Row> rows=Collections.emptyList();
        void set(List<Row> next){rows=next;notifyDataSetChanged();}
        @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent,int type){
            LinearLayout row=PmUi.vertical(parent.getContext(),16);row.setPadding(PmUi.dp(parent.getContext(),16),PmUi.dp(parent.getContext(),10),PmUi.dp(parent.getContext(),16),PmUi.dp(parent.getContext(),10));
            row.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
            android.util.TypedValue ripple=new android.util.TypedValue();parent.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true);row.setBackgroundResource(ripple.resourceId);
            TextView title=PmUi.text(parent.getContext(),"",15,true),detail=PmUi.secondary(parent.getContext(),"");title.setTypeface(Typeface.MONOSPACE);row.addView(title);row.addView(detail);return new Holder(row,title,detail);
        }
        @Override public void onBindViewHolder(@NonNull Holder holder,int position){
            Row row=rows.get(position);holder.title.setText(row.title);holder.detail.setText(row.detail);holder.itemView.setEnabled(row.open!=null);
            holder.itemView.setOnClickListener(v->{if(row.open!=null)row.open.run();});holder.itemView.setFocusable(row.open!=null);
        }
        @Override public int getItemCount(){return rows.size();}
        static final class Holder extends RecyclerView.ViewHolder{
            final TextView title,detail;Holder(View root,TextView title,TextView detail){super(root);this.title=title;this.detail=detail;}
        }
    }
    private static final class Session {
        final Activity activity;final String project;final AtomicInteger generation=new AtomicInteger();
        BottomSheetDialog dialog;ProjectUsageIndex index;Rows rows=new Rows();TextView summary;EditText search;
        LinearProgressIndicator progress;MaterialButton screenButton,kindButton,refresh,export;
        String screen,initialSymbol,initialQuery="";Kind kind;final android.os.Handler searchHandler=new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable applyQuery=this::fill;
        Session(Activity activity,String project){this.activity=activity;this.project=project;}
        boolean alive(){return !activity.isFinishing()&&!activity.isDestroyed()&&dialog!=null&&dialog.isShowing();}
        boolean current(){return project!=null&&jC.a!=null&&jC.b!=null&&project.equals(jC.a.a)&&project.equals(jC.b.e);}
        void show(){
            if(!current()){error(new IllegalArgumentException(activity.getString(R.string.usage_reopen)));return;}
            dialog=new BottomSheetDialog(activity);LinearLayout root=PmUi.vertical(activity,12);
            LinearLayout heading=new LinearLayout(activity);heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.addView(PmUi.text(activity,activity.getString(R.string.usage_title),20,true),new LinearLayout.LayoutParams(0,-2,1));
            MaterialButton close=button(R.string.common_word_close);close.setOnClickListener(v->dialog.dismiss());heading.addView(close);root.addView(heading);
            TextView warning=PmUi.secondary(activity,activity.getString(R.string.usage_scope));root.addView(warning);
            TextInputLayout input=PmUi.input(activity,activity.getString(R.string.usage_search),null,false);search=input.getEditText();search.setSingleLine(true);search.setText(initialQuery);root.addView(input);
            LinearLayout filters=new LinearLayout(activity);screenButton=button(R.string.usage_all_screens);kindButton=button(R.string.usage_all_kinds);
            filters.addView(screenButton,new LinearLayout.LayoutParams(0,-2,1));filters.addView(kindButton,new LinearLayout.LayoutParams(0,-2,1));root.addView(filters);
            screenButton.setOnClickListener(v->chooseScreen());kindButton.setOnClickListener(v->chooseKind());
            LinearLayout actions=new LinearLayout(activity);refresh=button(R.string.usage_refresh);export=button(R.string.usage_export);
            actions.addView(refresh,new LinearLayout.LayoutParams(0,-2,1));actions.addView(export,new LinearLayout.LayoutParams(0,-2,1));root.addView(actions);
            refresh.setOnClickListener(v->reload());export.setOnClickListener(v->confirmExport());
            progress=new LinearProgressIndicator(activity);progress.setIndeterminate(true);root.addView(progress);
            summary=PmUi.secondary(activity,"");root.addView(summary);
            RecyclerView list=new RecyclerView(activity);list.setLayoutManager(new LinearLayoutManager(activity));list.setAdapter(rows);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
            search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){searchHandler.removeCallbacks(applyQuery);searchHandler.postDelayed(applyQuery,180);}public void afterTextChanged(Editable s){}});
            dialog.setContentView(root);root.getLayoutParams().height=(int)(activity.getResources().getDisplayMetrics().heightPixels*0.9f);
            dialog.setOnDismissListener(d->{searchHandler.removeCallbacks(applyQuery);generation.incrementAndGet();index=null;rows.set(Collections.emptyList());});
            dialog.setOnShowListener(d->{dialog.getBehavior().setSkipCollapsed(true);dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);root.post(this::reload);});dialog.show();
        }
        MaterialButton button(int text){MaterialButton button=new MaterialButton(activity);button.setText(text);button.setAllCaps(false);return button;}
        void busy(boolean loading){progress.setVisibility(loading?View.VISIBLE:View.GONE);refresh.setEnabled(!loading);export.setEnabled(!loading&&index!=null);screenButton.setEnabled(!loading&&index!=null);kindButton.setEnabled(!loading&&index!=null);}
        void reload(){
            if(!alive())return;int mine=generation.incrementAndGet();index=null;rows.set(Collections.emptyList());busy(true);summary.setText(R.string.usage_indexing);
            try {
                if(!current())throw new IllegalArgumentException(activity.getString(R.string.usage_reopen));
                Snapshot snapshot=ProjectUsageCapture.capture(jC.a,jC.b);
                PmUi.EXECUTOR.execute(()->{
                    try {
                        ProjectUsageIndex next=ProjectUsageIndex.build(snapshot,()->generation.get()!=mine);
                        activity.runOnUiThread(()->{if(!alive()||generation.get()!=mine)return;index=next;if(screen!=null&&!next.screens().contains(screen))screen=null;updateFilters();busy(false);fill();
                            if(initialSymbol!=null){Symbol selected=next.symbol(initialSymbol);initialSymbol=null;if(selected!=null)showSymbol(selected);}
                        });
                    }catch(CancellationException ignored){}catch(Exception e){activity.runOnUiThread(()->failure(mine,e));}
                });
            }catch(Exception e){failure(mine,e);}
        }
        void failure(int mine,Exception e){if(!alive()||generation.get()!=mine)return;busy(false);summary.setText(R.string.usage_failed);error(e);}
        void fill(){
            if(index==null)return;List<Row> next=new ArrayList<>();
            for(Symbol s:index.filter(search.getText().toString(),screen,kind)){
                int exact=0,text=0;for(Reference r:index.references(s))if(s.kind!=Kind.BLOCK_OPCODE||screen==null||r.screen.equals(screen)){if(r.evidence==Evidence.POSSIBLE_TEXT)text++;else exact++;}
                String scope=s.kind==Kind.BLOCK_OPCODE?activity.getString(R.string.usage_project_opcode):s.screen;
                next.add(new Row(s.name,scope+" · "+kindName(s.kind)+"\n"+activity.getString(R.string.usage_counts,exact,text),()->showSymbol(s)));
            }
            rows.set(next);summary.setText(activity.getString(R.string.usage_summary,index.screenCount,index.blockCount,next.size())+(next.isEmpty()?"\n"+activity.getString(R.string.usage_empty):""));
        }
        void updateFilters(){screenButton.setText(screen==null?activity.getString(R.string.usage_all_screens):screen);kindButton.setText(kind==null?activity.getString(R.string.usage_all_kinds):kindName(kind));}
        void chooseScreen(){
            if(index==null)return;List<String> labels=new ArrayList<>();labels.add(activity.getString(R.string.usage_all_screens));labels.addAll(index.screens());
            new MaterialAlertDialogBuilder(activity).setTitle(R.string.usage_screen).setItems(labels.toArray(new String[0]),(d,w)->{screen=w==0?null:labels.get(w);updateFilters();fill();}).show();
        }
        void chooseKind(){
            String[] labels=new String[Kind.values().length+1];labels[0]=activity.getString(R.string.usage_all_kinds);for(Kind k:Kind.values())labels[k.ordinal()+1]=kindName(k);
            new MaterialAlertDialogBuilder(activity).setTitle(R.string.usage_kind).setItems(labels,(d,w)->{kind=w==0?null:Kind.values()[w-1];updateFilters();fill();}).show();
        }
        String kindName(Kind kind){return activity.getString(switch(kind){case VARIABLE->R.string.refactor_filter_variables;case LIST->R.string.refactor_filter_lists;case MORE_BLOCK->R.string.refactor_filter_moreblocks;case VIEW->R.string.usage_views;case COMPONENT->R.string.usage_components;case BLOCK_OPCODE->R.string.usage_opcodes;});}
        String evidence(Reference r){return activity.getString(switch(r.evidence){case STRUCTURED->R.string.usage_structured;case EVENT_TARGET->R.string.usage_event_target;case POSSIBLE_TEXT->R.string.usage_possible_text;});}
        String location(Reference r){return r.screen+" / "+r.eventKey+(r.blockId.isEmpty()?"":" · #"+r.blockId);}
        void showSymbol(Symbol symbol){
            if(index==null)return;LinearLayout content=PmUi.vertical(activity,8);content.addView(PmUi.secondary(activity,activity.getString(R.string.usage_reference_warning)));
            MaterialCheckBox possible=new MaterialCheckBox(activity);possible.setText(R.string.usage_show_text);possible.setChecked(true);content.addView(possible);
            TextView count=PmUi.secondary(activity,"");content.addView(count);Rows detailRows=new Rows();RecyclerView list=list(detailRows);content.addView(list,new LinearLayout.LayoutParams(-1,listHeight()));
            Runnable fill=()->{
                if(index==null)return;List<Row> next=new ArrayList<>();for(Reference r:index.references(symbol)){
                    if(symbol.kind==Kind.BLOCK_OPCODE&&screen!=null&&!screen.equals(r.screen))continue;if(!possible.isChecked()&&r.evidence==Evidence.POSSIBLE_TEXT)continue;
                    next.add(new Row(location(r),evidence(r)+"\n"+r.snippet+(r.navigable?"":"\n"+activity.getString(R.string.usage_cannot_open)),r.navigable?()->open(r):null));
                }
                detailRows.set(next);count.setText(activity.getString(R.string.usage_locations,next.size())+(next.isEmpty()?"\n"+activity.getString(R.string.usage_empty):""));
            };
            possible.setOnCheckedChangeListener((b,on)->fill.run());fill.run();
            MaterialAlertDialogBuilder builder=new MaterialAlertDialogBuilder(activity).setTitle(symbol.name+" · "+kindName(symbol.kind)).setView(content).setNegativeButton(R.string.common_word_close,null);
            if(symbol.kind!=Kind.BLOCK_OPCODE)builder.setPositiveButton(R.string.rename_title,(d,w)->ProjectRenameUi.show(activity,project,symbol,()->{
                dialog.dismiss();
                if(activity instanceof com.besome.sketch.design.DesignActivity design)design.onProjectRenamed();
                else if(activity instanceof BlockRefactorActivity refactor)refactor.onProjectRenamed();
            }));
            if(symbol.kind==Kind.MORE_BLOCK)builder.setNeutralButton(R.string.usage_hierarchy,(d,w)->hierarchy(symbol));builder.show();
        }
        void hierarchy(Symbol symbol){
            if(index==null)return;LinearLayout content=PmUi.vertical(activity,8);content.addView(PmUi.secondary(activity,activity.getString(R.string.usage_hierarchy_scope)));
            MaterialButton direction=button(R.string.usage_callers);content.addView(direction);boolean[] callers={true};
            MaterialCheckBox transitive=new MaterialCheckBox(activity);transitive.setText(R.string.usage_transitive);transitive.setChecked(true);content.addView(transitive);
            TextView count=PmUi.secondary(activity,"");content.addView(count);Rows callRows=new Rows();content.addView(list(callRows),new LinearLayout.LayoutParams(-1,listHeight()));
            Runnable fill=()->{
                if(index==null)return;Walk walk=index.walk(symbol,callers[0],transitive.isChecked(),1000);List<Row> next=new ArrayList<>();
                for(Call call:walk.calls){Reference r=call.site;Symbol callee=index.symbol(call.calleeKey);
                    next.add(new Row(r.screen+" / "+r.eventKey+" → "+(callee==null?call.calleeKey:callee.name),location(r)+(r.navigable?"":"\n"+activity.getString(R.string.usage_cannot_open)),r.navigable?()->open(r):null));
                }
                callRows.set(next);count.setText(activity.getString(R.string.usage_locations,next.size())+(walk.limited?"\n"+activity.getString(R.string.usage_hierarchy_limit):next.isEmpty()?"\n"+activity.getString(R.string.usage_empty):""));
            };
            direction.setOnClickListener(v->{callers[0]=!callers[0];direction.setText(callers[0]?R.string.usage_callers:R.string.usage_callees);fill.run();});transitive.setOnCheckedChangeListener((v,on)->fill.run());fill.run();
            new MaterialAlertDialogBuilder(activity).setTitle(symbol.screen+" / "+symbol.name).setView(content).setNegativeButton(R.string.common_word_close,null).show();
        }
        RecyclerView list(Rows rows){RecyclerView list=new RecyclerView(activity);list.setLayoutManager(new LinearLayoutManager(activity));list.setAdapter(rows);return list;}
        int listHeight(){return (int)(activity.getResources().getDisplayMetrics().heightPixels*0.44f);}
        void open(Reference reference){
            try {
                if(!current())throw new IllegalArgumentException(activity.getString(R.string.usage_reopen));
                ProjectFileBean file=ProjectUsageCapture.resolve(reference,jC.a,jC.b);
                Intent intent=new Intent(activity,LogicEditorActivity.class).putExtra("sc_id",project).putExtra("id",reference.target).putExtra("event",reference.event)
                        .putExtra("project_file",file).putExtra("event_text",reference.eventKey);
                if(!reference.blockId.isEmpty())intent.putExtra(LogicEditorActivity.EXTRA_HIGHLIGHT_BLOCK,reference.blockId)
                        .putExtra(LogicEditorActivity.EXTRA_HIGHLIGHT_MESSAGE,activity.getString(R.string.usage_jump_message));
                activity.startActivity(intent);
            }catch(Exception e){error(e);}
        }
        void confirmExport(){
            if(index==null)return;ProjectUsageIndex snapshot=index;
            new MaterialAlertDialogBuilder(activity).setTitle(R.string.usage_export).setMessage(R.string.usage_export_consent)
                    .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.usage_export,(d,w)->{
                        if(!alive()||index!=snapshot)return;int mine=generation.get();busy(true);
                        PmUi.EXECUTOR.execute(()->{
                            try {
                                File folder=new File(SketchwarePaths.getRoot(),"reports/project-usages");
                                File output=ProjectUsageReport.export(snapshot,project,folder.toPath(),()->generation.get()!=mine).toFile();
                                activity.runOnUiThread(()->{if(!alive()||generation.get()!=mine)return;busy(false);new MaterialAlertDialogBuilder(activity).setTitle(R.string.usage_export).setMessage(activity.getString(R.string.usage_exported,SketchwarePaths.toStoragePath(output.getAbsolutePath()))).setPositiveButton(android.R.string.ok,null).show();});
                            }catch(CancellationException ignored){}catch(Exception e){activity.runOnUiThread(()->{if(alive()&&generation.get()==mine){busy(false);error(e);}});}
                        });
                    }).show();
        }
        void error(Exception e){if(activity.isFinishing()||activity.isDestroyed())return;new MaterialAlertDialogBuilder(activity).setTitle(R.string.usage_title).setMessage(String.valueOf(e.getMessage())).setPositiveButton(android.R.string.ok,null).show();}
    }
}
