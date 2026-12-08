package pro.sketchware.activities.github;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;

import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;

/** Profile of a GitHub user / organization: avatar, name and their public repositories. */
public class GitHubUserActivity extends GitHubBaseActivity {

    public static final String EXTRA_LOGIN = "login";
    public static final String EXTRA_AVATAR = "avatar";

    private final List<JSONObject> repos = new ArrayList<>();
    private String login;

    public static void open(Activity activity, String login, @Nullable String avatarUrl) {
        if (login == null || login.isEmpty()) return;
        activity.startActivity(new Intent(activity, GitHubUserActivity.class)
                .putExtra(EXTRA_LOGIN, login)
                .putExtra(EXTRA_AVATAR, avatarUrl));
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        login = getIntent().getStringExtra(EXTRA_LOGIN);
        if (login == null) {
            finish();
            return;
        }
        binding.toolbar.setTitle(login);
        binding.header.setVisibility(View.VISIBLE);
        binding.accountLayout.setVisibility(View.VISIBLE);
        binding.accountLayout.setBackground(null);
        binding.accountHint.setVisibility(View.GONE);
        binding.accountName.setText(login);
        binding.accountLogin.setText("@" + login);
        String avatar = getIntent().getStringExtra(EXTRA_AVATAR);
        if (avatar != null) Glide.with(this).load(avatar).placeholder(R.drawable.ic_github).into(binding.avatar);
        binding.avatar.setOnClickListener(v -> openUrl("https://github.com/" + login));

        binding.searchLayout.setVisibility(View.VISIBLE);
        binding.searchLayout.setHint(R.string.github_search_user_repos);
        binding.searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter();
            }
        });

        runAsync(() -> client.getUser(login), this::showUser);
        runAsync(() -> client.listUserRepos(login), list -> {
            repos.clear();
            repos.addAll(list);
            binding.toolbar.setSubtitle(getString(R.string.github_repo_count, repos.size()));
            applyFilter();
        });
    }

    private void showUser(JSONObject user) {
        String name = text(user, "name");
        String userLogin = text(user, "login");
        binding.accountName.setText(name.isEmpty() ? userLogin : name);
        StringBuilder details = new StringBuilder("@").append(userLogin);
        details.append(" · ").append(getString(R.string.github_repo_count, user.optInt("public_repos")));
        details.append(" · ").append(getString(R.string.github_followers, user.optInt("followers")));
        binding.accountLogin.setText(details);
        binding.accountLogin.setMaxLines(2);
        String bio = text(user, "bio");
        if (!bio.isEmpty()) {
            binding.accountHint.setVisibility(View.VISIBLE);
            binding.accountHint.setText(bio);
            binding.accountHint.setTextColor(binding.accountLogin.getCurrentTextColor());
            binding.accountHint.setMaxLines(3);
        }
        String avatar = text(user, "avatar_url");
        if (!avatar.isEmpty()) Glide.with(this).load(avatar).placeholder(R.drawable.ic_github).into(binding.avatar);
    }

    private void applyFilter() {
        String query = binding.searchInput.getText() == null ? ""
                : binding.searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<GitHubEntryAdapter.Entry> entries = new ArrayList<>();
        for (JSONObject repo : repos) {
            if (!query.isEmpty() && !repo.optString("name").toLowerCase(Locale.ROOT).contains(query)
                    && !text(repo, "description").toLowerCase(Locale.ROOT).contains(query)
                    && !text(repo, "language").toLowerCase(Locale.ROOT).contains(query)) continue;
            entries.add(repoEntry(repo, false));
        }
        adapter.submit(entries);
        showEmpty(entries.isEmpty(), query.isEmpty() ? R.string.github_no_repos : R.string.github_no_results);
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
