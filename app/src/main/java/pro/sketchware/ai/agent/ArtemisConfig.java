package pro.sketchware.ai.agent;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Local Artemis bridge preferences. The optional bearer token is encrypted with an Android Keystore key. */
public final class ArtemisConfig {
    private static final String PREFS = "agent_artemis";
    private static final String KEY_ALIAS = "sketchware_artemis_token_v1";
    private static final String KEY_ENDPOINT = "endpoint";
    private static final String KEY_TOKEN = "token_enc";
    private static final String KEY_DEVICE = "device";
    private static final String KEY_PROFILE = "profile";
    private static final String KEY_APK_PATH = "apk_path";
    private static final String KEY_LAST_TASK = "last_task";

    private ArtemisConfig() {}

    public static String endpoint(Context context) { return prefs(context).getString(KEY_ENDPOINT, "").trim(); }
    public static String device(Context context) { return prefs(context).getString(KEY_DEVICE, "").trim(); }
    public static String profile(Context context) { return prefs(context).getString(KEY_PROFILE, "flash"); }
    public static String apkPath(Context context) { return prefs(context).getString(KEY_APK_PATH, "").trim(); }
    public static String lastTask(Context context) { return prefs(context).getString(KEY_LAST_TASK, "").trim(); }
    public static void setLastTask(Context context, String taskId) { prefs(context).edit().putString(KEY_LAST_TASK, taskId == null ? "" : taskId).apply(); }

    public static String token(Context context) {
        String encoded = prefs(context).getString(KEY_TOKEN, "");
        if (encoded.isEmpty()) return "";
        try {
            byte[] packed = Base64.decode(encoded, Base64.NO_WRAP);
            ByteBuffer buffer = ByteBuffer.wrap(packed);
            int ivLength = buffer.getInt();
            if (ivLength < 12 || ivLength > 16 || ivLength > buffer.remaining()) return "";
            byte[] iv = new byte[ivLength];
            buffer.get(iv);
            byte[] cipherText = new byte[buffer.remaining()];
            buffer.get(cipherText);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    public static void save(Context context, String endpoint, String token, String device, String profile, String apkPath) throws Exception {
        String normalized = endpoint == null ? "" : endpoint.trim().replaceAll("/+$", "");
        String encrypted = "";
        if (token != null && !token.trim().isEmpty()) {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getKey());
            byte[] iv = cipher.getIV();
            byte[] ciphertext = cipher.doFinal(token.trim().getBytes(StandardCharsets.UTF_8));
            ByteBuffer packed = ByteBuffer.allocate(4 + iv.length + ciphertext.length);
            packed.putInt(iv.length).put(iv).put(ciphertext);
            encrypted = Base64.encodeToString(packed.array(), Base64.NO_WRAP);
        }
        prefs(context).edit()
                .putString(KEY_ENDPOINT, normalized)
                .putString(KEY_TOKEN, encrypted)
                .putString(KEY_DEVICE, device == null ? "" : device.trim())
                .putString(KEY_PROFILE, "pro".equalsIgnoreCase(profile) ? "pro" : "flash")
                .putString(KEY_APK_PATH, apkPath == null ? "" : apkPath.trim())
                .apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SecretKey getKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        java.security.Key existing = keyStore.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
