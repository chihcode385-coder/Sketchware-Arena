package pro.sketchware.libraries;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.gson.Gson;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.aldi.sayuti.editor.manage.LocalLibrariesUtil;
import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;
import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.util.Helper;
import mod.jbk.build.BuiltInLibraries;
import mod.jbk.editor.manage.library.ExcludeBuiltInLibrariesActivity;
import mod.pranav.dependency.resolver.DependencyResolver;
import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.libraries.resolver.AnnotationProcessors;
import pro.sketchware.libraries.resolver.DuplicateClasses;
import pro.sketchware.libraries.resolver.GradleText;
import pro.sketchware.libraries.resolver.LibraryResolver;
import pro.sketchware.libraries.resolver.MavenVersion;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: Library Manager tools.
 * <ul>
 *     <li>paste a build.gradle / build.gradle.kts / libs.versions.toml / pom snippet and download everything in it;</li>
 *     <li>check the project's libraries for updates, update all;</li>
 *     <li>find classes two libraries both contain and remove one of them;</li>
 *     <li>annotation processors of the project (experimental);</li>
 *     <li>"I want to …": the AI suggests a library, downloads it and writes example code;</li>
 *     <li>libraries for unresolved imports of a failed build.</li>
 * </ul>
 */
public final class LibraryTools {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final int MENU_PASTE = 0x7101;
    private static final int MENU_UPDATES = 0x7102;
    private static final int MENU_DUPLICATES = 0x7103;
    private static final int MENU_PROCESSORS = 0x7104;
    private static final int MENU_AI = 0x7105;

    private LibraryTools() {
    }

    public interface Work {
        void run(ProjectLibraryDownloader.Logger log) throws Exception;
    }

    // ------------------------------------------------------------------ menu

