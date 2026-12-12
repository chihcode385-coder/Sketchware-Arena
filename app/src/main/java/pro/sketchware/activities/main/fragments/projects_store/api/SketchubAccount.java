package pro.sketchware.activities.main.fragments.projects_store.api;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.crypto.Cipher;

import pro.sketchware.BuildConfig;

/**
 * Sketchware Arena: direct Sketchub downloads with the user's own API key and Sketchub account (no web page, no
 * captcha), as documented on docs.sketchub.in:
 * <ul>
 *     <li>API key: free from sketchub.in/temp/register_api.php (Sketchub email + password);</li>
 *     <li>{@code POST sketchub.in/api/v2/download_project.php} (uid, project_id, RSA encrypted email and password,
 *     api_key) answers with a link to the project's zip;</li>
 *     <li>{@code POST sketchub.in/api/v3/find_username.php} turns a username into the uid.</li>
 * </ul>
 * Only the RSA encrypted email and password are stored, as the documentation asks. Blocking calls: background thread.
 */
public final class SketchubAccount {

    public static final String REGISTER_API_URL = "https://sketchub.in/temp/register_api.php";
    private static final String API = "https://sketchub.in/api/";
    /** Sketchub's public RSA key (docs.sketchub.in/v2/introduction#public-rsa-key). */
    private static final String RSA_PUBLIC_KEY = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCf2SQMF+zZxh55m6mpjd+gmCTpcTuEO9Juz3+wFrtaDl5W+"
            + "gq83T0PQyZ0NHKtsE7wAqCt2Nf2pQUcJpjzveubtqrmE7/JmVXdvsJduwtoIZT2g/SmyXTAIvB0T6+0YRKweHbioVYEOfn70r3Nv2ommAbcv5B1PVCC"
            + "K3FiSMEffwIDAQAB";
    private static final String PREFS = "sketchub_account";
    /** Sketchware Arena's Sketchub API key (Web API key, 200 queries per hour). */
    public static final String BUILT_IN_API_KEY = "69fa8294-abfb-49a1-8949-0ad8b24adf0d";

    public String apiKey = "";
    public String uid = "";
    public String userName = "";
    public String emailEncrypted = "";
    public String passwordEncrypted = "";

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static SketchubAccount load(Context context) {
        SharedPreferences prefs = prefs(context);
        SketchubAccount account = new SketchubAccount();
        account.apiKey = prefs.getString("api_key", "");
        if (account.apiKey.trim().isEmpty()) account.apiKey = builtInKey();
        account.uid = prefs.getString("uid", "");
        account.userName = prefs.getString("user_name", "");
        account.emailEncrypted = prefs.getString("email", "");
        account.passwordEncrypted = prefs.getString("password", "");
        return account;
    }

    public void save(Context context) {
        prefs(context).edit()
                .putString("api_key", apiKey)
                .putString("uid", uid)
                .putString("user_name", userName)
                .putString("email", emailEncrypted)
                .putString("password", passwordEncrypted)
                .apply();
    }

    public static void clear(Context context) {
        prefs(context).edit().clear().apply();
    }

    /** The key of the build (SKETCHUB_API_KEY) if set, else Sketchware Arena's. */
    public static String builtInKey() {
        String build = BuildConfig.SKETCHUB_API_KEY;
        if (build != null && !build.trim().isEmpty() && !"null".equals(build.trim())) return build.trim();
        return BUILT_IN_API_KEY;
    }

    /** The API key for the store lists. */
    public static String effectiveApiKey(Context context) {
        String own = load(context).apiKey;
        if (own != null && !own.trim().isEmpty()) return own.trim();
        return builtInKey();
    }

    /**
     * Signs in with the Sketchub email and password only (API v2 login, no captcha needed with an API key) and
     * keeps the uid with the RSA encrypted email and password.
     */
    public static SketchubAccount signIn(String email, String password) throws Exception {
        SketchubAccount account = new SketchubAccount();
        account.apiKey = builtInKey();
        account.emailEncrypted = encrypt(email.trim());
        account.passwordEncrypted = encrypt(password);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("email", account.emailEncrypted);
        form.put("password", account.passwordEncrypted);
        form.put("login", "true");
        form.put("api_key", account.apiKey);
        JSONObject json = postJson(API + "v2/login.php", form);
        String uid = json.optString("uid", "");
        if (!"success".equals(json.optString("status")) || uid.isEmpty() || "null".equals(uid)) {
            throw new IOException("Sketchub: " + message(json, "sign in failed"));
        }
        account.uid = uid;
        account.userName = email.trim();
        return account;
    }

