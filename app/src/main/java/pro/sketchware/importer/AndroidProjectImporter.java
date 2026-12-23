package pro.sketchware.importer;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Pair;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ProjectLibraryBean;
import com.besome.sketch.beans.ProjectResourceBean;
import com.besome.sketch.beans.ViewBean;
import com.google.gson.Gson;

import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import a.a.a.DateTimeUtils;
import a.a.a.DeviceUtils;
import a.a.a.eC;
import a.a.a.hC;
import a.a.a.iC;
import a.a.a.kC;
import a.a.a.lC;
import a.a.a.oB;
import a.a.a.wq;
import mod.hey.studios.project.ProjectSettings;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.managers.inject.InjectRootLayoutManager;
import pro.sketchware.tools.ViewBeanParser;

/**
 * Imports a regular Android Studio / Gradle (or Eclipse) project into a new Sketchware project:
 * <ul>
 *     <li>Every Java activity becomes a Sketchware activity, its layout goes to the Designer
 *     (views + root layout) and its code is converted into variables, lists, components,
 *     view/activity events, More Blocks and onCreate blocks ({@link JavaLogicConverter}).</li>
 *     <li>Other layouts become custom views, other classes go to the Java manager
 *     (files/java), resources/assets/native libs are copied, the manifest is translated into
 *     Sketchware's AndroidManifest injections.</li>
 * </ul>
 * Runs synchronously; call it from a background thread.
 */
public class AndroidProjectImporter {

    public interface Listener {
        void onLog(String message);

        void onWarning(String message);

        void onProgress(int percent, String step);
    }

    public static class Options {
        public String projectName;
        public String appName;
        public String packageName;
        public boolean convertBlocks = true;
        public boolean copyResources = true;
        /** Download the Gradle dependencies like the Library Manager and enable them as local libraries */
        public boolean downloadLibraries = true;
        public String folderId;
        /**
         * Project language ({@link pro.sketchware.project.ProjectLanguage}): JAVA / KOTLIN / FLUTTER, null = automatic
         * (Kotlin when the activities are Kotlin). FLUTTER: the screens are converted to Sketchware views + blocks as
         * usual and the project generates a Flutter (Dart) app from them.
         */
        public String language;
        /** Keep the other Gradle modules of the project (Design drawer → Android modules) */
        public boolean importModules = true;
        /**
         * Keep the original Android Studio project too, as the project's Gradle project ({@code mysc/<sc_id>-gradle}):
         * ONE project that builds either with Sketchware (the converted screens / blocks) or with Terminal / GitHub
         * (real Gradle on the original sources, as they were imported).
         */
        public boolean keepOriginal = true;
        /** Build with Terminal (Gradle on the original project) instead of Sketchware's build after the import */
        public boolean buildWithGradle;
    }

    public static class Report {
        public String scId;
        public int activities;
        public int customViews;
        public int views;
        public int blockStatements;
        public int sourceStatements;
        public int moreBlocks;
        public int events;
        public int variables;
        public int lists;
        public int components;
        public int rawMembers;
        public int javaFiles;
        public int resourceFiles;
        /** local libraries downloaded and enabled for the project */
        public int libraries;
        /** Gradle modules kept (Design drawer → Android modules) */
        public int modules;
        /** files of the original project kept as the project's Gradle project (0 = not kept) */
        public int originalFiles;
        public final List<String> warnings = new ArrayList<>();
    }

    private static final Pattern SET_CONTENT_VIEW = Pattern.compile("setContentView\\s*\\(\\s*R\\.layout\\.(\\w+)\\s*\\)");
    private static final Pattern BINDING_INFLATE = Pattern.compile("\\b(\\w+)Binding\\s*\\.\\s*inflate\\s*\\(");
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    private final Context context;
    private final Listener listener;
    private final Report report = new Report();

