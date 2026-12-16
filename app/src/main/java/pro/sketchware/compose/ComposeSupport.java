package pro.sketchware.compose;

import android.app.Activity;
import android.content.Context;

import androidx.annotation.Nullable;

import com.google.gson.Gson;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;
import pro.sketchware.R;
import pro.sketchware.libraries.LibraryTools;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.FileResConfig;
import pro.sketchware.utility.FileUtil;

/**
 * Jetpack Compose in the built-in builder: the Compose compiler plugin for kotlinc (its classes are part of
 * Sketchware, kotlinc finds them through a small JAR that only lists them), the libraries, a sample screen and the
 * small class that lets the Compose Preview screen show the app's {@code @Preview} functions.
 */
public final class ComposeSupport {

    public static final String COMPOSE_VERSION = "1.13.1";
    public static final String MATERIAL3_VERSION = "1.5.0";
    public static final String ACTIVITY_COMPOSE_VERSION = "1.13.0";

    /** The preview helper written into Compose apps (see {@link #PREVIEW_HOST_SOURCE}). */
    public static final String PREVIEW_HOST_CLASS = "sketchware.compose.preview.SketchwareComposePreview";

    private static final String RUNTIME_CLASS = "androidx/compose/runtime/Composer.class";
    private static final String UI_CLASS = "androidx/compose/ui/platform/ComposeView.class";

    private ComposeSupport() {
    }

    // ------------------------------------------------------------------ detection

