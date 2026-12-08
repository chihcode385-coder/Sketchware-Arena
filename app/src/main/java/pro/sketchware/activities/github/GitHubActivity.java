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
        binding.searchSettings.setVisibility(View.VISIBLE);
        binding.searchSettings.setOnClickListener(v -> showSearchSettings());
        updateSearchHint();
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
                    String token = GitHubClient.normalizeToken(text);
                    if (token.isEmpty()) return getString(R.string.github_token_hint);
                    // check it first: a rejected token must not be saved (it would look signed in and fail with 401 later)
                    runAsync(() -> client.verifyToken(token), user -> {
                        client.setToken(token);
                        runAsync(client::fetchUser, u -> {
                            SketchwareUtil.toast(getString(R.string.github_signed_in));
                            updateAccount();
                        });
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

    private static final String PREFS = "github_search";
    private static final String KEY_TYPE = "type";
    private static final String KEY_LANGUAGE = "language";
    private static final String TYPE_REPOS = "repos";
    private static final String TYPE_USERS = "users";
    private static final String[] LANGUAGES = {"Java", "Kotlin", "Dart", "JavaScript", "TypeScript", "Python", "C",
            "C++", "C#", "Go", "Rust", "Swift", "PHP", "Ruby", "HTML", "CSS", "Shell", "Lua", "Smali"};

    private android.content.SharedPreferences searchPrefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private void updateSearchHint() {
        boolean users = TYPE_USERS.equals(searchPrefs().getString(KEY_TYPE, TYPE_REPOS));
        String language = searchPrefs().getString(KEY_LANGUAGE, "");
        String hint = getString(users ? R.string.github_search_users_hint : R.string.github_search_all);
        if (!language.isEmpty()) hint += " · " + language;
        binding.searchLayout.setHint(hint);
    }

    /** ⚙ next to the search field: language filter and search type (repository name / username). */
    private void showSearchSettings() {
        com.google.android.material.bottomsheet.BottomSheetDialog sheet =
                new com.google.android.material.bottomsheet.BottomSheetDialog(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.github_search_settings);
        title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge);
        root.addView(title);

        TextView typeLabel = new TextView(this);
        typeLabel.setText(R.string.github_search_type);
        typeLabel.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge);
        typeLabel.setPadding(0, pad, 0, pad / 3);
        root.addView(typeLabel);

        com.google.android.material.button.MaterialButtonToggleGroup typeGroup =
                new com.google.android.material.button.MaterialButtonToggleGroup(this);
        typeGroup.setSingleSelection(true);
        typeGroup.setSelectionRequired(true);
        com.google.android.material.button.MaterialButton reposButton = new com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        reposButton.setId(View.generateViewId());
        reposButton.setText(R.string.github_search_type_repos);
        com.google.android.material.button.MaterialButton usersButton = new com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        usersButton.setId(View.generateViewId());
        usersButton.setText(R.string.github_search_type_users);
        LinearLayout.LayoutParams weight = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        typeGroup.addView(reposButton, weight);
        typeGroup.addView(usersButton, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        boolean users = TYPE_USERS.equals(searchPrefs().getString(KEY_TYPE, TYPE_REPOS));
        typeGroup.check(users ? usersButton.getId() : reposButton.getId());
        root.addView(typeGroup, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView languageLabel = new TextView(this);
        languageLabel.setText(R.string.github_search_language);
        languageLabel.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge);
        languageLabel.setPadding(0, pad, 0, pad / 3);
        root.addView(languageLabel);

        com.google.android.material.textfield.TextInputLayout languageLayout =
                new com.google.android.material.textfield.TextInputLayout(this, null,
                        com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle);
        languageLayout.setHint(R.string.github_search_language_any);
        com.google.android.material.textfield.MaterialAutoCompleteTextView languageInput =
                new com.google.android.material.textfield.MaterialAutoCompleteTextView(languageLayout.getContext());
        List<String> languages = new ArrayList<>();
        languages.add(getString(R.string.github_search_language_any));
        for (String language : LANGUAGES) languages.add(language);
        languageInput.setSimpleItems(languages.toArray(new String[0]));
        String currentLanguage = searchPrefs().getString(KEY_LANGUAGE, "");
        languageInput.setText(currentLanguage.isEmpty() ? languages.get(0) : currentLanguage, false);
        languageLayout.addView(languageInput, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(languageLayout, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        com.google.android.material.button.MaterialButton apply = new com.google.android.material.button.MaterialButton(this);
        apply.setText(R.string.github_search_apply);
        LinearLayout.LayoutParams applyParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        applyParams.topMargin = pad;
        root.addView(apply, applyParams);
        apply.setOnClickListener(v -> {
            String language = languageInput.getText() == null ? "" : languageInput.getText().toString().trim();
            if (language.equals(languages.get(0))) language = "";
            searchPrefs().edit()
                    .putString(KEY_TYPE, typeGroup.getCheckedButtonId() == usersButton.getId() ? TYPE_USERS : TYPE_REPOS)
                    .putString(KEY_LANGUAGE, language)
                    .apply();
            sheet.dismiss();
            updateSearchHint();
            search();
        });

        sheet.setContentView(root);
        sheet.show();
    }

    private void search() {
        String query = binding.searchInput.getText() == null ? "" : binding.searchInput.getText().toString().trim();
        if (query.isEmpty()) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(binding.searchInput.getWindowToken(), 0);
        boolean users = TYPE_USERS.equals(searchPrefs().getString(KEY_TYPE, TYPE_REPOS));
        String language = searchPrefs().getString(KEY_LANGUAGE, "");
        String qualifiers = language.isEmpty() ? "" : " language:\"" + language + "\"";
        if (users) {
            String q = query + " in:login" + qualifiers;
            runAsync(() -> client.searchUsers(q), found -> {
                List<GitHubEntryAdapter.Entry> entries = new ArrayList<>();
                for (JSONObject user : found) {
                    String type = text(user, "type");
                    entries.add(new GitHubEntryAdapter.Entry(text(user, "login"),
                            "Organization".equals(type) ? getString(R.string.github_organization) : null,
                            null, R.drawable.ic_github, text(user, "avatar_url").isEmpty() ? null : text(user, "avatar_url"), user));
                }
                adapter.submit(entries);
                showEmpty(entries.isEmpty(), R.string.github_no_results);
            });
        } else {
            String q = query + " in:name" + qualifiers;
            runAsync(() -> client.searchRepos(q), repos -> {
                List<GitHubEntryAdapter.Entry> entries = new ArrayList<>();
                for (JSONObject repo : repos) entries.add(repoEntry(repo, true));
                adapter.submit(entries);
                showEmpty(entries.isEmpty(), R.string.github_no_results);
            });
        }
    }

    private static boolean isUser(GitHubEntryAdapter.Entry entry) {
        return entry.data instanceof JSONObject json && !json.has("full_name") && json.has("login");
    }

    @Override
    public void onImageClick(GitHubEntryAdapter.Entry entry) {
        JSONObject json = (JSONObject) entry.data;
        JSONObject owner = isUser(entry) ? json : json.optJSONObject("owner");
        if (owner == null) {
            onClick(entry);
            return;
        }
        GitHubUserActivity.open(this, owner.optString("login"), text(owner, "avatar_url").isEmpty() ? null : text(owner, "avatar_url"));
    }

    @Override
    public void onClick(GitHubEntryAdapter.Entry entry) {
        if (isUser(entry)) {
            onImageClick(entry);
            return;
        }
        openBrowser((JSONObject) entry.data, true);
    }

    @Override
    public void onLongClick(GitHubEntryAdapter.Entry entry) {
        if (isUser(entry)) {
            JSONObject user = (JSONObject) entry.data;
            openUrl(user.optString("html_url", "https://github.com/" + user.optString("login")));
            return;
        }
        showReadOnlyRepoSheet((JSONObject) entry.data);
    }
}
