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
import android.widget.FrameLayout;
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
    /** Sketchware Arena: a task to start right away (e.g. "fix this crash" from the crash analysis). */
    public static final String EXTRA_TASK = "task";
    /** Result extra: the edited Sketchware data was written into the project, the editor must reload it. */
    public static final String RESULT_APPLIED = "applied";
    /** Result extra: build again with Sketchware (AI Fix). */
    public static final String RESULT_REBUILD = "rebuild";
    /**
     * "Build until the APK is ready": the agent builds the APK itself (Sketchware's build, Gradle / Flutter in the
     * terminal, GitHub Actions: it picks the method), reads the errors, fixes them and builds again, without a limit,
     * until an APK is produced or the user presses Stop.
     */
    public static final String EXTRA_BUILD = "build";

    private static final int BUILD_OK = 0;
    private static final int BUILD_FAILED = 1;
    private static final int BUILD_STOPPED = 2;

    private static final int MAX_STEPS = 30;
    private static final int MAX_STEPS_FIX = 24;
    private static final long COMMAND_TIMEOUT = 900;
    /** One opencode run (it works through many steps by itself). */
    private static final long OPENCODE_TIMEOUT = 3600;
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
    private boolean lastAutoRun = true;

    /** Build loop (see {@link #EXTRA_BUILD}). */
    private boolean buildMode;
    @Nullable
    private AgentBuilder builder;
    /** Methods that failed this run for reasons outside the project (no toolchain, not signed in, …). */
    private final List<AgentBuilder.Method> brokenMethods = new ArrayList<>();
    @Nullable
    private AgentBuilder.Method currentMethod;
    private int buildCount;
    private int sameMethodFailures;
    @Nullable
    private volatile File builtApk;
    /** The test device of the project (cloud emulator…) the AI controls with sk-device, or null. */
    @Nullable
    private volatile pro.sketchware.deviceagent.DeviceCommands deviceCommands;
    /** The model refused a screenshot: device screenshots are no longer sent as images. */
    private volatile boolean deviceNoImages;
    /** The agent wrote its edits into the project (build loop): the editor must reload when we go back. */
    private volatile boolean appliedSomething;
    /** A failure card waits for "Retry" (true) or Stop (false). */
    private volatile boolean waitingRetry;
    private final BlockingQueue<Boolean> retryAnswers = new LinkedBlockingQueue<>();

    /** The welcome text above an empty chat (the settings are in the toolbar's AI Agent settings sheet). */
    private LinearLayout setupBox;
    /** This run uses opencode (installed in Terminal Android) instead of Sketchware's own agent loop. */
    private boolean engineOpencode;
    /** Refreshes the opencode part of the open settings sheet (null while it is closed). */
    @Nullable
    private Runnable refreshOpencode;
    private MaterialToolbar toolbarView;
    private LinearLayout transcript;
    private NestedScrollView scroll;
    private TextView statusText;
    private LinearProgressIndicator progress;
    private MaterialButton stopButton;
    private LinearLayout actionsRow;
    private LinearLayout decisionRow;
    /** The chat's message bar (always there, like WhatsApp). */
    private TextInputLayout inputLayout;
    /** Pictures for the next message (gallery / camera), see {@link AgentAttachments}. */
    private final AgentAttachments attachments = new AgentAttachments(this);
    /** Pictures of sent messages, added to the next request (the AI thread takes them). */
    private final java.util.concurrent.ConcurrentLinkedQueue<AiClient.Image> queuedImages = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** Files of the pictures of the message being sent, for the user's bubble. */
    private List<File> bubbleImages = new ArrayList<>();
    private TextInputEditText input;
    private com.google.android.material.floatingactionbutton.FloatingActionButton sendButton;
    /** The AI asked (ASK:) and waits for the user's answer. */
    private volatile boolean waitingReply;
    /** A message the user sent while the agent worked: it stops, then goes on from where it was with it. */
    @Nullable
    private String pendingMessage;
    /** The next run continues the interrupted one: same workspace (with its edits), no new preparation. */
    private boolean continueWorkspace;
    @Nullable
    private AgentWorkspace.Mode preparedMode;
    /** The last thing the agent did (the command it ran), for the message that continues an interrupted task. */
    @Nullable
    private volatile String lastStep;
    /** What the user wrote for the current task (without the build loop's instructions). */
    private String lastUserTask = "";
    /** An APK was built while the screen was in the background: its "try it" sheet opens when the user comes back. */
    @Nullable
    private File pendingTryApk;
    private boolean resumed;

    /** Results for the editor when the chat runs in its own task (see {@link #intent}): read in DesignActivity#onResume. */
    private static final java.util.Map<String, Intent> pendingResults = new java.util.HashMap<>();

    /** The result of a chat that ran in its own task, or null (taken once). */
    @Nullable
    public static Intent takeResult(String scId) {
        synchronized (pendingResults) {
            return pendingResults.remove(scId);
        }
    }

    /**
     * Back while it works: the editor (Sketchware's own task with the Design screen) comes to the front, this chat's
     * task stays alive behind it. moveTaskToBack() alone showed the home screen instead of the Design screen.
     */
    private boolean backToEditor() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                android.app.ActivityManager.AppTask launcherTask = null;
                for (android.app.ActivityManager.AppTask task : am.getAppTasks()) {
                    android.app.ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                    if (info == null || info.taskId == getTaskId()) continue;
                    // the task with the Design screen on top (BlackBox apps / other chats have their own tasks)
                    if (info.topActivity != null
                            && com.besome.sketch.design.DesignActivity.class.getName().equals(info.topActivity.getClassName())) {
                        task.moveToFront();
                        return true;
                    }
                    Intent base = info.baseIntent;
                    if (launcherTask == null && base != null && Intent.ACTION_MAIN.equals(base.getAction())
                            && base.hasCategory(Intent.CATEGORY_LAUNCHER)) {
                        launcherTask = task;
                    }
                }
                if (launcherTask != null) {
                    launcherTask.moveToFront();
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return moveTaskToBack(true);
    }

    /** The chat is in its own task (not in fix mode): leaving it doesn't stop it. */
    private boolean ownTask() {
        return !fixMode && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_NEW_DOCUMENT) != 0;
    }

    private void deliverResult(Intent data) {
        setResult(RESULT_OK, data);
        if (ownTask()) {
            synchronized (pendingResults) {
                pendingResults.put(scId, data);
            }
        }
    }

    public static Intent intent(Context context, String scId, boolean fix) {
        Intent intent = new Intent(context, AiAgentActivity.class).putExtra("sc_id", scId).putExtra(EXTRA_FIX, fix);
        if (!fix) {
            // Sketchware Arena: the chat runs in its own task (one per project): leaving it while it works doesn't stop
            // it, and opening it again brings back the same screen, still working
            intent.setData(android.net.Uri.parse("sketchware-agent://chat/" + android.net.Uri.encode(scId)));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        }
        return intent;
    }

    /** Opens the project's agent chat and starts the build loop right away (fixing the last build log if there is one). */
    public static Intent buildIntent(Context context, String scId) {
        return intent(context, scId, false).putExtra(EXTRA_BUILD, true);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra("sc_id");
        fixMode = getIntent().getBooleanExtra(EXTRA_FIX, false);
        buildMode = !fixMode && getIntent().getBooleanExtra(EXTRA_BUILD, false);
        boolean autoBuild = buildMode && savedInstanceState == null;
        if (scId == null) {
            finish();
            return;
        }
        pro.sketchware.ai.AiRules.setCurrent(scId);
        if (!fixMode) {
            android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            mode = prefs.getBoolean("gradle_" + scId, false) ? AgentWorkspace.Mode.GRADLE : AgentWorkspace.Mode.SKETCHWARE;
            if (buildMode) prefs.edit().putBoolean("build_loop_" + scId, true).apply();
        }
        client = agentClient();
        shell = new AgentShell(this);
        // Sketchware Arena: AI Fix keeps its own chat too (it used to be lost after every attempt)
        chat = fixMode ? AgentChat.load(scId, "fix") : AgentChat.load(scId);
        buildUi();
        restoreChat();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (running && ownTask() && backToEditor()) {
                    // Sketchware Arena: it keeps working; the drawer's AI Agent / the notification bring it back
                    SketchwareUtil.toast(getString(R.string.ai_agent_bg_left));
                } else if (running) {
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
        String startTask = fixMode || savedInstanceState != null ? null : getIntent().getStringExtra(EXTRA_TASK);
        if (client == null) {
            AiAssistant.showSettings(this, () -> {
                client = agentClient();
                if (fixMode && client != null) startFix();
                if (autoBuild && client != null) startBuildLoop();
                if (startTask != null && client != null) startAgent(startTask, true);
            });
            return;
        }
        if (fixMode) startFix();
        if (autoBuild) startBuildLoop();
        if (startTask != null && !autoBuild) startAgent(startTask, true);
    }

    /** The AI client of the agent (Manus stops as soon as its message holds the next step, see AiClient#answerReady). */
    @Nullable
    private AiClient agentClient() {
        AiClient c = AiAssistant.client(this);
        if (c != null) {
            c.answerReady = text -> extractCommand(text) != null || lineStarting(text, "DONE:") != null
                    || lineStarting(text, "ASK:") != null || lineStarting(text, "BUILD:") != null
                    || lineStarting(text, "LIBRARY:") != null;
        }
        return c;
    }

    private void leave() {
        if (fixMode && !finishedOk) {
            AiFixLoop.stop();
        }
        if (appliedSomething) {
            // the build loop wrote the agent's edits into the project: the editor reloads it from disk
            deliverResult(new Intent().putExtra(RESULT_APPLIED, true));
        } else {
            setResult(RESULT_CANCELED);
        }
        finish();
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = true;
        continueTestInBackground();
        // back from Terminal Android: opencode may have been installed meanwhile
        if (refreshOpencode != null) refreshOpencode.run();
        File apk = pendingTryApk;
        if (apk != null) {
            pendingTryApk = null;
            showTryApkSheet(apk);
        }
    }

    @Override
    public void onPause() {
        resumed = false;
        super.onPause();
    }

    /** The chat was opened again while its task existed (drawer, notification, crash → AI…). */
    @Override
    public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (fixMode || intent == null) return;
        setIntent(intent);
        String task = intent.getStringExtra(EXTRA_TASK);
        if (intent.getBooleanExtra(EXTRA_BUILD, false)) {
            if (running) SketchwareUtil.toast(getString(R.string.ai_fail_busy));
            else if (client != null) startBuildLoop();
        } else if (task != null && !task.trim().isEmpty() && client != null) {
            if (running) interrupt(task.trim());
            else startAgent(task.trim(), true);
        }
    }

    @Override
    public void onDestroy() {
        stopAgent();
        if (scId != null) AgentRunService.finished(getApplicationContext(), scId);
        pro.sketchware.deviceagent.DeviceBridge.stop();
        pro.sketchware.deviceagent.PhoneStopOverlay.hide();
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
        toolbarView = toolbar;
        toolbar.setTitle(fixMode ? R.string.ai_fix_title : R.string.ai_agent_title);
        toolbar.setSubtitle(fixMode ? getString(R.string.ai_fix_attempt, AiFixLoop.attempt(), AiFixLoop.maxAttempts())
                : buildMode ? getString(R.string.ai_build_subtitle, scId) : scId);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        if (!fixMode) {
            toolbar.getMenu().add(R.string.ai_agent_settings_title).setIcon(R.drawable.ic_mtrl_settings)
                    .setShowAsActionFlags(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                    .setOnMenuItemClickListener(item -> {
                        showAgentSettings();
                        return true;
                    });
        }
        toolbar.getMenu().add(R.string.ai_agent_open_terminal).setIcon(R.drawable.ic_mtrl_terminal)
                .setShowAsActionFlags(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                .setOnMenuItemClickListener(item -> {
                    openTerminal();
                    return true;
                });
        toolbar.getMenu().add(R.string.ai_agent_clear_chat).setOnMenuItemClickListener(item -> {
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
                        scroll.post(() -> scroll.scrollTo(0, 0));
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
        toolbar.getMenu().add(R.string.ai_settings_title).setOnMenuItemClickListener(item -> {
            AiAssistant.showSettings(this, () -> client = agentClient());
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);

        scroll = new NestedScrollView(this);
        // Sketchware Arena: WhatsApp-like chat (wallpaper colour, bubbles)
        scroll.setBackgroundColor(chatBackground());
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(10), dp(8), dp(10), dp(16));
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
        bottom.setPadding(dp(8), dp(4), dp(8), dp(6));
        bottom.setBackgroundColor(chatBackground());
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        bottom.addView(progress);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusText = new TextView(this);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusText.setPadding(dp(8), 0, 0, 0);
        statusText.setTextColor(bubbleTimeColor());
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

        actionsRow = new LinearLayout(this);
        actionsRow.setGravity(Gravity.END);
        actionsRow.setVisibility(View.GONE);
        android.widget.HorizontalScrollView actionsScroll = new android.widget.HorizontalScrollView(this);
        actionsScroll.setHorizontalScrollBarEnabled(false);
        actionsScroll.addView(actionsRow);
        bottom.addView(actionsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) actionsScroll.getLayoutParams()).gravity = Gravity.END;

        // the message bar: rounded field (mic, saved prompts) + round send button
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setGravity(Gravity.BOTTOM);
        inputRow.setPadding(0, dp(4), 0, 0);
        inputLayout = new TextInputLayout(this);
        inputLayout.setHintEnabled(false);
        inputLayout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        float radius = dp(24);
        inputLayout.setBoxCornerRadii(radius, radius, radius, radius);
        inputLayout.setBoxStrokeWidth(0);
        inputLayout.setBoxStrokeWidthFocused(0);
        // the pill itself draws the rounded background (the attach button sits inside it, WhatsApp-like)
        inputLayout.setBoxBackgroundColor(android.graphics.Color.TRANSPARENT);
        input = new TextInputEditText(inputLayout.getContext());
        input.setHint(R.string.ai_agent_message_hint);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        input.setMaxLines(6);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setTextColor(bubbleTextColor());
        inputLayout.addView(input);
        pro.sketchware.ai.VoiceInput.attach(this, inputLayout);
        pro.sketchware.ai.AiPrompts.attach(this, inputLayout);
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                updateSendButton();
            }
        });
        // Sketchware Arena: send pictures with the message (vision models)
        attachments.setProject(scId, added -> {
            updateSendButton();
            if (added) warnIfNoVision();
        });
        // Task 153: the attach button (pictures + any file) is inside the rounded pill, after the saved-prompts icon.
        // Before it was a separate 44dp icon button left of the pill: its 48dp minimum and padding pushed the icon
        // out of its own bounds, so it looked half hidden behind the pill.
        LinearLayout pillBox = new LinearLayout(this);
        pillBox.setGravity(Gravity.BOTTOM);
        android.graphics.drawable.GradientDrawable pillBg = new android.graphics.drawable.GradientDrawable();
        pillBg.setCornerRadius(radius);
        pillBg.setColor(aiBubbleColor());
        pillBox.setBackground(pillBg);
        pillBox.setElevation(dp(1));
        pillBox.addView(inputLayout, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        android.widget.ImageButton attach = new android.widget.ImageButton(this);
        attach.setImageResource(R.drawable.ic_mtrl_attach_file);
        attach.setImageTintList(android.content.res.ColorStateList.valueOf(bubbleTimeColor()));
        attach.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        attach.setPadding(0, 0, 0, 0);
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        attach.setBackgroundResource(ripple.resourceId);
        attach.setContentDescription(getString(R.string.ai_attach_title_any));
        attach.setOnClickListener(v -> attachments.showPicker());
        attach.setOnLongClickListener(v -> {
            showVisionInfo();
            return true;
        });
        LinearLayout.LayoutParams attachLp = new LinearLayout.LayoutParams(dp(40), dp(50));
        attachLp.setMarginEnd(dp(6));
        attachLp.gravity = Gravity.BOTTOM;
        pillBox.addView(attach, attachLp);
        inputRow.addView(pillBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sendButton = new com.google.android.material.floatingactionbutton.FloatingActionButton(this);
        sendButton.setCustomSize(dp(50));
        sendButton.setCompatElevation(dp(2));
        sendButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(WA_GREEN));
        sendButton.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        sendButton.setImageResource(R.drawable.ic_mtrl_send);
        sendButton.setOnClickListener(v -> sendMessage());
        LinearLayout.LayoutParams fabLp = new LinearLayout.LayoutParams(dp(50), dp(50));
        fabLp.setMarginStart(dp(6));
        fabLp.bottomMargin = dp(3);
        inputRow.addView(sendButton, fabLp);
        bottom.addView(attachments.stripView(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        bottom.addView(inputRow);
        // AI Fix answers its own questions and is driven by the fix loop
        if (fixMode) inputRow.setVisibility(View.GONE);
        else if (chat == null || chat.isEmpty()) input.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString("last_task", ""));

        root.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // the message bar stays above the keyboard (edge-to-edge: adjustResize alone doesn't move it)
        UI.addSystemWindowInsetToPadding(bottom, true, false, true, true, true);
        input.setOnFocusChangeListener((v, focused) -> {
            if (focused) scroll.postDelayed(this::scrollDown, 300);
        });
        setContentView(root);
    }

    /** The welcome box above an empty chat: what the agent does, and where its settings are. */
    private void buildSetup() {
        if (fixMode) {
            setupBox.setVisibility(View.GONE);
            return;
        }
        setupBox.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView intro = pill(getString(R.string.ai_agent_intro) + "\n\n" + getString(R.string.ai_agent_settings_where), false);
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        intro.setOnClickListener(v -> showAgentSettings());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        setupBox.addView(intro, lp);
        if (!shell.usesUbuntu()) {
            TextView note = pill(getString(R.string.ai_agent_no_ubuntu), false);
            note.setOnClickListener(v -> startActivity(new Intent(this, com.example.ubuntuterminal.MainActivity.class)));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(8);
            nlp.gravity = Gravity.CENTER_HORIZONTAL;
            setupBox.addView(note, nlp);
        }
    }

    /**
     * AI Agent settings (toolbar): mode (Sketchware / Gradle), engine (Sketchware AI / opencode), auto-run, build loop.
     * Saved at once; the next message uses them.
     */
    /** "Display over other apps", for the floating Stop button while the AI uses this phone. */
    private void askOverlayPermission() {
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_agent_phone_overlay_title)
                .setMessage(R.string.ai_agent_phone_overlay_message)
                .setPositiveButton(R.string.ai_agent_phone_overlay_allow, (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void showAgentSettings() {
        if (fixMode) return;
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        com.google.android.material.bottomsheet.BottomSheetDialog dialog = new com.google.android.material.bottomsheet.BottomSheetDialog(this);
        NestedScrollView sheetScroll = new NestedScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(24));
        sheetScroll.addView(box);

        TextView title = new TextView(this);
        title.setText(R.string.ai_agent_settings_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(8), 0, 0);
        box.addView(title);
        if (running) {
            TextView busy = new TextView(this);
            busy.setText(R.string.ai_agent_settings_next_task);
            busy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            busy.setTextColor(ThemeUtils.getColor(this, R.attr.colorPrimary));
            box.addView(busy);
        }

        // mode
        box.addView(label(getString(R.string.ai_agent_mode)));
        MaterialButtonToggleGroup modeGroup = new MaterialButtonToggleGroup(this);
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
        modeGroup.check(mode == AgentWorkspace.Mode.GRADLE ? gradle.getId() : sw.getId());
        TextView modeHint = hint();
        Runnable updateHint = () -> {
            boolean g = modeGroup.getCheckedButtonId() == gradle.getId();
            if (g && !AgentWorkspace.gradleProjectExists(scId)) {
                modeHint.setText(R.string.ai_agent_mode_gradle_missing);
            } else {
                modeHint.setText(g ? getString(R.string.ai_agent_mode_gradle_hint, AgentWorkspace.gradleDir(scId).getAbsolutePath())
                        : getString(R.string.ai_agent_mode_sketchware_hint));
            }
        };
        modeGroup.addOnButtonCheckedListener((group, id, checked) -> {
            if (!checked) return;
            boolean g = id == gradle.getId();
            if (!running) mode = g ? AgentWorkspace.Mode.GRADLE : AgentWorkspace.Mode.SKETCHWARE;
            prefs.edit().putBoolean("gradle_" + scId, g).apply();
            updateHint.run();
        });
        updateHint.run();
        box.addView(modeGroup, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(modeHint);

        // where the AI tests the app (sk-device)
        box.addView(label(getString(R.string.ai_agent_test_device)));
        android.widget.RadioGroup targetGroup = new android.widget.RadioGroup(this);
        String[][] targets = {
                {pro.sketchware.deviceagent.DeviceTargets.TARGET_AUTO, getString(R.string.ai_agent_test_device_auto)},
                {pro.sketchware.deviceagent.DeviceTargets.TARGET_PHONE, getString(R.string.ai_agent_test_device_phone)},
                {pro.sketchware.deviceagent.DeviceTargets.TARGET_BLACKBOX, getString(R.string.ai_agent_test_device_blackbox)},
                {pro.sketchware.deviceagent.DeviceTargets.TARGET_CLOUD, getString(R.string.ai_agent_test_device_cloud)}};
        String currentTarget = pro.sketchware.deviceagent.DeviceTargets.target(this);
        for (String[] t : targets) {
            com.google.android.material.radiobutton.MaterialRadioButton rb = new com.google.android.material.radiobutton.MaterialRadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(t[1]);
            rb.setTag(t[0]);
            targetGroup.addView(rb);
            if (t[0].equals(currentTarget)) targetGroup.check(rb.getId());
        }
        TextView targetHint = hint();
        String via = pro.sketchware.deviceagent.PhoneAgentDevice.availability(this);
        targetHint.setText(via.isEmpty() ? getString(R.string.ai_agent_test_device_phone_setup)
                : getString(R.string.ai_agent_test_device_phone_ready, via));
        targetGroup.setOnCheckedChangeListener((group, id) -> {
            View checked = group.findViewById(id);
            if (checked != null && checked.getTag() instanceof String t) {
                pro.sketchware.deviceagent.DeviceTargets.setTarget(this, t);
                if (t.equals(pro.sketchware.deviceagent.DeviceTargets.TARGET_PHONE)
                        && !pro.sketchware.deviceagent.PhoneStopOverlay.canShow(this)) {
                    askOverlayPermission();
                }
            }
        });
        box.addView(targetGroup);
        box.addView(targetHint);

        // engine: Sketchware's own agent, or opencode installed in the Ubuntu of Terminal Android
        box.addView(label(getString(R.string.ai_agent_engine)));
        MaterialButtonToggleGroup engineGroup = new MaterialButtonToggleGroup(this);
        engineGroup.setSingleSelection(true);
        engineGroup.setSelectionRequired(true);
        MaterialButton builtinEngine = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        builtinEngine.setId(View.generateViewId());
        builtinEngine.setText(R.string.ai_agent_engine_builtin);
        MaterialButton opencodeEngine = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        opencodeEngine.setId(View.generateViewId());
        opencodeEngine.setText(R.string.ai_agent_engine_opencode);
        engineGroup.addView(builtinEngine, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        engineGroup.addView(opencodeEngine, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        engineGroup.check(prefs.getBoolean("engine_opencode", false) ? opencodeEngine.getId() : builtinEngine.getId());
        box.addView(engineGroup, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout ocBox = new LinearLayout(this);
        ocBox.setOrientation(LinearLayout.VERTICAL);
        TextView ocIntro = hint();
        ocIntro.setText(R.string.ai_opencode_hint);
        ocBox.addView(ocIntro);
        TextView ocStatus = new TextView(this);
        ocStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        ocStatus.setPadding(0, dp(6), 0, 0);
        ocBox.addView(ocStatus);
        MaterialButton ocInstall = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        ocInstall.setIconResource(R.drawable.ic_mtrl_terminal);
        ocInstall.setOnClickListener(v -> installOpencode());
        ocBox.addView(ocInstall, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        MaterialSwitch ocUseAi = new MaterialSwitch(this);
        ocUseAi.setText(R.string.ai_opencode_use_assistant);
        ocUseAi.setChecked(prefs.getBoolean("opencode_use_ai", true));
        ocBox.addView(ocUseAi);
        TextView ocUseAiHint = hint();
        ocBox.addView(ocUseAiHint);
        TextInputLayout ocModelLayout = field(getString(R.string.ai_opencode_model_hint));
        TextInputEditText ocModel = (TextInputEditText) ocModelLayout.getEditText();
        ocModel.setSingleLine(true);
        ocModel.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ocModel.setText(prefs.getString("opencode_model", ""));
        ocBox.addView(ocModelLayout);
        box.addView(ocBox);

        MaterialSwitch autoRun = new MaterialSwitch(this);
        autoRun.setText(R.string.ai_agent_auto_run);
        autoRun.setChecked(prefs.getBoolean("auto_run", true));
        autoRun.setOnCheckedChangeListener((b, checked) -> prefs.edit().putBoolean("auto_run", checked).apply());
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.topMargin = dp(12);
        box.addView(autoRun, swLp);

        MaterialSwitch build = new MaterialSwitch(this);
        build.setText(R.string.ai_build_switch);
        build.setChecked(prefs.getBoolean("build_loop_" + scId, false));
        build.setOnCheckedChangeListener((b, checked) -> prefs.edit().putBoolean("build_loop_" + scId, checked).apply());
        box.addView(build);
        TextView buildHint = hint();
        buildHint.setText(R.string.ai_build_switch_hint);
        box.addView(buildHint);

        MaterialButton provider = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        provider.setText(R.string.ai_settings_title);
        provider.setIconResource(R.drawable.ic_mtrl_ai);
        provider.setOnClickListener(v -> AiAssistant.showSettings(this, () -> {
            client = agentClient();
            if (refreshOpencode != null) refreshOpencode.run();
        }));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(16);
        box.addView(provider, pLp);

        refreshOpencode = () -> {
            boolean oc = engineGroup.getCheckedButtonId() == opencodeEngine.getId();
            ocBox.setVisibility(oc ? View.VISIBLE : View.GONE);
            autoRun.setVisibility(oc ? View.GONE : View.VISIBLE);
            if (!oc) return;
            boolean ubuntu = AgentShell.isUbuntuInstalled(this);
            boolean installed = OpencodeAgent.isInstalled(this);
            ocStatus.setText(!ubuntu ? R.string.ai_opencode_no_ubuntu
                    : installed ? R.string.ai_opencode_installed : R.string.ai_opencode_not_installed);
            ocStatus.setTextColor(ThemeUtils.getColor(this, installed ? R.attr.colorPrimary : R.attr.colorError));
            ocInstall.setText(installed ? R.string.ai_opencode_update : R.string.ai_opencode_install);
            String model = OpencodeAgent.modelRef(ocUseAi.isChecked() ? AiAssistant.client(this) : null, null);
            ocUseAiHint.setText(getString(R.string.ai_opencode_use_assistant_hint,
                    model == null ? getString(R.string.ai_opencode_own_model) : model));
        };
        engineGroup.addOnButtonCheckedListener((group, id, checked) -> {
            if (!checked) return;
            prefs.edit().putBoolean("engine_opencode", id == opencodeEngine.getId()).apply();
            if (refreshOpencode != null) refreshOpencode.run();
        });
        ocUseAi.setOnCheckedChangeListener((b, checked) -> {
            prefs.edit().putBoolean("opencode_use_ai", checked).apply();
            if (refreshOpencode != null) refreshOpencode.run();
        });
        refreshOpencode.run();
        dialog.setOnDismissListener(d -> {
            String m = ocModel.getText() == null ? "" : ocModel.getText().toString().trim();
            prefs.edit().putString("opencode_model", m).apply();
            refreshOpencode = null;
        });
        dialog.setContentView(sheetScroll);
        dialog.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.show();
    }

    private TextView hint() {
        TextView view = new TextView(this);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        view.setAlpha(0.75f);
        view.setPadding(0, dp(4), 0, 0);
        return view;
    }

    /** The send button: a message (new task / answer / interruption), or stop while it works and the field is empty. */
    private void sendMessage() {
        String text = input.getText() == null ? "" : input.getText().toString().trim();
        if (attachments.isLoading()) {
            SketchwareUtil.toast(getString(R.string.ai_attach_loading));
            return;
        }
        boolean pictures = !attachments.isEmpty();
        if (waitingReply) {
            if (text.isEmpty() && !pictures) return;
            String withImages = takeAttachments(text);
            input.setText("");
            addUserBubble(text);
            waitingReply = false;
            replies.offer(withImages);
            updateSendButton();
            return;
        }
        if (running) {
            if (text.isEmpty() && !pictures) {
                stopAgent();
                return;
            }
            String withImages = takeAttachments(text);
            input.setText("");
            addUserBubble(text);
            interrupt(withImages);
            return;
        }
        startNewTask(text);
    }

    /**
     * The pictures of the message: queued for the next request (vision models) and listed in the text the AI gets
     * (their files, so it can also use them in the project). Returns that text; the bubble shows them.
     */
    private String takeAttachments(String text) {
        List<AgentAttachments.Attachment> list = attachments.take();
        bubbleImages = new ArrayList<>();
        if (list.isEmpty()) return text;
        boolean anyImage = false;
        boolean anyFile = false;
        for (AgentAttachments.Attachment a : list) {
            bubbleImages.add(a.file);
            if (a.isImage()) anyImage = true;
            else anyFile = true;
        }
        queuedImages.addAll(AgentAttachments.images(list));
        String what = anyImage && anyFile ? "attachments" : anyFile ? (list.size() > 1 ? "files" : "file")
                : (list.size() > 1 ? "pictures" : "picture");
        String base = text.isEmpty() ? "(No text: look at the attached " + what
                + " and do what fits the project, or ask.)" : text;
        return base + AgentAttachments.describe(list);
    }

    /** Before the next request: the pictures the user sent go with the last user message. */
    private void attachQueuedImages(List<AiClient.Message> messages) {
        if (queuedImages.isEmpty()) return;
        List<AiClient.Image> images = new ArrayList<>();
        AiClient.Image image;
        while ((image = queuedImages.poll()) != null) images.add(image);
        if (deviceNoImages) return; // the model doesn't read images: the text names the files
        int last = messages.size() - 1;
        if (last >= 0 && "user".equals(messages.get(last).role)) {
            messages.set(last, messages.get(last).plusImages(images));
        } else {
            messages.add(new AiClient.Message("user", "(Pictures from the user.)", images));
        }
    }

    /** A picture was attached but the model most likely doesn't read images. */
    private void warnIfNoVision() {
        AiClient c = client;
        if (engineOpencode || c == null) return;
        if (Boolean.FALSE.equals(c.readsImages()) || deviceNoImages) {
            SketchwareUtil.toast(getString(R.string.ai_attach_no_vision, c.modelId()));
        }
    }

    /** Long-press on the attach button: does the current model read images? */
    private void showVisionInfo() {
        AiClient c = client;
        String message;
        if (c == null) {
            message = getString(R.string.ai_attach_info_no_ai);
        } else {
            Boolean reads = deviceNoImages ? Boolean.FALSE : c.readsImages();
            message = getString(reads == null ? R.string.ai_attach_info_unknown : reads ? R.string.ai_attach_info_yes
                    : R.string.ai_attach_info_no, c.provider.label + " · " + c.modelId());
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_attach_title)
                .setMessage(message + "\n\n" + getString(R.string.ai_attach_info_arena))
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.ai_agent_settings_title, (d, w) -> AiAssistant.showSettings(this, () -> {
                    client = agentClient();
                    deviceNoImages = false;
                }))
                .show();
    }

    /**
     * A message while the agent works: it stops the current step, and the agent goes on (same chat, same workspace with
     * its edits) from where it was, with the message.
     */
    private void interrupt(String message) {
        if (!running) {
            startAgent(message, lastAutoRun, null);
            lastUserTask = message;
            return;
        }
        pendingMessage = pendingMessage == null ? message : pendingMessage + "\n\n" + message;
        status(getString(R.string.ai_agent_interrupting));
        stopAgent();
    }

    /** After the interrupted run ended: the next run with the user's message, continuing where it stopped. */
    private void continueAfterInterrupt(String message) {
        if (isDestroyed() || running) return;
        if (client == null && !engineOpencode) {
            status(getString(R.string.ai_agent_ended));
            updateSendButton();
            AiAssistant.showSettings(this, () -> client = agentClient());
            return;
        }
        String previous = lastUserTask;
        String step = lastStep;
        StringBuilder task = new StringBuilder(message);
        task.append("\n\n(The user sent this message while you were working");
        if (previous != null && !previous.isEmpty()) {
            task.append(" on: \"").append(previous.length() > 300 ? previous.substring(0, 300) + "…" : previous).append('"');
        }
        task.append(", so you were stopped. Everything you did is in the messages above");
        if (step != null && !step.isEmpty()) {
            String first = step.trim();
            if (first.length() > 400) first = first.substring(0, 400) + "…";
            task.append("; your last step was this command (it may have been cut off when you were stopped):\n")
                    .append(first).append('\n');
        } else {
            task.append(". ");
        }
        task.append("The workspace still has all your edits. Continue from exactly where you stopped, taking this message ")
                .append("into account; if it changes what the user wants, follow it.)");
        continueWorkspace = workspace != null && preparedMode == mode;
        String t = task.toString();
        boolean autoRun = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("auto_run", lastAutoRun);
        startAgent(buildMode ? buildTask(t) : t, autoRun, null);
        lastUserTask = previous + "\n" + message;
    }

    /** A new task from the message bar (with the AI Agent settings). */
    private void startNewTask(String text) {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean build = prefs.getBoolean("build_loop_" + scId, false);
        if (text.isEmpty() && !build && attachments.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.ai_prompt_empty));
            input.requestFocus();
            return;
        }
        mode = prefs.getBoolean("gradle_" + scId, false) ? AgentWorkspace.Mode.GRADLE : AgentWorkspace.Mode.SKETCHWARE;
        if (mode == AgentWorkspace.Mode.GRADLE && !AgentWorkspace.gradleProjectExists(scId)) {
            SketchwareUtil.toast(getString(R.string.ai_agent_mode_gradle_missing));
            showAgentSettings();
            return;
        }
        if (prefs.getBoolean("engine_opencode", false)) {
            if (!AgentShell.isUbuntuInstalled(this) || !OpencodeAgent.isInstalled(this)) {
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.ai_agent_engine_opencode)
                        .setMessage(AgentShell.isUbuntuInstalled(this) ? R.string.ai_opencode_not_installed : R.string.ai_opencode_no_ubuntu)
                        .setPositiveButton(R.string.ai_opencode_install, (d, w) -> installOpencode())
                        .setNeutralButton(R.string.ai_agent_settings_title, (d, w) -> showAgentSettings())
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return;
            }
        } else if (client == null) {
            AiAssistant.showSettings(this, () -> client = agentClient());
            return;
        }
        prefs.edit().putString("last_task", text).apply();
        boolean pictures = !attachments.isEmpty();
        queuedImages.clear(); // pictures of an earlier message the AI never got (stopped, opencode) aren't sent now
        String task = takeAttachments(text);
        input.setText("");
        if (!text.isEmpty() || pictures) addUserBubble(text);
        buildMode = build;
        boolean autoRun = prefs.getBoolean("auto_run", true);
        if (build) {
            startAgent(buildTask(task), autoRun, getString(R.string.ai_build_started));
        } else {
            startAgent(task, autoRun, null);
        }
        lastUserTask = text.isEmpty() ? task : text;
    }

    /** "New task": the message bar. */
    private void focusInput() {
        actionsRow.setVisibility(View.GONE);
        if (input != null) {
            input.requestFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, 0);
        }
        scrollDown();
    }

    private void updateSendButton() {
        if (sendButton == null) return;
        boolean empty = (input.getText() == null || input.getText().toString().trim().isEmpty()) && attachments.isEmpty();
        boolean stop = running && empty && !waitingReply;
        sendButton.setImageResource(stop ? R.drawable.ic_mtrl_stop : R.drawable.ic_mtrl_send);
        sendButton.setContentDescription(getString(stop ? R.string.ai_agent_stop : R.string.ai_explain_send));
        input.setHint(waitingReply ? R.string.ai_agent_reply_hint
                : running ? R.string.ai_agent_message_running_hint : R.string.ai_agent_message_hint);
    }

    /** Installs opencode in the Ubuntu of Terminal Android (visibly, in a terminal session). */
    private void installOpencode() {
        if (!AgentShell.isUbuntuInstalled(this)) {
            SketchwareUtil.toast(getString(R.string.ai_opencode_no_ubuntu));
            startActivity(new Intent(this, com.example.ubuntuterminal.MainActivity.class));
            return;
        }
        try {
            pro.sketchware.gradle.TerminalBuild.launch(this, OpencodeAgent.installCommand(this));
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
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
            // Sketchware Arena: no saved error: build once to get it, AI Fix goes on with the new log
            SketchwareUtil.toast(getString(R.string.ai_fix_no_log_building));
            finishedOk = true;
            setResult(RESULT_OK, new Intent().putExtra(RESULT_REBUILD, true));
            finish();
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
        appendErrors(sb, log);
        sb.append("\nBuild log:\n```\n").append(errorPart(log)).append("\n```\n");
        return sb.toString();
    }

    /**
     * Sketchware Arena: the part of the log with the errors. Only the end used to be sent: with long Gradle / R8
     * logs the actual compiler errors (often at the start) never reached the AI.
     */
    static String errorPart(String log) {
        if (log.length() <= 9000) return log;
        String[] lines = log.split("\n");
        StringBuilder errors = new StringBuilder();
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "(?i)(error|exception|failed|cannot find symbol|unresolved|not found|e: |\\.java:\\d+|\\.kt:\\d+|\\.xml:\\d+|caused by|what went wrong)");
        for (int i = 0; i < lines.length && errors.length() < 7000; i++) {
            if (p.matcher(lines[i]).find()) {
                for (int j = Math.max(0, i - 1); j <= Math.min(lines.length - 1, i + 3); j++) errors.append(lines[j]).append('\n');
                i += 3;
            }
        }
        String tail = log.substring(log.length() - 3500);
        return (errors.length() > 0 ? "[error lines]\n" + errors + "\n[…]\n" : log.substring(0, 2500) + "\n[…]\n")
                + "[end of the log]\n" + tail;
    }

    /** The errors of a build log and where they come from in the project (blocks, events, layouts, files). */
    private void appendErrors(StringBuilder sb, String log) {
        List<BuildErrorParser.BuildError> errors;
        try {
            errors = BuildErrorParser.parse(log);
        } catch (Exception e) {
            return;
        }
        if (!errors.isEmpty()) {
            ErrorLocator locator;
            try {
                locator = new ErrorLocator(scId);
            } catch (Exception e) {
                locator = null;
            }
            sb.append("\nErrors and where they come from in the project:\n");
            int n = 0;
            for (BuildErrorParser.BuildError e : errors) {
                if (n++ >= 25) {
                    sb.append("- … ").append(errors.size() - 25).append(" more\n");
                    break;
                }
                sb.append("- ").append(e.severity == BuildErrorParser.Severity.WARNING ? "warning " : "")
                        .append(e.fileName != null ? e.fileName + (e.line > 0 ? " line " + e.line : "") + ": " : "")
                        .append(e.message.replace("\n", " | ")).append('\n');
                ErrorLocator.Location loc;
                try {
                    loc = locator == null ? null : locator.locate(e);
                } catch (Exception ex) {
                    loc = null;
                }
                if (loc == null) {
                    if (!e.detail.isEmpty()) sb.append("  ").append(e.detail.replace("\n", "\n  ")).append('\n');
                    continue;
                }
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
    }

    // ------------------------------------------------------------------ build loop

    /** True: the loop builds before the AI's first turn (nothing to do yet but to see whether it builds). */
    private volatile boolean buildFirst;

    /** EXTRA_BUILD: starts the loop from the last build log (AI Fix) or with a first build. */
    private void startBuildLoop() {
        if (running) return;
        setupBox.setVisibility(View.GONE);
        status(getString(R.string.ai_fix_reading_errors));
        new Thread(() -> {
            String log = null;
            try {
                log = new CompileErrorSaver(scId).getLogsFromFile();
            } catch (Exception ignored) {
            }
            String l = log;
            String task;
            if (l == null || l.trim().isEmpty()) {
                task = buildTask("");
            } else {
                StringBuilder sb = new StringBuilder();
                sb.append("Make this project build into a working APK. The last build FAILED: find the ROOT CAUSE and fix it in the ")
                        .append("project (keep what the user wanted the app to do), then reply BUILD: <method>. Sketchware builds and ")
                        .append("sends you the result; this repeats until the APK is built.\n");
                appendErrors(sb, l);
                sb.append("\nBuild log (the important part):\n```\n").append(AgentBuilder.importantPart(l, 6000)).append("\n```\n");
                task = sb.toString();
            }
            boolean first = l == null || l.trim().isEmpty();
            main.post(() -> {
                if (isFinishing() || running) return;
                buildMode = true;
                buildFirst = first;
                startAgent(task, true, getString(R.string.ai_build_started));
            });
        }, "ai-build-prepare").start();
    }

    /** The task the AI gets in the build loop ({@code userTask}: what the user typed, may be empty). */
    private String buildTask(String userTask) {
        buildFirst = userTask.isEmpty();
        if (userTask.isEmpty()) {
            return "Make this project build into a working APK. Sketchware builds it first and sends you the result: if it fails, "
                    + "fix the ROOT CAUSE of the errors in the project (keep what the user wanted the app to do), then reply "
                    + "BUILD: <method>. This repeats until the APK is built.";
        }
        return userTask + "\n\nWhen your changes are ready, reply BUILD: <method>: Sketchware builds the APK and sends you the "
                + "result. Fix every build error and BUILD again until the APK is built.";
    }

    // ------------------------------------------------------------------ the agent loop

    private void startAgent(String task, boolean autoRun) {
        if (fixMode) {
            startAgent(task, autoRun, getString(R.string.ai_fix_started));
            return;
        }
        // the task as the user's message in the chat
        addUserBubble(task);
        startAgent(task, autoRun, null);
        lastUserTask = task;
    }

    /** {@code label}: a note in the chat (null: none, the user's message bubble is already there). */
    private void startAgent(String task, boolean autoRun, @Nullable String label) {
        currentTask = task;
        lastStep = null;
        engineOpencode = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("engine_opencode", false)
                && OpencodeAgent.isInstalled(this);
        lastAutoRun = autoRun;
        running = true;
        stopped = false;
        builtApk = null;
        brokenMethods.clear();
        sameMethodFailures = 0;
        retryAnswers.clear();
        actionsRow.setVisibility(View.GONE);
        stopButton.setVisibility(View.VISIBLE);
        progress.setVisibility(View.VISIBLE);
        if (toolbarView != null && !fixMode) {
            toolbarView.setSubtitle(buildMode ? getString(R.string.ai_build_subtitle, scId) : scId);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setupBox.setVisibility(View.GONE);
        if (label != null) addNote(label, false);
        updateSendButton();
        // keeps working when the user leaves the chat (see #intent)
        AgentRunService.update(getApplicationContext(), scId, getString(R.string.ai_agent_preparing));
        new Thread(() -> runAgent(task, autoRun), "ai-agent").start();
    }

    private void runAgent(String task, boolean autoRun) {
        // an interrupted task goes on: same workspace (the edits it made), not prepared again
        boolean continuing = continueWorkspace && workspace != null && preparedMode == mode;
        continueWorkspace = false;
        while (!continuing) {
            try {
                status(getString(R.string.ai_agent_preparing));
                workspace = AgentWorkspace.prepare(getApplicationContext(), scId, mode);
                preparedMode = mode;
                post(() -> addNote(getString(R.string.ai_agent_workspace, workspace.dir.getAbsolutePath(),
                        shell.usesUbuntu() ? "Ubuntu bash" : "Android sh"), false));
                break;
            } catch (Exception e) {
                if (!awaitRetry(getString(R.string.ai_fail_prepare), String.valueOf(e.getMessage()))) {
                    post(() -> {
                        if (stopped) addNote(getString(R.string.ai_agent_stopped), true);
                        finishRun(false);
                    });
                    return;
                }
            }
        }
        if (buildMode) builder = new AgentBuilder(getApplicationContext(), scId, mode, shell);
        prepareDevice();
        if (engineOpencode) {
            String summary = runOpencode(task);
            post(() -> onAgentFinished(summary));
            return;
        }
        String system = systemPrompt();
        List<AiClient.Message> messages = chat != null ? chat.messages : new ArrayList<>();
        if (messages.isEmpty()) {
            addUser(messages, ("Task:\n" + task + "\n\nStart by looking at the workspace (the README is above)."));
        } else if (continuing) {
            addUser(messages, "MESSAGE from the user:\n" + task);
        } else {
            // same chat: the AI keeps everything the user said and what it did before (earlier pictures: only their files)
            dropImages(messages, "(picture no longer attached: see the files named above)", true);
            addUser(messages, "NEW TASK from the user, in the same chat (the messages above are the earlier tasks of this "
                    + "project: what the user asked and what you did, use them):\n" + task + "\n\nThe workspace was prepared again "
                    + "from the current project: your earlier edits are only in it if the user applied them, so look at the files "
                    + "again before editing.");
        }
        saveChat();
        int maxSteps = fixMode ? MAX_STEPS_FIX : MAX_STEPS;
        int nudges = 0;
        String doneSummary = null;
        if (buildMode && buildFirst) {
            // nothing to change yet: build first, the AI only works if there are errors (no tokens spent if it builds)
            buildFirst = false;
            int outcome = runBuild(messages, null);
            saveChat();
            if (outcome == BUILD_OK) doneSummary = getString(R.string.ai_build_ok_first);
        }
        for (int step = 1; doneSummary == null && !stopped; step++) {
            if (!buildMode && step > maxSteps) {
                // the step limit: the user decides whether the agent goes on
                if (!awaitRetry(getString(R.string.ai_fail_steps, maxSteps), getString(R.string.ai_fail_steps_cause))) break;
                maxSteps += fixMode ? MAX_STEPS_FIX : MAX_STEPS;
            }
            int s = step;
            status(buildMode ? getString(R.string.ai_build_thinking, s, buildCount) : getString(R.string.ai_agent_thinking, s, maxSteps));
            AiTurn turn = postAndGet(this::addAiTurn);
            StringBuilder partial = new StringBuilder();
            boolean[] pending = {false};
            String answer;
            attachQueuedImages(messages);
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
                                // the command isn't written in the message: it appears as the terminal below, running
                                String shownText = withoutCommand(text);
                                if (turn != null && !shownText.trim().isEmpty()) turn.setAnswer(AiAssistant.plainText(shownText));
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
                if (!deviceNoImages && hasImage(messages) && isImageRefusal(msg)) {
                    // the model doesn't take images: the same request without them
                    deviceNoImages = true;
                    boolean userPictures = false;
                    for (AiClient.Message m : messages) for (AiClient.Image i : m.images) userPictures |= i.fromUser;
                    dropImages(messages, "(The picture can't be shown: this model doesn't accept images. Pictures the user "
                            + "attached are only available as the files named in the message; device: use sk-device ui.)", true);
                    String model = client.modelId();
                    boolean pictures = userPictures;
                    post(() -> addNote(pictures ? getString(R.string.ai_attach_refused, model)
                            : getString(R.string.ai_agent_device_no_images), true));
                    step--;
                    continue;
                }
                boolean busy = msg != null && (msg.contains("HTTP 429") || msg.contains("HTTP 5"));
                // dropped connection / timeout on the phone's network: try again instead of ending the task
                boolean network = isNetworkError(e);
                if ((busy || network) && ++nudges <= 6) {
                    post(() -> addNote("⚠ " + msg + "\n" + getString(R.string.ai_agent_retrying), true));
                    status(getString(R.string.ai_agent_retrying));
                    sleep(busy ? 8000 : 3000);
                    step--;
                    continue;
                }
                // the run doesn't end: the failure and its cause are shown with a Retry button
                if (!awaitRetry(getString(R.string.ai_fail_request), causeOf(e))) break;
                nudges = 0;
                step--;
                continue;
            }
            String finalAnswer = withoutCommand(answer);
            post(() -> {
                if (turn != null) turn.end(finalAnswer);
            });
            log("AI", answer);
            messages.add(AiClient.Message.assistant(answer));
            saveChat();

            String command = extractCommand(answer);
            if (command != null) lastStep = command;
            if (command != null) {
                if (command.isEmpty()) {
                    addUser(messages, "Your ```bash block was empty. Reply with the commands to run.");
                    continue;
                }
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
                pro.sketchware.deviceagent.DeviceCommands device = deviceCommands;
                List<List<String>> deviceScript = device == null ? null : pro.sketchware.deviceagent.DeviceCommands.parseScript(command);
                if (device != null && deviceScript != null) {
                    // sk-device only: the app runs it itself, screenshots go to the AI as images
                    status(getString(R.string.ai_agent_device_running));
                    TerminalNode deviceTerminal = postAndGet(() -> addTerminal(command));
                    pro.sketchware.deviceagent.DeviceCommands.Output o = device.runAll(deviceScript);
                    if (stopped) break;
                    post(() -> {
                        if (deviceTerminal != null) deviceTerminal.update(tail(o.text, 20000), o.exitCode, false);
                        if (o.image != null) addScreenshot(o.image);
                        scrollDown();
                    });
                    log("$ " + command, o.text + "\n(exit " + o.exitCode + ")");
                    String reply = "Exit code: " + o.exitCode + "\nOutput:\n```\n" + tail(o.text, 9000) + "\n```";
                    if (o.image != null) addImageMessage(messages, reply, o.image);
                    else addUser(messages, reply);
                    saveChat();
                    nudges = 0;
                    continue;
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

            String libraryRequest = workspace.mode == AgentWorkspace.Mode.SKETCHWARE ? lineStarting(answer, "LIBRARY:") : null;
            if (libraryRequest != null) {
                addUser(messages, downloadLibraries(libraryRequest));
                saveChat();
                nudges = 0;
                continue;
            }

            String done = lineStarting(answer, "DONE:");
            String buildRequest = buildMode ? lineStarting(answer, "BUILD:") : null;
            if (done != null || buildRequest != null) {
                String problems = workspace.validate();
                if (problems != null) {
                    post(() -> addNote(getString(R.string.ai_agent_validation_failed) + "\n" + problems, true));
                    addUser(messages, ("Sketchware checked the edited files and found problems. Fix them, then reply "
                            + (buildMode ? "BUILD: <method>" : "DONE:") + " again.\n" + problems));
                    continue;
                }
                if (buildMode) {
                    lastStep = "BUILD: " + (buildRequest == null ? "" : buildRequest) + " (Sketchware was building the APK)";
                    int outcome = runBuild(messages, buildRequest);
                    saveChat();
                    if (outcome == BUILD_OK) {
                        doneSummary = done != null && !done.trim().isEmpty() ? done.trim()
                                : getString(R.string.ai_build_ok, buildCount, currentMethod == null ? "" : currentMethod.id);
                        break;
                    }
                    if (outcome == BUILD_STOPPED) break;
                    nudges = 0;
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
                waitingReply = true;
                post(() -> {
                    updateSendButton();
                    if (input != null) input.requestFocus();
                });
                String reply = take(replies);
                waitingReply = false;
                post(this::updateSendButton);
                if (reply == null || stopped) break;
                // the answer's bubble is added by sendMessage()
                addUser(messages, (reply));
                continue;
            }
            if (++nudges > 3) {
                if (!awaitRetry(getString(R.string.ai_fail_format), getString(R.string.ai_fail_format_cause))) break;
                nudges = 0;
            }
            addUser(messages, buildMode
                    ? "Reply with exactly one ```bash block to run, or a line starting with BUILD: <method> when your changes are ready to build."
                    : "Reply with exactly one ```bash block to run, or a line starting with DONE: when the task is complete.");
        }
        String summary = doneSummary;
        post(() -> onAgentFinished(summary));
    }

    // ------------------------------------------------------------------ opencode engine

    /**
     * The task done by opencode (Terminal Android's Ubuntu) instead of the built-in loop: opencode reads, edits and runs
     * commands by itself; its answers and tool calls are shown in this chat. Sketchware then checks the edited files
     * and, in build mode, builds the APK and sends the errors back to the same opencode session until it builds.
     *
     * @return the summary when the task is done, null if it was stopped / not finished
     */
    @Nullable
    private String runOpencode(String task) {
        List<AiClient.Message> messages = chat != null ? chat.messages : new ArrayList<>();
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        AiClient settings = prefs.getBoolean("opencode_use_ai", true) ? AiAssistant.client(this) : null;
        if (OpencodeAgent.providerId(settings) == null) settings = null; // e.g. Manus: opencode uses its own login
        String model = OpencodeAgent.modelRef(settings, prefs.getString("opencode_model", ""));
        String shownModel = model == null ? getString(R.string.ai_opencode_own_model) : model;
        post(() -> addNote(getString(R.string.ai_opencode_engine_note, shownModel), false));
        AgentChat c = chat;
        String session = c != null ? c.opencodeSession : null;
        if (c != null && session == null && c.opencodeTitle != null) {
            // the last run hung / crashed before opencode said its session: continue that session, not a new chat
            session = OpencodeAgent.findSession(getApplicationContext(), shell, workspace, c.opencodeTitle);
            if (session != null) c.opencodeSession = session;
        }
        if (c != null && session == null && c.opencodeTitle == null) {
            c.opencodeTitle = OpencodeAgent.newSessionTitle(scId, "agent");
        }
        addUser(messages, "NEW TASK (done by the opencode engine):\n" + task);
        saveChat();
        String body = task;
        boolean newTask = true;
        if (buildMode && buildFirst) {
            // nothing changed yet: build first, opencode only works if there are errors
            buildFirst = false;
            int outcome = runBuild(messages, null);
            saveChat();
            if (outcome == BUILD_OK) return getString(R.string.ai_build_ok_first);
            if (outcome == BUILD_STOPPED) return null;
            body = task + "\n\n" + lastUserMessage(messages);
        }
        int round = 0;
        int checks = 0;
        while (!stopped) {
            round++;
            String prompt = opencodePrompt(body, session == null, newTask);
            OpencodeAgent.Result r = runOpencodeOnce(prompt, session, settings, model, round);
            if (stopped) return null;
            if (r.notInstalled) {
                post(() -> addNote(getString(R.string.ai_opencode_not_installed), true));
                return null;
            }
            if (r.sessionMissing && session != null) {
                // the session was deleted (e.g. opencode reinstalled): a new one with the full instructions
                session = null;
                if (c != null) {
                    c.opencodeSession = null;
                    c.opencodeTitle = OpencodeAgent.newSessionTitle(scId, "agent");
                }
                post(() -> addNote(getString(R.string.ai_opencode_session_reset), false));
                continue;
            }
            if (r.sessionId != null) {
                session = r.sessionId;
                if (c != null) c.opencodeSession = session;
            }
            String text = r.text.toString().trim();
            if (!text.isEmpty()) messages.add(AiClient.Message.assistant(text));
            saveChat();
            if (r.exitCode != 0 || r.timedOut || r.networkError || (text.isEmpty() && r.errors.length() > 0)) {
                if (!awaitRetry(getString(R.string.ai_opencode_failed), r.cause())) return null;
                continue; // the same prompt again
            }
            newTask = false;
            String problems = workspace.validate();
            List<String> adopted = workspace.takeAdoptedFiles();
            if (!adopted.isEmpty()) {
                String moved = String.join("\n", adopted);
                post(() -> addNote(getString(R.string.ai_agent_files_adopted) + "\n" + moved, false));
            }
            if (problems != null && ++checks <= 5) {
                post(() -> addNote(getString(R.string.ai_agent_validation_failed) + "\n" + problems, true));
                body = "Sketchware checked the edited files and found problems. Fix them:\n" + problems
                        + (adopted.isEmpty() ? "" : "\nFiles you wrote in the wrong place were moved (write there directly next time):\n"
                        + String.join("\n", adopted) + "\n");
                addUser(messages, body);
                continue;
            }
            String summary = r.lastText.trim().isEmpty() ? getString(R.string.ai_opencode_done) : cut(r.lastText.trim(), 1500);
            if (!buildMode) return summary;
            int outcome = runBuild(messages, null);
            saveChat();
            if (outcome == BUILD_OK) return summary;
            if (outcome == BUILD_STOPPED) return null;
            body = lastUserMessage(messages) + "\n\nFix the root cause in the project files, then finish: Sketchware builds again.";
        }
        return null;
    }

    /** The tasks are written for the built-in loop: opencode just finishes with its summary. */
    private static final String OPENCODE_PROTOCOL_NOTE = "If the task says to reply DONE or BUILD: <method>, don't write that: "
            + "just do the work and finish with your summary, Sketchware then checks (and builds) the project itself.\n";

    private static String lastUserMessage(List<AiClient.Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("user".equals(messages.get(i).role)) return messages.get(i).content;
        }
        return "";
    }

    /** What opencode gets: the instructions of Sketchware (first message of a session) and the task / follow-up. */
    private String opencodePrompt(String body, boolean intro, boolean newTask) {
        String language = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH);
        boolean sketchware = workspace.mode == AgentWorkspace.Mode.SKETCHWARE;
        StringBuilder sb = new StringBuilder();
        if (intro) {
            sb.append("You work for the Sketchware Pro app (an Android app builder) on the user's phone, in Ubuntu (PRoot). ")
                    .append("The working directory is the workspace of the project ").append(scId).append(". ")
                    .append(sketchware ? "Read README.md first: it explains the files and which ones you may edit. " : "")
                    .append("Work only inside the working directory and the folders the README names as editable; never touch ")
                    .append("other files of the phone. Nobody can answer questions while you work: make reasonable assumptions ")
                    .append("instead of asking. Run no interactive programs. Read before you edit and make the smallest correct ")
                    .append("change. When you finish, end with a short summary of what you changed, written in ")
                    .append(language).append(".\n")
                    .append(OPENCODE_PROTOCOL_NOTE);
            if (sketchware) {
                sb.append(AgentWorkspace.SKETCHWARE_EDIT_RULES);
                sb.append("Design requests (look, layout, colors, new buttons/fields, …): edit layouts/<screen>.xml — never create ")
                        .append("or style views from Java code. Logic: write it in blocks/<Activity>.java so it becomes real blocks; ")
                        .append("use addSourceDirectly only for code that has no block equivalent.\n");
            }
            if (buildMode) {
                sb.append("When you finish, Sketchware applies your edits and builds the APK itself; if the build fails you get ")
                        .append("the errors in the next message. Don't build it yourself and never delete the user's features ")
                        .append("just to make the build pass.\n");
            }
            if (!sketchware) sb.append("\nREADME of the workspace:\n").append(workspace.readme()).append('\n');
            String earlier = chat != null ? chat.taskSummary() : "";
            if (!earlier.isEmpty()) sb.append("\nEarlier tasks of this chat:\n").append(earlier);
            String rules = pro.sketchware.ai.AiRules.read(scId);
            if (!rules.trim().isEmpty()) sb.append("\nProject rules from the user (always follow them):\n").append(rules.trim()).append('\n');
            sb.append(devicePrompt(false));
            sb.append("\nTask:\n");
        } else if (newTask) {
            sb.append(sketchware ? "NEW TASK. The workspace was prepared again from the current project: your earlier edits are only "
                    + "in it if the user applied them, so look at the files again before editing (README.md).\n" : "NEW TASK.\n");
            sb.append(OPENCODE_PROTOCOL_NOTE).append('\n');
            sb.append(devicePrompt(false));
        }
        return sb.append(body).toString();
    }

    /** One opencode run, shown live: its texts as AI answers, its tool calls as terminal cards. */
    private OpencodeAgent.Result runOpencodeOnce(String prompt, @Nullable String session, @Nullable AiClient settings,
                                                 @Nullable String model, int round) {
        status(getString(R.string.ai_opencode_running, round));
        log("opencode prompt", prompt);
        OpencodeView view = new OpencodeView(round);
        OpencodeAgent.Result r = OpencodeAgent.runWithReconnect(getApplicationContext(), shell, workspace, prompt, session,
                settings, model, OPENCODE_TIMEOUT, view, () -> stopped, session == null && chat != null ? chat.opencodeTitle : null);
        view.endTurn();
        if (r.version != null) log("opencode", "version " + r.version + ", exit " + r.exitCode);
        String raw = r.raw.toString().trim();
        if (!raw.isEmpty()) log("opencode output", tail(raw, 6000));
        return r;
    }

    /** Puts opencode's events into the chat (called on the shell's reader thread). */
    private final class OpencodeView implements OpencodeAgent.Listener {
        private final int round;
        private final StringBuilder text = new StringBuilder();
        @Nullable
        private AiTurn turn;

        OpencodeView(int round) {
            this.round = round;
        }

        private synchronized AiTurn current() {
            if (turn == null) {
                turn = postAndGet(AiAgentActivity.this::addAiTurn);
                text.setLength(0);
            }
            return turn;
        }

        synchronized void endTurn() {
            AiTurn t = turn;
            String answer = text.toString();
            turn = null;
            text.setLength(0);
            if (t != null) {
                log("opencode", answer);
                post(() -> t.end(answer));
            }
        }

        @Override
        public void onText(String piece) {
            AiTurn t = current();
            String all;
            synchronized (this) {
                if (text.length() > 0) text.append("\n\n");
                text.append(piece);
                all = text.toString();
            }
            if (t != null) post(() -> {
                t.setAnswer(AiAssistant.plainText(all));
                scrollDown();
            });
        }

        @Override
        public void onThinking(String piece) {
            AiTurn t = current();
            if (t != null) t.onThinking(piece);
        }

        @Override
        public void onTool(String label, String output, int exit) {
            endTurn();
            log("$ " + label, output + "\n(exit " + exit + ")");
            post(() -> {
                TerminalNode node = addTerminal(label);
                node.update(output, exit, false);
                scrollDown();
            });
        }

        @Override
        public void onStep(int step) {
            status(getString(R.string.ai_opencode_step, round, step));
        }

        @Override
        public void onError(String message) {
            endTurn();
            post(() -> addNote("⚠ opencode: " + message, true));
        }

        @Override
        public void onSession(String sessionId) {
            AgentChat c = chat;
            if (c != null && !sessionId.equals(c.opencodeSession)) {
                c.opencodeSession = sessionId; // saved now: the app or opencode may be killed before the run ends
                c.save();
            }
        }

        @Override
        public void onReconnect(String cause, int attempt, int max, int waitSec) {
            endTurn();
            post(() -> addNote(getString(R.string.ai_opencode_reconnecting, waitSec, attempt, max), false));
            status(getString(R.string.ai_opencode_reconnecting, waitSec, attempt, max));
        }
    }

    private void onAgentFinished(@Nullable String summary) {
        boolean wasStopped = stopped;
        boolean interrupted = wasStopped && pendingMessage != null;
        AgentChat c = chat;
        if (c != null && !currentTask.isEmpty()) {
            c.addTask(currentTask, summary != null ? summary : interrupted ? "interrupted by a message of the user"
                    : wasStopped ? "stopped by the user" : "not finished");
            if (wasStopped && !interrupted) {
                // the user stopped it: the AI must know when the next task comes
                addUser(c.messages, "(The user stopped this task.)");
            }
        }
        writeLog();
        if (interrupted) {
            // goes on right away with the user's message (finishRun starts it)
            finishRun(false);
            return;
        }
        finishRun(summary != null);
        if (c != null) new Thread(c::save, "ai-agent-save").start();
        if (wasStopped) {
            addNote(getString(R.string.ai_agent_stopped), true);
            if (fixMode) AiFixLoop.stop();
            if (buildMode) showBuildActions(null);
            else showUndoActions();
            return;
        }
        if (buildMode) {
            File apk = builtApk;
            if (summary != null && apk != null) {
                addDone(summary + "\n\n" + getString(R.string.ai_build_apk_ready, apk.getAbsolutePath()));
            } else {
                addNote(getString(R.string.ai_agent_no_done), true);
            }
            showBuildActions(summary != null ? apk : null);
            // Sketchware Arena: try the new APK right away (BlackBox / Cloud Emulator)
            if (summary != null && apk != null && apk.isFile()) {
                if (resumed) showTryApkSheet(apk);
                else pendingTryApk = apk;
            }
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
        again.setOnClickListener(v -> focusInput());
        if (!fixMode) actionsRow.addView(again, 0);
    }

    /** End of the build loop: install the APK, go back to the (reloaded) editor, or a new task. */
    private void showBuildActions(@Nullable File apk) {
        actionsRow.removeAllViews();
        actionsRow.setVisibility(View.VISIBLE);
        MaterialButton again = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        again.setText(R.string.ai_agent_new_task);
        again.setOnClickListener(v -> focusInput());
        actionsRow.addView(again);
        if (appliedSomething) {
            MaterialButton back = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            back.setText(R.string.ai_build_back_to_editor);
            back.setOnClickListener(v -> {
                finishedOk = true;
                leave();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(8));
            actionsRow.addView(back, lp);
        }
        if (apk != null && apk.isFile()) {
            MaterialButton tryIt = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            tryIt.setText(R.string.ai_try_apk);
            tryIt.setIconResource(R.drawable.ic_mtrl_devices);
            tryIt.setOnClickListener(v -> showTryApkSheet(apk));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.setMarginStart(dp(8));
            actionsRow.addView(tryIt, tlp);
            MaterialButton install = new MaterialButton(this);
            install.setText(R.string.ai_build_install);
            install.setOnClickListener(v -> installApk(apk));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(8));
            actionsRow.addView(install, lp);
        }
        showUndoActions();
    }

    private void installApk(File apk) {
        try {
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(getApplicationContext(),
                    getApplicationContext().getPackageName() + ".provider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ build loop: one build

    /**
     * Applies the agent's edits and builds the APK (background thread). Failures that aren't the project's fault
     * switch to another method; when none is left, the failure waits for Retry. Project errors go to the AI.
     *
     * @param requested the text after "BUILD:" (the method the AI chose), or null
     */
    private int runBuild(List<AiClient.Message> messages, @Nullable String requested) {
        AgentBuilder b = builder;
        if (b == null) return BUILD_STOPPED;
        AgentBuilder.Method asked = AgentBuilder.Method.of(requested);
        List<AgentBuilder.Method> methods = usableMethods(b);
        if (asked != null && !methods.contains(asked)) {
            String why = brokenMethods.contains(asked) ? "it failed earlier in this run for reasons outside the project"
                    : b.whyUnavailable(asked);
            AgentBuilder.Method a = asked;
            post(() -> addNote(getString(R.string.ai_build_method_unavailable, a.id, why), true));
            addUser(messages, "(The build method " + asked.id + " can't be used here: " + why + ".)");
            asked = null;
        }
        AgentBuilder.Method method = asked != null ? asked
                : currentMethod != null && methods.contains(currentMethod) ? currentMethod
                : methods.isEmpty() ? null : methods.get(0);
        if (mode == AgentWorkspace.Mode.SKETCHWARE) {
            while (true) {
                try {
                    status(getString(R.string.ai_agent_applying));
                    List<String> changed = workspace.apply(getApplicationContext());
                    appliedSomething = true;
                    if (!changed.isEmpty()) {
                        String list = String.join(", ", changed);
                        post(() -> addNote(getString(R.string.ai_build_applied, list), false));
                    }
                    break;
                } catch (Exception e) {
                    if (!awaitRetry(getString(R.string.ai_fail_apply), String.valueOf(e.getMessage()))) return BUILD_STOPPED;
                }
            }
        }
        while (!stopped) {
            if (method == null) {
                StringBuilder why = new StringBuilder();
                for (AgentBuilder.Method m : AgentBuilder.all()) {
                    why.append("• ").append(m.id).append(": ")
                            .append(brokenMethods.contains(m) ? getString(R.string.ai_build_method_broken) : b.whyUnavailable(m)).append('\n');
                }
                if (!awaitRetry(getString(R.string.ai_fail_no_method), why.toString().trim())) return BUILD_STOPPED;
                brokenMethods.clear();
                methods = usableMethods(b);
                method = methods.isEmpty() ? null : methods.get(0);
                continue;
            }
            if (method != currentMethod) sameMethodFailures = 0;
            currentMethod = method;
            int n = ++buildCount;
            AgentBuilder.Method m = method;
            String title = getString(R.string.ai_build_card, n, m.id);
            status(getString(R.string.ai_build_running, n, m.id));
            TerminalNode node = postAndGet(() -> addTerminal("⚙ " + title));
            StringBuilder shown = new StringBuilder();
            boolean[] pending = {false};
            AgentBuilder.Result r = b.build(m, new AgentBuilder.Listener() {
                @Override
                public void onLine(String line) {
                    synchronized (shown) {
                        shown.append(line).append('\n');
                        if (shown.length() > 20000) shown.delete(0, shown.length() - 20000);
                    }
                    main.post(() -> {
                        if (pending[0]) return;
                        pending[0] = true;
                        main.postDelayed(() -> {
                            pending[0] = false;
                            String out;
                            synchronized (shown) {
                                out = shown.toString();
                            }
                            if (node != null) node.update(out, null, false);
                            scrollDown();
                        }, 150);
                    });
                }

                @Override
                public boolean isCanceled() {
                    return stopped;
                }
            });
            if (stopped) return BUILD_STOPPED;
            String full;
            synchronized (shown) {
                full = shown.toString();
            }
            String out = tail(full.isEmpty() || !r.ok && r.log.length() > full.length() ? r.log : full + "\n" + (r.ok ? r.log : ""), 20000);
            post(() -> {
                if (node != null) node.update(out, r.ok ? 0 : 1, false);
                scrollDown();
            });
            log("build #" + n + " · " + m.id, tail(r.log, 30000));
            if (r.ok) {
                builtApk = r.apk;
                addUser(messages, "Build #" + n + " with " + m.id + " SUCCEEDED: the APK is ready (" + r.apk + ").");
                return BUILD_OK;
            }
            if (r.environment) {
                brokenMethods.add(m);
                String cause = environmentCause(r.log);
                List<AgentBuilder.Method> rest = usableMethods(b);
                if (!rest.isEmpty()) {
                    AgentBuilder.Method next = rest.get(0);
                    post(() -> addFailure(getString(R.string.ai_build_env_failed, n, m.id),
                            cause + "\n" + getString(R.string.ai_build_switching, next.id)));
                    addUser(messages, "(Build #" + n + " with " + m.id + " couldn't run, not because of the project: " + cause
                            + ". Sketchware switched to " + next.id + ".)");
                    method = next;
                    continue;
                }
                if (!awaitRetry(getString(R.string.ai_build_env_failed, n, m.id), cause)) return BUILD_STOPPED;
                brokenMethods.remove(m);
                continue;
            }
            // errors in the project: the AI fixes them and builds again
            sameMethodFailures++;
            String cause = buildCause(r.log);
            post(() -> addFailure(getString(R.string.ai_build_failed, n, m.id), cause + "\n" + getString(R.string.ai_build_fixing)));
            addUser(messages, buildFailureMessage(n, m, r.log, usableMethods(b)));
            return BUILD_FAILED;
        }
        return BUILD_STOPPED;
    }

    private List<AgentBuilder.Method> usableMethods(AgentBuilder b) {
        List<AgentBuilder.Method> out = new ArrayList<>(b.available());
        out.removeAll(brokenMethods);
        return out;
    }

    private String buildFailureMessage(int n, AgentBuilder.Method m, String log, List<AgentBuilder.Method> usable) {
        StringBuilder sb = new StringBuilder();
        sb.append("Build #").append(n).append(" with ").append(m.id).append(" FAILED. Find the ROOT CAUSE and fix it")
                .append(mode == AgentWorkspace.Mode.SKETCHWARE ? " in the project data (blocks, layouts, screens, Java/Resource "
                        + "manager files, libraries): the errors point at the generated code, change what generates it" : "")
                .append(". Keep what the user wanted the app to do. Then reply BUILD: <method> to build again.\n");
        appendErrors(sb, log);
        sb.append("\nBuild log (the important part):\n```\n").append(AgentBuilder.importantPart(log, 7000)).append("\n```\n");
        if (sameMethodFailures >= 3 && usable.size() > 1) {
            sb.append("\nThis method failed ").append(sameMethodFailures).append(" times in a row. If the errors are not in the ")
                    .append("project (toolchain / Gradle / SDK / dependency download problems), switch: methods available: ");
            for (AgentBuilder.Method u : usable) sb.append(u.id).append(' ');
            sb.append('\n');
        }
        return sb.toString();
    }

    /** The first errors of a failed build, for the failure card. */
    private static String buildCause(String log) {
        StringBuilder sb = new StringBuilder();
        try {
            int n = 0;
            List<BuildErrorParser.BuildError> errors = BuildErrorParser.parse(log);
            for (BuildErrorParser.BuildError e : errors) {
                if (e.severity == BuildErrorParser.Severity.WARNING) continue;
                if (n++ >= 3) {
                    sb.append("… +").append(errors.size() - 3).append('\n');
                    break;
                }
                sb.append("• ").append(e.fileName != null ? e.fileName + (e.line > 0 ? ":" + e.line : "") + ": " : "")
                        .append(cut(e.message.replace("\n", " "), 200)).append('\n');
            }
        } catch (Exception ignored) {
        }
        if (sb.length() == 0) {
            String[] lines = log.split("\n");
            List<String> picked = new ArrayList<>();
            for (int i = lines.length - 1; i >= 0 && picked.size() < 3; i--) {
                String l = lines[i].trim();
                String low = l.toLowerCase(Locale.ROOT);
                if (l.isEmpty() || l.length() > 400) continue;
                if (low.contains("error") || low.contains("failed") || low.contains("exception") || l.startsWith("✗")
                        || low.startsWith("e: ") || low.contains("what went wrong")) {
                    picked.add(0, "• " + cut(l, 200));
                }
            }
            if (picked.isEmpty()) picked.add(cut(lastLine(log), 300));
            sb.append(String.join("\n", picked));
        }
        return sb.toString().trim();
    }

    /** Why a build method couldn't run (the script's "✗ …" line, or the last line). */
    private static String environmentCause(String log) {
        String[] lines = log.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim();
            if (l.startsWith("✗")) return cut(l.substring(1).trim(), 400);
        }
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim();
            if (!l.isEmpty()) return cut(l, 400);
        }
        return "?";
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    // ------------------------------------------------------------------ failures: cause + Retry

    /**
     * Background thread: shows what failed, its cause and a Retry button under it, and waits.
     *
     * @return true if the user tapped Retry (the same step runs again), false if they stopped the agent
     */
    private boolean awaitRetry(String what, String cause) {
        if (stopped) return false;
        retryAnswers.clear();
        waitingRetry = true;
        post(() -> addFailure(what, cause));
        status(getString(R.string.ai_fail_waiting));
        Boolean again = take(retryAnswers);
        waitingRetry = false;
        if (Boolean.TRUE.equals(again) && !stopped) {
            post(() -> addNote(getString(R.string.ai_fail_retrying), false));
            return true;
        }
        return false;
    }

    /** A user-readable cause of a failed AI request. */
    private String causeOf(Exception e) {
        String msg = String.valueOf(e.getMessage());
        String cause;
        if (msg.contains("HTTP 401") || msg.contains("HTTP 403")) cause = getString(R.string.ai_fail_cause_auth);
        else if (msg.contains("HTTP 429")) cause = getString(R.string.ai_fail_cause_rate);
        else if (msg.contains("HTTP 5")) cause = getString(R.string.ai_fail_cause_server);
        else if (msg.contains("HTTP 400") || msg.contains("HTTP 404") || msg.contains("HTTP 422")) cause = getString(R.string.ai_fail_cause_request);
        else if (isNetworkError(e)) cause = getString(R.string.ai_fail_cause_network);
        else cause = null;
        return cause == null ? msg : cause + "\n(" + cut(msg, 500) + ")";
    }

    /** The failure card: "❌ what", the cause under it and a Retry button beside it. */
    private void addFailure(String what, String cause) {
        addFailure(what, cause, currentTask, buildMode);
    }

    private void addFailure(String what, String cause, String task, boolean build) {
        record("fail", "what", what, "cause", cause, "task", task, "build", build);
        MaterialCardView card = new MaterialCardView(this);
        card.setCardBackgroundColor(ThemeUtils.getColor(this, R.attr.colorErrorContainer));
        card.setStrokeWidth(0);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(8), dp(8));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("❌ " + what);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTextColor(ThemeUtils.getColor(this, R.attr.colorOnErrorContainer));
        texts.addView(title);
        TextView why = new TextView(this);
        why.setText(getString(R.string.ai_fail_cause, cause));
        why.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        why.setTextIsSelectable(true);
        why.setTextColor(ThemeUtils.getColor(this, R.attr.colorOnErrorContainer));
        why.setPadding(0, dp(4), 0, 0);
        texts.addView(why);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton retry = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        retry.setText(R.string.ai_fail_retry);
        retry.setOnClickListener(v -> onRetryClicked(task, build));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMarginStart(dp(8));
        row.addView(retry, rlp);
        card.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        transcript.addView(card, lp);
        if (!restoring) {
            log("FAILED", what + "\n" + cause);
            scrollDown();
        }
    }

    /**
     * Retry: the paused run goes on with the step that failed. When no run is waiting (it ended, or the chat was
     * reopened), the same task starts again.
     */
    private void onRetryClicked(@Nullable String task, boolean build) {
        if (waitingRetry) {
            retryAnswers.offer(true);
            return;
        }
        if (running) {
            SketchwareUtil.toast(getString(R.string.ai_fail_busy));
            return;
        }
        if (client == null) {
            AiAssistant.showSettings(this, () -> client = agentClient());
            return;
        }
        String t = task == null || task.isEmpty() ? currentTask : task;
        if (t == null || t.isEmpty()) {
            focusInput();
            return;
        }
        setupBox.setVisibility(View.GONE);
        buildMode = build && !fixMode;
        buildFirst = false;
        startAgent(t + (chat != null && !chat.isEmpty() ? "\n\n(Retry: the previous attempt of this task stopped because of a failure;"
                + " continue from where it stopped.)" : ""), lastAutoRun, getString(R.string.ai_fail_retrying));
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
                    deliverResult(data);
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
        waitingReply = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        AgentRunService.finished(getApplicationContext(), scId);
        String message = pendingMessage;
        pendingMessage = null;
        if (message != null) {
            // the user sent a message while it worked: go on from where it stopped, with the message
            main.post(() -> continueAfterInterrupt(message));
            return;
        }
        status(getString(ok ? R.string.ai_agent_finished : R.string.ai_agent_ended));
        updateSendButton();
        releaseDevice();
    }

    /**
     * The task is over: if the AI used the test device, the app under test is closed (BlackBox / this phone) and the
     * chat comes back to the front, so the user sees the result instead of the app left open.
     */
    private void releaseDevice() {
        pro.sketchware.deviceagent.DeviceCommands commands = deviceCommands;
        if (commands == null || !commands.wasUsed()) {
            pro.sketchware.deviceagent.PhoneStopOverlay.hide();
            return;
        }
        pro.sketchware.deviceagent.AgentDevice device = commands.device();
        new Thread(() -> {
            if (device instanceof pro.sketchware.deviceagent.BlackBoxAgentDevice bb) bb.setBackground(false);
            pro.sketchware.deviceagent.DeviceTargets.closeApp(device);
            post(() -> {
                bringChatToFront();
                // after: while it's shown, Android lets Sketchware come back over another app (this phone)
                main.postDelayed(pro.sketchware.deviceagent.PhoneStopOverlay::hide, 600);
            });
        }, "ai-agent-close-app").start();
    }

    private boolean backgroundNoted;

    /**
     * The user came back to the chat while the AI tests the app in the emulator: the test goes on behind the chat
     * (BlackBox: the app runs hidden and the AI keeps using it; the cloud emulator works remotely anyway). Not on
     * this phone: there the AI uses the real screen, which the chat now covers.
     */
    private void continueTestInBackground() {
        pro.sketchware.deviceagent.DeviceCommands commands = deviceCommands;
        if (!running || commands == null || !commands.wasUsed()) return;
        pro.sketchware.deviceagent.AgentDevice device = commands.device();
        if (device instanceof pro.sketchware.deviceagent.BlackBoxAgentDevice bb) {
            new Thread(() -> bb.setBackground(true), "ai-agent-bg-test").start();
        } else if (!(device instanceof pro.sketchware.deviceagent.CloudAgentDevice)) {
            return;
        }
        if (!backgroundNoted) {
            backgroundNoted = true;
            addNote(getString(R.string.ai_agent_device_background), false);
        }
    }

    private int bubbleMaxWidth() {
        return (int) (getResources().getDisplayMetrics().widthPixels * 0.80f);
    }

    private void bringChatToFront() {
        if (resumed || isFinishing() || isDestroyed()) return;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) return;
            for (android.app.ActivityManager.AppTask task : am.getAppTasks()) {
                android.app.ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                if (info != null && info.taskId == getTaskId()) {
                    task.moveToFront();
                    return;
                }
            }
        } catch (Throwable ignored) {
            // Android may refuse it while another app is on screen: the notification still says it's done
        }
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
        retryAnswers.offer(false);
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
                + (workspace.mode == AgentWorkspace.Mode.SKETCHWARE
                ? "4) or, when the code needs a Maven/Gradle library the project doesn't have (errors like `package okhttp3 does not "
                + "exist` / `cannot find symbol` for a library class), a line `LIBRARY: group:artifact:version` (several "
                + "separated by spaces, no code block): Sketchware downloads them with their dependencies and enables them as "
                + "local libraries of the project, then sends you the result. Never add Gradle dependency lines for that.\n" : "")
                + "\nYou can't run anything yourself and you have no access to the phone: only the app can, by running your "
                + "```bash block on the phone and sending you its output in the next message. Never run the commands in another "
                + "environment and never say that these paths don't exist: write the command block and wait for its output.\n"
                + "\nRules: work only inside the working directory and the folders the README names as editable; never touch other files "
                + "of the phone. No interactive programs (no nano/vim/less; use -y). Keep outputs short (grep -n, head, sed -n 'a,bp', wc). "
                + "Read before you edit, make the smallest correct change that fixes the root cause, then check your edit "
                + "(grep / sed -n) before DONE. Write explanations in " + language + ".\n"
                + (workspace.mode == AgentWorkspace.Mode.SKETCHWARE
                ? "Design requests (look, layout, colors, new buttons/fields, …): edit layouts/<screen>.xml — NEVER create or style views "
                + "from Java code (no new LinearLayout(this), addView, setBackground… in addSourceDirectly or the Java manager). Change the "
                + "existing views of the layout before adding new ones. Logic: write it in blocks/<Activity>.java so it becomes real "
                + "blocks; use addSourceDirectly only for code that has no block equivalent.\n" : "")
                + buildPrompt()
                + devicePrompt(true)
                + "\n"
                + "README of the workspace:\n" + workspace.readme();
    }

    // ------------------------------------------------------------------ test device (sk-device)

    /** Finds where the project's app runs now (cloud emulator…) so the AI can use it during this task. */
    private void prepareDevice() {
        deviceCommands = null;
        Context app = getApplicationContext();
        pro.sketchware.deviceagent.AgentDevice device = scId == null ? null : pro.sketchware.deviceagent.DeviceTargets.find(app, scId);
        if (device == null) {
            pro.sketchware.deviceagent.DeviceBridge.stop();
            return;
        }
        pro.sketchware.deviceagent.DeviceCommands commands = new pro.sketchware.deviceagent.DeviceCommands(device, () -> {
            File built = builtApk;
            return built != null && built.isFile() ? built : pro.sketchware.deviceagent.DeviceTargets.latestApk(app, scId);
        });
        deviceCommands = commands;
        // a real command in Ubuntu too (opencode, scripts that mix it with other commands)
        backgroundNoted = false;
        if (shell.usesUbuntu()) pro.sketchware.deviceagent.DeviceBridge.start(app, commands);
        post(() -> addNote(getString(R.string.ai_agent_device, device.label(), device.packageName()), false));
        if (device instanceof pro.sketchware.deviceagent.PhoneAgentDevice) {
            // the AI controls the real phone: a floating Stop button over every app
            if (pro.sketchware.deviceagent.PhoneStopOverlay.canShow(app)) {
                pro.sketchware.deviceagent.PhoneStopOverlay.show(app, getString(R.string.ai_agent_phone_stop), () -> post(() -> {
                    if (running) {
                        stopAgent();
                        SketchwareUtil.toast(getString(R.string.ai_agent_stopped));
                    }
                }));
            } else {
                post(() -> addNote(getString(R.string.ai_agent_phone_no_overlay), false));
            }
        }
    }

    /** The sk-device instructions, when a test device is available. */
    private String devicePrompt(boolean builtIn) {
        pro.sketchware.deviceagent.DeviceCommands commands = deviceCommands;
        if (commands == null) return "";
        pro.sketchware.deviceagent.AgentDevice device = commands.device();
        String help = pro.sketchware.deviceagent.DeviceCommands.help(device.label(), device.packageName());
        if (!builtIn) {
            help = help.substring(0, help.lastIndexOf(" Put only sk-device lines")) + " Run it with your shell tool; "
                    + "`sk-device screenshot` saves the screen as a PNG and prints its path: read that file to see it.\n";
        }
        return "\n" + help + "Use the device when the task is about how the app behaves or looks, and to check a fix of a "
                + "crash or bug. It shows the last INSTALLED build: your edits only reach it after a build and `sk-device install`.\n";
    }

    /** A user message with a screenshot; earlier screenshots are dropped (each one costs many tokens). */
    private void addImageMessage(List<AiClient.Message> messages, String text, byte[] image) {
        dropImages(messages, "(screenshot no longer attached)", false);
        if (deviceNoImages) {
            addUser(messages, text + "\n(The screenshot can't be shown: this model doesn't accept images. Use sk-device ui.)");
            return;
        }
        String base64 = pro.sketchware.deviceagent.DeviceImages.jpegBase64(image, 1100);
        int last = messages.size() - 1;
        if (last >= 0 && "user".equals(messages.get(last).role)) {
            messages.set(last, messages.get(last).withContent(messages.get(last).content + "\n\n" + text)
                    .plusImages(java.util.Collections.singletonList(new AiClient.Image("image/jpeg", base64, false))));
        } else {
            messages.add(AiClient.Message.userWithImage(text, "image/jpeg", base64));
        }
    }

    private static boolean hasImage(List<AiClient.Message> messages) {
        for (AiClient.Message m : messages) if (m.hasImage()) return true;
        return false;
    }

    /** Removes the device screenshots, and also the user's pictures when {@code userPictures}. */
    private static void dropImages(List<AiClient.Message> messages, String note, boolean userPictures) {
        for (int i = 0; i < messages.size(); i++) {
            AiClient.Message m = messages.get(i);
            if (!m.hasImage()) continue;
            List<AiClient.Image> kept = new ArrayList<>();
            for (AiClient.Image image : m.images) if (image.fromUser && !userPictures) kept.add(image);
            if (kept.size() == m.images.size()) continue;
            messages.set(i, new AiClient.Message(m.role, m.content + "\n" + note, kept));
        }
    }

    private static boolean isImageRefusal(@Nullable String message) {
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return m.contains("image") || m.contains("vision") || m.contains("multimodal") || m.contains("multi-modal")
                || m.contains("image_url") || m.contains("inline_data");
    }

    /** What the AI saw: a small copy of the screenshot in the transcript (not saved with the chat). */
    private void addScreenshot(byte[] image) {
        android.graphics.Bitmap bitmap = pro.sketchware.deviceagent.DeviceImages.scaled(image, 720);
        if (bitmap == null) return;
        android.widget.ImageView view = new android.widget.ImageView(this);
        view.setImageBitmap(bitmap);
        view.setAdjustViewBounds(true);
        view.setMaxHeight(dp(320));
        view.setContentDescription(getString(R.string.ai_agent_device_screenshot));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        transcript.addView(view, lp);
    }

    /** The build loop's part of the system prompt: how to ask for a build, and the methods on this phone. */
    private String buildPrompt() {
        AgentBuilder b = builder;
        if (!buildMode || b == null) return "";
        StringBuilder sb = new StringBuilder("\nBUILD MODE: the goal is an APK that builds. When your changes are ready, reply with a line ")
                .append("`BUILD: <method>` (no code block in that reply) instead of DONE. Sketchware applies your edits, builds the APK ")
                .append("and sends you the result. If it fails you get the errors: fix the root cause and reply BUILD again. This ")
                .append("repeats without a limit until the APK is built (DONE: works like BUILD with the last method). Pick the method ")
                .append("yourself; if a method fails for reasons outside the project (toolchain, SDK or dependency downloads, network) ")
                .append("switch to another one. Never delete the user's features just to make the build pass.\nMethods on this phone:\n");
        List<AgentBuilder.Method> available = b.available();
        for (AgentBuilder.Method m : AgentBuilder.all()) {
            sb.append("- ").append(m.id).append(": ");
            switch (m) {
                case BUILTIN -> sb.append("Sketchware's own fast build (aapt2, Java compiler, d8); its errors map to the blocks");
                case TERMINAL -> sb.append(b.isFlutter() ? "flutter build apk -v in the Ubuntu terminal of the phone"
                        : "real Gradle (assembleDebug --info --stacktrace) in the Ubuntu terminal of the phone; slow the first time");
                case GITHUB -> sb.append("GitHub Actions on GitHub's servers (needs internet, takes a few minutes)");
            }
            sb.append(available.contains(m) ? "" : " — NOT AVAILABLE: " + b.whyUnavailable(m)).append('\n');
        }
        if (b.isFlutter()) {
            sb.append("This is a FLUTTER project: Sketchware converts the screens, blocks and layouts to Dart (lib/main.dart) and ")
                    .append("pubspec.yaml. Errors point at the generated Dart: fix the project data that generates it.\n");
        }
        return sb.toString();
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
            messages.set(last, messages.get(last).withContent(messages.get(last).content + "\n\n" + text));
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
        out.set(0, out.get(0).withContent("(Older messages of this chat were left out to save space."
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
                    case "ai" -> addAiTurn().restore(e.optString("think"), e.optInt("secs"), e.optString("text"), e.optLong("time"));
                    case "user" -> {
                        List<File> images = new ArrayList<>();
                        org.json.JSONArray paths = e.optJSONArray("images");
                        if (paths != null) for (int i = 0; i < paths.length(); i++) images.add(new File(paths.optString(i)));
                        addUserBubble(e.optString("text"), e.optLong("time"), images);
                    }
                    case "term" -> addTerminal(e.optString("cmd")).update(e.optString("out"),
                            e.has("exit") ? e.optInt("exit") : -1, e.optBoolean("timeout"));
                    case "done" -> addDone(e.optString("text"));
                    case "fail" -> addFailure(e.optString("what"), e.optString("cause"), e.optString("task"), e.optBoolean("build"));
                    default -> {
                    }
                }
            }
            addNote(getString(R.string.ai_agent_chat_restored), false);
            setupBox.setVisibility(View.GONE);
        } finally {
            restoring = false;
        }
        scrollDown();
    }

    /** Tells the AI that a failed command is normal and how to go on (it used to give up after e.g. a missing folder). */
    /**
     * "LIBRARY: group:artifact:version …": downloads the Maven libraries (with their dependencies, from Maven Central,
     * Google, JitPack, … like the Library Manager) and enables them as local libraries of the project. Libraries
     * downloaded before aren't downloaded again. Returns the report for the AI.
     */
    private String downloadLibraries(String request) {
        String firstLine = request.split("\n", 2)[0];
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.+\\-]+)").matcher(firstLine);
        List<dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader.Coordinate> coordinates = new ArrayList<>();
        while (m.find()) {
            coordinates.add(new dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader.Coordinate(m.group(1), m.group(2), m.group(3)));
        }
        if (coordinates.isEmpty()) {
            return "LIBRARY: needs Maven coordinates on the same line, e.g. LIBRARY: com.squareup.okhttp3:okhttp:4.12.0 "
                    + "(several separated by spaces).";
        }
        status(getString(R.string.ai_agent_downloading_libraries, coordinates.size()));
        post(() -> addNote("📦 " + firstLine.trim(), false));
        StringBuilder report = new StringBuilder();
        int added;
        try {
            added = dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader.downloadAndEnable(scId, coordinates, line -> {
                synchronized (report) {
                    report.append(line).append('\n');
                }
            });
        } catch (Throwable t) {
            report.append("! ").append(t).append('\n');
            added = 0;
        }
        String text = report.toString();
        log("LIBRARY: " + firstLine.trim(), text);
        boolean failed = text.contains("! ");
        int finalAdded = added;
        post(() -> addNote(getString(failed ? R.string.ai_agent_libraries_failed : R.string.ai_agent_libraries_done, finalAdded), failed));
        return "Library download result (" + added + " local libraries newly enabled in the project; libraries that were "
                + "already downloaded aren't downloaded again):\n```\n" + tail(text, 5000) + "\n```\n"
                + (failed ? "Some downloads failed. If the library or version wasn't found, check the coordinate (group, "
                + "artifact, an existing version — e.g. a newer or older release) and send LIBRARY: again, or solve it "
                + "without the library. Don't retry the same coordinate unchanged." : "The libraries are part of the "
                + "project now (Library Manager > Local libraries): you can use their classes (add the imports).");
    }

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
                out.add(m.withContent(c.substring(0, 600) + "\n…(shortened)…\n" + c.substring(c.length() - 900)));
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
        final TextView time = new TextView(AiAgentActivity.this);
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

            bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            bubble.setMaxWidth(bubbleMaxWidth());
            bubble.setTextIsSelectable(true);
            bubble.setTextColor(bubbleTextColor());
            styleBubble(bubbleCard, aiBubbleColor(), false);
            LinearLayout inner = new LinearLayout(AiAgentActivity.this);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setPadding(dp(10), dp(6), dp(10), dp(4));
            // explicit WRAP_CONTENT: a vertical LinearLayout defaults to MATCH_PARENT, which inside the wrap_content
            // bubble collapses the text to the width of the time label (one word per line)
            inner.addView(bubble, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            time.setTextColor(bubbleTimeColor());
            time.setText(timeText(System.currentTimeMillis()));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.gravity = Gravity.END;
            inner.addView(time, tlp);
            bubbleCard.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            bubbleCard.setVisibility(View.GONE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            lp.gravity = Gravity.START;
            lp.setMarginEnd(dp(48));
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
                        "think", thought.length() > 6000 ? thought.substring(0, 6000) + "…" : thought, "secs", thoughtSecs,
                        "time", System.currentTimeMillis());
                time.setText(timeText(System.currentTimeMillis()));
            }
            if (!empty) setAnswer(AiAssistant.plainText(answer));
            else {
                startAnswer();
                if (bubble.getText().length() == 0) bubbleCard.setVisibility(View.GONE);
            }
            ended = true;
        }

        /** A saved answer (the chat was opened again). */
        void restore(String thought, int secs, String answer, long at) {
            ended = true;
            if (at > 0) time.setText(timeText(at));
            else time.setVisibility(View.GONE);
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
            node.title.setText(first.startsWith("⚙") ? first : "$ " + first);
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
        sb.append(command.startsWith("⚙") ? "" : "$ ").append(command);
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
        TextView view = pill(text, error);
        view.setTextIsSelectable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        transcript.addView(view, lp);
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

    /**
     * To the end of the chat. Not fullScroll(): it also moves the focus to the last focusable view, and the chat's
     * selectable messages are focusable, so it took the focus from the message field while the user was typing
     * (the keyboard stayed, the letters went nowhere) as soon as the chat wasn't empty.
     */
    private void scrollDown() {
        scroll.post(() -> {
            View child = scroll.getChildAt(0);
            if (child == null) return;
            int bottom = child.getBottom() + scroll.getPaddingBottom() - scroll.getHeight();
            if (bottom > scroll.getScrollY()) scroll.smoothScrollTo(0, bottom);
        });
    }

    // ------------------------------------------------------------------ WhatsApp-like chat

    private static final int WA_GREEN = 0xFF00A884;

    private boolean darkChat() {
        return androidx.core.graphics.ColorUtils.calculateLuminance(ThemeUtils.getColor(this, R.attr.colorSurface)) < 0.4;
    }

    private int chatBackground() {
        return darkChat() ? 0xFF0B141A : 0xFFEFEAE2;
    }

    private int aiBubbleColor() {
        return darkChat() ? 0xFF202C33 : 0xFFFFFFFF;
    }

    private int userBubbleColor() {
        return darkChat() ? 0xFF005C4B : 0xFFD9FDD3;
    }

    private int bubbleTextColor() {
        return darkChat() ? 0xFFE9EDEF : 0xFF111B21;
    }

    private int bubbleTimeColor() {
        return darkChat() ? 0x99E9EDEF : 0xFF667781;
    }

    private String timeText(long at) {
        return android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(at));
    }

    /** Bubble corners: rounded, with the small "tail" corner on the sender's side. */
    private void styleBubble(MaterialCardView card, int color, boolean mine) {
        card.setCardBackgroundColor(color);
        card.setStrokeWidth(0);
        card.setCardElevation(dp(1));
        float r = dp(12), tail = dp(3);
        card.setShapeAppearanceModel(card.getShapeAppearanceModel().toBuilder()
                .setTopLeftCornerSize(mine ? r : tail)
                .setTopRightCornerSize(mine ? tail : r)
                .setBottomLeftCornerSize(r)
                .setBottomRightCornerSize(r)
                .build());
    }

    /** Centred info "pill" (like WhatsApp's system messages). */
    private TextView pill(String text, boolean error) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        view.setGravity(Gravity.CENTER);
        view.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.88f));
        view.setPadding(dp(12), dp(6), dp(12), dp(6));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(10));
        if (error) {
            bg.setColor(ThemeUtils.getColor(this, R.attr.colorErrorContainer));
            view.setTextColor(ThemeUtils.getColor(this, R.attr.colorOnErrorContainer));
        } else {
            bg.setColor(darkChat() ? 0xFF182229 : 0xFFFFF5C4);
            view.setTextColor(darkChat() ? 0xFF8696A0 : 0xFF54656F);
        }
        view.setBackground(bg);
        view.setElevation(dp(1));
        return view;
    }

    private void addUserBubble(String text) {
        List<File> images = bubbleImages;
        bubbleImages = new ArrayList<>();
        addUserBubble(text, System.currentTimeMillis(), images);
    }

    private void addUserBubble(String text, long at) {
        addUserBubble(text, at, java.util.Collections.emptyList());
    }

    /** The user's message: green bubble on the right with its pictures, the time and ✓✓. */
    private void addUserBubble(String text, long at, List<File> images) {
        if (!restoring) {
            org.json.JSONArray paths = new org.json.JSONArray();
            for (File f : images) paths.put(f.getAbsolutePath());
            if (paths.length() > 0) record("user", "text", text, "time", at, "images", paths);
            else record("user", "text", text, "time", at);
        }
        MaterialCardView card = new MaterialCardView(this);
        styleBubble(card, userBubbleColor(), true);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(images.isEmpty() ? 10 : 4), dp(images.isEmpty() ? 6 : 4), dp(images.isEmpty() ? 10 : 4), dp(4));
        if (!images.isEmpty()) {
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.gravity = Gravity.END;
            inner.addView(AgentAttachments.thumbnails(this, images), ilp);
        }
        TextView body = new TextView(this);
        String shown = text.length() > 4000 ? text.substring(0, 4000) + "…" : text;
        body.setText(shown);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        body.setTextColor(bubbleTextColor());
        body.setTextIsSelectable(true);
        if (!images.isEmpty()) body.setPadding(dp(6), dp(2), dp(6), 0);
        body.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        inner.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView time = new TextView(this);
        SpannableStringBuilder t = new SpannableStringBuilder(at > 0 ? timeText(at) + "  " : "");
        int s = t.length();
        t.append("✓✓");
        t.setSpan(new ForegroundColorSpan(0xFF53BDEB), s, t.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        time.setText(t);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        time.setTextColor(bubbleTimeColor());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.END;
        inner.addView(time, tlp);
        card.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        lp.gravity = Gravity.END;
        lp.setMarginStart(dp(48));
        transcript.addView(card, lp);
        setupBox.setVisibility(View.GONE);
        if (!restoring) {
            log("USER", text + (images.isEmpty() ? "" : "  [" + images.size() + " picture(s)]"));
            scrollDown();
        }
    }

    // ------------------------------------------------------------------ try the built APK

    /** After the build loop made an APK: try it in BlackBox (on this phone) or the Cloud Emulator (GitHub Actions). */
    private void showTryApkSheet(File apk) {
        if (isFinishing() || isDestroyed() || !apk.isFile()) return;
        String pkg = null;
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            if (info != null) pkg = info.packageName;
        } catch (Throwable ignored) {
        }
        String packageName = pkg;
        boolean cloudSession = pro.sketchware.activities.github.CloudEmulatorActivity.runningSession(packageName) != null;
        new pro.sketchware.utility.OptionsBottomSheet(this)
                .setTitle(getString(R.string.ai_try_apk_title))
                .setSubtitle(apk.getName() + (packageName != null ? " · " + packageName : ""))
                .addOption(R.drawable.ic_mtrl_android, getString(R.string.ai_try_blackbox), getString(R.string.ai_try_blackbox_desc), () -> {
                    if (!pro.sketchware.blackbox.EmbeddedBlackBox.checkAllFilesAccess(this)) return;
                    pro.sketchware.blackbox.EmbeddedBlackBox.runApk(this, apk);
                })
                .addOption(R.drawable.ic_mtrl_cloud_upload, getString(R.string.ai_try_cloud),
                        getString(cloudSession ? R.string.ai_try_cloud_session_desc : R.string.ai_try_cloud_desc), () -> {
                            if (pro.sketchware.activities.github.CloudEmulatorActivity.runningSession(packageName) != null) {
                                pro.sketchware.activities.github.CloudEmulatorActivity.openInSession(this, apk, packageName);
                            } else {
                                String name = scId;
                                try {
                                    java.util.HashMap<String, Object> info = a.a.a.lC.b(scId);
                                    Object n = info == null ? null : info.get("my_ws_name");
                                    if (n != null) name = n.toString();
                                } catch (Exception ignored) {
                                }
                                pro.sketchware.activities.github.CloudEmulatorActivity.launch(this, scId, name, apk, null, packageName);
                            }
                        })
                .addOption(R.drawable.ic_mtrl_download, getString(R.string.ai_build_install), getString(R.string.ai_try_install_desc),
                        () -> installApk(apk))
                .show();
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
        post(() -> {
            statusText.setText(text);
            if (running) AgentRunService.status(getApplicationContext(), scId, text);
        });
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

    // ------------------------------------------------------------------ the command of a reply

    /** Fence languages that are shell commands (an empty language too). */
    private static final java.util.Set<String> SHELL_LANGS = new java.util.HashSet<>(java.util.Arrays.asList(
            "", "bash", "sh", "shell", "console", "zsh", "terminal", "shell-session", "shellsession", "cmd", "command"));
    private static final java.util.Set<String> PYTHON_LANGS = new java.util.HashSet<>(java.util.Arrays.asList(
            "python", "python3", "py"));

    /**
     * Finds the command block of a reply: the first fenced block whose language is a shell (or none) or Python,
     * reading the fences line by line so the closing fence of another block (```java … ```) is never taken for an
     * opening one. A block that isn't closed (the reply was cut) runs until the end.
     *
     * @return {start line, end line (exclusive, including the closing fence), 1 = python}, or null
     */
    @Nullable
    static int[] commandBlock(String text) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (!t.startsWith("```") && !t.startsWith("~~~")) {
                // "text ```java" opens a block in the middle of a line: skip to its closing fence
                int count = 0;
                for (int k = t.indexOf("```"); k >= 0; k = t.indexOf("```", k + 3)) count++;
                if (count % 2 == 1) {
                    int j = i + 1;
                    while (j < lines.length && !lines[j].trim().startsWith("```")) j++;
                    i = j;
                }
                continue;
            }
            String fence = t.substring(0, 3);
            String lang = t.substring(3).trim().toLowerCase(Locale.ROOT);
            int close = -1;
            for (int j = i + 1; j < lines.length; j++) {
                String c = lines[j].trim();
                if (c.startsWith(fence) && c.substring(3).trim().isEmpty()) {
                    close = j;
                    break;
                }
            }
            if (lang.contains(" ")) lang = lang.substring(0, lang.indexOf(' '));
            boolean python = PYTHON_LANGS.contains(lang);
            if (SHELL_LANGS.contains(lang) || python) {
                return new int[]{i, close < 0 ? lines.length : close + 1, python ? 1 : 0};
            }
            if (close < 0) return null;
            i = close; // another kind of block (code shown to the user): skip it
        }
        return null;
    }

    /** The commands to run (Python blocks run with python3), or null if the reply has none. */
    @Nullable
    static String extractCommand(String text) {
        if (text == null) return null;
        int[] block = commandBlock(text);
        if (block == null) return null;
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int end = Math.min(block[1], lines.length);
        for (int i = block[0] + 1; i < end; i++) {
            String l = lines[i];
            if (i == end - 1) {
                String c = l.trim();
                if ((c.startsWith("```") || c.startsWith("~~~")) && c.substring(3).trim().isEmpty()) break;
            }
            sb.append(l.replace("\r", "")).append('\n');
        }
        String body = sb.toString().trim();
        if (body.isEmpty()) return "";
        if (block[2] == 1) return "python3 - <<'SKETCHWARE_PY'\n" + body + "\nSKETCHWARE_PY";
        return body;
    }

    /** The reply as shown in the chat: without its command block (the command is shown as the terminal that runs it). */
    static String withoutCommand(String text) {
        if (text == null) return "";
        int[] block = commandBlock(text);
        if (block == null) return text;
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i >= block[0] && i < block[1]) continue;
            sb.append(lines[i]).append('\n');
        }
        return sb.toString().trim();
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
