package pro.sketchware.ai.agent;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import mod.jbk.diagnostic.CompileErrorSaver;
import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.errors.BuildErrorParser;
import pro.sketchware.errors.ErrorLocator;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;
import pro.sketchware.utility.UI;

/**
 * "AI Agent": the AI edits the project by running commands in Sketchware's terminal (Ubuntu bash, or
 * Android's shell). The user chooses what it edits: the Sketchware project (blocks, layouts, screens,
 * project files) or the Gradle project. With {@link #EXTRA_FIX} it fixes the last build error and asks
 * Sketchware to build again (see {@link AiFixLoop}).
 */
public class AiAgentActivity extends BaseAppCompatActivity {

    public static final String EXTRA_FIX = "fix";
    /** Result extra: the edited Sketchware data was written into the project, the editor must reload it. */
    public static final String RESULT_APPLIED = "applied";
    /** Result extra: build again with Sketchware (AI Fix). */
    public static final String RESULT_REBUILD = "rebuild";

    private static final int MAX_STEPS = 30;
    private static final int MAX_STEPS_FIX = 24;
    private static final long COMMAND_TIMEOUT = 900;
    private static final Pattern CODE = Pattern.compile("```(?:bash|sh|shell|console)?[ \\t]*\\r?\\n(.*?)```", Pattern.DOTALL);
    private static final String PREFS = "ai_agent";

    private final Handler main = new Handler(Looper.getMainLooper());
    private String scId;
    private boolean fixMode;
    private AgentWorkspace.Mode mode = AgentWorkspace.Mode.SKETCHWARE;
    private AgentShell shell;
    private AiClient client;
    private AgentWorkspace workspace;
    private volatile boolean stopped;
    private volatile boolean running;
    private boolean finishedOk;
    private final BlockingQueue<Boolean> decisions = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    private final StringBuilder transcriptLog = new StringBuilder();
    /** The project's chat (kept between tasks and visits), null in AI Fix mode. */
    @Nullable
    private AgentChat chat;
    /** Rebuilding the saved transcript: the views must not be recorded again. */
    private boolean restoring;
    private String currentTask = "";

    private LinearLayout setupBox;
    private MaterialButtonToggleGroup modeGroup;
    private TextInputEditText taskInput;
    private MaterialSwitch autoRunSwitch;
    private LinearLayout transcript;
    private NestedScrollView scroll;
    private TextView statusText;
    private LinearProgressIndicator progress;
    private MaterialButton stopButton;
    private LinearLayout actionsRow;
    private LinearLayout decisionRow;
    private LinearLayout replyRow;
    private TextInputEditText replyInput;

