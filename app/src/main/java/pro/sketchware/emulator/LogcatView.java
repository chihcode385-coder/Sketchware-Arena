package pro.sketchware.emulator;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;
import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Live logcat panel: level filter, search, "app only", pause, clear, copy and "analyze with AI". Lines come
 * from a {@link Source} polled on a background thread (the cloud emulator's /logcat, or the local logcat of
 * the BlackBox apps). A crash ("FATAL EXCEPTION") is reported to the {@link CrashListener} once its stack
 * trace is complete.
 */
public class LogcatView extends LinearLayout {

    public interface Source {
        /** New lines since the last call (threadtime format). Called on a background thread. */
        List<String> poll(boolean appOnly) throws Exception;

        /** Whether "app only" can be switched off (all of the device's log). */
        default boolean supportsAppOnly() {
            return true;
        }
    }

    public interface CrashListener {
        void onCrash(String crash);
    }

    public interface AnalyzeListener {
        void onAnalyze(String log);
    }

    private static final int MAX_LINES = 6000;
    private static final String[] LEVELS = {"V", "D", "I", "W", "E"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<String> all = new ArrayList<>();
    private final List<String> shown = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final RecyclerView list;
    private final TextView status;
    private final Chip levelChip;
    private final Chip appOnlyChip;
    private final Chip pauseChip;
    @Nullable
    private Source source;
    @Nullable
    private CrashListener crashListener;
    @Nullable
    private AnalyzeListener analyzeListener;
    @Nullable
    private Runnable closeListener;
    private volatile boolean running;
    private volatile boolean paused;
    private volatile boolean appOnly = true;
    private int minLevel = 0;
    private String search = "";
    private Thread thread;
    private long lastFatalAt = -1;
    private int fatalIndex = -1;

    public LogcatView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, Color.BLACK));

        HorizontalScrollView barScroll = new HorizontalScrollView(context);
        barScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), 0, dp(6), 0);
        barScroll.addView(bar);
        addView(barScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(context);
        title.setText("Logcat");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(4), 0, dp(8), 0);
        bar.addView(title);

        EditText searchBox = new EditText(context);
        searchBox.setHint(R.string.logcat_search);
        searchBox.setSingleLine(true);
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        searchBox.setMinWidth(dp(120));
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                search = s.toString().trim().toLowerCase(Locale.ROOT);
                refilter();
            }
        });
        bar.addView(searchBox, new LayoutParams(dp(140), ViewGroup.LayoutParams.WRAP_CONTENT));

        levelChip = chip(context, bar, "≥ V", v -> {
            minLevel = (minLevel + 1) % LEVELS.length;
            ((Chip) v).setText("≥ " + LEVELS[minLevel]);
            refilter();
        });
        appOnlyChip = chip(context, bar, context.getString(R.string.logcat_app_only), v -> {
            appOnly = ((Chip) v).isChecked();
            synchronized (all) {
                all.clear();
            }
            refilter();
        });
        appOnlyChip.setCheckable(true);
        appOnlyChip.setChecked(true);
        pauseChip = chip(context, bar, context.getString(R.string.logcat_pause), v -> paused = ((Chip) v).isChecked());
        pauseChip.setCheckable(true);

        bar.addView(icon(context, R.drawable.ic_mtrl_clear_all, R.string.logcat_clear, v -> {
            synchronized (all) {
                all.clear();
            }
            fatalIndex = -1;
            refilter();
        }));
        bar.addView(icon(context, R.drawable.ic_mtrl_save, R.string.logcat_copy, v -> {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("logcat", visibleText(4000)));
            SketchwareUtil.toast(context.getString(R.string.logcat_copied));
        }));
        bar.addView(icon(context, R.drawable.ic_mtrl_ai, R.string.logcat_analyze, v -> {
            if (analyzeListener != null) analyzeListener.onAnalyze(visibleText(300));
        }));
        bar.addView(icon(context, R.drawable.ic_mtrl_close, R.string.common_word_close, v -> {
            if (closeListener != null) closeListener.run();
        }));

        status = new TextView(context);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        status.setPadding(dp(10), 0, dp(10), dp(2));
        status.setVisibility(GONE);
        addView(status);

        list = new RecyclerView(context);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(adapter);
        list.setItemAnimator(null);
        addView(list, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    public void setSource(Source source) {
        this.source = source;
        appOnlyChip.setVisibility(source.supportsAppOnly() ? VISIBLE : GONE);
    }

    public void setCrashListener(@Nullable CrashListener listener) {
        crashListener = listener;
    }

    public void setAnalyzeListener(@Nullable AnalyzeListener listener) {
        analyzeListener = listener;
    }

    public void setCloseListener(@Nullable Runnable listener) {
        closeListener = listener;
    }

    /** The newest lines (filtered) as text. */
    public String visibleText(int maxLines) {
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, shown.size() - maxLines);
        for (int i = from; i < shown.size(); i++) sb.append(shown.get(i)).append('\n');
        return sb.toString();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }

    private void start() {
        if (running) return;
        running = true;
        thread = new Thread(() -> {
            int failures = 0;
            while (running) {
                Source s = source;
                if (s != null && !paused) {
                    try {
                        List<String> lines = s.poll(appOnly);
                        failures = 0;
                        if (!lines.isEmpty()) handler.post(() -> add(lines));
                        handler.post(() -> status.setVisibility(GONE));
                    } catch (InterruptedException e) {
                        return;
                    } catch (Exception e) {
                        failures++;
                        String text = e.getMessage() == null ? e.toString() : e.getMessage();
                        handler.post(() -> {
                            status.setText(text);
                            status.setVisibility(VISIBLE);
                        });
                    }
                }
                try {
                    Thread.sleep(failures > 0 ? Math.min(15000, 3000L * failures) : 1200);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "logcat-panel");
        thread.start();
    }

    private void add(List<String> lines) {
        boolean atBottom = !list.canScrollVertically(1);
        synchronized (all) {
            for (String line : lines) {
                all.add(line);
                if (line.contains("FATAL EXCEPTION")) {
                    fatalIndex = all.size() - 1;
                    lastFatalAt = System.currentTimeMillis();
                }
            }
            int extra = all.size() - MAX_LINES;
            if (extra > 0) {
                all.subList(0, extra).clear();
                fatalIndex -= extra;
            }
        }
        int before = shown.size();
        boolean changed = false;
        for (String line : lines) {
            if (matches(line)) {
                shown.add(line);
                changed = true;
            }
        }
        int extraShown = shown.size() - MAX_LINES;
        if (extraShown > 0) {
            shown.subList(0, extraShown).clear();
            adapter.notifyDataSetChanged();
        } else if (changed) {
            adapter.notifyItemRangeInserted(before, shown.size() - before);
        }
        if (atBottom && !shown.isEmpty()) list.scrollToPosition(shown.size() - 1);
        if (lastFatalAt > 0) {
            // the stack trace arrives in pieces: report the crash once it is complete
            handler.removeCallbacks(reportCrash);
            handler.postDelayed(reportCrash, 1800);
        }
    }

    private final Runnable reportCrash = () -> {
        if (lastFatalAt < 0 || fatalIndex < 0) return;
        lastFatalAt = -1;
        StringBuilder crash = new StringBuilder();
        synchronized (all) {
            String first = all.get(Math.min(fatalIndex, all.size() - 1));
            String pid = field(first, 2);
            for (int i = Math.max(0, fatalIndex - 2); i < all.size() && i < fatalIndex + 150; i++) {
                String line = all.get(i);
                if (pid == null || pid.equals(field(line, 2))) crash.append(line).append('\n');
            }
        }
        if (crashListener != null && crash.length() > 0) crashListener.onCrash(crash.toString());
    };

    private void refilter() {
        shown.clear();
        synchronized (all) {
            for (String line : all) if (matches(line)) shown.add(line);
        }
        adapter.notifyDataSetChanged();
        if (!shown.isEmpty()) list.scrollToPosition(shown.size() - 1);
    }

    private boolean matches(String line) {
        if (minLevel > 0) {
            int level = levelIndex(line);
            if (level >= 0 && level < minLevel) return false;
        }
        return search.isEmpty() || line.toLowerCase(Locale.ROOT).contains(search);
    }

    @Nullable
    private static String field(String line, int index) {
        String[] parts = line.trim().split("\\s+", 6);
        return parts.length > index ? parts[index] : null;
    }

    /** V/D/I/W/E (F counts as E), -1 when the line has no level. */
    private static int levelIndex(String line) {
        String level = field(line, 4);
        if (level == null || level.length() != 1) return -1;
        switch (level.charAt(0)) {
            case 'V':
                return 0;
            case 'D':
                return 1;
            case 'I':
                return 2;
            case 'W':
                return 3;
            case 'E':
            case 'F':
            case 'A':
                return 4;
            default:
                return -1;
        }
    }

    private Chip chip(Context context, LinearLayout bar, String text, OnClickListener listener) {
        Chip chip = new Chip(context);
        chip.setText(text);
        chip.setOnClickListener(listener);
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(4));
        bar.addView(chip, lp);
        return chip;
    }

    private ImageButton icon(Context context, int icon, int description, OnClickListener listener) {
        ImageButton button = new ImageButton(context);
        button.setImageResource(icon);
        button.setContentDescription(context.getString(description));
        button.setTooltipText(context.getString(description));
        TypedValue ripple = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        button.setBackgroundResource(ripple.resourceId);
        button.setPadding(dp(8), dp(8), dp(8), dp(8));
        button.setOnClickListener(listener);
        return button;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            TextView text = new TextView(parent.getContext());
            text.setTypeface(Typeface.MONOSPACE);
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            text.setPadding(dp(6), dp(1), dp(6), dp(1));
            text.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerView.ViewHolder(text) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            TextView text = (TextView) holder.itemView;
            String line = shown.get(position);
            text.setText(line);
            int level = levelIndex(line);
            int color;
            if (level == 4) color = 0xFFE53935;
            else if (level == 3) color = 0xFFFB8C00;
            else if (level == 1) color = 0xFF42A5F5;
            else if (level == 0) color = 0xFF9E9E9E;
            else color = MaterialColors.getColor(text, com.google.android.material.R.attr.colorOnSurface);
            text.setTextColor(color);
            text.setOnLongClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) v.getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("logcat", line));
                SketchwareUtil.toast(v.getContext().getString(R.string.logcat_copied));
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }
    }
}