    /** Adds the tools to the Library Manager's toolbar menu. */
    public static void addMenu(Activity activity, Toolbar toolbar, String scId, Runnable onChanged) {
        Menu menu = toolbar.getMenu();
        menu.add(Menu.NONE, MENU_AI, Menu.NONE, R.string.library_tools_ai).setIcon(R.drawable.ic_mtrl_ai)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_PASTE, Menu.NONE, R.string.library_tools_paste);
        menu.add(Menu.NONE, MENU_UPDATES, Menu.NONE, R.string.library_tools_updates);
        menu.add(Menu.NONE, MENU_DUPLICATES, Menu.NONE, R.string.library_tools_duplicates);
        menu.add(Menu.NONE, MENU_PROCESSORS, Menu.NONE, R.string.library_tools_processors);
        toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_PASTE) pasteGradle(activity, scId, onChanged);
            else if (id == MENU_UPDATES) checkUpdates(activity, scId, onChanged);
            else if (id == MENU_DUPLICATES) duplicates(activity, scId, onChanged);
            else if (id == MENU_PROCESSORS) processors(activity, scId);
            else if (id == MENU_AI) aiSuggest(activity, scId, onChanged);
            else return false;
            return true;
        });
    }

    // ------------------------------------------------------------------ helpers

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    private static boolean alive(Activity a) {
        return !a.isFinishing() && !a.isDestroyed();
    }

    /** An indeterminate progress dialog while {@code work} runs in the background. */
    static <T> void background(Activity activity, String message, Callable<T> work, Consumer<T> onResult) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 24), dp(activity, 16), dp(activity, 24), 0);
        TextView text = new TextView(activity);
        text.setText(message);
        box.addView(text);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(activity, 12);
        box.addView(progress, lp);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity).setView(box).setCancelable(false).show();
        new Thread(() -> {
            T result = null;
            Throwable error = null;
            try {
                result = work.call();
            } catch (Throwable t) {
                error = t;
            }
            T finalResult = result;
            Throwable finalError = error;
            MAIN.post(() -> {
                if (!alive(activity)) return;
                dialog.dismiss();
                if (finalError != null) {
                    SketchwareUtil.showAnErrorOccurredDialog(activity, String.valueOf(finalError.getMessage()));
                } else {
                    onResult.accept(finalResult);
                }
            });
        }, "library-tools").start();
    }

    /** A dialog with the live log of {@code work}; OK closes it when the work is done. */
    public static void runWithLog(Activity activity, String title, Work work, @Nullable Runnable onDone) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), 0);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        box.addView(progress, new LinearLayout.LayoutParams(-1, -2));
        TextView log = new TextView(activity);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(log);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(activity, 320));
        lp.topMargin = dp(activity, 8);
        box.addView(scroll, lp);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton(R.string.common_word_ok, null)
                .show();
        View ok = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE);
        ok.setEnabled(false);
        ProjectLibraryDownloader.Logger logger = line -> MAIN.post(() -> {
            log.append(line + "\n");
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        });
        new Thread(() -> {
            try {
                work.run(logger);
            } catch (Throwable t) {
                logger.log("! " + t);
            }
            MAIN.post(() -> {
                if (!alive(activity)) return;
                progress.setIndeterminate(false);
                progress.setProgress(100);
                ok.setEnabled(true);
                dialog.setCancelable(true);
                if (onDone != null) onDone.run();
            });
        }, "library-tools-log").start();
    }

    private static TextView text(Context c, CharSequence s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextIsSelectable(true);
        return t;
    }

    private static ScrollView scrolling(View content) {
        ScrollView s = new ScrollView(content.getContext());
        s.addView(content);
        return s;
    }

    private static List<String> str(List<?> coordinates) {
        List<String> out = new ArrayList<>();
        for (Object c : coordinates) out.add(String.valueOf(c));
        return out;
    }

    /** "group:artifact[:version][@ext]" → Coordinate (version may be empty) */
    @Nullable
    private static String[] split(String coordinate) {
        String c = coordinate.trim();
        int at = c.indexOf('@');
        if (at >= 0) c = c.substring(0, at);
        String[] p = c.split(":", -1);
        if (p.length < 2 || p[0].isEmpty() || p[1].isEmpty()) return null;
        return new String[]{p[0], p[1], p.length > 2 ? p[2] : ""};
    }

    /** Fills missing versions from the BOMs (platforms) or the newest version. */
    private static List<ProjectLibraryDownloader.Coordinate> withVersions(List<String> coordinates, List<String> platforms,
                                                                          LibraryResolver resolver,
                                                                          ProjectLibraryDownloader.Logger log) {
        Map<String, String> managed = new HashMap<>();
        for (String platform : platforms) {
            String[] p = split(platform);
            if (p == null) continue;
            Map<String, String> versions = resolver.managedVersions(p[0], p[1], p[2].isEmpty() ? "+" : p[2]);
            log.log("BOM " + platform + ": " + versions.size() + " versions");
            managed.putAll(versions);
        }
        List<ProjectLibraryDownloader.Coordinate> out = new ArrayList<>();
        for (String coordinate : coordinates) {
            String[] p = split(coordinate);
            if (p == null) continue;
            String version = p[2];
            if (version.isEmpty() || version.equals("+")) {
                version = managed.get(p[0] + ":" + p[1]);
                if (version == null) version = resolver.latestVersion(p[0], p[1], false);
                if (version == null) {
                    log.log("! " + p[0] + ":" + p[1] + ": no version found");
                    continue;
                }
                log.log(p[0] + ":" + p[1] + " → " + version);
            }
            out.add(new ProjectLibraryDownloader.Coordinate(p[0], p[1], version));
        }
        return out;
    }

    // ------------------------------------------------------------------ 1. paste build.gradle / libs.versions.toml

    public static void pasteGradle(Activity activity, String scId, Runnable onChanged) {
        EditText input = new EditText(activity);
        input.setHint(R.string.library_tools_paste_hint);
        input.setMinLines(6);
        input.setMaxLines(14);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextSize(12);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        /* prefill with the clipboard when it contains dependencies */
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm == null ? null : cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence text = clip.getItemAt(0).coerceToText(activity);
                if (text != null && !GradleText.parse(text.toString()).isEmpty()) input.setText(text);
            }
        } catch (Throwable ignored) {
        }
        LinearLayout box = new LinearLayout(activity);
        box.setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), 0);
        box.addView(input, new LinearLayout.LayoutParams(-1, -2));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.library_tools_paste)
                .setView(box)
                .setPositiveButton(R.string.common_word_next, (d, w) -> {
                    GradleText.Parsed parsed = GradleText.parse(input.getText().toString());
                    if (parsed.isEmpty()) {
                        SketchwareUtil.toastError(Helper.getResString(R.string.library_tools_paste_nothing));
                        return;
                    }
                    confirmPasted(activity, scId, parsed, onChanged);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void confirmPasted(Activity activity, String scId, GradleText.Parsed parsed, Runnable onChanged) {
        StringBuilder sb = new StringBuilder();
        if (!parsed.libraries.isEmpty()) {
            sb.append(Helper.getResString(R.string.library_tools_paste_libraries, parsed.libraries.size())).append('\n');
            for (String l : str(parsed.libraries)) sb.append("  • ").append(l.endsWith(":") ? l + "(BOM)" : l).append('\n');
        }
        if (!parsed.platforms.isEmpty()) {
            sb.append('\n').append(Helper.getResString(R.string.library_tools_paste_platforms)).append('\n');
            for (String l : str(parsed.platforms)) sb.append("  • ").append(l).append('\n');
        }
        if (!parsed.processors.isEmpty()) {
            sb.append('\n').append(Helper.getResString(R.string.library_tools_paste_processors)).append('\n');
            for (String l : str(parsed.processors)) sb.append("  • ").append(l).append('\n');
        }
        if (!parsed.repositories.isEmpty()) {
            sb.append('\n').append(Helper.getResString(R.string.library_tools_paste_repositories)).append('\n');
            for (String l : parsed.repositories) sb.append("  • ").append(l).append('\n');
        }
        if (parsed.desugaring) sb.append('\n').append(Helper.getResString(R.string.library_tools_paste_desugaring)).append('\n');
        if (!parsed.skipped.isEmpty()) {
            sb.append('\n').append(Helper.getResString(R.string.library_tools_paste_skipped)).append('\n');
            for (String l : parsed.skipped) sb.append("  – ").append(l).append('\n');
        }
        TextView t = text(activity, sb.toString().trim());
        t.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), 0);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.library_tools_paste)
                .setView(scrolling(t))
                .setPositiveButton(R.string.common_word_download, (d, w) -> runWithLog(activity,
                        Helper.getResString(R.string.library_tools_paste), log -> installPasted(scId, parsed, log), onChanged))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void installPasted(String scId, GradleText.Parsed parsed, ProjectLibraryDownloader.Logger log) throws Exception {
        if (!parsed.repositories.isEmpty()) {
            List<String> added = DependencyResolver.addRepositories(new ArrayList<>(parsed.repositories));
            log.log("Repositories: " + (added.isEmpty() ? "already known" : "added " + String.join(", ", added)));
        }
        LibraryResolver resolver = new LibraryResolver(line -> { });
        List<ProjectLibraryDownloader.Coordinate> coordinates = withVersions(str(parsed.libraries), str(parsed.platforms), resolver, log);
        int added = ProjectLibraryDownloader.downloadAndEnable(scId, coordinates, log);
        log.log("");
        log.log("✓ " + added + " local libraries enabled in the project");
        if (!parsed.processors.isEmpty()) {
            List<String> processors = new ArrayList<>();
            for (ProjectLibraryDownloader.Coordinate c : withVersions(str(parsed.processors), str(parsed.platforms), resolver, log)) {
                processors.add(c.toString());
            }
            AnnotationProcessors.add(scId, processors);
            log.log("✓ Annotation processors (experimental): " + String.join(", ", processors));
        }
        if (parsed.desugaring) {
            new BuildSettings(scId).setValue(BuildSettings.SETTING_CORE_LIBRARY_DESUGARING, "true");
            log.log("✓ Java 8+ API desugaring turned on (Build Settings)");
        }
    }

    // ------------------------------------------------------------------ 2. updates

    private static final class Update {
        final String group, artifact, current, latest;

        Update(String group, String artifact, String current, String latest) {
            this.group = group;
            this.artifact = artifact;
            this.current = current;
            this.latest = latest;
        }
    }

    /** The libraries the user downloaded (the "dependency" each local library was installed with). */
    static Map<String, String> rootLibraries(String scId) {
        Map<String, String> roots = new LinkedHashMap<>();
        for (HashMap<String, Object> lib : LocalLibrariesUtil.getLocalLibraries(scId)) {
            Object dependency = lib.get("dependency");
            if (dependency == null) continue;
            String[] p = split(dependency.toString());
            if (p == null || p[2].isEmpty()) continue;
            String key = p[0] + ":" + p[1];
            roots.merge(key, p[2], MavenVersion::max);
        }
        return roots;
    }

    public static void checkUpdates(Activity activity, String scId, Runnable onChanged) {
        background(activity, Helper.getResString(R.string.library_tools_updates_checking), () -> {
            List<Update> updates = new ArrayList<>();
            LibraryResolver resolver = new LibraryResolver(line -> { });
            for (Map.Entry<String, String> root : rootLibraries(scId).entrySet()) {
                String[] ga = root.getKey().split(":");
                String current = root.getValue();
                boolean preRelease = !new MavenVersion(current).isStable();
                String latest = resolver.latestVersion(ga[0], ga[1], preRelease);
                if (latest != null && MavenVersion.compare(latest, current) > 0) {
                    updates.add(new Update(ga[0], ga[1], current, latest));
                }
            }
            return updates;
        }, updates -> {
            if (updates.isEmpty()) {
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.library_tools_updates)
                        .setMessage(R.string.library_tools_updates_none)
                        .setPositiveButton(R.string.common_word_ok, null)
                        .show();
                return;
            }
            String[] items = new String[updates.size()];
            boolean[] checked = new boolean[updates.size()];
            for (int i = 0; i < items.length; i++) {
                Update u = updates.get(i);
                items[i] = u.group + ":" + u.artifact + "\n" + u.current + "  →  " + u.latest;
                checked[i] = true;
            }
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(Helper.getResString(R.string.library_tools_updates_found, updates.size()))
                    .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton(R.string.library_tools_updates_update, (d, w) -> {
                        List<ProjectLibraryDownloader.Coordinate> coordinates = new ArrayList<>();
                        for (int i = 0; i < checked.length; i++) {
                            if (!checked[i]) continue;
                            Update u = updates.get(i);
                            coordinates.add(new ProjectLibraryDownloader.Coordinate(u.group, u.artifact, u.latest));
                        }
                        if (coordinates.isEmpty()) return;
                        runWithLog(activity, Helper.getResString(R.string.library_tools_updates), log -> {
                            int added = ProjectLibraryDownloader.downloadAndEnable(scId, coordinates, log);
                            log.log("");
                            log.log("✓ " + coordinates.size() + " libraries updated (" + added + " new local libraries)");
                        }, onChanged);
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }

    // ------------------------------------------------------------------ 3. duplicate classes

    public static void duplicates(Activity activity, String scId, @Nullable Runnable onChanged) {
        background(activity, Helper.getResString(R.string.library_tools_duplicates_checking), () -> {
            Map<String, File> jars = new LinkedHashMap<>();
            for (HashMap<String, Object> lib : LocalLibrariesUtil.getLocalLibraries(scId)) {
                Object name = lib.get("name");
                Object jar = lib.get("jarPath");
                if (name != null && jar != null) jars.put(name.toString(), new File(jar.toString()));
            }
            Set<String> excluded = ExcludeBuiltInLibrariesActivity.excludedLibraryNames(scId);
            for (String builtIn : LibraryResolver.appCompatBuiltIns()) {
                if (excluded.contains(builtIn)) continue;
                File jar = BuiltInLibraries.getLibraryClassesJarPath(builtIn);
                if (jar.isFile()) jars.put(BUILT_IN + builtIn, jar);
            }
            return DuplicateClasses.find(jars);
        }, clashes -> {
            if (clashes.isEmpty()) {
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.library_tools_duplicates)
                        .setMessage(R.string.library_tools_duplicates_none)
                        .setPositiveButton(R.string.common_word_ok, null)
                        .show();
                return;
            }
            String[] items = new String[clashes.size()];
            for (int i = 0; i < items.length; i++) {
                DuplicateClasses.Clash c = clashes.get(i);
                items[i] = c.first + "\n⟷ " + c.second + "\n" + Helper.getResString(R.string.library_tools_duplicates_count,
                        c.classes.size(), c.classes.get(0));
            }
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(Helper.getResString(R.string.library_tools_duplicates_found, clashes.size()))
                    .setItems(items, (d, which) -> resolveClash(activity, scId, clashes.get(which), onChanged))
                    .setNegativeButton(R.string.common_word_close, null)
                    .show();
        });
    }

    private static final String BUILT_IN = "built-in ";

    private static void resolveClash(Activity activity, String scId, DuplicateClasses.Clash clash, @Nullable Runnable onChanged) {
        String[] options = {label(clash.first), label(clash.second)};
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.library_tools_duplicates_remove)
                .setItems(options, (d, which) -> {
                    String library = which == 0 ? clash.first : clash.second;
                    if (library.startsWith(BUILT_IN)) {
                        ExcludeBuiltInLibrariesActivity.excludeLibraries(scId, List.of(library.substring(BUILT_IN.length())));
                    } else {
                        removeFromProject(scId, library);
                    }
                    SketchwareUtil.toast(Helper.getResString(R.string.library_tools_duplicates_removed, label(library)));
                    if (onChanged != null) onChanged.run();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static String label(String library) {
        return library.startsWith(BUILT_IN)
                ? Helper.getResString(R.string.library_tools_duplicates_exclude_built_in, library.substring(BUILT_IN.length()))
                : library;
    }

    /** Disables a local library in the project (the files stay in libs/local_libs). */
    static synchronized void removeFromProject(String scId, String name) {
        File file = LocalLibrariesUtil.getLocalLibFile(scId);
        ArrayList<HashMap<String, Object>> list = LocalLibrariesUtil.getLocalLibraries(scId);
        list.removeIf(lib -> name.equals(String.valueOf(lib.get("name"))));
        FileUtil.writeFile(file.getAbsolutePath(), new Gson().toJson(list));
    }

    // ------------------------------------------------------------------ 4. annotation processors

    public static void processors(Activity activity, String scId) {
        AnnotationProcessors.Config config = AnnotationProcessors.read(scId);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), 0);
        TextView info = text(activity, Helper.getResString(R.string.library_tools_processors_info));
        info.setTextSize(12);
        box.addView(info);
        EditText list = new EditText(activity);
        list.setHint("com.github.bumptech.glide:compiler:4.16.0");
        list.setMinLines(3);
        list.setGravity(Gravity.TOP | Gravity.START);
        list.setTypeface(Typeface.MONOSPACE);
        list.setTextSize(12);
        list.setText(String.join("\n", config.processors));
        box.addView(list, new LinearLayout.LayoutParams(-1, -2));
        TextView optionsLabel = text(activity, Helper.getResString(R.string.library_tools_processors_options));
        optionsLabel.setPadding(0, dp(activity, 12), 0, 0);
        box.addView(optionsLabel);
        EditText options = new EditText(activity);
        options.setHint("room.schemaLocation=/sdcard/schemas");
        options.setTypeface(Typeface.MONOSPACE);
        options.setTextSize(12);
        StringBuilder opts = new StringBuilder();
        for (Map.Entry<String, String> e : config.options.entrySet()) {
            if (opts.length() > 0) opts.append('\n');
            opts.append(e.getKey()).append('=').append(e.getValue());
        }
        options.setText(opts);
        box.addView(options, new LinearLayout.LayoutParams(-1, -2));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.library_tools_processors)
                .setView(scrolling(box))
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    AnnotationProcessors.Config c = new AnnotationProcessors.Config();
                    for (String line : list.getText().toString().split("\n")) {
                        String[] p = split(line);
                        if (p != null && !p[2].isEmpty()) c.processors.add(line.trim());
                    }
                    for (String line : options.getText().toString().split("\n")) {
                        line = line.trim();
                        if (line.startsWith("-A")) line = line.substring(2);
                        if (line.isEmpty()) continue;
                        int eq = line.indexOf('=');
                        c.options.put(eq < 0 ? line : line.substring(0, eq).trim(), eq < 0 ? "" : line.substring(eq + 1).trim());
                    }
                    try {
                        AnnotationProcessors.write(scId, c);
                        SketchwareUtil.toast(Helper.getResString(R.string.common_word_saved));
                    } catch (Exception e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ 5. AI: "I want to …"

    private static final String AI_SYSTEM = "You are an Android library expert helping a Sketchware Pro user. Sketchware "
            + "projects are Java (or Kotlin) apps with classic Views and XML layouts, AppCompat and Material Components "
            + "built in. There is no Gradle: no Gradle plugins, no kapt/KSP (Java annotation processors "
            + "can be configured separately). Jetpack Compose works in Kotlin files (the Compose compiler plugin is built in, "
            + "set up from Compose Preview). Libraries are downloaded from Maven Central, Google Maven and JitPack.\n"
            + "Pick the best, well maintained library (or none if the Android SDK already does it) and answer ONLY with JSON:\n"
            + "{\"explanation\": \"short explanation in LANGUAGE\", \"libraries\": [\"group:artifact:version\"], "
            + "\"processors\": [\"group:artifact:version\"], \"code\": \"ready-to-use Java code for an Activity's onCreate "
            + "(or a helper class), with imports in comments at the top\"}\n"
            + "Use real coordinates and recent stable versions. processors only for annotation processors the library "
            + "really needs. No markdown, no text outside the JSON.";

    public static void aiSuggest(Activity activity, String scId, Runnable onChanged) {
        AiAssistant.promptDialog(activity, Helper.getResString(R.string.library_tools_ai),
                Helper.getResString(R.string.library_tools_ai_hint), prompt -> {
                    Map<String, String> installed = rootLibraries(scId);
                    String user = prompt + (installed.isEmpty() ? "" : "\n\nLibraries already in the project: "
                            + installed.keySet());
                    String system = AI_SYSTEM.replace("LANGUAGE", AiAssistant.userLanguage());
                    AiAssistant.run(activity, Helper.getResString(R.string.library_tools_ai_thinking), system,
                            AiClient.Message.user(user), null, answer -> showSuggestion(activity, scId, answer, onChanged));
                });
    }

    @Nullable
    private static JSONObject json(String answer) {
        String text = AiClient.stripThinking(answer);
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return new JSONObject(text.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> strings(@Nullable JSONArray array) {
        List<String> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) {
            String s = array.optString(i, "").trim();
            if (split(s) != null) out.add(s);
        }
        return out;
    }

    private static void showSuggestion(Activity activity, String scId, String answer, Runnable onChanged) {
        JSONObject o = json(answer);
        if (o == null) {
            AiAssistant.showText(activity, Helper.getResString(R.string.library_tools_ai), answer);
            return;
        }
        String explanation = o.optString("explanation", "");
        String code = o.optString("code", "");
        List<String> libraries = strings(o.optJSONArray("libraries"));
        List<String> processors = strings(o.optJSONArray("processors"));

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), 0);
        if (!explanation.isEmpty()) box.addView(text(activity, explanation));
        List<CheckBox> checks = new ArrayList<>();
        for (String l : libraries) {
            CheckBox cb = new CheckBox(activity);
            cb.setText(l);
            cb.setChecked(true);
            checks.add(cb);
            box.addView(cb);
        }
        for (String p : processors) {
            CheckBox cb = new CheckBox(activity);
            cb.setText(Helper.getResString(R.string.library_tools_ai_processor, p));
            cb.setTag(p);
            cb.setChecked(true);
            checks.add(cb);
            box.addView(cb);
        }
        if (!code.isEmpty()) {
            TextView codeView = text(activity, code);
            codeView.setTypeface(Typeface.MONOSPACE);
            codeView.setTextSize(11);
            codeView.setPadding(0, dp(activity, 12), 0, 0);
            box.addView(codeView);
        }
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.library_tools_ai)
                .setView(scrolling(box))
                .setNegativeButton(R.string.common_word_close, null);
        if (!code.isEmpty()) dialog.setNeutralButton(R.string.ai_copy, (d, w) -> copy(activity, code));
        if (!checks.isEmpty()) {
            dialog.setPositiveButton(R.string.library_tools_ai_install, (d, w) -> {
                List<String> libs = new ArrayList<>();
                List<String> procs = new ArrayList<>();
                for (CheckBox cb : checks) {
                    if (!cb.isChecked()) continue;
                    if (cb.getTag() != null) procs.add(cb.getTag().toString());
                    else libs.add(cb.getText().toString());
                }
                runWithLog(activity, Helper.getResString(R.string.library_tools_ai), log -> {
                    LibraryResolver resolver = new LibraryResolver(line -> { });
                    List<ProjectLibraryDownloader.Coordinate> coordinates = verified(libs, resolver, log);
                    int added = ProjectLibraryDownloader.downloadAndEnable(scId, coordinates, log);
                    log.log("✓ " + added + " local libraries enabled in the project");
                    if (!procs.isEmpty()) {
                        List<String> ps = new ArrayList<>();
                        for (ProjectLibraryDownloader.Coordinate c : verified(procs, resolver, log)) ps.add(c.toString());
                        AnnotationProcessors.add(scId, ps);
                        log.log("✓ Annotation processors (experimental): " + ps);
                    }
                    if (!code.isEmpty()) {
                        MAIN.post(() -> copy(activity, code));
                        log.log("");
                        log.log(Helper.getResString(R.string.library_tools_ai_code_copied));
                    }
                }, onChanged);
            });
        }
        dialog.show();
    }

    /** AI versions can be made up: an unknown or missing version becomes the newest one. */
    private static List<ProjectLibraryDownloader.Coordinate> verified(List<String> coordinates, LibraryResolver resolver,
                                                                      ProjectLibraryDownloader.Logger log) {
        List<ProjectLibraryDownloader.Coordinate> out = new ArrayList<>();
        for (String coordinate : coordinates) {
            String[] p = split(coordinate);
            if (p == null) continue;
            String latest = resolver.latestVersion(p[0], p[1], false);
            if (latest == null) latest = resolver.latestVersion(p[0], p[1], true);
            if (latest == null) {
                log.log("! " + p[0] + ":" + p[1] + " isn't in the repositories");
                continue;
            }
            String version = p[2];
            if (version.isEmpty() || MavenVersion.compare(version, latest) > 0) {
                log.log(p[0] + ":" + p[1] + ": using " + latest + (version.isEmpty() ? "" : " (" + version + " doesn't exist)"));
                version = latest;
            }
            out.add(new ProjectLibraryDownloader.Coordinate(p[0], p[1], version));
        }
        return out;
    }

    private static void copy(Activity activity, String text) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("code", text));
        SketchwareUtil.toast(Helper.getResString(R.string.ai_copied));
    }

    // ------------------------------------------------------------------ 6. libraries for a failed build

    private static final Pattern UNRESOLVED_IMPORT = Pattern.compile("The import ([A-Za-z_][\\w.]*) cannot be resolved");
    private static final Pattern UNRESOLVED_TYPE = Pattern.compile("([A-Z][\\w]*(?:\\.[A-Z]\\w*)*) cannot be resolved to a type");

    /** Names a build log couldn't resolve (imports first). */
    public static List<String> unresolvedNames(String log) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = UNRESOLVED_IMPORT.matcher(log);
        while (m.find() && out.size() < 25) out.add(m.group(1));
        m = UNRESOLVED_TYPE.matcher(log);
        while (m.find() && out.size() < 25) {
            String name = m.group(1);
            boolean known = false;
            for (String o : out) known |= o.endsWith("." + name);
            if (!known) out.add(name);
        }
        return new ArrayList<>(out);
    }

    public static boolean hasDuplicateClasses(String log) {
        return log.contains("Duplicate class ") || log.contains("is defined multiple times");
    }

    public static void findMissingLibraries(Activity activity, String scId, String buildLog) {
        List<String> names = unresolvedNames(buildLog);
        if (names.isEmpty()) {
            SketchwareUtil.toast(Helper.getResString(R.string.library_tools_missing_none));
            return;
        }
        String system = "You map Java/Kotlin imports that don't compile in a Sketchware Pro (Android, no Gradle) project "
                + "to the Maven libraries that provide them. Ignore names that are the project's own classes or typos. "
                + "Answer ONLY with JSON: {\"explanation\": \"short, in " + AiAssistant.userLanguage() + "\", "
                + "\"libraries\": [\"group:artifact:version\"]} with real coordinates and recent stable versions.";
        String user = "Unresolved names:\n" + String.join("\n", names) + "\n\nLibraries already in the project: "
                + rootLibraries(scId).keySet();
        AiAssistant.run(activity, Helper.getResString(R.string.library_tools_missing), system, AiClient.Message.user(user),
                null, answer -> {
                    JSONObject o = json(answer);
                    List<String> libraries = o == null ? new ArrayList<>() : strings(o.optJSONArray("libraries"));
                    if (libraries.isEmpty()) {
                        AiAssistant.showText(activity, Helper.getResString(R.string.library_tools_missing),
                                o == null ? answer : o.optString("explanation", answer));
                        return;
                    }
                    String[] items = libraries.toArray(new String[0]);
                    boolean[] checked = new boolean[items.length];
                    java.util.Arrays.fill(checked, true);
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.library_tools_missing)
                            .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                            .setPositiveButton(R.string.common_word_download, (d, w) -> {
                                List<String> chosen = new ArrayList<>();
                                for (int i = 0; i < items.length; i++) if (checked[i]) chosen.add(items[i]);
                                runWithLog(activity, Helper.getResString(R.string.library_tools_missing), log -> {
                                    List<ProjectLibraryDownloader.Coordinate> coordinates =
                                            verified(chosen, new LibraryResolver(line -> { }), log);
                                    int added = ProjectLibraryDownloader.downloadAndEnable(scId, coordinates, log);
                                    log.log("✓ " + added + " local libraries enabled. " + Helper.getResString(R.string.library_tools_missing_rebuild));
                                }, null);
                            })
                            .setNegativeButton(R.string.common_word_cancel, null)
                            .show();
                });
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
