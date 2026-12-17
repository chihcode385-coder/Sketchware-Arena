package pro.sketchware.git;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The Git working tree of a Sketchware project ({@code .sketchware/git/<sc_id>/}) and the project files it mirrors.
 * The layout doesn't depend on the project id, so a repository can be cloned into any project:
 * <pre>
 *   project                      ← mysc/list/&lt;sc_id&gt;/project  (decrypted JSON, keys sorted, without sc_id)
 *   data/logic, data/view, ...   ← data/&lt;sc_id&gt;/logic ...    (decrypted text, so Git can diff and merge them)
 *   data/files/...               ← data/&lt;sc_id&gt;/files/...  (Java / Kotlin / XML / resources as they are)
 *   resources/images/...         ← resources/images/&lt;sc_id&gt;/... (and sounds, fonts, icons)
 * </pre>
 * Pure Java (no Android APIs) so it can be tested on the JVM.
 */
public final class GitProjectFiles {

    public static final long MAX_FILE_SIZE = 25L * 1024 * 1024;
    static final String[] RESOURCE_FOLDERS = {"images", "sounds", "fonts", "icons"};
    static final String[] ENCRYPTED = {"file", "library", "logic", "resource", "view"};
    /** Top-level entries of the working tree that belong to the project (everything else is left alone). */
    static final List<String> MANAGED = Arrays.asList("project", "data", "resources");

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private GitProjectFiles() {
    }

    // ------------------------------------------------------------------ mapping

    /** Project files: path in the repository → file under the Sketchware root. */
    public static Map<String, File> projectFiles(File sketchwareRoot, String scId) {
        Map<String, File> out = new TreeMap<>();
        collect(new File(sketchwareRoot, "data/" + scId), "data", out);
        for (String folder : RESOURCE_FOLDERS) {
            collect(new File(sketchwareRoot, "resources/" + folder + "/" + scId), "resources/" + folder, out);
        }
        File project = new File(sketchwareRoot, "mysc/list/" + scId + "/project");
        if (project.isFile()) out.put("project", project);
        return out;
    }

    /** The project file a repository path belongs to (null if the path isn't part of a project). */
    public static File projectFile(File sketchwareRoot, String scId, String repoPath) {
        if (repoPath.equals("project")) return new File(sketchwareRoot, "mysc/list/" + scId + "/project");
        if (repoPath.startsWith("data/")) {
            return new File(sketchwareRoot, "data/" + scId + "/" + repoPath.substring("data/".length()));
        }
        for (String folder : RESOURCE_FOLDERS) {
            String prefix = "resources/" + folder + "/";
            if (repoPath.startsWith(prefix)) {
                return new File(sketchwareRoot, prefix + scId + "/" + repoPath.substring(prefix.length()));
            }
        }
        return null;
    }