    /** The project has the Compose UI library among its local libraries. */
    public static boolean projectUsesCompose(@Nullable String scId) {
        if (scId == null || scId.isEmpty()) return false;
        try {
            List<HashMap<String, Object>> list =
                    new mod.agus.jcoderz.editor.manage.library.locallibrary.ManageLocalLibrary(scId).list;
            if (list == null) return false;
            for (HashMap<String, Object> library : list) {
                Object name = library.get("name");
                Object jarPath = library.get("jarPath");
                if (!(jarPath instanceof String path)) continue;
                String n = name == null ? "" : name.toString().toLowerCase(Locale.ROOT);
                if (!n.startsWith("ui-") && !n.contains("compose")) continue;
                if (hasEntry(new File(path), UI_CLASS)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** The Compose runtime is on this classpath (":"-separated): kotlinc needs the Compose compiler plugin. */
    public static boolean classpathHasComposeRuntime(String classpath) {
        if (classpath == null) return false;
        for (String entry : classpath.split(File.pathSeparator)) {
            if (!entry.endsWith(".jar") || !entry.toLowerCase(Locale.ROOT).contains("runtime")) continue;
            if (hasEntry(new File(entry), RUNTIME_CLASS)) return true;
        }
        return false;
    }

    private static boolean hasEntry(File jar, String entry) {
        if (!jar.isFile()) return false;
        try (ZipFile zip = new ZipFile(jar)) {
            return zip.getEntry(entry) != null;
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ compiler plugin

    /**
     * A JAR with only the service files of the Compose compiler plugin. kotlinc loads plugins through a class
     * loader whose parent is Sketchware's, so the plugin classes (in Sketchware's APK) are found there.
     */
    public static File compilerPluginJar(Context context) throws IOException {
        File dir = new File(context.getFilesDir(), "kotlin-compiler-plugins");
        File jar = new File(dir, "compose-compiler-plugin-services-v1.jar");
        if (jar.isFile() && jar.length() > 0) return jar;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
        File tmp = new File(dir, jar.getName() + ".tmp");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(tmp))) {
            zip.putNextEntry(new ZipEntry("META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar"));
            zip.write("androidx.compose.compiler.plugins.kotlin.ComposePluginRegistrar\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("META-INF/services/org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor"));
            zip.write("androidx.compose.compiler.plugins.kotlin.ComposeCommandLineProcessor\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        if (!tmp.renameTo(jar)) throw new IOException("Can't write " + jar);
        return jar;
    }

    // ------------------------------------------------------------------ preview helper

    /**
     * Writes the preview helper into the generated sources ({@code javaDir}) of a Compose app, removes it from
     * other apps.
     */
    public static void updatePreviewHost(String scId, String javaDir) {
        File file = new File(javaDir, PREVIEW_HOST_CLASS.replace('.', '/') + ".java");
        if (!projectUsesCompose(scId)) {
            if (file.exists()) file.delete();
            return;
        }
        if (file.isFile() && PREVIEW_HOST_SOURCE.equals(FileUtil.readFile(file.getAbsolutePath()))) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        FileUtil.writeFile(file.getAbsolutePath(), PREVIEW_HOST_SOURCE);
    }

    // ------------------------------------------------------------------ Gradle export

    public static final String KOTLIN_VERSION = "2.3.21";

    /** The top-level build.gradle: the Compose compiler Gradle plugin (and the Kotlin it belongs to) for Compose apps. */
    public static String gradleRootBuildFile(String scId, String content) {
        if (!projectUsesCompose(scId)) return content;
        String anchor = "        classpath 'com.android.tools.build:gradle:";
        int at = content.indexOf(anchor);
        if (at < 0) return content;
        String lines = "        classpath 'org.jetbrains.kotlin:kotlin-gradle-plugin:" + KOTLIN_VERSION + "'\r\n"
                + "        classpath 'org.jetbrains.kotlin:compose-compiler-gradle-plugin:" + KOTLIN_VERSION + "'\r\n";
        return content.substring(0, at) + lines + content.substring(at);
    }

    // ------------------------------------------------------------------ set up

    public static List<ProjectLibraryDownloader.Coordinate> libraries() {
        List<ProjectLibraryDownloader.Coordinate> out = new ArrayList<>();
        out.add(new ProjectLibraryDownloader.Coordinate("androidx.compose.runtime", "runtime-android", COMPOSE_VERSION));
        out.add(new ProjectLibraryDownloader.Coordinate("androidx.compose.ui", "ui-android", COMPOSE_VERSION));
        out.add(new ProjectLibraryDownloader.Coordinate("androidx.compose.ui", "ui-tooling-preview-android", COMPOSE_VERSION));
        out.add(new ProjectLibraryDownloader.Coordinate("androidx.compose.foundation", "foundation-android", COMPOSE_VERSION));
        out.add(new ProjectLibraryDownloader.Coordinate("androidx.compose.material3", "material3-android", MATERIAL3_VERSION));
        out.add(new ProjectLibraryDownloader.Coordinate("androidx.activity", "activity-compose", ACTIVITY_COMPOSE_VERSION));
        return out;
    }

    /**
     * Downloads the Compose libraries into the project and adds {@code ComposeActivity.kt} (a sample screen with
     * previews, registered in the manifest) when there is no Kotlin file using Compose yet.
     */
    public static void setUp(Activity activity, String scId, String packageName, @Nullable Runnable onDone) {
        LibraryTools.runWithLog(activity, activity.getString(R.string.compose_setup_title), log -> {
            log.log("Downloading Jetpack Compose " + COMPOSE_VERSION + " (Material 3 " + MATERIAL3_VERSION + ")…");
            int added = ProjectLibraryDownloader.downloadAndEnable(scId, libraries(), log);
            log.log("✓ " + added + " local libraries enabled in the project");
            if (!projectUsesCompose(scId)) {
                throw new IOException("The Compose libraries couldn't be installed, see the log above");
            }
            String javaDir = new FilePathUtil().getPathJava(scId);
            boolean hasComposeCode = false;
            for (File kt : ComposePreviews.kotlinFiles(java.util.Collections.singletonList(new File(javaDir)))) {
                if (FileUtil.readFile(kt.getAbsolutePath()).contains("androidx.compose")) {
                    hasComposeCode = true;
                    break;
                }
            }
            if (!hasComposeCode) {
                File sample = new File(javaDir, "ComposeActivity.kt");
                if (!sample.exists()) {
                    FileUtil.writeFile(sample.getAbsolutePath(), String.format(SAMPLE_ACTIVITY, packageName));
                    log.log("✓ Added ComposeActivity.kt (Java/Kotlin manager) with a sample screen and previews");
                }
                FileResConfig frc = new FileResConfig(scId);
                ArrayList<String> activities = frc.getJavaManifestList();
                String fullName = packageName + ".ComposeActivity";
                if (!activities.contains(fullName)) {
                    activities.add(fullName);
                    FileUtil.writeFile(new FilePathUtil().getManifestJava(scId), new Gson().toJson(activities));
                    log.log("✓ ComposeActivity added to the AndroidManifest (open it with an Intent block)");
                }
            }
            log.log("");
            log.log(activity.getString(R.string.compose_setup_done));
        }, onDone);
    }

    private static final String SAMPLE_ACTIVITY = """
            package %s

            import android.content.res.Configuration
            import android.os.Bundle
            import androidx.activity.ComponentActivity
            import androidx.activity.compose.setContent
            import androidx.compose.foundation.isSystemInDarkTheme
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Button
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Surface
            import androidx.compose.material3.Text
            import androidx.compose.material3.darkColorScheme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.getValue
            import androidx.compose.runtime.mutableIntStateOf
            import androidx.compose.runtime.remember
            import androidx.compose.runtime.setValue
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.tooling.preview.Preview
            import androidx.compose.ui.unit.dp

            class ComposeActivity : ComponentActivity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    setContent {
                        AppTheme {
                            Surface(Modifier.fillMaxSize()) {
                                Greeting("Compose")
                            }
                        }
                    }
                }
            }

            @Composable
            fun AppTheme(content: @Composable () -> Unit) {
                MaterialTheme(
                    colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(),
                    content = content
                )
            }

            @Composable
            fun Greeting(name: String, modifier: Modifier = Modifier) {
                var count by remember { mutableIntStateOf(0) }
                Column(modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Hello $name!", style = MaterialTheme.typography.headlineMedium)
                    Text("You tapped $count times")
                    Button(onClick = { count++ }) {
                        Text("Tap me")
                    }
                }
            }

            @Preview(name = "Light", showBackground = true)
            @Composable
            fun GreetingPreview() {
                AppTheme {
                    Surface {
                        Greeting("Preview")
                    }
                }
            }

            @Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
            @Composable
            fun GreetingDarkPreview() {
                AppTheme {
                    Surface {
                        Greeting("Dark")
                    }
                }
            }
            """;

    /** Java 7 (the default Java level of projects), only stable Compose / AndroidX APIs. */
    public static final String PREVIEW_HOST_SOURCE = """
            package sketchware.compose.preview;

            import android.content.Context;
            import android.view.View;

            import androidx.compose.runtime.Composer;
            import androidx.compose.runtime.CompositionLocalKt;
            import androidx.compose.runtime.ProvidedValue;
            import androidx.compose.runtime.Recomposer;
            import androidx.compose.ui.platform.ComposeView;
            import androidx.compose.ui.platform.InspectionModeKt;
            import androidx.compose.ui.platform.WindowRecomposer_androidKt;
            import androidx.lifecycle.Lifecycle;
            import androidx.lifecycle.LifecycleOwner;
            import androidx.lifecycle.LifecycleRegistry;
            import androidx.lifecycle.ViewModelStore;
            import androidx.lifecycle.ViewModelStoreOwner;
            import androidx.lifecycle.ViewTreeLifecycleOwner;
            import androidx.lifecycle.ViewTreeViewModelStoreOwner;
            import androidx.savedstate.SavedStateRegistry;
            import androidx.savedstate.SavedStateRegistryController;
            import androidx.savedstate.SavedStateRegistryOwner;
            import androidx.savedstate.ViewTreeSavedStateRegistryOwner;

            import java.lang.reflect.Field;
            import java.lang.reflect.InvocationTargetException;
            import java.lang.reflect.Method;
            import java.lang.reflect.Modifier;

            import kotlin.Unit;
            import kotlin.coroutines.EmptyCoroutineContext;
            import kotlin.jvm.functions.Function2;

            /**
             * Added by Sketchware Arena to apps that use Jetpack Compose: shows one @Preview function in the Compose
             * Preview screen of Sketchware (the app's APK is loaded there, nothing here runs in the app itself).
             */
            public final class SketchwareComposePreview {

                private SketchwareComposePreview() {
                }

                /** A view showing className.methodName() (a @Composable function without parameters). */
                public static View create(Context context, String className, String methodName) throws Exception {
                    final Method method = find(Class.forName(className), methodName);
                    final Object instance = Modifier.isStatic(method.getModifiers()) ? null : instanceOf(method.getDeclaringClass());
                    final Owner owner = new Owner();
                    ComposeView view = new ComposeView(context);
                    ViewTreeLifecycleOwner.set(view, owner);
                    ViewTreeViewModelStoreOwner.set(view, owner);
                    ViewTreeSavedStateRegistryOwner.set(view, owner);
                    // its own recomposer: nothing is looked up in the views of the screen showing the preview
                    Recomposer recomposer = WindowRecomposer_androidKt.createLifecycleAwareWindowRecomposer(
                            view, EmptyCoroutineContext.INSTANCE, owner.getLifecycle());
                    view.setParentCompositionContext(recomposer);
                    final Function2<Composer, Integer, Unit> preview = new Function2<Composer, Integer, Unit>() {
                        @Override
                        public Unit invoke(Composer composer, Integer changed) {
                            Object[] args = new Object[method.getParameterTypes().length];
                            args[0] = composer;
                            for (int i = 1; i < args.length; i++) args[i] = 0;
                            try {
                                method.invoke(instance, args);
                            } catch (InvocationTargetException e) {
                                Throwable cause = e.getCause() != null ? e.getCause() : e;
                                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                                if (cause instanceof Error) throw (Error) cause;
                                throw new RuntimeException(cause);
                            } catch (IllegalAccessException e) {
                                throw new RuntimeException(e);
                            }
                            return Unit.INSTANCE;
                        }
                    };
                    view.setContent(new Function2<Composer, Integer, Unit>() {
                        @Override
                        public Unit invoke(Composer composer, Integer changed) {
                            // LocalInspectionMode.current is true, as in Android Studio's preview
                            ProvidedValue<?>[] values = {InspectionModeKt.getLocalInspectionMode().provides(Boolean.TRUE)};
                            CompositionLocalKt.CompositionLocalProvider(values, preview, composer, 0);
                            return Unit.INSTANCE;
                        }
                    });
                    view.setTag(owner);
                    return view;
                }

                /** Stops the preview's lifecycle (effects, view models). */
                public static void dispose(View view) {
                    Object tag = view.getTag();
                    if (tag instanceof Owner) ((Owner) tag).destroy();
                    if (view instanceof ComposeView) ((ComposeView) view).disposeComposition();
                }

                private static Method find(Class<?> type, String name) throws NoSuchMethodException {
                    for (Method m : type.getDeclaredMethods()) {
                        Class<?>[] p = m.getParameterTypes();
                        if (!m.getName().equals(name) || p.length < 2 || p[0] != Composer.class) continue;
                        boolean ints = true;
                        for (int i = 1; i < p.length; i++) ints &= p[i] == int.class;
                        if (!ints) continue;
                        m.setAccessible(true);
                        return m;
                    }
                    throw new NoSuchMethodException(type.getName() + "." + name + "() (a @Composable function without parameters)");
                }

                private static Object instanceOf(Class<?> type) throws Exception {
                    try {
                        Field f = type.getDeclaredField("INSTANCE"); // Kotlin object
                        f.setAccessible(true);
                        return f.get(null);
                    } catch (NoSuchFieldException e) {
                        java.lang.reflect.Constructor<?> c = type.getDeclaredConstructor();
                        c.setAccessible(true);
                        return c.newInstance();
                    }
                }

                private static final class Owner implements LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
                    private final LifecycleRegistry lifecycle = new LifecycleRegistry(this);
                    private final ViewModelStore store = new ViewModelStore();
                    private final SavedStateRegistryController controller = SavedStateRegistryController.create(this);

                    Owner() {
                        controller.performAttach();
                        controller.performRestore(null);
                        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
                    }

                    @Override
                    public Lifecycle getLifecycle() {
                        return lifecycle;
                    }

                    @Override
                    public ViewModelStore getViewModelStore() {
                        return store;
                    }

                    @Override
                    public SavedStateRegistry getSavedStateRegistry() {
                        return controller.getSavedStateRegistry();
                    }

                    void destroy() {
                        if (lifecycle.getCurrentState() != Lifecycle.State.DESTROYED) {
                            lifecycle.setCurrentState(Lifecycle.State.DESTROYED);
                            store.clear();
                        }
                    }
                }
            }
            """;
}
