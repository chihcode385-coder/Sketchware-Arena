package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import mod.hey.studios.project.backup.BackupFactory;
import mod.hey.studios.project.backup.BackupRestoreManager;
import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubActivity;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.activities.main.fragments.projects.ImportAndroidProjectSheet;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Quick share of a project (the .swb file to any app, or a QR code / link to another phone) and importing projects
 * from a .zip / .swb file or a URL.
 */
public final class ProjectShare {

    public static final String SHARE_REPO = "sketchware-share";

    private ProjectShare() {
    }

    public static File shareDir() {
        File d = new File(ProjectMeta.dir(), "share");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static void show(Activity activity, String scId, String name) {
        String[] items = {activity.getString(R.string.pm_share_file), activity.getString(R.string.pm_share_qr)};
        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.pm_share_title, name))
                .setIcon(R.drawable.ic_mtrl_send)
                .setItems(items, (d, which) -> {
                    if (which == 0) shareFile(activity, scId, name);
                    else shareQr(activity, scId, name);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    public static void shareFile(Activity activity, String scId, String name) {
        PmUi.background(activity, activity.getString(R.string.pm_share_preparing), () -> {
            File target = new File(shareDir(), ProjectFiles.safeName(name) + ".swb");
            return ProjectFiles.createSwb(activity, scId, target);
        }, file -> shareUri(activity, file, "application/octet-stream"));
    }

    static void shareUri(Activity activity, File file, String mime) {
        Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", file);
        activity.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                .setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), file.getName()));
    }

    /** Uploads the .swb to the public repository {@code <user>/sketchware-share} and shows its link as a QR code. */
    public static void shareQr(Activity activity, String scId, String name) {
        GitHubClient client = GitHubClient.get(activity);
        if (!client.isSignedIn()) {
            SketchwareUtil.toast(activity.getString(R.string.build_system_github_sign_in));
            activity.startActivity(new Intent(activity, GitHubActivity.class));
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_share_qr)
                .setMessage(activity.getString(R.string.pm_share_qr_warning, SHARE_REPO))
                .setPositiveButton(R.string.pm_share_upload, (d, w) -> PmUi.background(activity,
                        activity.getString(R.string.pm_share_uploading), () -> {
                            File swb = ProjectFiles.createSwb(activity, scId, new File(shareDir(), ProjectFiles.safeName(name) + ".swb"));
                            try {
                                return upload(client, swb, ProjectFiles.safeName(name) + "-" + scId + ".swb");
                            } finally {
                                //noinspection ResultOfMethodCallIgnored
                                swb.delete();
                            }
                        }, link -> showQr(activity, name, link)))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static String upload(GitHubClient client, File swb, String path) throws Exception {
        JSONObject user = client.getCachedUser();
        if (user == null) user = client.fetchUser();
        String login = user.getString("login");
        JSONObject repo;
        try {
            repo = client.getRepo(login + "/" + SHARE_REPO);
        } catch (GitHubClient.ApiException e) {
            if (e.code != 404) throw e;
            repo = client.createRepo(SHARE_REPO, "Sketchware projects shared from Sketchware Arena", false, true);
        }
        String fullName = repo.getString("full_name");
        String branch = repo.optString("default_branch", "main");
        for (int i = 0; i < 20 && client.getBranchSha(fullName, branch) == null; i++) Thread.sleep(1500);
        Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
        changes.put(path, GitHubClient.Change.content(java.nio.file.Files.readAllBytes(swb.toPath())));
        client.commit(fullName, branch, changes, "Share " + path, null);
        return "https://github.com/" + fullName + "/raw/" + branch + "/" + GitHubClient.encodePath(path);
    }

    public static Bitmap qrBitmap(String text, int pixelsPerModule) {
        QrCode qr = QrCode.encode(text);
        int border = 4;
        int size = (qr.size + border * 2) * pixelsPerModule;
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean dark = qr.get(x / pixelsPerModule - border, y / pixelsPerModule - border);
                pixels[y * size + x] = dark ? Color.BLACK : Color.WHITE;
            }
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
    }

    public static void showQr(Activity activity, String title, String link) {
        LinearLayout box = PmUi.vertical(activity, 24);
        box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        ImageView image = new ImageView(activity);
        image.setImageBitmap(qrBitmap(link, 8));
        image.setAdjustViewBounds(true);
        int side = PmUi.dp(activity, 260);
        box.addView(image, new LinearLayout.LayoutParams(side, side));
        TextView url = PmUi.secondary(activity, link);
        url.setTextIsSelectable(true);
        url.setPadding(0, PmUi.dp(activity, 12), 0, 0);
        box.addView(url);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_share_qr_hint)));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.pm_copy, (d, w) -> {
                    ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("link", link));
                    SketchwareUtil.toast(activity.getString(R.string.pm_copied));
                })
                .setNeutralButton(R.string.pm_share_link, (d, w) -> activity.startActivity(Intent.createChooser(
                        new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, title + "\n" + link), title)))
                .setNegativeButton(R.string.common_word_close, null)
                .show();
    }

    // ------------------------------------------------------------------ import

    public static void importFromUrl(@NonNull ProjectsFragment fragment) {
        Activity activity = fragment.requireActivity();
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_import_url_hint)));
        TextInputLayout input = PmUi.input(activity, activity.getString(R.string.pm_import_url), null, false);
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        try {
            if (cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence clip = cm.getPrimaryClip().getItemAt(0).getText();
                if (clip != null && clip.toString().trim().startsWith("http")) input.getEditText().setText(clip.toString().trim());
            }
        } catch (Exception ignored) {
        }
        box.addView(input);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_import_url_title)
                .setIcon(R.drawable.ic_mtrl_link)
                .setView(box)
                .setPositiveButton(R.string.pm_import_run, (d, w) -> {
                    String url = PmUi.value(input);
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        SketchwareUtil.toastError(activity.getString(R.string.pm_import_url_invalid));
                        return;
                    }
                    PmUi.background(activity, activity.getString(R.string.pm_import_downloading), () -> {
                        File target = new File(shareDir(), "download-" + System.currentTimeMillis() + ".zip");
                        download(normalizeUrl(url), target);
                        return target;
                    }, file -> handleArchive(fragment, file, true));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /** GitHub repository pages become their ZIP download; other links are used as they are. */
    static String normalizeUrl(String url) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^https?://github\\.com/([^/]+)/([^/#?]+?)(?:\\.git)?(?:/tree/([^#?]+))?/?$").matcher(url);
        if (m.find()) {
            String ref = m.group(3) == null ? "HEAD" : m.group(3);
            return "https://github.com/" + m.group(1) + "/" + m.group(2) + "/archive/" + ref + ".zip";
        }
        m = java.util.regex.Pattern.compile("^https?://github\\.com/([^/]+)/([^/]+)/blob/(.+)$").matcher(url);
        if (m.find()) return "https://github.com/" + m.group(1) + "/" + m.group(2) + "/raw/" + m.group(3);
        return url;
    }

    static void download(String url, File target) throws IOException {
        for (int redirects = 0; redirects < 8; redirects++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "SketchwareArena");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                c.disconnect();
                continue;
            }
            if (code != 200) throw new IOException("HTTP " + code + " for " + url);
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[65536];
                int n;
                long total = 0;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    total += n;
                    if (total > 500L * 1024 * 1024) throw new IOException("The file is too big");
                }
            } finally {
                c.disconnect();
            }
            return;
        }
        throw new IOException("Too many redirects");
    }

    public static void importFromZip(@NonNull ProjectsFragment fragment) {
        FilePickerOptions options = new FilePickerOptions();
        options.setExtensions(new String[]{"zip", BackupFactory.EXTENSION});
        options.setTitle(fragment.getString(R.string.pm_import_zip_pick));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFileSelected(@NonNull File file) {
                handleArchive(fragment, file, false);
            }

            @Override
            public void onFilesSelected(@NonNull List<? extends File> files) {
                if (!files.isEmpty()) handleArchive(fragment, files.get(0), false);
            }
        }).show(fragment.getChildFragmentManager(), "pm_zip_picker");
    }

    /**
     * A .swb (or a zip of one project), a zip with several .swb (a bulk export), or a zip of an Android Studio project.
     */
    public static void handleArchive(@NonNull ProjectsFragment fragment, @NonNull File file, boolean deleteAfter) {
        Activity activity = fragment.requireActivity();
        PmUi.background(activity, activity.getString(R.string.pm_import_reading), () -> {
            List<String> swbs = new ArrayList<>();
            boolean isSwb = false, android = false;
            try (ZipFile zip = new ZipFile(file)) {
                for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                    ZipEntry entry = e.nextElement();
                    String n = entry.getName();
                    if (n.equals("project")) isSwb = true;
                    if (!entry.isDirectory() && n.toLowerCase().endsWith("." + BackupFactory.EXTENSION)) swbs.add(n);
                    if (n.endsWith("settings.gradle") || n.endsWith("settings.gradle.kts") || n.endsWith("AndroidManifest.xml")
                            || n.endsWith("pubspec.yaml")) android = true;
                }
            }
            if (isSwb) return Collections.singletonList(file);
            if (!swbs.isEmpty()) {
                List<File> extracted = new ArrayList<>();
                File dir = new File(shareDir(), "import-" + System.currentTimeMillis());
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                try (ZipFile zip = new ZipFile(file)) {
                    for (String n : swbs) {
                        File out = new File(dir, extracted.size() + "-" + new File(n).getName());
                        try (InputStream in = zip.getInputStream(zip.getEntry(n)); OutputStream o = new FileOutputStream(out)) {
                            byte[] buffer = new byte[65536];
                            int r;
                            while ((r = in.read(buffer)) > 0) o.write(buffer, 0, r);
                        }
                        extracted.add(out);
                    }
                }
                if (deleteAfter) //noinspection ResultOfMethodCallIgnored
                    file.delete();
                return extracted;
            }
            if (android) return null; // Android Studio / Flutter project
            throw new IOException(activity.getString(R.string.pm_import_unknown));
        }, files -> {
            if (files == null) {
                new ImportAndroidProjectSheet(fragment, fragment.getCurrentFolderId(),
                        fragment.getString(R.string.project_folders_location, ""), scId -> {
                    if (fragment.isAdded()) fragment.refreshProjectsList();
                }).showWithSource(file);
                return;
            }
            restoreAll(fragment, files, 0, deleteAfter || files.size() > 1 || !files.get(0).equals(file));
        });
    }

    /** Restores downloaded .swb files one after another, then deletes them. */
    public static void restoreList(@NonNull ProjectsFragment fragment, @NonNull List<File> files) {
        restoreAll(fragment, files, 0, true);
    }

    private static void restoreAll(ProjectsFragment fragment, List<File> files, int index, boolean deleteFiles) {
        if (index >= files.size() || !fragment.isAdded()) {
            if (deleteFiles && !files.isEmpty()) {
                File parent = files.get(0).getParentFile();
                for (File f : files) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                if (parent != null && parent.getName().startsWith("import-")) FileUtil.deleteFile(parent.getAbsolutePath());
            }
            if (files.size() > 1) SketchwareUtil.toast(fragment.getString(R.string.pm_import_restored_many, files.size()));
            return;
        }
        new BackupRestoreManager(fragment.requireActivity(), fragment).doRestore(files.get(index).getAbsolutePath(), true,
                () -> restoreAll(fragment, files, index + 1, deleteFiles));
    }
}