    private static void collect(File dir, String rel, Map<String, File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children);
        for (File child : children) {
            String childRel = rel + "/" + child.getName();
            if (child.isDirectory()) {
                if (child.getName().equals(".git")) continue;
                collect(child, childRel, out);
            } else if (child.isFile() && child.length() <= MAX_FILE_SIZE) {
                out.put(childRel, child);
            }
        }
    }

    /** Files of the working tree that belong to the project: repository path → file. */
    public static Map<String, File> workTreeFiles(File workTree) {
        Map<String, File> out = new TreeMap<>();
        File project = new File(workTree, "project");
        if (project.isFile()) out.put("project", project);
        collect(new File(workTree, "data"), "data", out);
        for (String folder : RESOURCE_FOLDERS) collect(new File(workTree, "resources/" + folder), "resources/" + folder, out);
        return out;
    }

    public static boolean isEncrypted(String repoPath) {
        if (repoPath.equals("project")) return true;
        if (!repoPath.startsWith("data/")) return false;
        String name = repoPath.substring("data/".length());
        if (name.contains("/")) return false;
        for (String e : ENCRYPTED) if (e.equals(name)) return true;
        return false;
    }

    // ------------------------------------------------------------------ project → working tree

    /**
     * Writes the project into the working tree (only files whose content changed are rewritten) and removes the
     * files the project doesn't have anymore.
     *
     * @return number of files written or deleted
     */
    public static int exportProject(File sketchwareRoot, String scId, File workTree) throws IOException {
        Map<String, File> files = projectFiles(sketchwareRoot, scId);
        int changes = 0;
        for (Map.Entry<String, File> e : files.entrySet()) {
            byte[] raw = Files.readAllBytes(e.getValue().toPath());
            byte[] content = toRepository(e.getKey(), raw);
            if (writeIfChanged(new File(workTree, e.getKey()), content)) changes++;
        }
        for (Map.Entry<String, File> e : workTreeFiles(workTree).entrySet()) {
            if (!files.containsKey(e.getKey()) && e.getValue().delete()) changes++;
        }
        deleteEmptyDirs(new File(workTree, "data"));
        deleteEmptyDirs(new File(workTree, "resources"));
        return changes;
    }

    /** Repository content of a project file: encrypted files are decrypted, the project JSON is normalized. */
    static byte[] toRepository(String repoPath, byte[] raw) {
        if (!isEncrypted(repoPath)) return raw;
        String plain = decrypt(raw);
        if (plain == null) return raw;
        if (repoPath.equals("project")) plain = normalizeProjectJson(plain);
        return plain.getBytes(StandardCharsets.UTF_8);
    }

    /** Sorted keys, one per line, without the project id (it differs between devices). */
    static String normalizeProjectJson(String json) {
        try {
            JsonElement element = JsonParser.parseString(json);
            if (!element.isJsonObject()) return json;
            JsonObject sorted = new JsonObject();
            TreeMap<String, JsonElement> entries = new TreeMap<>();
            for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet()) entries.put(e.getKey(), e.getValue());
            entries.remove("sc_id");
            for (Map.Entry<String, JsonElement> e : entries.entrySet()) sorted.add(e.getKey(), e.getValue());
            return PRETTY.toJson(sorted) + "\n";
        } catch (Exception e) {
            return json;
        }
    }

    // ------------------------------------------------------------------ working tree → project

    /**
     * Writes the working tree into the project (encrypting what Sketchware stores encrypted, with this project's id
     * in the project JSON) and deletes the project files the working tree doesn't have.
     *
     * @return number of project files written or deleted
     */
    public static int importProject(File sketchwareRoot, String scId, File workTree) throws IOException {
        Map<String, File> tree = workTreeFiles(workTree);
        if (!tree.containsKey("project")) throw new IOException("Not a Sketchware project repository (no \"project\" file)");
        /* Prepare everything first so a broken file never leaves a half-written project */
        Map<File, byte[]> writes = new TreeMap<>();
        for (Map.Entry<String, File> e : tree.entrySet()) {
            File target = projectFile(sketchwareRoot, scId, e.getKey());
            if (target == null) continue;
            writes.put(target, toProject(e.getKey(), Files.readAllBytes(e.getValue().toPath()), scId));
        }
        int changes = 0;
        for (Map.Entry<String, File> e : projectFiles(sketchwareRoot, scId).entrySet()) {
            if (!tree.containsKey(e.getKey()) && e.getValue().delete()) changes++;
        }
        for (Map.Entry<File, byte[]> e : writes.entrySet()) {
            if (writeIfChanged(e.getKey(), e.getValue())) changes++;
        }
        return changes;
    }

    static byte[] toProject(String repoPath, byte[] content, String scId) throws IOException {
        if (!isEncrypted(repoPath)) return content;
        /* already encrypted (e.g. a file the export couldn't decrypt): keep it */
        if (decrypt(content) != null) return content;
        String text = new String(content, StandardCharsets.UTF_8);
        if (repoPath.equals("project")) {
            try {
                JsonObject json = JsonParser.parseString(text).getAsJsonObject();
                json.addProperty("sc_id", scId);
                text = COMPACT.toJson(json);
            } catch (Exception e) {
                throw new IOException("The project file isn't valid JSON: " + e.getMessage());
            }
        }
        return encrypt(text.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ helpers

    static boolean writeIfChanged(File target, byte[] content) throws IOException {
        if (target.isFile() && target.length() == content.length && Arrays.equals(Files.readAllBytes(target.toPath()), content)) {
            return false;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Couldn't create " + parent);
        Files.write(target.toPath(), content);
        return true;
    }

    private static void deleteEmptyDirs(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) if (c.isDirectory()) deleteEmptyDirs(c);
        String[] left = dir.list();
        if (left != null && left.length == 0) dir.delete();
    }

    private static Cipher cipher(int mode) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        byte[] key = "sketchwaresecure".getBytes(StandardCharsets.UTF_8);
        cipher.init(mode, new SecretKeySpec(key, "AES"), new IvParameterSpec(key));
        return cipher;
    }

    /** The decrypted text, null if {@code data} isn't Sketchware-encrypted text. */
    public static String decrypt(byte[] data) {
        if (data.length == 0 || data.length % 16 != 0) return null;
        try {
            byte[] plain = cipher(Cipher.DECRYPT_MODE).doFinal(data);
            /* a wrong key / plain input decrypts to garbage (or fails): accept only clean UTF-8 text */
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(plain)).toString();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') return null;
            }
            return text;
        } catch (Exception e) {
            return null;
        }
    }

    public static byte[] encrypt(byte[] data) throws IOException {
        try {
            return cipher(Cipher.ENCRYPT_MODE).doFinal(data);
        } catch (Exception e) {
            throw new IOException("Couldn't encrypt: " + e.getMessage());
        }
    }
}
