package pro.sketchware.activities.github;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Small GitHub REST client: device-flow sign in, repositories, contents and commits (Git Data API).
 * All network methods are blocking: call them from a background thread.
 */
public final class GitHubClient {

    /** OAuth App client ID (device flow, no client secret needed). */
    public static final String CLIENT_ID = "Ov23lidRRosu70RaZoHN";
    public static final String SCOPES = "repo delete_repo read:user workflow";
    private static final String API = "https://api.github.com";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final String PREFS = "github_account";

    private static GitHubClient instance;

    private final SharedPreferences prefs;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build();

    private GitHubClient(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static synchronized GitHubClient get(Context context) {
        if (instance == null) instance = new GitHubClient(context);
        return instance;
    }

    /** HTTP error of the GitHub API. */
    public static class ApiException extends IOException {
        public final int code;

        ApiException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    // ------------------------------------------------------------------ account

    public boolean isSignedIn() {
        return getToken() != null;
    }

    @Nullable
    public String getToken() {
        String token = normalizeToken(prefs.getString("token", null));
        return token.isEmpty() ? null : token;
    }

    public void setToken(@Nullable String token) {
        prefs.edit().putString("token", token == null ? null : normalizeToken(token)).remove("user").apply();
    }

    /** A pasted token often comes with spaces, line breaks, quotes or a "Bearer " / "token " prefix. */
    public static String normalizeToken(@Nullable String token) {
        if (token == null) return "";
        String t = token.replaceAll("\\s+", "").replace("\"", "").replace("'", "");
        if (t.regionMatches(true, 0, "Bearer", 0, 6) && t.length() > 6 && !t.startsWith("github_pat_")) t = t.substring(6);
        if (t.regionMatches(true, 0, "token", 0, 5) && t.length() > 5 && !t.startsWith("github_pat_")) t = t.substring(5);
        return t;
    }

    /**
     * Checks a token with GitHub without saving it.
     *
     * @return the user JSON
     * @throws ApiException 401 when GitHub rejects it
     */
    public JSONObject verifyToken(String token) throws IOException, JSONException {
        Request request = new Request.Builder()
                .url(API + "/user")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Authorization", "Bearer " + normalizeToken(token))
                .build();
        return new JSONObject(execute(request));
    }

    /** True for "HTTP 401" from GitHub: the saved token expired, was revoked or is wrong. */
    public static boolean isAuthError(@Nullable Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ApiException api && api.code == 401) return true;
            if (t.getMessage() != null && t.getMessage().contains(AUTH_ERROR_MARK)) return true;
        }
        return false;
    }

    static final String AUTH_ERROR_MARK = "GitHub rejected your sign-in";

    public void signOut() {
        prefs.edit().clear().apply();
    }

    /** Cached /user JSON (may be null). */
    @Nullable
    public JSONObject getCachedUser() {
        try {
            String user = prefs.getString("user", null);
            return user == null ? null : new JSONObject(user);
        } catch (JSONException e) {
            return null;
        }
    }

    public JSONObject fetchUser() throws IOException, JSONException {
        JSONObject user = new JSONObject(request("GET", "/user", null));
        prefs.edit().putString("user", user.toString()).apply();
        return user;
    }

    // ------------------------------------------------------------------ device flow

    public static final class DeviceCode {
        public final String deviceCode;
        public final String userCode;
        public final String verificationUri;
        public final int interval;
        public final int expiresIn;

        DeviceCode(JSONObject json) {
            deviceCode = json.optString("device_code");
            userCode = json.optString("user_code");
            verificationUri = json.optString("verification_uri", "https://github.com/login/device");
            interval = Math.max(5, json.optInt("interval", 5));
            expiresIn = json.optInt("expires_in", 900);
        }
    }

    public DeviceCode requestDeviceCode() throws IOException, JSONException {
        Request request = new Request.Builder()
                .url("https://github.com/login/device/code")
                .header("Accept", "application/json")
                .post(new FormBody.Builder().add("client_id", CLIENT_ID).add("scope", SCOPES).build())
                .build();
        JSONObject json = new JSONObject(execute(request));
        if (json.has("error")) {
            throw new ApiException(400, json.optString("error_description", json.optString("error")));
        }
        return new DeviceCode(json);
    }

