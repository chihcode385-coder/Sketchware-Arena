package pro.sketchware.activities.blocksmanager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import mod.hey.studios.util.Helper;
import pro.sketchware.utility.GsonUtils;

/**
 * The saved chats of the AI Block chat: one JSON file per chat in {@code ai_block_chats/} next to the blocks file.
 * Every block made or changed in a chat keeps the chat's id ({@link AiBlockChatActivity#KEY_AI_CHAT}), so opening
 * the block in the chat again shows its conversation, the blocks of that chat and the AI's context.
 */
final class BlockChatStore {

    private BlockChatStore() {
    }

    @NonNull
    static File dir(@NonNull String blocksPath) {
        File parent = new File(blocksPath).getAbsoluteFile().getParentFile();
        return new File(parent == null ? new File(".") : parent, "ai_block_chats");
    }

    @NonNull
    static File file(@NonNull String blocksPath, @NonNull String id) {
        String safe = id.replaceAll("[^A-Za-z0-9_-]", "");
        return new File(dir(blocksPath), (safe.isEmpty() ? "chat" : safe) + ".json");
    }

    @Nullable
    static HashMap<String, Object> read(@NonNull File file) {
        try {
            if (!file.isFile()) return null;
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return null;
            return GsonUtils.getGson().fromJson(text, Helper.TYPE_MAP.getType());
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean write(@NonNull File file, @NonNull Map<String, Object> chat) {
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return false;
            byte[] data = GsonUtils.getGson().toJson(chat).getBytes(StandardCharsets.UTF_8);
            File tmp = new File(file.getPath() + ".tmp");
            Files.write(tmp.toPath(), data);
            if (!tmp.renameTo(file)) {
                Files.write(file.toPath(), data);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The saved chats, the newest first. */
    @NonNull
    static List<File> list(@NonNull String blocksPath) {
        File[] files = dir(blocksPath).listFiles((d, name) -> name.endsWith(".json"));
        List<File> list = new ArrayList<>(files == null ? new ArrayList<>() : Arrays.asList(files));
        list.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return list;
    }

    static String string(@Nullable Map<String, Object> map, String key) {
        Object v = map == null ? null : map.get(key);
        return v == null ? "" : v.toString();
    }

    static long number(@Nullable Map<String, Object> map, String key) {
        Object v = map == null ? null : map.get(key);
        if (v instanceof Number n) return n.longValue();
        try {
            return v == null ? 0 : (long) Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @NonNull
    static List<Map<String, Object>> maps(@Nullable Map<String, Object> map, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        Object v = map == null ? null : map.get(key);
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    HashMap<String, Object> copy = new HashMap<>();
                    for (Map.Entry<?, ?> e : m.entrySet()) copy.put(String.valueOf(e.getKey()), e.getValue());
                    out.add(copy);
                }
            }
        }
        return out;
    }

    @NonNull
    static List<String> strings(@Nullable Map<String, Object> map, String key) {
        List<String> out = new ArrayList<>();
        Object v = map == null ? null : map.get(key);
        if (v instanceof List<?> list) for (Object o : list) if (o != null) out.add(o.toString());
        return out;
    }
}
