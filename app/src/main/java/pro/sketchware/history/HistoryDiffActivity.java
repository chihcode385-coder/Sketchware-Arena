package pro.sketchware.history;

import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.color.MaterialColors;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityProjectHistoryBinding;

/** Shows what changed between two versions of a project (or a version and the current files). */
public class HistoryDiffActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    /** Older version id; "" = nothing (everything is new). */
    public static final String EXTRA_OLD = "old";
    /** Newer version id, or {@link #CURRENT}. */
    public static final String EXTRA_NEW = "new";
    public static final String CURRENT = "current";
    private static final int MAX_LINES = 30000;

    private final List<HistoryDiff.Line> lines = new ArrayList<>();
    private ActivityProjectHistoryBinding binding;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityProjectHistoryBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setTitle(R.string.history_changes);
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        binding.fab.setVisibility(View.GONE);
        binding.list.setPadding(0, 0, 0, 0);
        binding.list.setLayoutManager(new LinearLayoutManager(this));
        LineAdapter adapter = new LineAdapter();
        binding.list.setAdapter(adapter);
        binding.progress.setVisibility(View.VISIBLE);

        String scId = getIntent().getStringExtra(EXTRA_SC_ID);
        String oldId = getIntent().getStringExtra(EXTRA_OLD);
        String newId = getIntent().getStringExtra(EXTRA_NEW);
        new Thread(() -> {
            List<HistoryDiff.Line> out = new ArrayList<>();
            HistoryDiff.Stats stats = new HistoryDiff.Stats();
            String subtitle;
            try {
                ProjectHistory.Snapshot older = oldId == null || oldId.isEmpty() ? null : ProjectHistory.get(scId, oldId);
                ProjectHistory.Snapshot newer = CURRENT.equals(newId) ? ProjectHistory.current(scId) : ProjectHistory.get(scId, newId);
                if (newer == null) throw new IllegalStateException("Version not found");
                Map<String, ProjectHistory.Change> changes = ProjectHistory.compare(older, newer);
                for (Map.Entry<String, ProjectHistory.Change> e : changes.entrySet()) {
                    if (out.size() > MAX_LINES) {
                        out.add(new HistoryDiff.Line(HistoryDiff.Type.INFO, getString(R.string.history_diff_truncated)));
                        break;
                    }
                    String path = e.getKey();
                    byte[] a = older == null ? null : ProjectHistory.content(older, path);
                    byte[] b = ProjectHistory.content(newer, path);
                    String ta = a == null ? null : ProjectHistory.readableText(path, a);
                    String tb = b == null ? null : ProjectHistory.readableText(path, b);
                    boolean binary = (a != null && ta == null) || (b != null && tb == null);
                    if (binary) {
                        out.add(new HistoryDiff.Line(HistoryDiff.Type.FILE, ProjectHistory.displayName(path)));
                        out.add(new HistoryDiff.Line(HistoryDiff.Type.INFO, label(e.getValue()) + " · binary"));
                    } else {
                        List<HistoryDiff.Line> fileLines = HistoryDiff.diffFile(path, ta, tb, stats);
                        if (e.getValue() != ProjectHistory.Change.MODIFIED) {
                            fileLines.add(1, new HistoryDiff.Line(HistoryDiff.Type.INFO, label(e.getValue())));
                        }
                        out.addAll(fileLines);
                    }
                }
                if (changes.isEmpty()) out.add(new HistoryDiff.Line(HistoryDiff.Type.INFO, getString(R.string.history_no_changes)));
                DateFormat df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
                String from = older == null ? "∅" : df.format(new Date(older.time));
                String to = newer.live ? getString(R.string.history_current) : df.format(new Date(newer.time));
                subtitle = from + "  →  " + to + "   +" + stats.added + "  −" + stats.removed
                        + "  ·  " + getResources().getQuantityString(R.plurals.history_files, changes.size(), changes.size());
            } catch (Throwable t) {
                out.clear();
                out.add(new HistoryDiff.Line(HistoryDiff.Type.INFO, String.valueOf(t.getMessage() != null ? t.getMessage() : t)));
                subtitle = null;
            }
            String finalSubtitle = subtitle;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                binding.progress.setVisibility(View.GONE);
                binding.toolbar.setSubtitle(finalSubtitle);
                lines.clear();
                lines.addAll(out);
                adapter.notifyDataSetChanged();
            });
        }, "HistoryDiff").start();
    }

    private String label(ProjectHistory.Change change) {
        return switch (change) {
            case ADDED -> getString(R.string.history_file_added);
            case REMOVED -> getString(R.string.history_file_removed);
            default -> getString(R.string.history_file_modified);
        };
    }

    private class LineAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            TextView tv = new TextView(parent.getContext());
            tv.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            tv.setTextIsSelectable(true);
            return new RecyclerView.ViewHolder(tv) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            HistoryDiff.Line line = lines.get(position);
            TextView tv = (TextView) holder.itemView;
            float density = getResources().getDisplayMetrics().density;
            int h = (int) (12 * density);
            int onSurface = MaterialColors.getColor(tv, com.google.android.material.R.attr.colorOnSurface);
            tv.setTextColor(onSurface);
            tv.setBackgroundColor(0);
            tv.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setPadding(h, (int) density, h, (int) density);
            switch (line.type) {
                case FILE -> {
                    tv.setTypeface(Typeface.DEFAULT_BOLD);
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                    tv.setPadding(h, (int) (16 * density), h, (int) (6 * density));
                    tv.setTextColor(MaterialColors.getColor(tv, com.google.android.material.R.attr.colorPrimary));
                    tv.setText(line.text);
                }
                case SECTION -> {
                    tv.setTypeface(Typeface.DEFAULT_BOLD);
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                    tv.setPadding(h, (int) (10 * density), h, (int) (4 * density));
                    tv.setBackgroundColor(MaterialColors.getColor(tv, com.google.android.material.R.attr.colorSurfaceContainerHigh));
                    tv.setText("▸ " + line.text);
                }
                case ADDED -> {
                    tv.setBackgroundColor(0x3326A641);
                    tv.setText("+ " + line.text);
                }
                case REMOVED -> {
                    tv.setBackgroundColor(0x33E5534B);
                    tv.setText("− " + line.text);
                }
                case INFO -> {
                    tv.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
                    tv.setTextColor(MaterialColors.getColor(tv, com.google.android.material.R.attr.colorOutline));
                    tv.setText(line.text);
                }
                default -> tv.setText("  " + line.text);
            }
        }

        @Override
        public int getItemCount() {
            return lines.size();
        }
    }
}
