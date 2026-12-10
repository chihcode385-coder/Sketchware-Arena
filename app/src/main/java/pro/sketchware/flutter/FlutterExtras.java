package pro.sketchware.flutter;

import com.besome.sketch.beans.AdTestDeviceBean;
import com.besome.sketch.beans.ProjectLibraryBean;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.jC;
import a.a.a.wq;
import mod.hey.studios.project.proguard.ProguardHandler;
import pro.sketchware.utility.SketchwarePaths;

/**
 * The pages of the Design drawer for Flutter projects: what each page stores and how it goes into the
 * generated Flutter project.
 * <ul>
 *     <li>Library: pub.dev packages ({@link #pubPackagesFile}) + Firebase / AdMob of the library manager</li>
 *     <li>Dart manager ({@link #dartDir}): Dart files copied to {@code lib/} and imported by main.dart</li>
 *     <li>Assets ({@code files/assets}): copied to {@code assets/} and declared in pubspec.yaml</li>
 *     <li>Permissions + AndroidManifest: the Android runner's manifest (configure_android.sh)</li>
 *     <li>Strings Translate ({@code values-xx/strings.xml}): translations of the getResString blocks</li>
 *     <li>Code shrinking: {@code --obfuscate --split-debug-info} of the release build</li>
 *     <li>Resource ({@code files/resource}): copied to {@code android/app/src/main/res}</li>
 * </ul>
 */
public final class FlutterExtras {

    /** Flags of {@code flutter build apk --release} (code shrinking page). */
    public static final String OBFUSCATE_FLAGS = "--obfuscate --split-debug-info=build/app/outputs/symbols";
    private static final Pattern PACKAGE_NAME = Pattern.compile("[a-z_][a-z0-9_]*");
    private static final Pattern ATTRIBUTE = Pattern.compile("([A-Za-z_][\\w.-]*:[\\w.-]+)\\s*=\\s*\"([^\"]*)\"");
    private static final String ADMOB_TEST_APP_ID = "ca-app-pub-3940256099942544~3347511713";

    private FlutterExtras() {
    }

    // ------------------------------------------------------------------ storage

    public static File dataDir(String scId) {
        return new File(SketchwarePaths.getRootPath() + "/data/" + scId);
    }

    /** Dart files of the project (the drawer's Java/Kotlin manager is the Dart manager for Flutter). */
    public static File dartDir(String scId) {
        return new File(dataDir(scId), "files/dart");
    }

    public static File pubPackagesFile(String scId) {
        return new File(dataDir(scId), "flutter/pub_packages.json");
    }

    /** A pub.dev dependency added in the Library page. */
    public static final class PubPackage {
        public String name;
        /** version constraint ("^1.2.0"), empty = any */
        public String version = "";
        /** adds {@code import 'package:name/name.dart';} to main.dart */
        public boolean importLibrary = true;

        public PubPackage() {
        }

        public PubPackage(String name, String version, boolean importLibrary) {
            this.name = name;
            this.version = version;
            this.importLibrary = importLibrary;
        }
    }

    public static boolean isValidPackageName(String name) {
        return name != null && PACKAGE_NAME.matcher(name).matches();
    }

