package pro.sketchware.tests;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.activities.github.CloudEmulator;
import pro.sketchware.activities.github.CloudTests;
import pro.sketchware.databinding.ActivityRecordedTestsBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * The UI tests recorded on the cloud emulator: run them on GitHub Actions (a fresh emulator replays
 * every tap), see which step failed with its screenshot, remove steps, rename and delete tests.
 * <p>
 * Without an APK (opened from the project with startActivityForResult) "Run on CI" returns the
 * selected tests to the caller, which builds the app and opens this screen again with the APK.
 */
public class RecordedTestsActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_PACKAGE = "package";
    public static final String EXTRA_APK = "apk";
    public static final String EXTRA_GRADLE_DIR = "gradle_dir";
    /** File names of the tests to run (all when missing) */
    public static final String EXTRA_SELECTED = "selected";
    /** Start the run right away (after the caller built the app) */
    public static final String EXTRA_AUTO_RUN = "auto_run";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private ActivityRecordedTestsBinding binding;
    private String scId;
    private String packageName;
    @Nullable
    private String apkPath;
    @Nullable
    private String gradleDir;
    private final Set<String> selected = new HashSet<>();
    private boolean selectionInitialized;
    private volatile boolean canceled;
    private volatile boolean running;
    /** results.json of the last run, by test file name */
    private final Map<String, JSONObject> lastResults = new HashMap<>();

    /** Opens the list (from a project: {@code activity.startActivityForResult} to get "Run on CI" back). */
    public static Intent intent(Context context, String scId, @Nullable String packageName) {
        return new Intent(context, RecordedTestsActivity.class)
                .putExtra(EXTRA_SC_ID, scId)
                .putExtra(EXTRA_PACKAGE, packageName);
    }

    /** Opens the list ready to run the tests with a built APK (or a Gradle project). */
    public static void runWith(Activity activity, String scId, @Nullable String packageName, @Nullable File apk,
                               @Nullable File gradleDir, @Nullable String[] selected, boolean autoRun) {
        activity.startActivity(intent(activity, scId, packageName)
                .putExtra(EXTRA_APK, apk == null ? null : apk.getAbsolutePath())
                .putExtra(EXTRA_GRADLE_DIR, gradleDir == null ? null : gradleDir.getAbsolutePath())
                .putExtra(EXTRA_SELECTED, selected)
                .putExtra(EXTRA_AUTO_RUN, autoRun));
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityRecordedTestsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        Intent intent = getIntent();
        scId = intent.getStringExtra(EXTRA_SC_ID);
        packageName = intent.getStringExtra(EXTRA_PACKAGE);
        apkPath = intent.getStringExtra(EXTRA_APK);
        gradleDir = intent.getStringExtra(EXTRA_GRADLE_DIR);
        if (scId == null) {
            finish();
            return;
        }
        String[] preselected = intent.getStringArrayExtra(EXTRA_SELECTED);
        if (preselected != null) {
            selected.addAll(Arrays.asList(preselected));
            selectionInitialized = true;
        }
        binding.toolbar.setSubtitle(packageName);
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        binding.toolbar.getMenu().add(android.view.Menu.NONE, 1, android.view.Menu.NONE, R.string.tests_settings)
                .setIcon(R.drawable.ic_mtrl_tune).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM);
        binding.toolbar.getMenu().add(android.view.Menu.NONE, 2, android.view.Menu.NONE, R.string.tests_multi_last);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) showTestSettings();
            else if (item.getItemId() == 2) showLastMultiReport();
            else return false;
            return true;
        });
        binding.run.setOnClickListener(v -> {
            if (running) confirmCancel(false);
            else onRunClicked();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (running) confirmCancel(true);
                else finish();
            }
        });
        loadLastResults();
        refresh();
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_AUTO_RUN, false) && hasApp()) {
            startRun();
        }
    }

    @Override
    public void onDestroy() {
        canceled = true;
        executor.shutdownNow();
        super.onDestroy();
    }

    private boolean hasApp() {
        return apkPath != null || gradleDir != null;
    }

    // ------------------------------------------------------------------ list

    private void refresh() {
        List<File> tests = RecordedTests.list(scId);
        if (!selectionInitialized) {
            for (File f : tests) selected.add(f.getName());
            selectionInitialized = true;
        }
        binding.list.removeAllViews();
        binding.empty.setVisibility(tests.isEmpty() ? View.VISIBLE : View.GONE);
        binding.run.setEnabled(!tests.isEmpty() || running);
        for (File file : tests) binding.list.addView(itemView(file));
    }

    private View itemView(File file) {
        JSONObject test = RecordedTests.load(file);
        int steps = test == null || test.optJSONArray("steps") == null ? 0 : test.optJSONArray("steps").length();
        long recorded = test == null ? file.lastModified() : test.optLong("recorded", file.lastModified());

        MaterialCardView card = new MaterialCardView(this);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(8);
        card.setLayoutParams(cardParams);
        card.setStrokeWidth(dp(1));
        card.setCardElevation(0);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(10), dp(4), dp(10));
        card.addView(row);

        CheckBox check = new CheckBox(this);
        check.setChecked(selected.contains(file.getName()));
        check.setEnabled(!running);
        check.setOnCheckedChangeListener((b, on) -> {
            if (on) selected.add(file.getName());
            else selected.remove(file.getName());
        });
        row.addView(check);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(this);
        title.setText(RecordedTests.nameOf(file));
        title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
        texts.addView(title);
        TextView subtitle = new TextView(this);
        subtitle.setText(getResources().getQuantityString(R.plurals.tests_steps, steps, steps) + " · "
                + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(recorded)));
        subtitle.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
        texts.addView(subtitle);
        JSONObject result = lastResults.get(file.getName());
        if (result != null) {
            TextView line = new TextView(this);
            boolean passed = result.optBoolean("passed");
            line.setText(passed ? getString(R.string.tests_passed, result.optString("seconds")) : "❌ " + result.optString("error"));
            line.setMaxLines(3);
            line.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
            line.setTextColor(passed ? 0xFF2E7D32 : 0xFFC62828);
            texts.addView(line);
        }

        ImageView more = new ImageView(this);
        more.setImageResource(R.drawable.ic_mtrl_more_vertical);
        more.setPadding(dp(12), dp(12), dp(12), dp(12));
        more.setContentDescription(getString(R.string.common_word_edit));
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        more.setBackgroundResource(ripple.resourceId);
        more.setOnClickListener(v -> showActions(file));
        row.addView(more);

        card.setOnClickListener(v -> showDetails(file));
        card.setOnLongClickListener(v -> {
            showActions(file);
            return true;
        });
        return card;
    }

    private void showActions(File file) {
        if (running) return;
        String[] actions = {getString(R.string.tests_rename), getString(R.string.tests_share), getString(R.string.common_word_delete)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(RecordedTests.nameOf(file))
                .setItems(actions, (d, which) -> {
                    if (which == 0) rename(file);
                    else if (which == 1) share(file);
                    else delete(file);
                })
                .show();
    }

    private void rename(File file) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(RecordedTests.nameOf(file));
        input.selectAll();
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tests_rename)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    try {
                        boolean wasSelected = selected.remove(file.getName());
                        File renamed = RecordedTests.rename(scId, file, name);
                        if (wasSelected) selected.add(renamed.getName());
                        JSONObject result = lastResults.remove(file.getName());
                        if (result != null) lastResults.put(renamed.getName(), result);
                    } catch (Exception e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                    refresh();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void share(File file) {
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_SUBJECT, file.getName())
                    .putExtra(Intent.EXTRA_TEXT, text), RecordedTests.nameOf(file)));
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    private void delete(File file) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.common_word_delete)
                .setMessage(getString(R.string.tests_delete_message, RecordedTests.nameOf(file)))
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                    selected.remove(file.getName());
                    refresh();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /** Steps of a test with the result of the last run; tapping a step removes it from the test. */
    private void showDetails(File file) {
        JSONObject test = RecordedTests.load(file);
        if (test == null) {
            SketchwareUtil.toastError(getString(R.string.tests_unreadable));
            return;
        }
        JSONArray steps = test.optJSONArray("steps");
        if (steps == null) steps = new JSONArray();
        JSONObject result = lastResults.get(file.getName());
        Map<Integer, JSONObject> stepResults = new HashMap<>();
        if (result != null && result.optJSONArray("steps") != null) {
            JSONArray rs = result.optJSONArray("steps");
            for (int i = 0; i < rs.length(); i++) {
                JSONObject r = rs.optJSONObject(i);
                if (r != null) stepResults.put(r.optInt("index"), r);
            }
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(8), dp(20), dp(8));

        if (result != null && !result.optBoolean("passed")) {
            TextView error = new TextView(this);
            error.setText(result.optString("error"));
            error.setTextColor(0xFFC62828);
            error.setTextIsSelectable(true);
            content.addView(error);
            File shot = failureScreenshot(result);
            if (shot != null) {
                ImageView image = new ImageView(this);
                Bitmap bitmap = decode(shot);
                if (bitmap != null) {
                    image.setImageBitmap(bitmap);
                    image.setAdjustViewBounds(true);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(320));
                    lp.gravity = Gravity.CENTER_HORIZONTAL;
                    lp.topMargin = dp(8);
                    lp.bottomMargin = dp(8);
                    content.addView(image, lp);
                }
            }
            String crash = result.optString("crash");
            if (!crash.isEmpty()) {
                TextView crashText = new TextView(this);
                crashText.setText(crash);
                crashText.setTypeface(Typeface.MONOSPACE);
                crashText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                crashText.setTextIsSelectable(true);
                content.addView(crashText);
            }
        }

        TextView hint = new TextView(this);
        hint.setText(R.string.tests_step_hint);
        hint.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
        hint.setPadding(0, dp(8), 0, dp(4));
        content.addView(hint);

        androidx.appcompat.app.AlertDialog[] dialog = new androidx.appcompat.app.AlertDialog[1];
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.optJSONObject(i);
            if (step == null) continue;
            JSONObject r = stepResults.get(i + 1);
            String mark = r == null ? "•" : r.optBoolean("ok") ? "✅" : "❌";
            TextView line = new TextView(this);
            String message = r == null ? "" : r.optString("message");
            line.setText(mark + " " + (i + 1) + ". " + TestRecorder.describe(step) + (message.isEmpty() ? "" : "\n     " + message));
            line.setPadding(0, dp(6), 0, dp(6));
            TypedValue ripple = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            line.setBackgroundResource(ripple.resourceId);
            int index = i;
            line.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                    .setMessage(getString(R.string.tests_delete_step, index + 1, TestRecorder.describe(step)))
                    .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                        try {
                            JSONArray all = test.getJSONArray("steps");
                            /* the next step waits as long as both pauses together */
                            JSONObject next = all.optJSONObject(index + 1);
                            if (next != null) next.put("delay", next.optLong("delay") + step.optLong("delay"));
                            all.remove(index);
                            RecordedTests.write(file, test);
                            if (dialog[0] != null) dialog[0].dismiss();
                            refresh();
                            showDetails(file);
                        } catch (Exception e) {
                            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                        }
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show());
            content.addView(line);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        dialog[0] = new MaterialAlertDialogBuilder(this)
                .setTitle(RecordedTests.nameOf(file))
                .setView(scroll)
                .setPositiveButton(R.string.common_word_close, null)
                .show();
    }

    @Nullable
    private File failureScreenshot(JSONObject result) {
        JSONArray steps = result.optJSONArray("steps");
        File dir = RecordedTests.lastRunDir(scId);
        if (steps != null) {
            for (int i = steps.length() - 1; i >= 0; i--) {
                JSONObject s = steps.optJSONObject(i);
                if (s != null && !s.optBoolean("ok")) {
                    File f = new File(dir, s.optString("screenshot"));
                    if (f.isFile()) return f;
                }
            }
        }
        File start = new File(dir, result.optString("folder") + "/start.png");
        return start.isFile() ? start : null;
    }

    @Nullable
    private static Bitmap decode(File file) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 2;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), options);
    }

    // ------------------------------------------------------------------ last run

    private void loadLastResults() {
        lastResults.clear();
        File dir = RecordedTests.lastRunDir(scId);
        File json = new File(dir, "results.json");
        if (!json.isFile()) {
            binding.statusCard.setVisibility(View.GONE);
            return;
        }
        try {
            JSONObject results = new JSONObject(new String(Files.readAllBytes(json.toPath()), StandardCharsets.UTF_8));
            JSONArray tests = results.optJSONArray("tests");
            if (tests != null) {
                for (int i = 0; i < tests.length(); i++) {
                    JSONObject t = tests.optJSONObject(i);
                    if (t != null) lastResults.put(t.optString("file"), t);
                }
            }
            String summary = readText(new File(dir, "summary.txt"));
            String runUrl = readText(new File(dir, "run.txt"));
            boolean passed = results.optInt("total") > 0 && results.optInt("passed") == results.optInt("total");
            showStatus(getString(passed ? R.string.tests_last_run_passed : R.string.tests_last_run_failed,
                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(json.lastModified()))),
                    summary, runUrl);
        } catch (Exception e) {
            binding.statusCard.setVisibility(View.GONE);
        }
    }

    private static String readText(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private void showStatus(String title, String text, @Nullable String runUrl) {
        binding.statusCard.setVisibility(View.VISIBLE);
        binding.statusTitle.setText(title);
        binding.statusText.setText(text);
        boolean hasUrl = runUrl != null && runUrl.startsWith("http");
        binding.openRun.setVisibility(hasUrl ? View.VISIBLE : View.GONE);
        if (hasUrl) {
            binding.openRun.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(runUrl)));
                } catch (Exception e) {
                    SketchwareUtil.toast(runUrl);
                }
            });
        }
    }

    // ------------------------------------------------------------------ run

    private List<File> selectedTests() {
        List<File> tests = new ArrayList<>();
        for (File f : RecordedTests.list(scId)) if (selected.contains(f.getName())) tests.add(f);
        return tests;
    }

    private void onRunClicked() {
        List<File> tests = selectedTests();
        if (tests.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.tests_none_selected));
            return;
        }
        if (!pro.sketchware.activities.github.GitHubClient.get(this).isSignedIn()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.tests_title)
                    .setMessage(R.string.cloud_emulator_github_needed)
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
            return;
        }
        if (hasApp()) {
            startRun();
        } else if (getCallingActivity() != null) {
            /* The project builds the app and opens this screen again with the APK */
            String[] names = new String[tests.size()];
            for (int i = 0; i < names.length; i++) names[i] = tests.get(i).getName();
            setResult(RESULT_OK, new Intent().putExtra(EXTRA_SELECTED, names));
            finish();
        } else {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.tests_title)
                    .setMessage(R.string.tests_open_from_project)
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
        }
    }

    private void startRun() {
        List<File> tests = selectedTests();
        if (tests.isEmpty()) return;
        running = true;
        canceled = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        binding.progress.setVisibility(View.VISIBLE);
        binding.run.setText(R.string.common_word_cancel);
        binding.run.setIcon(null);
        showStatus(getString(R.string.tests_running, tests.size()), getString(R.string.cloud_emulator_starting), null);
        refresh();
        int[] apis = MultiApiTests.apis(this);
        if (apis.length > 1) {
            startMultiRun(tests, apis);
            return;
        }
        int api = apis[0];
        File apk = apkPath == null ? null : new File(apkPath);
        File gradle = gradleDir == null ? null : new File(gradleDir);
        File reportDir = RecordedTests.lastRunDir(scId);
        executor.execute(() -> {
            try {
                CloudTests.Result result = CloudTests.run(getApplicationContext(), scId, apk, gradle, packageName, api, tests, reportDir,
                        new CloudEmulator.Listener() {
                            @Override
                            public void onProgress(String message) {
                                runOnUiThread(() -> {
                                    if (!isFinishing()) binding.statusText.setText(message);
                                });
                            }

                            @Override
                            public boolean isCanceled() {
                                return canceled;
                            }
                        });
                runOnUiThread(() -> finishRun(result, null));
            } catch (CancellationException e) {
                runOnUiThread(() -> finishRun(null, null));
            } catch (Exception e) {
                runOnUiThread(() -> finishRun(null, e));
            }
        });
    }

    /** The same tests on several Android versions at once (one GitHub Actions run per API level). */
    private void startMultiRun(List<File> tests, int[] apis) {
        File apk = apkPath == null ? null : new File(apkPath);
        File gradle = gradleDir == null ? null : new File(gradleDir);
        java.util.Map<Integer, String> status = new java.util.TreeMap<>();
        for (int api : apis) status.put(api, getString(R.string.cloud_emulator_starting));
        executor.execute(() -> {
            try {
                List<MultiApiTests.Outcome> outcomes = MultiApiTests.run(getApplicationContext(), scId, apk, gradle, packageName, apis, tests,
                        new MultiApiTests.Progress() {
                            @Override
                            public void onProgress(int api, String message) {
                                String text;
                                synchronized (status) {
                                    status.put(api, message);
                                    StringBuilder sb = new StringBuilder();
                                    for (java.util.Map.Entry<Integer, String> e : status.entrySet()) {
                                        sb.append("API ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
                                    }
                                    text = sb.toString().trim();
                                }
                                runOnUiThread(() -> {
                                    if (!isFinishing()) binding.statusText.setText(text);
                                });
                            }

                            @Override
                            public boolean isCanceled() {
                                return canceled;
                            }
                        });
                runOnUiThread(() -> {
                    finishRun(null, null, true);
                    if (isFinishing() || isDestroyed()) return;
                    if (canceled) return;
                    showMultiReport(MultiApiTests.report(this, outcomes), outcomes);
                });
            } catch (InterruptedException e) {
                runOnUiThread(() -> finishRun(null, null));
            }
        });
    }

    private void showMultiReport(String report, @Nullable List<MultiApiTests.Outcome> outcomes) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tests_multi_title)
                .setMessage(report)
                .setPositiveButton(R.string.common_word_ok, null);
        if (outcomes != null) {
            List<String> urls = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            for (MultiApiTests.Outcome o : outcomes) {
                if (o.runUrl != null && !o.runUrl.isEmpty()) {
                    urls.add(o.runUrl);
                    labels.add("API " + o.api);
                }
            }
            if (!urls.isEmpty()) {
                builder.setNeutralButton(R.string.tests_open_runs, (d, w) -> new MaterialAlertDialogBuilder(this)
                        .setItems(labels.toArray(new String[0]), (x, which) -> {
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(urls.get(which))));
                            } catch (Exception ignored) {
                            }
                        })
                        .show());
            }
        }
        builder.show();
    }

    private void showLastMultiReport() {
        File file = MultiApiTests.summaryFile(scId);
        String text = file.isFile() ? readText(file) : "";
        if (text.trim().isEmpty()) {
            SketchwareUtil.toast(getString(R.string.tests_multi_none));
            return;
        }
        showMultiReport(text, null);
    }

    private void showTestSettings() {
        int[] available = MultiApiTests.AVAILABLE;
        int[] chosen = MultiApiTests.apis(this);
        String[] labels = new String[available.length];
        boolean[] checked = new boolean[available.length];
        for (int i = 0; i < available.length; i++) {
            labels[i] = "API " + available[i];
            for (int c : chosen) if (c == available[i]) checked[i] = true;
        }
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(20), 0);
        android.widget.CheckBox auto = new android.widget.CheckBox(this);
        auto.setText(R.string.tests_auto_run);
        auto.setChecked(MultiApiTests.autoRun(this));
        box.addView(auto);
        android.widget.TextView hint = new android.widget.TextView(this);
        hint.setText(R.string.tests_auto_run_hint);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(hint);
        android.widget.ListView list = new android.widget.ListView(this);
        list.setChoiceMode(android.widget.ListView.CHOICE_MODE_MULTIPLE);
        list.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_multiple_choice, labels));
        for (int i = 0; i < checked.length; i++) list.setItemChecked(i, checked[i]);
        box.addView(list, new android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tests_settings)
                .setMessage(R.string.tests_apis_hint)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    List<Integer> apis = new ArrayList<>();
                    android.util.SparseBooleanArray positions = list.getCheckedItemPositions();
                    for (int i = 0; i < available.length; i++) if (positions.get(i)) apis.add(available[i]);
                    if (apis.isEmpty()) apis.add(30);
                    if (apis.size() > 5) {
                        SketchwareUtil.toast(getString(R.string.tests_apis_max));
                        apis = apis.subList(0, 5);
                    }
                    int[] result = new int[apis.size()];
                    for (int i = 0; i < result.length; i++) result[i] = apis.get(i);
                    MultiApiTests.setApis(this, result);
                    MultiApiTests.setAutoRun(this, auto.isChecked());
                    SketchwareUtil.toast(MultiApiTests.label(result));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void finishRun(@Nullable CloudTests.Result result, @Nullable Exception error) {
        finishRun(result, error, false);
    }

    private void finishRun(@Nullable CloudTests.Result result, @Nullable Exception error, boolean multi) {
        if (isFinishing() || isDestroyed()) return;
        running = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        binding.progress.setVisibility(View.GONE);
        binding.run.setText(R.string.tests_run);
        binding.run.setIconResource(R.drawable.ic_mtrl_cloud_upload);
        if (result != null) {
            loadLastResults();
            SketchwareUtil.toast(result.summary);
        } else if (error != null) {
            String message = error.getMessage() == null ? error.toString() : error.getMessage();
            showStatus(getString(R.string.tests_run_failed), message, null);
        } else {
            loadLastResults();
            if (!multi || canceled) SketchwareUtil.toast(getString(R.string.tests_canceled));
        }
        refresh();
    }

    private void confirmCancel(boolean leave) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tests_cancel_title)
                .setMessage(R.string.tests_cancel_message)
                .setPositiveButton(R.string.tests_cancel_run, (d, w) -> {
                    canceled = true;
                    if (leave) finish();
                })
                .setNegativeButton(R.string.tests_keep_running, null)
                .show();
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
