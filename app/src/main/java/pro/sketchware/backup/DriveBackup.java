package pro.sketchware.backup;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import a.a.a.MapUtils;
import a.a.a.lC;
import mod.hey.studios.project.backup.BackupFactory;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Automatic backups of Sketchware projects to Google Drive.
 * <p>
 * Sign-in uses Google's OAuth device flow ("TVs and Limited Input devices" client) with the
 * {@code drive.file} scope: the app only sees the files it created. Every backup is a normal .swb file in the
 * Drive folder "Sketchware Arena Backups"; each project keeps one file that is updated (Drive keeps the
 * older versions in the file's history).
 */
public final class DriveBackup {

    private static final String TAG = "DriveBackup";
    private static final String PREFS = "drive_backup";
    public static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    private static final String DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code";
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String FILES_URL = "https://www.googleapis.com/drive/v3/files";
    private static final String UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files";
    private static final String FOLDER_NAME = "Sketchware Arena Backups";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final MediaType OCTET = MediaType.get("application/octet-stream");

    /** Backup interval values (hours). 0 = after every save. */
    public static final int[] INTERVALS = {0, 1, 6, 24};

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static DriveBackup instance;

    private final Context context;
    private final SharedPreferences prefs;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(300, TimeUnit.SECONDS)
            .build();

    public static synchronized DriveBackup get(@NonNull Context context) {
        if (instance == null) instance = new DriveBackup(context.getApplicationContext());
        return instance;
    }

    private DriveBackup(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ settings

    public String getClientId() {
        return prefs.getString("client_id", "");
    }

    public String getClientSecret() {
        return prefs.getString("client_secret", "");
    }

    public void setClient(String clientId, String clientSecret) {
        prefs.edit().putString("client_id", clientId.trim()).putString("client_secret", clientSecret.trim()).apply();
    }

    public boolean isSignedIn() {
        return !prefs.getString("refresh_token", "").isEmpty();
    }

    public boolean isEnabled() {
        return prefs.getBoolean("enabled", false);
    }

    public void setEnabled(boolean enabled) {
        prefs.edit().putBoolean("enabled", enabled).apply();
    }

    public int getIntervalHours() {
        return prefs.getInt("interval", 0);
    }

    public void setIntervalHours(int hours) {
        prefs.edit().putInt("interval", hours).apply();
    }

    public String getAccount() {
        return prefs.getString("account", "");
    }

    public long getLastBackup(String scId) {
        return prefs.getLong("last." + scId, 0);
    }

    public String getLastStatus() {
        return prefs.getString("last_status", "");
    }

    public void signOut() {
        prefs.edit().remove("refresh_token").remove("access_token").remove("expires_at").remove("account")
                .remove("folder_id").apply();
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("file.")) editor.remove(key);
        }
        editor.apply();
    }

    // ------------------------------------------------------------------ device flow

    public static final class DeviceCode {
        public final String deviceCode;
        public final String userCode;
        public final String verificationUrl;
        public final int interval;
        public final long expiresAt;

        DeviceCode(JSONObject json) {
            deviceCode = json.optString("device_code");
            userCode = json.optString("user_code");
            verificationUrl = json.optString("verification_url", json.optString("verification_uri", "https://www.google.com/device"));
            interval = Math.max(5, json.optInt("interval", 5));
            expiresAt = System.currentTimeMillis() + json.optInt("expires_in", 1800) * 1000L;
        }
    }

    public DeviceCode requestDeviceCode() throws IOException, JSONException {
        if (getClientId().isEmpty()) throw new IOException("Enter your Google OAuth client ID first");
        FormBody body = new FormBody.Builder()
                .add("client_id", getClientId())
                .add("scope", SCOPE)
                .build();
        return new DeviceCode(new JSONObject(post(DEVICE_CODE_URL, body)));
    }

    /**
     * @return true when signed in, false while the user hasn't confirmed yet
     */
    public boolean pollDeviceToken(DeviceCode code) throws IOException, JSONException {
        FormBody body = new FormBody.Builder()
                .add("client_id", getClientId())
                .add("client_secret", getClientSecret())
                .add("device_code", code.deviceCode)
                .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .build();
        Request request = new Request.Builder().url(TOKEN_URL).post(body).build();
        try (Response response = http.newCall(request).execute()) {
            String text = bodyOf(response);
            JSONObject json = new JSONObject(text.isEmpty() ? "{}" : text);
            if (response.isSuccessful()) {
                storeTokens(json);
                try {
                    fetchAccount();
                } catch (Exception e) {
                    Log.w(TAG, "Couldn't read the account", e);
                }
                return true;
            }
            String error = json.optString("error");
            if ("authorization_pending".equals(error) || "slow_down".equals(error)) return false;
            throw new IOException(json.optString("error_description", error.isEmpty() ? "HTTP " + response.code() : error));
        }
    }

    private void storeTokens(JSONObject json) {
        SharedPreferences.Editor editor = prefs.edit()
                .putString("access_token", json.optString("access_token"))
                .putLong("expires_at", System.currentTimeMillis() + (json.optInt("expires_in", 3600) - 60) * 1000L);
        String refresh = json.optString("refresh_token", "");
        if (!refresh.isEmpty()) editor.putString("refresh_token", refresh);
        editor.apply();
    }

    private void fetchAccount() throws IOException, JSONException {
        JSONObject about = new JSONObject(api("GET", "https://www.googleapis.com/drive/v3/about?fields=user", null));
        JSONObject user = about.optJSONObject("user");
        if (user != null) prefs.edit().putString("account", user.optString("emailAddress", user.optString("displayName"))).apply();
    }

    private String accessToken() throws IOException, JSONException {
        String token = prefs.getString("access_token", "");
        if (!token.isEmpty() && System.currentTimeMillis() < prefs.getLong("expires_at", 0)) return token;
        String refresh = prefs.getString("refresh_token", "");
        if (refresh.isEmpty()) throw new IOException("Not signed in to Google Drive");
        FormBody body = new FormBody.Builder()
                .add("client_id", getClientId())
                .add("client_secret", getClientSecret())
                .add("refresh_token", refresh)
                .add("grant_type", "refresh_token")
                .build();
        storeTokens(new JSONObject(post(TOKEN_URL, body)));
        return prefs.getString("access_token", "");
    }

    // ------------------------------------------------------------------ backups

    /** Called after a project was saved: backs it up in the background when auto-backup is due. */
    public static void onProjectSaved(@NonNull Context context, @NonNull String scId) {
        DriveBackup drive = get(context);
        if (!drive.isEnabled() || !drive.isSignedIn()) return;
        long last = drive.getLastBackup(scId);
        long interval = drive.getIntervalHours() * 3_600_000L;
        if (interval > 0 && System.currentTimeMillis() - last < interval) return;
        EXECUTOR.execute(() -> {
            try {
                drive.backupProject(scId);
            } catch (Exception e) {
                Log.w(TAG, "Auto backup of " + scId + " failed", e);
                drive.prefs.edit().putString("last_status", "Backup of #" + scId + " failed: " + e.getMessage()).apply();
            }
        });
    }

    public interface Progress {
        void onProgress(String message);
    }

    /** Backs up all projects now (call from a background thread). */
    public int backupAll(@Nullable Progress progress) throws Exception {
        int count = 0;
        for (HashMap<String, Object> project : lC.a()) {
            String scId = MapUtils.c(project, "sc_id");
            if (scId == null || scId.isEmpty()) continue;
            if (progress != null) progress.onProgress("Backing up " + MapUtils.c(project, "my_ws_name") + " (#" + scId + ")");
            backupProject(scId);
            count++;
        }
        return count;
    }

    /** Creates a .swb of the project and uploads it (call from a background thread). */
    public synchronized void backupProject(String scId) throws Exception {
        HashMap<String, Object> metadata = lC.b(scId);
        String name = metadata == null ? scId : MapUtils.c(metadata, "my_ws_name");
        if (name == null || name.isEmpty()) name = scId;
        BackupFactory factory = new BackupFactory(scId);
        factory.setBackupLocalLibs(false);
        factory.setBackupCustomBlocks(true);
        factory.backup(context, name);
        File out = factory.getOutFile();
        if (out == null || !out.isFile()) throw new IOException("Couldn't create the backup: " + factory.getError());
        String driveName = name + " (" + scId + ")." + BackupFactory.EXTENSION;
        upload(scId, out, driveName);
        prefs.edit().putLong("last." + scId, System.currentTimeMillis())
                .putString("last_status", "Backed up " + driveName + " at " + java.text.DateFormat.getDateTimeInstance().format(new java.util.Date()))
                .apply();
    }

    private String folderId() throws IOException, JSONException {
        String id = prefs.getString("folder_id", "");
        if (!id.isEmpty()) {
            try {
                JSONObject folder = new JSONObject(api("GET", FILES_URL + "/" + id + "?fields=id,trashed", null));
                if (!folder.optBoolean("trashed")) return id;
            } catch (ApiException e) {
                if (e.code != 404) throw e;
            }
        }
        JSONObject meta = new JSONObject().put("name", FOLDER_NAME).put("mimeType", "application/vnd.google-apps.folder");
        id = new JSONObject(api("POST", FILES_URL + "?fields=id", meta.toString())).getString("id");
        prefs.edit().putString("folder_id", id).apply();
        return id;
    }

    private void upload(String scId, File file, String driveName) throws IOException, JSONException {
        String fileId = prefs.getString("file." + scId, "");
        String location = null;
        if (!fileId.isEmpty()) {
            try {
                location = startResumable("PATCH", UPLOAD_URL + "/" + fileId + "?uploadType=resumable&fields=id",
                        new JSONObject().put("name", driveName).toString());
            } catch (ApiException e) {
                if (e.code != 404) throw e;
                fileId = "";
            }
        }
        if (location == null) {
            JSONObject meta = new JSONObject().put("name", driveName)
                    .put("parents", new org.json.JSONArray().put(folderId()));
            location = startResumable("POST", UPLOAD_URL + "?uploadType=resumable&fields=id", meta.toString());
        }
        Request request = new Request.Builder().url(location)
                .header("Authorization", "Bearer " + accessToken())
                .put(RequestBody.create(file, OCTET))
                .build();
        try (Response response = http.newCall(request).execute()) {
            String text = bodyOf(response);
            if (!response.isSuccessful()) throw new ApiException(response.code(), "Upload failed: HTTP " + response.code() + " " + text);
            String id = new JSONObject(text).optString("id", fileId);
            prefs.edit().putString("file." + scId, id).apply();
        }
    }

    private String startResumable(String method, String url, String metadata) throws IOException, JSONException {
        Request request = new Request.Builder().url(url)
                .header("Authorization", "Bearer " + accessToken())
                .header("X-Upload-Content-Type", "application/octet-stream")
                .method(method, RequestBody.create(metadata, JSON))
                .build();
        try (Response response = http.newCall(request).execute()) {
            String text = bodyOf(response);
            if (!response.isSuccessful()) throw new ApiException(response.code(), "HTTP " + response.code() + " " + text);
            String location = response.header("Location");
            if (location == null) throw new IOException("Google Drive didn't return an upload URL");
            return location;
        }
    }

    // ------------------------------------------------------------------ http

    public static class ApiException extends IOException {
        public final int code;

        ApiException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private String api(String method, String url, @Nullable String json) throws IOException, JSONException {
        RequestBody body = json == null ? null : RequestBody.create(json, JSON);
        Request request = new Request.Builder().url(url)
                .header("Authorization", "Bearer " + accessToken())
                .method(method, body)
                .build();
        try (Response response = http.newCall(request).execute()) {
            String text = bodyOf(response);
            if (!response.isSuccessful()) throw new ApiException(response.code(), "HTTP " + response.code() + " " + text);
            return text;
        }
    }

    private String post(String url, RequestBody body) throws IOException {
        Request request = new Request.Builder().url(url).post(body).build();
        try (Response response = http.newCall(request).execute()) {
            String text = bodyOf(response);
            if (!response.isSuccessful()) {
                String message = text;
                try {
                    JSONObject json = new JSONObject(text);
                    message = json.optString("error_description", json.optString("error", text));
                } catch (JSONException ignored) {
                }
                throw new ApiException(response.code(), "HTTP " + response.code() + ": " + message);
            }
            return text;
        }
    }

    private static String bodyOf(Response response) throws IOException {
        ResponseBody body = response.body();
        return body == null ? "" : body.string();
    }
}
