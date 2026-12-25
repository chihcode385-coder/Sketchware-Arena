package pro.sketchware.projects.manager;

import android.app.Activity;
import android.net.Uri;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import a.a.a.lC;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import mod.hey.studios.project.backup.BackupFactory;
import mod.hey.studios.project.backup.BackupRestoreManager;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.utility.SketchwareUtil;

/** SAF UI and existing SWB backup/restore integration for portable project-folder ZIPs. */
public final class ProjectFolderTransfer {
    private static final Object IMPORT_LOCK=new Object();
    private ProjectFolderTransfer() { }

    public static void exportFolder(ProjectsFragment fragment,String folderId,Uri destination) {
        Activity activity=fragment.requireActivity();
        PmUi.background(activity,activity.getString(R.string.pm_folder_preparing),()->{
            File work=Files.createTempDirectory(activity.getCacheDir().toPath(),"folder-export-").toFile();
            try {
                Export prepared=prepareExport(activity,folderId,work);File zip=prepared.file;
                try(InputStream in=new FileInputStream(zip);OutputStream out=activity.getContentResolver().openOutputStream(destination,"wt")) {
                    if(out==null)throw new IOException("Cannot write selected document");
                    byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
                }
                return prepared.projects;
            } finally { ProjectFolderArchive.delete(work); }
        },count->SketchwareUtil.toast(activity.getString(R.string.pm_folder_exported,count)));
    }

    static final class Export {
        final File file;final int projects;
        Export(File file,int projects){this.file=file;this.projects=projects;}
    }
    /** Same builder used by the SAF UI and JVM round-trip test. Caller owns the scratch directory. */
    static Export prepareExport(android.content.Context context,String folderId,File work)throws Exception {
        ProjectFoldersManager manager=ProjectFoldersManager.getInstance();
        var root=manager.getFolder(folderId);
        if(root==null)throw new IOException("Folder no longer exists");
        var manifest=new ProjectFolderArchive.Manifest();
        Map<String,String> ids=new LinkedHashMap<>();Map<String,File> payloads=new LinkedHashMap<>();
        List<ProjectFoldersManager.Folder> queue=new ArrayList<>();queue.add(root);
        for(int i=0;i<queue.size();i++) {
            if(i>=ProjectFolderArchive.MAX_FOLDERS)throw new IOException("Too many folders");
            var folder=queue.get(i);String id="f"+i;
            if(ids.put(folder.id,id)!=null)throw new IOException("Cyclic folder tree");
            var record=new ProjectFolderArchive.Folder(id,i==0?"":ids.get(folder.parentId),folder.name);
            File icon=manager.getIconFile(folder);
            if(icon!=null){record.icon="icons/"+id+".png";payloads.put(record.icon,icon);}
            manifest.folders.add(record);queue.addAll(manager.getChildFolders(folder.id));
        }
        for(var project:lC.a()) {
            String sc=String.valueOf(project.get("sc_id"));String parent=ids.get(manager.getProjectFolder(sc));
            if(parent==null)continue;
            if(manifest.projects.size()>=ProjectFolderArchive.MAX_PROJECTS)throw new IOException("Too many projects");
            String entry="projects/p"+manifest.projects.size()+".swb";
            File swb=ProjectFiles.createSwb(context,sc,new File(work,"p"+manifest.projects.size()+".swb"));
            manifest.projects.add(new ProjectFolderArchive.Project(entry,parent));payloads.put(entry,swb);
        }
        File zip=new File(work,"folder.zip");ProjectFolderArchive.write(zip,manifest,payloads);
        return new Export(zip,manifest.projects.size());
    }

    public static void importFolder(ProjectsFragment fragment,String parent,Uri source) {
        Activity activity=fragment.requireActivity();
        var progress=new MaterialAlertDialogBuilder(activity).setMessage(R.string.pm_folder_preparing).setCancelable(false).show();
        PmUi.EXECUTOR.execute(()->{
            ProjectFolderArchive.Staged staged=null;Exception failed=null;File input=null;
            try {
                input=ProjectFolderArchive.stageInput(activity.getContentResolver().openInputStream(source),activity.getCacheDir());
                staged=ProjectFolderArchive.read(input,activity.getCacheDir());
            } catch(Exception error){failed=error;}
            finally { if(input!=null)input.delete(); }
            var ready=staged;var error=failed;
            activity.runOnUiThread(()->{
                try{progress.dismiss();}catch(Exception ignored){}
                if(activity.isFinishing()||activity.isDestroyed()||!fragment.isAdded()){close(ready);return;}
                if(error!=null){PmUi.showError(activity,error);return;}
                confirm(fragment,parent,ready);
            });
        });
    }

