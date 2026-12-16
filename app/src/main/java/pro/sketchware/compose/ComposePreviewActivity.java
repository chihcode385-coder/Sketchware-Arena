package pro.sketchware.compose;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.format.DateFormat;
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import dalvik.system.DexClassLoader;
import pro.sketchware.R;
import pro.sketchware.utility.FilePathUtil;

/**
 * Compose Preview: the {@code @Preview} functions of the project's Kotlin files, rendered from the last built APK
 * (with the app's own classes and resources) and interactive, like Android Studio's preview.
 * <p>
 * Runs in its own process ({@code :compose_preview}, plain framework views only): the app's code can't crash
 * Sketchware, and nothing of Sketchware's AndroidX is mixed with the app's.
 */
public class ComposePreviewActivity extends Activity {

    public static final String PROCESS_SUFFIX = ":compose_preview";
    public static final int RESULT_BUILD = 4201;
    public static final int RESULT_OPEN_FILE = 4202;

    private static final String TAG = "ComposePreview";
    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_APK = "apk";
    private static final String EXTRA_AFTER_BUILD = "after_build";
    private static final String EXTRA_FAILED = "failed";
    private static final String EXTRA_CRASH = "crash";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<View> rendered = new ArrayList<>();
    private final List<ComposePreviews.Entry> entries = new ArrayList<>();
    private ArrayList<String> failed;
    private String scId;
    private File apk;
    private LinearLayout list;
    private TextView status;
    private TextView warning;
    private ProgressBar progress;
    private ClassLoader appLoader;
    private Resources appResources;
    private Method createMethod;
    private Method disposeMethod;
    /** The preview being rendered (a crash now is blamed on it), or null. */
    private volatile String renderingKey;
    private boolean destroyed;

    public static Intent intent(Context context, String scId, File apk, boolean afterBuild) {
        Intent intent = new Intent(context, ComposePreviewActivity.class);
        intent.putExtra(EXTRA_SC_ID, scId);
        intent.putExtra(EXTRA_APK, apk.getAbsolutePath());
        intent.putExtra(EXTRA_AFTER_BUILD, afterBuild);
        return intent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        String apkPath = getIntent().getStringExtra(EXTRA_APK);
        apk = apkPath == null ? null : new File(apkPath);
        failed = getIntent().getStringArrayListExtra(EXTRA_FAILED);
        if (failed == null) failed = new ArrayList<>();
        installCrashHandler();
        setTitle(R.string.compose_preview_title);
        buildLayout();
        String crash = getIntent().getStringExtra(EXTRA_CRASH);
        if (crash != null) showWarning(getString(R.string.compose_preview_crashed, firstLines(crash, 12)));
        load();
    }

