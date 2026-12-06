package pro.sketchware.activities.github;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;

import a.a.a.wq;
import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import pro.sketchware.R;
import pro.sketchware.databinding.DialogGithubSigningBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Per-project release signing for the GitHub Actions build. The keystore and passwords are kept in the app's
 * private storage and handed to the (private, temporary) build repository as workflow_dispatch inputs only:
 * they're never committed, and the workflow masks the passwords in the log.
 */
public final class GitHubSigning {

    private static final String PREFS = "github_signing";
    /** GitHub limits the size of the workflow_dispatch payload. */
    private static final int MAX_KEYSTORE_BASE64 = 60_000;

    public boolean enabled;
    public String keystorePath = "";
    public String storePassword = "";
    public String alias = "";
    public String keyPassword = "";

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @NonNull
    public static GitHubSigning load(@NonNull Context context, @NonNull String scId) {
        SharedPreferences prefs = prefs(context);
        GitHubSigning signing = new GitHubSigning();
        signing.enabled = prefs.getBoolean(scId + ".enabled", false);
        signing.keystorePath = prefs.getString(scId + ".keystore", defaultKeystore());
        signing.storePassword = prefs.getString(scId + ".store_password", "");
        signing.alias = prefs.getString(scId + ".alias", "");
        signing.keyPassword = prefs.getString(scId + ".key_password", "");
        return signing;
    }

    public void save(@NonNull Context context, @NonNull String scId) {
        prefs(context).edit()
                .putBoolean(scId + ".enabled", enabled)
                .putString(scId + ".keystore", keystorePath)
                .putString(scId + ".store_password", storePassword)
                .putString(scId + ".alias", alias)
                .putString(scId + ".key_password", keyPassword)
                .apply();
    }

    private static String defaultKeystore() {
        try {
            return wq.getAbsolutePathOf(wq.D);
        } catch (Exception e) {
            return "";
        }
    }

    /** @return null when the configuration is usable, else the problem */
    @Nullable
    public String validate() {
        if (keystorePath == null || !new File(keystorePath).isFile()) return "Keystore not found: " + keystorePath;
        if (storePassword == null || storePassword.isEmpty()) return "Keystore password is empty";
        if (alias == null || alias.isEmpty()) return "Key alias is empty";
        return null;
    }

    /** Base64 of the keystore file, for the workflow input. */
    public String keystoreBase64() throws IOException {
        byte[] bytes = GitHubActionsBuild.readFile(new File(keystorePath));
        String encoded = Base64.encodeToString(bytes, Base64.NO_WRAP);
        if (encoded.length() > MAX_KEYSTORE_BASE64) {
            throw new IOException("The keystore is too big for a GitHub Actions build (" + bytes.length + " bytes)");
        }
        return encoded;
    }

    public String effectiveKeyPassword() {
        return keyPassword == null || keyPassword.isEmpty() ? storePassword : keyPassword;
    }

    // ------------------------------------------------------------------ UI

    public static void showDialog(@NonNull FragmentActivity activity, @NonNull String scId) {
        GitHubSigning signing = load(activity, scId);
        DialogGithubSigningBinding binding = DialogGithubSigningBinding.inflate(activity.getLayoutInflater());
        binding.enabled.setChecked(signing.enabled);
        binding.keystore.setText(signing.keystorePath);
        binding.storePassword.setText(signing.storePassword);
        binding.alias.setText(signing.alias);
        binding.keyPassword.setText(signing.keyPassword);
        binding.keystoreLayout.setEndIconOnClickListener(v -> {
            FilePickerOptions options = new FilePickerOptions();
            options.setExtensions(new String[]{"jks", "keystore", "p12", "pfx", "bks"});
            options.setTitle(activity.getString(R.string.github_signing_keystore));
            new FilePickerDialogFragment(options, new FilePickerCallback() {
                @Override
                public void onFileSelected(@NonNull File file) {
                    binding.keystore.setText(file.getAbsolutePath());
                }
            }).show(activity.getSupportFragmentManager(), "keystore_picker");
        });
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.github_signing_title)
                .setView(binding.getRoot())
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            GitHubSigning updated = new GitHubSigning();
            updated.enabled = binding.enabled.isChecked();
            updated.keystorePath = text(binding.keystore.getText());
            updated.storePassword = text(binding.storePassword.getText());
            updated.alias = text(binding.alias.getText());
            updated.keyPassword = text(binding.keyPassword.getText());
            if (updated.enabled) {
                String problem = updated.validate();
                if (problem != null) {
                    SketchwareUtil.toastError(problem);
                    return;
                }
            }
            updated.save(activity, scId);
            SketchwareUtil.toast(activity.getString(updated.enabled ? R.string.github_signing_on : R.string.github_signing_off));
            dialog.dismiss();
        }));
        dialog.show();
    }

    private static String text(@Nullable CharSequence text) {
        return text == null ? "" : text.toString().trim();
    }
}
