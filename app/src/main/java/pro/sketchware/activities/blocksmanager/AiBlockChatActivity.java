package pro.sketchware.activities.blocksmanager;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import mod.hey.studios.editor.manage.block.v2.BlockLoader;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.GsonUtils;
import pro.sketchware.utility.PropertiesUtil;

/**
 * Sketchware Arena: the AI Block chat.
 * <p>
 * The user describes a block, the AI writes it; every following message changes the blocks of the chat (the same
 * block is updated, a new one is only made for something new). Every answer is tested in a dummy project
 * ({@link BlockTester}); when it doesn't compile, the errors go back to the AI, which fixes the block (a few
 * times). The generation log of each answer is shown. The blocks are saved in the Block Manager (the folder of the
 * chat) and updated in place, so projects that use them keep working.
 * <p>
 * It also opens for an existing block (modify it, or fix an error the user pastes).
 */
public class AiBlockChatActivity extends BaseAppCompatActivity {

    public static final String EXTRA_BLOCKS_PATH = "blocks_path";
    public static final String EXTRA_FOLDER = "folder";
    public static final String EXTRA_BLOCK_NAME = "block_name";
    public static final String EXTRA_MESSAGE = "message";
    public static final String EXTRA_LANGUAGE = "language";
    /** key of a block in block.json that links it to the chat that made it */
    public static final String KEY_AI_ID = "aiId";
    /** the id of the saved chat a block was made / changed in ({@link BlockChatStore}) */
    public static final String KEY_AI_CHAT = "aiChat";
    /** the saved log of one answer is cut to its end */
    private static final int MAX_SAVED_LOG = 20000;

    private static final String PREFS = "ai_block_chat";
    /** the AI fixes a failing block until it compiles (or the user taps Stop); failed AI calls in a row before giving up */
    /** Longest pause between two AI calls when its answers can't be used (it keeps trying until the user stops it). */
    private static final long MAX_RETRY_PAUSE_MS = 30_000L;

    /** One block of the chat. */
    private static final class ChatBlock {
        final String key;
        HashMap<String, Object> block;
        /** name in block.json when saved (it never changes: projects use the block by its name) */
        @Nullable
        String savedName;
        /** null = not tested, "pending", "ok", "skipped", "errors" */
        @Nullable
        String test;
        String testMessage = "";
        boolean requiresVerifiedRecovery;
        /** folder path the AI asked for ("Network/HTTP"), applied when the block is saved */
        @Nullable
        String folderPath;

        ChatBlock(String key, HashMap<String, Object> block) {
            this.key = key;
            this.block = block;
        }

        String name() {
            return savedName != null ? savedName : String.valueOf(block.get("name"));
        }
    }

    /** A message of the user in the transcript. */
    private static final class UserEntry {
        final String text;

        UserEntry(String text) {
            this.text = text;
        }
    }

    /** The views of one answer of the AI. */
    private final class AnswerView {
        /** the blocks shown as cards in this answer (keys of {@link #blocks}) */
        final List<String> cardKeys = new ArrayList<>();
        final LinearLayout root;
        final TextView reply;
        final TextView logTitle;
        final TextView log;
        final LinearLayout cards;
        final TextView live;
        final StringBuilder logText = new StringBuilder();
        final StringBuilder streamed = new StringBuilder();
        boolean livePending;
        volatile boolean streamEnded;

