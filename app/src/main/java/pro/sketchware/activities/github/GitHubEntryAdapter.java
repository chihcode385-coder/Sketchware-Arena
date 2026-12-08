package pro.sketchware.activities.github;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.databinding.ItemGithubEntryBinding;

/** List of repositories / files of the GitHub pages. */
public class GitHubEntryAdapter extends RecyclerView.Adapter<GitHubEntryAdapter.Holder> {

    public static final class Entry {
        public final String title;
        public final String subtitle;
        public final String meta;
        @DrawableRes
        public final int icon;
        @Nullable
        public final String imageUrl;
        public final Object data;

        public Entry(String title, String subtitle, String meta, @DrawableRes int icon, @Nullable String imageUrl, Object data) {
            this.title = title;
            this.subtitle = subtitle;
            this.meta = meta;
            this.icon = icon;
            this.imageUrl = imageUrl;
            this.data = data;
        }
    }

    public interface Listener {
        void onClick(Entry entry);

        void onLongClick(Entry entry);

        /** The round image (owner avatar) of an entry was tapped. */
        default void onImageClick(Entry entry) {
            onClick(entry);
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Listener listener;

    public GitHubEntryAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submit(List<Entry> list) {
        entries.clear();
        entries.addAll(list);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemGithubEntryBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Entry entry = entries.get(position);
        holder.binding.title.setText(entry.title);
        holder.binding.subtitle.setText(entry.subtitle);
        holder.binding.subtitle.setVisibility(entry.subtitle == null || entry.subtitle.isEmpty() ? View.GONE : View.VISIBLE);
        holder.binding.meta.setText(entry.meta);
        holder.binding.meta.setVisibility(entry.meta == null || entry.meta.isEmpty() ? View.GONE : View.VISIBLE);
        if (entry.imageUrl != null) {
            holder.binding.icon.setPadding(0, 0, 0, 0);
            Glide.with(holder.binding.icon).load(entry.imageUrl).circleCrop().placeholder(entry.icon).into(holder.binding.icon);
            holder.binding.icon.setOnClickListener(v -> listener.onImageClick(entry));
        } else {
            Glide.with(holder.binding.icon).clear(holder.binding.icon);
            int padding = (int) (6 * holder.binding.icon.getResources().getDisplayMetrics().density);
            holder.binding.icon.setPadding(padding, padding, padding, padding);
            holder.binding.icon.setImageResource(entry.icon);
            holder.binding.icon.setOnClickListener(null);
            holder.binding.icon.setClickable(false);
        }
        holder.binding.getRoot().setOnClickListener(v -> listener.onClick(entry));
        holder.binding.getRoot().setOnLongClickListener(v -> {
            listener.onLongClick(entry);
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return entries.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ItemGithubEntryBinding binding;

        Holder(ItemGithubEntryBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