    public AndroidProjectImporter(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    /** Headless read-only preview. run() requires the Context constructor. */
    public AndroidProjectImporter(Listener listener) { this.context = null; this.listener = listener; }

    public static AndroidProjectScanner.ProjectInfo scan(File root, Listener listener) throws IOException {
        return new AndroidProjectScanner(listener::onLog).scan(root);
    }

    // ---------------------------------------------------------------- planning

    private static class ScreenPlan {
        AndroidProjectScanner.ActivityInfo info;
        String fileName;
        String sourceText;
        String newClassName;
        String layoutName;
        String xmlName;
        ProjectFileBean bean;
        Map<String, Integer> viewTypes = new HashMap<>();
        boolean converted;
    }

    private void log(String message) {
        listener.onLog(message);
    }

    private void warn(String message) {
        report.warnings.add(message);
        listener.onWarning(message);
    }

    /** Prepared conversions are the exact logic shown in the read-only preview, reused at commit. */
    private final Map<String, ActivityImportPipeline.Conversion> prepared = new LinkedHashMap<>();
    private AndroidProjectScanner.ProjectInfo preparedInfo;
    private String preparedOptions;
    private final Map<File, String> preparedInputs = new LinkedHashMap<>();
    private void verifyPreparedInputs() throws IOException {
        for (Map.Entry<File, String> entry : preparedInputs.entrySet())
            if (!entry.getValue().equals(AndroidProjectScanner.readText(entry.getKey())))
                throw new IOException("Source/layout changed after preview: " + entry.getKey() + ". Preview again; nothing was created.");
    }
    public List<ImportReviewUi.ReportScreen> preview(AndroidProjectScanner.ProjectInfo info, Options options) throws Exception {
        prepared.clear(); preparedInputs.clear(); preparedInfo = null;
        List<ScreenPlan> plans = planScreens(info);
        String pkg = isEmpty(options.packageName) ? info.codePackage() : options.packageName.trim();
        Map<String, String> simple = new LinkedHashMap<>(), fqcn = new LinkedHashMap<>(), layouts = new HashMap<>();
        Set<String> names = new HashSet<>(), packages = new HashSet<>();
        for (ScreenPlan p : plans) {
            simple.put(p.info.simpleName(), p.newClassName); fqcn.put(p.info.className, pkg + "." + p.newClassName);
            names.add(p.newClassName); if (p.layoutName != null) layouts.put(p.layoutName, p.fileName);
        }
        for (String source : info.sourceFiles.keySet()) if (!fqcn.containsKey(source)) {
            int dot = source.lastIndexOf('.'); if (dot > 0) packages.add(source.substring(0, dot));
        }
        List<ImportReviewUi.ReportScreen> out = new ArrayList<>();
        for (ScreenPlan p : plans) {
            File layout = p.layoutName == null ? null : info.layouts.get(p.layoutName);
            preparedInputs.put(p.info.sourceFile, p.sourceText);
            if (layout != null) preparedInputs.put(layout, AndroidProjectScanner.readText(layout));
            if (layout != null) try { for (ViewBean v : parseLayout(layout, p.xmlName, null)) p.viewTypes.put(v.id, v.type); }
            catch (Exception invalid) { warn("Preview: " + p.newClassName + " layout could not be parsed: " + invalid.getMessage()); }
            JavaLogicConverter.Context ctx = new JavaLogicConverter.Context();
            ctx.activityName = p.newClassName; ctx.targetPackage = pkg; ctx.convertBlocks = options.convertBlocks;
            ctx.views = p.viewTypes; ctx.classRenames = simple; ctx.fqcnRenames = fqcn; ctx.layoutRenames = layouts;
            ctx.screenNames = names; ctx.packagesWithSources = packages;
            ActivityImportPipeline.Conversion c = ActivityImportPipeline.convert(ctx, p.sourceText, p.info.simpleName(), p.info.isKotlin());
            prepared.put(p.info.className, c);
            List<ImportReviewModel.Item> items = ImportReviewModel.fromResult(c.logic);
            String extras = c.extrasSource(pkg);
            if (extras != null) items.add(ImportReviewStore.sourceFile(p.newClassName + "Extras.kt", extras));
            out.add(new ImportReviewUi.ReportScreen(p.bean, items, c.logic.warnings));
        }
        if (out.isEmpty()) throw new IOException("No convertible Activities to preview. Nothing was created.");
        verifyPreparedInputs();
        preparedInfo = info;
        preparedOptions = ImportReviewModel.JSON.toJson(options);
        return out;
    }

    public Report run(AndroidProjectScanner.ProjectInfo info, Options options) throws Exception {
        if (context == null) throw new IllegalStateException("Read-only preview importer cannot create projects");
        if (preparedInfo == info) {
            if (!ImportReviewModel.JSON.toJson(options).equals(preparedOptions)) throw new IOException("Import options changed after preview. Preview again.");
            verifyPreparedInputs();
        }
        String packageName = isEmpty(options.packageName) ? info.codePackage() : options.packageName.trim();
        if (packageName.isEmpty()) packageName = "com.my.importedapp";
        String appName = isEmpty(options.appName) ? info.appLabel : options.appName.trim();
        String projectName = isEmpty(options.projectName) ? toProjectName(appName) : options.projectName.trim();
        String oldPackage = info.codePackage();

        // ------------------------------------------------ 1. project registration
        listener.onProgress(5, "project");
        String sc = lC.b();
        report.scId = sc;
        log("Creating Sketchware project #" + sc + " (" + projectName + ", " + packageName + ")");

        HashMap<String, Object> data = new HashMap<>();
        data.put("sc_id", sc);
        data.put("my_sc_pkg_name", packageName);
        data.put("my_ws_name", projectName);
        data.put("my_app_name", appName);
        data.put("my_sc_reg_dt", new DateTimeUtils().a("yyyyMMddHHmmss"));
        data.put("custom_icon", false);
        data.put("isIconAdaptive", false);
        data.put("sc_ver_code", isEmpty(info.versionCode) ? "1" : info.versionCode);
        data.put("sc_ver_name", isEmpty(info.versionName) ? "1.0" : info.versionName);
        data.put("sketchware_ver", DeviceUtils.d(context));
        putThemeColors(info, data);
        // Kotlin activities are imported as screens of a Kotlin project
        boolean kotlinProject = false;
        for (AndroidProjectScanner.ActivityInfo a : info.activities) {
            if (a.isKotlin()) {
                kotlinProject = true;
                break;
            }
        }
        String language = kotlinProject ? pro.sketchware.project.ProjectLanguage.KOTLIN : pro.sketchware.project.ProjectLanguage.JAVA;
        if (!isEmpty(options.language)) {
            language = options.language;
            kotlinProject = false;
        }
        boolean flutterProject = pro.sketchware.project.ProjectLanguage.FLUTTER.equals(language);
        data.put(pro.sketchware.project.ProjectLanguage.KEY, language);

        boolean hasIcon = copyProjectIcon(info, sc);
        if (hasIcon) data.put("custom_icon", true);

        lC.a(sc, data);
        wq.a(context, sc);
        new oB().b(wq.b(sc));

        String dataDir = wq.b(sc);
        new File(dataDir).mkdirs();

        ProjectSettings settings = new ProjectSettings(sc);
        settings.setValue(ProjectSettings.SETTING_NEW_XML_COMMAND, ProjectSettings.SETTING_GENERIC_VALUE_TRUE);
        settings.setValue(ProjectSettings.SETTING_ENABLE_VIEWBINDING, ProjectSettings.SETTING_GENERIC_VALUE_FALSE);
        settings.setValue(pro.sketchware.project.ProjectLanguage.KEY, language);
        if (kotlinProject) log("Kotlin activities found - the project is imported as a Kotlin project");
        if (!isEmpty(options.language)) log("Project language: " + language);
        if (flutterProject) {
            log("Flutter project: the screens become Sketchware views + blocks and the app is generated in Dart."
                    + " Java/Kotlin code that isn't converted to blocks isn't part of the Flutter app.");
        }
        if (info.minSdk > 0) {
            settings.setValue(ProjectSettings.SETTING_MINIMUM_SDK_VERSION, String.valueOf(Math.max(com.besome.sketch.Config.MIN_SUPPORTED_SDK_VERSION, info.minSdk)));
        }
        if (info.targetSdk > 0) {
            settings.setValue(ProjectSettings.SETTING_TARGET_SDK_VERSION, String.valueOf(info.targetSdk));
        }

        // ------------------------------------------------ 2. screens
        listener.onProgress(15, "screens");
        List<ScreenPlan> screens = planScreens(info);
        Set<String> convertedFqcns = new HashSet<>();
        Map<String, String> fqcnRenames = new LinkedHashMap<>();
        Map<String, String> simpleRenames = new LinkedHashMap<>();
        Map<String, String> layoutRenames = new HashMap<>();
        Set<String> screenNames = new HashSet<>();
        for (ScreenPlan plan : screens) {
            convertedFqcns.add(plan.info.className);
            fqcnRenames.put(plan.info.className, packageName + "." + plan.newClassName);
            if (!plan.info.simpleName().equals(plan.newClassName)) {
                simpleRenames.put(plan.info.simpleName(), plan.newClassName);
            }
            if (plan.layoutName != null) layoutRenames.put(plan.layoutName, plan.fileName);
            screenNames.add(plan.newClassName);
            log("Activity " + plan.info.className + " → " + plan.newClassName + " (" + plan.xmlName + ")");
        }
        if (!oldPackage.isEmpty() && !oldPackage.equals(packageName)) {
            fqcnRenames.put(oldPackage + ".R", packageName + ".R");
            fqcnRenames.put(oldPackage + ".BuildConfig", packageName + ".BuildConfig");
        }

        // ------------------------------------------------ 3. layouts
        listener.onProgress(25, "layouts");
        hC fileManager = new hC(sc);
        fileManager.b().clear();
        fileManager.c().clear();
        eC dataManager = new eC(sc);
        InjectRootLayoutManager rootManager = new InjectRootLayoutManager(sc);
        Set<String> parsedLayouts = new HashSet<>();
        Set<String> failedActivityLayouts = new HashSet<>();
        if (emptyMain != null) {
            rootManager.set(emptyMain.xmlName, InjectRootLayoutManager.getDefaultRootLayout());
            dataManager.c.put(emptyMain.xmlName, new ArrayList<>());
            dataManager.a(emptyMain.xmlName);
            fileManager.a(emptyMain.bean);
        }

        for (ScreenPlan plan : screens) {
            File layout = plan.layoutName == null ? null : info.layouts.get(plan.layoutName);
            ArrayList<ViewBean> views = new ArrayList<>();
            if (layout != null) {
                try {
                    views = parseLayout(layout, plan.xmlName, rootManager);
                    parsedLayouts.add(plan.layoutName);
                } catch (Exception e) {
                    warn("Layout " + layout.getName() + " couldn't be loaded into the Designer: " + e.getMessage());
                    rootManager.set(plan.xmlName, InjectRootLayoutManager.getDefaultRootLayout());
                    failedActivityLayouts.add(plan.layoutName);
                }
            } else {
                rootManager.set(plan.xmlName, InjectRootLayoutManager.getDefaultRootLayout());
                if (plan.layoutName != null) warn("Layout " + plan.layoutName + " of " + plan.info.simpleName() + " not found");
            }
            for (ViewBean v : views) plan.viewTypes.put(v.id, v.type);
            dataManager.c.put(plan.xmlName, views);
            dataManager.a(plan.xmlName);
            fileManager.a(plan.bean);
            report.views += views.size();
            report.activities++;
        }

        // Remaining layouts → custom views
        Set<String> takenNames = new HashSet<>();
        for (ScreenPlan plan : screens) takenNames.add(plan.fileName);
        List<String> rawLayouts = new ArrayList<>(failedActivityLayouts);
        for (Map.Entry<String, File> entry : info.layouts.entrySet()) {
            String name = entry.getKey();
            if (parsedLayouts.contains(name) || failedActivityLayouts.contains(name)) continue;
            if (takenNames.contains(name) || !name.matches("[a-z][a-z0-9_]*")) {
                rawLayouts.add(name);
                continue;
            }
            ProjectFileBean customView = new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_CUSTOM_VIEW, name);
            try {
                ArrayList<ViewBean> views = parseLayout(entry.getValue(), customView.getXmlName(), rootManager);
                dataManager.c.put(customView.getXmlName(), views);
                fileManager.a(customView);
                takenNames.add(name);
                report.customViews++;
                report.views += views.size();
            } catch (Exception e) {
                rawLayouts.add(name);
                log("Layout " + name + ".xml kept as an XML resource (" + e.getMessage() + ")");
            }
        }
        fileManager.j();

        // ------------------------------------------------ 4. logic
        listener.onProgress(40, "logic");
        log(ActivityImportPipeline.DESCRIPTION);
        log(options.convertBlocks ? "Native statement blocks enabled; unsupported code falls back individually"
                : "Native statement blocks disabled by the import option; structured Variables/events/MoreBlocks retained");
        Set<String> packagesWithSources = new HashSet<>();
        for (String fqcn : info.sourceFiles.keySet()) {
            if (convertedFqcns.contains(fqcn)) continue;
            int dot = fqcn.lastIndexOf('.');
            if (dot > 0) packagesWithSources.add(fqcn.substring(0, dot));
        }

        int index = 0;
        List<ScreenPlan> failed = new ArrayList<>();
        Map<String, String> kotlinExtras = new LinkedHashMap<>();
        for (ScreenPlan plan : screens) {
            index++;
            listener.onProgress(40 + (30 * index / Math.max(1, screens.size())), "logic");
            JavaLogicConverter.Context ctx = new JavaLogicConverter.Context();
            ctx.activityName = plan.newClassName;
            ctx.targetPackage = packageName;
            ctx.views = plan.viewTypes;
            ctx.classRenames = simpleRenames;
            ctx.fqcnRenames = fqcnRenames;
            ctx.layoutRenames = layoutRenames;
            ctx.screenNames = screenNames;
            ctx.packagesWithSources = packagesWithSources;
            ctx.convertBlocks = options.convertBlocks;
            JavaLogicConverter.Result result;
            try {
                ActivityImportPipeline.Conversion conversion = preparedInfo == info ? prepared.get(plan.info.className) : null;
                if (conversion == null) conversion = ActivityImportPipeline.convertFile(ctx,
                        plan.info.sourceFile, plan.info.simpleName());
                result = conversion.logic;
                String extras = conversion.extrasSource(packageName);
                if (extras != null) kotlinExtras.put(plan.newClassName + "Extras.kt", extras);
            } catch (IOException e) {
                warn("Couldn't read " + plan.info.sourceFile + ": " + e.getMessage()
                        + " - " + plan.newClassName + " was created without its code");
                plan.converted = true;
                continue;
            } catch (ActivityImportPipeline.ConversionException failedConversion) {
                // The structural converter already falls back per statement/member. Do not retry the entire
                // Activity with native conversion switched off or discard a partially imported screen silently.
                result = new JavaLogicConverter.Result();
                String keep = plan.newClassName + "_original_" + (plan.info.isKotlin() ? "kt" : "java") + ".txt";
                boolean kept = false;
                try {
                    writeText(new File(new File(dataDir, "files/java"), keep), AndroidProjectScanner.readText(plan.info.sourceFile));
                    kept = true;
                } catch (IOException preserveFailed) {
                    result.warnings.add("Couldn't preserve the original Activity source: " + preserveFailed.getMessage());
                }
                result.warnings.add("The code couldn't be converted (" + failedConversion.getMessage()
                        + "), the screen was created with its layout only"
                        + (kept ? " - original source in the Java manager: " + keep : " - original source remains at " + plan.info.sourceFile));
            }
            try {
                applyLogic(dataManager, plan, result);
                plan.converted = true;
                for (String w : result.warnings) warn(plan.newClassName + ": " + w);
                for (String n : result.notes) log(plan.newClassName + ": " + n);
                log(plan.newClassName + ": " + result.blockStatements + " block statements, "
                        + result.sourceStatements + " source statements, " + result.moreBlocks.size() + " More Blocks, "
                        + result.events.size() + " events");
            } catch (Exception e) {
                warn("Couldn't convert " + plan.info.className + ": " + e.getMessage()
                        + " - its code was copied to the Java manager instead");
                failed.add(plan);
            }
        }

        listener.onProgress(72, "save");
        dataManager.j();
        fileManager.m();

        iC libraryManager = new iC(sc);
        ProjectLibraryBean compat = libraryManager.c();
        compat.useYn = ProjectLibraryBean.LIB_USE_Y;
        libraryManager.l();

        // ------------------------------------------------ 5. java files
        listener.onProgress(75, "java");
        File javaDir = new File(dataDir, "files/java");
        List<String> manifestJavaActivities = new ArrayList<>();
        for (ScreenPlan plan : failed) {
            convertedFqcns.remove(plan.info.className);
            fqcnRenames.remove(plan.info.className);
            simpleRenames.remove(plan.info.simpleName());
        }
        // Kotlin files whose activity became a screen: the other declarations of the file went to <Screen>Extras.kt
        Set<File> convertedKotlinFiles = new HashSet<>();
        for (ScreenPlan plan : screens) {
            if (plan.info != null && plan.converted && plan.info.isKotlin()) convertedKotlinFiles.add(plan.info.sourceFile);
        }
        // Source files go straight into the Java manager (no package folders); the package declarations stay as
        // they are, the compiler doesn't need the folders to match. A simple name already taken by another file
        // gets the last segment of its package as a folder so the public class still matches its file name.
        Set<String> takenJavaFiles = new HashSet<>();
        for (String extra : kotlinExtras.keySet()) takenJavaFiles.add(extra.toLowerCase(Locale.ROOT));
        for (Map.Entry<String, File> entry : info.sourceFiles.entrySet()) {
            String fqcn = entry.getKey();
            if (convertedFqcns.contains(fqcn)) continue;
            File src = entry.getValue();
            if (convertedKotlinFiles.contains(src)) continue;
            String text = AndroidProjectScanner.readText(src);
            text = JavaLogicConverter.rewriteReferences(text, fqcnRenames, simpleRenames);
            int dot = fqcn.lastIndexOf('.');
            String pkg = dot > 0 ? fqcn.substring(0, dot) : "";
            text = addMissingImports(text, pkg, packageName, oldPackage, simpleRenames.values());
            String fileName = src.getName();
            String relative = fileName;
            if (!takenJavaFiles.add(relative.toLowerCase(Locale.ROOT))) {
                String folder = pkg.isEmpty() ? "default" : pkg.substring(pkg.lastIndexOf('.') + 1);
                relative = folder + "/" + fileName;
                int n = 2;
                while (!takenJavaFiles.add(relative.toLowerCase(Locale.ROOT))) relative = folder + n++ + "/" + fileName;
                warn(fileName + " exists twice, " + fqcn + " was put in " + relative);
            }
            File out = new File(javaDir, relative);
            writeText(out, text);
            report.javaFiles++;
        }
        for (Map.Entry<String, String> extra : kotlinExtras.entrySet()) {
            writeText(new File(javaDir, extra.getKey()), extra.getValue());
            report.javaFiles++;
        }
        for (ScreenPlan plan : failed) {
            manifestJavaActivities.add(plan.info.className);
        }
        log("Copied " + report.javaFiles + " source files to the Java manager");

        // ------------------------------------------------ 6. resources
        listener.onProgress(82, "resources");
        if (options.copyResources) {
            copyResources(info, sc, parsedLayouts, layoutRenames, rawLayouts);
            try {
                int fixed = AppCompatThemes.fix(info.manifestFile, info.activities, new File(dataDir, "files/resource"));
                if (fixed > 0) {
                    log("Theme: " + fixed + " style(s) based on a framework theme (android:Theme.*) now extend"
                            + " Theme.AppCompat - Sketchware's screens are AppCompat activities");
                }
            } catch (Exception e) {
                warn("Couldn't check the app theme: " + e.getMessage());
            }
        }

        // ------------------------------------------------ 7. manifest
        listener.onProgress(92, "manifest");
        writeManifestInjections(info, sc, screens, fqcnRenames, convertedFqcns, manifestJavaActivities, settings);

        File proguard = new File(info.moduleDir, "proguard-rules.pro");
        if (proguard.isFile()) {
            copyFile(proguard, new File(dataDir, "proguard-rules.pro"));
        }

        // ------------------------------------------------ 7b. Gradle modules (Design drawer → Android modules)
        List<String> dependencies = new ArrayList<>(info.dependencies);
        if (options.importModules && !flutterProject && info.projectRoot != null) {
            listener.onProgress(93, "modules");
            try {
                File modulesDir = pro.sketchware.modules.ModuleBuildMerger.modulesDir(sc);
                List<pro.sketchware.modules.AndroidModules.Module> modules = pro.sketchware.modules.AndroidModules.importModules(
                        info.projectRoot, info.moduleDir, AndroidProjectScanner.gradleTextOf(info.moduleDir), modulesDir, this::log);
                report.modules = modules.size();
                if (!modules.isEmpty()) {
                    log("Gradle modules kept: " + modules.size() + " (Design drawer → Android modules)");
                    Map<String, File> includes = pro.sketchware.modules.AndroidModules.settingsIncludes(info.projectRoot);
                    for (pro.sketchware.modules.AndroidModules.Module m : modules) {
                        if (!m.enabled) continue;
                        File original = includes.get(m.gradlePath);
                        for (String dependency : AndroidProjectScanner.parseDependencies(AndroidProjectScanner.gradleTextOf(
                                original != null ? original : m.dir))) {
                            if (!dependencies.contains(dependency)) dependencies.add(dependency);
                        }
                    }
                }
            } catch (Exception e) {
                warn("Couldn't keep the Gradle modules: " + e.getMessage());
            }
        }

        if (flutterProject && options.downloadLibraries && !dependencies.isEmpty()) {
            log("Flutter project: Android libraries of build.gradle are skipped (add pub packages from the Library Manager)");
        } else if (options.downloadLibraries && !dependencies.isEmpty()) {
            /* 8. libraries: downloaded with their dependencies like the Library Manager (Local libraries) */
            listener.onProgress(94, "libraries");
            ProjectLibraryDownloader.addGradleRepositories(info.projectRoot, info.moduleDir, this::log);
            List<ProjectLibraryDownloader.Coordinate> libraries = ProjectLibraryDownloader.fromGradle(
                    dependencies, info.projectRoot, info.moduleDir, this::log);
            if (info.usesCompose && !flutterProject) {
                log("Jetpack Compose project: Compose " + pro.sketchware.compose.ComposeSupport.COMPOSE_VERSION
                        + " (Material 3 " + pro.sketchware.compose.ComposeSupport.MATERIAL3_VERSION
                        + ") is added - the versions the built-in builder's Compose compiler is set up for");
                libraries = ProjectLibraryDownloader.withCompose(libraries);
            }
            if (!libraries.isEmpty()) {
                log("Downloading " + libraries.size() + " libraries of build.gradle (Library Manager → Local libraries)");
                report.libraries = ProjectLibraryDownloader.downloadAndEnable(sc, libraries, message -> {
                    if (message.startsWith("! ")) warn(message.substring(2));
                    else log(message);
                });
                log("Local libraries enabled for the project: " + report.libraries);
            }
        } else {
            for (String dependency : dependencies) {
                warn("Dependency not imported automatically: " + dependency
                        + " (add it from Library Manager → Local libraries)");
            }
        }
        for (File jar : info.jarLibs) {
            warn("Library " + jar.getName() + " not imported automatically (add it from Local libraries)");
        }

        // ------------------------------------------------ 9. the original project (Terminal / GitHub builds)
        if (options.keepOriginal && !flutterProject && info.projectRoot != null) {
            listener.onProgress(97, "original");
            try {
                keepOriginalProject(info, sc, options.buildWithGradle);
            } catch (Exception e) {
                warn("Couldn't keep the original Android Studio project: " + e.getMessage());
            }
        }

        if (options.folderId != null && !ProjectFoldersManager.isRoot(options.folderId)) {
            ProjectFoldersManager.getInstance().setProjectFolder(sc, options.folderId);
        }
        listener.onProgress(100, "done");
        log("Import finished: project #" + sc);
        return report;
    }

