package pro.sketchware.activities.logcat;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseExpandableListAdapter;
import android.widget.ExpandableListView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.besome.sketch.lib.base.BaseAppCompatActivity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityLogcatBinding;
import pro.sketchware.databinding.ItemLogcatEntryBinding;
import pro.sketchware.databinding.ItemLogcatGroupBinding;
import pro.sketchware.utility.SketchwareUtil;
import rikka.shizuku.Shizuku;

/**
 * "Logcat Android" (drawer): the system log of every app, read through Shizuku, grouped per app.
 * Tap an error to see all of it, long press to copy it with the package name.
 */
public class LogcatActivity extends BaseAppCompatActivity {

    private static final int MAX_ENTRIES_PER_APP = 300;
    private static final int GREEN = 0xFF43A047;
    private static final int RED = 0xFFE53935;
    private static final String SHIZUKU_PACKAGE = "moe.shizuku.privileged.api";

    private ActivityLogcatBinding binding;
    /** Sketchware Arena: the log is read in the background (since Run), this page shows it and the new lines. */
    private final LogcatRecorder recorder = LogcatRecorder.get();
    private boolean listening;
    private final LogcatRecorder.Listener recorderListener = new LogcatRecorder.Listener() {
        @Override
        public void onLine(LogcatReader.Line line) {
            pending.add(line);
        }

        @Override
        public void onStopped(@Nullable String error) {
            runOnUiThread(() -> showStopped(error));
        }
    };
    private final ConcurrentLinkedQueue<LogcatReader.Line> pending = new ConcurrentLinkedQueue<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Group> groups = new HashMap<>();
    private final List<Group> visibleGroups = new ArrayList<>();
    private final Map<Group, List<Entry>> visibleEntries = new HashMap<>();
    private final Set<Long> expandedEntries = new HashSet<>();
    private final Map<Integer, AppInfo> appInfoCache = new HashMap<>();
    private final Adapter adapter = new Adapter();
    private Entry lastEntry;
    private long nextEntryId = 1;
    private String query = "";
    private boolean includeWarnings = LogcatRecorder.get().includeWarnings;
    private boolean paused;
    private boolean running;
    @Nullable
    private String lastError;

    private final Runnable drain = new Runnable() {
        @Override
        public void run() {
            drainPending();
            handler.postDelayed(this, 400);
        }
    };

    private final Shizuku.OnBinderReceivedListener binderReceived = () -> runOnUiThread(this::refreshState);
    private final Shizuku.OnBinderDeadListener binderDead = () -> runOnUiThread(this::refreshState);
    private final Shizuku.OnRequestPermissionResultListener permissionResult = (requestCode, grantResult) -> {
        if (requestCode == LogcatReader.SHIZUKU_REQUEST_CODE) runOnUiThread(this::refreshState);
    };

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityLogcatBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        setupMenu();