        AnswerView() {
            root = new LinearLayout(AiBlockChatActivity.this);
            root.setOrientation(LinearLayout.VERTICAL);
            reply = new TextView(AiBlockChatActivity.this);
            reply.setTextIsSelectable(true);
            reply.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            reply.setVisibility(View.GONE);
            root.addView(reply);
            logTitle = new TextView(AiBlockChatActivity.this);
            logTitle.setText(getString(R.string.ai_block_chat_log) + " ▾");
            logTitle.setTypeface(Typeface.DEFAULT_BOLD);
            logTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            logTitle.setPadding(0, dp(6), 0, dp(2));
            logTitle.setAlpha(0.8f);
            root.addView(logTitle);
            log = new TextView(AiBlockChatActivity.this);
            log.setTypeface(Typeface.MONOSPACE);
            log.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            log.setTextIsSelectable(true);
            log.setPadding(dp(10), dp(8), dp(10), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(attr(com.google.android.material.R.attr.colorSurfaceContainerHighest));
            log.setBackground(bg);
            root.addView(log, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            logTitle.setOnClickListener(v -> {
                boolean show = log.getVisibility() != View.VISIBLE;
                log.setVisibility(show ? View.VISIBLE : View.GONE);
                logTitle.setText(getString(R.string.ai_block_chat_log) + (show ? " ▾" : " ▸"));
            });
            live = new TextView(AiBlockChatActivity.this);
            live.setTypeface(Typeface.MONOSPACE);
            live.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            live.setAlpha(0.6f);
            live.setMaxLines(8);
            live.setPadding(dp(10), dp(4), dp(10), 0);
            live.setVisibility(View.GONE);
            root.addView(live);
            cards = new LinearLayout(AiBlockChatActivity.this);
            cards.setOrientation(LinearLayout.VERTICAL);
            root.addView(cards);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(12), dp(6), dp(48), dp(6));
            messages.addView(root, lp);
            transcript.add(this);
        }

        /** Thread-safe. */
        void log(String line) {
            handler.post(() -> {
                if (logText.length() > 0) logText.append('\n');
                logText.append(line);
                log.setText(logText);
                scrollDown();
            });
        }

        /** The answer as it arrives (thread-safe): the last lines, under the log. */
        void stream(String delta) {
            synchronized (streamed) {
                streamed.append(delta);
                if (livePending) return;
                livePending = true;
            }
            handler.postDelayed(() -> {
                String text;
                synchronized (streamed) {
                    livePending = false;
                    int from = Math.max(0, streamed.length() - 600);
                    text = streamed.substring(from);
                }
                if (streamEnded) return;
                live.setVisibility(View.VISIBLE);
                live.setText(getString(R.string.ai_block_chat_log_receiving, streamed.length()) + "\n" + text);
                scrollDown();
            }, 150);
        }

        void endStream() {
            streamEnded = true;
            handler.post(() -> live.setVisibility(View.GONE));
        }

        void collapseLog() {
            log.setVisibility(View.GONE);
            logTitle.setText(getString(R.string.ai_block_chat_log) + " ▸");
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, ChatBlock> blocks = new LinkedHashMap<>();
    /** the conversation for the AI: user messages and short summaries of the answers */
    private final List<AiClient.Message> history = new ArrayList<>();
    /** what the chat shows (user messages and answers), saved with the blocks */
    private final List<Object> transcript = new ArrayList<>();
    private String chatId = newChatId();
    /** the chat was opened from its saved file */
    private boolean restored;

    private String blocksPath;
    private boolean projectExtraction;
    private File projectContextFile;
    private String projectContext;
    private String palettePath;
    private final Map<String,HashMap<String,Object>> projectExpected = new HashMap<>();
    @Nullable
    private BlockFoldersStore folders;
    private String folderId = BlockFoldersStore.ROOT;
    /** the AI sees all blocks of the chat's folder and may change them (saved in place) */
    private boolean folderAccess = true;
    private Chip folderAccessChip;
    /** request budget for the code of the folder's blocks; beyond it only name/type/spec are sent */
    private static final int FOLDER_CODE_BUDGET = 60000;
    private static final int FOLDER_MAX_BLOCKS = 150;
    private String language = BlockLanguages.JAVA;
    private SharedPreferences prefs;

    private MaterialToolbar toolbar;
    private NestedScrollView scroll;
    private LinearLayout messages;
    private EditText input;
    private ImageButton send;
    private MaterialButton stop;
    /** test-and-fix runs; Stop keeps the draft, but never publishes an unverified repair. */
    private volatile boolean fixing;
    private volatile boolean stopFix;
    private LinearProgressIndicator progress;
    private Chip folderChip;
    private ChipGroup languageChips;
    private boolean busy;
    private volatile int turn;

    public static void start(@NonNull Context context, @NonNull String blocksPath, @Nullable String folder,
                             @Nullable String blockName, @Nullable String message) {
        Intent intent = new Intent(context, AiBlockChatActivity.class);
        intent.putExtra(EXTRA_BLOCKS_PATH, blocksPath);
        if (folder != null) intent.putExtra(EXTRA_FOLDER, folder);
        if (blockName != null) intent.putExtra(EXTRA_BLOCK_NAME, blockName);
        if (message != null) intent.putExtra(EXTRA_MESSAGE, message);
        context.startActivity(intent);
    }

    private final Set<String> batchRepairNames = new HashSet<>();
    private final Map<String,HashMap<String,Object>> batchExpected = new HashMap<>();

    /** Caller explicitly selected these unchanged failures; no other block may be adopted or created. */
    public static void startBatchFix(Context context,String path,List<BlockBatchRunner.Entry> failures) {
        Intent intent = new Intent(context,AiBlockChatActivity.class);
        intent.putExtra(EXTRA_BLOCKS_PATH,path);ArrayList<String> names=new ArrayList<>();
        StringBuilder prompt=new StringBuilder("Fix ONLY these selected blocks. Preserve each name, programming language, type and spec. Keep requested behavior. They will be retested.\n");
        for(var failure:failures){names.add(failure.name);if(prompt.length()<40000)prompt.append("\n").append(failure.name).append(":\n").append(shorten(failure.errors,1200)).append('\n');}
        intent.putStringArrayListExtra("batch_repair_names",names);intent.putExtra(EXTRA_MESSAGE,prompt.toString());context.startActivity(intent);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        blocksPath = getIntent().getStringExtra(EXTRA_BLOCKS_PATH);
        if (blocksPath == null) blocksPath = BlockLanguages.blocksFilePath();
        projectExtraction = getIntent().hasExtra("project_logic_context");
        palettePath = projectExtraction ? getIntent().getStringExtra("palette_path") : BlockLanguages.paletteFilePath();
        if (palettePath == null) palettePath = BlockLanguages.paletteFilePath();
        if (projectExtraction) {
            try {
                File root = new File(getFilesDir(), "project-block-context").getCanonicalFile();
                projectContextFile = new File(getIntent().getStringExtra("project_logic_context")).getCanonicalFile();
                if (!root.equals(projectContextFile.getParentFile()) || projectContextFile.length() > 4L * ProjectLogicSource.MAX_PROMPT_CHARS)
                    throw new java.io.IOException("Invalid project Logic snapshot");
                projectContext = new String(java.nio.file.Files.readAllBytes(projectContextFile.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                if (projectContext.length() > ProjectLogicSource.MAX_PROMPT_CHARS || projectContext.isEmpty())
                    throw new java.io.IOException("Invalid project Logic snapshot");
            } catch (Exception e) {
                projectContextFile = null;
                pro.sketchware.utility.SketchwareUtil.toastError(String.valueOf(e.getMessage()));finish();return;
            }
        }
        try {
            folders = new BlockFoldersStore(palettePath);
        } catch (Exception e) {
            folders = null;
        }
        String folder = getIntent().getStringExtra(EXTRA_FOLDER);
        folderId = folder != null && folders != null && folders.exists(folder) ? folder : BlockFoldersStore.ROOT;
        String startLanguage = getIntent().getStringExtra(EXTRA_LANGUAGE);
        language = startLanguage == null ? prefs.getString("language", BlockLanguages.JAVA) : BlockLanguages.normalize(startLanguage);
        setContentView(buildUi());

        if (projectExtraction) {
            folderAccess=false;folderAccessChip.setChecked(false);folderAccessChip.setEnabled(false);
            folderChip.setEnabled(false);
            for (int i=0;i<languageChips.getChildCount();i++) languageChips.getChildAt(i).setEnabled(false);
        }
        String blockName = getIntent().getStringExtra(EXTRA_BLOCK_NAME);
        ArrayList<String> batch = getIntent().getStringArrayListExtra("batch_repair_names");
        if (batch != null && !batch.isEmpty()) {
            batchRepairNames.addAll(batch);
            for(var row:readBlocks())if(batchRepairNames.contains(String.valueOf(row.get("name")))){
                ChatBlock b=new ChatBlock(UUID.randomUUID().toString().substring(0,12),new HashMap<>(row));b.savedName=String.valueOf(row.get("name"));blocks.put(b.key,b);batchExpected.put(b.savedName,BlockManagerState.copyRow(row));
            }
            folderAccess=false;folderAccessChip.setChecked(false);folderAccessChip.setEnabled(false);
            blockName=String.join(", ",batch);
        } else if (blockName != null) seed(blockName);
        updateFolderChip();
        updateLanguageChips();
        updateSubtitle();

        if (AiAssistant.client(this) == null) {
            addNote(getString(R.string.ai_block_no_ai));
            AiAssistant.showSettings(this, () -> {
                updateSubtitle();
                if (!batchRepairNames.isEmpty() && AiAssistant.client(this) != null && !busy) handler.post(this::repairSelectedBatch);
            });
        }
        if (restored) {
            // the saved chat of the block is shown already
        } else if (blocks.isEmpty()) {
            addNote(getString(R.string.ai_block_chat_welcome));
        } else {
            addNote(getString(R.string.ai_block_chat_editing, blockName));
            AnswerView view = new AnswerView();
            transcript.remove(view);
            view.logTitle.setVisibility(View.GONE);
            view.log.setVisibility(View.GONE);
            for (ChatBlock b : blocks.values()) addCard(view, b);
        }
        String message = projectExtraction ? projectContext : getIntent().getStringExtra(EXTRA_MESSAGE);
        if (!batchRepairNames.isEmpty() && AiAssistant.client(this) != null) {
            handler.postDelayed(this::repairSelectedBatch,300);
        } else if (message != null && !message.trim().isEmpty() && AiAssistant.client(this) != null
                && (!projectExtraction || savedInstanceState == null)) {
            handler.postDelayed(() -> send(message.trim()), 300);
        }
    }

    /** Uses the existing one-block test/fix loop serially, rather than a token-limited multi-block answer. */
    private void repairSelectedBatch() {
        AiClient client=AiAssistant.client(this);if(client==null||busy)return;
        AnswerView view=new AnswerView();List<ChatBlock> selected=new ArrayList<>();
        synchronized(blocks){for(ChatBlock b:blocks.values())if(batchRepairNames.contains(b.name()))selected.add(b);}
        setBusy(true);int myTurn=++turn;
        new Thread(()->{
            testAndFix(client,selected,view,myTurn);
            handler.post(()->{
                if(myTurn!=turn||isFinishing()||isDestroyed())return;
                save(selected,view);for(ChatBlock b:selected)addCard(view,b);setBusy(false);saveChat();
            });
        },"selected-blocks-ai-repair").start();
    }

    @Override
    public void onDestroy() {
        turn++;
        handler.removeCallbacksAndMessages(null);
        if (isFinishing() && projectContextFile != null) projectContextFile.delete();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private int attr(int attr) {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(attr, tv, true);
        return tv.resourceId != 0 ? getColor(tv.resourceId) : tv.data;
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(attr(com.google.android.material.R.attr.colorSurface));

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.ai_block_title);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        if (toolbar.getNavigationIcon() != null) {
            toolbar.getNavigationIcon().mutate().setTint(attr(com.google.android.material.R.attr.colorOnSurface));
        }
        toolbar.setNavigationOnClickListener(v -> finish());
        Menu menu = toolbar.getMenu();
        MenuItem autoTest = menu.add(Menu.NONE, 1, Menu.NONE, R.string.ai_block_chat_auto_test);
        autoTest.setCheckable(true);
        autoTest.setChecked(projectExtraction || prefs.getBoolean("auto_test", true));
        autoTest.setEnabled(!projectExtraction);
        menu.add(Menu.NONE, 2, Menu.NONE, R.string.ai_block_chat_new).setEnabled(!projectExtraction);
        menu.add(Menu.NONE, 4, Menu.NONE, R.string.ai_block_chat_saved_chats).setEnabled(!projectExtraction);
        menu.add(Menu.NONE, 3, Menu.NONE, R.string.ai_settings_title);
        toolbar.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> {
                    item.setChecked(!item.isChecked());
                    prefs.edit().putBoolean("auto_test", item.isChecked()).apply();
                }
                case 2 -> newChat();
                case 3 -> AiAssistant.showSettings(this, this::updateSubtitle);
                case 4 -> showSavedChats();
                default -> {
                    return false;
                }
            }
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // folder + language of new blocks
        HorizontalScrollView optionsScroll = new HorizontalScrollView(this);
        optionsScroll.setHorizontalScrollBarEnabled(false);
        optionsScroll.setPadding(dp(12), 0, dp(12), 0);
        optionsScroll.setClipToPadding(false);
        LinearLayout optionsRow = new LinearLayout(this);
        optionsRow.setGravity(Gravity.CENTER_VERTICAL);
        folderChip = new Chip(this);
        folderChip.setChipIconResource(R.drawable.ic_mtrl_folder);
        folderChip.setChipIconVisible(true);
        folderChip.setOnClickListener(v -> pickFolder());
        optionsRow.addView(folderChip);
        folderAccess = prefs.getBoolean("folder_access", true);
        folderAccessChip = new Chip(this);
        folderAccessChip.setCheckable(true);
        folderAccessChip.setChecked(folderAccess);
        folderAccessChip.setText(R.string.ai_block_chat_folder_access);
        folderAccessChip.setOnClickListener(v -> {
            folderAccess = folderAccessChip.isChecked();
            prefs.edit().putBoolean("folder_access", folderAccess).apply();
            updateFolderChip();
        });
        LinearLayout.LayoutParams fap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fap.setMarginStart(dp(8));
        optionsRow.addView(folderAccessChip, fap);
        languageChips = new ChipGroup(this);
        languageChips.setSingleSelection(true);
        languageChips.setSelectionRequired(true);
        for (String l : BlockLanguages.ALL) {
            Chip chip = new Chip(this);
            chip.setText(BlockLanguages.title(l));
            chip.setTag(l);
            chip.setCheckable(true);
            chip.setOnClickListener(v -> {
                language = l;
                prefs.edit().putString("language", l).apply();
                updateLanguageChips();
            });
            languageChips.addView(chip);
        }
        LinearLayout.LayoutParams lcp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lcp.setMarginStart(dp(8));
        optionsRow.addView(languageChips, lcp);
        optionsScroll.addView(optionsRow);
        root.addView(optionsScroll);

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll = new NestedScrollView(this);
        messages = new LinearLayout(this);
        messages.setOrientation(LinearLayout.VERTICAL);
        messages.setPadding(0, dp(4), 0, dp(12));
        scroll.addView(messages, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // input
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(6), dp(8), dp(10));
        input = new EditText(this);
        input.setHint(R.string.ai_block_chat_hint);
        input.setMinLines(1);
        input.setMaxLines(6);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setCornerRadius(dp(22));
        inputBg.setColor(attr(com.google.android.material.R.attr.colorSurfaceContainerHigh));
        input.setBackground(inputBg);
        input.setPadding(dp(16), dp(10), dp(16), dp(10));
        bar.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stop = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        stop.setText(R.string.ai_block_chat_stop);
        stop.setVisibility(View.GONE);
        stop.setOnClickListener(v -> {
            if (fixing) {
                stopFix = true;
                addNote(getString(R.string.ai_block_chat_stopping_fix));
                return;
            }
            turn++;
            setBusy(false);
            addNote(getString(R.string.ai_block_chat_stopped));
            saveChat();
        });
        bar.addView(stop);
        send = new ImageButton(this);
        send.setImageResource(R.drawable.ic_mtrl_send);
        send.setImageTintList(ColorStateList.valueOf(attr(androidx.appcompat.R.attr.colorPrimary)));
        send.setBackgroundColor(Color.TRANSPARENT);
        send.setPadding(dp(12), dp(12), dp(12), dp(12));
        send.setContentDescription(getString(R.string.ai_block_chat_send));
        send.setOnClickListener(v -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty() || busy) return;
            input.setText("");
            send(text);
        });
        bar.addView(send);
        root.addView(bar);
        return root;
    }

    private void updateSubtitle() {
        AiClient client = AiAssistant.client(this);
        toolbar.setSubtitle(client == null ? getString(R.string.ai_block_no_ai_short) : client.provider.label + " · " + client.model);
    }

    private void updateFolderChip() {
        String where = BlockFoldersStore.isRoot(folderId) || folders == null ? getString(R.string.block_folders_root)
                : TextUtils.join(" / ", folders.getPathNames(folderId));
        folderChip.setText(getString(R.string.ai_block_chat_folder, where));
        if (folderAccessChip != null) {
            folderAccessChip.setText(folderAccess ? getString(R.string.ai_block_chat_folder_access_count, folderBlocks().size())
                    : getString(R.string.ai_block_chat_folder_access));
        }
    }

    private void updateLanguageChips() {
        for (int i = 0; i < languageChips.getChildCount(); i++) {
            View c = languageChips.getChildAt(i);
            if (c instanceof Chip chip) chip.setChecked(language.equals(chip.getTag()));
        }
    }

    private void pickFolder() {
        if (folders == null) return;
        new MoveToBlockFolderSheet(this, folders, getString(R.string.ai_block_folder_title), getString(R.string.ai_block_chat_folder_desc),
                folderId, null, null, target -> {
            folderId = BlockFoldersStore.isRoot(target) ? BlockFoldersStore.ROOT : target;
            updateFolderChip();
        }).show();
    }

    private void newChat() {
        if (busy) return;
        turn++;
        blocks.clear();
        history.clear();
        transcript.clear();
        chatId = newChatId();
        restored = false;
        messages.removeAllViews();
        addNote(getString(R.string.ai_block_chat_welcome));
    }

    private static String newChatId() {
        return System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    // ------------------------------------------------------------------ saved chats

    /** Saves the chat (messages, answers with their logs, blocks, the AI's context). Main thread. */
    private void saveChat() {
        String title = null;
        List<Object> entries = new ArrayList<>();
        for (Object o : transcript) {
            HashMap<String, Object> e = new HashMap<>();
            if (o instanceof UserEntry u) {
                if (title == null) title = u.text;
                e.put("type", "user");
                e.put("text", u.text);
            } else if (o instanceof AnswerView a) {
                e.put("type", "answer");
                e.put("reply", a.reply.getVisibility() == View.VISIBLE ? a.reply.getText().toString() : "");
                String log = a.logText.toString();
                e.put("log", log.length() > MAX_SAVED_LOG ? "…" + log.substring(log.length() - MAX_SAVED_LOG) : log);
                e.put("cards", new ArrayList<>(a.cardKeys));
            } else {
                continue;
            }
            entries.add(e);
        }
        if (title == null) return; // nothing said yet
        List<Object> savedBlocks = new ArrayList<>();
        synchronized (blocks) {
            for (ChatBlock b : blocks.values()) {
                HashMap<String, Object> m = new HashMap<>();
                m.put("key", b.key);
                if (b.savedName != null) m.put("savedName", b.savedName);
                m.put("block", new HashMap<>(b.block));
                if (b.test != null) m.put("test", b.test);
                m.put("testMessage", b.testMessage);
                m.put("requiresVerifiedRecovery", b.requiresVerifiedRecovery);
                savedBlocks.add(m);
            }
        }
        List<Object> savedHistory = new ArrayList<>();
        for (AiClient.Message m : history) {
            HashMap<String, Object> h = new HashMap<>();
            h.put("role", m.role);
            h.put("content", m.content);
            savedHistory.add(h);
        }
        HashMap<String, Object> chat = new HashMap<>();
        chat.put("id", chatId);
        chat.put("title", title.length() > 120 ? title.substring(0, 120) + "…" : title);
        chat.put("updated", System.currentTimeMillis());
        chat.put("language", language);
        chat.put("entries", entries);
        chat.put("blocks", savedBlocks);
        chat.put("history", savedHistory);
        BlockChatStore.write(BlockChatStore.file(blocksPath, chatId), chat);
    }

    /** Opens a saved chat: shows it and continues it. Main thread, the UI is built. */
    private boolean loadChat(File file) {
        HashMap<String, Object> chat = BlockChatStore.read(file);
        if (chat == null) return false;
        String id = BlockChatStore.string(chat, "id");
        chatId = id.isEmpty() ? file.getName().replace(".json", "") : id;
        history.clear();
        for (Map<String, Object> h : BlockChatStore.maps(chat, "history")) {
            String content = BlockChatStore.string(h, "content");
            history.add("assistant".equals(BlockChatStore.string(h, "role")) ? AiClient.Message.assistant(content)
                    : AiClient.Message.user(content));
        }
        // the saved blocks as they are now in block.json (the user may have edited or deleted them)
        ArrayList<HashMap<String, Object>> current = readBlocks();
        synchronized (blocks) {
            blocks.clear();
            for (Map<String, Object> m : BlockChatStore.maps(chat, "blocks")) {
                String key = BlockChatStore.string(m, "key");
                Object raw = m.get("block");
                if (key.isEmpty() || !(raw instanceof Map<?, ?> rawMap)) continue;
                HashMap<String, Object> block = new HashMap<>();
                for (Map.Entry<?, ?> e : rawMap.entrySet()) block.put(String.valueOf(e.getKey()), e.getValue());
                ChatBlock b = new ChatBlock(key, block);
                b.requiresVerifiedRecovery = Boolean.TRUE.equals(m.get("requiresVerifiedRecovery"));
                String savedName = BlockChatStore.string(m, "savedName");
                if (!savedName.isEmpty()) {
                    for (HashMap<String, Object> c : current) {
                        if (savedName.equals(String.valueOf(c.get("name")))) {
                            if (BlockDependencyRecovery.canPublish(BlockChatStore.string(m, "test"), b.requiresVerifiedRecovery)) b.block = new HashMap<>(c);
                            b.savedName = savedName;
                            break;
                        }
                    }
                }
                String test = BlockChatStore.string(m, "test");
                b.test = test.isEmpty() ? null : test;
                b.testMessage = BlockChatStore.string(m, "testMessage");
                blocks.put(key, b);
            }
        }
        String chatLanguage = BlockChatStore.string(chat, "language");
        if (!chatLanguage.isEmpty()) language = BlockLanguages.normalize(chatLanguage);
        transcript.clear();
        messages.removeAllViews();
        long updated = BlockChatStore.number(chat, "updated");
        addNote(getString(R.string.ai_block_chat_restored, updated > 0
                ? android.text.format.DateUtils.getRelativeTimeSpanString(updated).toString() : file.getName()));
        for (Map<String, Object> e : BlockChatStore.maps(chat, "entries")) {
            if ("user".equals(BlockChatStore.string(e, "type"))) {
                addUserBubble(BlockChatStore.string(e, "text"));
                continue;
            }
            AnswerView view = new AnswerView();
            String reply = BlockChatStore.string(e, "reply");
            if (!reply.isEmpty()) {
                view.reply.setVisibility(View.VISIBLE);
                view.reply.setText(reply);
            }
            String log = BlockChatStore.string(e, "log");
            if (log.isEmpty()) {
                view.logTitle.setVisibility(View.GONE);
                view.log.setVisibility(View.GONE);
            } else {
                view.logText.append(log);
                view.log.setText(view.logText);
                view.collapseLog();
            }
            for (String key : BlockChatStore.strings(e, "cards")) {
                ChatBlock b = blocks.get(key);
                if (b != null) addCard(view, b);
            }
        }
        restored = true;
        updateLanguageChips();
        scrollDown();
        return true;
    }

    private void showSavedChats() {
        if (busy) return;
        List<File> files = BlockChatStore.list(blocksPath);
        if (files.isEmpty()) {
            addNote(getString(R.string.ai_block_chat_no_saved));
            return;
        }
        List<String> items = new ArrayList<>();
        for (File f : files) {
            HashMap<String, Object> chat = BlockChatStore.read(f);
            String title = BlockChatStore.string(chat, "title");
            List<String> names = new ArrayList<>();
            for (Map<String, Object> m : BlockChatStore.maps(chat, "blocks")) {
                String name = BlockChatStore.string(m, "savedName");
                if (name.isEmpty() && m.get("block") instanceof Map<?, ?> block) name = String.valueOf(block.get("name"));
                if (!name.isEmpty()) names.add(name);
            }
            long updated = BlockChatStore.number(chat, "updated");
            String when = android.text.format.DateUtils.getRelativeTimeSpanString(updated > 0 ? updated : f.lastModified()).toString();
            String current = BlockChatStore.string(chat, "id").equals(chatId) ? "● " : "";
            items.add(current + (title.isEmpty() ? f.getName() : title) + "\n"
                    + (names.isEmpty() ? "" : "🧩 " + TextUtils.join(", ", names) + " · ") + when);
        }
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_block_chat_saved_chats)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (busy) return;
                    turn++;
                    if (!loadChat(files.get(which))) addNote(getString(R.string.ai_block_chat_no_saved));
                })
                .setNegativeButton(R.string.common_word_close, null)
                .setNeutralButton(R.string.ai_block_chat_new, (d, w) -> newChat())
                .create();
        dialog.setOnShowListener(d -> dialog.getListView().setOnItemLongClickListener((parent, v, position, id) -> {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.ai_block_chat_delete_saved)
                    .setMessage(items.get(position))
                    .setPositiveButton(R.string.common_word_delete, (d2, w) -> {
                        //noinspection ResultOfMethodCallIgnored
                        files.get(position).delete();
                        dialog.dismiss();
                        showSavedChats();
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return true;
        }));
        dialog.show();
    }

