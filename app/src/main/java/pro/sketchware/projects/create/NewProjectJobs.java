package pro.sketchware.projects.create;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import a.a.a.lC;
import a.a.a.MapUtils;
import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;
import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.activities.github.GitHubProjectUploader;
import pro.sketchware.projects.manager.ProjectMeta;
import pro.sketchware.utility.SketchwareUtil;

/**
 * What the Create project page asks for after the project exists and needs the network: downloading the chosen
 * libraries (Maven, like the Library Manager) and uploading the first version to GitHub. Both run in the background
 * while the user is already in the editor; the result is shown as a toast.
 */
public final class NewProjectJobs {

    private static final String TAG = "NewProjectJobs";

    private NewProjectJobs() {
    }

    public static void start(Activity activity, String scId, Intent result) {
        ArrayList<String> libraries = result.getStringArrayListExtra(NewProjectOptions.EXTRA_LIBRARIES);
        String repo = result.getStringExtra(NewProjectOptions.EXTRA_GITHUB_REPO);
        boolean isPrivate = result.getBooleanExtra(NewProjectOptions.EXTRA_GITHUB_PRIVATE, true);
        if ((libraries == null || libraries.isEmpty()) && repo == null) return;
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            if (libraries != null && !libraries.isEmpty()) downloadLibraries(activity, main, scId, libraries);
            if (repo != null) upload(activity, main, scId, repo, isPrivate);
        }, "new-project-jobs").start();
    }

    private static void downloadLibraries(Activity activity, Handler main, String scId, List<String> coordinates) {
        main.post(() -> SketchwareUtil.toast(activity.getString(R.string.np_libraries_downloading, coordinates.size())));
        List<ProjectLibraryDownloader.Coordinate> list = new ArrayList<>();
        for (String c : coordinates) {
            String[] parts = c.split(":");
            if (parts.length == 3) list.add(new ProjectLibraryDownloader.Coordinate(parts[0], parts[1], parts[2]));
        }
        StringBuilder log = new StringBuilder();
        try {
            int added = ProjectLibraryDownloader.downloadAndEnable(scId, list, message -> log.append(message).append('\n'));
            mod.jbk.util.LogUtil.d(TAG, log.toString());
            main.post(() -> SketchwareUtil.toast(activity.getString(R.string.np_libraries_done, added)));
        } catch (Throwable e) {
            mod.jbk.util.LogUtil.e(TAG, "Library download failed\n" + log, e);
            main.post(() -> SketchwareUtil.toastError(activity.getString(R.string.np_libraries_failed, String.valueOf(e.getMessage()))));
        }
    }

    private static void upload(Activity activity, Handler main, String scId, String repo, boolean isPrivate) {
        try {
            GitHubClient client = GitHubClient.get(activity);
            if (!client.isSignedIn()) throw new Exception(activity.getString(R.string.build_system_github_sign_in));
            HashMap<String, Object> metadata = lC.b(scId);
            String projectName = metadata == null ? repo : MapUtils.c(metadata, "my_ws_name");
            String packageName = metadata == null ? "" : MapUtils.c(metadata, "my_sc_pkg_name");
            String repoName = pro.sketchware.activities.github.GitHubActionsBuild.sanitizeName(repo);
            main.post(() -> SketchwareUtil.toast(activity.getString(R.string.np_github_uploading, repoName)));
            JSONObject created = GitHubProjectUploader.upload(activity, client, scId, projectName, packageName, repoName,
                    isPrivate, false, message -> {
                    });
            String fullName = created.optString("full_name");
            if (!fullName.isEmpty()) ProjectMeta.setGithubRepo(scId, fullName);
            main.post(() -> SketchwareUtil.toast(activity.getString(R.string.np_github_done, fullName)));
        } catch (Throwable e) {
            mod.jbk.util.LogUtil.e(TAG, "GitHub upload failed", e);
            main.post(() -> SketchwareUtil.toastError(activity.getString(R.string.np_github_failed, String.valueOf(e.getMessage()))));
        }
    }
}
