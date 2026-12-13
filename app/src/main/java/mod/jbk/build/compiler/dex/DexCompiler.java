package mod.jbk.build.compiler.dex;

import com.android.tools.r8.CompilationFailedException;
import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.LinkedList;

import a.a.a.ProjectBuilder;
import mod.hey.studios.project.ProjectSettings;
import pro.sketchware.utility.FileUtil;

public class DexCompiler {
    public static void compileDexFiles(ProjectBuilder builder) throws CompilationFailedException {
        int minApiLevel;

        try {
            minApiLevel = Integer.parseInt(builder.settings.getValue(
                    ProjectSettings.SETTING_MINIMUM_SDK_VERSION, "21"));
        } catch (NumberFormatException e) {
            throw new CompilationFailedException("Invalid minSdkVersion specified in Project Settings" + e.getMessage());
        }

        Collection<Path> programFiles = new LinkedList<>();
        if (builder.proguard.isShrinkingEnabled() && !builder.shrinkerSkipped) {
            programFiles.add(Paths.get(builder.yq.proguardClassesPath));
        } else {
            for (File file : FileUtil.listFilesRecursively(new File(builder.yq.compiledClassesPath), ".class")) {
                programFiles.add(file.toPath());
            }
        }

        Collection<Path> libraryFiles = new LinkedList<>();
        for (String jarPath : builder.getClasspath().split(":")) {
            libraryFiles.add(Paths.get(jarPath));
        }

        String desugarConfig = null;
        if (builder.isCoreLibraryDesugaringEnabled()) {
            /* Sketchware Arena: java.time & co. calls are rewritten to the desugared library (j$.…) */
            try {
                pro.sketchware.libraries.resolver.Desugaring.ensureDownloaded(line -> { });
                desugarConfig = pro.sketchware.libraries.resolver.Desugaring.configuration();
            } catch (java.io.IOException e) {
                throw new CompilationFailedException("Core library desugaring: " + e.getMessage());
            }
        }

        /* Sketchware Arena: per-class DEX cache, only the classes that changed are dexed (Fast build) */
        boolean shrinking = builder.proguard.isShrinkingEnabled() && !builder.shrinkerSkipped;
        if (!shrinking && "true".equals(builder.build_settings.getValue(
                mod.hey.studios.build.BuildSettings.SETTING_INCREMENTAL_BUILD, "true"))) {
            try {
                long start = System.currentTimeMillis();
                IncrementalDexer.Stats stats = IncrementalDexer.dex(new File(builder.yq.compiledClassesPath),
                        new File(builder.yq.binDirectoryPath, "dex-cache"), new File(builder.yq.binDirectoryPath, "dex"),
                        minApiLevel, libraryFiles, desugarConfig);
                mod.jbk.util.LogUtil.d("DexCompiler", "Incremental dex: " + stats + " in "
                        + (System.currentTimeMillis() - start) + " ms");
                return;
            } catch (Exception e) {
                mod.jbk.util.LogUtil.e("DexCompiler", "Incremental dex failed, dexing everything", e);
                FileUtil.deleteFile(new File(builder.yq.binDirectoryPath, "dex-cache").getAbsolutePath());
            }
        }

        D8Command.Builder command = D8Command.builder();
        if (desugarConfig != null) command.addDesugaredLibraryConfiguration(desugarConfig);
        D8.run(command
                .setMode(CompilationMode.RELEASE)
                .setIntermediate(true)
                .setMinApiLevel(minApiLevel)
                .addLibraryFiles(libraryFiles)
                .setOutput(new File(builder.yq.binDirectoryPath, "dex").toPath(), OutputMode.DexIndexed)
                .addProgramFiles(programFiles)
                .build());
    }
}