    public static List<PubPackage> readPackages(String scId) {
        File file = pubPackagesFile(scId);
        if (!file.isFile()) return new ArrayList<>();
        try {
            String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            List<PubPackage> list = new Gson().fromJson(json, new TypeToken<ArrayList<PubPackage>>() {
            }.getType());
            List<PubPackage> out = new ArrayList<>();
            if (list != null) {
                for (PubPackage p : list) {
                    if (p != null && isValidPackageName(p.name)) {
                        if (p.version == null) p.version = "";
                        out.add(p);
                    }
                }
            }
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static void writePackages(String scId, List<PubPackage> packages) throws IOException {
        File file = pubPackagesFile(scId);
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        Files.write(file.toPath(), new Gson().toJson(packages).getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ load (FlutterProject.load)

    /** Reads the drawer pages of a project into the generator's model. */
    static void load(String scId, FlutterGenerator.Project p) {
        for (PubPackage pkg : readPackages(scId)) {
            p.pubPackages.add(new String[]{pkg.name, pkg.version == null ? "" : pkg.version.trim(),
                    pkg.importLibrary ? "1" : "0"});
        }
        loadLibraries(scId, p);
        p.dartImports.addAll(dartImports(dartDir(scId)));
        for (String rel : p.dartImports) {
            try {
                p.dartSources.put(rel, new String(Files.readAllBytes(new File(dartDir(scId), rel).toPath()), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
        p.assetDirs.addAll(assetDirs(new File(dataDir(scId), "files/assets")));
        loadTranslations(new File(wq.b(scId) + "/files/resource"), p.translations);
        loadPermissions(scId, p.extraPermissions);
        File resources = new File(dataDir(scId), "files/resource");
        loadManifestInjection(scId, resources, p);
        p.androidResources = hasAndroidResources(resources);
        loadMenus(new File(resources, "menu"), p.menus);
        try {
            p.obfuscate = new ProguardHandler(scId).isObfuscateEnabled();
        } catch (Exception ignored) {
        }
    }

    private static final Pattern MENU_ITEM = Pattern.compile("<item\\b([^>]*)>");
    private static final Pattern MENU_ID = Pattern.compile("android:id\\s*=\\s*\"@\\+?id/([^\"]+)\"");
    private static final Pattern MENU_TITLE = Pattern.compile("android:title\\s*=\\s*\"([^\"]*)\"");

    /** Menu resources (res/menu/*.xml of the Resource page) → their items {id, title} ("Menu get menu from file"). */
    static void loadMenus(File menuDir, Map<String, List<String[]>> out) {
        File[] files = menuDir.listFiles((d, n) -> n.endsWith(".xml"));
        if (files == null) return;
        for (File file : files) {
            try {
                String xml = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                        .replaceAll("(?s)<!--.*?-->", "");
                List<String[]> items = new ArrayList<>();
                Matcher item = MENU_ITEM.matcher(xml);
                while (item.find()) {
                    Matcher id = MENU_ID.matcher(item.group(1));
                    Matcher title = MENU_TITLE.matcher(item.group(1));
                    items.add(new String[]{id.find() ? id.group(1) : "", title.find() ? title.group(1) : ""});
                }
                out.put(file.getName().substring(0, file.getName().length() - 4), items);
            } catch (IOException ignored) {
            }
        }
    }

    private static void loadLibraries(String scId, FlutterGenerator.Project p) {
        try {
            ProjectLibraryBean firebase = jC.c(scId).d();
            if (firebase != null && ProjectLibraryBean.LIB_USE_Y.equals(firebase.useYn)) {
                Map<String, String> options = new LinkedHashMap<>();
                String appId = firebase.reserved1 == null ? "" : firebase.reserved1.trim();
                String projectId = firebase.data == null ? "" : firebase.data.trim();
                String databaseUrl = "";
                if (projectId.contains(".")) {
                    databaseUrl = projectId.startsWith("http") ? projectId : "https://" + projectId;
                    projectId = projectId.replaceFirst("^https?://", "").replaceAll("[-.].*$", "");
                } else if (!projectId.isEmpty()) {
                    databaseUrl = "https://" + projectId + ".firebaseio.com";
                }
                String sender = "";
                HashMap<String, Object> extras = firebase.configurations;
                if (extras != null) {
                    if (extras.get("project_id") instanceof String id && !id.isEmpty()) projectId = id;
                    if (extras.get("gcm_sender_id") instanceof String s) sender = s;
                }
                if (sender.isEmpty()) {
                    String[] parts = appId.split(":");
                    if (parts.length > 2) sender = parts[1];
                }
                options.put("apiKey", firebase.reserved2 == null ? "" : firebase.reserved2.trim());
                options.put("appId", appId);
                options.put("messagingSenderId", sender);
                options.put("projectId", projectId);
                if (!databaseUrl.isEmpty()) options.put("databaseURL", databaseUrl);
                if (firebase.reserved3 != null && !firebase.reserved3.trim().isEmpty()) {
                    options.put("storageBucket", firebase.reserved3.trim());
                }
                p.firebase = options;
                if (extras != null && extras.get("web_client_id") instanceof String clientId && !clientId.trim().isEmpty()) {
                    p.googleWebClientId = clientId.trim();
                }
            }
            ProjectLibraryBean maps = jC.c(scId).e();
            if (maps != null && ProjectLibraryBean.LIB_USE_Y.equals(maps.useYn) && maps.data != null && !maps.data.trim().isEmpty()) {
                p.googleMapsKey = maps.data.trim();
            }
            ProjectLibraryBean admob = jC.c(scId).b();
            if (admob != null && ProjectLibraryBean.LIB_USE_Y.equals(admob.useYn)) {
                p.admobAppId = admob.appId == null || admob.appId.trim().isEmpty() ? ADMOB_TEST_APP_ID : admob.appId.trim();
                /* ad units: "name : ca-app-pub-..." (banner, interstitial, rewarded) */
                p.admobBannerUnit = adUnit(admob.reserved1);
                p.admobInterstitialUnit = adUnit(admob.reserved2);
                p.admobRewardedUnit = adUnit(admob.reserved3);
                if (admob.testDevices != null) {
                    for (AdTestDeviceBean device : admob.testDevices) {
                        if (device != null && device.deviceId != null && !device.deviceId.trim().isEmpty()) {
                            p.admobTestDevices.add(device.deviceId.trim());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            /* the library file of the project couldn't be read: no Firebase / AdMob */
        }
    }

    /** The ad unit id of an ad unit of the library manager ("name : id"), or null. */
    static String adUnit(String reserved) {
        if (reserved == null || reserved.trim().isEmpty()) return null;
        int sep = reserved.lastIndexOf(" : ");
        String id = (sep >= 0 ? reserved.substring(sep + 3) : reserved).trim();
        return id.isEmpty() ? null : id;
    }

    /** Relative paths (under lib/) of the Dart files to import in main.dart. */
    static List<String> dartImports(File dir) {
        List<String> out = new ArrayList<>();
        for (String rel : listFiles(dir)) {
            if (!rel.endsWith(".dart") || rel.equals("main.dart")) continue;
            try {
                String code = new String(Files.readAllBytes(new File(dir, rel).toPath()), StandardCharsets.UTF_8);
                /* part files can't be imported; a second main() would be ambiguous */
                if (Pattern.compile("(?m)^\\s*part\\s+of\\b").matcher(code).find() || Pattern.compile("(?m)^\\s*(void|Future<void>)\\s+main\\s*\\(")
                        .matcher(code).find()) {
                    continue;
                }
            } catch (IOException e) {
                continue;
            }
            out.add(rel);
        }
        return out;
    }

    /** pubspec.yaml asset entries of the files of the Assets page (directories are not recursive). */
    static List<String> assetDirs(File dir) {
        Set<String> out = new LinkedHashSet<>();
        for (String rel : listFiles(dir)) {
            int slash = rel.lastIndexOf('/');
            out.add(slash < 0 ? "assets/" : "assets/" + rel.substring(0, slash + 1));
        }
        return new ArrayList<>(out);
    }

    /** values-xx/strings.xml → language ("ar", "pt_BR") → name → value. */
    static void loadTranslations(File resDir, Map<String, Map<String, String>> out) {
        File[] dirs = resDir.listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            String name = d.getName();
            if (!d.isDirectory() || !name.startsWith("values-")) continue;
            String language = languageOf(name.substring("values-".length()));
            if (language == null) continue;
            Map<String, String> strings = new LinkedHashMap<>();
            FlutterProject.loadStrings(new File(d, "strings.xml"), strings);
            if (strings.isEmpty()) continue;
            Map<String, String> existing = out.get(language);
            if (existing == null) out.put(language, strings);
            else existing.putAll(strings);
        }
    }

    /** Android resource qualifiers → Dart locale key; null for non-language qualifiers (night, v21, ...). */
    static String languageOf(String qualifiers) {
        String[] parts = qualifiers.split("-");
        if (parts.length == 0) return null;
        String first = parts[0];
        if (first.startsWith("b+")) {
            String[] tags = first.substring(2).split("\\+");
            if (tags.length == 0 || !tags[0].matches("[a-z]{2,3}")) return null;
            return tags[0];
        }
        if (!first.matches("[a-z]{2,3}")) return null;
        if (parts.length > 1 && parts[1].matches("r[A-Z]{2}")) return first + "_" + parts[1].substring(1);
        return first;
    }

    private static void loadPermissions(String scId, List<String> out) {
        File file = new File(dataDir(scId), "permission");
        if (!file.isFile()) return;
        try {
            String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
            if (json.isEmpty()) return;
            List<String> list = new Gson().fromJson(json, new TypeToken<ArrayList<String>>() {
            }.getType());
            if (list == null) return;
            for (String permission : list) {
                if (permission != null && permission.matches("[A-Za-z_][\\w.]*")) out.add(permission);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * AndroidManifest page: attributes of the application / MainActivity ("_application_attrs",
     * "_apply_for_all_activities", "MainActivity"), "_application_permissions" and the app components.
     * Attributes the Flutter runner can't use are left out (android:name, Sketchware themes / resources
     * the project doesn't have).
     */
    private static void loadManifestInjection(String scId, File resources, FlutterGenerator.Project p) {
        File base = new File(dataDir(scId), "Injection/androidmanifest");
        File attributes = new File(base, "attributes.json");
        if (attributes.isFile()) {
            try {
                String json = new String(Files.readAllBytes(attributes.toPath()), StandardCharsets.UTF_8);
                List<Map<String, Object>> list = new Gson().fromJson(json, new TypeToken<ArrayList<HashMap<String, Object>>>() {
                }.getType());
                if (list != null) {
                    for (Map<String, Object> item : list) {
                        if (!(item.get("name") instanceof String name) || !(item.get("value") instanceof String value)) continue;
                        if ("_application_permissions".equals(name)) {
                            Matcher m = ATTRIBUTE.matcher(value);
                            while (m.find()) {
                                if ("android:name".equals(m.group(1))) p.extraPermissions.add(m.group(2));
                            }
                            continue;
                        }
                        List<String[]> target;
                        if ("_application_attrs".equals(name)) target = p.applicationAttrs;
                        else if ("_apply_for_all_activities".equals(name) || "MainActivity".equals(name)
                                || name.endsWith(".MainActivity")) target = p.activityAttrs;
                        else continue;
                        Matcher m = ATTRIBUTE.matcher(value);
                        while (m.find()) {
                            String attr = m.group(1);
                            String val = m.group(2);
                            if (usableAttribute(attr, val, resources)) target.add(new String[]{attr, val});
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        StringBuilder components = new StringBuilder();
        if (p.admobAppId != null) {
            components.append("        <meta-data\n")
                    .append("            android:name=\"com.google.android.gms.ads.APPLICATION_ID\"\n")
                    .append("            android:value=\"").append(p.admobAppId.replace("\"", "&quot;")).append("\" />\n");
        }
        File appComponents = new File(base, "app_components.txt");
        if (appComponents.isFile()) {
            try {
                String xml = new String(Files.readAllBytes(appComponents.toPath()), StandardCharsets.UTF_8).trim();
                if (!xml.isEmpty()) components.append(xml).append('\n');
            } catch (IOException ignored) {
            }
        }
        if (components.length() > 0) {
            p.appComponentsXml = "        <!-- sketchware:app-components -->\n" + components
                    + "        <!-- /sketchware:app-components -->\n";
        }
    }

    private static boolean usableAttribute(String attr, String value, File resources) {
        if (!attr.startsWith("android:") || attr.equals("android:name")) return false;
        if (!value.startsWith("@") || value.startsWith("@android:") || value.startsWith("@null")) return true;
        /* @style/LaunchTheme / NormalTheme / @mipmap/ic_launcher come with the Flutter runner */
        if (value.equals("@style/LaunchTheme") || value.equals("@style/NormalTheme") || value.equals("@mipmap/ic_launcher")) {
            return true;
        }
        Matcher m = Pattern.compile("@\\+?([a-z]+)/([\\w.]+)").matcher(value);
        if (!m.matches()) return false;
        String type = m.group(1);
        String name = m.group(2);
        File[] dirs = resources.listFiles();
        if (dirs == null) return false;
        for (File d : dirs) {
            if (!d.isDirectory() || !(d.getName().equals(type) || d.getName().startsWith(type + "-"))) continue;
            if (type.startsWith("values")) continue;
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                String fn = f.getName();
                int dot = fn.indexOf('.');
                if ((dot < 0 ? fn : fn.substring(0, dot)).equals(name)) return true;
            }
        }
        /* values (styles, colors, strings) of the project's resources */
        for (File d : dirs) {
            if (!d.isDirectory() || !d.getName().startsWith("values")) continue;
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.getName().endsWith(".xml") || isSkippedValuesFile(f.getName())) continue;
                try {
                    String xml = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                    if (xml.contains("name=\"" + name + "\"")) return true;
                } catch (IOException ignored) {
                }
            }
        }
        return false;
    }

    /** strings (used by the Dart code) and the Sketchware themes (AppCompat parents) stay out of the runner. */
    private static boolean isSkippedValuesFile(String name) {
        return name.equals("strings.xml") || name.equals("styles.xml") || name.equals("themes.xml");
    }

    private static boolean hasAndroidResources(File resources) {
        for (String rel : listFiles(resources)) {
            if (!skipResource(rel)) return true;
        }
        return false;
    }

    private static boolean skipResource(String rel) {
        int slash = rel.indexOf('/');
        if (slash < 0) return true;
        String dir = rel.substring(0, slash);
        return dir.startsWith("values") && isSkippedValuesFile(rel.substring(slash + 1));
    }

    // ------------------------------------------------------------------ export (FlutterProject.export)

    /** Copies the Dart files, assets, Android resources and manifest parts into the Flutter project. */
    static void export(String scId, FlutterGenerator.Project project, FlutterGenerator generator, File dir) throws IOException {
        /* Dart manager → lib/ */
        File lib = new File(dir, "lib");
        File dartList = new File(dir, "sketchware/dart.list");
        deleteListed(lib, dartList);
        List<String> dart = new ArrayList<>();
        File dartSrc = dartDir(scId);
        for (String rel : listFiles(dartSrc)) {
            if (rel.equals("main.dart")) continue;
            copy(new File(dartSrc, rel), new File(lib, rel));
            dart.add(rel);
        }
        writeList(dartList, dart);

        /* Assets → assets/ */
        File assets = new File(dir, "assets");
        File assetsList = new File(dir, "sketchware/assets.list");
        List<String> copied = new ArrayList<>();
        File assetsSrc = new File(dataDir(scId), "files/assets");
        for (String rel : listFiles(assetsSrc)) {
            copy(new File(assetsSrc, rel), new File(assets, rel));
            copied.add(rel);
        }
        writeList(assetsList, copied);

        /* Resource → android/app/src/main/res (configure_android.sh copies sketchware/res) */
        File res = new File(dir, "sketchware/res");
        deleteRecursively(res);
        File resSrc = new File(dataDir(scId), "files/resource");
        for (String rel : listFiles(resSrc)) {
            if (!skipResource(rel)) copy(new File(resSrc, rel), new File(res, rel));
        }

        /* AndroidManifest → app components / AdMob application id */
        File components = new File(dir, "sketchware/app_components.xml");
        if (project.appComponentsXml != null) write(components, project.appComponentsXml);
        else //noinspection ResultOfMethodCallIgnored
            components.delete();

        /* Code shrinking → flags of the release build */
        File flags = new File(dir, "sketchware/build_flags");
        if (project.obfuscate) write(flags, OBFUSCATE_FLAGS + "\n");
        else //noinspection ResultOfMethodCallIgnored
            flags.delete();
    }

    /** Deletes the files copied by the previous export (listed in {@code list}). */
    private static void deleteListed(File base, File list) {
        if (!list.isFile()) return;
        try {
            for (String rel : Files.readAllLines(list.toPath(), StandardCharsets.UTF_8)) {
                if (rel.isEmpty() || rel.contains("..")) continue;
                //noinspection ResultOfMethodCallIgnored
                new File(base, rel).delete();
            }
        } catch (IOException ignored) {
        }
    }

    private static void writeList(File list, List<String> entries) throws IOException {
        if (entries.isEmpty()) {
            //noinspection ResultOfMethodCallIgnored
            list.delete();
        } else {
            write(list, String.join("\n", entries) + "\n");
        }
    }

    /** Files under {@code dir}, as sorted relative paths with '/'. */
    static List<String> listFiles(File dir) {
        List<String> out = new ArrayList<>();
        collect(dir, "", out, 0);
        Collections.sort(out);
        return out;
    }

    private static void collect(File dir, String prefix, List<String> out, int depth) {
        File[] kids = dir.listFiles();
        if (kids == null || depth > 12) return;
        for (File kid : kids) {
            String name = kid.getName();
            if (name.startsWith(".")) continue;
            if (kid.isDirectory()) collect(kid, prefix + name + "/", out, depth + 1);
            else if (kid.isFile()) out.add(prefix + name);
        }
    }

    private static void copy(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void write(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static void deleteRecursively(File file) {
        File[] kids = file.listFiles();
        if (kids != null) for (File kid : kids) deleteRecursively(kid);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    /** Lower-case language list for the UI ("ar, fr"). */
    public static String languages(Map<String, Map<String, String>> translations) {
        List<String> out = new ArrayList<>(translations.keySet());
        Collections.sort(out);
        return String.join(", ", out).toLowerCase(Locale.ROOT);
    }
}