    /**
     * Polls once. @return the access token, null if the user hasn't finished yet ("authorization_pending"),
     * or "slow_down" to wait longer.
     */
    @Nullable
    public String pollDeviceToken(DeviceCode code) throws IOException, JSONException {
        Request request = new Request.Builder()
                .url("https://github.com/login/oauth/access_token")
                .header("Accept", "application/json")
                .post(new FormBody.Builder()
                        .add("client_id", CLIENT_ID)
                        .add("device_code", code.deviceCode)
                        .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                        .build())
                .build();
        JSONObject json = new JSONObject(execute(request));
        String token = json.optString("access_token", "");
        if (!token.isEmpty()) return token;
        String error = json.optString("error", "");
        if (error.equals("authorization_pending")) return null;
        if (error.equals("slow_down")) return "slow_down";
        throw new ApiException(400, json.optString("error_description", error));
    }

    // ------------------------------------------------------------------ repositories

    public List<JSONObject> listMyRepos() throws IOException, JSONException {
        List<JSONObject> repos = new ArrayList<>();
        for (int page = 1; page <= 20; page++) {
            JSONArray array = new JSONArray(request("GET", "/user/repos?per_page=100&sort=updated&affiliation=owner,collaborator,organization_member&page=" + page, null));
            for (int i = 0; i < array.length(); i++) repos.add(array.getJSONObject(i));
            if (array.length() < 100) break;
        }
        return repos;
    }

    public List<JSONObject> searchRepos(String query) throws IOException, JSONException {
        JSONObject result = new JSONObject(request("GET", "/search/repositories?per_page=50&q=" + Uri.encode(query), null));
        JSONArray items = result.optJSONArray("items");
        List<JSONObject> list = new ArrayList<>();
        if (items != null) for (int i = 0; i < items.length(); i++) list.add(items.getJSONObject(i));
        return list;
    }

    public List<JSONObject> searchUsers(String query) throws IOException, JSONException {
        JSONObject result = new JSONObject(request("GET", "/search/users?per_page=50&q=" + Uri.encode(query), null));
        JSONArray items = result.optJSONArray("items");
        List<JSONObject> list = new ArrayList<>();
        if (items != null) for (int i = 0; i < items.length(); i++) list.add(items.getJSONObject(i));
        return list;
    }

    public JSONObject getUser(String login) throws IOException, JSONException {
        return new JSONObject(request("GET", "/users/" + Uri.encode(login), null));
    }

    /** Public repositories of a user or organization, most recently updated first. */
    public List<JSONObject> listUserRepos(String login) throws IOException, JSONException {
        List<JSONObject> repos = new ArrayList<>();
        for (int page = 1; page <= 10; page++) {
            JSONArray array = new JSONArray(request("GET", "/users/" + Uri.encode(login)
                    + "/repos?per_page=100&sort=updated&type=owner&page=" + page, null));
            for (int i = 0; i < array.length(); i++) repos.add(array.getJSONObject(i));
            if (array.length() < 100) break;
        }
        return repos;
    }

    public JSONObject getRepo(String fullName) throws IOException, JSONException {
        return new JSONObject(request("GET", "/repos/" + fullName, null));
    }

    public JSONObject createRepo(String name, String description, boolean isPrivate, boolean addReadme) throws IOException, JSONException {
        JSONObject body = new JSONObject()
                .put("name", name)
                .put("description", description)
                .put("private", isPrivate)
                .put("auto_init", addReadme);
        return new JSONObject(request("POST", "/user/repos", body.toString()));
    }

    public JSONObject renameRepo(String fullName, String newName) throws IOException, JSONException {
        return new JSONObject(request("PATCH", "/repos/" + fullName, new JSONObject().put("name", newName).toString()));
    }

    public void deleteRepo(String fullName) throws IOException {
        request("DELETE", "/repos/" + fullName, null);
    }

    /** Downloads the repository (default branch) as a .zip file. */
    public void downloadRepoZip(String fullName, @Nullable String ref, File target) throws IOException {
        download(API + "/repos/" + fullName + "/zipball" + (ref == null ? "" : "/" + Uri.encode(ref)), target);
    }

    // ------------------------------------------------------------------ contents

    /** Entries of a folder (path "" = root). */
    public List<JSONObject> listContents(String fullName, String path, String ref) throws IOException, JSONException {
        String body = request("GET", "/repos/" + fullName + "/contents/" + encodePath(path) + "?ref=" + Uri.encode(ref), null);
        List<JSONObject> list = new ArrayList<>();
        if (body.trim().startsWith("[")) {
            JSONArray array = new JSONArray(body);
            for (int i = 0; i < array.length(); i++) list.add(array.getJSONObject(i));
        } else {
            list.add(new JSONObject(body));
        }
        return list;
    }

