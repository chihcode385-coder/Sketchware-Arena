package pro.sketchware.activities.github;

import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

/** Retains the draft and in-flight operation across Activity recreation, without holding a View. */
public class GitHubFileEditorModel extends ViewModel {
    final MutableLiveData<Integer> updates = new MutableLiveData<>(0);
    private final Handler main = new Handler(Looper.getMainLooper());
    String repo, branch, path;
    boolean readOnly, loaded, busy;
    String original = "", draft = "", sha;
    Exception error;
    int saves;
    private boolean initialized;
    private volatile boolean cleared;

    void init(GitHubClient client, String repo, String branch, String path, boolean readOnly) {
        if (initialized) return;
        initialized = true;
        this.repo = repo;
        this.branch = branch;
        this.path = path;
        this.readOnly = readOnly;
        reload(client);
    }

    boolean dirty() {
        return loaded && !original.equals(draft);
    }

    void reload(GitHubClient client) {
        if (busy) return;
        busy = true;
        error = null;
        notifyChanged();
        new Thread(() -> {
            GitHubClient.EditorFile file = null;
            Exception failure = null;
            try {
                file = client.loadEditorFile(repo, path, branch);
            } catch (Exception e) {
                failure = e;
            }
            GitHubClient.EditorFile result = file;
            Exception problem = failure;
            main.post(() -> {
                if (cleared) return;
                busy = false;
                error = problem;
                if (result != null) {
                    original = draft = result.text;
                    sha = result.sha;
                    loaded = true;
                }
                notifyChanged();
            });
        }, "GitHub-file-load").start();
    }

    void save(GitHubClient client, String message) {
        if (busy || readOnly || !dirty()) return;
        final String snapshot = draft;
        final String expected = sha;
        busy = true;
        error = null;
        notifyChanged();
        new Thread(() -> {
            String nextSha = null;
            Exception failure = null;
            try {
                nextSha = client.saveEditorFile(repo, path, branch, expected, snapshot, message);
            } catch (Exception e) {
                failure = e;
            }
            String result = nextSha;
            Exception problem = failure;
            main.post(() -> {
                if (cleared) return;
                busy = false;
                error = problem;
                // Do not mark the draft saved on network/permission/conflict errors.
                if (result != null) {
                    sha = result;
                    original = snapshot;
                    saves++;
                }
                notifyChanged();
            });
        }, "GitHub-file-save").start();
    }

    private void notifyChanged() {
        updates.setValue(updates.getValue() + 1);
    }

    @Override
    protected void onCleared() {
        cleared = true;
    }
}