    // ---------------------------------------------------------------- original project

    private static final Set<String> NOT_KEPT = new HashSet<>(java.util.Arrays.asList(
            ".gradle", ".idea", ".git", ".cxx", ".kotlin", "captures", ".externalNativeBuild", "local.properties", ".DS_Store"));

    /**
     * Copies the original Android Studio project into the project's Gradle folder ({@code mysc/<sc_id>-gradle}) and
     * marks it as the original: Terminal / GitHub builds build it as it is (Sketchware never syncs into it), Sketchware
     * builds use the converted screens. Build outputs, IDE files and Git data aren't copied.
     */
    private void keepOriginalProject(AndroidProjectScanner.ProjectInfo info, String sc, boolean buildWithGradle) throws IOException {
        File root = info.projectRoot;
        File target = pro.sketchware.gradle.GradleBuildMode.getGradleProjectDir(sc);
        if (target.exists()) deleteTree(target);
        if (!target.mkdirs()) throw new IOException("Can't create " + target);
        int files = copyOriginal(root, target);
        String module = "app";
        if (info.moduleDir != null) {
            String rootPath = root.getCanonicalPath();
            String modulePath = info.moduleDir.getCanonicalPath();
            if (modulePath.startsWith(rootPath + File.separator)) {
                module = modulePath.substring(rootPath.length() + 1).replace(File.separatorChar, '/');
            }
        }
        File marker = new File(target, pro.sketchware.gradle.GradleBuildMode.ORIGINAL_MARKER);
        File parent = marker.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        java.util.Properties p = new java.util.Properties();
        p.setProperty("module", module);
        p.setProperty("source", root.getAbsolutePath());
        p.setProperty("imported", String.valueOf(System.currentTimeMillis()));
        try (java.io.OutputStream out = new java.io.FileOutputStream(marker)) {
            p.store(out, "Original Android Studio project kept by the import (built as is by Terminal / GitHub builds)");
        }
        report.originalFiles = files;
        log("Original Android Studio project kept (" + files + " files, app module " + module + ") in "
                + target.getAbsolutePath() + ": build it with Terminal / GitHub (Run → long press → build system)");
        if (buildWithGradle) {
            pro.sketchware.gradle.GradleBuildMode.setBuildSystem(sc, pro.sketchware.gradle.GradleBuildMode.BUILD_SYSTEM_TERMINAL);
            log("Build system: Terminal (Gradle on the original project)");
        }
    }

