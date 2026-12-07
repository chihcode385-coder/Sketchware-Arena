package pro.sketchware.firebase;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parsed google-services.json. Pure Java (org.json only). */
public final class GoogleServicesConfig {

    public String projectId;
    public String projectNumber;
    public String firebaseUrl;
    public String storageBucket;
    public final List<Client> clients = new ArrayList<>();

    public static final class Client {
        public String packageName;
        public String appId;
        public String apiKey;
        /** OAuth client of type 3 (web), needed for Google Sign-In */
        public String webClientId;
        /** SHA-1 fingerprints registered for Android OAuth clients, lower case hex without colons */
        public final List<String> certificateHashes = new ArrayList<>();
        public boolean hasAnalytics;
        public boolean hasAppInvite;
    }

    public static GoogleServicesConfig parse(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        GoogleServicesConfig config = new GoogleServicesConfig();
        JSONObject info = root.optJSONObject("project_info");
        if (info == null) throw new JSONException("This isn't a google-services.json file (project_info is missing)");
        config.projectId = emptyToNull(info.optString("project_id"));
        config.projectNumber = emptyToNull(info.optString("project_number"));
        config.firebaseUrl = emptyToNull(info.optString("firebase_url"));
        config.storageBucket = emptyToNull(info.optString("storage_bucket"));
        JSONArray clients = root.optJSONArray("client");
        if (clients != null) {
            for (int i = 0; i < clients.length(); i++) {
                JSONObject c = clients.getJSONObject(i);
                Client client = new Client();
                JSONObject clientInfo = c.optJSONObject("client_info");
                if (clientInfo != null) {
                    client.appId = emptyToNull(clientInfo.optString("mobilesdk_app_id"));
                    JSONObject android = clientInfo.optJSONObject("android_client_info");
                    if (android != null) client.packageName = emptyToNull(android.optString("package_name"));
                }
                JSONArray keys = c.optJSONArray("api_key");
                if (keys != null && keys.length() > 0) client.apiKey = emptyToNull(keys.getJSONObject(0).optString("current_key"));
                collectOAuth(c.optJSONArray("oauth_client"), client);
                JSONObject services = c.optJSONObject("services");
                if (services != null) {
                    JSONObject invite = services.optJSONObject("appinvite_service");
                    if (invite != null) {
                        client.hasAppInvite = true;
                        collectOAuth(invite.optJSONArray("other_platform_oauth_client"), client);
                    }
                    client.hasAnalytics = services.has("analytics_service");
                }
                config.clients.add(client);
            }
        }
        return config;
    }

    private static void collectOAuth(JSONArray oauth, Client client) throws JSONException {
        if (oauth == null) return;
        for (int i = 0; i < oauth.length(); i++) {
            JSONObject o = oauth.getJSONObject(i);
            int type = o.optInt("client_type");
            if (type == 3 && client.webClientId == null) client.webClientId = emptyToNull(o.optString("client_id"));
            JSONObject android = o.optJSONObject("android_info");
            if (type == 1 && android != null) {
                String hash = android.optString("certificate_hash").toLowerCase(Locale.ROOT).replace(":", "");
                if (!hash.isEmpty() && !client.certificateHashes.contains(hash)) client.certificateHashes.add(hash);
            }
        }
    }

    /** The client registered for {@code packageName}, or null. */
    public Client clientFor(String packageName) {
        for (Client c : clients) if (c.packageName != null && c.packageName.equals(packageName)) return c;
        return null;
    }

    public List<String> packageNames() {
        List<String> names = new ArrayList<>();
        for (Client c : clients) if (c.packageName != null) names.add(c.packageName);
        return names;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    // ------------------------------------------------------------------ Realtime Database

    public static final class DatabaseProbe {
        /** URL that answered, without "https://", or null */
        public String host;
        public String message;
    }

    /**
     * New Firebase projects don't list the Realtime Database in google-services.json. Tries the default
     * database URLs of the project (and follows "lives in a different region" answers).
     */
    public static DatabaseProbe probeDatabase(String projectId) {
        DatabaseProbe probe = new DatabaseProbe();
        if (projectId == null) {
            probe.message = "No project id";
            return probe;
        }
        List<String> candidates = new ArrayList<>();
        candidates.add(projectId + "-default-rtdb.firebaseio.com");
        candidates.add(projectId + ".firebaseio.com");
        Pattern regionUrl = Pattern.compile("https://([\\w.-]+\\.firebasedatabase\\.app)");
        for (int i = 0; i < candidates.size() && i < 5; i++) {
            String host = candidates.get(i);
            try {
                HttpURLConnection connection = (HttpURLConnection) new URL("https://" + host + "/.json?shallow=true").openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(10000);
                int code = connection.getResponseCode();
                InputStream in = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
                String body = in == null ? "" : new String(readAll(in), "UTF-8");
                connection.disconnect();
                if (code == 200 || code == 401) {
                    probe.host = host;
                    probe.message = code == 401 ? "found (rules deny public reads, that's fine)" : "found";
                    return probe;
                }
                Matcher m = regionUrl.matcher(body);
                if (m.find() && !candidates.contains(m.group(1))) candidates.add(m.group(1));
            } catch (Exception e) {
                probe.message = e.getMessage();
            }
        }
        if (probe.message == null) probe.message = "No Realtime Database found. Create one in the Firebase console → Build → Realtime Database.";
        return probe;
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        in.close();
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ SHA-1

    /** SHA-1 of a PEM / DER certificate, as "AA:BB:..". */
    public static String sha1OfCertificate(byte[] certificate) throws Exception {
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certificate));
        return fingerprint(cert.getEncoded());
    }

    public static String fingerprint(byte[] encoded) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(encoded);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            if (sb.length() > 0) sb.append(':');
            sb.append(String.format(Locale.US, "%02X", b));
        }
        return sb.toString();
    }

    public static String normalizeHash(String sha1) {
        return sha1 == null ? "" : sha1.toLowerCase(Locale.ROOT).replace(":", "");
    }
}