    public static Intent intent(Context context, String scId, boolean fix) {
        return new Intent(context, AiAgentActivity.class).putExtra("sc_id", scId).putExtra(EXTRA_FIX, fix);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra("sc_id");
        fixMode = getIntent().getBooleanExtra(EXTRA_FIX, false);
        if (scId == null) {
            finish();
            return;
        }
        client = AiAssistant.client(this);
        shell = new AgentShell(this);
        if (!fixMode) chat = AgentChat.load(scId);
        buildUi();
        restoreChat();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (running) {
                    new MaterialAlertDialogBuilder(AiAgentActivity.this)
                            .setTitle(R.string.ai_agent_stop_title)
                            .setMessage(R.string.ai_agent_stop_message)
                            .setPositiveButton(R.string.ai_agent_stop, (d, w) -> {
                                stopAgent();
                                leave();
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                } else {
                    leave();
                }
            }
        });
        if (client == null) {
            AiAssistant.showSettings(this, () -> {
                client = AiAssistant.client(this);
                if (fixMode && client != null) startFix();
            });
            return;
        }
        if (fixMode) startFix();
    }

    private void leave() {
        if (fixMode && !finishedOk) {
            AiFixLoop.stop();
        }
        setResult(RESULT_CANCELED);
        finish();
    }

    @Override
    public void onDestroy() {
        stopAgent();
        AgentChat c = chat;
        if (c != null) new Thread(c::save, "ai-agent-save").start();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ThemeUtils.getColor(this, R.attr.colorSurface));

        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(fixMode ? R.string.ai_fix_title : R.string.ai_agent_title);
        toolbar.setSubtitle(fixMode ? getString(R.string.ai_fix_attempt, AiFixLoop.attempt(), AiFixLoop.maxAttempts()) : scId);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        toolbar.getMenu().add(R.string.ai_agent_open_terminal).setIcon(R.drawable.ic_mtrl_terminal)
                .setShowAsActionFlags(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                .setOnMenuItemClickListener(item -> {
                    openTerminal();
                    return true;
                });
        if (!fixMode) toolbar.getMenu().add(R.string.ai_agent_clear_chat).setOnMenuItemClickListener(item -> {
            if (running) {
                SketchwareUtil.toast(getString(R.string.ai_agent_clear_chat_running));
                return true;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.ai_agent_clear_chat)
                    .setMessage(R.string.ai_agent_clear_chat_message)
                    .setPositiveButton(R.string.ai_agent_clear_chat, (d, w) -> {
                        AgentChat c = chat;
                        if (c != null) new Thread(c::clear, "ai-agent-clear").start();
                        transcript.removeAllViews();
                        actionsRow.setVisibility(View.GONE);
                        setupBox.setVisibility(View.VISIBLE);
                        scroll.post(() -> scroll.fullScroll(View.FOCUS_UP));
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
        toolbar.getMenu().add(R.string.ai_settings_title).setOnMenuItemClickListener(item -> {
            AiAssistant.showSettings(this, () -> client = AiAssistant.client(this));
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);

        scroll = new NestedScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(16));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // the chat first, the box for the next task below it (like a chat)
        transcript = new LinearLayout(this);
        transcript.setOrientation(LinearLayout.VERTICAL);
        content.addView(transcript);

        setupBox = new LinearLayout(this);
        setupBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(setupBox);
        buildSetup();

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(16), dp(6), dp(16), dp(8));
        bottom.setBackgroundColor(ThemeUtils.getColor(this, R.attr.colorSurfaceContainer));
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        bottom.addView(progress);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusText = new TextView(this);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusText.setText(shell.usesUbuntu() ? R.string.ai_agent_shell_ubuntu : R.string.ai_agent_shell_android);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stopButton = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        stopButton.setText(R.string.ai_agent_stop);
        stopButton.setVisibility(View.GONE);
        stopButton.setOnClickListener(v -> stopAgent());
        statusRow.addView(stopButton);
        bottom.addView(statusRow);

        decisionRow = new LinearLayout(this);
        decisionRow.setGravity(Gravity.END);
        decisionRow.setVisibility(View.GONE);
        MaterialButton skip = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        skip.setText(R.string.ai_agent_skip);
        skip.setOnClickListener(v -> decide(false));
        MaterialButton run = new MaterialButton(this);
        run.setText(R.string.ai_agent_run);
        run.setOnClickListener(v -> decide(true));
        LinearLayout.LayoutParams runLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        runLp.setMarginStart(dp(8));
        decisionRow.addView(skip);
        decisionRow.addView(run, runLp);
        bottom.addView(decisionRow);

        replyRow = new LinearLayout(this);
        replyRow.setGravity(Gravity.CENTER_VERTICAL);
        replyRow.setVisibility(View.GONE);
        TextInputLayout replyLayout = field(getString(R.string.ai_agent_reply_hint));
        replyInput = (TextInputEditText) replyLayout.getEditText();
        replyRow.addView(replyLayout, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton send = new MaterialButton(this);
        send.setText(R.string.ai_explain_send);
        send.setOnClickListener(v -> {
            String text = replyInput.getText() == null ? "" : replyInput.getText().toString().trim();
            if (text.isEmpty()) return;
            replyInput.setText("");
            replyRow.setVisibility(View.GONE);
            replies.offer(text);
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendLp.setMarginStart(dp(8));
        replyRow.addView(send, sendLp);
        bottom.addView(replyRow);

        actionsRow = new LinearLayout(this);
        actionsRow.setGravity(Gravity.END);
        actionsRow.setVisibility(View.GONE);
        bottom.addView(actionsRow);

        root.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        UI.addSystemWindowInsetToPadding(bottom, true, false, true, true);
        setContentView(root);
    }

    private void buildSetup() {
        if (fixMode) {
            setupBox.setVisibility(View.GONE);
            return;
        }
        TextView intro = new TextView(this);
        intro.setText(R.string.ai_agent_intro);
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        setupBox.addView(intro);

        TextView modeLabel = label(getString(R.string.ai_agent_mode));
        setupBox.addView(modeLabel);
        modeGroup = new MaterialButtonToggleGroup(this);
        modeGroup.setSingleSelection(true);
        modeGroup.setSelectionRequired(true);
        MaterialButton sw = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        sw.setId(View.generateViewId());
        sw.setText(R.string.ai_agent_mode_sketchware);
        MaterialButton gradle = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        gradle.setId(View.generateViewId());
        gradle.setText(R.string.ai_agent_mode_gradle);
        modeGroup.addView(sw, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        modeGroup.addView(gradle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        boolean lastGradle = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("gradle_" + scId, false);
        modeGroup.check(lastGradle ? gradle.getId() : sw.getId());
        TextView modeHint = new TextView(this);
        modeHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        modeHint.setAlpha(0.75f);
        Runnable updateHint = () -> {
            boolean g = modeGroup.getCheckedButtonId() == gradle.getId();
            mode = g ? AgentWorkspace.Mode.GRADLE : AgentWorkspace.Mode.SKETCHWARE;
            if (g && !AgentWorkspace.gradleProjectExists(scId)) {
                modeHint.setText(R.string.ai_agent_mode_gradle_missing);
            } else {
                modeHint.setText(g ? getString(R.string.ai_agent_mode_gradle_hint, AgentWorkspace.gradleDir(scId).getAbsolutePath())
                        : getString(R.string.ai_agent_mode_sketchware_hint));
            }
        };
        modeGroup.addOnButtonCheckedListener((group, id, checked) -> {
            if (checked) updateHint.run();
        });
        updateHint.run();
        setupBox.addView(modeGroup, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setupBox.addView(modeHint);

        TextInputLayout taskLayout = field(getString(R.string.ai_agent_task_hint));
        taskInput = (TextInputEditText) taskLayout.getEditText();
        taskInput.setMinLines(3);
        taskInput.setGravity(Gravity.TOP);
        taskInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if (chat == null || chat.isEmpty()) taskInput.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString("last_task", ""));
        setupBox.addView(taskLayout);

        autoRunSwitch = new MaterialSwitch(this);
        autoRunSwitch.setText(R.string.ai_agent_auto_run);
        autoRunSwitch.setChecked(getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("auto_run", true));
        setupBox.addView(autoRunSwitch);

        if (!shell.usesUbuntu()) {
            MaterialCardView card = new MaterialCardView(this);
            TextView note = new TextView(this);
            note.setText(R.string.ai_agent_no_ubuntu);
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            note.setPadding(dp(12), dp(10), dp(12), dp(10));
            card.addView(note);
            card.setOnClickListener(v -> startActivity(new Intent(this, com.example.ubuntuterminal.MainActivity.class)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            setupBox.addView(card, lp);
        }

        MaterialButton start = new MaterialButton(this);
        start.setText(R.string.ai_agent_start);
        start.setIconResource(R.drawable.ic_mtrl_ai);
        start.setOnClickListener(v -> {
            String task = taskInput.getText() == null ? "" : taskInput.getText().toString().trim();
            if (task.isEmpty()) {
                taskLayout.setError(getString(R.string.ai_prompt_empty));
                return;
            }
            if (mode == AgentWorkspace.Mode.GRADLE && !AgentWorkspace.gradleProjectExists(scId)) {
                SketchwareUtil.toast(getString(R.string.ai_agent_mode_gradle_missing));
                return;
            }
            if (client == null) {
                AiAssistant.showSettings(this, () -> client = AiAssistant.client(this));
                return;
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("last_task", task)
                    .putBoolean("auto_run", autoRunSwitch.isChecked())
                    .putBoolean("gradle_" + scId, mode == AgentWorkspace.Mode.GRADLE)
                    .apply();
            setupBox.setVisibility(View.GONE);
            taskInput.setText("");
            startAgent(task, autoRunSwitch.isChecked());
        });
        LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        startLp.topMargin = dp(12);
        setupBox.addView(start, startLp);
    }

    private void openTerminal() {
        File dir = workspace != null ? workspace.dir
                : mode == AgentWorkspace.Mode.GRADLE ? AgentWorkspace.gradleDir(scId) : new File(SketchwarePaths.getRoot(), "agent/" + scId);
        String command = dir.isDirectory() ? "cd '" + dir.getAbsolutePath().replace("'", "'\\''") + "' && ls" : "ls";
        pro.sketchware.gradle.TerminalBuild.launch(this, command);
    }

    // ------------------------------------------------------------------ fix mode

    private void startFix() {
        String log = new CompileErrorSaver(scId).getLogsFromFile();
        if (log == null || log.trim().isEmpty()) {
            SketchwareUtil.toast(getString(R.string.compile_log_no_compile_logs_found));
            leave();
            return;
        }
        mode = AgentWorkspace.Mode.SKETCHWARE;
        status(getString(R.string.ai_fix_reading_errors));
        new Thread(() -> {
            String task = fixTask(log);
            main.post(() -> {
                if (!isFinishing()) startAgent(task, true);
            });
        }, "ai-fix-prepare").start();
    }

    private String fixTask(String log) {
        StringBuilder sb = new StringBuilder();
        sb.append("The Sketchware build of this project FAILED. Find the ROOT CAUSE and fix it in the project data (blocks, ")
                .append("layouts, screens, Java/Resource manager files), so that the next build succeeds. Don't just delete the ")
                .append("failing code unless it is clearly wrong: keep what the user wanted it to do. Sketchware will build ")
                .append("again after you reply DONE.\n");
        sb.append("Attempt ").append(AiFixLoop.attempt()).append(" of ").append(AiFixLoop.maxAttempts()).append(".\n");
        List<String> previous = AiFixLoop.summaries();
        if (!previous.isEmpty()) {
            sb.append("\nPrevious attempts (they did NOT fix the build, do something different):\n");
            for (String s : previous) sb.append("- ").append(s).append('\n');
        }
        List<BuildErrorParser.BuildError> errors = BuildErrorParser.parse(log);
        if (!errors.isEmpty()) {
            ErrorLocator locator = new ErrorLocator(scId);
            sb.append("\nErrors and where they come from in the project:\n");
            int n = 0;
            for (BuildErrorParser.BuildError e : errors) {
                if (n++ >= 25) {
                    sb.append("- … ").append(errors.size() - 25).append(" more\n");
                    break;
                }
                ErrorLocator.Location loc = locator.locate(e);
                sb.append("- ").append(e.severity == BuildErrorParser.Severity.WARNING ? "warning " : "")
                        .append(e.fileName != null ? e.fileName + (e.line > 0 ? " line " + e.line : "") + ": " : "")
                        .append(e.message.replace("\n", " | ")).append('\n');
                switch (loc.kind) {
                    case BLOCK -> sb.append("  → block id ").append(loc.blockId).append(" \"").append(loc.blockText)
                            .append("\" in section @").append(loc.javaName).append('_').append(loc.target).append('_').append(loc.event)
                            .append(" of the logic file\n");
                    case EVENT -> sb.append("  → inside section @").append(loc.javaName).append('_').append(loc.target).append('_')
                            .append(loc.event).append(" of the logic file (generated code around the blocks)\n");
                    case ACTIVITY_SOURCE -> sb.append("  → generated code of ").append(loc.javaName)
                            .append(" that isn't a block (declarations, views, components, events wiring)\n");
                    case LAYOUT -> sb.append("  → layout ").append(loc.xmlName).append(" (section @").append(loc.xmlName).append(" of the view file)\n");
                    case MANIFEST -> sb.append("  → AndroidManifest (Injection folder / permissions / components)\n");
                    case CUSTOM_FILE, GRADLE_FILE -> sb.append("  → file ").append(loc.file).append('\n');
                    default -> {
                    }
                }
                if (loc.codeLine != null) sb.append("  generated code: ").append(loc.codeLine).append('\n');
                else if (!e.detail.isEmpty()) sb.append("  ").append(e.detail.replace("\n", "\n  ")).append('\n');
            }
        }
        String tail = log.length() > 6000 ? "…\n" + log.substring(log.length() - 6000) : log;
        sb.append("\nBuild log (end):\n```\n").append(tail).append("\n```\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------ the agent loop

    private void startAgent(String task, boolean autoRun) {
        currentTask = task;
        running = true;
        stopped = false;
        stopButton.setVisibility(View.VISIBLE);
        progress.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        addNote(fixMode ? getString(R.string.ai_fix_started) : getString(R.string.ai_agent_task_label, task), false);
        new Thread(() -> runAgent(task, autoRun), "ai-agent").start();
    }

    private void runAgent(String task, boolean autoRun) {
        try {
            status(getString(R.string.ai_agent_preparing));
            workspace = AgentWorkspace.prepare(getApplicationContext(), scId, mode);
            post(() -> addNote(getString(R.string.ai_agent_workspace, workspace.dir.getAbsolutePath(),
                    shell.usesUbuntu() ? "Ubuntu bash" : "Android sh"), false));
        } catch (Exception e) {
            post(() -> {
                addNote("❌ " + e.getMessage(), true);
                finishRun(false);
            });
            return;
        }
        String system = systemPrompt();
        List<AiClient.Message> messages = chat != null ? chat.messages : new ArrayList<>();
        if (messages.isEmpty()) {
            addUser(messages, ("Task:\n" + task + "\n\nStart by looking at the workspace (the README is above)."));
        } else {
            // same chat: the AI keeps everything the user said and what it did before
            addUser(messages, "NEW TASK from the user, in the same chat (the messages above are the earlier tasks of this "
                    + "project: what the user asked and what you did, use them):\n" + task + "\n\nThe workspace was prepared again "
                    + "from the current project: your earlier edits are only in it if the user applied them, so look at the files "
                    + "again before editing.");
        }
        saveChat();
        int maxSteps = fixMode ? MAX_STEPS_FIX : MAX_STEPS;
        int nudges = 0;
        String doneSummary = null;
        for (int step = 1; step <= maxSteps && !stopped; step++) {
            int s = step;
            status(getString(R.string.ai_agent_thinking, s, maxSteps));
            AiTurn turn = postAndGet(this::addAiTurn);
            StringBuilder partial = new StringBuilder();
            boolean[] pending = {false};
            String answer;
            try {
                answer = client.chatStream(system, fit(compact(messages)), new AiClient.StreamListener() {
                    @Override
                    public void onDelta(String piece) {
                        synchronized (partial) {
                            partial.append(piece);
                        }
                        main.post(() -> {
                            if (pending[0]) return;
                            pending[0] = true;
                            main.postDelayed(() -> {
                                pending[0] = false;
                                String text;
                                synchronized (partial) {
                                    text = partial.toString();
                                }
                                if (turn != null && !text.trim().isEmpty()) turn.setAnswer(AiAssistant.plainText(text));
                                scrollDown();
                            }, 90);
                        });
                    }

                    @Override
                    public void onThinking(String piece) {
                        if (turn != null) turn.onThinking(piece);
                    }
                });
            } catch (Exception e) {
                post(() -> {
                    if (turn != null) turn.end(null);
                });
                if (stopped) break;
                String msg = e.getMessage();
                post(() -> addNote("❌ " + msg, true));
                boolean busy = msg != null && (msg.contains("HTTP 429") || msg.contains("HTTP 5"));
                // dropped connection / timeout on the phone's network: try again instead of ending the task
                boolean network = isNetworkError(e);
                if (busy || network) {
                    status(getString(R.string.ai_agent_retrying));
                    sleep(busy ? 8000 : 3000);
                    step--;
                    if (++nudges > 6) break;
                    continue;
                }
                break;
            }
            String finalAnswer = answer;
            post(() -> {
                if (turn != null) turn.end(finalAnswer);
            });
            log("AI", answer);
            messages.add(AiClient.Message.assistant(answer));
            saveChat();

            Matcher m = CODE.matcher(answer);
            if (m.find()) {
                String command = m.group(1).trim();
                if (command.isEmpty()) continue;
                if (!autoRun) {
                    TerminalNode preview = postAndGet(() -> addCommand(command));
                    status(getString(R.string.ai_agent_confirm));
                    post(() -> decisionRow.setVisibility(View.VISIBLE));
                    Boolean run = take(decisions);
                    post(() -> {
                        decisionRow.setVisibility(View.GONE);
                        // the command is shown again below while it runs: fold the question
                        if (preview != null) {
                            preview.badge(Boolean.TRUE.equals(run) ? "▶" : "skipped", Boolean.TRUE.equals(run) ? 0xFF8BC34A : 0xFF9E9E9E);
                            preview.node.setExpanded(false);
                        }
                    });
                    if (run == null || stopped) break;
                    if (!run) {
                        addUser(messages, ("The user did NOT allow this command. Propose something else, or reply DONE: / ASK:."));
                        continue;
                    }
                }
                status(getString(R.string.ai_agent_running_command));
                TerminalNode terminal = postAndGet(() -> addTerminal(command));
                StringBuilder shown = new StringBuilder();
                boolean[] termPending = {false};
                AgentShell.Result result = shell.run(command, workspace.dir, workspace.binds(), COMMAND_TIMEOUT, line -> {
                    synchronized (shown) {
                        shown.append(line).append('\n');
                        if (shown.length() > 20000) shown.delete(0, shown.length() - 20000);
                    }
                    main.post(() -> {
                        if (termPending[0]) return;
                        termPending[0] = true;
                        main.postDelayed(() -> {
                            termPending[0] = false;
                            String out;
                            synchronized (shown) {
                                out = shown.toString();
                            }
                            if (terminal != null) terminal.update(out, null, false);
                            scrollDown();
                        }, 120);
                    });
                });
                if (stopped) break;
                post(() -> {
                    if (terminal != null) terminal.update(tail(result.output, 20000), result.exitCode, result.timedOut);
                    scrollDown();
                });
                log("$ " + command, result.output + "\n(exit " + result.exitCode + ")");
                String out = tail(result.output, 7000);
                addUser(messages, ("Exit code: " + result.exitCode + (result.timedOut ? " (timeout)" : "")
                        + "\nOutput" + (result.output.length() > 7000 ? " (last 7000 characters)" : "") + ":\n```\n"
                        + (out.trim().isEmpty() ? "(no output)" : out) + "\n```"
                        + (result.exitCode != 0 && !result.timedOut ? failureHint(result.output) : "")));
                saveChat();
                nudges = 0;
                continue;
            }

            String done = lineStarting(answer, "DONE:");
            if (done != null) {
                String problems = workspace.validate();
                if (problems != null) {
                    post(() -> addNote(getString(R.string.ai_agent_validation_failed) + "\n" + problems, true));
                    addUser(messages, ("Sketchware checked the edited files and found problems. Fix them, then reply DONE: again.\n"
                            + problems));
                    continue;
                }
                doneSummary = done.trim();
                break;
            }
            String ask = lineStarting(answer, "ASK:");
            if (ask != null) {
                if (fixMode) {
                    addUser(messages, ("The user isn't available: decide yourself (keep what the user wanted the app to do) and continue."));
                    continue;
                }
                status(getString(R.string.ai_agent_waiting_reply));
                post(() -> {
                    replyRow.setVisibility(View.VISIBLE);
                    replyInput.requestFocus();
                });
                String reply = take(replies);
                if (reply == null || stopped) break;
                post(() -> addNote("🧑 " + reply, false));
                addUser(messages, (reply));
                continue;
            }
            if (++nudges > 3) break;
            addUser(messages, ("Reply with exactly one ```bash block to run, or a line starting with DONE: when the task is complete."));
        }
        String summary = doneSummary;
        post(() -> onAgentFinished(summary));
    }

    private void onAgentFinished(@Nullable String summary) {
        boolean wasStopped = stopped;
        AgentChat c = chat;
        if (c != null && !currentTask.isEmpty()) {
            c.addTask(currentTask, summary != null ? summary : wasStopped ? "stopped by the user" : "not finished");
            if (wasStopped) {
                // the user stopped it: the AI must know when the next task comes
                addUser(c.messages, "(The user stopped this task.)");
            }
        }
        finishRun(summary != null);
        writeLog();
        if (c != null) new Thread(c::save, "ai-agent-save").start();
        if (wasStopped) {
            addNote(getString(R.string.ai_agent_stopped), true);
            if (fixMode) AiFixLoop.stop();
            showUndoActions();
            return;
        }
        if (summary == null) {
            addNote(getString(R.string.ai_agent_no_done), true);
            if (fixMode) {
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.ai_fix_title)
                        .setMessage(R.string.ai_fix_no_done)
                        .setPositiveButton(R.string.ai_fix_apply_rebuild, (d, w) -> applyAndReturn(getString(R.string.ai_agent_no_done), true))
                        .setNegativeButton(R.string.ai_agent_stop, (d, w) -> AiFixLoop.stop())
                        .show();
            } else {
                showResultActions(null);
            }
            return;
        }
        addDone(summary);
        if (fixMode) {
            AiFixLoop.addSummary(summary);
            applyAndReturn(summary, true);
        } else {
            showResultActions(summary);
        }
    }

    private void showResultActions(@Nullable String summary) {
        actionsRow.removeAllViews();
        actionsRow.setVisibility(View.VISIBLE);
        if (mode == AgentWorkspace.Mode.SKETCHWARE) {
            List<String> changed = workspace == null ? new ArrayList<>() : workspace.changedFiles();
            if (changed.isEmpty()) {
                addNote(getString(R.string.ai_agent_no_data_changes), false);
            } else {
                StringBuilder sb = new StringBuilder(getString(R.string.ai_agent_changed_files));
                for (String name : changed) sb.append("\n• ").append(workspace.diffStat(name));
                addNote(sb.toString(), false);
                MaterialButton discard = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
                discard.setText(R.string.ai_agent_discard);
                discard.setOnClickListener(v -> leave());
                actionsRow.addView(discard);
                MaterialButton apply = new MaterialButton(this);
                apply.setText(R.string.ai_agent_apply);
                apply.setOnClickListener(v -> applyAndReturn(summary, false));
                actionsRow.addView(apply);
                MaterialButton applyBuild = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                applyBuild.setText(R.string.ai_agent_apply_build);
                applyBuild.setOnClickListener(v -> applyAndReturn(summary, true));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginStart(dp(8));
                actionsRow.addView(applyBuild, lp);
            }
        } else {
            showUndoActions();
        }
        MaterialButton again = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        again.setText(R.string.ai_agent_new_task);
        again.setOnClickListener(v -> {
            actionsRow.setVisibility(View.GONE);
            setupBox.setVisibility(View.VISIBLE);
            if (taskInput != null) {
                taskInput.setText("");
                taskInput.requestFocus();
            }
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        });
        if (!fixMode) actionsRow.addView(again, 0);
    }

    private void showUndoActions() {
        if (workspace == null || !workspace.hasGradleBackup()) return;
        actionsRow.setVisibility(View.VISIBLE);
        MaterialButton undo = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        undo.setText(R.string.ai_agent_undo);
        undo.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_agent_undo)
                .setMessage(R.string.ai_agent_undo_message)
                .setPositiveButton(R.string.ai_agent_undo, (d, w) -> new Thread(() -> {
                    try {
                        workspace.restoreGradleBackup();
                        post(() -> {
                            addNote(getString(R.string.ai_agent_undone), false);
                            undo.setEnabled(false);
                        });
                    } catch (Exception e) {
                        post(() -> addNote("❌ " + e.getMessage(), true));
                    }
                }).start())
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        actionsRow.addView(undo);
        File script = new File(workspace.dir, ".sketchware/terminal-build.sh");
        if (script.isFile()) {
            MaterialButton build = new MaterialButton(this);
            build.setText(R.string.ai_agent_build_terminal);
            build.setOnClickListener(v -> pro.sketchware.gradle.TerminalBuild.launch(this,
                    "clear; bash '" + script.getAbsolutePath().replace("'", "'\\''") + "'"));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(8));
            actionsRow.addView(build, lp);
        }
    }

    /** Writes the edited Sketchware data into the project and goes back to the editor (which reloads, and builds for AI Fix). */
    private void applyAndReturn(@Nullable String summary, boolean rebuild) {
        if (workspace == null) {
            leave();
            return;
        }
        status(getString(R.string.ai_agent_applying));
        progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                List<String> changed = workspace.apply(getApplicationContext());
                post(() -> {
                    finishedOk = true;
                    if (!changed.isEmpty() || rebuild) {
                        SketchwareUtil.toast(getString(rebuild ? R.string.ai_fix_rebuilding : R.string.ai_agent_applied));
                    }
                    Intent data = new Intent();
                    data.putExtra(RESULT_APPLIED, !changed.isEmpty() || rebuild);
                    data.putExtra(RESULT_REBUILD, rebuild);
                    setResult(RESULT_OK, data);
                    finish();
                });
            } catch (Exception e) {
                post(() -> {
                    progress.setVisibility(View.GONE);
                    addNote("❌ " + e.getMessage(), true);
                    if (fixMode) AiFixLoop.stop();
                });
            }
        }, "ai-agent-apply").start();
    }

    private void finishRun(boolean ok) {
        running = false;
        stopButton.setVisibility(View.GONE);
        progress.setVisibility(View.GONE);
        decisionRow.setVisibility(View.GONE);
        replyRow.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status(getString(ok ? R.string.ai_agent_finished : R.string.ai_agent_ended));
    }

    private void stopAgent() {
        if (!running) return;
        stopped = true;
        AiClient c = client;
        AgentShell sh = shell;
        // killing PRoot / closing the connection can take a moment: never on the main thread (leaving felt stuck)
        new Thread(() -> {
            if (c != null) c.cancel();
            if (sh != null) sh.stop();
        }, "ai-agent-stop").start();
        decisions.offer(false);
        replies.offer("");
    }

    private void decide(boolean run) {
        decisions.offer(run);
    }

    private String systemPrompt() {
        String language = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH);
        String shellInfo = shell.usesUbuntu()
                ? "Ubuntu bash inside PRoot (you are root; apt-get install -y works if a tool is missing, e.g. python3)"
                : "Android's toybox sh (no python, no apt): use grep, sed, awk, cat, head, tail, ls, cp, mv, mkdir, rm";
        return "You are the Sketchware AI Agent. You change a Sketchware Pro project (Android app builder) by running shell "
                + "commands on the user's phone.\nShell: " + shellInfo + ".\nWorking directory: " + workspace.dir.getAbsolutePath() + "\n\n"
                + "Every reply is EITHER:\n"
                + "1) one or two short sentences saying what you do next, then exactly ONE ```bash block with the commands. You then "
                + "get the exit code and the output.\n"
                + "2) or, when the task is complete, a line starting with `DONE:` and a short summary of what you changed (no code block).\n"
                + (fixMode ? "" : "3) or, only if you really need the user's decision, a line starting with `ASK:` and the question.\n")
                + "\nRules: work only inside the working directory and the folders the README names as editable; never touch other files "
                + "of the phone. No interactive programs (no nano/vim/less; use -y). Keep outputs short (grep -n, head, sed -n 'a,bp', wc). "
                + "Read before you edit, make the smallest correct change that fixes the root cause, then check your edit "
                + "(grep / sed -n) before DONE. Write explanations in " + language + ".\n"
                + (workspace.mode == AgentWorkspace.Mode.SKETCHWARE
                ? "Design requests (look, layout, colors, new buttons/fields, …): edit layouts/<screen>.xml — NEVER create or style views "
                + "from Java code (no new LinearLayout(this), addView, setBackground… in addSourceDirectly or the Java manager). Change the "
                + "existing views of the layout before adding new ones. Logic: write it in blocks/<Activity>.java so it becomes real "
                + "blocks; use addSourceDirectly only for code that has no block equivalent.\n" : "")
                + "\n"
                + "README of the workspace:\n" + workspace.readme();
    }

    private static boolean isNetworkError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.SocketTimeoutException || t instanceof java.net.UnknownHostException
                    || t instanceof java.net.ConnectException || t instanceof javax.net.ssl.SSLException
                    || t instanceof java.io.EOFException) return true;
            String m = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (m.contains("connection reset") || m.contains("unexpected end of stream") || m.contains("timeout")
                    || m.contains("timed out") || m.contains("broken pipe")) return true;
        }
        return false;
    }

    /** Adds a user message, merged with the previous one if that's also from the user (some APIs need alternating roles). */
    private static void addUser(List<AiClient.Message> messages, String text) {
        int last = messages.size() - 1;
        if (last >= 0 && "user".equals(messages.get(last).role)) {
            messages.set(last, AiClient.Message.user(messages.get(last).content + "\n\n" + text));
        } else {
            messages.add(AiClient.Message.user(text));
        }
    }

    /** Long chats: the oldest messages are replaced by a list of the earlier tasks so the request fits the model. */
    private List<AiClient.Message> fit(List<AiClient.Message> messages) {
        final int budget = 90000;
        int total = 0;
        for (AiClient.Message m : messages) total += m.content.length();
        if (total <= budget) return messages;
        int from = messages.size();
        int size = 0;
        while (from > 0 && size + messages.get(from - 1).content.length() < budget) size += messages.get(--from).content.length();
        while (from < messages.size() - 1 && !"user".equals(messages.get(from).role)) from++;
        List<AiClient.Message> out = new ArrayList<>(messages.subList(from, messages.size()));
        if (out.isEmpty()) return messages.subList(messages.size() - 1, messages.size());
        String summary = chat != null ? chat.taskSummary() : "";
        out.set(0, AiClient.Message.user("(Older messages of this chat were left out to save space."
                + (summary.isEmpty() ? "" : " Earlier tasks:\n" + summary) + ")\n\n" + out.get(0).content));
        return out;
    }

    private void saveChat() {
        AgentChat c = chat;
        if (c != null) c.save();
    }

    private void record(String type, Object... keyValues) {
        AgentChat c = chat;
        if (c == null || restoring) return;
        try {
            org.json.JSONObject e = new org.json.JSONObject().put("t", type);
            for (int i = 0; i + 1 < keyValues.length; i += 2) e.put((String) keyValues[i], keyValues[i + 1]);
            c.addEntry(e);
        } catch (org.json.JSONException ignored) {
        }
    }

    /** Shows the saved chat of the project again. */
    private void restoreChat() {
        AgentChat c = chat;
        if (c == null) return;
        List<org.json.JSONObject> entries = c.entries();
        if (entries.isEmpty()) return;
        restoring = true;
        try {
            for (org.json.JSONObject e : entries) {
                switch (e.optString("t")) {
                    case "note" -> addNote(e.optString("text"), e.optBoolean("error"));
                    case "ai" -> addAiTurn().restore(e.optString("think"), e.optInt("secs"), e.optString("text"));
                    case "term" -> addTerminal(e.optString("cmd")).update(e.optString("out"),
                            e.has("exit") ? e.optInt("exit") : -1, e.optBoolean("timeout"));
                    case "done" -> addDone(e.optString("text"));
                    default -> {
                    }
                }
            }
            addNote(getString(R.string.ai_agent_chat_restored), false);
        } finally {
            restoring = false;
        }
        scrollDown();
    }

    /** Tells the AI that a failed command is normal and how to go on (it used to give up after e.g. a missing folder). */
    static String failureHint(String output) {
        StringBuilder sb = new StringBuilder("\nThe command failed. That's fine: read the error, fix the command and continue "
                + "with the next ```bash block. Don't stop because of a failed command.");
        String o = output == null ? "" : output;
        if (o.contains("No such file or directory") || o.contains("cannot access") || o.contains("not found")) {
            sb.append(" A file or folder doesn't exist: it may simply not have been created yet (e.g. the Injection folder or ")
                    .append("files/ of a project that never used them). Check the parent folder with ls, and create what you ")
                    .append("need with mkdir -p (and write the file with a heredoc) instead of reading it.");
        }
        if (o.contains("Permission denied") || o.contains("Read-only file system")) {
            sb.append(" Only the workspace and the folders named in the README are writable.");
        }
        return sb.toString();
    }

    /** Older command outputs are shortened so long sessions fit the model's context. */
    private static List<AiClient.Message> compact(List<AiClient.Message> messages) {
        List<AiClient.Message> out = new ArrayList<>(messages.size());
        int keepFrom = Math.max(1, messages.size() - 8);
        for (int i = 0; i < messages.size(); i++) {
            AiClient.Message m = messages.get(i);
            if (i > 0 && i < keepFrom && m.content.length() > 1800) {
                String c = m.content;
                out.add(new AiClient.Message(m.role, c.substring(0, 600) + "\n…(shortened)…\n" + c.substring(c.length() - 900)));
            } else {
                out.add(m);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ transcript views

    /**
     * A collapsible node of the transcript ("tree" row): a header with an arrow, and its content below that is
     * shown / hidden by tapping the header.
     */
    private final class TreeNode {
        final MaterialCardView card = new MaterialCardView(AiAgentActivity.this);
        final LinearLayout header = new LinearLayout(AiAgentActivity.this);
        final TextView arrow = new TextView(AiAgentActivity.this);
        final TextView title = new TextView(AiAgentActivity.this);
        final TextView badge = new TextView(AiAgentActivity.this);
        final TextView preview = new TextView(AiAgentActivity.this);
        final LinearLayout body = new LinearLayout(AiAgentActivity.this);
        final TextView content = new TextView(AiAgentActivity.this);
        boolean expanded;
        boolean userToggled;
        boolean hasContent;

        TreeNode(int background, int textColor, int accent, boolean monospace) {
            card.setCardBackgroundColor(background);
            card.setStrokeWidth(0);
            LinearLayout column = new LinearLayout(AiAgentActivity.this);
            column.setOrientation(LinearLayout.VERTICAL);
            card.addView(column);

            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(dp(8), dp(8), dp(10), dp(8));
            TypedValue ripple = new TypedValue();
            if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                header.setBackgroundResource(ripple.resourceId);
            }
            arrow.setTextColor(accent);
            arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            arrow.setMinWidth(dp(18));
            arrow.setText("▸");
            header.addView(arrow);
            LinearLayout titles = new LinearLayout(AiAgentActivity.this);
            titles.setOrientation(LinearLayout.VERTICAL);
            title.setTextColor(textColor);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, monospace ? 12 : 13);
            if (monospace) title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titles.addView(title);
            preview.setTextColor((textColor & 0x00FFFFFF) | 0x99000000);
            preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            if (monospace) preview.setTypeface(Typeface.MONOSPACE);
            preview.setSingleLine(true);
            preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
            preview.setVisibility(View.GONE);
            titles.addView(preview);
            header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setPadding(dp(8), 0, 0, 0);
            header.addView(badge);
            column.addView(header);

            // the children: indented under the arrow with a guide line, like a tree view
            body.setOrientation(LinearLayout.HORIZONTAL);
            body.setPadding(dp(16), 0, dp(10), dp(10));
            View guide = new View(AiAgentActivity.this);
            guide.setBackgroundColor((accent & 0x00FFFFFF) | 0x66000000);
            body.addView(guide, new LinearLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT));
            content.setTextColor(textColor);
            content.setTextSize(TypedValue.COMPLEX_UNIT_SP, monospace ? 11 : 13);
            if (monospace) content.setTypeface(Typeface.MONOSPACE);
            content.setTextIsSelectable(true);
            content.setPadding(dp(10), 0, 0, 0);
            body.addView(content, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            body.setVisibility(View.GONE);
            column.addView(body);

            header.setOnClickListener(v -> {
                if (!hasContent) return;
                userToggled = true;
                setExpanded(!expanded);
            });
        }

        void setExpanded(boolean value) {
            expanded = value && hasContent;
            body.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.setText(!hasContent ? "•" : expanded ? "▾" : "▸");
            preview.setVisibility(!expanded && preview.getText().length() > 0 ? View.VISIBLE : View.GONE);
        }

        void setContent(CharSequence text) {
            hasContent = text != null && text.length() > 0;
            content.setText(text);
            setExpanded(expanded);
        }

        void setPreview(@Nullable String text) {
            preview.setText(text == null ? "" : text);
            setExpanded(expanded);
        }

        void addTo(LinearLayout parent, int topMargin) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = topMargin;
            parent.addView(card, lp);
        }
    }

    /** One answer of the AI: its reasoning ("Thinking", collapsible) and the answer bubble. */
    private final class AiTurn {
        final LinearLayout box = new LinearLayout(AiAgentActivity.this);
        final TreeNode think;
        final MaterialCardView bubbleCard = new MaterialCardView(AiAgentActivity.this);
        final TextView bubble = new TextView(AiAgentActivity.this);
        final StringBuilder thinking = new StringBuilder();
        final long started = android.os.SystemClock.elapsedRealtime();
        boolean answering;
        boolean ended;
        boolean thinkPending;
        int thoughtSecs;
        private final Runnable ticker = new Runnable() {
            @Override
            public void run() {
                if (answering || ended) return;
                think.title.setText(getString(R.string.ai_agent_thinking_live, seconds()));
                main.postDelayed(this, 1000);
            }
        };

        AiTurn() {
            box.setOrientation(LinearLayout.VERTICAL);
            int onSurface = ThemeUtils.getColor(AiAgentActivity.this, R.attr.colorOnSurfaceVariant);
            think = new TreeNode(ThemeUtils.getColor(AiAgentActivity.this, R.attr.colorSurfaceContainer), onSurface,
                    ThemeUtils.getColor(AiAgentActivity.this, R.attr.colorPrimary), false);
            think.content.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
            think.title.setText(getString(R.string.ai_agent_thinking_live, 0));
            think.setContent(null);
            think.addTo(box, 0);

            bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            bubble.setTextIsSelectable(true);
            bubble.setPadding(dp(12), dp(10), dp(12), dp(10));
            bubbleCard.setCardBackgroundColor(ThemeUtils.getColor(AiAgentActivity.this, R.attr.colorSurfaceContainerHigh));
            bubbleCard.addView(bubble);
            bubbleCard.setVisibility(View.GONE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            box.addView(bubbleCard, lp);
            main.postDelayed(ticker, 1000);
        }

        int seconds() {
            return (int) ((android.os.SystemClock.elapsedRealtime() - started) / 1000);
        }

        /** Any thread. */
        void onThinking(String piece) {
            synchronized (thinking) {
                thinking.append(piece);
            }
            main.post(() -> {
                if (thinkPending) return;
                thinkPending = true;
                main.postDelayed(() -> {
                    thinkPending = false;
                    String text;
                    synchronized (thinking) {
                        text = thinking.toString().trim();
                    }
                    think.setContent(text);
                    think.setPreview(lastLine(text));
                    // shown while the AI thinks, folded once it answers (unless the user opened / closed it)
                    if (!think.userToggled && !answering) think.setExpanded(true);
                    scrollDown();
                }, 120);
            });
        }

        /** Main thread: the answer started (or the request ended). */
        void startAnswer() {
            if (answering) return;
            answering = true;
            String text;
            synchronized (thinking) {
                text = thinking.toString().trim();
            }
            if (text.isEmpty()) {
                think.card.setVisibility(View.GONE);
            } else {
                think.setContent(text);
                think.setPreview(lastLine(text));
                thoughtSecs = Math.max(1, seconds());
                think.title.setText(getString(R.string.ai_agent_thought_for, thoughtSecs));
                if (!think.userToggled) think.setExpanded(false);
                log("AI thinking", text.length() > 4000 ? text.substring(0, 4000) + "…" : text);
            }
            bubbleCard.setVisibility(View.VISIBLE);
        }

        void setAnswer(CharSequence text) {
            startAnswer();
            bubble.setText(text);
        }

        /** Main thread: the request is over. */
        void end(@Nullable String answer) {
            boolean empty = answer == null || answer.trim().isEmpty();
            String thought;
            synchronized (thinking) {
                thought = thinking.toString().trim();
            }
            if (!empty || !thought.isEmpty()) {
                record("ai", "text", empty ? "" : answer,
                        "think", thought.length() > 6000 ? thought.substring(0, 6000) + "…" : thought, "secs", thoughtSecs);
            }
            if (!empty) setAnswer(AiAssistant.plainText(answer));
            else {
                startAnswer();
                if (bubble.getText().length() == 0) bubbleCard.setVisibility(View.GONE);
            }
            ended = true;
        }

        /** A saved answer (the chat was opened again). */
        void restore(String thought, int secs, String answer) {
            ended = true;
            answering = true;
            String t = thought == null ? "" : thought.trim();
            if (t.isEmpty()) {
                think.card.setVisibility(View.GONE);
            } else {
                think.setContent(t);
                think.setPreview(lastLine(t));
                think.title.setText(getString(R.string.ai_agent_thought_for, Math.max(1, secs)));
                think.setExpanded(false);
            }
            if (answer == null || answer.trim().isEmpty()) {
                bubbleCard.setVisibility(View.GONE);
            } else {
                bubbleCard.setVisibility(View.VISIBLE);
                bubble.setText(AiAssistant.plainText(answer));
            }
        }
    }

    private static String lastLine(String text) {
        String t = text.replaceAll("\\s+$", "");
        int nl = t.lastIndexOf('\n');
        return (nl < 0 ? t : t.substring(nl + 1)).trim();
    }

    private AiTurn addAiTurn() {
        AiTurn turn = new AiTurn();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        transcript.addView(turn.box, lp);
        scrollDown();
        return turn;
    }

    /** A command of the AI as a tree node: "$ command" + status; tap it to see the output below. */
    private final class TerminalNode {
        final TreeNode node = new TreeNode(0xFF1E1E1E, 0xFFE0E0E0, 0xFF8BC34A, true);
        final String command;

        TerminalNode(String command, boolean showCommand) {
            this.command = command;
            String first = command.trim();
            int nl = first.indexOf('\n');
            if (nl >= 0) first = first.substring(0, nl) + "  …";
            node.title.setText("$ " + first);
            node.title.setTextColor(0xFF8BC34A);
            node.setContent(terminalText(command, "", null));
            if (showCommand) {
                // waiting for the user's OK: the whole command must be readable
                badge("?", 0xFFFFC107);
                node.setExpanded(true);
            } else {
                badge("…", 0xFF90CAF9);
            }
        }

        void badge(String text, int color) {
            node.badge.setText(text);
            node.badge.setTextColor(color);
        }

        void update(String output, @Nullable Integer exit, boolean timedOut) {
            node.setContent(terminalText(command, output, exit));
            node.setPreview(lastLine(output));
            if (exit == null) badge("…", 0xFF90CAF9);
            else if (timedOut) badge("⏱ timeout", 0xFFFFC107);
            else if (exit == 0) badge("✓", 0xFF8BC34A);
            else badge("✗ exit " + exit, 0xFFEF5350);
            if (exit != null) {
                record("term", "cmd", command, "out", output.length() > 6000 ? "…\n" + output.substring(output.length() - 6000) : output,
                        "exit", exit, "timeout", timedOut);
            }
        }
    }

    private TerminalNode addCommand(String command) {
        TerminalNode t = new TerminalNode(command, true);
        t.node.addTo(transcript, dp(6));
        scrollDown();
        return t;
    }

    private TerminalNode addTerminal(String command) {
        TerminalNode t = new TerminalNode(command, false);
        t.node.addTo(transcript, dp(6));
        scrollDown();
        return t;
    }

    private static CharSequence terminalText(String command, String output, @Nullable Integer exit) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int start = sb.length();
        sb.append("$ ").append(command);
        sb.setSpan(new ForegroundColorSpan(0xFF8BC34A), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        String shown = output;
        String[] lines = shown.split("\n", -1);
        if (lines.length > 60) {
            StringBuilder last = new StringBuilder("… (" + (lines.length - 60) + " more lines above)\n");
            for (int i = lines.length - 60; i < lines.length; i++) last.append(lines[i]).append(i < lines.length - 1 ? "\n" : "");
            shown = last.toString();
        }
        if (!shown.trim().isEmpty()) sb.append('\n').append(shown.replaceAll("\\s+$", ""));
        if (exit != null) {
            int s = sb.length();
            sb.append("\n[exit ").append(String.valueOf(exit)).append("]");
            sb.setSpan(new ForegroundColorSpan(exit == 0 ? 0xFF8BC34A : 0xFFEF5350), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else {
            sb.append("\n▌");
        }
        return sb;
    }

    private void addNote(String text, boolean error) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        view.setTextIsSelectable(true);
        view.setTextColor(ThemeUtils.getColor(this, error ? R.attr.colorError : R.attr.colorOnSurfaceVariant));
        view.setPadding(dp(4), dp(8), dp(4), 0);
        transcript.addView(view);
        if (restoring) return;
        log(error ? "ERROR" : "NOTE", text);
        record("note", "text", text, "error", error);
        scrollDown();
    }

    private void addDone(String summary) {
        record("done", "text", summary);
        MaterialCardView card = new MaterialCardView(this);
        card.setCardBackgroundColor(ThemeUtils.getColor(this, R.attr.colorPrimaryContainer));
        TextView view = new TextView(this);
        view.setText("✅ " + summary);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.setTextColor(ThemeUtils.getColor(this, R.attr.colorOnPrimaryContainer));
        view.setPadding(dp(12), dp(10), dp(12), dp(10));
        view.setTextIsSelectable(true);
        card.addView(view);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        transcript.addView(card, lp);
        scrollDown();
    }

    private void scrollDown() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private TextView label(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, dp(14), 0, dp(4));
        return view;
    }

    private TextInputLayout field(String hint) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(hint);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        layout.addView(input);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        layout.setLayoutParams(lp);
        return layout;
    }

    // ------------------------------------------------------------------ helpers

    private void status(String text) {
        post(() -> statusText.setText(text));
    }

    private void post(Runnable r) {
        main.post(() -> {
            if (!isDestroyed()) r.run();
        });
    }

    /** Runs {@code supplier} on the main thread and waits for its result. */
    @Nullable
    private <T> T postAndGet(java.util.function.Supplier<T> supplier) {
        BlockingQueue<Object> q = new LinkedBlockingQueue<>();
        main.post(() -> {
            Object value = null;
            try {
                if (!isDestroyed()) value = supplier.get();
            } catch (Exception ignored) {
            }
            q.offer(value == null ? q : value);
        });
        try {
            Object v = q.take();
            //noinspection unchecked
            return v == q ? null : (T) v;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    @Nullable
    private <T> T take(BlockingQueue<T> queue) {
        try {
            T value = queue.take();
            return stopped ? null : value;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The text after "DONE:" / "ASK:" (also **DONE:** in Markdown), including the following lines. */
    @Nullable
    static String lineStarting(String text, String prefix) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim().replaceFirst("^[*_`#>\\s]+", "");
            if (t.regionMatches(true, 0, prefix, 0, prefix.length())) {
                StringBuilder sb = new StringBuilder(t.substring(prefix.length()).replaceFirst("^[*_`\\s]+", ""));
                for (int j = i + 1; j < lines.length; j++) sb.append('\n').append(lines[j]);
                return sb.toString().trim();
            }
        }
        return null;
    }

    private static String tail(String s, int max) {
        return s.length() <= max ? s : s.substring(s.length() - max);
    }

    private void log(String who, String text) {
        synchronized (transcriptLog) {
            transcriptLog.append("### ").append(who).append('\n').append(text).append("\n\n");
        }
    }

    private void writeLog() {
        try {
            String text;
            synchronized (transcriptLog) {
                text = transcriptLog.toString();
            }
            FileUtil.writeFile(new File(SketchwarePaths.getRoot(), "agent/" + scId + "-last-run.md").getAbsolutePath(), text);
        } catch (Exception ignored) {
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