    private static int copyOriginal(File source, File target) throws IOException {
        File[] children = source.listFiles();
        if (children == null) return 0;
        boolean gradleDir = new File(source, "build.gradle").isFile() || new File(source, "build.gradle.kts").isFile()
                || new File(source, "settings.gradle").isFile() || new File(source, "settings.gradle.kts").isFile();
        int count = 0;
        for (File child : children) {
            String name = child.getName();
            if (NOT_KEPT.contains(name) || name.endsWith(".iml")) continue;
            // build outputs of the project / its modules
            if (gradleDir && child.isDirectory() && name.equals("build")) continue;
            File to = new File(target, name);
            if (child.isDirectory()) {
                if (!to.isDirectory() && !to.mkdirs()) throw new IOException("Can't create " + to);
                count += copyOriginal(child, to);
            } else if (child.isFile()) {
                java.nio.file.Files.copy(child.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                count++;
            }
        }
        return count;
    }

    private static void deleteTree(File file) {
        File[] children = file.isDirectory() ? file.listFiles() : null;
        if (children != null) for (File c : children) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    // ---------------------------------------------------------------- screens

    private List<ScreenPlan> planScreens(AndroidProjectScanner.ProjectInfo info) {
        List<ScreenPlan> plans = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        List<AndroidProjectScanner.ActivityInfo> ordered = new ArrayList<>();
        for (AndroidProjectScanner.ActivityInfo a : info.activities) {
            if (a.launcher) ordered.add(0, a);
            else ordered.add(a);
        }
        boolean hasMain = false;
        for (AndroidProjectScanner.ActivityInfo a : ordered) {
            if (a.sourceFile == null) {
                log("Activity " + a.className + " has no source in this module, it stays a manifest entry");
                continue;
            }
            String text;
            try {
                text = AndroidProjectScanner.readText(a.sourceFile);
            } catch (IOException e) {
                warn("Can't read " + a.sourceFile + ": " + e.getMessage());
                continue;
            }
            if (!Pattern.compile("\\bclass\\s+" + Pattern.quote(a.simpleName()) + "\\b").matcher(text).find()
                    || Pattern.compile("\\babstract\\s+class\\s+" + Pattern.quote(a.simpleName())).matcher(text).find()) {
                warn("Activity " + a.simpleName() + " skipped (abstract or not found in its file)");
                continue;
            }
            ScreenPlan plan = new ScreenPlan();
            plan.info = a;
            plan.sourceText = text;
            String fileName;
            if (!hasMain && a.launcher) {
                fileName = "main";
                hasMain = true;
            } else {
                fileName = AndroidProjectScanner.toSketchwareFileName(a.simpleName());
                if (fileName.equals("main") || fileName.equals("debug")) fileName = fileName + "_screen";
            }
            String unique = fileName;
            int n = 2;
            while (usedNames.contains(unique)) unique = fileName + n++;
            usedNames.add(unique);
            plan.fileName = unique;
            plan.newClassName = AndroidProjectScanner.sketchwareActivityName(unique);
            plan.layoutName = detectLayout(text, info, unique, a.simpleName());
            plan.xmlName = unique + ".xml";

            int orientation = ProjectFileBean.ORIENTATION_BOTH;
            String o = a.screenOrientation == null ? "" : a.screenOrientation;
            if (o.contains("portrait")) orientation = ProjectFileBean.ORIENTATION_PORTRAIT;
            else if (o.contains("landscape")) orientation = ProjectFileBean.ORIENTATION_LANDSCAPE;
            int keyboard = ProjectFileBean.KEYBOARD_STATE_UNSPECIFIED;
            String k = a.windowSoftInputMode == null ? "" : a.windowSoftInputMode;
            if (k.contains("stateVisible") || k.contains("stateAlwaysVisible")) keyboard = ProjectFileBean.KEYBOARD_STATE_VISIBLE;
            else if (k.contains("stateHidden") || k.contains("stateAlwaysHidden")) keyboard = ProjectFileBean.KEYBOARD_STATE_HIDDEN;
            // The original theme is injected into the manifest, so Sketchware's own toolbar isn't needed
            plan.bean = new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY, unique, orientation, keyboard, 0);
            plans.add(plan);
        }
        if (!hasMain) {
            if (!plans.isEmpty()) {
                // No convertible launcher activity: make the first screen "main"
                ScreenPlan first = plans.get(0);
                usedNames.remove(first.fileName);
                first.fileName = "main";
                first.newClassName = "MainActivity";
                first.xmlName = "main.xml";
                first.bean = new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY, "main",
                        first.bean.orientation, first.bean.keyboardSetting, 0);
                warn("No launcher activity found, " + first.info.simpleName() + " is used as the main screen");
            } else {
                ScreenPlan empty = new ScreenPlan();
                warn("No convertible activity found, an empty main screen was created");
                empty.info = null;
                empty.fileName = "main";
                empty.newClassName = "MainActivity";
                empty.xmlName = "main.xml";
                empty.bean = new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY, "main");
                emptyMain = empty;
            }
        }
        return plans;
    }

    /** Created when the project has no activity that can be converted. */
    private ScreenPlan emptyMain;

    private static String detectLayout(String source, AndroidProjectScanner.ProjectInfo info, String fileName, String simpleName) {
        Matcher m = SET_CONTENT_VIEW.matcher(source);
        if (m.find()) return m.group(1);
        m = BINDING_INFLATE.matcher(source);
        while (m.find()) {
            String layout = camelToSnake(m.group(1));
            if (info.layouts.containsKey(layout)) return layout;
        }
        String guess = "activity_" + AndroidProjectScanner.toSketchwareFileName(simpleName);
        if (info.layouts.containsKey(guess)) return guess;
        if (info.layouts.containsKey("activity_" + fileName)) return "activity_" + fileName;
        return null;
    }

    private static String camelToSnake(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0) sb.append('_');
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private ArrayList<ViewBean> parseLayout(File layout, String xmlName, InjectRootLayoutManager rootManager) throws Exception {
        String original = AndroidProjectScanner.readText(layout);
        String xml = original;
        /* Android Studio layouts (ConstraintLayout, Material views, fragments, tools:, @string/@dimen/@color
           references, Data Binding) → XML the Designer understands */
        try {
            LayoutXmlConverter.Result converted = new LayoutXmlConverter().useResourcesOf(layout).convert(original);
            xml = converted.xml;
            for (String warning : converted.warnings) log(layout.getName() + ": " + warning);
        } catch (Exception e) {
            log(layout.getName() + ": loaded without conversion (" + e.getMessage() + ")");
            if (xml.contains("<layout") && xml.contains("</layout>")) {
                xml = unwrapDataBindingLayout(xml);
            }
        }
        ViewBeanParser parser;
        ArrayList<ViewBean> views;
        try {
            parser = new ViewBeanParser(xml);
            parser.setSkipRoot(true);
            views = parser.parse();
        } catch (Exception e) {
            if (xml.equals(original)) throw e;
            // the converted XML didn't load: try the original one
            xml = original.contains("<layout") && original.contains("</layout>") ? unwrapDataBindingLayout(original) : original;
            parser = new ViewBeanParser(xml);
            parser.setSkipRoot(true);
            views = parser.parse();
        }
        if (views == null) views = new ArrayList<>();
        Pair<String, Map<String, String>> root = parser.getRootAttributes();
        if (root == null) throw new IOException("empty layout");
        if (rootManager != null) rootManager.set(xmlName, InjectRootLayoutManager.toRoot(root));
        return views;
    }

    /** &lt;layout&gt;&lt;data/&gt;&lt;LinearLayout ...&gt; → &lt;LinearLayout ...&gt; */
    private static String unwrapDataBindingLayout(String xml) {
        String out = xml.replaceAll("(?s)<data>.*?</data>", "").replaceAll("(?s)<data\\s*/>", "");
        out = out.replaceFirst("(?s)<layout[^>]*>", "").replaceFirst("(?s)</layout>\\s*$", "");
        return out;
    }

    // ---------------------------------------------------------------- logic

    private void applyLogic(eC dm, ScreenPlan plan, JavaLogicConverter.Result result) {
        String java = plan.newClassName + ".java";
        ImportedLogicWriter.applyResult(dm, java, result, true);
        try {
            ImportReviewStore history = new ImportReviewStore(report.scId);
            if (plan.layoutName != null) history.state.layoutRenames.put(plan.layoutName, plan.fileName);
            history.recordInitial(java, plan.info.className, result, dm);
        }
        catch (IOException historyError) { warn("Import report/history could not be saved: " + historyError.getMessage()); }
        for (JavaLogicConverter.VarDef variable : result.variables) {
            if (variable.type != JavaLogicConverter.VAR_IMPORT) report.variables++;
        }
        report.lists += result.lists.size();
        report.components += result.components.size();
        report.rawMembers += result.rawMembers;
        report.events += result.events.size();
        report.moreBlocks += result.moreBlocks.size();
        report.blockStatements += result.blockStatements;
        report.sourceStatements += result.sourceStatements;
        if (result.detectedLayout != null && plan.layoutName != null && !result.detectedLayout.equals(plan.layoutName)
                && !result.detectedLayout.equals(plan.fileName)) {
            warn(plan.newClassName + " uses layout " + result.detectedLayout + " but " + plan.layoutName + " was loaded");
        }
    }

    private static String addMissingImports(String text, String filePackage, String newPackage, String oldPackage,
                                            java.util.Collection<String> movedClasses) {
        if (!text.contains("package ")) return text;
        boolean kotlin = !text.contains(";") || text.contains("fun ");
        if (filePackage.equals(newPackage)) return text;
        List<String> imports = new ArrayList<>();
        // Activities now live in the Sketchware package
        for (String cls : movedClasses) {
            if (Pattern.compile("\\b" + Pattern.quote(cls) + "\\b").matcher(text).find()
                    && !text.contains("import " + newPackage + "." + cls)) {
                imports.add(newPackage + "." + cls);
            }
        }
        if (!oldPackage.equals(newPackage) && filePackage.equals(oldPackage)) {
            if (Pattern.compile("\\bR\\.").matcher(text).find() && !text.contains("import " + newPackage + ".R")) {
                imports.add(newPackage + ".R");
            }
            if (text.contains("BuildConfig.") && !text.contains("import " + newPackage + ".BuildConfig")) {
                imports.add(newPackage + ".BuildConfig");
            }
        }
        if (imports.isEmpty()) return text;
        StringBuilder sb = new StringBuilder();
        for (String imp : imports) sb.append("\nimport ").append(imp).append(kotlin ? "" : ";");
        Matcher m = Pattern.compile("(?m)^\\s*package\\s+[\\w.]+\\s*;?").matcher(text);
        if (!m.find()) return text;
        return text.substring(0, m.end()) + sb + text.substring(m.end());
    }

    // ---------------------------------------------------------------- resources

    private void copyResources(AndroidProjectScanner.ProjectInfo info, String sc, Set<String> parsedLayouts,
                               Map<String, String> layoutRenames, List<String> rawLayouts) throws IOException {
        String dataDir = wq.b(sc);
        File resOut = new File(dataDir, "files/resource");
        File[] resDirs = info.resDir == null ? null : info.resDir.listFiles(File::isDirectory);
        kC resourceManager = new kC(sc);
        Map<String, File> bestImages = new LinkedHashMap<>();
        Map<String, Integer> bestDensity = new HashMap<>();
        if (resDirs != null) {
            for (File dir : resDirs) {
                String dirName = dir.getName();
                File[] files = dir.listFiles(File::isFile);
                if (files == null) continue;
                for (File f : files) {
                    String name = f.getName();
                    String base = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
                    // Layouts loaded into the Designer are generated by Sketchware
                    if (dirName.equals("layout") && name.endsWith(".xml") && !rawLayouts.contains(base)) continue;
                    String outName = name;
                    if (dirName.startsWith("layout-") && layoutRenames.containsKey(base) && parsedLayouts.contains(base)) {
                        outName = layoutRenames.get(base) + name.substring(base.length());
                    }
                    copyFile(f, new File(resOut, dirName + "/" + outName));
                    report.resourceFiles++;

                    // Register images/fonts/sounds so the Designer and blocks can use them
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (dirName.startsWith("drawable")
                            && (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg"))
                            && !lower.endsWith(".9.png")
                            && base.matches("[a-z][a-z0-9_]*")) {
                        int density = densityOf(dirName);
                        Integer best = bestDensity.get(base);
                        if (best == null || density > best) {
                            bestDensity.put(base, density);
                            bestImages.put(base, f);
                        }
                    } else if (dirName.equals("font") && (lower.endsWith(".ttf") || lower.endsWith(".otf"))
                            && base.matches("[a-z][a-z0-9_]*")) {
                        File target = new File(wq.d() + File.separator + sc, name);
                        copyFile(f, target);
                        resourceManager.d.add(new ProjectResourceBean(ProjectResourceBean.PROJECT_RES_TYPE_FILE, base, name));
                    } else if (dirName.equals("raw") && (lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".ogg"))
                            && base.matches("[a-z][a-z0-9_]*")) {
                        File target = new File(wq.t() + File.separator + sc, name);
                        copyFile(f, target);
                        resourceManager.c.add(new ProjectResourceBean(ProjectResourceBean.PROJECT_RES_TYPE_FILE, base, name));
                    }
                }
            }
        }
        for (Map.Entry<String, File> image : bestImages.entrySet()) {
            File f = image.getValue();
            File target = new File(wq.g() + File.separator + sc, f.getName());
            copyFile(f, target);
            resourceManager.b.add(new ProjectResourceBean(ProjectResourceBean.PROJECT_RES_TYPE_FILE, image.getKey(), f.getName()));
        }
        resourceManager.x();
        log("Copied " + report.resourceFiles + " resource files (" + bestImages.size() + " images, "
                + resourceManager.d.size() + " fonts, " + resourceManager.c.size() + " sounds registered)");

        if (info.assetsDir != null && info.assetsDir.isDirectory()) {
            int count = copyDirectory(info.assetsDir, new File(dataDir, "files/assets"));
            log("Copied " + count + " asset files");
        }
        for (File jni : info.jniLibsDirs) {
            File[] abis = jni.listFiles(File::isDirectory);
            if (abis == null) continue;
            int count = 0;
            for (File abi : abis) {
                File[] libs = abi.listFiles((d, n) -> n.endsWith(".so"));
                if (libs == null || libs.length == 0) continue;
                count += copyDirectory(abi, new File(dataDir, "files/native_libs/" + abi.getName()));
            }
            if (count > 0) log("Copied " + count + " native libraries");
        }
    }

    private static int densityOf(String dirName) {
        if (dirName.contains("xxxhdpi")) return 6;
        if (dirName.contains("xxhdpi")) return 5;
        if (dirName.contains("xhdpi")) return 4;
        if (dirName.contains("hdpi")) return 3;
        if (dirName.contains("mdpi")) return 2;
        if (dirName.contains("nodpi") || dirName.equals("drawable")) return 1;
        return 0;
    }

    private boolean copyProjectIcon(AndroidProjectScanner.ProjectInfo info, String sc) {
        try {
            if (info.resDir == null || !info.resDir.isDirectory()) return false;
            List<String> candidates = new ArrayList<>();
            if (!isEmpty(info.appIcon)) candidates.add(info.appIcon);
            if (!isEmpty(info.appRoundIcon)) candidates.add(info.appRoundIcon);
            candidates.add("@mipmap/ic_launcher");
            candidates.add("@mipmap/ic_launcher_round");
            candidates.add("@drawable/ic_launcher");
            ResourceIconRenderer renderer = new ResourceIconRenderer(info.resDir);
            for (String icon : candidates) {
                Bitmap bitmap = null;
                try {
                    bitmap = renderer.render(icon);
                } catch (Throwable t) {
                    warn("Couldn't render app icon " + icon + ": " + t.getMessage());
                }
                if (bitmap == null) continue;
                File out = new File(wq.e() + File.separator + sc, "icon.png");
                out.getParentFile().mkdirs();
                try (FileOutputStream os = new FileOutputStream(out)) {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, os);
                }
                log("App icon imported from " + icon);
                return true;
            }
            warn("App icon " + (isEmpty(info.appIcon) ? "@mipmap/ic_launcher" : info.appIcon) + " couldn't be found in res/");
            return false;
        } catch (Exception e) {
            warn("Couldn't import the app icon: " + e.getMessage());
            return false;
        }
    }

    private void putThemeColors(AndroidProjectScanner.ProjectInfo info, HashMap<String, Object> data) {
        if (info.resDir == null) return;
        Integer primary = AndroidProjectScanner.findColorResource(info.resDir,
                "colorPrimary", "primary", "md_theme_primary", "md_theme_light_primary", "purple_500", "primaryColor");
        Integer primaryDark = AndroidProjectScanner.findColorResource(info.resDir,
                "colorPrimaryDark", "primary_dark", "colorPrimaryVariant", "purple_700", "primaryDarkColor");
        Integer accent = AndroidProjectScanner.findColorResource(info.resDir,
                "colorAccent", "accent", "colorSecondary", "secondary", "md_theme_secondary", "teal_200", "accentColor");
        if (primary != null) data.put("color_primary", primary);
        if (primaryDark != null) data.put("color_primary_dark", primaryDark);
        else if (primary != null) data.put("color_primary_dark", darken(primary));
        if (accent != null) data.put("color_accent", accent);
        if (primary != null || accent != null) {
            data.put("color_control_highlight", 0x20000000 | ((accent != null ? accent : primary) & 0xFFFFFF));
            data.put("color_control_normal", 0xFF57BEEE);
        }
    }

    private static int darken(int color) {
        int r = (int) (((color >> 16) & 0xFF) * 0.8);
        int g = (int) (((color >> 8) & 0xFF) * 0.8);
        int b = (int) ((color & 0xFF) * 0.8);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    // ---------------------------------------------------------------- manifest

    private void writeManifestInjections(AndroidProjectScanner.ProjectInfo info, String sc, List<ScreenPlan> screens,
                                         Map<String, String> fqcnRenames, Set<String> convertedFqcns,
                                         List<String> rawJavaActivities, ProjectSettings settings) {
        String dataDir = wq.b(sc);
        List<Map<String, String>> attributes = new ArrayList<>();
        List<Map<String, String>> activityComponents = new ArrayList<>();
        StringBuilder appComponents = new StringBuilder();
        Document doc;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            doc = factory.newDocumentBuilder().parse(info.manifestFile);
        } catch (Exception e) {
            warn("Couldn't read AndroidManifest.xml: " + e.getMessage());
            return;
        }
        Element manifest = doc.getDocumentElement();
        String manifestPkg = info.manifestPackage.isEmpty() ? info.codePackage() : info.manifestPackage;

        // Permissions
        Set<String> permissions = new LinkedHashSet<>(info.permissions);
        for (String permission : permissions) {
            attributes.add(attr("_application_permissions", "android:name=\"" + permission + "\""));
        }

        Element application = firstChild(manifest, "application");
        String appTheme = "";
        if (application != null) {
            appTheme = application.getAttributeNS(ANDROID_NS, "theme");
            NamedNodeMap attrs = application.getAttributes();
            for (int i = 0; i < attrs.getLength(); i++) {
                Node a = attrs.item(i);
                String name = a.getNodeName();
                if (!name.startsWith("android:")) continue;
                String local = name.substring("android:".length());
                if (Set.of("name", "label", "icon", "roundIcon", "allowBackup", "requestLegacyExternalStorage",
                        "usesCleartextTraffic", "dataExtractionRules", "fullBackupContent", "supportsRtl").contains(local)) {
                    continue;
                }
                String value = local.equals("theme") ? AppCompatThemes.manifestTheme(a.getNodeValue()) : a.getNodeValue();
                attributes.add(attr("_application_attrs", name + "=\"" + escapeAttr(value) + "\""));
            }
            if (application.hasAttributeNS(ANDROID_NS, "supportsRtl")) {
                attributes.add(attr("_application_attrs", "android:supportsRtl=\"" + application.getAttributeNS(ANDROID_NS, "supportsRtl") + "\""));
            }
            String appClass = application.getAttributeNS(ANDROID_NS, "name");
            if (!appClass.isEmpty()) {
                String fqcn = qualify(appClass, manifestPkg);
                if (info.sourceFiles.containsKey(fqcn)) {
                    settings.setValue(ProjectSettings.SETTING_APPLICATION_CLASS, fqcn);
                    log("Application class: " + fqcn);
                } else {
                    warn("Application class " + fqcn + " not found in sources, Sketchware's default is used");
                }
            }

            Map<String, ScreenPlan> plansByClass = new HashMap<>();
            for (ScreenPlan plan : screens) plansByClass.put(plan.info.className, plan);

            NodeList children = application.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                if (!(children.item(i) instanceof Element element)) continue;
                String tag = element.getTagName();
                String name = qualify(element.getAttributeNS(ANDROID_NS, "name"), manifestPkg);
                ScreenPlan plan = plansByClass.get(name);
                if ((tag.equals("activity") || tag.equals("activity-alias")) && plan != null && convertedFqcns.contains(name)) {
                    // Attributes of converted activities
                    NamedNodeMap activityAttrs = element.getAttributes();
                    boolean hasTheme = false;
                    for (int j = 0; j < activityAttrs.getLength(); j++) {
                        Node a = activityAttrs.item(j);
                        String attrName = a.getNodeName();
                        if (!attrName.startsWith("android:") || attrName.equals("android:name")) continue;
                        if (attrName.equals("android:screenOrientation") && plan.bean.orientation != ProjectFileBean.ORIENTATION_BOTH) {
                            continue;
                        }
                        String attrValue = a.getNodeValue();
                        if (attrName.equals("android:theme")) {
                            hasTheme = true;
                            attrValue = AppCompatThemes.manifestTheme(attrValue);
                        }
                        attributes.add(attr(plan.newClassName, attrName + "=\"" + escapeAttr(attrValue) + "\""));
                    }
                    if (!hasTheme && !appTheme.isEmpty()) {
                        attributes.add(attr(plan.newClassName, "android:theme=\"" + escapeAttr(AppCompatThemes.manifestTheme(appTheme)) + "\""));
                    }
                    // intent-filters (except the launcher one), meta-data, ...
                    StringBuilder inner = new StringBuilder();
                    NodeList grandChildren = element.getChildNodes();
                    for (int j = 0; j < grandChildren.getLength(); j++) {
                        if (!(grandChildren.item(j) instanceof Element child)) continue;
                        if (child.getTagName().equals("intent-filter") && isLauncherFilter(child)) continue;
                        inner.append(serialize(child)).append('\n');
                    }
                    if (inner.length() > 0) {
                        Map<String, String> entry = new LinkedHashMap<>();
                        entry.put("name", plan.newClassName);
                        entry.put("value", inner.toString().trim());
                        activityComponents.add(entry);
                    }
                } else if (tag.equals("activity") || tag.equals("activity-alias") || tag.equals("service")
                        || tag.equals("receiver") || tag.equals("provider") || tag.equals("meta-data")
                        || tag.equals("uses-library") || tag.equals("property")) {
                    Element copy = (Element) element.cloneNode(true);
                    if (!name.isEmpty() && (copy.hasAttributeNS(ANDROID_NS, "name"))
                            && !tag.equals("meta-data") && !tag.equals("uses-library") && !tag.equals("property")) {
                        String renamed = fqcnRenames.getOrDefault(name, name);
                        copy.setAttributeNS(ANDROID_NS, "android:name", renamed);
                    }
                    if (tag.equals("activity-alias") && copy.hasAttributeNS(ANDROID_NS, "targetActivity")) {
                        String target = qualify(copy.getAttributeNS(ANDROID_NS, "targetActivity"), manifestPkg);
                        copy.setAttributeNS(ANDROID_NS, "android:targetActivity", fqcnRenames.getOrDefault(target, target));
                    }
                    if (tag.equals("activity") && !copy.hasAttributeNS(ANDROID_NS, "exported")
                            && copy.getElementsByTagName("intent-filter").getLength() > 0) {
                        copy.setAttributeNS(ANDROID_NS, "android:exported", "true");
                    }
                    appComponents.append(serialize(copy)).append('\n');
                    if (tag.equals("activity") && rawJavaActivities.contains(name)) {
                        log("Activity " + name + " registered in the manifest as a Java activity");
                    }
                }
            }
        }

        NodeList topLevel = manifest.getChildNodes();
        for (int i = 0; i < topLevel.getLength(); i++) {
            if (!(topLevel.item(i) instanceof Element element)) continue;
            String tag = element.getTagName();
            if (Set.of("uses-feature", "queries", "uses-permission-sdk-23", "supports-screens").contains(tag)) {
                warn("Manifest <" + tag + "> isn't supported by Sketchware's manifest injection and was skipped");
            }
        }

        File injectionDir = new File(dataDir, "Injection/androidmanifest");
        injectionDir.mkdirs();
        Gson gson = new Gson();
        try {
            writeText(new File(injectionDir, "attributes.json"), gson.toJson(attributes));
            if (!activityComponents.isEmpty()) {
                writeText(new File(injectionDir, "activities_components.json"), gson.toJson(activityComponents));
            }
            if (appComponents.length() > 0) {
                writeText(new File(injectionDir, "app_components.txt"), appComponents.toString().trim());
            }
        } catch (IOException e) {
            warn("Couldn't write manifest injections: " + e.getMessage());
        }
        log("Manifest: " + permissions.size() + " permissions, " + attributes.size() + " attributes injected");
    }

    private static boolean isLauncherFilter(Element filter) {
        boolean main = false, launcher = false;
        NodeList children = filter.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element e)) continue;
            String name = e.getAttributeNS(ANDROID_NS, "name");
            if (name.equals("android.intent.action.MAIN")) main = true;
            if (name.equals("android.intent.category.LAUNCHER")) launcher = true;
        }
        return main && launcher;
    }

    private static Element firstChild(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element e && e.getTagName().equals(tag)) return e;
        }
        return null;
    }

    private static String serialize(Element element) {
        try {
            Transformer transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            StringWriter writer = new StringWriter();
            transformer.transform(new DOMSource(element), new StreamResult(writer));
            // The android namespace is declared on Sketchware's <manifest>
            return writer.toString()
                    .replace(" xmlns:android=\"" + ANDROID_NS + "\"", "")
                    .replace(" xmlns:tools=\"http://schemas.android.com/tools\"", "")
                    .trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static Map<String, String> attr(String name, String value) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("value", value);
        return map;
    }

    private static String escapeAttr(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;");
    }

    private static String qualify(String name, String pkg) {
        if (name == null || name.isEmpty()) return "";
        if (name.startsWith(".")) return pkg + name;
        if (!name.contains(".")) return pkg + "." + name;
        return name;
    }

    // ---------------------------------------------------------------- file utils

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static String toProjectName(String appName) {
        String name = appName == null ? "" : appName.replaceAll("[^A-Za-z0-9_]", "");
        if (name.isEmpty() || !Character.isLetter(name.charAt(0))) name = "ImportedApp" + name;
        return name;
    }

    private static void writeText(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void copyFile(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.copy(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static int copyDirectory(File from, File to) throws IOException {
        int count = 0;
        File[] files = from.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            if (f.isDirectory()) {
                count += copyDirectory(f, new File(to, f.getName()));
            } else {
                copyFile(f, new File(to, f.getName()));
                count++;
            }
        }
        return count;
    }
}