    private static void confirm(ProjectsFragment fragment,String parent,ProjectFolderArchive.Staged staged) {
        Activity activity=fragment.requireActivity();boolean[] consumed={false};
        // A dismissed confirmation or destroyed Fragment must not retain private staged project files.
        DefaultLifecycleObserver cleanup=new DefaultLifecycleObserver(){
            @Override public void onDestroy(LifecycleOwner owner){if(!consumed[0])close(staged);}
        };
        fragment.getLifecycle().addObserver(cleanup);
        Runnable cancel=()->{if(!consumed[0]){consumed[0]=true;close(staged);}fragment.getLifecycle().removeObserver(cleanup);};
        java.util.function.Consumer<Boolean> run=copyLibraries->{
            consumed[0]=true;fragment.getLifecycle().removeObserver(cleanup);
            PmUi.background(activity,activity.getString(R.string.backup_restoring),()->{
                try {
                    return restoreStaged(staged,parent,copyLibraries);
                } finally { close(staged); }
            },count->{
                if(fragment.isAdded())fragment.refreshProjectsList();
                SketchwareUtil.toast(activity.getString(R.string.pm_folder_imported,count));
            });
        };
        var manifest=staged.manifest;
        new MaterialAlertDialogBuilder(activity).setTitle(R.string.pm_folder_import)
                .setMessage(activity.getString(R.string.pm_folder_confirm,manifest.folders.get(0).name,manifest.projects.size(),manifest.folders.size()))
                .setPositiveButton(R.string.external_swb_import,(dialog,which)->{
                    if(staged.localLibraries) {
                        new MaterialAlertDialogBuilder(activity).setTitle(R.string.common_word_warning)
                                .setMessage(BackupRestoreManager.getRestoreIntegratedLocalLibrariesMessage(false,-1,-1,null))
                                .setPositiveButton(R.string.common_word_copy,(d,w)->run.accept(true))
                                .setNegativeButton(R.string.main_dont_copy,(d,w)->run.accept(false))
                                .setNeutralButton(R.string.common_word_cancel,(d,w)->cancel.run())
                                .setOnCancelListener(d->cancel.run()).show();
                    } else run.accept(false);
                }).setNegativeButton(R.string.common_word_cancel,(d,w)->cancel.run())
                .setOnCancelListener(d->cancel.run()).show();
    }

    /** Same fresh-ID, SWB and rollback path as the UI; staged data remains caller-owned. */
    static int restoreStaged(ProjectFolderArchive.Staged staged,String parent,boolean copyLibraries)throws Exception {
        synchronized(IMPORT_LOCK) {
            return ProjectFolderArchive.restore(staged,new ProjectFolderArchive.Restorer(){
                @Override public String restore(ProjectFolderArchive.Project project,File swb)throws Exception {
                    String sc=freshId();
                    try {
                        BackupFactory backup=new BackupFactory(sc);backup.setBackupLocalLibs(copyLibraries);backup.restore(swb);
                        if(!backup.isRestoreSuccess())throw new IOException(backup.getError());
                        return sc;
                    }catch(Exception error){try{rollback(sc);}catch(Exception cleanupError){error.addSuppressed(cleanupError);}throw error;}
                }
                @Override public void rollback(String sc)throws Exception {
                    // Only IDs allocated above, whose data/resource paths were absent beforehand.
                    for(File file:ProjectFiles.folders(sc).values())ProjectFolderArchive.delete(file);
                }
                @Override public void install(ProjectFolderArchive.Manifest tree,Map<String,String> restored,Map<String,File> icons)throws Exception {
                    ProjectFoldersManager.getInstance().importTree(tree,restored,icons,parent);
                }
            });
        }
    }

    private static String freshId()throws IOException {
        long start;
        try{start=Long.parseLong(lC.b());}catch(NumberFormatException bad){throw new IOException("Cannot allocate project ID",bad);}
        for(int attempt=0;attempt<100000 && start<=Long.MAX_VALUE-attempt;attempt++) {
            long n=start+attempt;
            String sc=Long.toString(n);boolean used=false;
            for(File file:ProjectFiles.folders(sc).values())if(file.exists()){used=true;break;}
            if(!used) {
                // Reserve the list directory atomically; other allocations see this ID immediately.
                File list=new File(a.a.a.wq.c(sc));Files.createDirectories(list.getParentFile().toPath());
                try{Files.createDirectory(list.toPath());return sc;}
                catch(FileAlreadyExistsException raced){/* A concurrent creator won; try another ID. */}
            }
        }
        throw new IOException("Cannot allocate a fresh project ID");
    }
    private static void close(ProjectFolderArchive.Staged staged) {
        if(staged!=null)try{staged.close();}catch(IOException error){android.util.Log.w("ProjectFolderTransfer","Cannot clean temporary files",error);}
    }
}
