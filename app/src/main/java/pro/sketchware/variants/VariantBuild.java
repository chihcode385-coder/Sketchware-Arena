package pro.sketchware.variants;

import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import a.a.a.ProjectBuilder;
import pro.sketchware.utility.FilePathUtil;

/** The built-in builder's side of {@link BuildVariants}. */
public final class VariantBuild {

    private static final String TAG = "VariantBuild";

    private VariantBuild() {
    }

    /** Run builds are debug, exported APKs / AABs are release. */
    public static boolean isDebug(ProjectBuilder builder) {
        return builder.yq.N == null || builder.yq.N.isDebugBuild;
    }

    public static String applicationId(ProjectBuilder builder) {
        String pkg = builder.yq.packageName;
        if (isDebug(builder)) return pkg;
        String id = BuildVariants.releaseApplicationId(builder.yq.sc_id, pkg);
        return id == null ? pkg : id;
    }

    public static String versionCode(ProjectBuilder builder) {
        return BuildVariants.versionCode(builder.yq.sc_id, builder.yq.versionCode);
    }

    public static String versionName(ProjectBuilder builder) {
        return BuildVariants.versionName(builder.yq.sc_id, builder.yq.versionName, isDebug(builder));
    }

    /**
     * Writes {@code <package>.BuildConfig} into the generated sources (gen/), unless the project has its own
     * BuildConfig class in that package.
     */
    public static void writeBuildConfig(ProjectBuilder builder) {
        String pkg = builder.yq.packageName;
        if (pkg == null || pkg.isEmpty()) return;
        File generated = new File(builder.yq.rJavaDirectoryPath, pkg.replace('.', File.separatorChar) + File.separator + "BuildConfig.java");
        List<File> roots = new ArrayList<>();
        roots.add(new File(new FilePathUtil().getPathJava(builder.yq.sc_id)));
        roots.add(new File(builder.yq.javaFilesPath));
        roots.addAll(BuildVariants.sourceDirs(builder.yq.sc_id));
        roots.addAll(pro.sketchware.modules.ModuleBuildMerger.sourceDirs(builder.getAndroidModules()));
        for (File root : roots) {
            if (hasOwnBuildConfig(root, pkg, 0)) {
                if (generated.exists()) generated.delete();
                return;
            }
        }
        String source = BuildVariants.buildConfigSource(builder.yq.sc_id, pkg, applicationId(builder), isDebug(builder),
                versionCode(builder), versionName(builder));
        try {
            File parent = generated.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(generated.toPath(), source.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.w(TAG, "Couldn't write BuildConfig", e);
        }
    }

    private static boolean hasOwnBuildConfig(File dir, String pkg, int depth) {
        if (dir == null || depth > 12) return false;
        File[] children = dir.listFiles();
        if (children == null) return false;
        for (File f : children) {
            if (f.isDirectory()) {
                if (hasOwnBuildConfig(f, pkg, depth + 1)) return true;
            } else if (f.getName().equals("BuildConfig.java") || f.getName().equals("BuildConfig.kt")) {
                try {
                    String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                    if (text.contains("package " + pkg + ";") || text.contains("package " + pkg + "\n")
                            || text.contains("package " + pkg + "\r")) {
                        return true;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return false;
    }

    /** Exported app with a flavor application ID: provider authorities follow it. */
    public static void renameManifestAuthorities(ProjectBuilder builder) {
        String id = applicationId(builder);
        String pkg = builder.yq.packageName;
        if (id.equals(pkg)) return;
        File manifest = new File(builder.yq.androidManifestPath);
        if (!manifest.isFile()) return;
        try {
            String text = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
            String renamed = BuildVariants.renameAuthorities(text, pkg, id);
            if (!renamed.equals(text)) Files.write(manifest.toPath(), renamed.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.w(TAG, "Couldn't rename the provider authorities", e);
        }
    }

    /** Generated values (flavor app name) folder: bin/variant-values/values, null if not needed. */
    public static File writeGeneratedValues(ProjectBuilder builder) {
        String xml = BuildVariants.generatedValues(builder.yq.sc_id);
        if (xml == null) return null;
        File dir = new File(builder.yq.binDirectoryPath, "variant-values");
        File values = new File(dir, "values");
        try {
            values.mkdirs();
            Files.write(new File(values, "variant_strings.xml").toPath(), xml.getBytes(StandardCharsets.UTF_8));
            return dir;
        } catch (Exception e) {
            Log.w(TAG, "Couldn't write the flavor's app name", e);
            return null;
        }
    }
}