    // ------------------------------------------------------------------ UI

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private void buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(8), dp(8), dp(8));
        status = new TextView(this);
        status.setTextSize(13);
        bar.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        progress = new ProgressBar(this);
        bar.addView(progress, new LinearLayout.LayoutParams(dp(24), dp(24)));
        Button build = new Button(this);
        build.setText(R.string.compose_preview_build);
        build.setOnClickListener(v -> requestBuild());
        bar.addView(build);
        root.addView(bar);

        warning = new TextView(this);
        warning.setPadding(dp(16), dp(10), dp(16), dp(10));
        warning.setBackgroundColor(0xFFFFF3E0);
        warning.setTextColor(0xFF7A4100);
        warning.setTextSize(13);
        warning.setVisibility(View.GONE);
        root.addView(warning);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    private void showWarning(String text) {
        if (warning.getVisibility() == View.VISIBLE && warning.getText().length() > 0) {
            warning.setText(warning.getText() + "\n\n" + text);
        } else {
            warning.setText(text);
        }
        warning.setVisibility(View.VISIBLE);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.compose_preview_build)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) {
            requestBuild();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void requestBuild() {
        setResult(RESULT_BUILD);
        finish();
    }

    private void openSource(ComposePreviews.Entry entry) {
        Intent data = new Intent();
        data.putExtra("file", entry.file.getAbsolutePath());
        data.putExtra("line", entry.line);
        setResult(RESULT_OPEN_FILE, data);
        finish();
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        status.setText(R.string.compose_preview_loading);
        new Thread(() -> {
            List<ComposePreviews.Entry> found;
            String problem = null;
            long newestSource = 0;
            try {
                List<File> files = ComposePreviews.kotlinFiles(
                        Collections.singletonList(new File(new FilePathUtil().getPathJava(scId))));
                for (File f : files) newestSource = Math.max(newestSource, f.lastModified());
                found = ComposePreviews.scan(files);
            } catch (Throwable t) {
                found = new ArrayList<>();
                problem = String.valueOf(t);
            }
            boolean apkReady = apk != null && apk.isFile();
            if (apkReady && !found.isEmpty()) {
                try {
                    prepareApp();
                } catch (Throwable t) {
                    Log.e(TAG, "Couldn't load the APK", t);
                    problem = getString(R.string.compose_preview_load_failed, describe(t));
                }
            }
            final List<ComposePreviews.Entry> result = found;
            final String loadProblem = problem;
            final boolean stale = apkReady && newestSource > apk.lastModified();
            runOnUiThread(() -> {
                if (destroyed) return;
                entries.clear();
                entries.addAll(result);
                showEntries(apkReady, stale, loadProblem);
            });
        }, "ComposePreviewLoader").start();
    }

    /** Loads the APK: its classes (nothing of Sketchware's, only the Android framework) and its resources. */
    private void prepareApp() throws Exception {
        File dir = new File(getCodeCacheDir(), "compose-preview");
        File copy = new File(dir, "app-" + apk.lastModified() + "-" + apk.length() + ".apk");
        if (!copy.isFile()) {
            deleteRecursively(dir);
            if (!dir.mkdirs() && !dir.isDirectory()) throw new java.io.IOException("Can't create " + dir);
            File tmp = new File(dir, "tmp.apk");
            try (InputStream in = new FileInputStream(apk); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            if (!tmp.renameTo(copy)) throw new java.io.IOException("Can't write " + copy);
        }
        // Android 14+ refuses to load writable DEX files
        copy.setWritable(false, false);
        copy.setReadOnly();
        File optimized = new File(dir, "oat");
        optimized.mkdirs();
        appLoader = new DexClassLoader(copy.getAbsolutePath(), optimized.getAbsolutePath(), null,
                Context.class.getClassLoader());

        PackageManager pm = getPackageManager();
        PackageInfo info = pm.getPackageArchiveInfo(copy.getAbsolutePath(), 0);
        if (info == null || info.applicationInfo == null) throw new IllegalStateException("Not an APK: " + apk);
        ApplicationInfo appInfo = info.applicationInfo;
        appInfo.sourceDir = copy.getAbsolutePath();
        appInfo.publicSourceDir = copy.getAbsolutePath();
        appResources = pm.getResourcesForApplication(appInfo);

        Class<?> host;
        try {
            host = appLoader.loadClass(ComposeSupport.PREVIEW_HOST_CLASS);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(getString(R.string.compose_preview_missing_host));
        }
        createMethod = host.getMethod("create", Context.class, String.class, String.class);
        disposeMethod = host.getMethod("dispose", View.class);
    }

    private void showEntries(boolean apkReady, boolean stale, String problem) {
        progress.setVisibility(View.GONE);
        list.removeAllViews();
        if (!apkReady) {
            status.setText(R.string.compose_preview_no_apk);
        } else {
            status.setText(getString(R.string.compose_preview_status, entries.size(),
                    DateFormat.getTimeFormat(this).format(apk.lastModified())));
        }
        if (stale) showWarning(getString(R.string.compose_preview_stale));
        if (problem != null) showWarning(problem);
        if (entries.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.compose_preview_none);
            empty.setPadding(dp(8), dp(24), dp(8), dp(8));
            list.addView(empty);
            return;
        }
        List<FrameLayout> frames = new ArrayList<>();
        String group = null;
        for (ComposePreviews.Entry entry : entries) {
            if (!entry.group.isEmpty() && !entry.group.equals(group)) {
                TextView header = new TextView(this);
                header.setText(entry.group);
                header.setTypeface(Typeface.DEFAULT_BOLD);
                header.setTextSize(15);
                header.setPadding(dp(4), dp(16), dp(4), 0);
                list.addView(header);
            }
            group = entry.group;
            frames.add(addCard(entry));
        }
        if (createMethod != null) renderNext(0, frames);
    }

    private FrameLayout addCard(ComposePreviews.Entry entry) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(12);
        list.addView(card, cardParams);

        TextView title = new TextView(this);
        title.setText(entry.title());
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(14);
        card.addView(title);
        TextView subtitle = new TextView(this);
        StringBuilder details = new StringBuilder(entry.file.getName()).append(':').append(entry.line);
        if (entry.night) details.append(" · Dark");
        if (entry.widthDp > 0 || entry.heightDp > 0) {
            details.append(" · ").append(entry.widthDp > 0 ? entry.widthDp + "dp" : "wrap")
                    .append(" × ").append(entry.heightDp > 0 ? entry.heightDp + "dp" : "wrap");
        }
        if (entry.fontScale != 1f) details.append(" · font ×").append(entry.fontScale);
        if (!entry.locale.isEmpty()) details.append(" · ").append(entry.locale);
        details.append("  ·  ").append(getString(R.string.compose_preview_open_source));
        subtitle.setText(details);
        subtitle.setTextSize(12);
        subtitle.setTextColor(0xFF1565C0);
        card.addView(subtitle);
        View.OnClickListener open = v -> openSource(entry);
        title.setOnClickListener(open);
        subtitle.setOnClickListener(open);

        FrameLayout frame = new BoundedFrame(this, (int) (getResources().getDisplayMetrics().heightPixels * 0.8f));
        GradientDrawable border = new GradientDrawable();
        border.setStroke(dp(1), 0xFFBDBDBD);
        border.setColor(entry.showBackground ? background(entry) : 0xFFF5F5F5);
        frame.setBackground(border);
        frame.setPadding(dp(1), dp(1), dp(1), dp(1));
        LinearLayout.LayoutParams frameParams = new LinearLayout.LayoutParams(
                entry.widthDp > 0 ? dp(entry.widthDp) + dp(2) : ViewGroup.LayoutParams.WRAP_CONTENT,
                entry.heightDp > 0 ? dp(entry.heightDp) + dp(2) : ViewGroup.LayoutParams.WRAP_CONTENT);
        frameParams.topMargin = dp(6);
        card.addView(frame, frameParams);
        frame.setTag(entry);

        String message = null;
        if (entry.unsupported != null) {
            message = entry.unsupported;
        } else if (failed.contains(entry.key())) {
            message = getString(R.string.compose_preview_failed_before);
        } else if (createMethod == null) {
            message = getString(R.string.compose_preview_not_rendered);
        }
        if (message != null) frame.addView(note(message));
        return frame;
    }

    private TextView note(String text) {
        TextView note = new TextView(this);
        note.setText(text);
        note.setTextSize(12);
        note.setTextColor(0xFF616161);
        note.setPadding(dp(12), dp(12), dp(12), dp(12));
        return note;
    }

    private static int background(ComposePreviews.Entry entry) {
        if (entry.backgroundColor != 0) return (int) entry.backgroundColor;
        return entry.night ? 0xFF121212 : Color.WHITE;
    }

    /** One preview after the other, so a crash is blamed on the right one. */
    private void renderNext(int index, List<FrameLayout> frames) {
        if (destroyed) return;
        if (index >= frames.size()) {
            renderingKey = null;
            return;
        }
        FrameLayout frame = frames.get(index);
        ComposePreviews.Entry entry = (ComposePreviews.Entry) frame.getTag();
        if (frame.getChildCount() > 0) {
            renderNext(index + 1, frames);
            return;
        }
        renderingKey = entry.key();
        try {
            Context context = new PreviewContext(this, resourcesFor(entry), appLoader, entry.night);
            View view = (View) createMethod.invoke(null, context, entry.className, entry.methodName);
            rendered.add(view);
            frame.addView(view, new FrameLayout.LayoutParams(
                    entry.widthDp > 0 ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT,
                    entry.heightDp > 0 ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT));
        } catch (Throwable t) {
            Log.e(TAG, "Preview " + entry.key(), t);
            frame.addView(note(getString(R.string.compose_preview_failed, describe(t))));
        }
        // the first frames of the composition run before the next preview starts
        handler.postDelayed(() -> renderNext(index + 1, frames), 250);
    }

    private Resources resourcesFor(ComposePreviews.Entry entry) {
        Configuration config = new Configuration(appResources.getConfiguration());
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (entry.night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        if (entry.fontScale > 0) config.fontScale = entry.fontScale;
        if (!entry.locale.isEmpty()) config.setLocale(Locale.forLanguageTag(entry.locale.replace("-r", "-")));
        AssetManager assets = appResources.getAssets();
        @SuppressWarnings("deprecation")
        Resources resources = new Resources(assets, appResources.getDisplayMetrics(), config);
        return resources;
    }

    private static String describe(Throwable t) {
        while (t instanceof InvocationTargetException && t.getCause() != null) t = t.getCause();
        String message = t.getMessage();
        return t.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private static String firstLines(String text, int count) {
        String[] lines = text.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(count, lines.length); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }

    // ------------------------------------------------------------------ crashes

    /** An exception of the app's code on the main thread: open this screen again, without that preview. */
    private void installCrashHandler() {
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                Intent again = new Intent(getIntent());
                ArrayList<String> failedNow = new ArrayList<>(failed);
                String key = renderingKey;
                if (key != null && !failedNow.contains(key)) failedNow.add(key);
                again.putStringArrayListExtra(EXTRA_FAILED, failedNow);
                again.putExtra(EXTRA_CRASH, Log.getStackTraceString(throwable));
                again.putExtra(EXTRA_AFTER_BUILD, false);
                again.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
                startActivity(again);
            } catch (Throwable ignored) {
            }
            Process.killProcess(Process.myPid());
            System.exit(10);
        });
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        if (disposeMethod != null) {
            for (View view : rendered) {
                try {
                    disposeMethod.invoke(null, view);
                } catch (Throwable ignored) {
                }
            }
        }
        rendered.clear();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ helpers

    /** The app's resources and classes, with the preview's configuration (dark, font scale, locale). */
    private static final class PreviewContext extends ContextThemeWrapper {
        private final Resources resources;
        private final ClassLoader loader;
        private final boolean night;
        private Resources.Theme theme;

        PreviewContext(Context base, Resources resources, ClassLoader loader, boolean night) {
            super(base, 0);
            this.resources = resources;
            this.loader = loader;
            this.night = night;
        }

        @Override
        public Resources getResources() {
            return resources;
        }

        @Override
        public AssetManager getAssets() {
            return resources.getAssets();
        }

        @Override
        public ClassLoader getClassLoader() {
            return loader;
        }

        @Override
        public Resources.Theme getTheme() {
            if (theme == null) {
                theme = resources.newTheme();
                theme.applyStyle(night ? android.R.style.Theme_DeviceDefault_NoActionBar
                        : android.R.style.Theme_DeviceDefault_Light_NoActionBar, true);
            }
            return theme;
        }

        @Override
        public void setTheme(int resid) {
            getTheme().applyStyle(resid, true);
        }
    }

    /** Gives an unlimited height (inside the scroll view) a maximum, like Android Studio's preview. */
    private static final class BoundedFrame extends FrameLayout {
        private final int maxHeight;

        BoundedFrame(Context context, int maxHeight) {
            super(context);
            this.maxHeight = maxHeight;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }
}
