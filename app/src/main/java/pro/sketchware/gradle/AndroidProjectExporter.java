package pro.sketchware.gradle;

import android.content.Context;

import com.besome.sketch.export.ExportProjectActivity;

import java.io.File;

import a.a.a.MapUtils;
import a.a.a.ProjectBuilder;
import a.a.a.eC;
import a.a.a.hC;
import a.a.a.iC;
import a.a.a.kC;
import a.a.a.lC;
import a.a.a.wq;
import a.a.a.yq;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.FileUtil;

/**
 * Generates the project as an Android Studio (Gradle) project in {@code mysc/<sc_id>}, the same way as
 * "Export project → Android Studio source", without zipping it. Used by "Upload to GitHub (Android project)"
 * and by the GitHub Actions build.
 */
public final class AndroidProjectExporter {

    private AndroidProjectExporter() {
    }

    /** From the project list: reads the saved project. */
    public static File export(Context context, String scId) throws Exception {
        hC fileManager = new hC(scId);
        kC resourceManager = new kC(scId);
        eC dataManager = new eC(scId);
        iC libraryManager = new iC(scId);
        fileManager.i();
        resourceManager.s();
        dataManager.g();
        dataManager.e();
        libraryManager.i();
        yq q = new yq(context.getApplicationContext(), wq.d(scId), lC.b(scId));
        return export(context, q, libraryManager, fileManager, dataManager, resourceManager);
    }

    /** With the given (possibly in-memory, from the editor) project managers. */
    public static File export(Context context, yq q, iC libraryManager, hC fileManager, eC dataManager, kC resourceManager) throws Exception {
        String scId = q.sc_id;
        FileUtil.deleteFile(q.projectMyscPath);

        /* Extract project type template */
        q.a(context.getApplicationContext(), wq.e("600"));

        ProjectBuilder builder = new ProjectBuilder(context.getApplicationContext(), q);
        q.a(libraryManager, fileManager, dataManager, yq.ExportType.ANDROID_STUDIO);
        builder.buildBuiltInLibraryInformation();
        q.b(fileManager, dataManager, libraryManager, builder.getBuiltInLibraryManager());

        if (MapUtils.a(lC.b(scId), "custom_icon")) {
            q.aa(wq.e() + File.separator + scId + File.separator + "mipmaps");
            if (MapUtils.a(lC.b(scId), "isIconAdaptive", false)) {
                q.createLauncherIconXml("""
                        <?xml version="1.0" encoding="utf-8"?>
                        <adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android" >
                        <background android:drawable="@mipmap/ic_launcher_background"/>
                        <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
                        <monochrome android:drawable="@mipmap/ic_launcher_monochrome"/>
                        </adaptive-icon>""");
            } else {
                q.a(wq.e() + File.separator + scId + File.separator + "icon.png");
            }
        }
        q.a();
        resourceManager.b(q.resDirectoryPath + File.separator + "drawable-xhdpi");
        resourceManager.c(q.resDirectoryPath + File.separator + "raw");
        resourceManager.a(q.assetsPath + File.separator + "fonts");
        q.f();

        FilePathUtil util = new FilePathUtil();
        File pathJava = new File(util.getPathJava(scId));
        File pathResources = new File(util.getPathResource(scId));
        File pathAssets = new File(util.getPathAssets(scId));
        File pathNativeLibraries = new File(util.getPathNativelibs(scId));
        if (pathJava.exists()) {
            FileUtil.copyDirectory(pathJava, new File(q.javaFilesPath + File.separator + q.packageNameAsFolders));
        }
        if (pathResources.exists()) {
            FileUtil.copyDirectory(pathResources, new File(q.resDirectoryPath));
        }
        ExportProjectActivity.deduplicateValuesStyles(new File(q.resDirectoryPath));
        String pathProguard = util.getPathProguard(scId);
        if (FileUtil.isExistFile(pathProguard)) {
            FileUtil.copyFile(pathProguard, q.proguardFilePath);
        }
        if (pathAssets.exists()) {
            FileUtil.copyDirectory(pathAssets, new File(q.assetsPath));
        }
        if (pathNativeLibraries.exists()) {
            FileUtil.copyDirectory(pathNativeLibraries, new File(q.generatedFilesPath, "jniLibs"));
        }
        return new File(q.projectMyscPath);
    }
}
