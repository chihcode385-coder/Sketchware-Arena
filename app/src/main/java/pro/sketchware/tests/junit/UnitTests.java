package pro.sketchware.tests.junit;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The project's tests, stored like in Android Studio:
 * <pre>
 *   data/&lt;sc_id&gt;/files/test/java/...         JUnit tests (run on the phone, in a separate process)
 *   data/&lt;sc_id&gt;/files/androidTest/java/...  instrumented (Espresso) tests (run inside the app on a device)
 * </pre>
 * Both are part of the project's files (backups, Git, Gradle export). Pure Java so it can be tested on the JVM.
 */
public final class UnitTests {

    public static final String JUNIT_VERSION = "4.13.2";

    public enum Kind {
        UNIT("test"), INSTRUMENTED("androidTest");

        public final String folder;

        Kind(String folder) {
            this.folder = folder;
        }
    }

    /** A test class found in the sources. */
    public static final class TestClass {
        public final File file;
        public final String className;
        public final List<String> methods;

        TestClass(File file, String className, List<String> methods) {
            this.file = file;
            this.className = className;
            this.methods = methods;
        }

        public String simpleName() {
            int dot = className.lastIndexOf('.');
            return dot < 0 ? className : className.substring(dot + 1);
        }
    }

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern TEST_METHOD = Pattern.compile(
            "@(?:org\\.junit\\.)?Test\\b(?:\\s*\\([^)]*\\))?\\s+(?:@\\w+(?:\\([^)]*\\))?\\s+)*public\\s+(?:final\\s+)?void\\s+(\\w+)\\s*\\(");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");

    private UnitTests() {
    }

    public static File sourceDir(File sketchwareRoot, String scId, Kind kind) {
        return new File(sketchwareRoot, "data/" + scId + "/files/" + kind.folder + "/java");
    }

    public static List<File> sourceFiles(File dir) {
        List<File> out = new ArrayList<>();
        collect(dir, out);
        Collections.sort(out);
        return out;
    }