        binding.list.setAdapter(adapter);
        binding.list.setOnChildClickListener((parent, v, groupPosition, childPosition, id) -> {
            Entry entry = adapter.getChild(groupPosition, childPosition);
            if (!expandedEntries.remove(entry.id)) expandedEntries.add(entry.id);
            adapter.notifyDataSetChanged();
            return true;
        });
        binding.list.setOnItemLongClickListener(this::onLongClick);
        binding.search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                rebuildVisible();
            }
        });

        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceived);
            Shizuku.addBinderDeadListener(binderDead);
            Shizuku.addRequestPermissionResultListener(permissionResult);
        } catch (Throwable ignored) {
        }
        rebuildVisible();
        refreshState();
    }

    @Override
    public void onResume() {
        super.onResume();
        handler.post(drain);
        if (!running) refreshState();
    }

    @Override
    public void onPause() {
        super.onPause();
        handler.removeCallbacks(drain);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        recorder.removeListener(recorderListener);
        try {
            Shizuku.removeBinderReceivedListener(binderReceived);
            Shizuku.removeBinderDeadListener(binderDead);
            Shizuku.removeRequestPermissionResultListener(permissionResult);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ state

    private void refreshState() {
        LogcatReader.State state = LogcatReader.state(this);
        if (state == LogcatReader.State.ACTIVE) {
            if (!running && !paused) startReading();
            if (running) {
                showActive(true);
                return;
            }
        }
        running = false;
        showActive(false);
        binding.statusCard.setVisibility(View.VISIBLE);
        binding.statusButton.setVisibility(View.VISIBLE);
        if (state == LogcatReader.State.SHIZUKU_NO_PERMISSION) {
            binding.statusTitle.setText(R.string.logcat_shizuku_permission);
            binding.statusMessage.setText(R.string.logcat_shizuku_permission_message);
            binding.statusButton.setText(R.string.logcat_grant);
            binding.statusButton.setOnClickListener(v -> {
                try {
                    Shizuku.requestPermission(LogcatReader.SHIZUKU_REQUEST_CODE);
                } catch (Throwable e) {
                    SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                }
            });
        } else if (state == LogcatReader.State.ACTIVE) {
            /* Permission is there but reading failed */
            binding.statusTitle.setText(R.string.logcat_stopped);
            binding.statusMessage.setText(lastError == null ? "" : lastError);
            binding.statusButton.setText(R.string.logcat_retry);
            binding.statusButton.setOnClickListener(v -> {
                paused = false;
                refreshState();
            });
        } else {
            binding.statusTitle.setText(R.string.logcat_shizuku_not_running);
            binding.statusMessage.setText(getString(R.string.logcat_shizuku_not_running_message, getPackageName()));
            binding.statusButton.setText(R.string.logcat_open_shizuku);
            binding.statusButton.setOnClickListener(v -> openShizuku());
        }
    }

    /** Active: the status card disappears, only a green dot stays in the toolbar (red when it stopped). */
    private void showActive(boolean active) {
        int color = active ? GREEN : RED;
        binding.statusDot.setBackgroundTintList(ColorStateList.valueOf(color));
        binding.statusCardDot.setBackgroundTintList(ColorStateList.valueOf(color));
        binding.statusDot.setVisibility(View.VISIBLE);
        if (active) binding.statusCard.setVisibility(View.GONE);
        invalidateOptionsMenu();
    }

    private void startReading() {
        LogcatReader.Source source;
        if (recorder.isRunning() && recorder.includeWarnings == includeWarnings) {
            // recording since the project was run: show it all
            source = recorder.source();
            pending.addAll(recorder.snapshot());
        } else {
            source = recorder.start(this, includeWarnings);
        }
        if (!listening) {
            recorder.addListener(recorderListener);
            listening = true;
        }
        running = source != null && source != LogcatReader.Source.NONE;
        if (running) binding.toolbar.setSubtitle(source == LogcatReader.Source.SHIZUKU ? "Shizuku" : "READ_LOGS");
    }

    private void showStopped(@Nullable String error) {
        running = false;
        lastError = error == null ? getString(R.string.logcat_stopped) : error;
        showActive(false);
        binding.statusCard.setVisibility(View.VISIBLE);
        binding.statusTitle.setText(R.string.logcat_stopped);
        binding.statusMessage.setText(lastError);
        binding.statusButton.setText(R.string.logcat_retry);
        binding.statusButton.setOnClickListener(v -> {
            paused = false;
            refreshState();
        });
    }

    private void openShizuku() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(SHIZUKU_PACKAGE);
        if (launch != null) {
            startActivity(launch);
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + SHIZUKU_PACKAGE)));
        } catch (Exception e) {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")));
        }
    }

    // ------------------------------------------------------------------ menu

    private void setupMenu() {
        Menu menu = binding.toolbar.getMenu();
        MenuItem warnings = menu.add(Menu.NONE, 1, Menu.NONE, R.string.logcat_show_warnings).setCheckable(true);
        warnings.setChecked(includeWarnings);
        menu.add(Menu.NONE, 2, Menu.NONE, R.string.logcat_pause);
        menu.add(Menu.NONE, 3, Menu.NONE, R.string.logcat_clear)
                .setIcon(R.drawable.ic_mtrl_clear_all)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> {
                    includeWarnings = !includeWarnings;
                    item.setChecked(includeWarnings);
                    restart();
                }
                case 2 -> {
                    paused = !paused;
                    item.setTitle(paused ? R.string.logcat_resume : R.string.logcat_pause);
                    if (paused) {
                        recorder.stop();
                        running = false;
                        binding.toolbar.setSubtitle(R.string.logcat_paused);
                    } else {
                        refreshState();
                    }
                }
                case 3 -> {
                    recorder.clear();
                    groups.clear();
                    expandedEntries.clear();
                    lastEntry = null;
                    pending.clear();
                    rebuildVisible();
                }
                default -> {
                    return false;
                }
            }
            return true;
        });
    }

    private void restart() {
        recorder.stop();
        running = false;
        groups.clear();
        lastEntry = null;
        pending.clear();
        rebuildVisible();
        if (!paused) refreshState();
    }

    // ------------------------------------------------------------------ data

    private void drainPending() {
        if (pending.isEmpty()) return;
        int processed = 0;
        LogcatReader.Line line;
        while (processed < 4000 && (line = pending.poll()) != null) {
            add(line);
            processed++;
        }
        rebuildVisible();
    }

    private void add(LogcatReader.Line line) {
        Entry last = lastEntry;
        /* Lines of one stack trace: same process, tag, level and second */
        if (last != null && last.pid == line.pid && last.level == line.level && last.tag.equals(line.tag)
                && last.time.regionMatches(0, line.time, 0, Math.min(14, line.time.length()))) {
            last.message.append('\n').append(line.message);
            last.group.lastUpdate = System.nanoTime();
            return;
        }
        AppInfo info = appInfo(line.uid, line.uidName);
        Group group = groups.get(info.key);
        if (group == null) {
            group = new Group(info);
            groups.put(info.key, group);
        }
        Entry entry = new Entry(nextEntryId++, line, group);
        group.entries.add(0, entry);
        if (group.entries.size() > MAX_ENTRIES_PER_APP) group.entries.remove(group.entries.size() - 1);
        group.lastUpdate = System.nanoTime();
        lastEntry = entry;
    }

    private AppInfo appInfo(int uid, @Nullable String uidName) {
        AppInfo cached = appInfoCache.get(uid);
        if (cached != null) return cached;
        AppInfo info = new AppInfo();
        PackageManager pm = getPackageManager();
        String[] packages = uid >= 10000 ? pm.getPackagesForUid(uid) : null;
        if (packages != null && packages.length > 0) {
            info.packageName = packages[0];
            info.key = packages[0];
            try {
                ApplicationInfo ai = pm.getApplicationInfo(packages[0], 0);
                info.label = pm.getApplicationLabel(ai);
                info.icon = pm.getApplicationIcon(ai);
            } catch (Exception e) {
                info.label = packages[0];
            }
        } else if (uid >= 0 && uid < 10000) {
            info.key = "android";
            info.packageName = "android (" + (uidName == null ? uid : uidName) + ")";
            info.label = getString(R.string.logcat_system);
            try {
                info.icon = pm.getApplicationIcon("android");
            } catch (Exception ignored) {
            }
        } else {
            info.key = "uid:" + (uidName == null ? uid : uidName);
            info.packageName = uidName == null ? "uid " + uid : uidName;
            info.label = info.packageName;
        }
        if (info.icon == null) info.icon = ContextCompat.getDrawable(this, R.drawable.ic_mtrl_bug_report);
        appInfoCache.put(uid, info);
        return info;
    }

    private void rebuildVisible() {
        visibleGroups.clear();
        visibleEntries.clear();
        for (Group group : groups.values()) {
            List<Entry> entries;
            if (query.isEmpty() || group.matches(query)) {
                entries = group.entries;
            } else {
                entries = new ArrayList<>();
                for (Entry entry : group.entries) if (entry.matches(query)) entries.add(entry);
            }
            if (entries.isEmpty()) continue;
            visibleGroups.add(group);
            visibleEntries.put(group, entries);
        }
        visibleGroups.sort((a, b) -> Long.compare(b.lastUpdate, a.lastUpdate));
        adapter.notifyDataSetChanged();
        binding.empty.setVisibility(visibleGroups.isEmpty() ? View.VISIBLE : View.GONE);
        binding.empty.setText(running || !query.isEmpty() ? R.string.logcat_empty : R.string.logcat_waiting);
    }

    private boolean onLongClick(AdapterView<?> parent, View view, int position, long id) {
        long packed = binding.list.getExpandableListPosition(position);
        int type = ExpandableListView.getPackedPositionType(packed);
        int groupPosition = ExpandableListView.getPackedPositionGroup(packed);
        if (type == ExpandableListView.PACKED_POSITION_TYPE_CHILD) {
            Entry entry = adapter.getChild(groupPosition, ExpandableListView.getPackedPositionChild(packed));
            copyOrExplain(entry.group.info.packageName, entry.group.info.packageName + "\n" + entry.time + " " + entry.level + "/" + entry.tag + ":\n" + entry.message);
            return true;
        } else if (type == ExpandableListView.PACKED_POSITION_TYPE_GROUP) {
            Group group = adapter.getGroup(groupPosition);
            StringBuilder sb = new StringBuilder(group.info.packageName);
            for (Entry entry : visibleEntries.get(group)) {
                sb.append("\n\n").append(entry.time).append(' ').append(entry.level).append('/').append(entry.tag).append(":\n").append(entry.message);
            }
            copyOrExplain(group.info.packageName, sb.toString());
            return true;
        }
        return false;
    }

    private void copyOrExplain(String packageName, String text) {
        // Sketchware Arena: crash analysis + one-tap fix for the apps made with Sketchware
        boolean crash = pro.sketchware.ai.AiCrash.looksLikeCrash(text);
        String[] options = crash
                ? new String[]{getString(R.string.logcat_copy), getString(R.string.ai_explain_log), getString(R.string.ai_crash_title)}
                : new String[]{getString(R.string.logcat_copy), getString(R.string.ai_explain_log)};
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setItems(options, (d, which) -> {
                    if (which == 0) copy(text);
                    else if (which == 1) pro.sketchware.ai.AiAssistant.explain(this, getString(R.string.ai_log), text, null);
                    else pro.sketchware.ai.AiCrash.analyze(this, pro.sketchware.ai.AiCrash.projectOfPackage(packageName), text);
                })
                .show();
    }

    private void copy(String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("logcat", text));
        SketchwareUtil.toast(getString(R.string.logcat_copied));
    }

    private static int levelColor(char level) {
        return switch (level) {
            case 'F', 'A' -> 0xFF8E24AA;
            case 'E' -> RED;
            case 'W' -> 0xFFFB8C00;
            case 'I' -> GREEN;
            default -> 0xFF757575;
        };
    }

    // ------------------------------------------------------------------ model

    private static final class AppInfo {
        String key;
        String packageName;
        CharSequence label;
        Drawable icon;
    }

    private static final class Group {
        final AppInfo info;
        final ArrayList<Entry> entries = new ArrayList<>();
        final long id;
        long lastUpdate;

        Group(AppInfo info) {
            this.info = info;
            id = info.key.hashCode() & 0xFFFFFFFFL;
        }

        boolean matches(String q) {
            return info.packageName.toLowerCase(Locale.ROOT).contains(q)
                    || info.label.toString().toLowerCase(Locale.ROOT).contains(q);
        }
    }

    private static final class Entry {
        final long id;
        final String time;
        final char level;
        final String tag;
        final int pid;
        final StringBuilder message;
        final Group group;

        Entry(long id, LogcatReader.Line line, Group group) {
            this.id = id;
            time = line.time;
            level = line.level;
            tag = line.tag;
            pid = line.pid;
            message = new StringBuilder(line.message);
            this.group = group;
        }

        boolean matches(String q) {
            return tag.toLowerCase(Locale.ROOT).contains(q) || message.toString().toLowerCase(Locale.ROOT).contains(q);
        }

        String firstLine() {
            int newline = message.indexOf("\n");
            return newline < 0 ? message.toString() : message.substring(0, newline);
        }
    }

    private final class Adapter extends BaseExpandableListAdapter {

        @Override
        public int getGroupCount() {
            return visibleGroups.size();
        }

        @Override
        public int getChildrenCount(int groupPosition) {
            List<Entry> entries = visibleEntries.get(visibleGroups.get(groupPosition));
            return entries == null ? 0 : entries.size();
        }

        @Override
        public Group getGroup(int groupPosition) {
            return visibleGroups.get(groupPosition);
        }

        @Override
        public Entry getChild(int groupPosition, int childPosition) {
            return visibleEntries.get(visibleGroups.get(groupPosition)).get(childPosition);
        }

        @Override
        public long getGroupId(int groupPosition) {
            return visibleGroups.get(groupPosition).id;
        }

        @Override
        public long getChildId(int groupPosition, int childPosition) {
            return getChild(groupPosition, childPosition).id;
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }

        @Override
        public View getGroupView(int groupPosition, boolean isExpanded, View convertView, ViewGroup parent) {
            ItemLogcatGroupBinding item = convertView == null
                    ? ItemLogcatGroupBinding.inflate(getLayoutInflater(), parent, false)
                    : ItemLogcatGroupBinding.bind(convertView);
            Group group = getGroup(groupPosition);
            List<Entry> entries = visibleEntries.get(group);
            item.icon.setImageDrawable(group.info.icon);
            item.name.setText(group.info.label);
            item.packageName.setText(group.info.packageName);
            item.lastError.setText(entries == null || entries.isEmpty() ? "" : entries.get(0).tag + ": " + entries.get(0).firstLine());
            item.count.setText(String.valueOf(entries == null ? 0 : entries.size()));
            item.arrow.setRotation(isExpanded ? 90 : 0);
            return item.getRoot();
        }

        @Override
        public View getChildView(int groupPosition, int childPosition, boolean isLastChild, View convertView, ViewGroup parent) {
            ItemLogcatEntryBinding item = convertView == null
                    ? ItemLogcatEntryBinding.inflate(getLayoutInflater(), parent, false)
                    : ItemLogcatEntryBinding.bind(convertView);
            Entry entry = getChild(groupPosition, childPosition);
            boolean expanded = expandedEntries.contains(entry.id);
            item.level.setText(String.valueOf(entry.level));
            item.level.setBackgroundColor(levelColor(entry.level));
            item.meta.setText(entry.time + "  " + entry.tag + "  pid " + entry.pid);
            item.message.setText(entry.firstLine());
            item.message.setMaxLines(expanded ? Integer.MAX_VALUE : 2);
            String rest = entry.message.length() > entry.firstLine().length()
                    ? entry.message.substring(entry.firstLine().length() + 1) : "";
            item.details.setText(rest);
            item.details.setVisibility(expanded && !rest.isEmpty() ? View.VISIBLE : View.GONE);
            return item.getRoot();
        }

        @Override
        public boolean isChildSelectable(int groupPosition, int childPosition) {
            return true;
        }
    }
}
