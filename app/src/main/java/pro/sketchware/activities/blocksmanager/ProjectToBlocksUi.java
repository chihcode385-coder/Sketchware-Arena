package pro.sketchware.activities.blocksmanager;

import android.app.Activity;
import android.content.Intent;
import android.widget.EditText;
import android.widget.LinearLayout;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.history.ProjectHistory;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.projects.manager.PmUi;
import pro.sketchware.projects.manager.ProjectLock;
import pro.sketchware.utility.SketchwarePaths;

/** Explicit project/event selection + source-sharing confirmation before using the existing AI block pipeline. */
public final class ProjectToBlocksUi {
    private ProjectToBlocksUi() { }
    public static void show(Activity activity,String blocks,String palettes,String parent) {
        AiAssistant.ensureConfigured(activity,()->{
            List<HashMap<String,Object>> projects=new ArrayList<>();
            for(var row:lC.a()) {
                String id=String.valueOf(row.get("sc_id"));
                String language=ProjectLanguage.normalize(String.valueOf(row.getOrDefault(ProjectLanguage.KEY,"java")));
                if(ProjectLanguage.JAVA.equals(language)||ProjectLanguage.KOTLIN.equals(language))projects.add(row);
            }
            String[] labels=new String[projects.size()];
            for(int i=0;i<labels.length;i++)labels[i]=String.valueOf(projects.get(i).get("my_app_name"))+" · "+projects.get(i).get("sc_id");
            if(projects.isEmpty()){error(activity,new IOException(activity.getString(R.string.block_project_no_projects)));return;}
            new MaterialAlertDialogBuilder(activity).setTitle(R.string.block_project_choose)
                    .setItems(labels,(d,w)->{
                        var project=projects.get(w);String id=String.valueOf(project.get("sc_id"));
                        ProjectLock.runUnlocked(activity,id,()->load(activity,id,String.valueOf(project.get("my_app_name")),String.valueOf(project.getOrDefault(ProjectLanguage.KEY,"java")),blocks,palettes,parent));
                    }).setNegativeButton(R.string.common_word_cancel,null).show();
        });
    }
    private static void load(Activity activity,String id,String title,String metadataLanguage,String blocks,String palettes,String parent) {
        AtomicBoolean cancelled=new AtomicBoolean();
        AlertDialog progress=new MaterialAlertDialogBuilder(activity).setMessage(R.string.block_project_reading)
                .setNegativeButton(R.string.common_word_cancel,(d,w)->cancelled.set(true)).create();
        progress.setOnCancelListener(d->cancelled.set(true));progress.show();
        new Thread(()->{
            try {
                File data=new File(SketchwarePaths.getRoot(),"data/"+id);
                String language=readLanguage(data,metadataLanguage);
                if(!ProjectLanguage.JAVA.equals(language)&&!ProjectLanguage.KOTLIN.equals(language))throw new IOException(activity.getString(R.string.block_project_no_projects));
                String file=readData(new File(data,"file")),logic=readData(new File(data,"logic")),view=readData(new File(data,"view"));
                List<ProjectLogicSource.Unit> units=ProjectLogicSource.capture(id,file,logic,view);
                ArrayList<HashMap<String,Object>> definitions=new ArrayList<>();
                File local=new File(data,"custom_blocks");
                if(local.isFile())definitions.addAll(readDefinitions(local));
                File manager=new File(blocks);if(manager.isFile())definitions.addAll(readDefinitions(manager));
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed())return;
                    progress.dismiss();if(cancelled.get())return;
                    chooseUnits(activity,title,language,units,definitions,blocks,palettes,parent);
                });
            }catch(Exception e){activity.runOnUiThread(()->{if(activity.isFinishing()||activity.isDestroyed())return;progress.dismiss();if(!cancelled.get())error(activity,e);});}
        },"Project-to-blocks-snapshot").start();
    }
    // ProjectLanguage.get() can repair project_config; this snapshot must never invoke it.
    private static String readLanguage(File data,String fallback)throws IOException {
        File config=new File(data,"project_config");
        if(config.isFile()) {
            if(config.length()>1024*1024)throw new IOException("Project settings exceed the snapshot limit");
            Object parsed=BlockJsonImport.decode(new String(Files.readAllBytes(config.toPath()),StandardCharsets.UTF_8));
            if(!(parsed instanceof Map<?,?> map))throw new IOException("Cannot read project language settings");
            Object value=map.get(ProjectLanguage.KEY);
            if(value instanceof String text&&!text.isEmpty())return ProjectLanguage.normalize(text);
        }
        return ProjectLanguage.normalize(fallback);
    }

    private static String readData(File file)throws IOException {
        if(!file.isFile())return "";
        if(file.length()>32L*1024*1024)throw new IOException("Project data file exceeds the 32 MiB snapshot limit");
        String text=ProjectHistory.decrypt(Files.readAllBytes(file.toPath()));
        if(text==null)throw new IOException("Cannot read saved project data: "+file.getName());
        return text;
    }
    private static ArrayList<HashMap<String,Object>> readDefinitions(File file)throws IOException {
        if(file.length()>32L*1024*1024)throw new IOException("Custom block definitions exceed the 32 MiB snapshot limit");
        Object decoded=BlockJsonImport.decode(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
        if(!(decoded instanceof List<?> list))throw new IOException("Invalid custom block definitions");
        ArrayList<HashMap<String,Object>> rows=new ArrayList<>();
        for(Object value:list)if(value instanceof Map<?,?> map){var row=new HashMap<String,Object>();for(var e:map.entrySet())row.put(String.valueOf(e.getKey()),e.getValue());rows.add(row);}
        return rows;
    }
    private static void chooseUnits(Activity activity,String title,String language,List<ProjectLogicSource.Unit> units,
                                    List<HashMap<String,Object>> definitions,String blocks,String palettes,String parent) {
        Set<Integer> selected=new LinkedHashSet<>();boolean[] checked=new boolean[units.size()];String[] labels=new String[units.size()];
        for(int i=0;i<labels.length;i++){labels[i]=units.get(i).label();selected.add(i);checked[i]=true;}
        AlertDialog dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.block_project_select_logic)
                .setMultiChoiceItems(labels,checked,(d,w,on)->{if(on)selected.add(w);else selected.remove(w);})
                .setNeutralButton(R.string.block_folders_select_all,null)
                .setNegativeButton(R.string.common_word_cancel,null).setPositiveButton(R.string.block_project_next,null).create();
        dialog.setOnShowListener(v->{
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(x->{boolean all=selected.size()!=units.size();selected.clear();for(int i=0;i<units.size();i++){dialog.getListView().setItemChecked(i,all);if(all)selected.add(i);}});
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x->{
                if(selected.isEmpty()){error(activity,new IOException(activity.getString(R.string.block_project_select_one)));return;}
                confirm(activity,title,language,units,new LinkedHashSet<>(selected),definitions,blocks,palettes,parent,dialog::dismiss);
            });
        });dialog.show();
    }
    private static void confirm(Activity activity,String title,String language,List<ProjectLogicSource.Unit> units,Set<Integer> selected,
                                List<HashMap<String,Object>> definitions,String blocks,String palettes,String parent,Runnable onStarted) {
        LinearLayout content=PmUi.vertical(activity,16);
        content.addView(PmUi.secondary(activity,activity.getString(R.string.block_project_warning,selected.size())));
        EditText name=new EditText(activity);name.setSingleLine(true);name.setHint(R.string.block_folders_folder_name);name.setText(title+" blocks");content.addView(name);
        EditText focus=new EditText(activity);focus.setHint(R.string.block_project_focus);focus.setMinLines(2);content.addView(focus);
        AlertDialog dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.block_project_convert).setView(PmUi.scroll(content))
                .setNeutralButton(R.string.block_project_preview,null)
                .setNegativeButton(R.string.common_word_cancel,null).setPositiveButton(R.string.block_project_start,null).create();
        dialog.setOnShowListener(v->{
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(x->{
                try {AiAssistant.showText(activity,activity.getString(R.string.block_project_preview),ProjectLogicSource.prompt(title,language,units,selected,definitions,focus.getText().toString()));}
                catch(Exception e){error(activity,e);}
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x->{
            try {
                String folderName=name.getText().toString().trim();
                if(folderName.isEmpty()||folderName.length()>200){name.setError(activity.getString(R.string.block_folders_name_empty));return;}
                String prompt=ProjectLogicSource.prompt(title,language,units,selected,definitions,focus.getText().toString());
                BlockManagerState before=BlockManagerState.read(blocks,palettes),after=before.copy();
                if(!BlockFoldersStore.isRoot(parent)&&before.folders.stream().noneMatch(f->parent.equals(f.get("id"))))throw new IOException("Destination folder changed");
                String unique=folderName;
                for(int n=2;nameExists(before,parent,unique);n++)unique=folderName+" ("+n+")";
                String id=UUID.randomUUID().toString().replace("-","");
                var folder=new HashMap<String,Object>();folder.put("id",id);folder.put("name",unique);folder.put("parent",parent==null?"":parent);after.folders.add(folder);
                File root=new File(activity.getFilesDir(),"project-block-context");Files.createDirectories(root.toPath());
                File source=File.createTempFile("logic-",".txt",root);
                try {
                    Files.write(source.toPath(),prompt.getBytes(StandardCharsets.UTF_8));
                    BlockFolderFiles.commit(after.files(blocks,palettes));
                    Intent intent=new Intent(activity,AiBlockChatActivity.class)
                            .putExtra(AiBlockChatActivity.EXTRA_BLOCKS_PATH,blocks).putExtra(AiBlockChatActivity.EXTRA_FOLDER,id)
                            .putExtra(AiBlockChatActivity.EXTRA_LANGUAGE,language)
                            .putExtra("project_logic_context",source.getAbsolutePath()).putExtra("palette_path",palettes);
                    activity.startActivity(intent);dialog.dismiss();onStarted.run();
                }catch(Exception e){source.delete();throw e;}
            }catch(Exception e){error(activity,e);}
        });});dialog.show();
    }
    private static boolean nameExists(BlockManagerState state,String parent,String name){
        for(var f:state.folders)if(Objects.equals(parent==null?"":parent,f.getOrDefault("parent",""))&&name.equalsIgnoreCase(String.valueOf(f.get("name"))))return true;return false;
    }
    private static void error(Activity activity,Exception e){new MaterialAlertDialogBuilder(activity).setTitle(R.string.block_manager_error)
            .setMessage(String.valueOf(e.getMessage())).setPositiveButton(android.R.string.ok,null).show();}
}
