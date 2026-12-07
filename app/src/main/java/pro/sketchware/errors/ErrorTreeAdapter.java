package pro.sketchware.errors;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.ThemeUtils;

/**
 * Expandable tree of build errors: file / screen → event or More Block → error.
 * Groups are ordered Activities, layouts, manifest, custom files, Gradle files, generated code, general;
 * errors are ordered by line.
 */
public class ErrorTreeAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    public interface Listener {
        void onOpen(Node node);

        void onLongPress(Node node);
    }

    public static final class Node {
        public final int depth;
        public final String title;
        public String subtitle;
        public final int icon;
        public boolean expanded = true;
        public final List<Node> children = new ArrayList<>();
        public BuildErrorParser.BuildError error;
        public ErrorLocator.Location location;
        int errors;
        int warnings;
        int sortOrder;
        int firstLine = Integer.MAX_VALUE;

        Node(int depth, String title, String subtitle, int icon) {
            this.depth = depth;
            this.title = title;
            this.subtitle = subtitle;
            this.icon = icon;
        }

        public boolean isError() {
            return error != null;
        }
    }

    private final List<Node> roots = new ArrayList<>();
    private final List<Node> visible = new ArrayList<>();
    private final Listener listener;

    public ErrorTreeAdapter(Listener listener) {
        this.listener = listener;
    }

    public List<Node> getRoots() {
        return roots;
    }

    /** Builds the tree from the parsed errors. */
    public void setErrors(List<BuildErrorParser.BuildError> errors, ErrorLocator locator) {
        roots.clear();
        Map<String, Node> groups = new LinkedHashMap<>();
        Map<String, Node> events = new LinkedHashMap<>();
        for (BuildErrorParser.BuildError e : errors) {
            ErrorLocator.Location loc = locator.locate(e);
            Node group = groups.get(loc.groupKey);
            if (group == null) {
                group = new Node(0, loc.groupTitle, loc.groupSubtitle, loc.groupIcon);
                group.sortOrder = loc.groupOrder * 10000 + groups.size();
                groups.put(loc.groupKey, group);
                roots.add(group);
            }
            Node parent = group;
            if (loc.eventKey != null) {
                String key = loc.groupKey + "|" + loc.eventKey;
                Node ev = events.get(key);
                if (ev == null) {
                    boolean isMoreBlock = loc.eventKey.endsWith(":moreBlock");
                    boolean isCode = loc.eventKey.startsWith("code:");
                    ev = new Node(1, loc.eventTitle, null,
                            isCode ? R.drawable.ic_mtrl_frame_source : (isMoreBlock ? R.drawable.ic_mtrl_block : R.drawable.ic_mtrl_code));
                    ev.location = loc;
                    events.put(key, ev);
                    group.children.add(ev);
                }
                parent = ev;
            }
            Node leaf = new Node(parent.depth + 1, e.message, null, R.drawable.ic_mtrl_warning);
            leaf.error = e;
            leaf.location = loc;
            parent.children.add(leaf);
            for (Node n = parent; n != null; n = n == group ? null : group) {
                if (e.severity == BuildErrorParser.Severity.ERROR) n.errors++;
                else n.warnings++;
                if (e.line > 0) n.firstLine = Math.min(n.firstLine, e.line);
            }
        }
        Comparator<Node> byLine = Comparator
                .comparingInt((Node n) -> n.error != null && n.error.severity == BuildErrorParser.Severity.WARNING ? 1 : 0)
                .thenComparingInt(n -> n.error != null ? (n.error.line > 0 ? n.error.line : Integer.MAX_VALUE) : n.firstLine)
                .thenComparingInt(n -> n.error != null ? n.error.order : 0);
        roots.sort(Comparator.comparingInt(n -> n.sortOrder));
        for (Node g : roots) {
            g.children.sort(byLine);
            for (Node c : g.children) c.children.sort(byLine);
            g.subtitle = summary(g) + (g.subtitle == null || g.subtitle.isEmpty() ? "" : " · " + g.subtitle);
        }
        // Collapse big trees except the first group
        if (errors.size() > 30) for (int i = 1; i < roots.size(); i++) roots.get(i).expanded = false;
        rebuild();
    }

    private static String summary(Node n) {
        StringBuilder sb = new StringBuilder();
        if (n.errors > 0) sb.append(n.errors).append(n.errors == 1 ? " error" : " errors");
        if (n.warnings > 0) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(n.warnings).append(n.warnings == 1 ? " warning" : " warnings");
        }
        return sb.toString();
    }

    public void setAllExpanded(boolean expanded) {
        for (Node g : roots) {
            g.expanded = expanded;
            for (Node c : g.children) c.expanded = expanded;
        }
        rebuild();
    }

    private void rebuild() {
        visible.clear();
        for (Node r : roots) add(r);
        notifyDataSetChanged();
    }

    private void add(Node n) {
        visible.add(n);
        if (n.expanded) for (Node c : n.children) add(c);
    }

    @Override
    public int getItemViewType(int position) {
        return visible.get(position).isError() ? 1 : 0;
    }

    @Override
    public int getItemCount() {
        return visible.size();
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        Context c = parent.getContext();
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(viewType == 1 ? Gravity.TOP : Gravity.CENTER_VERTICAL);
        row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TypedValue ripple = new TypedValue();
        c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        int pad = dp(c, 10);
        row.setPadding(pad, pad, dp(c, 16), pad);

        ImageView chevron = new ImageView(c);
        chevron.setImageResource(R.drawable.ic_mtrl_chevron_right_24);
        chevron.setImageTintList(ColorStateList.valueOf(ThemeUtils.getColor(c, R.attr.colorOnSurfaceVariant)));
        row.addView(chevron, new LinearLayout.LayoutParams(dp(c, 22), dp(c, 22)));

        ImageView icon = new ImageView(c);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(c, 22), dp(c, 22));
        iconLp.setMarginStart(dp(c, 4));
        iconLp.setMarginEnd(dp(c, 12));
        row.addView(icon, iconLp);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(c);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, viewType == 1 ? 14 : 15);
        title.setTextColor(ThemeUtils.getColor(c, R.attr.colorOnSurface));
        texts.addView(title);
        TextView subtitle = new TextView(c);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitle.setTextColor(ThemeUtils.getColor(c, R.attr.colorOnSurfaceVariant));
        texts.addView(subtitle);
        TextView code = new TextView(c);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        code.setTextColor(ThemeUtils.getColor(c, R.attr.colorOnSurfaceVariant));
        code.setBackgroundColor(ThemeUtils.getColor(c, R.attr.colorSurfaceContainerHigh));
        code.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        code.setMaxLines(3);
        code.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        codeLp.topMargin = dp(c, 4);
        texts.addView(code, codeLp);

        TextView badge = new TextView(c);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 2));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginStart(dp(c, 8));
        row.addView(badge, badgeLp);
        return new Holder(row, chevron, icon, title, subtitle, code, badge);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int position) {
        Holder holder = (Holder) h;
        Node n = visible.get(position);
        Context c = holder.itemView.getContext();
        holder.itemView.setPaddingRelative(dp(c, 8 + n.depth * 18), holder.itemView.getPaddingTop(),
                holder.itemView.getPaddingEnd(), holder.itemView.getPaddingBottom());
        holder.icon.setImageResource(n.icon);
        if (n.isError()) {
            boolean warning = n.error.severity == BuildErrorParser.Severity.WARNING;
            int color = warning ? 0xFFF9A825 : ThemeUtils.getColor(c, R.attr.colorError);
            holder.icon.setImageTintList(ColorStateList.valueOf(color));
            holder.chevron.setVisibility(View.INVISIBLE);
            ErrorLocator.Location loc = n.location;
            StringBuilder sub = new StringBuilder();
            if (n.error.line > 0) sub.append("Line ").append(n.error.line);
            if (loc.kind == ErrorLocator.Kind.BLOCK && loc.blockText != null) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append("Block: ").append(loc.blockText);
            }
            String action = actionLabel(loc);
            if (action != null) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(action);
            }
            holder.title.setText(n.error.message);
            holder.title.setMaxLines(6);
            holder.title.setTypeface(Typeface.DEFAULT);
            holder.subtitle.setText(sub);
            holder.subtitle.setVisibility(sub.length() == 0 ? View.GONE : View.VISIBLE);
            String code = loc.codeLine != null && !loc.codeLine.isEmpty() ? loc.codeLine : firstCodeLine(n.error.detail);
            holder.code.setText(code);
            holder.code.setVisibility(code == null || code.isEmpty() ? View.GONE : View.VISIBLE);
            holder.badge.setVisibility(View.GONE);
        } else {
            holder.icon.setImageTintList(ColorStateList.valueOf(ThemeUtils.getColor(c, n.depth == 0 ? R.attr.colorPrimary : R.attr.colorOnSurfaceVariant)));
            holder.chevron.setVisibility(View.VISIBLE);
            holder.chevron.setRotation(n.expanded ? 90 : 0);
            holder.title.setText(n.title);
            holder.title.setMaxLines(2);
            holder.title.setTypeface(n.depth == 0 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            holder.subtitle.setText(n.depth == 0 ? n.subtitle : summary(n));
            holder.subtitle.setVisibility(View.VISIBLE);
            holder.code.setVisibility(View.GONE);
            int count = n.errors + n.warnings;
            holder.badge.setText(String.valueOf(count));
            holder.badge.setTextColor(ThemeUtils.getColor(c, n.errors > 0 ? R.attr.colorOnErrorContainer : R.attr.colorOnSurfaceVariant));
            holder.badge.setBackgroundColor(ThemeUtils.getColor(c, n.errors > 0 ? R.attr.colorErrorContainer : R.attr.colorSurfaceContainerHigh));
            holder.badge.setVisibility(View.VISIBLE);
        }
        holder.itemView.setOnClickListener(v -> {
            if (n.isError()) {
                listener.onOpen(n);
            } else {
                n.expanded = !n.expanded;
                rebuild();
            }
        });
        holder.itemView.setOnLongClickListener(v -> {
            listener.onLongPress(n);
            return true;
        });
    }

    static String actionLabel(ErrorLocator.Location loc) {
        return switch (loc.kind) {
            case BLOCK -> "tap to open the block";
            case EVENT -> "moreBlock".equals(loc.event) ? "tap to open the More Block" : "tap to open the event";
            case ACTIVITY_SOURCE, SOURCE -> "tap to view the code";
            case LAYOUT -> "tap to open the layout";
            case MANIFEST -> "tap to open the manifest";
            case CUSTOM_FILE, GRADLE_FILE -> "tap to edit the file";
            default -> null;
        };
    }

    private static String firstCodeLine(String detail) {
        if (detail == null || detail.isEmpty()) return null;
        for (String l : detail.split("\n")) {
            String t = l.trim();
            if (!t.isEmpty() && !t.matches("\\^+")) return t;
        }
        return null;
    }

    private static int dp(Context c, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final ImageView chevron;
        final ImageView icon;
        final TextView title;
        final TextView subtitle;
        final TextView code;
        final TextView badge;

        Holder(View itemView, ImageView chevron, ImageView icon, TextView title, TextView subtitle, TextView code, TextView badge) {
            super(itemView);
            this.chevron = chevron;
            this.icon = icon;
            this.title = title;
            this.subtitle = subtitle;
            this.code = code;
            this.badge = badge;
        }
    }
}