    private void scrollDown() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void addNote(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setAlpha(0.75f);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(24), dp(10), dp(24), dp(10));
        messages.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scrollDown();
    }

    private void addUserBubble(String text) {
        transcript.add(new UserEntry(text));
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextIsSelectable(true);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setTextColor(attr(com.google.android.material.R.attr.colorOnPrimaryContainer));
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(attr(com.google.android.material.R.attr.colorPrimaryContainer));
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.END;
        lp.setMargins(dp(56), dp(8), dp(12), dp(4));
        messages.addView(t, lp);
        scrollDown();
    }

    private void setBusy(boolean value) {
        busy = value;
        progress.setVisibility(value ? View.VISIBLE : View.INVISIBLE);
        stop.setVisibility(value ? View.VISIBLE : View.GONE);
        send.setEnabled(!value);
        send.setAlpha(value ? 0.4f : 1f);
    }

    /** The card of a block: preview, name, test state, code, edit, test. */
    private void addCard(AnswerView view, ChatBlock b) {
        if (!view.cardKeys.contains(b.key)) view.cardKeys.add(b.key);
        MaterialCardView card = new MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewOutlinedStyle);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(6));
        try {
            String type = String.valueOf(b.block.get("type"));
            a.a.a.Rs preview = new a.a.a.Rs(this, -1, String.valueOf(b.block.get("spec")), type, b.name());
            String color = String.valueOf(b.block.get("color"));
            preview.e = PropertiesUtil.isHexColor(color) ? PropertiesUtil.parseColor(color) : Color.parseColor(BlockLanguages.DEFAULT_COLOR);
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.addView(preview);
            hs.setPadding(0, 0, 0, dp(6));
            box.addView(hs);
        } catch (Throwable ignored) {
            // the preview is optional
        }
        TextView title = new TextView(this);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setText(getString(R.string.ai_block_name_type, b.name(), typeName(String.valueOf(b.block.get("type"))))
                + " · " + getString(BlockLanguages.title(BlockLanguages.of(b.block))));
        box.addView(title);
        TextView state = new TextView(this);
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        state.setPadding(0, dp(2), 0, 0);
        String saved = !BlockDependencyRecovery.canPublish(b.test, b.requiresVerifiedRecovery)
                ? getString(R.string.block_ai_unpublished_draft)
                : b.savedName == null ? getString(R.string.ai_block_chat_not_saved) : getString(R.string.ai_block_chat_saved_short);
        String test;
        if ("ok".equals(b.test)) test = getString(R.string.ai_block_chat_test_ok);
        else if ("errors".equals(b.test)) test = getString(R.string.ai_block_chat_test_errors);
        else if ("skipped".equals(b.test)) test = getString(R.string.ai_block_chat_test_skipped);
        else test = getString(R.string.ai_block_chat_test_none);
        state.setText(test + " · " + saved);
        box.addView(state);
        LinearLayout buttons = new LinearLayout(this);
        MaterialButton code = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        code.setText(R.string.ai_block_chat_code);
        code.setOnClickListener(v -> showCode(b));
        buttons.addView(code);
        MaterialButton testButton = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        testButton.setText(R.string.ai_block_chat_test);
        testButton.setOnClickListener(v -> {
            if (busy) return;
            retest(b);
        });
        buttons.addView(testButton);
        if (b.savedName != null) {
            MaterialButton edit = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
            edit.setText(R.string.common_word_edit);
            edit.setOnClickListener(v -> openEditor(b));
            buttons.addView(edit);
        }
        box.addView(buttons);
        if ("errors".equals(b.test) && !b.testMessage.isEmpty()) {
            TextView err = new TextView(this);
            err.setTypeface(Typeface.MONOSPACE);
            err.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            err.setTextIsSelectable(true);
            err.setText(b.testMessage.length() > 1500 ? b.testMessage.substring(0, 1500) + "…" : b.testMessage);
            box.addView(err);
        }
        card.addView(box);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        view.cards.addView(card, lp);
        scrollDown();
    }

    private static String typeName(String type) {
        return switch (type) {
            case "c" -> "c (1 area)";
            case "e" -> "e (2 areas)";
            case "s" -> "s (String)";
            case "d" -> "d (number)";
            case "b" -> "b (boolean)";
            case "f" -> "f (final)";
            case "h" -> "h (event)";
            default -> "regular";
        };
    }

    private void showCode(ChatBlock b) {
        StringBuilder sb = new StringBuilder();
        sb.append("spec: ").append(b.block.get("spec")).append("\n\n");
        sb.append(getString(R.string.msg_block_embedded_code)).append(":\n").append(b.block.get("code")).append("\n");
        Object imports = b.block.get("imports");
        if (imports != null && !imports.toString().trim().isEmpty()) {
            sb.append("\n").append(getString(R.string.msg_block_import_e_g_android)).append(":\n").append(imports).append("\n");
        }
        for (Map.Entry<String, String> f : BlockAttachments.files(b.block).entrySet()) {
            sb.append("\n📄 ").append(f.getKey()).append(":\n").append(f.getValue()).append("\n");
        }
        String deps = BlockAttachments.dependencies(b.block);
        if (!deps.isEmpty()) sb.append("\n").append(getString(R.string.block_library_title)).append(":\n").append(deps).append("\n");
        TextView t = new TextView(this);
        t.setText(sb.toString().trim());
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextIsSelectable(true);
        t.setPadding(dp(20), dp(8), dp(20), dp(8));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(t);
        NestedScrollView vs = new NestedScrollView(this);
        vs.addView(hs);
        new MaterialAlertDialogBuilder(this)
                .setTitle(b.name())
                .setView(vs)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void openEditor(ChatBlock b) {
        ArrayList<HashMap<String, Object>> all = readBlocks();
        for (int i = 0; i < all.size(); i++) {
            if (b.savedName != null && b.savedName.equals(String.valueOf(all.get(i).get("name")))) {
                Intent intent = new Intent(this, mod.hilal.saif.activities.tools.BlocksManagerCreatorActivity.class);
                intent.putExtra("mode", "edit");
                intent.putExtra("color", String.valueOf(all.get(i).get("color")));
                intent.putExtra("path", blocksPath);
                intent.putExtra("pos", String.valueOf(i));
                startActivity(intent);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ chat

    private void send(String text) {
        AiClient client = AiAssistant.client(this);
        if (client == null) {
            AiAssistant.showSettings(this, this::updateSubtitle);
            return;
        }
        client.maxTokens = Math.max(client.maxTokens, 8192);
        addUserBubble(text);
        AnswerView view = new AnswerView();
        setBusy(true);
        int myTurn = ++turn;
        boolean autoTest = projectExtraction || !batchRepairNames.isEmpty() || prefs.getBoolean("auto_test", true);
        String newLanguage = language;
        // One user message: the earlier turns go in as a transcript. Old answers sent back as assistant messages
        // are shortened (no blocks), and after a few turns models copied that plain-text form instead of the JSON.
        String request = requestText(text, newLanguage, new ArrayList<>(history));
        List<AiClient.Message> conversation = new ArrayList<>();
        conversation.add(AiClient.Message.user(request));
        view.log("📨 " + getString(R.string.ai_block_chat_log_sending, client.provider.label + " · " + client.model));
        new Thread(() -> {
            String answer;
            boolean[] thinking = {false};
            try {
                answer = client.chatStream(SYSTEM, conversation, new AiClient.StreamListener() {
                    @Override
                    public void onDelta(String delta) {
                        if (myTurn == turn) view.stream(delta);
                    }

                    @Override
                    public void onStatus(String status) {
                        if (myTurn == turn) view.log("… " + status);
                    }

                    @Override
                    public void onThinking(String delta) {
                        if (!thinking[0] && myTurn == turn) {
                            thinking[0] = true;
                            view.log("💭 " + getString(R.string.ai_block_chat_log_thinking));
                        }
                    }
                });
                view.endStream();
            } catch (Exception e) {
                view.endStream();
                String message = String.valueOf(e.getMessage());
                view.log("❌ " + message);
                handler.post(() -> {
                    if (myTurn != turn) return;
                    setBusy(false);
                    view.reply.setVisibility(View.VISIBLE);
                    view.reply.setText(getString(R.string.ai_block_failed) + ": " + message);
                    saveChat();
                });
                return;
            }
            if (myTurn != turn) return;
            view.log("✔ " + getString(R.string.ai_block_chat_log_answer, answer.length()));
            Parsed parsed;
            try {
                parsed = parse(answer, newLanguage);
            } catch (Exception e) {
                view.log("⚠ " + getString(R.string.ai_block_bad_answer, e.getMessage()));
                parsed = askAgainForJson(client, request, answer, newLanguage, view, myTurn);
                if (myTurn != turn) return;
                if (parsed == null) {
                    // still no JSON: show it as a plain answer (nothing changed) instead of failing the turn
                    view.log("⚠ " + getString(R.string.t95_ai_block_plain_answer));
                    parsed = new Parsed();
                    String plain = answer.trim();
                    parsed.reply = plain.length() > 3000 ? plain.substring(0, 3000) + "…" : plain;
                }
            }
            Parsed finalParsed = parsed;
            List<ChatBlock> changed = new ArrayList<>();
            synchronized (blocks) {
                for (HashMap<String, Object> block : finalParsed.blocks) {
                    if (!batchRepairNames.isEmpty() && !batchRepairNames.contains(String.valueOf(block.get("name")))) {
                        view.log("⚠ Ignored a block outside the selected batch: " + block.get("name"));continue;
                    }
                    ChatBlock target = findByName(String.valueOf(block.get("name")));
                    if (target == null) target = findByName(String.valueOf(block.get("_replaces")));
                    if (target == null && folderAccess) {
                        target = adoptFolderBlock(String.valueOf(block.get("name")));
                        if (target == null) target = adoptFolderBlock(String.valueOf(block.get("_replaces")));
                    }
                    block.remove("_replaces");
                    Object folderPath = block.remove("_folder");
                    if (target == null) {
                        target = new ChatBlock(UUID.randomUUID().toString().substring(0, 12), block);
                        blocks.put(target.key, target);
                        view.log("➕ " + getString(R.string.ai_block_chat_log_new, block.get("name")));
                    } else {
                        if (!batchRepairNames.isEmpty()) {
                            for (String key : new String[]{"spec","spec2","type","typeName","language"}) {
                                if (target.block.containsKey(key)) block.put(key,target.block.get(key));else block.remove(key);
                            }
                        }
                        if (target.savedName != null) block.put("name", target.savedName);
                        target.block = block;
                        view.log("✏ " + getString(R.string.ai_block_chat_log_changed, target.name()));
                    }
                    if (projectExtraction) target.requiresVerifiedRecovery = true;
                    target.test = null;
                    target.testMessage = "";
                    if (!projectExtraction && folderPath != null) target.folderPath = folderPath.toString();
                    if (!changed.contains(target)) changed.add(target);
                }
            }
            if (autoTest) testAndFix(client, changed, view, myTurn);
            else {
                List<ChatBlock> recover = new ArrayList<>();
                for (ChatBlock b : changed) {
                    BlockTester.Result dependency = BlockTester.checkDependencies(this, b.block, view::log);
                    if (!dependency.ok) {
                        b.test = "errors"; b.testMessage = dependency.errors;
                        b.requiresVerifiedRecovery = true;
                    }
                    if (b.requiresVerifiedRecovery) recover.add(b);
                }
                if (!recover.isEmpty()) testAndFix(client, recover, view, myTurn);
            }
            if (myTurn != turn) return;
            handler.post(() -> {
                if (myTurn != turn || isFinishing()) return;
                if (!changed.isEmpty()) {
                    save(changed, view);
                }
                history.add(AiClient.Message.user(text));
                StringBuilder summary = new StringBuilder(finalParsed.reply);
                if (!changed.isEmpty()) {
                    summary.append("\n[blocks: ");
                    for (int i = 0; i < changed.size(); i++) summary.append(i == 0 ? "" : ", ").append(changed.get(i).name());
                    summary.append("]");
                }
                history.add(AiClient.Message.assistant(summary.toString()));
                while (history.size() > 16) history.remove(0);
                if (!finalParsed.reply.isEmpty()) {
                    view.reply.setVisibility(View.VISIBLE);
                    view.reply.setText(finalParsed.reply);
                }
                boolean errors = false;
                for (ChatBlock b : changed) {
                    addCard(view, b);
                    if ("errors".equals(b.test)) errors = true;
                }
                if (!errors) view.collapseLog();
                setBusy(false);
                saveChat();
            });
        }, "ai-block-chat").start();
    }

    /**
     * Tests the blocks in the dummy project; failing blocks go back to the AI until they compile (the user can stop
     * it). Worker thread.
     */
    private void testAndFix(AiClient client, List<ChatBlock> changed, AnswerView view, int myTurn) {
        stopFix = false;
        fixing = true;
        // If Stop arrives before the first test, do not publish an untested replacement.
        for (ChatBlock b : changed) b.test = "pending";
        try {
            fixBlocks(client, changed, view, myTurn);
        } finally {
            fixing = false;
            stopFix = false;
        }
    }

    private void fixBlocks(AiClient client, List<ChatBlock> changed, AnswerView view, int myTurn) {
        for (ChatBlock b : changed) {
            int failedCalls = 0;
            BlockTester.Result result = null;
            Set<String> unavailable = new java.util.LinkedHashSet<>();
            for (int attempt = 0; ; attempt++) {
                if (myTurn != turn) return;
                if (stopFix) {
                    view.log("⏹ " + getString(R.string.ai_block_chat_log_fix_stopped));
                    return;
                }
                view.log("🧪 " + getString(R.string.ai_block_chat_log_testing, b.name()));
                BlockTester.Result previous = result;
                result = BlockTester.test(this, b.block, line -> view.log("   " + line));
                unavailable.addAll(result.unavailableDependencies);
                if (!unavailable.isEmpty()) b.requiresVerifiedRecovery = true;
                // Keep recovery instructions across later compile errors, not just the first missing download.
                if (!unavailable.isEmpty()) result = new BlockTester.Result(result.ok, result.skipped,
                        result.errors, result.source, unavailable);
                if (result.skipped) {
                    b.test = "skipped";
                    b.testMessage = result.errors;
                    view.log("⚠ " + result.errors);
                    break;
                }
                if (result.ok) {
                    b.test = "ok";
                    b.testMessage = "";
                    break;
                }
                b.test = "errors";
                b.testMessage = result.errors;
                view.log(indent(shortErrors(result.errors)));
                HashMap<String, Object> fixed = null;
                lastFixProblem = null;
                while (fixed == null) {
                    if (myTurn != turn) return;
                    if (stopFix) {
                        view.log("⏹ " + getString(R.string.ai_block_chat_log_fix_stopped));
                        return;
                    }
                    view.log("🔧 " + (failedCalls == 0 ? getString(R.string.ai_block_chat_log_fixing_n, attempt + 1)
                            : getString(R.string.ai_block_chat_log_fix_retry, attempt + 1, failedCalls + 1)));
                    fixed = askFix(client, b, result, previous, attempt, view);
                    if (fixed != null) break;
                    // no limit: the AI is asked again (with what was wrong) until it answers or the user stops it
                    failedCalls++;
                    long pause = Math.min(2000L * failedCalls, MAX_RETRY_PAUSE_MS);
                    long until = System.currentTimeMillis() + pause;
                    while (System.currentTimeMillis() < until) {
                        if (stopFix || myTurn != turn) break;
                        try {
                            Thread.sleep(250);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
                if (fixed == null) break;
                failedCalls = 0;
                if (b.savedName != null) fixed.put("name", b.savedName);
                else fixed.put("name", b.block.get("name"));
                b.block = fixed;
            }
        }
    }

    /** Why the AI's last fix couldn't be used (bad JSON, no block…), told to it on the next try. Worker thread. */
    @Nullable
    private volatile String lastFixProblem;

    @Nullable
    private HashMap<String, Object> askFix(AiClient client, ChatBlock b, BlockTester.Result result,
                                           @Nullable BlockTester.Result previous, int attempt, AnswerView view) {
        boolean kotlin = BlockLanguages.KOTLIN.equals(BlockLanguages.of(b.block));
        String prompt = "The block \"" + b.name() + "\" doesn't compile in the test project ("
                + (kotlin ? "a Kotlin Activity compiled with kotlinc 2.2, the compiler of Kotlin project builds"
                : "Java 7, the same compiler") + " and libraries as a real build). Fix it and return it (same name, same "
                + "language) in the JSON format: {\"reply\": \"…\", "
                + "\"blocks\": [the fixed block]}.\n\nThe block now:\n" + blockJson(b.block).toString()
                + "\n\nCompiler errors:\n" + result.errors
                + (result.source.isEmpty() ? "" : "\n\nThe test screen the block was put in (generated, don't copy it):\n```"
                + (kotlin ? "kotlin" : "java") + "\n" + result.source + "\n```")
                + (attempt == 0 ? "" : "\n\nThis is fix number " + (attempt + 1) + ": the earlier fixes didn't work"
                + (previous != null && previous.errors.equals(result.errors) ? " (the errors are the same as before)" : "")
                + ". Read the errors carefully and try a different approach if needed (other API, simpler code, "
                + "a helper file, the right imports).")
                + (lastFixProblem == null ? "" : "\n\nYour previous answer couldn't be used: " + lastFixProblem
                + ". Answer with ONE valid JSON object only, no text around it, and check that every string, [ and { "
                + "is closed.");
        if (!result.unavailableDependencies.isEmpty()) prompt += "\n\n" + BlockDependencyRecovery.prompt(result.unavailableDependencies);
        try {
            String answer = client.chat(SYSTEM, java.util.Collections.singletonList(AiClient.Message.user(prompt)));
            Parsed parsed;
            try {
                parsed = parse(answer, BlockLanguages.of(b.block));
            } catch (Exception e) {
                lastFixProblem = "invalid JSON (" + shorten(String.valueOf(e.getMessage()), 160) + ")";
                view.log("❌ " + getString(R.string.ai_block_chat_log_bad_json, shorten(String.valueOf(e.getMessage()), 160)));
                return null;
            }
            if (parsed.blocks.isEmpty()) {
                lastFixProblem = "the \"blocks\" array was empty or missing";
                view.log("❌ " + getString(R.string.ai_block_chat_log_no_fix));
                return null;
            }
            HashMap<String, Object> fixed = parsed.blocks.get(0);
            for (HashMap<String, Object> candidate : parsed.blocks) {
                if (b.name().equals(String.valueOf(candidate.get("name")))) fixed = candidate;
            }
            if (!BlockLanguages.of(b.block).equals(BlockLanguages.of(fixed))) {
                lastFixProblem = "Keep the original programming language"; return null;
            }
            if (!result.unavailableDependencies.isEmpty()) {
                if (BlockDependencyRecovery.stillUses(BlockAttachments.dependencies(fixed), result.unavailableDependencies)) {
                    lastFixProblem = "The rewrite still depends on the unavailable artifact. Rewrite without it."; return null;
                }
                for (String key : new String[]{"spec", "spec2", "type", "typeName"}) {
                    if (b.block.containsKey(key)) fixed.put(key, b.block.get(key));
                }
            }
            fixed.remove("_replaces");
            Object folderPath = fixed.remove("_folder");
            if (folderPath != null) b.folderPath = folderPath.toString();
            if (!parsed.reply.isEmpty()) view.log("   💬 " + parsed.reply);
            lastFixProblem = null;
            return fixed;
        } catch (Exception e) {
            lastFixProblem = null; // the call failed (network, quota…): the same request is sent again
            view.log("❌ " + shorten(String.valueOf(e.getMessage()), 300));
            return null;
        }
    }

    private static String shorten(String text, int max) {
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }

    private void retest(ChatBlock b) {
        AiClient client = AiAssistant.client(this);
        AnswerView view = new AnswerView();
        setBusy(true);
        int myTurn = ++turn;
        new Thread(() -> {
            if (client != null) {
                testAndFix(client, java.util.Collections.singletonList(b), view, myTurn);
            } else {
                BlockTester.Result r = BlockTester.test(this, b.block, line -> view.log(line));
                b.test = r.skipped ? "skipped" : r.ok ? "ok" : "errors";
                b.testMessage = r.errors;
            }
            handler.post(() -> {
                if (myTurn != turn || isFinishing()) return;
                save(java.util.Collections.singletonList(b), view);
                addCard(view, b);
                setBusy(false);
                saveChat();
            });
        }, "ai-block-test").start();
    }

    private static String indent(String text) {
        return "   " + text.replace("\n", "\n   ");
    }

    private static String shortErrors(String errors) {
        return errors.length() > 1200 ? errors.substring(0, 1200) + "…" : errors;
    }

    @Nullable
    private ChatBlock findByName(@Nullable String name) {
        if (name == null || name.isEmpty() || name.equals("null")) return null;
        for (ChatBlock b : blocks.values()) {
            if (name.equals(b.name()) || name.equals(String.valueOf(b.block.get("name")))) return b;
        }
        return null;
    }

    /**
     * The model answered without the JSON object: show it its answer and ask once more for the format.
     * Worker thread. Null if the second answer isn't JSON either (or the call failed).
     */
    @Nullable
    private Parsed askAgainForJson(AiClient client, String request, String answer, String newLanguage,
                                   AnswerView view, int myTurn) {
        if (myTurn != turn) return null;
        view.log("🔁 " + getString(R.string.t95_ai_block_retry_json));
        List<AiClient.Message> retry = new ArrayList<>();
        retry.add(AiClient.Message.user(request));
        retry.add(AiClient.Message.assistant(answer));
        retry.add(AiClient.Message.user("Your answer was not the JSON object the app needs, so nothing was applied. "
                + "Answer the same request again with ONE JSON object only, no text around it: "
                + "{\"reply\": \"...\", \"blocks\": [...]} where \"blocks\" has every block you create or change, "
                + "each one complete (name, type, spec, code, imports, …), or [] if nothing changes."));
        try {
            String second = client.chat(SYSTEM, retry);
            if (myTurn != turn) return null;
            view.log("✔ " + getString(R.string.ai_block_chat_log_answer, second.length()));
            return parse(second, newLanguage);
        } catch (Exception e) {
            view.log("❌ " + getString(R.string.ai_block_bad_answer, String.valueOf(e.getMessage())));
            return null;
        }
    }

    /** Earlier messages of the chat as text for the request (newest last), each one shortened. */
    private static void appendTranscript(StringBuilder sb, List<AiClient.Message> earlier) {
        if (earlier.isEmpty()) return;
        sb.append("\nEarlier messages of this chat (a shortened transcript for context; the blocks above are their "
                + "current version):\n");
        for (AiClient.Message m : earlier) {
            String content = m.content == null ? "" : m.content.trim();
            if (content.length() > 800) content = content.substring(0, 800) + "…";
            sb.append("assistant".equals(m.role) ? "You: " : "User: ").append(content.replace("\n", "\n  ")).append('\n');
        }
    }

    private String requestText(String message, String newLanguage, List<AiClient.Message> earlier) {
        StringBuilder sb = new StringBuilder();
        sb.append("Language of NEW blocks: ").append(languageName(newLanguage)).append('\n');
        if (folders != null) {
            List<String> paths = new ArrayList<>();
            collectFolderPaths(BlockFoldersStore.ROOT, "", paths);
            sb.append("Block folders of the palette (paths from the root): ")
                    .append(paths.isEmpty() ? "none yet" : TextUtils.join(", ", paths)).append('\n');
            sb.append("New blocks go to: ").append(BlockFoldersStore.isRoot(folderId) || !folders.exists(folderId)
                    ? "the root (\"My blocks\")" : TextUtils.join("/", folders.getPathNames(folderId)))
                    .append(" (unless you set \"folder\")\n");
        }
        synchronized (blocks) {
            if (blocks.isEmpty()) {
                sb.append("The chat has no blocks yet.\n");
            } else {
                JSONArray array = new JSONArray();
                for (ChatBlock b : blocks.values()) {
                    JSONObject o = blockJson(b.block);
                    if (b.savedName != null && folders != null && BlockLanguages.isDirect(b.block)) {
                        String f = BlockLanguages.folderOf(b.block, folders);
                        try {
                            o.put("folder", BlockFoldersStore.isRoot(f) ? "" : TextUtils.join("/", folders.getPathNames(f)));
                        } catch (Exception ignored) {
                        }
                    }
                    array.put(o);
                }
                sb.append("The blocks of this chat now (change these, keep their names):\n").append(array).append('\n');
            }
        }
        if (folderAccess) appendFolderBlocks(sb);
        appendTranscript(sb, earlier);
        sb.append("\nThe user's message:\n").append(message);
        sb.append("\n\nAnswer with ONE JSON object only, as the system message describes: {\"reply\": \"...\", "
                + "\"blocks\": [every block you create or change, complete]} ([] if nothing changes).");
        return sb.toString();
    }

    /** Saved blocks in the chat's folder that are not (yet) blocks of the chat. Worker or main thread. */
    private List<HashMap<String, Object>> folderBlocks() {
        List<HashMap<String, Object>> out = new ArrayList<>();
        if (folders == null) return out;
        String folder = BlockFoldersStore.isRoot(folderId) || !folders.exists(folderId) ? BlockFoldersStore.ROOT : folderId;
        synchronized (blocks) {
            for (HashMap<String, Object> block : readBlocks()) {
                if (!BlockLanguages.isDirect(block) || block.get("name") == null) continue;
                if (!folder.equals(BlockLanguages.folderOf(block, folders))) continue;
                String name = block.get("name").toString();
                boolean inChat = false;
                for (ChatBlock b : blocks.values()) {
                    if (name.equals(b.savedName)) {
                        inChat = true;
                        break;
                    }
                }
                if (!inChat) out.add(block);
            }
        }
        return out;
    }

    /** The other blocks of the folder, for the AI: full while the budget lasts, then name + spec. */
    private void appendFolderBlocks(StringBuilder sb) {
        List<HashMap<String, Object>> list = folderBlocks();
        String where = folderLabel(folderId);
        if (list.isEmpty()) {
            sb.append("The folder \"").append(where).append("\" has no other blocks.\n");
            return;
        }
        JSONArray full = new JSONArray();
        JSONArray brief = new JSONArray();
        int used = 0;
        int count = 0;
        for (HashMap<String, Object> block : list) {
            if (count++ >= FOLDER_MAX_BLOCKS) break;
            JSONObject o = blockJson(block);
            int size = o.toString().length();
            if (used + size <= FOLDER_CODE_BUDGET) {
                full.put(o);
                used += size;
            } else {
                JSONObject b = new JSONObject();
                try {
                    b.put("name", block.get("name"));
                    b.put("type", block.get("type"));
                    b.put("spec", block.get("spec"));
                    b.put("language", BlockLanguages.of(block));
                } catch (Exception ignored) {
                }
                brief.put(b);
            }
        }
        sb.append("The other saved blocks in the folder \"").append(where).append("\" – you may change any of them too: ")
                .append("return a changed block complete with its EXACT \"name\" (it is updated in place, never renamed); ")
                .append("leave out the ones you don't change.\n");
        if (full.length() > 0) sb.append(full).append('\n');
        if (brief.length() > 0) {
            sb.append("More blocks of the folder (only name/spec shown – to change one, write its whole new code):\n")
                    .append(brief).append('\n');
        }
        if (list.size() > FOLDER_MAX_BLOCKS) {
            sb.append("(").append(list.size() - FOLDER_MAX_BLOCKS).append(" more blocks are not listed.)\n");
        }
    }

    /** A saved block of the folder named by the AI → a block of the chat (saved in place). Worker thread, holds blocks. */
    @Nullable
    private ChatBlock adoptFolderBlock(@Nullable String name) {
        if (name == null || name.isEmpty() || name.equals("null")) return null;
        for (HashMap<String, Object> block : folderBlocks()) {
            if (!name.equals(String.valueOf(block.get("name")))) continue;
            Object aiId = block.get(KEY_AI_ID);
            String key = aiId == null || blocks.containsKey(aiId.toString())
                    ? UUID.randomUUID().toString().substring(0, 12) : aiId.toString();
            ChatBlock b = new ChatBlock(key, new HashMap<>(block));
            b.savedName = name;
            blocks.put(b.key, b);
            return b;
        }
        return null;
    }

    private void collectFolderPaths(String parent, String prefix, List<String> out) {
        if (out.size() > 200) return;
        for (BlockFoldersStore.Folder f : folders.getChildren(parent)) {
            String path = prefix.isEmpty() ? f.name : prefix + "/" + f.name;
            out.add(path);
            collectFolderPaths(f.id, path, out);
        }
    }

    /** "Network/HTTP" → the id of that folder; missing folders are created (and logged). Main thread. */
    private String resolveFolder(String path, AnswerView view) {
        String parent = BlockFoldersStore.ROOT;
        if (folders == null) return parent;
        for (String part : path.split("/")) {
            String name = part.trim();
            if (name.isEmpty()) continue;
            if (name.length() > 40) name = name.substring(0, 40).trim();
            BlockFoldersStore.Folder found = null;
            for (BlockFoldersStore.Folder f : folders.getChildren(parent)) {
                if (f.name.equalsIgnoreCase(name)) {
                    found = f;
                    break;
                }
            }
            if (found == null) {
                found = folders.create(name, parent);
                view.log("📁 " + getString(R.string.ai_block_chat_log_folder_created, TextUtils.join(" / ", folders.getPathNames(found.id))));
            }
            parent = found.id;
        }
        return parent;
    }

    private static String languageName(String language) {
        return switch (language) {
            case BlockLanguages.KOTLIN -> "Kotlin (the code of the block is Kotlin)";
            case BlockLanguages.DART -> "Dart for Flutter projects (the code runs inside the State class of the page: "
                    + "setState, context and the controllers of the page's widgets are available)";
            default -> "Java";
        };
    }

    private static JSONObject blockJson(Map<String, Object> block) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", block.get("name"));
            o.put("type", block.get("type"));
            o.put("spec", block.get("spec"));
            if (block.get("spec2") != null) o.put("spec2", block.get("spec2"));
            o.put("color", block.get("color"));
            o.put("language", BlockLanguages.of(block));
            o.put("imports", block.get("imports") == null ? "" : block.get("imports"));
            o.put("code", block.get("code"));
            JSONArray files = new JSONArray();
            for (Map.Entry<String, String> f : BlockAttachments.files(block).entrySet()) {
                files.put(new JSONObject().put("name", f.getKey()).put("content", f.getValue()));
            }
            o.put("files", files);
            o.put("dependencies", BlockAttachments.dependencies(block));
        } catch (Exception ignored) {
        }
        return o;
    }

    // ------------------------------------------------------------------ the AI's answer

    private static final String SYSTEM = """
            You create and change custom blocks for Sketchware Pro (a block-based Android app builder) in a chat with \
            the user. Reply with ONE JSON object only, no markdown fences, no text around it:
            {"reply": "...", "blocks": [{"name": "...", "type": "...", "spec": "...", "spec2": "", "color": "#RRGGBB", \
            "language": "java", "imports": "", "code": "...", "files": [{"name": "...", "content": "..."}], \
            "dependencies": "", "folder": ""}]}
            The chat:
            - "reply": a short message to the user, in the language of the user's message (what you made or changed).
            - "blocks": ONLY the blocks you create or change in this answer, each one complete. [] when nothing \
            changes (e.g. the user asks a question).
            - To change a block of the chat return it with the SAME "name" – never rename it and never make a new \
            block for a change of an existing one. Make a new block only for a new, different function the user asks \
            for. If a block the user talks about doesn't exist yet, create it.
            - When the request lists the other blocks of the folder, those can be changed the same way (return the \
            whole block with its exact name); the user may ask to change several or all of them at once.
            The block:
            - name: the block's unique id, camelCase letters and digits only, e.g. "showSnackbarText".
            - type: " " = regular statement block, "c" = statement block with one inner block area, "e" = two inner \
            areas (if/else-like, spec2 is the label of the second area), "s" = reporter returning a String, "d" = \
            reporter returning a number (double), "b" = boolean condition, "f" = final statement (nothing can follow it).
            - spec: the text shown on the block, in the language of the user, with parameters: %s = text input, %d = \
            number input, %b = boolean input, %m.view %m.textview %m.edittext %m.imageview %m.listview = a view of the \
            screen, %m.varMap = a Map variable, %m.listStr / %m.listInt / %m.listMap = list variables, %m.intent, \
            %m.activity, %m.color, %m.drawable. Example: "show snackbar %s on %m.view".
            - code: passed to String.format with the parameters in the order of the spec: use %s (or %1$s, %2$s, …) for \
            every parameter; after the parameters come the code of the first and of the second inner area ("c"/"e" \
            blocks), e.g. "if (%1$s) {\\n%2$s\\n}". A literal percent sign must be %%. Text parameters arrive as quoted \
            literals or expressions, numbers as numbers, views as their variable names (e.g. textview1). Reporters \
            (s/d/b) are expressions without a trailing semicolon; statements end with ";". The code runs inside the \
            Activity (this / getApplicationContext() are available).
            - Java code must compile in a Java 7 project: no lambdas, no method references, no streams, no var; use \
            anonymous classes. The Activity only imports androidx.appcompat.app.AppCompatActivity, android.os.Bundle, \
            android.view.View, java.util.ArrayList, java.util.HashMap and the classes of the views of the parameters: \
            put EVERY other class the code uses in "imports".
            - Kotlin code (language "kotlin") must compile with kotlinc 2.2 inside a Kotlin Activity of a Kotlin \
            project: statements without ";", Kotlin syntax only (val/var, lambdas are fine, no "new"), numbers \
            arrive as Double, views as lateinit fields (textview1…), maps as HashMap<String, Any>, colors as Int; \
            put the classes the code uses in "imports" too.
            - imports: one class per line, without "import" and without ";" (Java/Kotlin: "android.widget.Toast"; \
            Dart: "package:http/http.dart"), "" if none.
            - files: only when the block needs a helper class or a small library: complete source files (.java / .kt \
            for Java/Kotlin blocks, .dart for Dart). Don't write a package line and never use com.yourapp or \
            com.example: the app puts the files in the project's own package (the Activity's package), so the code \
            uses the classes without imports. Java/Kotlin blocks can also bring XML files: resources named with \
            their res folder ("xml/accessibility_service_config.xml", "xml/file_paths.xml", "layout/item_row.xml"; \
            names lowercase) – they go to the project's res and are used as R.xml.accessibility_service_config – \
            and ONE file named exactly "AndroidManifest.xml" with only the elements to add (no <manifest> or \
            <application> needed), e.g. <uses-permission …/>, <service android:name=".MyService" …>…</service>, \
            <receiver>, <provider>; it is merged into the project's manifest (permissions/queries into <manifest>, \
            components into <application>; class names relative to the project's package, e.g. ".MyService"). \
            Use them for services, receivers, providers and other components the block's classes need. [] if none.
            - dependencies: libraries, one per line: Maven coordinates (group:artifact:version) for Java/Kotlin, \
            pub.dev packages ("http: ^1.2.0") for Dart. "" if the Android / Flutter SDK is enough.
            - color: a fitting block color.
            - folder: the folder of the palette the block is put in, as a name or a path from the root (e.g. \
            "Network" or "Network/HTTP"). Existing folders (listed in the message) are reused by name, missing ones \
            are created. Set it when the user asks to put blocks in a folder, to make a folder or to organize the \
            blocks; "" = don't change (new blocks go to the folder the user chose, saved blocks stay where they are).
            Every block (Java or Kotlin) is compiled in a test project; when it fails you get the compiler errors and \
            must fix it. Dart blocks can't be compiled on the phone, write them carefully.
            """;

    private static final class Parsed {
        String reply = "";
        final List<HashMap<String, Object>> blocks = new ArrayList<>();
    }

    /** The AI's JSON → the reply and blocks of block.json (direct blocks, palette -2). */
    static Parsed parse(String answer, String defaultLanguage) throws Exception {
        String text = answer.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0) throw new Exception("no JSON object");
        JSONObject json;
        try {
            if (end <= start) throw new org.json.JSONException("no closing brace");
            json = new JSONObject(text.substring(start, end + 1));
        } catch (org.json.JSONException e) {
            // models sometimes close an array with "}" or leave the end out: fix the brackets and try again
            String repaired = repairJson(text.substring(start));
            try {
                json = new JSONObject(repaired);
            } catch (org.json.JSONException again) {
                throw e;
            }
        }
        Parsed parsed = new Parsed();
        parsed.reply = json.optString("reply", json.optString("summary", "")).trim();
        JSONArray array = json.optJSONArray("blocks");
        if (array == null && json.has("spec")) {
            array = new JSONArray().put(json); // an answer with one block only
        }
        if (array != null) for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.optJSONObject(i);
            if (o != null) parsed.blocks.add(parseBlock(o, defaultLanguage));
        }
        return parsed;
    }

    /**
     * Fixes the brackets of almost-JSON: a "}" where a "]" is missing (or the other way round), closers missing at the
     * end, an unterminated string, text after the object. Strings are kept as they are.
     */
    static String repairJson(String text) {
        StringBuilder out = new StringBuilder(text.length() + 8);
        java.util.ArrayDeque<Character> open = new java.util.ArrayDeque<>();
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
            } else if (c == '{' || c == '[') {
                open.push(c == '{' ? '}' : ']');
                out.append(c);
            } else if (c == '}' || c == ']') {
                if (open.isEmpty()) continue; // a closer too many
                if (open.peek() != c) {
                    if (!open.contains(c)) continue; // nothing open that it closes: drop it
                    while (open.peek() != c) out.append(open.pop()); // close what was left open
                }
                out.append(open.pop());
                if (open.isEmpty()) return out.toString(); // the object is complete, drop what follows
            } else {
                out.append(c);
            }
        }
        if (inString) {
            if (escaped) out.setLength(out.length() - 1);
            out.append('"');
        }
        // a value cut off after a comma or a colon
        String trimmed = out.toString().stripTrailing();
        out.setLength(0);
        out.append(trimmed);
        while (out.length() > 0 && (out.charAt(out.length() - 1) == ',' || out.charAt(out.length() - 1) == ':')) {
            char last = out.charAt(out.length() - 1);
            out.setLength(out.length() - 1);
            if (last == ':') { // drop the key too
                int quote = out.lastIndexOf("\"", out.length() - 2);
                if (quote >= 0) out.setLength(quote);
                String t = out.toString().stripTrailing();
                out.setLength(0);
                out.append(t);
            }
        }
        while (!open.isEmpty()) out.append(open.pop());
        return out.toString();
    }

    static HashMap<String, Object> parseBlock(JSONObject json, String defaultLanguage) throws Exception {
        String name = json.optString("name", "").replaceAll("[^A-Za-z0-9_]", "");
        if (name.isEmpty()) name = "aiBlock";
        if (!Character.isLetter(name.charAt(0))) name = "b" + name;
        String type = json.optString("type", " ");
        if (type.equals("regular") || type.trim().isEmpty()) type = " ";
        if (!java.util.Arrays.asList(" ", "c", "e", "s", "d", "b", "f").contains(type)) type = type.trim();
        String spec = json.optString("spec", "").trim();
        if (spec.isEmpty()) throw new Exception("the block " + name + " has no spec");
        String code = json.optString("code", "");
        if (code.trim().isEmpty()) throw new Exception("the block " + name + " has no code");
        String color = json.optString("color", BlockLanguages.DEFAULT_COLOR).trim();
        if (!PropertiesUtil.isHexColor(color)) color = BlockLanguages.DEFAULT_COLOR;
        String language = BlockLanguages.normalize(json.optString("language", defaultLanguage));
        HashMap<String, Object> block = new HashMap<>();
        block.put("name", name);
        block.put("type", type);
        block.put("typeName", "");
        block.put("spec", spec);
        if (type.equals("e")) block.put("spec2", json.optString("spec2", "else"));
        block.put("color", color);
        // one class per line, no "import" / ";" (they made "import import x.Y;;" in the generated code)
        StringBuilder imports = new StringBuilder();
        Object rawImports = json.opt("imports");
        String importText;
        if (rawImports instanceof JSONArray list) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.length(); i++) sb.append(list.optString(i)).append('\n');
            importText = sb.toString();
        } else {
            importText = rawImports == null || JSONObject.NULL.equals(rawImports) ? "" : rawImports.toString();
        }
        Set<String> seen = new HashSet<>();
        for (String line : importText.split("[\\n;]")) {
            String v = line.trim();
            if (v.startsWith("import ")) v = v.substring(7).trim();
            if (v.isEmpty() || !seen.add(v)) continue;
            if (imports.length() > 0) imports.append('\n');
            imports.append(v);
        }
        if (imports.length() > 0) block.put("imports", imports.toString());
        block.put("code", code);
        block.put("palette", BlockLanguages.DIRECT_PALETTE_VALUE);
        block.put(BlockLanguages.KEY_LANGUAGE, language);
        LinkedHashMap<String, String> files = new LinkedHashMap<>();
        JSONArray array = json.optJSONArray("files");
        if (array != null) for (int i = 0; i < array.length(); i++) {
            JSONObject f = array.optJSONObject(i);
            if (f == null) continue;
            String fileName = BlockAttachments.safeName(f.optString("name", ""));
            if (!fileName.isEmpty() && BlockAttachments.fitsLanguage(fileName, language)) files.put(fileName, f.optString("content", ""));
        }
        Object deps = json.opt("dependencies");
        String dependencies;
        if (deps instanceof JSONArray list) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.length(); i++) sb.append(list.optString(i)).append('\n');
            dependencies = sb.toString().trim();
        } else {
            dependencies = deps == null || JSONObject.NULL.equals(deps) ? "" : deps.toString().trim();
        }
        BlockAttachments.put(block, files, dependencies);
        String replaces = json.optString("replaces", "").trim();
        if (!replaces.isEmpty()) block.put("_replaces", replaces);
        String folder = json.optString("folder", "").trim();
        if (!folder.isEmpty() && !folder.equals("null")) block.put("_folder", folder);
        return block;
    }

    // ------------------------------------------------------------------ block.json

    private ArrayList<HashMap<String, Object>> readBlocks() {
        try {
            String content = FileUtil.isExistFile(blocksPath) ? FileUtil.readFile(blocksPath) : "";
            if (content == null || content.trim().isEmpty()) return new ArrayList<>();
            ArrayList<HashMap<String, Object>> list = GsonUtils.getGson().fromJson(content, Helper.TYPE_MAP_LIST);
            return list == null ? new ArrayList<>() : list;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /** An existing block opened in the chat (modify / fix). */
    private void seed(String name) {
        for (HashMap<String, Object> block : readBlocks()) {
            if (!name.equals(String.valueOf(block.get("name")))) continue;
            Object savedChat = block.get(KEY_AI_CHAT);
            if (savedChat != null && loadChat(BlockChatStore.file(blocksPath, savedChat.toString()))) {
                // the block's saved chat; the block itself may be missing in it (e.g. an older chat)
                if (findByName(name) == null) {
                    Object aiId = block.get(KEY_AI_ID);
                    ChatBlock b = new ChatBlock(aiId == null ? UUID.randomUUID().toString().substring(0, 12) : aiId.toString(),
                            new HashMap<>(block));
                    b.savedName = name;
                    blocks.put(b.key, b);
                }
                language = BlockLanguages.of(block);
                if (BlockLanguages.isDirect(block) && folders != null) folderId = BlockLanguages.folderOf(block, folders);
                return;
            }
            HashMap<String, Object> copy = new HashMap<>(block);
            Object aiId = block.get(KEY_AI_ID);
            ChatBlock b = new ChatBlock(aiId == null ? UUID.randomUUID().toString().substring(0, 12) : aiId.toString(), copy);
            b.savedName = name;
            blocks.put(b.key, b);
            language = BlockLanguages.of(block);
            if (BlockLanguages.isDirect(block) && folders != null) folderId = BlockLanguages.folderOf(block, folders);
            return;
        }
    }

    /** Fields the chat changes; name, palette and folder of saved blocks stay. */
    private static final String[] CONTENT_KEYS = {"type", "typeName", "spec", "spec2", "color", "imports", "code",
            BlockAttachments.KEY_FILES, BlockAttachments.KEY_DEPENDENCIES, BlockLanguages.KEY_LANGUAGE};

    private String folderLabel(String id) {
        return BlockFoldersStore.isRoot(id) || folders == null ? getString(R.string.block_folders_root)
                : TextUtils.join(" / ", folders.getPathNames(id));
    }

    /** Commit identities/logged success only AFTER the atomic file replacement succeeds. */
    private void saveProjectBlocks(List<ChatBlock> changed, AnswerView view) {
        try {
            var before=BlockManagerState.read(blocksPath,palettePath);
            List<ProjectBlockPublication.Candidate> candidates=new ArrayList<>();
            for(ChatBlock block:changed) {
                var c=new ProjectBlockPublication.Candidate();c.key=block.key;c.chat=chatId;
                c.savedName=block.savedName;c.test=block.test;c.block=block.block;candidates.add(c);
            }
            Set<String> reserved=new HashSet<>();
            for(var row:dev.aldi.sayuti.block.ExtraBlockFile.getExtraBlockData())if(row.get("name")!=null)reserved.add(String.valueOf(row.get("name")));
            var plan=ProjectBlockPublication.plan(before,folderId,candidates,projectExpected,reserved);
            if(!plan.saved.isEmpty()) {
                var files=new java.util.LinkedHashMap<File,String>();
                files.put(new File(blocksPath),GsonUtils.getGson().toJson(plan.state.blocks));
                BlockFolderFiles.commit(files);
                for(ChatBlock block:changed) {
                    var saved=plan.saved.get(block.key);if(saved==null)continue;
                    block.savedName=String.valueOf(saved.get("name"));block.block=BlockManagerState.copyRow(saved);
                    projectExpected.put(block.savedName,BlockManagerState.copyRow(saved));
                    view.log("💾 "+getString(R.string.ai_block_saved,block.savedName,folderLabel(folderId)));
                }
                try { BlockLoader.refresh(); }
                catch (RuntimeException reload) { view.log("⚠ Saved, but the block list could not reload: "+reload.getMessage()); }
            }
            for(ChatBlock block:changed)if(plan.rejected.containsKey(block.key)) {
                block.test="errors";block.testMessage=plan.rejected.get(block.key);view.log("⚠ "+block.name()+": "+block.testMessage);
            }
        } catch(Exception e) {
            for(ChatBlock block:changed){block.test="errors";block.testMessage="Not saved: "+e.getMessage();}
            view.log("❌ "+String.valueOf(e.getMessage()));
        }
    }

    /**
     * Saves new blocks in the chat's folder (or the folder the AI chose) and updates the saved ones in place.
     * Main thread.
     */
    private void save(List<ChatBlock> changed, AnswerView view) {
        if (projectExtraction) { saveProjectBlocks(changed,view); return; }
        try {
            ArrayList<HashMap<String, Object>> all = readBlocks();
            Set<String> names = new HashSet<>();
            for (Map<String, Object> b : all) if (b.get("name") != null) names.add(b.get("name").toString());
            try {
                for (Map<String, Object> b : dev.aldi.sayuti.block.ExtraBlockFile.getExtraBlockData()) {
                    if (b.get("name") != null) names.add(b.get("name").toString());
                }
            } catch (Throwable ignored) {
            }
            String folder = folders != null && !BlockFoldersStore.isRoot(folderId) && folders.exists(folderId) ? folderId : BlockFoldersStore.ROOT;
            for (ChatBlock b : changed) {
                if (!BlockDependencyRecovery.canPublish(b.test, b.requiresVerifiedRecovery)) {
                    view.log("⚠ " + b.name() + ": not published; repair is not verified. Existing saved block was left unchanged.");
                    continue;
                }
                HashMap<String, Object> existing = null;
                if (b.savedName != null) {
                    for (HashMap<String, Object> candidate : all) {
                        if (b.savedName.equals(String.valueOf(candidate.get("name")))) {
                            existing = candidate;
                            break;
                        }
                    }
                }
                if (!batchRepairNames.isEmpty() && (existing == null || !BlockManagerState.same(existing,batchExpected.get(b.savedName)))) {
                    b.test="errors";b.testMessage="Block changed or was deleted during batch repair. Retest the current version first.";
                    view.log("⚠ " + b.savedName + ": " + b.testMessage);continue;
                }
                String asked = !projectExtraction && batchRepairNames.isEmpty() ? b.folderPath : null;
                b.folderPath = null;
                String target = asked == null || folders == null ? folder : resolveFolder(asked, view);
                if (existing != null) {
                    for (String key : CONTENT_KEYS) {
                        Object value = b.block.get(key);
                        if (value == null) existing.remove(key);
                        else existing.put(key, value);
                    }
                    existing.put(KEY_AI_ID, b.key);
                    existing.put(KEY_AI_CHAT, chatId);
                    view.log("💾 " + getString(R.string.ai_block_chat_log_updated, b.savedName));
                    if (asked != null && BlockLanguages.isDirect(existing)
                            && !target.equals(BlockLanguages.folderOf(existing, folders))) {
                        BlockLanguages.setFolder(existing, target);
                        BlockLanguages.setFolder(b.block, target);
                        view.log("📁 " + getString(R.string.ai_block_chat_log_moved, b.savedName, folderLabel(target)));
                    }
                    if (!batchRepairNames.isEmpty()) batchExpected.put(b.savedName,BlockManagerState.copyRow(existing));
                } else {
                    String name = String.valueOf(b.block.get("name"));
                    String unique = name;
                    for (int i = 2; names.contains(unique); i++) unique = name + i;
                    names.add(unique);
                    HashMap<String, Object> block = new HashMap<>(b.block);
                    block.put("name", unique);
                    block.put("palette", BlockLanguages.DIRECT_PALETTE_VALUE);
                    block.put(KEY_AI_ID, b.key);
                    block.put(KEY_AI_CHAT, chatId);
                    BlockLanguages.setFolder(block, target);
                    BlockLanguages.setFolder(b.block, target);
                    all.add(block);
                    b.savedName = unique;
                    b.block.put("name", unique);
                    view.log("💾 " + getString(R.string.ai_block_saved, unique, folderLabel(target)));
                }
            }
            FileUtil.writeFile(blocksPath, GsonUtils.getGson().toJson(all));
            BlockLoader.refresh();
        } catch (Exception e) {
            view.log("❌ " + String.format(Locale.ROOT, "%s", e.getMessage()));
        }
    }
}