    private static void collect(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".java")) out.add(f);
        }
    }

    /** Test classes (classes with at least one {@code @Test public void} method) in {@code dir}. */
    public static List<TestClass> testClasses(File dir) {
        List<TestClass> out = new ArrayList<>();
        for (File f : sourceFiles(dir)) {
            try {
                String source = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                TestClass c = parse(f, source);
                if (c != null) out.add(c);
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    static TestClass parse(File file, String source) {
        String code = LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll(" ")).replaceAll(" ");
        List<String> methods = new ArrayList<>();
        Matcher m = TEST_METHOD.matcher(code);
        while (m.find()) methods.add(m.group(1));
        if (methods.isEmpty()) return null;
        Matcher p = PACKAGE.matcher(code);
        String pkg = p.find() ? p.group(1) : "";
        String name = file.getName().substring(0, file.getName().length() - ".java".length());
        return new TestClass(file, pkg.isEmpty() ? name : pkg + "." + name, methods);
    }

    // ------------------------------------------------------------------ templates

    /** Creates {@code <package>/<name>.java} from a template; returns the file. */
    public static File create(File sketchwareRoot, String scId, Kind kind, String packageName, String className,
                              String template) throws IOException {
        File dir = new File(sourceDir(sketchwareRoot, scId, kind), packageName.replace('.', '/'));
        File file = new File(dir, className + ".java");
        if (file.exists()) throw new IOException(file.getName() + " already exists");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Couldn't create " + dir);
        String source = template.replace("$PACKAGE$", packageName).replace("$CLASS$", className);
        Files.write(file.toPath(), source.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    public static final String TEMPLATE_UNIT = """
            package $PACKAGE$;

            import static org.junit.Assert.*;

            import org.junit.Before;
            import org.junit.Test;

            /**
             * JUnit tests: they run on the phone (Run options → Tests → Run), without the app's screens.
             * Test the project's own Java / Kotlin classes here (Java manager files, libraries).
             * Android classes like TextUtils or Uri work; screens and resources need an Espresso test.
             */
            public class $CLASS$ {

                private int base;

                @Before
                public void setUp() {
                    base = 40;
                }

                @Test
                public void addition_isCorrect() {
                    assertEquals(42, base + 2);
                }

                @Test
                public void text_isTrimmed() {
                    assertEquals("Sketchware", "  Sketchware ".trim());
                    assertTrue("Sketchware".startsWith("Sketch"));
                }
            }
            """;

    public static final String TEMPLATE_INSTRUMENTED = """
            package $PACKAGE$;

            import static androidx.test.espresso.Espresso.onView;
            import static androidx.test.espresso.action.ViewActions.click;
            import static androidx.test.espresso.assertion.ViewAssertions.matches;
            import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
            import static androidx.test.espresso.matcher.ViewMatchers.withId;

            import androidx.test.ext.junit.rules.ActivityScenarioRule;
            import androidx.test.ext.junit.runners.AndroidJUnit4;

            import org.junit.Rule;
            import org.junit.Test;
            import org.junit.runner.RunWith;

            /**
             * Espresso test: runs inside the app on a phone / emulator and uses the real screens.
             */
            @RunWith(AndroidJUnit4.class)
            public class $CLASS$ {

                @Rule
                public ActivityScenarioRule<MainActivity> rule = new ActivityScenarioRule<>(MainActivity.class);

                @Test
                public void mainScreen_isShown() {
                    // onView(withId(R.id.button1)).perform(click());
                    // onView(withId(R.id.textview1)).check(matches(withText("Hello")));
                    onView(withId(android.R.id.content)).check(matches(isDisplayed()));
                }
            }
            """;

    // ------------------------------------------------------------------ Gradle export

    /**
     * Adds the tests to an exported Gradle project ({@code app/src/test/java}, {@code app/src/androidTest/java})
     * with their dependencies, so {@code ./gradlew test} / {@code connectedAndroidTest} run them.
     */
    public static void addToGradleProject(File sketchwareRoot, String scId, File gradleProject) throws IOException {
        File unit = sourceDir(sketchwareRoot, scId, Kind.UNIT);
        File instrumented = sourceDir(sketchwareRoot, scId, Kind.INSTRUMENTED);
        boolean hasUnit = !sourceFiles(unit).isEmpty();
        boolean hasInstrumented = !sourceFiles(instrumented).isEmpty();
        if (!hasUnit && !hasInstrumented) return;
        if (hasUnit) copyDir(unit, new File(gradleProject, "app/src/test/java"));
        if (hasInstrumented) copyDir(instrumented, new File(gradleProject, "app/src/androidTest/java"));
        File buildGradle = new File(gradleProject, "app/build.gradle");
        if (!buildGradle.isFile()) return;
        String gradle = new String(Files.readAllBytes(buildGradle.toPath()), StandardCharsets.UTF_8);
        if (gradle.contains("// Sketchware Arena: tests")) return;
        StringBuilder sb = new StringBuilder(gradle);
        if (!gradle.endsWith("\n")) sb.append('\n');
        sb.append("\n// Sketchware Arena: tests (Run options → Tests)\n");
        if (hasInstrumented) {
            sb.append("android {\n    defaultConfig {\n")
                    .append("        testInstrumentationRunner \"androidx.test.runner.AndroidJUnitRunner\"\n")
                    .append("    }\n}\n");
        }
        sb.append("dependencies {\n");
        if (hasUnit) sb.append("    testImplementation 'junit:junit:").append(JUNIT_VERSION).append("'\n");
        if (hasInstrumented) {
            sb.append("    androidTestImplementation 'androidx.test.ext:junit:").append(EspressoLibraries.EXT_JUNIT).append("'\n")
                    .append("    androidTestImplementation 'androidx.test:runner:").append(EspressoLibraries.RUNNER).append("'\n")
                    .append("    androidTestImplementation 'androidx.test:rules:").append(EspressoLibraries.RULES).append("'\n")
                    .append("    androidTestImplementation 'androidx.test.espresso:espresso-core:").append(EspressoLibraries.ESPRESSO).append("'\n");
        }
        sb.append("}\n");
        Files.write(buildGradle.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    static void copyDir(File from, File to) throws IOException {
        File[] children = from.listFiles();
        if (children == null) return;
        if (!to.isDirectory() && !to.mkdirs()) throw new IOException("Couldn't create " + to);
        for (File c : children) {
            File target = new File(to, c.getName());
            if (c.isDirectory()) copyDir(c, target);
            else Files.copy(c.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
