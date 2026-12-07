package pro.sketchware.activities.github;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.HashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import a.a.a.MapUtils;
import a.a.a.lC;
import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivityPlayPublishBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Run ▾ → Publish to Google Play: one tap builds a signed App Bundle on GitHub Actions and releases it on
 * the chosen Play Console track (internal / closed / open testing / production).
 */
public class PlayPublishActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private ActivityPlayPublishBinding binding;
    private String scId;
    private volatile boolean running;
    private volatile boolean canceled;

    public static void open(Activity activity, String scId) {
        activity.startActivity(new Intent(activity, PlayPublishActivity.class).putExtra(EXTRA_SC_ID, scId));
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityPlayPublishBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        if (scId == null) {
            finish();
            return;
        }
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!running) {
                    finish();
                    return;
                }
                new MaterialAlertDialogBuilder(PlayPublishActivity.this)
                        .setTitle(R.string.play_cancel_title)
                        .setMessage(R.string.play_cancel_message)
                        .setPositiveButton(R.string.play_cancel_upload, (d, w) -> {
                            canceled = true;
                            finish();
                        })
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show();
            }
        });

        PlayPublish.Settings settings = PlayPublish.Settings.load(this, scId);
        switch (settings.track) {
            case "alpha" -> binding.tracks.check(R.id.track_alpha);
            case "beta" -> binding.tracks.check(R.id.track_beta);
            case "production" -> binding.tracks.check(R.id.track_production);
            default -> binding.tracks.check(R.id.track_internal);
        }
        binding.tracks.setOnCheckedStateChangeListener((group, ids) -> updateRollout());
        binding.rollout.setValue(Math.max(5, Math.min(100, Math.round(settings.rolloutPercent / 5f) * 5)));
        binding.rollout.addOnChangeListener((slider, value, fromUser) -> updateRollout());
        binding.draft.setChecked(settings.draft);
        binding.bump.setChecked(settings.bumpVersionCode);
        binding.notes.setText(settings.notes);
        updateRollout();

        binding.btnSigning.setOnClickListener(v -> {
            GitHubSigning.showDialog(this, scId);
            binding.getRoot().postDelayed(this::refresh, 600);
        });
        binding.btnAccount.setOnClickListener(v -> pickServiceAccount());
        binding.btnHelp.setOnClickListener(v -> showHelp());
        binding.btnPublish.setOnClickListener(v -> confirmPublish());
        refresh();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null && !running) refresh();
    }

    @Override
    public void onDestroy() {
        canceled = true;
        executor.shutdownNow();
        super.onDestroy();
    }

    private String selectedTrack() {
        int id = binding.tracks.getCheckedChipId();
        if (id == R.id.track_alpha) return "alpha";
        if (id == R.id.track_beta) return "beta";
        if (id == R.id.track_production) return "production";
        return "internal";
    }

    private int trackLabel(String track) {
        return switch (track) {
            case "alpha" -> R.string.play_track_alpha;
            case "beta" -> R.string.play_track_beta;
            case "production" -> R.string.play_track_production;
            default -> R.string.play_track_internal;
        };
    }

    private void updateRollout() {
        boolean production = "production".equals(selectedTrack());
        binding.rolloutContainer.setVisibility(production ? View.VISIBLE : View.GONE);
        binding.rolloutLabel.setText(getString(R.string.play_rollout, Math.round(binding.rollout.getValue())));
    }

    private void refresh() {
        HashMap<String, Object> metadata = lC.b(scId);
        String appName = metadata == null ? scId : MapUtils.c(metadata, "my_app_name");
        binding.appName.setText(appName);
        int code = PlayPublish.versionCode(scId);
        binding.appInfo.setText(getString(R.string.play_app_info, PlayPublish.packageName(scId),
                PlayPublish.versionName(scId), code));

        GitHubSigning signing = GitHubSigning.load(this, scId);
        String problem = signing.validate();
        if (problem == null) {
            binding.signingStatus.setText(getString(R.string.play_signing_ok, signing.alias,
                    new File(signing.keystorePath).getName()));
        } else {
            binding.signingStatus.setText(getString(R.string.play_signing_missing, problem));
        }
        String email = PlayPublish.serviceAccountEmail(this, scId);
        binding.accountStatus.setText(email != null ? email : getString(R.string.play_account_missing));
    }

    private void pickServiceAccount() {
        FilePickerOptions options = new FilePickerOptions();
        options.setExtensions(new String[]{"json"});
        options.setTitle(getString(R.string.play_choose_json));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFileSelected(@NonNull File file) {
                try {
                    String email = PlayPublish.importServiceAccount(PlayPublishActivity.this, scId, file);
                    SketchwareUtil.toast(getString(R.string.play_account_saved, email));
                } catch (Exception e) {
                    SketchwareUtil.toastError(e.getMessage());
                }
                refresh();
            }
        }).show(getSupportFragmentManager(), "play_service_account");
    }

    private void showHelp() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.play_how_to)
                .setMessage(R.string.play_help)
                .setPositiveButton(R.string.common_word_ok, null)
                .setNeutralButton(R.string.play_open_docs, (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://developers.google.com/android-publisher/getting_started")));
                    } catch (Exception ignored) {
                    }
                })
                .show();
    }

    private PlayPublish.Settings currentSettings() {
        PlayPublish.Settings settings = new PlayPublish.Settings();
        settings.track = selectedTrack();
        settings.draft = binding.draft.isChecked();
        settings.bumpVersionCode = binding.bump.isChecked();
        settings.rolloutPercent = Math.round(binding.rollout.getValue());
        settings.releaseName = binding.releaseName.getText() == null ? "" : binding.releaseName.getText().toString().trim();
        settings.notes = binding.notes.getText() == null ? "" : binding.notes.getText().toString().trim();
        return settings;
    }

    private void confirmPublish() {
        if (!GitHubClient.get(this).isSignedIn()) {
            SketchwareUtil.toastError(getString(R.string.cloud_emulator_github_needed));
            return;
        }
        String problem = GitHubSigning.load(this, scId).validate();
        if (problem != null) {
            SketchwareUtil.toastError(getString(R.string.play_signing_missing, problem));
            GitHubSigning.showDialog(this, scId);
            return;
        }
        if (PlayPublish.serviceAccountFile(this, scId) == null) {
            SketchwareUtil.toastError(getString(R.string.play_account_missing));
            pickServiceAccount();
            return;
        }
        PlayPublish.Settings settings = currentSettings();
        settings.save(this, scId);
        int code = PlayPublish.versionCode(scId) + (settings.bumpVersionCode ? 1 : 0);
        String track = getString(trackLabel(settings.track));
        String message = getString(R.string.play_confirm_message, PlayPublish.packageName(scId), code, track);
        if ("production".equals(settings.track)) {
            message += "\n\n" + getString(R.string.play_confirm_production, settings.rolloutPercent);
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.play_publish)
                .setMessage(message)
                .setPositiveButton(R.string.play_publish, (d, w) -> publish(settings))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void publish(PlayPublish.Settings settings) {
        running = true;
        canceled = false;
        setFormEnabled(false);
        binding.progress.setVisibility(View.VISIBLE);
        binding.log.setVisibility(View.GONE);
        binding.status.setText(R.string.play_starting);
        executor.execute(() -> {
            try {
                PlayPublish.Result result = PlayPublish.publish(getApplicationContext(), scId, settings, new PlayPublish.Listener() {
                    @Override
                    public void onProgress(String message) {
                        runOnUiThread(() -> {
                            if (!isFinishing()) binding.status.setText(message);
                        });
                    }

                    @Override
                    public boolean isCanceled() {
                        return canceled;
                    }
                });
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    done();
                    String text = "✅ " + result.message + (result.aab != null
                            ? "\n\n" + getString(R.string.play_aab_saved, result.aab.getAbsolutePath()) : "");
                    binding.status.setText(text);
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.play_done_title)
                            .setMessage(text)
                            .setPositiveButton(R.string.common_word_ok, null)
                            .setNeutralButton(R.string.play_open_console, (d, w) -> {
                                try {
                                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/console")));
                                } catch (Exception ignored) {
                                }
                            })
                            .show();
                });
            } catch (CancellationException ignored) {
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    done();
                    String message = e.getMessage() == null ? e.toString() : e.getMessage();
                    int split = message.indexOf("\n\n");
                    binding.status.setText("❌ " + (split > 0 ? message.substring(0, split) : message));
                    if (split > 0) {
                        binding.log.setText(message.substring(split + 2));
                        binding.log.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    private void done() {
        running = false;
        binding.progress.setVisibility(View.GONE);
        setFormEnabled(true);
        refresh();
    }

    private void setFormEnabled(boolean enabled) {
        binding.btnPublish.setEnabled(enabled);
        binding.btnSigning.setEnabled(enabled);
        binding.btnAccount.setEnabled(enabled);
        binding.tracks.setEnabled(enabled);
        for (int i = 0; i < binding.tracks.getChildCount(); i++) binding.tracks.getChildAt(i).setEnabled(enabled);
        binding.draft.setEnabled(enabled);
        binding.bump.setEnabled(enabled);
        binding.rollout.setEnabled(enabled);
        binding.releaseName.setEnabled(enabled);
        binding.notes.setEnabled(enabled);
    }
}