    /** Everything a direct download needs is set. */
    public boolean canDownload() {
        return !apiKey.isEmpty() && !uid.isEmpty() && !emailEncrypted.isEmpty() && !passwordEncrypted.isEmpty();
    }

    /** RSA (PKCS#1 v1.5) with Sketchub's public key, Base64. */
    public static String encrypt(String plain) throws Exception {
        byte[] der = Base64.decode(RSA_PUBLIC_KEY, Base64.DEFAULT);
        PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return Base64.encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    /** The uid of a Sketchub username (API v3). */
    public static String findUid(String apiKey, String userName) throws IOException {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("api_key", apiKey);
        form.put("user_name", userName);
        JSONObject json = postJson(API + "v3/find_username.php", form);
        String uid = json.optString("uid", "");
        if (!"success".equals(json.optString("status")) || uid.isEmpty()) {
            throw new IOException(message(json, "Sketchub doesn't know the username " + userName));
        }
        return uid;
    }

    /** Checks the API key with the details of a public project (API v3). */
    public static void checkApiKey(String apiKey) throws IOException {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("api_key", apiKey);
        form.put("project_id", "9");
        JSONObject json = postJson(API + "v3/get_project_details", form);
        if (!"success".equals(json.optString("status"))) throw new IOException(message(json, "The API key was refused"));
    }

    /** The link to the project's zip (API v2, the user's account). */
    public String downloadLink(String projectId) throws IOException {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("uid", uid);
        form.put("project_id", projectId);
        form.put("email", emailEncrypted);
        form.put("password", passwordEncrypted);
        form.put("api_key", apiKey);
        JSONObject json = postJson(API + "v2/download_project.php", form);
        String link = json.optString("message", "");
        if (!"success".equals(json.optString("status")) || !link.startsWith("http")) {
            throw new IOException("Sketchub: " + message(json, "the download was refused"));
        }
        return link;
    }

    /**
     * Downloads the project into {@code target} as a Sketchware backup (.swb). Sketchub sends every project as a zip:
     * either the .swb itself or a zip around it, which is unpacked.
     */
    public void download(String projectId, File target) throws IOException {
        String link = downloadLink(projectId);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        File zip = new File(target.getAbsolutePath() + ".download");
        HttpURLConnection connection = (HttpURLConnection) new URL(link).openConnection();
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(120000);
        connection.setRequestProperty("User-Agent", SketchubWeb.userAgent());
        try {
            int code = connection.getResponseCode();
            if (code >= 400) throw new IOException("Sketchub file: HTTP " + code);
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(zip)) {
                copy(in, out);
            }
        } finally {
            connection.disconnect();
        }
        try {
            unwrap(zip, target);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
        }
    }

    /** A .swb is a zip with "project" / "data" entries; anything else is a zip that contains the backup. */
    private static void unwrap(File zip, File target) throws IOException {
        String inner = null;
        boolean isBackup = false;
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                String name = entry.getName();
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if (name.equals("project") || name.startsWith("data/") || name.startsWith("res/")
                        || name.equals("file") || name.equals("library") || name.equals("view") || name.equals("logic")) {
                    isBackup = true;
                }
                if (!entry.isDirectory() && (lower.endsWith(".swb") || lower.endsWith(".sh") || lower.endsWith(".zip"))
                        && inner == null) {
                    inner = name;
                }
            }
        }
        if (isBackup || inner == null) {
            copyFile(zip, target);
            return;
        }
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.getName().equals(inner)) {
                    try (OutputStream out = new FileOutputStream(target)) {
                        copy(in, out);
                    }
                    return;
                }
            }
        }
        throw new IOException("The project's zip is empty");
    }

    private static void copyFile(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            copy(in, out);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
    }

    private static String message(JSONObject json, String fallback) {
        String message = json.optString("message", "");
        return message.isEmpty() || "null".equals(message) ? fallback : message;
    }

    /** POSTs a form; Sketchub sometimes appends a second JSON object: the first one is read. */
    private static JSONObject postJson(String url, Map<String, String> form) throws IOException {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(30000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        connection.setRequestProperty("User-Agent", SketchubWeb.userAgent());
        try {
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = stream == null ? "" : read(stream);
            int start = text.indexOf('{');
            if (start < 0) throw new IOException("Sketchub: HTTP " + code + (text.isEmpty() ? "" : " " + strip(text)));
            try {
                return new JSONObject(new org.json.JSONTokener(text.substring(start)));
            } catch (Exception e) {
                throw new IOException("Sketchub answered: " + strip(text));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String strip(String html) {
        String plain = html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
        return plain.length() > 200 ? plain.substring(0, 200) + "…" : plain;
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(input, out);
            return out.toString("UTF-8");
        }
    }

    @Nullable
    public static String nonEmpty(@Nullable String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}
