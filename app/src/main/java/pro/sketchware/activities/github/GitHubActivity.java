package pro.sketchware.activities.github;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.bumptech.glide.Glide;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;

/**
 * GitHub page: sign in (device flow), the account (tap the avatar for your repositories), and search over all of GitHub.
 */
public class GitHubActivity extends GitHubBaseActivity {

    private volatile boolean polling;
    private MenuItem signOutItem;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding.toolbar.setTitle(R.string.github_title);
        binding.header.setVisibility(View.VISIBLE);
        binding.searchLayout.setVisibility(View.VISIBLE);
        binding.searchLayout.setHint(R.string.github_search_all);
        signOutItem = binding.toolbar.getMenu().add(R.string.github_sign_out);
        signOutItem.setOnMenuItemClickListener(item -> {
            confirmSignOut();
            return true;
        });

        binding.signInButton.setOnClickListener(v -> startDeviceFlow());
        binding.tokenButton.setOnClickListener(v -> signInWithToken());
        View.OnClickListener openRepos = v -> startActivity(new Intent(this, GitHubReposActivity.class));
        binding.avatar.setOnClickListener(openRepos);
        binding.accountLayout.setOnClickListener(openRepos);

        binding.searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                search();
                return true;
            }
            return false;
        });
        binding.searchLayout.setStartIconOnClickListener(v -> search());
        showEmpty(true, R.string.github_search_hint);
        updateAccount();
    }

    @Override
    public void onDestroy() {
        polling = false;
        super.onDestroy();
    }

    private void updateAccount() {
        boolean signedIn = client.isSignedIn();
        binding.signInLayout.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        binding.accountLayout.setVisibility(signedIn ? View.VISIBLE : View.GONE);
        signOutItem.setVisible(signedIn);
        if (!signedIn) return;
        JSONObject cached = client.getCachedUser();
        if (cached != null) showUser(cached);
        runAsync(client::fetchUser, this::showUser);
    }

    private void showUser(JSONObject user) {
        String name = text(user, "name");
        String login = text(user, "login");
        binding.accountName.setText(name.isEmpty() ? login : name);
        binding.accountLogin.setText("@" + login + " · " + getString(R.string.github_repo_count,
                user.optInt("public_repos") + user.optInt("total_private_repos")));
        Glide.with(this).load(text(user, "avatar_url")).placeholder(R.drawable.ic_github).into(binding.avatar);
    }

    // ------------------------------------------------------------------ sign in

    private void startDeviceFlow() {
        runAsync(client::requestDeviceCode, code -> {
            LinearLayout layout = new LinearLayout(this);
            layout.setOrientation(LinearLayout.VERTICAL);
            int pad = (int) (24 * getResources().getDisplayMetrics().density);
            layout.setPadding(pad, pad / 2, pad, 0);
            TextView message = new TextView(this);
            message.setText(getString(R.string.github_device_message, code.verificationUri));
            TextView codeView = new TextView(this);
            codeView.setText(code.userCode);
            codeView.setTextIsSelectable(true);
            codeView.setGravity(Gravity.CENTER);
            codeView.setTextSize(32);
            codeView.setLetterSpacing(0.1f);
            codeView.setPadding(0, pad / 2, 0, pad / 2);
            TextView status = new TextView(this);
            status.setText(R.string.github_device_waiting);
            status.setGravity(Gravity.CENTER);
            layout.addView(message);
            layout.addView(codeView);
            layout.addView(status);

            AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.github_sign_in)
                    .setView(layout)
                    .setPositiveButton(R.string.github_device_copy_open, null)
                    .setNegativeButton(R.string.common_word_cancel, (d, w) -> polling = false)
                    .setCancelable(false)
                    .create();
            dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText("GitHub code", code.userCode));
                SketchwareUtil.toast(getString(R.string.github_device_copied));
                openUrl(code.verificationUri);
            }));
            dialog.show();
            poll(code, dialog);
        });
    }

    private void poll(GitHubClient.DeviceCode code, AlertDialog dialog) {
        polling = true;
        new Thread(() -> {
            long deadline = System.currentTimeMillis() + code.expiresIn * 1000L;
            int interval = code.interval;
            String error = null;
            String token = null;
            while (polling && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(interval * 1000L);
                    if (!polling) return;
                    String result = client.pollDeviceToken(code);
                    if ("slow_down".equals(result)) {
                        interval += 5;
                    } else if (result != null) {
                        token = result;
                        break;
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    error = e.getMessage();
                    break;
                }
            }
            polling = false;
            String finalToken = token;
            String finalError = token == null && error == null ? getString(R.string.github_device_expired) : error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                dialog.dismiss();
                if (finalToken != null) {
                    client.setToken(finalToken);
                    SketchwareUtil.toast(getString(R.string.github_signed_in));
                    updateAccount();
                } else if (finalError != null) {
                    SketchwareUtil.toastError(finalError);
                }
            });
        }, "GitHubDeviceFlow").start();
    }

    private void signInWithToken() {
        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.github_sign_in_token),
                getString(R.string.github_token_hint), null, false, text -> {
                    String token = text.trim();
                    if (token.isEmpty()) return getString(R.string.github_token_hint);
                    client.setToken(token);
                    runAsync(client::fetchUser, user -> {
                        SketchwareUtil.toast(getString(R.string.github_signed_in));
                        updateAccount();
                    });
                    return null;
                });
    }

    private void confirmSignOut() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.github_sign_out)
                .setMessage(R.string.github_sign_out_message)
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.github_sign_out, (d, w) -> {
                    client.signOut();
                    updateAccount();
                })
                .show();
    }

    // ------------------------------------------------------------------ search

    private void search() {
        String query = binding.searchInput.getText() == null ? "" : binding.searchInput.getText().toString().trim();
        if (query.isEmpty()) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(binding.searchInput.getWindowToken(), 0);
        runAsync(() -> client.searchRepos(query), repos -> {
            List<GitHubEntryAdapter.Entry> entries = new ArrayList<>();
            for (JSONObject repo : repos) entries.add(repoEntry(repo, true));
            adapter.submit(entries);
            showEmpty(entries.isEmpty(), R.string.github_no_results);
        });
    }

    @Override
    public void onClick(GitHubEntryAdapter.Entry entry) {
        openBrowser((JSONObject) entry.data, true);
    }

    @Override
    public void onLongClick(GitHubEntryAdapter.Entry entry) {
        showReadOnlyRepoSheet((JSONObject) entry.data);
    }
}