    /** Every file (blob) of the branch: path → blob sha. */
    public Map<String, String> listAllFiles(String fullName, String ref) throws IOException, JSONException {
        JSONObject tree = new JSONObject(request("GET", "/repos/" + fullName + "/git/trees/" + Uri.encode(ref) + "?recursive=1", null));
        Map<String, String> files = new LinkedHashMap<>();
        JSONArray entries = tree.optJSONArray("tree");
        if (entries != null) {
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                if ("blob".equals(entry.optString("type"))) files.put(entry.getString("path"), entry.getString("sha"));
            }
        }
        return files;
    }

    /** Raw bytes of a file blob. */
    public void downloadBlob(String fullName, String sha, File target) throws IOException, JSONException {
        JSONObject blob = new JSONObject(request("GET", "/repos/" + fullName + "/git/blobs/" + sha, null));
        byte[] data = Base64.decode(blob.optString("content", "").replace("\n", ""), Base64.DEFAULT);
        File parent = target.getParentFile();
        if (parent != null) parent.mkdirs();
        try (OutputStream out = new FileOutputStream(target)) {
            out.write(data);
        }
    }

    /** Current branch version, with bounded blob download and strict, lossless UTF-8 decoding. */
    public EditorFile loadEditorFile(String fullName, String path, String branch) throws IOException, JSONException {
        JSONObject entry = new JSONObject(request("GET", "/repos/" + fullName + "/contents/" + encodePath(path)
                + "?ref=" + Uri.encode(branch), null, 2 * 1024 * 1024));
        if (!"file".equals(entry.optString("type")) || entry.has("submodule_git_url") || entry.has("target")) {
            throw new GitHubTextFile.UnsupportedFileException(false);
        }
        GitHubTextFile.checkSize(entry.getLong("size"));
        String sha = entry.getString("sha");
        JSONObject blob = new JSONObject(request("GET", "/repos/" + fullName + "/git/blobs/" + sha,
                null, 2 * 1024 * 1024));
        GitHubTextFile.checkSize(blob.getLong("size"));
        if (!"base64".equals(blob.optString("encoding"))) throw new GitHubTextFile.UnsupportedFileException(false);
        byte[] bytes;
        try {
            bytes = Base64.decode(blob.getString("content"), Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid GitHub blob encoding", e);
        }
        return new EditorFile(sha, GitHubTextFile.decode(bytes));
    }

    public static final class EditorFile {
        public final String sha;
        public final String text;

        EditorFile(String sha, String text) {
            this.sha = sha;
            this.text = text;
        }
    }

    /** Contents API update: expected blob SHA prevents overwriting a concurrently changed file. */
    public String saveEditorFile(String fullName, String path, String branch, String expectedSha,
                                 String text, String message) throws IOException, JSONException {
        if (expectedSha == null || expectedSha.isEmpty()) throw new IOException("Missing original file SHA");
        byte[] bytes = GitHubTextFile.encode(text);
        JSONObject body = new JSONObject().put("branch", branch).put("sha", expectedSha)
                .put("message", message).put("content", Base64.encodeToString(bytes, Base64.NO_WRAP));
        JSONObject saved = new JSONObject(request("PUT", "/repos/" + fullName + "/contents/" + encodePath(path), body.toString()));
        String nextSha = saved.getJSONObject("content").getString("sha");
        if (nextSha.isEmpty()) throw new IOException("GitHub did not confirm the saved file version");
        return nextSha;
    }

    /** A change for {@link #commit}: new content, an existing blob moved to another path, or a deletion. */
    public static final class Change {
        final byte[] content;
        final String blobSha;

        private Change(byte[] content, String blobSha) {
            this.content = content;
            this.blobSha = blobSha;
        }

        public static Change content(byte[] content) {
            return new Change(content, null);
        }

        public static Change blob(String sha) {
            return new Change(null, sha);
        }

        public static Change delete() {
            return new Change(null, null);
        }

        boolean isDelete() {
            return content == null && blobSha == null;
        }
    }

    public interface Progress {
        void onProgress(String message);
    }

    /**
     * Commits several file changes at once (one commit) to {@code branch}.
     * Works on empty repositories too (the first file is created with the contents API).
     */
    @Nullable
    public String commit(String fullName, String branch, Map<String, Change> changes, String message,
                         @Nullable Progress progress) throws IOException, JSONException {
        if (changes.isEmpty()) return null;
        String headSha;
        try {
            JSONObject ref = new JSONObject(request("GET", "/repos/" + fullName + "/git/ref/heads/" + encodePath(branch), null));
            headSha = ref.getJSONObject("object").getString("sha");
        } catch (ApiException e) {
            if (e.code != 404 && e.code != 409) throw e;
            // Empty repository: create the first file with the contents API, which creates the branch
            Map.Entry<String, Change> first = null;
            for (Map.Entry<String, Change> entry : changes.entrySet()) {
                if (entry.getValue().content != null) {
                    first = entry;
                    break;
                }
            }
            if (first == null) throw e;
            JSONObject body = new JSONObject()
                    .put("message", message)
                    .put("content", Base64.encodeToString(first.getValue().content, Base64.NO_WRAP))
                    .put("branch", branch);
            JSONObject created = new JSONObject(request("PUT", "/repos/" + fullName + "/contents/" + encodePath(first.getKey()), body.toString()));
            Map<String, Change> rest = new LinkedHashMap<>(changes);
            rest.remove(first.getKey());
            if (!rest.isEmpty()) return commit(fullName, branch, rest, message, progress);
            JSONObject createdCommit = created.optJSONObject("commit");
            return createdCommit == null ? null : createdCommit.optString("sha", null);
        }
        JSONObject headCommit = new JSONObject(request("GET", "/repos/" + fullName + "/git/commits/" + headSha, null));
        String baseTree = headCommit.getJSONObject("tree").getString("sha");

        JSONArray tree = new JSONArray();
        int done = 0;
        for (Map.Entry<String, Change> entry : changes.entrySet()) {
            Change change = entry.getValue();
            JSONObject item = new JSONObject().put("path", entry.getKey()).put("mode", "100644").put("type", "blob");
            if (change.isDelete()) {
                item.put("sha", JSONObject.NULL);
            } else if (change.blobSha != null) {
                item.put("sha", change.blobSha);
            } else {
                if (progress != null) progress.onProgress("Uploading " + (++done) + " / " + changes.size() + ": " + entry.getKey());
                JSONObject blob = new JSONObject(request("POST", "/repos/" + fullName + "/git/blobs", new JSONObject()
                        .put("content", Base64.encodeToString(change.content, Base64.NO_WRAP))
                        .put("encoding", "base64").toString()));
                item.put("sha", blob.getString("sha"));
            }
            tree.put(item);
        }
        if (progress != null) progress.onProgress("Committing…");
        JSONObject newTree = new JSONObject(request("POST", "/repos/" + fullName + "/git/trees",
                new JSONObject().put("base_tree", baseTree).put("tree", tree).toString()));
        JSONObject newCommit = new JSONObject(request("POST", "/repos/" + fullName + "/git/commits", new JSONObject()
                .put("message", message)
                .put("tree", newTree.getString("sha"))
                .put("parents", new JSONArray().put(headSha)).toString()));
        request("PATCH", "/repos/" + fullName + "/git/refs/heads/" + encodePath(branch),
                new JSONObject().put("sha", newCommit.getString("sha")).toString());
        return newCommit.getString("sha");
    }

    /** @return the commit sha the branch points to, or null if the branch doesn't exist (yet) */
    @Nullable
    public String getBranchSha(String fullName, String branch) throws IOException, JSONException {
        try {
            JSONObject ref = new JSONObject(request("GET", "/repos/" + fullName + "/git/ref/heads/" + encodePath(branch), null));
            return ref.getJSONObject("object").getString("sha");
        } catch (ApiException e) {
            if (e.code == 404 || e.code == 409) return null;
            throw e;
        }
    }

    // ------------------------------------------------------------------ actions

    /**
     * Scopes of the signed-in OAuth token (header X-OAuth-Scopes), or null when GitHub doesn't report them
     * (fine-grained tokens).
     */
    @Nullable
    public String fetchTokenScopes() throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(API + "/user")
                .header("Accept", "application/vnd.github+json");
        String token = getToken();
        if (token != null) builder.header("Authorization", "Bearer " + token);
        try (Response response = http.newCall(builder.build()).execute()) {
            if (!response.isSuccessful()) throw new ApiException(response.code(), "HTTP " + response.code());
            return response.header("X-OAuth-Scopes");
        }
    }

    /** Workflow runs started for the commit {@code headSha}. */
    /** Starts a workflow_dispatch run of {@code workflowFile} (e.g. "build.yml") on {@code ref}. */
    public void dispatchWorkflow(String fullName, String workflowFile, String ref, JSONObject inputs) throws IOException, JSONException {
        JSONObject body = new JSONObject().put("ref", ref).put("inputs", inputs);
        request("POST", "/repos/" + fullName + "/actions/workflows/" + Uri.encode(workflowFile) + "/dispatches", body.toString());
    }

    public List<JSONObject> listWorkflowRuns(String fullName, String headSha) throws IOException, JSONException {
        JSONObject body = new JSONObject(request("GET", "/repos/" + fullName + "/actions/runs?per_page=20&head_sha=" + Uri.encode(headSha), null));
        List<JSONObject> list = new ArrayList<>();
        JSONArray runs = body.optJSONArray("workflow_runs");
        if (runs != null) for (int i = 0; i < runs.length(); i++) list.add(runs.getJSONObject(i));
        return list;
    }

    public JSONObject getWorkflowRun(String fullName, long runId) throws IOException, JSONException {
        return new JSONObject(request("GET", "/repos/" + fullName + "/actions/runs/" + runId, null));
    }

    public List<JSONObject> listRunJobs(String fullName, long runId) throws IOException, JSONException {
        JSONObject body = new JSONObject(request("GET", "/repos/" + fullName + "/actions/runs/" + runId + "/jobs", null));
        List<JSONObject> list = new ArrayList<>();
        JSONArray jobs = body.optJSONArray("jobs");
        if (jobs != null) for (int i = 0; i < jobs.length(); i++) list.add(jobs.getJSONObject(i));
        return list;
    }

    public List<JSONObject> listRunArtifacts(String fullName, long runId) throws IOException, JSONException {
        JSONObject body = new JSONObject(request("GET", "/repos/" + fullName + "/actions/runs/" + runId + "/artifacts", null));
        List<JSONObject> list = new ArrayList<>();
        JSONArray artifacts = body.optJSONArray("artifacts");
        if (artifacts != null) for (int i = 0; i < artifacts.length(); i++) list.add(artifacts.getJSONObject(i));
        return list;
    }

    /** Latest runs of one workflow file (newest first). */
    public List<JSONObject> listWorkflowFileRuns(String fullName, String workflowFile, int perPage) throws IOException, JSONException {
        JSONObject body = new JSONObject(request("GET", "/repos/" + fullName + "/actions/workflows/" + Uri.encode(workflowFile)
                + "/runs?per_page=" + perPage, null));
        List<JSONObject> list = new ArrayList<>();
        JSONArray runs = body.optJSONArray("workflow_runs");
        if (runs != null) for (int i = 0; i < runs.length(); i++) list.add(runs.getJSONObject(i));
        return list;
    }

    public void cancelWorkflowRun(String fullName, long runId) throws IOException {
        request("POST", "/repos/" + fullName + "/actions/runs/" + runId + "/cancel", "{}");
    }

    /** Commit statuses of {@code ref} (newest first). Workflows publish links here (context + target_url). */
    public List<JSONObject> listCommitStatuses(String fullName, String ref) throws IOException, JSONException {
        JSONArray arr = new JSONArray(request("GET", "/repos/" + fullName + "/commits/" + encodePath(ref) + "/statuses?per_page=100", null));
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) list.add(arr.getJSONObject(i));
        return list;
    }

    /** Creates {@code branch} pointing at {@code sha}. */
    public void createBranch(String fullName, String branch, String sha) throws IOException, JSONException {
        request("POST", "/repos/" + fullName + "/git/refs",
                new JSONObject().put("ref", "refs/heads/" + branch).put("sha", sha).toString());
    }

    /** Deletes {@code branch}; a missing branch is not an error. */
    public void deleteBranch(String fullName, String branch) throws IOException {
        try {
            request("DELETE", "/repos/" + fullName + "/git/refs/heads/" + encodePath(branch), null);
        } catch (ApiException e) {
            if (e.code != 404 && e.code != 422) throw e;
        }
    }

    /** Branch names of a repository (first 100). */
    public List<String> listBranchNames(String fullName) throws IOException, JSONException {
        JSONArray arr = new JSONArray(request("GET", "/repos/" + fullName + "/branches?per_page=100", null));
        List<String> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) list.add(arr.getJSONObject(i).optString("name"));
        return list;
    }

    /** Runs of one workflow file on {@code branch} (newest first). */
    public List<JSONObject> listWorkflowFileRuns(String fullName, String workflowFile, String branch, int perPage) throws IOException, JSONException {
        JSONObject body = new JSONObject(request("GET", "/repos/" + fullName + "/actions/workflows/" + Uri.encode(workflowFile)
                + "/runs?per_page=" + perPage + "&branch=" + Uri.encode(branch), null));
        List<JSONObject> list = new ArrayList<>();
        JSONArray runs = body.optJSONArray("workflow_runs");
        if (runs != null) for (int i = 0; i < runs.length(); i++) list.add(runs.getJSONObject(i));
        return list;
    }

    /** Raw content of a file, or null if it doesn't exist. */
    @Nullable
    public String getFileText(String fullName, String path, @Nullable String ref) throws IOException, JSONException {
        try {
            JSONObject body = new JSONObject(request("GET", "/repos/" + fullName + "/contents/" + encodePath(path)
                    + (ref != null ? "?ref=" + Uri.encode(ref) : ""), null));
            String content = body.optString("content", "").replace("\n", "");
            return new String(android.util.Base64.decode(content, android.util.Base64.DEFAULT), java.nio.charset.StandardCharsets.UTF_8);
        } catch (ApiException e) {
            if (e.code == 404) return null;
            throw e;
        }
    }

    /** Plain-text log of a job. */
    public String getJobLog(String fullName, long jobId) throws IOException {
        return request("GET", "/repos/" + fullName + "/actions/jobs/" + jobId + "/logs", null);
    }

    /** Downloads an authenticated API URL (e.g. an artifact's archive_download_url) to {@code target}. */
    public void downloadApiUrl(String url, File target) throws IOException {
        download(url, target);
    }

    // ------------------------------------------------------------------ HTTP

    public static String encodePath(String path) {
        if (path == null || path.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String part : path.split("/")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(Uri.encode(part));
        }
        return sb.toString();
    }

    private String request(String method, String path, @Nullable String json) throws IOException {
        return request(method, path, json, Integer.MAX_VALUE);
    }

    private String request(String method, String path, @Nullable String json, int maxBytes) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(path.startsWith("http") ? path : API + path)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28");
        String token = getToken();
        if (token != null) builder.header("Authorization", "Bearer " + token);
        RequestBody body = json == null ? null : RequestBody.create(json, JSON);
        if (body == null && (method.equals("POST") || method.equals("PUT") || method.equals("PATCH"))) {
            body = RequestBody.create("{}", JSON);
        }
        builder.method(method, body);
        return execute(builder.build(), maxBytes);
    }

    private String execute(Request request) throws IOException {
        return execute(request, Integer.MAX_VALUE);
    }

    private String execute(Request request, int maxBytes) throws IOException {
        try (Response response = http.newCall(request).execute()) {
            ResponseBody body = response.body();
            String text;
            if (body == null) {
                text = "";
            } else if (maxBytes == Integer.MAX_VALUE) {
                text = body.string();
            } else {
                try (InputStream in = body.byteStream()) {
                    text = new String(GitHubTextFile.readBounded(in, maxBytes), java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            if (!response.isSuccessful()) {
                String message = text;
                try {
                    message = new JSONObject(text).optString("message", text);
                } catch (JSONException ignored) {
                }
                if (response.code() == 401) {
                    throw new ApiException(401, AUTH_ERROR_MARK + " (HTTP 401: " + message + "). The saved token has expired,"
                            + " was revoked or is wrong. Open the drawer → GitHub, sign out and sign in again.");
                }
                throw new ApiException(response.code(), "HTTP " + response.code() + ": " + message);
            }
            return text;
        }
    }

    private void download(String url, File target) throws IOException {
        Request.Builder builder = new Request.Builder().url(url);
        String token = getToken();
        if (token != null) builder.header("Authorization", "Bearer " + token);
        try (Response response = http.newCall(builder.build()).execute()) {
            if (!response.isSuccessful()) throw new ApiException(response.code(), "HTTP " + response.code());
            ResponseBody body = response.body();
            if (body == null) throw new IOException("Empty response");
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            try (InputStream in = body.byteStream(); OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            }
        }
    }

    /** Folder where downloads go: Download/Sketchware Arena/GitHub. */
    @NonNull
    public static File downloadsFolder() {
        File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                "Sketchware Arena" + File.separator + "GitHub");
        dir.mkdirs();
        return dir;
    }
}
