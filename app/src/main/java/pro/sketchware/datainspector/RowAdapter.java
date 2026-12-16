package pro.sketchware.datainspector;

import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/** A simple list of two-line rows (title, subtitle) used by the inspector's screens. */
final class RowAdapter extends RecyclerView.Adapter<RowAdapter.Holder> {

    static final class Row {
        CharSequence title = "";
        @Nullable
        CharSequence subtitle;
        int indent;
        boolean header, highlight, dimmed, warning, mono;
        @Nullable
        Runnable click, longClick;

        Row(CharSequence title, @Nullable CharSequence subtitle) {
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView subtitle;

        Holder(LinearLayout view, TextView title, TextView subtitle) {
            super(view);
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    private List<Row> rows = new ArrayList<>();

    void setRows(List<Row> rows) {
        this.rows = rows;
        notifyDataSetChanged();
    }

    private static int dp(View view, float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, view.getResources().getDisplayMetrics());
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LinearLayout layout = new LinearLayout(parent.getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TypedValue ripple = new TypedValue();
        parent.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        layout.setBackgroundResource(ripple.resourceId);
        TextView title = new TextView(parent.getContext());
        title.setTextSize(14);
        TextView subtitle = new TextView(parent.getContext());
        subtitle.setTextSize(12);
        subtitle.setMaxLines(4);
        subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        layout.addView(title);
        layout.addView(subtitle);
        return new Holder(layout, title, subtitle);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Row row = rows.get(position);
        View item = holder.itemView;
        int top = row.header && position > 0 ? dp(item, 14) : dp(item, 7);
        item.setPadding(dp(item, 16) + dp(item, 16) * Math.min(row.indent, 20), top, dp(item, 16), dp(item, 7));
        holder.title.setText(row.title);
        int color = MaterialColors.getColor(item, com.google.android.material.R.attr.colorOnSurface);
        if (row.warning) color = MaterialColors.getColor(item, androidx.appcompat.R.attr.colorError);
        else if (row.highlight) color = MaterialColors.getColor(item, androidx.appcompat.R.attr.colorPrimary);
        holder.title.setTextColor(color);
        holder.title.setTypeface(row.mono ? Typeface.MONOSPACE : Typeface.DEFAULT, row.header ? Typeface.BOLD : Typeface.NORMAL);
        holder.title.setAlpha(row.dimmed ? 0.65f : 1f);
        holder.subtitle.setVisibility(row.subtitle == null ? View.GONE : View.VISIBLE);
        holder.subtitle.setText(row.subtitle);
        holder.subtitle.setTypeface(row.mono ? Typeface.MONOSPACE : Typeface.DEFAULT);
        item.setOnClickListener(row.click == null ? null : v -> row.click.run());
        item.setOnLongClickListener(row.longClick == null ? null : v -> {
            row.longClick.run();
            return true;
        });
        item.setClickable(row.click != null || row.longClick != null);
        item.setLongClickable(row.longClick != null);
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }
}
