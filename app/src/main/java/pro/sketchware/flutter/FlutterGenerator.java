package pro.sketchware.flutter;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.LayoutBean;
import com.besome.sketch.beans.TextBean;
import com.besome.sketch.beans.ViewBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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

/**
 * Converts the views of a Sketchware project (the Android widgets the user places in the designer) into a
 * Flutter app: {@code lib/main.dart} with one screen per activity, and {@code pubspec.yaml}.
 * <p>
 * The designer keeps showing Android widgets; this class maps each of them to the closest Flutter widget
 * (LinearLayout → Column/Row, ScrollView → SingleChildScrollView, Button → ElevatedButton, EditText →
 * TextField, ...) together with sizes, margins, paddings, colors, gravity and weights.
 * <p>
 * The events of the Logic editor become methods of the screen's State class; their blocks are converted
 * to Dart by {@link FlutterBlockGenerator} (variables, lists, maps, More Blocks and initializeLogic too).
 * <p>
 * Model only (no Android APIs) so it can be unit tested; {@link FlutterProject#load} reads a project.
 */
public final class FlutterGenerator {

    /* View types (ViewBean + mod.agus.jcoderz.beans.ViewBeans) */
    static final int LINEAR = 0, RELATIVE = 1, HSCROLL = 2, BUTTON = 3, TEXTVIEW = 4, EDITTEXT = 5, IMAGEVIEW = 6,
            WEBVIEW = 7, PROGRESSBAR = 8, LISTVIEW = 9, SPINNER = 10, CHECKBOX = 11, VSCROLL = 12, SWITCH = 13,
            SEEKBAR = 14, CALENDAR = 15, FAB = 16, ADVIEW = 17, MAPVIEW = 18, RADIOBUTTON = 19, RATINGBAR = 20,
            VIDEOVIEW = 21, SEARCHVIEW = 22, AUTOCOMPLETE = 23, MULTIAUTOCOMPLETE = 24, GRIDVIEW = 25,
            ANALOGCLOCK = 26, DATEPICKER = 27, TIMEPICKER = 28, DIGITALCLOCK = 29, TABLAYOUT = 30, VIEWPAGER = 31,
            BOTTOMNAV = 32, BADGE = 33, PATTERNLOCK = 34, WAVESIDEBAR = 35, CARDVIEW = 36, COLLAPSINGTOOLBAR = 37,
            TEXTINPUTLAYOUT = 38, SWIPEREFRESH = 39, RADIOGROUP = 40, MATERIALBUTTON = 41, SIGNINBUTTON = 42,
            CIRCLEIMAGE = 43, LOTTIE = 44, YOUTUBE = 45, OTP = 46, CODEVIEW = 47, RECYCLERVIEW = 48;

    private static final int MATCH = LayoutBean.LAYOUT_MATCH_PARENT;
    private static final int WRAP = LayoutBean.LAYOUT_WRAP_CONTENT;

    private static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
            "abstract", "as", "assert", "async", "await", "base", "break", "case", "catch", "class", "const",
            "continue", "covariant", "default", "deferred", "do", "dynamic", "else", "enum", "export", "extends",
            "extension", "external", "factory", "false", "final", "finally", "for", "function", "get", "hide",
            "if", "implements", "import", "in", "interface", "is", "late", "library", "mixin", "new", "null",
            "of", "on", "operator", "part", "required", "rethrow", "return", "sealed", "set", "show", "static",
            "super", "switch", "sync", "this", "throw", "true", "try", "type", "typedef", "var", "void", "when",
            "while", "with", "yield",
            /* members of State / widgets */
            "build", "context", "dispose", "initState", "mounted", "setState", "widget", "key", "debugLabel"));

    /** One activity of the project. */
    public static final class Screen {
        public String fileName = "main";
        public String className = "MainScreen";
        public String route = "/";
        public String title = "";
        public boolean toolbar = true;
        public boolean fullscreen;
        public List<ViewBean> views = new ArrayList<>();
        public List<ViewBean> drawerViews;
        public ViewBean fab;
        /** ids of views that have an onClick event in the logic editor */
        public Set<String> clickEvents = new HashSet<>();
        /** events of the logic editor */
        public List<Event> events = new ArrayList<>();
        /** blocks of the logic editor: "targetId_eventName" (and "name_moreBlock") → blocks */
        public Map<String, List<BlockBean>> blocks = new HashMap<>();
        /** variables: type 0 boolean, 1 number, 2 String, 3 Map, 5/6 custom */
        public List<Variable> variables = new ArrayList<>();
        /** lists: type 1 number, 2 String, 3 Map */
        public List<Variable> lists = new ArrayList<>();
        public List<MoreBlock> moreBlocks = new ArrayList<>();
        /** components (Intent, SharedPreferences, Timer, Dialog, Calendar, ...) */
        public List<Component> components = new ArrayList<>();
    }

    /** A component of the Logic editor. */
    public static final class Component {
        public static final int INTENT = 1, SHAREDPREF = 2, CALENDAR = 3, VIBRATOR = 4, TIMERTASK = 5, DIALOG = 7,
                MEDIAPLAYER = 8, SOUNDPOOL = 9, OBJECTANIMATOR = 10, GYROSCOPE = 11, CAMERA = 15, FILE_PICKER = 16,
                REQUEST_NETWORK = 17, TEXT_TO_SPEECH = 18, SPEECH_TO_TEXT = 19, LOCATION_MANAGER = 21,
                PROGRESS_DIALOG = 23, DATE_PICKER = 24, TIME_PICKER = 25, NOTIFICATION = 26,
                FIREBASE = 6, FIREBASE_AUTH = 12, INTERSTITIAL_AD = 13, FIREBASE_STORAGE = 14, REWARDED_AD = 22;
        public int type;
        public String name;
        /** SharedPreferences: the file name */
        public String param1;

        public Component(int type, String name, String param1) {
            this.type = type;
            this.name = name;
            this.param1 = param1;
        }
    }

    /** An event of the Logic editor. */
    public static final class Event {
        public static final int VIEW = 1, COMPONENT = 2, ACTIVITY = 3, DRAWER_VIEW = 4;
        public int type;
        public String targetId;
        public String eventName;

        public Event(int type, String targetId, String eventName) {
            this.type = type;
            this.targetId = targetId;
            this.eventName = eventName;
        }

        String key() {
            return targetId + "_" + eventName;
        }
    }

    /** A variable or list of the Logic editor. */
    public static final class Variable {
        public int type;
        public String name;

        public Variable(int type, String name) {
            this.type = type;
            this.name = name;
        }
    }

    /** A More Block of the Logic editor. */
    public static final class MoreBlock {
        /** name without the return type */
        public String name;
        /** e.g. "greet %s.name %d.times" */
        public String spec;
        /** Java return type ("void", "String", "double", "boolean", ...) */
        public String returnType = "void";
        /** key of its blocks in {@link Screen#blocks} */
        public String blocksKey;
    }

    /** What the generator needs to know about a project. */
    public static final class Project {
        public String appName = "Sketchware App";
        public String packageName = "com.my.newproject";
        public String versionName = "1.0";
        public String versionCode = "1";
        public int colorPrimary = 0xff008dcd;
        public int colorAccent = 0xff008dcd;
        public List<Screen> screens = new ArrayList<>();
        /** custom view (ListView item) name → its views */
        public Map<String, List<ViewBean>> customViews = new HashMap<>();
        /** image resource name → file name in assets/images (with extension) */
        public Map<String, String> images = new LinkedHashMap<>();
        /** font name → file name in assets/fonts (with extension) */
        public Map<String, String> fonts = new LinkedHashMap<>();
        /** sound resource name → file name in assets/sounds (with extension) */
        public Map<String, String> sounds = new LinkedHashMap<>();
        /** string resource name → its value (res/values/strings.xml of the project) */
        public Map<String, String> strings = new LinkedHashMap<>();

        /* ---- pages of the Design drawer (FlutterExtras) ---- */
        /** pub.dev packages of the Library page: {name, version constraint ("" = any), import ("1"/"0")} */
        public List<String[]> pubPackages = new ArrayList<>();
        /** Dart files of the Dart manager (paths under lib/) imported by main.dart */
        public List<String> dartImports = new ArrayList<>();
        /** pubspec.yaml entries of the Assets page ("assets/", "assets/data/") */
        public List<String> assetDirs = new ArrayList<>();
        /** Strings Translate: language ("ar", "pt_BR") → string name → value */
        public Map<String, Map<String, String>> translations = new LinkedHashMap<>();
        /** FirebaseOptions of the library manager (null: Firebase off) */
        public Map<String, String> firebase;
        /** AdMob application id (null: AdMob off) */
        public String admobAppId;
        /** AdMob ad units of the library manager (null: Google's test ad unit); release builds only */
        public String admobBannerUnit, admobInterstitialUnit, admobRewardedUnit;
        /** AdMob test devices of the library manager */
        public List<String> admobTestDevices = new ArrayList<>();
        /** Permissions page + "_application_permissions" of the AndroidManifest page */
        public List<String> extraPermissions = new ArrayList<>();
        /** AndroidManifest page: {attribute, value} of the application / MainActivity */
        public List<String[]> applicationAttrs = new ArrayList<>();
        public List<String[]> activityAttrs = new ArrayList<>();
        /** AndroidManifest page: app components (+ AdMob meta-data), inserted before </application> */
        public String appComponentsXml;
        /** Resource page: files copied to android/app/src/main/res */
        public boolean androidResources;
        /** Code shrinking page: --obfuscate --split-debug-info */
        public boolean obfuscate;
    }

    /** key of the FloatingActionButton in the dynamic properties (fabIcon / fabSize / fabVisibility) */
    private static final String FAB_ID = "_fab";

    private final Project project;
    private boolean usesWebView;
    private boolean usesPlaceholder;
    private final Set<String> usedFonts = new HashSet<>();
    private final Set<String> usedSounds = new HashSet<>();
    /** text color of the widget being generated when a setTextColor block changes it */
    private String colorOverride;
    /** state fields of the text size / typeface / font of the view being generated (setTextSize, setTypeface) */
    private String textSizeOverride, typefaceOverride, fontOverride, alignOverride;
    /** intents of the screen that open a URI (intentSetData / intentSetAction blocks) */
    private final Set<String> launchIntents = new HashSet<>();

    /* per screen */
    private Screen screen;
    private LinkedHashMap<String, String> fields;
    private List<String> disposals;
    /** statements of initState (listeners of components), before initializeLogic */
    private List<String> inits;
    /** "component:event" of the component events of the screen that are converted */
    private final Set<String> componentEvents = new HashSet<>();
    private LinkedHashMap<String, String> methods;
    private Map<String, List<ViewBean>> children;
    private Map<String, ViewBean> byId;
    /* logic (per screen): views blocks can refer to, and the widget properties blocks change */
    private final Set<String> wired = new HashSet<>();
    /** the screen (State fields) */
    private Scope screenScope = new Scope(false, new HashMap<>(), new LinkedHashMap<>());
    /** the ListView item being generated with its onBindCustomView blocks (local variables), or null */
    private Scope itemScope;
    /** the scope the blocks being converted belong to */
    private Scope logicScope = screenScope;
    /** ListView id → its onBindCustomView blocks */
    private final Map<String, List<BlockBean>> bindBlocks = new HashMap<>();
    private boolean dynTitle;
    private boolean usesScaffoldKey;
    private String initializeLogic;
    private String onDestroy;
    private boolean hasBackPressed;
    /** the State needs a TickerProvider (ObjectAnimator components) */
    private boolean usesTicker;
    /** ObjectAnimator → the views it animates / the properties it changes ("*": any) */
    private final Map<String, Set<String>> animatorTargets = new LinkedHashMap<>();
    private final Map<String, Set<String>> animatorProperties = new LinkedHashMap<>();
    /** Android permissions (and manifest entries) the generated app needs */
    private final Set<String> androidPermissions = new LinkedHashSet<>();
    /* whole file */
    private final Set<String> imports = new LinkedHashSet<>();
    private final Set<String> helpers = new LinkedHashSet<>();
    private int unsupportedBlocks;

    public FlutterGenerator(Project project) {
        this.project = project;
    }

    // ------------------------------------------------------------------ public API

    /** @return {@code lib/main.dart} */
    public String mainDart() {
        StringBuilder screensCode = new StringBuilder();
        for (Screen s : project.screens) {
            screensCode.append('\n').append(screenClass(s));
        }
        StringBuilder out = new StringBuilder();
        out.append("// Generated by Sketchware Arena from the project's design.\n")
                .append("// Each Sketchware activity is a screen (route); the Android widgets of the designer are\n")
                .append("// converted to the equivalent Flutter widgets.\n\n")
                .append(imports.contains("async") ? "import 'dart:async';\n" : "")
                .append(imports.contains("convert") ? "import 'dart:convert';\n" : "")
                .append(imports.contains("io") ? "import 'dart:io';\n" : "")
                .append(imports.contains("math") ? "import 'dart:math' as math;\n" : "")
                .append(imports.contains("async") || imports.contains("convert") || imports.contains("math")
                        || imports.contains("io") ? "\n" : "")
                .append("import 'package:flutter/material.dart';\n");
        if (helpers.contains("admobUnits")) out.append("import 'package:flutter/foundation.dart' show kReleaseMode;\n");
        if (imports.contains("services")) out.append("import 'package:flutter/services.dart';\n");
        if (helpers.contains("prefs")) out.append("import 'package:shared_preferences/shared_preferences.dart';\n");
        if (usesWebView) out.append("import 'package:webview_flutter/webview_flutter.dart';\n");
        if (helpers.contains("audio")) out.append("import 'package:audioplayers/audioplayers.dart';\n");
        if (helpers.contains("tts")) out.append("import 'package:flutter_tts/flutter_tts.dart';\n");
        if (helpers.contains("requestNetwork")) out.append("import 'package:http/http.dart' as http;\n");
        if (helpers.contains("filePicker")) out.append("import 'package:file_picker/file_picker.dart';\n");
        if (helpers.contains("imagePicker")) out.append("import 'package:image_picker/image_picker.dart';\n");
        if (helpers.contains("speech")) out.append("import 'package:speech_to_text/speech_to_text.dart';\n");
        if (helpers.contains("sensors")) out.append("import 'package:sensors_plus/sensors_plus.dart';\n");
        if (helpers.contains("location")) out.append("import 'package:geolocator/geolocator.dart';\n");
        if (helpers.contains("urlLauncher")) out.append("import 'package:url_launcher/url_launcher.dart';\n");
        if (helpers.contains("bitmap")) out.append("import 'package:image/image.dart' as img;\n");
        if (helpers.contains("video")) out.append("import 'package:video_player/video_player.dart';\n");
        boolean firebase = usesFirebase();
        boolean admob = usesAdMob();
        if (firebase) out.append("import 'package:firebase_core/firebase_core.dart';\n");
        if (helpers.contains("firebaseDatabase")) out.append("import 'package:firebase_database/firebase_database.dart';\n");
        if (helpers.contains("firebaseAuth")) out.append("import 'package:firebase_auth/firebase_auth.dart';\n");
        if (helpers.contains("firebaseStorage")) out.append("import 'package:firebase_storage/firebase_storage.dart';\n");
        if (admob) out.append("import 'package:google_mobile_ads/google_mobile_ads.dart';\n");
        Set<String> imported = new HashSet<>();
        /* packages the generated code already imports (http is imported "as http") */
        Matcher importedPackage = Pattern.compile("import 'package:(\\w+)/").matcher(out);
        while (importedPackage.find()) imported.add(importedPackage.group(1));
        for (String[] pkg : project.pubPackages) {
            if (!"1".equals(pkg[2]) || !imported.add(pkg[0])) continue;
            out.append("import 'package:").append(pkg[0]).append('/').append(pkg[0]).append(".dart';\n");
        }
        for (String dart : project.dartImports) {
            out.append("import ").append(str(dart)).append(";\n");
        }
        StringBuilder init = new StringBuilder();
        if (project.firebase != null) {
            init.append("  try {\n")
                    .append("    await Firebase.initializeApp(\n")
                    .append("      options: const FirebaseOptions(\n");
            for (Map.Entry<String, String> e : project.firebase.entrySet()) {
                init.append("        ").append(e.getKey()).append(": ").append(str(e.getValue())).append(",\n");
            }
            init.append("      ),\n")
                    .append("    );\n")
                    .append("  } catch (e) {\n")
                    .append("    debugPrint('Firebase: $e');\n")
                    .append("  }\n");
        } else if (firebase) {
            /* Firebase components without the Firebase settings of the Library page */
            init.append("  try {\n")
                    .append("    // Firebase isn't set up in Library (Design drawer): this only works with a google-services.json\n")
                    .append("    await Firebase.initializeApp();\n")
                    .append("  } catch (e) {\n")
                    .append("    debugPrint('Firebase: enable Firebase in Library (Design drawer) with the project id, app id and api key. $e');\n")
                    .append("  }\n");
        }
        if (admob) {
            init.append("  MobileAds.instance.initialize();\n");
            if (!project.admobTestDevices.isEmpty()) {
                List<String> ids = new ArrayList<>();
                for (String id : project.admobTestDevices) ids.add(str(id));
                init.append("  MobileAds.instance.updateRequestConfiguration(\n")
                        .append("    RequestConfiguration(testDeviceIds: [").append(String.join(", ", ids)).append("]),\n")
                        .append("  );\n");
            }
        }
        if (helpers.contains("prefs")) {
            out.append("""

                    /// SharedPreferences of the app, loaded before the first screen (Sketchware's File component).
                    late final SharedPreferences sketchPrefs;
                    """);
            init.append("  sketchPrefs = await SharedPreferences.getInstance();\n");
        }
        if (init.length() > 0) {
            out.append("\nFuture<void> main() async {\n")
                    .append("  WidgetsFlutterBinding.ensureInitialized();\n")
                    .append(init)
                    .append("  runApp(const SketchwareApp());\n")
                    .append("}\n\n");
        } else {
            out.append("\nvoid main() {\n  runApp(const SketchwareApp());\n}\n\n");
        }

        Screen first = project.screens.isEmpty() ? null : project.screens.get(0);
        StringBuilder routes = new StringBuilder();
        for (Screen s : project.screens) {
            routes.append("        ").append(str(s.route)).append(": (context) => const ").append(s.className).append("(),\n");
        }
        out.append("class SketchwareApp extends StatelessWidget {\n")
                .append("  const SketchwareApp({super.key});\n\n")
                .append("  @override\n")
                .append("  Widget build(BuildContext context) {\n")
                .append("    return MaterialApp(\n")
                .append("      title: ").append(str(project.appName)).append(",\n")
                .append("      debugShowCheckedModeBanner: false,\n")
                .append("      theme: ThemeData(\n")
                .append("        colorScheme: ColorScheme.fromSeed(seedColor: ").append(color(project.colorPrimary)).append("),\n")
                .append("        useMaterial3: true,\n")
                .append("      ),\n")
                .append("      initialRoute: ").append(str(first == null ? "/" : first.route)).append(",\n")
                .append("      routes: {\n").append(routes)
                .append("      },\n")
                .append("    );\n")
                .append("  }\n")
                .append("}\n");
        if (first == null) {
            out.append("\n// The project has no activities.\n");
        }
        out.append(screensCode);
        if (helpers.contains("translations")) {
            out.append("\n/// Translations of the string resources (Strings Translate: values-<language>/strings.xml).\n")
                    .append("const Map<String, Map<String, String>> sketchTranslations = {\n");
            for (Map.Entry<String, Map<String, String>> lang : project.translations.entrySet()) {
                out.append("  ").append(str(lang.getKey())).append(": {\n");
                for (Map.Entry<String, String> e : lang.getValue().entrySet()) {
                    out.append("    ").append(str(e.getKey())).append(": ").append(str(e.getValue())).append(",\n");
                }
                out.append("  },\n");
            }
            out.append("""
                    };

                    /// A string resource in the language of the device (falls back to res/values/strings.xml).
                    String sketchStr(String name, String fallback) {
                      final locale = WidgetsBinding.instance.platformDispatcher.locale;
                      final country = locale.countryCode;
                      return (country == null ? null : sketchTranslations['${locale.languageCode}_$country']?[name]) ??
                          sketchTranslations[locale.languageCode]?[name] ??
                          fallback;
                    }
                    """);
        }
        if (helpers.contains("prefs")) {
            out.append("""

                    /// Sketchware's File (SharedPreferences) blocks: every file is a key prefix.
                    String prefGet(String file, String key) => sketchPrefs.getString('$file/$key') ?? '';

                    void prefSet(String file, String key, String value) {
                      sketchPrefs.setString('$file/$key', value);
                    }

                    void prefRemove(String file, String key) {
                      sketchPrefs.remove('$file/$key');
                    }
                    """);
        }
        if (helpers.contains("requestNetwork")) {
            out.append("""

                    /// Sketchware's RequestNetwork: the params go in the URL (GET / DELETE), as a form (REQUEST_PARAM)
                    /// or as a JSON body (REQUEST_BODY).
                    Future<http.Response> requestNetwork(String method, String url, Map<String, dynamic> headers,
                        Map<String, dynamic> params, bool paramsAsBody) {
                      var uri = Uri.parse(url);
                      final requestHeaders = headers.map((key, value) => MapEntry(key, value.toString()));
                      Object? body;
                      if (params.isNotEmpty) {
                        if (method == 'GET' || (method == 'DELETE' && !paramsAsBody)) {
                          uri = uri.replace(queryParameters: {
                            ...uri.queryParameters,
                            ...params.map((key, value) => MapEntry(key, value.toString())),
                          });
                        } else if (paramsAsBody) {
                          body = jsonEncode(params);
                          requestHeaders.putIfAbsent('Content-Type', () => 'application/json');
                        } else {
                          body = params.map((key, value) => MapEntry(key, value.toString()));
                        }
                      }
                      final Future<http.Response> request = switch (method) {
                        'POST' => http.post(uri, headers: requestHeaders, body: body),
                        'PUT' => http.put(uri, headers: requestHeaders, body: body),
                        'DELETE' => http.delete(uri, headers: requestHeaders, body: body),
                        _ => http.get(uri, headers: requestHeaders),
                      };
                      return request.timeout(const Duration(seconds: 30));
                    }
                    """);
        }
        if (helpers.contains("calendarAdd")) {
            out.append("""

                    /// Sketchware's Calendar "add" block (Calendar.YEAR, MONTH, DAY_OF_MONTH, HOUR, MINUTE, ...).
                    DateTime calendarAdd(DateTime d, String field, num value) {
                      final v = value.toInt();
                      switch (field) {
                        case 'YEAR':
                          return DateTime(d.year + v, d.month, d.day, d.hour, d.minute, d.second, d.millisecond);
                        case 'MONTH':
                          return DateTime(d.year, d.month + v, d.day, d.hour, d.minute, d.second, d.millisecond);
                        case 'WEEK_OF_YEAR':
                        case 'WEEK_OF_MONTH':
                          return DateTime(d.year, d.month, d.day + 7 * v, d.hour, d.minute, d.second, d.millisecond);
                        case 'DAY_OF_MONTH':
                        case 'DATE':
                        case 'DAY_OF_YEAR':
                        case 'DAY_OF_WEEK':
                          return DateTime(d.year, d.month, d.day + v, d.hour, d.minute, d.second, d.millisecond);
                        case 'HOUR':
                        case 'HOUR_OF_DAY':
                          return d.add(Duration(hours: v));
                        case 'MINUTE':
                          return d.add(Duration(minutes: v));
                        case 'SECOND':
                          return d.add(Duration(seconds: v));
                        case 'MILLISECOND':
                          return d.add(Duration(milliseconds: v));
                        default:
                          return d;
                      }
                    }
                    """);
        }
        if (helpers.contains("calendarSet")) {
            out.append("""

                    /// Sketchware's Calendar "set" block (months start at 0 like java.util.Calendar).
                    DateTime calendarSet(DateTime d, String field, num value) {
                      final v = value.toInt();
                      switch (field) {
                        case 'YEAR':
                          return DateTime(v, d.month, d.day, d.hour, d.minute, d.second, d.millisecond);
                        case 'MONTH':
                          return DateTime(d.year, v + 1, d.day, d.hour, d.minute, d.second, d.millisecond);
                        case 'DAY_OF_MONTH':
                        case 'DATE':
                          return DateTime(d.year, d.month, v, d.hour, d.minute, d.second, d.millisecond);
                        case 'HOUR_OF_DAY':
                          return DateTime(d.year, d.month, d.day, v, d.minute, d.second, d.millisecond);
                        case 'HOUR':
                          return DateTime(d.year, d.month, d.day, (d.hour >= 12 ? 12 : 0) + v, d.minute, d.second, d.millisecond);
                        case 'MINUTE':
                          return DateTime(d.year, d.month, d.day, d.hour, v, d.second, d.millisecond);
                        case 'SECOND':
                          return DateTime(d.year, d.month, d.day, d.hour, d.minute, v, d.millisecond);
                        case 'MILLISECOND':
                          return DateTime(d.year, d.month, d.day, d.hour, d.minute, d.second, v);
                        default:
                          return d;
                      }
                    }
                    """);
        }
        if (helpers.contains("calendarFormat")) {
            out.append("""

                    /// Sketchware's Calendar "Format" block (SimpleDateFormat patterns: yyyy MM dd HH hh mm ss a EEE).
                    String calendarFormat(DateTime d, String pattern) {
                      const months = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August',
                          'September', 'October', 'November', 'December'];
                      const days = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
                      String two(int n) => n.toString().padLeft(2, '0');
                      final hour12 = d.hour % 12 == 0 ? 12 : d.hour % 12;
                      return pattern.replaceAllMapped(RegExp(r"'[^']*'|y+|M+|d+|H+|h+|m+|s+|S+|a|E+"), (m) {
                        final t = m[0]!;
                        switch (t[0]) {
                          case "'":
                            return t.length == 2 ? "'" : t.substring(1, t.length - 1);
                          case 'y':
                            return t.length == 2 ? two(d.year % 100) : d.year.toString();
                          case 'M':
                            if (t.length >= 4) return months[d.month - 1];
                            if (t.length == 3) return months[d.month - 1].substring(0, 3);
                            return t.length == 2 ? two(d.month) : d.month.toString();
                          case 'd':
                            return t.length >= 2 ? two(d.day) : d.day.toString();
                          case 'H':
                            return t.length >= 2 ? two(d.hour) : d.hour.toString();
                          case 'h':
                            return t.length >= 2 ? two(hour12) : hour12.toString();
                          case 'm':
                            return t.length >= 2 ? two(d.minute) : d.minute.toString();
                          case 's':
                            return t.length >= 2 ? two(d.second) : d.second.toString();
                          case 'S':
                            return d.millisecond.toString().padLeft(3, '0');
                          case 'a':
                            return d.hour < 12 ? 'AM' : 'PM';
                          default:
                            return t.length >= 4 ? days[d.weekday - 1] : days[d.weekday - 1].substring(0, 3);
                        }
                      });
                    }
                    """);
        }
        if (helpers.contains("random")) {
            out.append("""

                    /// Sketchware's "random" block: an int between min and max (both included).
                    int sketchRandom(num min, num max) =>
                        min.toInt() + math.Random().nextInt(max.toInt() - min.toInt() + 1);
                    """);
        }
        if (helpers.contains("orientation")) {
            out.append("""

                    /// Sketchware's Gyroscope: the orientation in degrees (azimuth, pitch, roll) of a device held upright,
                    /// like SensorManager.getRotationMatrix + remapCoordinateSystem(AXIS_X, AXIS_Z) + getOrientation.
                    /// Without a magnetometer the azimuth stays 0.
                    List<double>? sensorOrientation(List<double> gravity, List<double>? geomagnetic) {
                      final normA = math.sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2]);
                      if (normA < 0.1) return null;
                      final ax = gravity[0] / normA, ay = gravity[1] / normA, az = gravity[2] / normA;
                      const degrees = 180 / math.pi;
                      final pitch = math.asin(az.clamp(-1.0, 1.0)) * degrees;
                      final roll = math.atan2(-ax, ay) * degrees;
                      if (geomagnetic == null) return [0.0, pitch, roll];
                      final ex = geomagnetic[0], ey = geomagnetic[1], ez = geomagnetic[2];
                      var hx = ey * az - ez * ay, hy = ez * ax - ex * az, hz = ex * ay - ey * ax;
                      final normH = math.sqrt(hx * hx + hy * hy + hz * hz);
                      if (normH < 0.1) return [0.0, pitch, roll];
                      hx /= normH;
                      hy /= normH;
                      hz /= normH;
                      final mz = ax * hy - ay * hx;
                      return [math.atan2(-hz, -mz) * degrees, pitch, roll];
                    }
                    """);
        }
        if (helpers.contains("fileUtil")) {
            out.append("""

                    /// Sketchware's FileUtil blocks (dart:io, synchronous like the Java version; errors are ignored).
                    class FileUtil {
                      static String readFile(String path) {
                        try {
                          return File(path).readAsStringSync();
                        } catch (_) {
                          return '';
                        }
                      }

                      static void writeFile(String path, String text) {
                        try {
                          final file = File(path);
                          file.parent.createSync(recursive: true);
                          file.writeAsStringSync(text);
                        } catch (error) {
                          debugPrint('writeFile: $error');
                        }
                      }

                      static void copyFile(String from, String to) {
                        try {
                          File(to).parent.createSync(recursive: true);
                          File(from).copySync(to);
                        } catch (error) {
                          debugPrint('copyFile: $error');
                        }
                      }

                      static void moveFile(String from, String to) {
                        try {
                          File(to).parent.createSync(recursive: true);
                          File(from).renameSync(to);
                        } catch (_) {
                          copyFile(from, to);
                          deleteFile(from);
                        }
                      }

                      static void rename(String from, String to) {
                        try {
                          if (FileSystemEntity.isDirectorySync(from)) {
                            Directory(from).renameSync(to);
                          } else {
                            File(from).renameSync(to);
                          }
                        } catch (error) {
                          debugPrint('rename: $error');
                        }
                      }

                      static void deleteFile(String path) {
                        try {
                          final type = FileSystemEntity.typeSync(path);
                          if (type == FileSystemEntityType.directory) {
                            Directory(path).deleteSync(recursive: true);
                          } else if (type != FileSystemEntityType.notFound) {
                            File(path).deleteSync();
                          }
                        } catch (error) {
                          debugPrint('deleteFile: $error');
                        }
                      }

                      static bool isExistFile(String path) => FileSystemEntity.typeSync(path) != FileSystemEntityType.notFound;

                      static bool isDirectory(String path) => FileSystemEntity.isDirectorySync(path);

                      static bool isFile(String path) => FileSystemEntity.isFileSync(path);

                      static int getFileLength(String path) {
                        try {
                          return File(path).lengthSync();
                        } catch (_) {
                          return 0;
                        }
                      }

                      static void listDir(String path, List<String> list) {
                        list.clear();
                        try {
                          for (final entity in Directory(path).listSync()) {
                            list.add(entity.path);
                          }
                        } catch (error) {
                          debugPrint('listDir: $error');
                        }
                      }

                      static void makeDir(String path) {
                        try {
                          Directory(path).createSync(recursive: true);
                        } catch (error) {
                          debugPrint('makeDir: $error');
                        }
                      }

                      static String lastSegment(String path) {
                        final segments = Uri.parse(path).pathSegments.where((segment) => segment.isNotEmpty);
                        return segments.isEmpty ? '' : segments.last;
                      }
                    }
                    """);
        }
        if (helpers.contains("sketchImage")) {
            out.append("""

                    /// An image of the project (assets/...), a file or a URL (setImage, setImageFilePath, setImageUrl blocks).
                    Widget sketchImage(String source, {BoxFit? fit}) {
                      Widget broken(BuildContext context, Object error, StackTrace? stack) =>
                          const Icon(Icons.broken_image, size: 48, color: Colors.grey);
                      if (source.startsWith('http://') || source.startsWith('https://')) {
                        return Image.network(source, fit: fit, errorBuilder: broken);
                      }
                      if (source.startsWith('/') || source.startsWith('file://')) {
                        return Image.file(File(source.replaceFirst('file://', '')), fit: fit, errorBuilder: broken);
                      }
                      return Image.asset(source, fit: fit, errorBuilder: broken);
                    }
                    """);
        }
        if (helpers.contains("imageNames")) {
            StringBuilder map = new StringBuilder("\n/// The images of the project by name (\"set image by name\" block).\n")
                    .append("const Map<String, String> sketchImageAssets = {\n");
            for (Map.Entry<String, String> e : project.images.entrySet()) {
                map.append("  ").append(str(e.getKey())).append(": ").append(str("assets/images/" + e.getValue())).append(",\n");
            }
            out.append(map).append("};\n");
        }
        if (helpers.contains("video")) {
            out.append("""

                    /// VideoView: a controller for a URL, a file or an asset of the project.
                    VideoPlayerController sketchVideoController(String uri) {
                      if (uri.startsWith('http://') || uri.startsWith('https://')) {
                        return VideoPlayerController.networkUrl(Uri.parse(uri));
                      }
                      if (uri.startsWith('assets/')) return VideoPlayerController.asset(uri);
                      return VideoPlayerController.file(File(uri.replaceFirst('file://', '')));
                    }
                    """);
        }
        if (helpers.contains("bitmap")) {
            out.append("""

                    /// Sketchware's bitmap file blocks (package:image): the image at fromPath is changed and saved to destPath.
                    class BitmapUtil {
                      static void _edit(String fromPath, String destPath, img.Image Function(img.Image src) edit) {
                        try {
                          final src = img.decodeImage(File(fromPath).readAsBytesSync());
                          if (src == null) return;
                          final result = edit(src);
                          final bytes = img.encodeNamedImage(destPath, result) ?? img.encodePng(result);
                          final file = File(destPath);
                          file.parent.createSync(recursive: true);
                          file.writeAsBytesSync(bytes);
                        } catch (error) {
                          debugPrint('bitmap: $error');
                        }
                      }

                      static img.Image _rgba(img.Image src) => src.numChannels < 4 ? src.convert(numChannels: 4) : src;

                      static int _size(num value) => value.round() < 1 ? 1 : value.round();

                      static void resizeRetainRatio(String fromPath, String destPath, num max) => _edit(fromPath, destPath,
                          (src) => src.width >= src.height
                              ? img.copyResize(src, width: _size(max))
                              : img.copyResize(src, height: _size(max)));

                      static void resizeToSquare(String fromPath, String destPath, num max) =>
                          _edit(fromPath, destPath, (src) => img.copyResize(src, width: _size(max), height: _size(max)));

                      static void resizeToCircle(String fromPath, String destPath) =>
                          _edit(fromPath, destPath, (src) => img.copyCropCircle(_rgba(src)));

                      static void roundedBorder(String fromPath, String destPath, num pixels) => _edit(fromPath, destPath,
                          (src) => img.copyCrop(_rgba(src), x: 0, y: 0, width: src.width, height: src.height, radius: pixels));

                      static void cropFromCenter(String fromPath, String destPath, num w, num h) => _edit(fromPath, destPath, (src) {
                            final width = w.toInt() < src.width ? w.toInt() : src.width;
                            final height = h.toInt() < src.height ? h.toInt() : src.height;
                            return img.copyCrop(src,
                                x: (src.width - width) ~/ 2, y: (src.height - height) ~/ 2, width: width, height: height);
                          });

                      static void rotate(String fromPath, String destPath, num angle) =>
                          _edit(fromPath, destPath, (src) => img.copyRotate(src, angle: angle));

                      static void scale(String fromPath, String destPath, num x, num y) => _edit(fromPath, destPath,
                          (src) => img.copyResize(src, width: _size(src.width * x), height: _size(src.height * y)));

                      static void skew(String fromPath, String destPath, num x, num y) => _edit(fromPath, destPath, (src) {
                            final source = _rgba(src);
                            final width = _size(source.width + x.abs() * source.height);
                            final height = _size(source.height + y.abs() * source.width);
                            final result = img.Image(width: width, height: height, numChannels: 4);
                            final offsetX = x < 0 ? -x * source.height : 0;
                            final offsetY = y < 0 ? -y * source.width : 0;
                            for (final p in source) {
                              final tx = (p.x + x * p.y + offsetX).round();
                              final ty = (p.y + y * p.x + offsetY).round();
                              if (tx >= 0 && ty >= 0 && tx < width && ty < height) result.setPixel(tx, ty, p);
                            }
                            return result;
                          });

                      static void colorFilter(String fromPath, String destPath, Color color) => _edit(fromPath, destPath, (src) {
                            final argb = color.toARGB32();
                            final r = ((argb >> 16) & 0xff) / 255, g = ((argb >> 8) & 0xff) / 255, b = (argb & 0xff) / 255;
                            for (final p in src) {
                              p
                                ..r = p.r * r
                                ..g = p.g * g
                                ..b = p.b * b;
                            }
                            return src;
                          });

                      static void brightness(String fromPath, String destPath, num value) =>
                          _edit(fromPath, destPath, (src) => img.colorOffset(src, red: value, green: value, blue: value));

                      static void contrast(String fromPath, String destPath, num value) => _edit(fromPath, destPath, (src) {
                            for (final p in src) {
                              final max = p.maxChannelValue;
                              p
                                ..r = (p.r * value).clamp(0, max)
                                ..g = (p.g * value).clamp(0, max)
                                ..b = (p.b * value).clamp(0, max);
                            }
                            return src;
                          });

                      /// Rotation (degrees) of a JPEG photo from its EXIF orientation.
                      static int jpegRotate(String path) {
                        try {
                          final exif = img.decodeJpgExif(File(path).readAsBytesSync());
                          switch (exif?.imageIfd.orientation) {
                            case 3:
                              return 180;
                            case 6:
                              return 90;
                            case 8:
                              return 270;
                            default:
                              return 0;
                          }
                        } catch (_) {
                          return 0;
                        }
                      }
                    }
                    """);
        }
        if (helpers.contains("sortListMap")) {
            out.append("""

                    /// Sketchware's "sort List Map by key" block.
                    void sortListMap(List<Map<String, dynamic>> list, String key, bool isNumber, bool ascending) {
                      int compare(Map<String, dynamic> a, Map<String, dynamic> b) {
                        if (isNumber) {
                          final x = num.tryParse('${a[key]}') ?? 0;
                          final y = num.tryParse('${b[key]}') ?? 0;
                          return x.compareTo(y);
                        }
                        return '${a[key]}'.compareTo('${b[key]}');
                      }

                      list.sort((a, b) => ascending ? compare(a, b) : compare(b, a));
                    }
                    """);
        }
        if (helpers.contains("splitToList")) {
            out.append("""

                    /// String.split of Java: a regular expression, without the empty strings at the end.
                    List<String> splitToList(String text, String pattern) {
                      final parts = text.split(RegExp(pattern));
                      while (parts.isNotEmpty && parts.last.isEmpty) {
                        parts.removeLast();
                      }
                      return parts;
                    }
                    """);
        }
        if (helpers.contains("stringMatches")) {
            out.append("""

                    /// String.matches of Java: the whole text matches the regular expression.
                    bool stringMatches(String text, String pattern) => RegExp('^(?:$pattern)\\$').hasMatch(text);
                    """);
        }
        if (helpers.contains("javaHashCode")) {
            out.append("""

                    /// String.hashCode of Java (the same numbers as the Android app).
                    int javaHashCode(String text) {
                      var hash = 0;
                      for (final unit in text.codeUnits) {
                        hash = (31 * hash + unit) & 0xFFFFFFFF;
                      }
                      return hash >= 0x80000000 ? hash - 0x100000000 : hash;
                    }
                    """);
        }
        if (helpers.contains("swapInList")) {
            out.append("""

                    /// Sketchware's "swap" list block.
                    void swapInList(List list, int a, int b) {
                      final item = list[a];
                      list[a] = list[b];
                      list[b] = item;
                    }
                    """);
        }
        if (helpers.contains("notification")) {
            out.append("""

                    /// Sketchware's Notification blocks: the notifications are shown by the Android runner
                    /// (MainActivity, written by sketchware/configure_android.sh).
                    const notificationChannel = MethodChannel('sketchware/notification');

                    Future<void> showNotification(int id, String title, String text) async {
                      try {
                        await notificationChannel.invokeMethod('show', {'id': id, 'title': title, 'text': text});
                      } catch (error) {
                        debugPrint('notification: $error');
                      }
                    }

                    Future<void> cancelNotification(int? id) async {
                      try {
                        await notificationChannel.invokeMethod(id == null ? 'cancelAll' : 'cancel', {'id': id ?? 0});
                      } catch (error) {
                        debugPrint('notification: $error');
                      }
                    }
                    """);
        }
        if (helpers.contains("progressDialog")) {
            out.append("""

                    /// Sketchware's ProgressDialog: a spinner or a horizontal progress bar with a title and a message.
                    class SketchProgressDialog extends ChangeNotifier {
                      String _title = '';
                      String _message = '';
                      int _max = 100;
                      int _progress = 0;
                      bool _horizontal = false;
                      bool cancelable = true;
                      bool canceledOnTouchOutside = true;
                      NavigatorState? _navigator;
                      Route<void>? _route;

                      set title(String value) => _update(() => _title = value);

                      set message(String value) => _update(() => _message = value);

                      set max(int value) => _update(() => _max = value);

                      set progress(int value) => _update(() => _progress = value);

                      set horizontal(bool value) => _update(() => _horizontal = value);

                      bool get isShowing => _route != null;

                      void _update(VoidCallback change) {
                        change();
                        notifyListeners();
                      }

                      void show(BuildContext context) {
                        if (_route != null) return;
                        final navigator = Navigator.of(context);
                        final route = DialogRoute<void>(
                          context: context,
                          barrierDismissible: cancelable && canceledOnTouchOutside,
                          builder: (dialogContext) => PopScope(
                            canPop: cancelable,
                            child: ListenableBuilder(listenable: this, builder: (context, child) => _build()),
                          ),
                        );
                        _navigator = navigator;
                        _route = route;
                        navigator.push(route).whenComplete(() {
                          if (identical(_route, route)) _route = null;
                        });
                      }

                      void dismiss() {
                        final route = _route;
                        _route = null;
                        if (route != null && route.isActive) _navigator?.removeRoute(route);
                      }

                      Widget _build() {
                        final fraction = _max > 0 ? (_progress / _max).clamp(0.0, 1.0) : 0.0;
                        return AlertDialog(
                          title: _title.isEmpty ? null : Text(_title),
                          content: _horizontal
                              ? Column(
                                  mainAxisSize: MainAxisSize.min,
                                  crossAxisAlignment: CrossAxisAlignment.stretch,
                                  children: [
                                    if (_message.isNotEmpty)
                                      Padding(padding: const EdgeInsets.only(bottom: 16), child: Text(_message)),
                                    LinearProgressIndicator(value: fraction),
                                    const SizedBox(height: 8),
                                    Row(
                                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                                      children: [Text('${(fraction * 100).round()}%'), Text('$_progress/$_max')],
                                    ),
                                  ],
                                )
                              : Row(
                                  children: [
                                    const CircularProgressIndicator(),
                                    const SizedBox(width: 24),
                                    Expanded(child: Text(_message)),
                                  ],
                                ),
                        );
                      }
                    }
                    """);
        }
        out.append(firebaseAdMobHelpers());
        if (usesPlaceholder) {
            out.append("""

                    /// Shown for Android widgets that have no Flutter equivalent yet (AdView, MapView, ...).
                    class SketchPlaceholder extends StatelessWidget {
                      const SketchPlaceholder(this.name, {super.key});

                      final String name;

                      @override
                      Widget build(BuildContext context) {
                        return Container(
                          padding: const EdgeInsets.all(8),
                          decoration: BoxDecoration(
                            border: Border.all(color: Colors.grey),
                            borderRadius: BorderRadius.circular(4),
                          ),
                          child: Text(name, style: const TextStyle(color: Colors.grey)),
                        );
                      }
                    }
                    """);
        }
        return out.toString();
    }

    /** @return {@code pubspec.yaml}; call after {@link #mainDart()} (dependencies depend on the widgets used) */
    public String pubspec() {
        StringBuilder out = new StringBuilder();
        out.append("# Generated by Sketchware Arena\n")
                .append("name: ").append(packageName(project.packageName)).append('\n')
                .append("description: ").append(yaml(project.appName + " - made with Sketchware Arena")).append('\n')
                .append("publish_to: 'none'\n")
                .append("version: ").append(version(project.versionName, project.versionCode)).append("\n\n")
                .append("environment:\n")
                .append("  sdk: '>=3.9.0 <4.0.0'\n\n")
                .append("dependencies:\n")
                .append("  flutter:\n")
                .append("    sdk: flutter\n")
                .append("  cupertino_icons: ^1.0.8\n");
        Set<String> dependencies = new HashSet<>(Arrays.asList("flutter", "cupertino_icons"));
        int depsStart = out.length();
        if (helpers.contains("prefs")) out.append("  shared_preferences: ^2.3.3\n");
        if (usesWebView) out.append("  webview_flutter: ^4.10.0\n");
        if (helpers.contains("audio")) out.append("  audioplayers: ^6.5.0\n");
        if (helpers.contains("tts")) out.append("  flutter_tts: ^4.2.0\n");
        if (helpers.contains("requestNetwork")) out.append("  http: ^1.4.0\n");
        if (helpers.contains("filePicker")) out.append("  file_picker: ^13.0.0\n");
        if (helpers.contains("imagePicker")) out.append("  image_picker: ^1.1.2\n");
        if (helpers.contains("speech")) out.append("  speech_to_text: ^7.0.0\n");
        if (helpers.contains("sensors")) out.append("  sensors_plus: ^7.0.0\n");
        if (helpers.contains("location")) out.append("  geolocator: ^14.0.0\n");
        if (helpers.contains("urlLauncher")) out.append("  url_launcher: ^6.3.0\n");
        if (helpers.contains("bitmap")) out.append("  image: ^4.5.0\n");
        if (helpers.contains("video")) out.append("  video_player: ^2.10.0\n");
        if (usesFirebase()) out.append("  firebase_core: '>=3.0.0 <7.0.0'\n");
        if (helpers.contains("firebaseDatabase")) out.append("  firebase_database: '>=11.0.0 <15.0.0'\n");
        if (helpers.contains("firebaseAuth")) out.append("  firebase_auth: '>=5.0.0 <9.0.0'\n");
        if (helpers.contains("firebaseStorage")) out.append("  firebase_storage: '>=12.0.0 <16.0.0'\n");
        if (usesAdMob()) out.append("  google_mobile_ads: '>=5.0.0 <11.0.0'\n");
        for (String line : out.substring(depsStart).split("\n")) {
            int colon = line.indexOf(':');
            if (colon > 0) dependencies.add(line.substring(0, colon).trim());
        }
        /* Library page: pub.dev packages */
        for (String[] pkg : project.pubPackages) {
            if (!dependencies.add(pkg[0])) continue;
            String version = pkg[1].isEmpty() ? "any" : pkg[1];
            if (!version.matches("[\\^~]?[0-9][\\w.+-]*|any")) version = yaml(version);
            out.append("  ").append(pkg[0]).append(": ").append(version).append('\n');
        }
        out.append("\ndev_dependencies:\n")
                .append("  flutter_test:\n")
                .append("    sdk: flutter\n\n")
                .append("flutter:\n")
                .append("  uses-material-design: true\n");
        boolean sounds = !usedSounds().isEmpty();
        Set<String> assetEntries = new LinkedHashSet<>();
        if (!project.images.isEmpty()) assetEntries.add("assets/images/");
        if (sounds) assetEntries.add("assets/sounds/");
        assetEntries.addAll(project.assetDirs);
        if (!assetEntries.isEmpty()) {
            out.append("  assets:\n");
            for (String entry : assetEntries) out.append("    - ").append(yaml(entry)).append('\n');
        }
        List<String> fonts = new ArrayList<>();
        for (String font : usedFonts) {
            if (project.fonts.containsKey(font)) fonts.add(font);
        }
        Collections.sort(fonts);
        if (!fonts.isEmpty()) {
            out.append("  fonts:\n");
            for (String font : fonts) {
                out.append("    - family: ").append(font).append('\n')
                        .append("      fonts:\n")
                        .append("        - asset: assets/fonts/").append(project.fonts.get(font)).append('\n');
            }
        }
        return out.toString();
    }

    /** Sounds (resource names) played by MediaPlayer blocks (assets/sounds must contain them). */
    public Set<String> usedSounds() {
        Set<String> out = new HashSet<>();
        for (String sound : usedSounds) if (project.sounds.containsKey(sound)) out.add(sound);
        return out;
    }

    /** Fonts used by the generated code (assets/fonts must contain them). */
    public Set<String> usedFonts() {
        return usedFonts;
    }

    /**
     * Shell script that adds and configures the Android runner ({@code flutter create}) of the generated
     * project: application id and label. {@code --no-ndk} removes the NDK requirement (ARM hosts).
     */
    public String configureAndroidScript() {
        String pkg = project.packageName == null || project.packageName.isEmpty() ? "com.my.newproject" : project.packageName;
        int dot = pkg.lastIndexOf('.');
        String org = dot > 0 ? pkg.substring(0, dot) : "com.sketchware";
        String label = project.appName == null || project.appName.isEmpty() ? "App" : project.appName;
        String xmlLabel = label.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        String script = "#!/bin/bash\n"
                + "# Generated by Sketchware Arena: adds/configures the Android runner of this Flutter project.\n"
                + "# Usage: bash sketchware/configure_android.sh [--no-ndk]   (run in the project folder)\n"
                + "set -e\n"
                + "ORG=" + shell(org) + "\n"
                + "NAME=" + shell(packageName(pkg)) + "\n"
                + "PKG=" + shell(pkg) + "\n"
                + "LABEL=" + shell(xmlLabel) + "\n"
                + """
                if [ ! -f android/app/src/main/AndroidManifest.xml ]; then
                  echo "Creating the Android runner (flutter create)"
                  flutter create --org "$ORG" --project-name "$NAME" --platforms android --no-pub .
                  rm -f test/widget_test.dart
                fi
                G=android/app/build.gradle.kts
                [ -f "$G" ] || G=android/app/build.gradle
                sed -i -E "s#(applicationId[[:space:]]*=?[[:space:]]*)\\"[^\\"]*\\"#\\1\\"$PKG\\"#" "$G"
                if [ "$1" = "--no-ndk" ]; then
                  # The NDK isn't available for ARM Linux hosts: debug builds don't need it
                  sed -i -E '/ndkVersion/d' "$G"
                fi
                LABEL_SED=$(printf '%s' "$LABEL" | sed -e 's/[\\\\&#]/\\\\&/g')
                sed -i -E "s#android:label=\\"[^\\"]*\\"#android:label=\\"$LABEL_SED\\"#" android/app/src/main/AndroidManifest.xml
                echo "Android runner: $PKG"
                """;
        return script + manifestScript();
    }

    /**
     * Part of configure_android.sh for the Design drawer pages: permissions of the Permissions page, the
     * attributes / app components of the AndroidManifest page and the files of the Resource page.
     */
    private String drawerManifestScript(Set<String> needs) {
        for (String permission : project.extraPermissions) {
            needs.add(permission.contains(".") ? permission : "android.permission." + permission);
        }
        boolean attrs = !project.applicationAttrs.isEmpty() || !project.activityAttrs.isEmpty();
        StringBuilder sb = new StringBuilder();
        if (!attrs && project.appComponentsXml == null && !project.androidResources) {
            /* components added by an earlier build are removed */
            return "\nM=android/app/src/main/AndroidManifest.xml\n"
                    + "sed -i '/<!-- sketchware:app-components -->/,/<!-- \\/sketchware:app-components -->/d' \"$M\"\n";
        }
        sb.append("""
                # Design drawer of the Sketchware project: AndroidManifest page (attributes, app components) and Resource page
                M=android/app/src/main/AndroidManifest.xml
                set_attr() {
                  v=$(printf '%s' "$3" | sed -e 's/[\\\\&#]/\\\\&/g')
                  if sed -n "/<$1\\([[:space:]>]\\|$\\)/,/>/p" "$M" | grep -q "$2=\\""; then
                    sed -i "/<$1\\([[:space:]>]\\|$\\)/,/>/s#$2=\\"[^\\"]*\\"#$2=\\"$v\\"#" "$M"
                  else
                    sed -i "0,/<$1\\([[:space:]>]\\|$\\)/s#<$1\\([[:space:]>]\\|$\\)#<$1 $2=\\"$v\\"\\1#" "$M"
                  fi
                }
                """);
        for (String[] a : project.applicationAttrs) {
            sb.append("set_attr application ").append(a[0]).append(' ').append(shell(a[1])).append('\n');
        }
        for (String[] a : project.activityAttrs) {
            sb.append("set_attr activity ").append(a[0]).append(' ').append(shell(a[1])).append('\n');
        }
        sb.append("""
                sed -i '/<!-- sketchware:app-components -->/,/<!-- \\/sketchware:app-components -->/d' "$M"
                if [ -f sketchware/app_components.xml ]; then
                  awk 'FNR == NR { c = c $0 "\\n"; next } /<\\/application>/ && !d { printf "%s", c; d = 1 } { print }' \\
                    sketchware/app_components.xml "$M" > "$M.tmp" && mv "$M.tmp" "$M"
                fi
                if [ -d sketchware/res ]; then
                  cp -r sketchware/res/. android/app/src/main/res/
                  echo "Copied the project's resources to android/app/src/main/res"
                fi
                """);
        return sb.toString();
    }

    /** Part of configure_android.sh: permissions / queries of the plugins and the notification runner. */
    private String manifestScript() {
        Set<String> needs = new LinkedHashSet<>(androidPermissions);
        if (usesWebView || helpers.contains("requestNetwork")) needs.add("android.permission.INTERNET");
        if (usesFirebase() || usesAdMob()) needs.add("android.permission.INTERNET");
        String extras = drawerManifestScript(needs) + firebaseAdMobScript();
        if (needs.isEmpty()) return extras;
        StringBuilder sb = new StringBuilder("\n# Permissions and plugin settings of the components used by the app\n")
                .append("M=android/app/src/main/AndroidManifest.xml\n")
                .append("add_permission() {\n")
                .append("  grep -q \"android:name=\\\"$1\\\"\" \"$M\" || sed -i \"0,/<application/s//<uses-permission android:name=\\\"$1\\\" \\/>\\n    &/\" \"$M\"\n")
                .append("}\n");
        for (String need : needs) {
            if (need.matches("[A-Za-z_]\\w*(\\.\\w+)+")) sb.append("add_permission ").append(need).append('\n');
        }
        List<String[]> queries = new ArrayList<>();
        if (needs.contains("queries:android.speech.RecognitionService")) {
            queries.add(new String[]{"android.speech.RecognitionService",
                    "<intent>\\n            <action android:name=\"android.speech.RecognitionService\" \\/>\\n        <\\/intent>"});
        }
        if (needs.contains("queries:url")) {
            queries.add(new String[]{"android:scheme=\"https\"",
                    "<intent>\\n            <action android:name=\"android.intent.action.VIEW\" \\/>\\n            <data android:scheme=\"https\" \\/>\\n        <\\/intent>"});
        }
        for (String[] query : queries) {
            String intent = query[1];
            sb.append("if ! grep -q '").append(query[0]).append("' \"$M\"; then\n")
                    .append("  if grep -q '<queries>' \"$M\"; then\n")
                    .append("    sed -i '0,/<queries>/s//<queries>\\n        ").append(intent).append("/' \"$M\"\n")
                    .append("  else\n")
                    .append("    sed -i 's/<\\/manifest>/    <queries>\\n        ").append(intent)
                    .append("\\n    <\\/queries>\\n<\\/manifest>/' \"$M\"\n")
                    .append("  fi\n")
                    .append("fi\n");
        }
        if (needs.contains("notification-runner")) {
            sb.append("""
                    # Notification blocks: MainActivity shows the notifications (MethodChannel "sketchware/notification")
                    MAIN=$(find android/app/src/main -name MainActivity.kt | head -1)
                    if [ -n "$MAIN" ] && ! grep -q 'sketchware/notification' "$MAIN"; then
                      MAIN_PKG=$(sed -n 's/^package //p' "$MAIN" | head -1)
                      echo "package $MAIN_PKG" > "$MAIN"
                      cat >> "$MAIN" <<'KOTLIN'

                    import android.Manifest
                    import android.app.Notification
                    import android.app.NotificationChannel
                    import android.app.NotificationManager
                    import android.app.PendingIntent
                    import android.content.Context
                    import android.content.Intent
                    import android.content.pm.PackageManager
                    import android.os.Build
                    import io.flutter.embedding.android.FlutterActivity
                    import io.flutter.embedding.engine.FlutterEngine
                    import io.flutter.plugin.common.MethodChannel

                    class MainActivity : FlutterActivity() {
                        override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
                            super.configureFlutterEngine(flutterEngine)
                            MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "sketchware/notification").setMethodCallHandler { call, result ->
                                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                                when (call.method) {
                                    "show" -> {
                                        if (Build.VERSION.SDK_INT >= 33 &&
                                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
                                            result.success(false)
                                        } else {
                                            if (Build.VERSION.SDK_INT >= 26) {
                                                manager.createNotificationChannel(
                                                    NotificationChannel("sketchware_default", "Notifications", NotificationManager.IMPORTANCE_DEFAULT))
                                            }
                                            val builder = if (Build.VERSION.SDK_INT >= 26) {
                                                Notification.Builder(this, "sketchware_default")
                                            } else {
                                                @Suppress("DEPRECATION")
                                                Notification.Builder(this)
                                            }
                                            val text = call.argument<String>("text") ?: ""
                                            val open = PendingIntent.getActivity(this, 0,
                                                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                                            builder.setSmallIcon(applicationInfo.icon)
                                                .setContentTitle(call.argument<String>("title") ?: "")
                                                .setContentText(text)
                                                .setStyle(Notification.BigTextStyle().bigText(text))
                                                .setContentIntent(open)
                                                .setAutoCancel(true)
                                            manager.notify(call.argument<Int>("id") ?: 0, builder.build())
                                            result.success(true)
                                        }
                                    }
                                    "cancel" -> {
                                        manager.cancel(call.argument<Int>("id") ?: 0)
                                        result.success(null)
                                    }
                                    "cancelAll" -> {
                                        manager.cancelAll()
                                        result.success(null)
                                    }
                                    else -> result.notImplemented()
                                }
                            }
                        }
                    }
                    KOTLIN
                      echo "MainActivity: notification blocks"
                    fi
                    """);
        }
        return sb.append(extras).toString();
    }

    // ------------------------------------------------------------------ screens

    private String screenClass(Screen s) {
        screen = s;
        fields = new LinkedHashMap<>();
        disposals = new ArrayList<>();
        inits = new ArrayList<>();
        methods = new LinkedHashMap<>();
        generateLogic(s);

        index(s.views);
        String body = rootColumn(rootsOf(s.views));
        String drawer = null;
        if (s.drawerViews != null) {
            index(s.drawerViews);
            drawer = call("Drawer", "child: " + call("SafeArea", "child: " + call("SingleChildScrollView",
                    "child: " + flex(true, rootsOf(s.drawerViews), 0, new Ctx(1, true, false), false))));
        }
        String fab = null;
        if (s.fab != null) {
            ViewBean f = s.fab;
            String icon = imageWidget(f.image == null ? null : f.image.resName, null, false);
            if (icon == null) icon = "Icon(Icons.add)";
            /* fabIcon / fabSize / fabVisibility blocks */
            if (screenScope.has("fabIcon", FAB_ID)) icon = "sketchFabIcon.isEmpty ? " + icon + " : Image.asset(sketchFabIcon)";
            fab = call("FloatingActionButton",
                    screenScope.has("fabMini", FAB_ID) ? "mini: sketchFabMini" : null,
                    "onPressed: " + clickHandler(f.id, true),
                    "backgroundColor: " + color(isSet(f.layout.backgroundColor) ? f.layout.backgroundColor : project.colorAccent),
                    "foregroundColor: Colors.white",
                    "child: " + icon);
            if (screenScope.has("fabVisible", FAB_ID)) fab = "sketchFabVisible ? " + fab + " : null";
        }

        List<String> scaffold = new ArrayList<>();
        if (usesScaffoldKey) scaffold.add("key: scaffoldKey");
        if (s.toolbar && !s.fullscreen) {
            scaffold.add("appBar: " + call("AppBar",
                    "title: Text(" + (dynTitle ? "screenTitle" : str(s.title)) + ")",
                    "backgroundColor: " + color(project.colorPrimary),
                    "foregroundColor: Colors.white"));
        }
        if (drawer != null) scaffold.add("drawer: " + drawer);
        scaffold.add("body: " + call("SafeArea", "child: " + body));
        if (fab != null) scaffold.add("floatingActionButton: " + fab);

        StringBuilder out = new StringBuilder();
        out.append("/// ").append(s.fileName).append(".xml (").append(activityName(s.fileName)).append(")\n");
        out.append("class ").append(s.className).append(" extends StatefulWidget {\n")
                .append("  const ").append(s.className).append("({super.key});\n\n")
                .append("  @override\n")
                .append("  State<").append(s.className).append("> createState() => _").append(s.className).append("State();\n")
                .append("}\n\n");
        out.append("class _").append(s.className).append("State extends State<").append(s.className).append(">")
                .append(usesTicker ? " with TickerProviderStateMixin" : "").append(" {\n");
        for (String field : fields.values()) {
            out.append("  ").append(field).append('\n');
        }
        if (!fields.isEmpty()) out.append('\n');
        if (initializeLogic != null || !inits.isEmpty()) {
            out.append("  @override\n  void initState() {\n")
                    .append("    super.initState();\n");
            for (String init : inits) out.append(indent(init, "    ")).append('\n');
            if (initializeLogic != null) {
                out.append("    // after the first frame: the blocks can use the context (SnackBar, Navigator, ...)\n")
                        .append("    WidgetsBinding.instance.addPostFrameCallback((_) => initializeLogic());\n");
            }
            out.append("  }\n\n");
        }
        if (!disposals.isEmpty() || onDestroy != null) {
            out.append("  @override\n  void dispose() {\n");
            if (onDestroy != null) out.append(indent(onDestroy, "    ")).append('\n');
            for (String d : disposals) out.append("    ").append(d).append('\n');
            out.append("    super.dispose();\n  }\n\n");
        }
        String root = call("Scaffold", scaffold.toArray(new String[0]));
        if (hasBackPressed) {
            root = call("PopScope",
                    "canPop: false",
                    "onPopInvokedWithResult: (didPop, result) {\n  if (!didPop) {\n    onBackPressed();\n  }\n}",
                    "child: " + root);
        }
        out.append("  @override\n")
                .append("  Widget build(BuildContext context) {\n")
                .append("    return ").append(indentRest(root, "    ")).append(";\n")
                .append("  }\n");
        for (String method : methods.values()) {
            out.append('\n').append(indent(method, "  ")).append('\n');
        }
        out.append("}\n");
        return out.toString();
    }

    // ------------------------------------------------------------------ logic (events & blocks)

    /**
     * Where blocks keep the dynamic properties of widgets: the State of a screen (fields) or the item of a
     * ListView (local variables of its item builder, set by the onBindCustomView blocks).
     */
    private static final class Scope {
        final boolean item;
        final Map<String, ViewBean> views;
        final LinkedHashMap<String, String> decls;
        /** kind ("text", "visible", "bg", ...) → ids of the views whose property is dynamic */
        final Map<String, Set<String>> dynamic = new HashMap<>();

        Scope(boolean item, Map<String, ViewBean> views, LinkedHashMap<String, String> decls) {
            this.item = item;
            this.views = views;
            this.decls = decls;
        }

        boolean has(String kind, String id) {
            Set<String> ids = dynamic.get(kind);
            return ids != null && ids.contains(id);
        }
    }

    /** The property {@code kind} of view {@code id} is changed by blocks (in the scope of ctx). */
    private boolean dyn(Ctx ctx, String kind, String id) {
        Scope scope = ctx.item ? itemScope : screenScope;
        return scope != null && scope.has(kind, id);
    }

    /** Declares a dynamic property in the scope of the blocks being converted. */
    private String dynamic(ViewBean v, String kind, String suffix, String type, String initial) {
        String name = ident(v.id) + suffix;
        logicScope.decls.putIfAbsent(name, type + " " + name + ("null".equals(initial) ? "" : " = " + initial) + ";");
        logicScope.dynamic.computeIfAbsent(kind, k -> new HashSet<>()).add(v.id);
        return name;
    }

    /** A field of the screen (or a local variable of the ListView item) with this name exists. */
    boolean isDeclared(String name) {
        return fields.containsKey(name) || logicScope.decls.containsKey(name);
    }

    boolean inItem() {
        return logicScope.item;
    }

    /** Converts variables, More Blocks and events of a screen; runs before its widgets are generated. */
    private void generateLogic(Screen s) {
        Map<String, ViewBean> logicViews = new HashMap<>();
        for (ViewBean v : s.views) if (v != null && v.id != null) logicViews.put(v.id, v);
        if (s.drawerViews != null) {
            for (ViewBean v : s.drawerViews) if (v != null && v.id != null) logicViews.putIfAbsent(v.id, v);
        }
        if (s.fab != null && s.fab.id != null) logicViews.putIfAbsent(s.fab.id, s.fab);
        screenScope = new Scope(false, logicViews, fields);
        logicScope = screenScope;
        launchIntents.clear();
        for (List<BlockBean> list : s.blocks.values()) {
            if (list == null) continue;
            for (BlockBean b : list) {
                if (b != null && ("intentSetData".equals(b.opCode) || "intentSetAction".equals(b.opCode))
                        && b.parameters != null && !b.parameters.isEmpty() && b.parameters.get(0) != null) {
                    launchIntents.add(ident(b.parameters.get(0).trim().isEmpty() ? "intent" : b.parameters.get(0).trim()));
                    useHelper("urlLauncher");
                }
            }
        }
        itemScope = null;
        wired.clear();
        bindBlocks.clear();
        dynTitle = false;
        usesScaffoldKey = false;
        initializeLogic = null;
        onDestroy = null;
        hasBackPressed = false;
        usesTicker = false;
        animatorTargets.clear();
        animatorProperties.clear();

        for (Variable variable : s.variables) {
            String raw = variable.name == null ? "" : variable.name.trim();
            if (raw.isEmpty()) continue;
            switch (variable.type) {
                case 0 -> field(ident(raw), "bool " + ident(raw) + " = false;");
                case 1 -> field(ident(raw), "num " + ident(raw) + " = 0;");
                case 2 -> field(ident(raw), "String " + ident(raw) + " = '';");
                case 3 -> field(ident(raw), "Map<String, dynamic> " + ident(raw) + " = {};");
                case 5, 6 -> {
                    /* custom variable ("Type name" or a Java declaration): its type is kept as a comment */
                    Matcher m = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*(=.*)?;?\\s*$").matcher(raw);
                    if (m.find()) {
                        String name = ident(m.group(1));
                        field(name, "dynamic " + name + "; // " + raw.replace("\n", " "));
                    }
                }
                default -> {
                }
            }
        }
        for (Variable list : s.lists) {
            String raw = list.name == null ? "" : list.name.trim();
            if (raw.isEmpty()) continue;
            String type = switch (list.type) {
                case 1 -> "List<num>";
                case 2 -> "List<String>";
                case 3 -> "List<Map<String, dynamic>>";
                default -> "List<dynamic>";
            };
            field(ident(raw), type + " " + ident(raw) + " = [];");
        }

        /* which events have a Flutter equivalent (the widgets are generated after this) */
        List<Event> events = new ArrayList<>(s.events);
        componentEvents.clear();
        for (Event e : events) {
            if ((e.type == Event.VIEW || e.type == Event.DRAWER_VIEW) && eventSuffix(e.eventName) != null) {
                wired.add(viewIdOf(e.targetId) + ":" + e.eventName);
            }
            if ((e.type == Event.COMPONENT || e.type == Event.VIEW) && componentEventParams(e.targetId, e.eventName) != null) {
                componentEvents.add(e.targetId + ":" + e.eventName);
            }
        }
        /* Sketchware listens to the child events of a Firebase component from onCreate */
        for (Component c : s.components) {
            if (c.type != Component.FIREBASE || c.name == null) continue;
            String n = c.name.trim();
            if (componentEvents.contains(n + ":onChildAdded") || componentEvents.contains(n + ":onChildChanged")
                    || componentEvents.contains(n + ":onChildRemoved") || componentEvents.contains(n + ":onCancelled")) {
                inits.add(firebaseVar(n) + "StartListen();");
            }
        }
        for (Event e : events) {
            List<BlockBean> blocks = s.blocks.get(e.key());
            if (blocks == null && e.type == Event.DRAWER_VIEW && !e.targetId.startsWith("_drawer_")) {
                blocks = s.blocks.get("_drawer_" + e.key());
            }
            boolean bind = "onBindCustomView".equals(e.eventName);
            String code = bind ? "" : blocks(blocks);
            if (bind) {
                ViewBean list = screenScope.views.get(viewIdOf(e.targetId));
                if (!(list != null && list.customView != null && project.customViews.containsKey(list.customView))) {
                    code = blocks(blocks);
                }
            }
            if (e.type == Event.ACTIVITY) {
                switch (e.eventName) {
                    case "initializeLogic" -> initializeLogic = code;
                    case "onBackPressed" -> {
                        hasBackPressed = true;
                        methods.put("onBackPressed", "/// onBackPressed: the system back button / gesture\n"
                                + "void onBackPressed() {\n"
                                + (code.isEmpty() ? "  " + finishMethod() + "();\n" : stateBody(code))
                                + "}");
                    }
                    case "onDestroy" -> onDestroy = code.isEmpty() ? null : code;
                    default -> unsupportedEvent(e, code);
                }
                continue;
            }
            if ("onBindCustomView".equals(e.eventName) && e.type == Event.VIEW && blocks != null && !blocks.isEmpty()) {
                ViewBean list = screenScope.views.get(viewIdOf(e.targetId));
                if (list != null && (list.type == LISTVIEW || list.type == GRIDVIEW || list.type == RECYCLERVIEW
                        || list.type == VIEWPAGER) && list.customView != null && project.customViews.containsKey(list.customView)) {
                    /* converted with the item (its views are in the custom view) */
                    bindBlocks.put(list.id, blocks);
                    continue;
                }
            }
            if ((e.type == Event.COMPONENT || e.type == Event.VIEW) && componentEvents.contains(e.targetId + ":" + e.eventName)) {
                componentEvent(e, code);
                continue;
            }
            String suffix = eventSuffix(e.eventName);
            if ((e.type != Event.VIEW && e.type != Event.DRAWER_VIEW) || suffix == null) {
                unsupportedEvent(e, code);
                continue;
            }
            String viewId = viewIdOf(e.targetId);
            String name = eventMethodName(viewId, suffix);
            String params = switch (e.eventName) {
                case "onCheckedChange" -> "bool isChecked";
                case "onTextChanged" -> "String charSeq";
                case "onProgressChanged" -> "double progressValue";
                case "onItemSelected", "onItemClicked" -> "int position";
                default -> "";
            };
            methods.put(name, "/// " + viewId + " " + e.eventName + "\n"
                    + "void " + name + "(" + params + ") {\n"
                    + (code.isEmpty() ? "  // Called on " + e.eventName + " of " + viewId + ".\n" : stateBody(code))
                    + "}");
        }
        /* onCreate is always generated when there are blocks */
        if (initializeLogic == null) {
            String code = blocks(s.blocks.get("onCreate_initializeLogic"));
            if (!code.isEmpty()) initializeLogic = code;
        }
        if (initializeLogic != null && initializeLogic.isEmpty()) initializeLogic = null;
        if (initializeLogic != null) {
            LinkedHashMap<String, String> ordered = new LinkedHashMap<>();
            ordered.put("initializeLogic", "/// onCreate (initializeLogic)\n"
                    + "void initializeLogic() {\n"
                    + "  if (!mounted) return;\n"
                    + stateBody(initializeLogic)
                    + "}");
            ordered.putAll(methods);
            methods.clear();
            methods.putAll(ordered);
        }

        for (MoreBlock mb : s.moreBlocks) {
            moreBlock(mb, blocks(s.blocks.get(mb.blocksKey)));
        }
        finishAnimators();
    }

    private String blocks(List<BlockBean> blocks) {
        if (blocks == null || blocks.isEmpty()) return "";
        FlutterBlockGenerator g = new FlutterBlockGenerator(this, blocks);
        String code = g.generate();
        unsupportedBlocks += g.unsupported;
        return code;
    }

    private static String stateBody(String code) {
        return "  setState(() {\n" + indent(code, "    ") + "\n  });\n";
    }

    /**
     * Parameters of a component event that is converted (RequestNetwork, MediaPlayer, Date/TimePickerDialog),
     * or null. The names are those of the event's parameter blocks.
     */
    private String componentEventParams(String componentId, String eventName) {
        Component c = screen == null ? null : component(componentId);
        if (c == null && eventName != null && screen != null) {
            /* events of an AdView (banner) */
            ViewBean v = screenScope.views.get(componentId);
            if (v == null || v.type != ADVIEW) return null;
            return switch (eventName) {
                case "onBannerAdLoaded", "onBannerAdOpened", "onBannerAdClicked", "onBannerAdClosed" -> "";
                case "onBannerAdFailedToLoad" -> "int errorCode, String errorMessage";
                default -> null;
            };
        }
        if (c == null || eventName == null) return null;
        boolean fullScreenAd = c.type == Component.INTERSTITIAL_AD || c.type == Component.REWARDED_AD;
        return switch (eventName) {
            /* Firebase, FirebaseAuth, FirebaseStorage */
            case "onChildAdded", "onChildChanged", "onChildRemoved" ->
                    c.type == Component.FIREBASE ? "String childKey, Map<String, dynamic> childValue" : null;
            case "onCancelled" -> c.type == Component.FIREBASE ? "int errorCode, String errorMessage" : null;
            case "onCreateUserComplete", "onSignInUserComplete" ->
                    c.type == Component.FIREBASE_AUTH ? "bool success, String errorMessage" : null;
            case "onResetPasswordEmailSent" -> c.type == Component.FIREBASE_AUTH ? "bool success" : null;
            case "onUploadProgress", "onDownloadProgress" -> c.type == Component.FIREBASE_STORAGE ? "double progressValue" : null;
            case "onUploadSuccess" -> c.type == Component.FIREBASE_STORAGE ? "String downloadUrl" : null;
            case "onDownloadSuccess" -> c.type == Component.FIREBASE_STORAGE ? "num totalByteCount" : null;
            case "onDeleteSuccess" -> c.type == Component.FIREBASE_STORAGE ? "" : null;
            case "onFailure" -> c.type == Component.FIREBASE_STORAGE ? "String message" : null;
            /* AdMob InterstitialAd / RewardedVideoAd */
            case "onInterstitialAdLoaded" -> c.type == Component.INTERSTITIAL_AD ? "" : null;
            case "onInterstitialAdFailedToLoad" -> c.type == Component.INTERSTITIAL_AD ? "int errorCode, String errorMessage" : null;
            case "onRewardAdLoaded" -> c.type == Component.REWARDED_AD ? "" : null;
            case "onRewardAdFailedToLoad" -> c.type == Component.REWARDED_AD ? "int errorCode, String errorMessage" : null;
            case "onUserEarnedReward" -> c.type == Component.REWARDED_AD ? "num rewardAmount, String rewardType" : null;
            case "onAdShowedFullScreenContent", "onAdDismissedFullScreenContent" -> fullScreenAd ? "" : null;
            case "onAdFailedToShowFullScreenContent" -> fullScreenAd ? "int errorCode, String errorMessage" : null;
            case "onResponse" -> c.type == Component.REQUEST_NETWORK ? "String tag, String response, Map<String, dynamic> responseHeaders" : null;
            case "onErrorResponse" -> c.type == Component.REQUEST_NETWORK ? "String tag, String message" : null;
            case "onCompletion" -> c.type == Component.MEDIAPLAYER ? "" : null;
            case "onDateSet" -> c.type == Component.DATE_PICKER ? "int year, int month, int day" : null;
            case "onTimeSet" -> c.type == Component.TIME_PICKER ? "int hour, int minute" : null;
            case "onAnimationStart", "onAnimationEnd", "onAnimationCancel", "onAnimationRepeat" ->
                    c.type == Component.OBJECTANIMATOR ? "" : null;
            case "onSensorChanged" -> c.type == Component.GYROSCOPE ? "double x, double y, double z" : null;
            case "onAccuracyChanged" -> c.type == Component.GYROSCOPE ? "" : null;
            case "onPictureTaken" -> c.type == Component.CAMERA ? "String filePath" : null;
            case "onPictureTakenCancel" -> c.type == Component.CAMERA ? "" : null;
            case "onFilesPicked" -> c.type == Component.FILE_PICKER ? "List<String> filePath" : null;
            case "onFilesPickedCancel" -> c.type == Component.FILE_PICKER ? "" : null;
            case "onSpeechResult" -> c.type == Component.SPEECH_TO_TEXT ? "String result" : null;
            case "onSpeechError" -> c.type == Component.SPEECH_TO_TEXT ? "String errorMessage" : null;
            case "onLocationChanged" -> c.type == Component.LOCATION_MANAGER ? "double lat, double lng, double acc" : null;
            default -> null;
        };
    }

    private String componentEventMethod(String componentId, String eventName) {
        return "on" + capitalize(ident(componentId)) + capitalize(eventName.substring(2));
    }

    private void componentEvent(Event e, String code) {
        String name = componentEventMethod(e.targetId, e.eventName);
        methods.put(name, "/// " + e.targetId + " " + e.eventName + "\n"
                + "void " + name + "(" + componentEventParams(e.targetId, e.eventName) + ") {\n"
                + (code.isEmpty() ? "  // Called on " + e.eventName + " of " + e.targetId + ".\n" : stateBody(code))
                + "}");
    }

    /** Call of a component event method if the screen has that event, else null. */
    private String componentEventCall(String componentId, String eventName, String args) {
        if (!componentEvents.contains(componentId + ":" + eventName)) return null;
        return componentEventMethod(componentId, eventName) + "(" + args + ");";
    }

    /** An event that has no Flutter equivalent yet: its converted blocks are kept as a comment. */
    private void unsupportedEvent(Event e, String code) {
        StringBuilder sb = new StringBuilder("// TODO: the event \"").append(e.eventName).append("\" of ")
                .append(e.targetId).append(" isn't supported in Flutter yet.");
        if (!code.isEmpty()) sb.append(" Its blocks in Dart:\n").append(indent(code, "//   "));
        methods.put("// " + e.key(), sb.toString());
    }

    private void moreBlock(MoreBlock mb, String code) {
        String name = moreBlockMethod(mb.name);
        List<String> params = new ArrayList<>();
        String spec = mb.spec == null ? "" : mb.spec;
        for (String token : spec.split(" ")) {
            if (token.length() < 4 || token.charAt(0) != '%' || token.charAt(2) != '.') continue;
            String paramName = ident(token.substring(token.lastIndexOf('.') + 1));
            String type = switch (token.charAt(1)) {
                case 'b' -> "bool";
                case 'd' -> "num";
                case 's' -> "String";
                default -> {
                    String kind = token.substring(3, Math.max(3, token.lastIndexOf('.')));
                    yield switch (kind) {
                        case "varMap" -> "Map<String, dynamic>";
                        case "listInt" -> "List<num>";
                        case "listStr" -> "List<String>";
                        case "listMap" -> "List<Map<String, dynamic>>";
                        default -> "dynamic";
                    };
                }
            };
            params.add(type + " " + paramName);
        }
        String returnType = dartType(mb.returnType);
        StringBuilder sb = new StringBuilder("/// More Block: ").append(spec.replace("\n", " ")).append('\n')
                .append(returnType).append(' ').append(name).append('(').append(String.join(", ", params)).append(") {\n");
        if (!code.isEmpty()) sb.append(indent(code, "  ")).append('\n');
        String lastLine = code.substring(code.lastIndexOf('\n') + 1);
        if (!"void".equals(returnType) && !lastLine.startsWith("return ")) {
            sb.append("  return ").append(defaultValue(returnType)).append(";\n");
        }
        sb.append('}');
        methods.put(name, sb.toString());
    }

    private static String dartType(String javaType) {
        String t = javaType == null ? "void" : javaType.trim();
        if (t.isEmpty() || t.equals("void")) return "void";
        if (t.equals("String")) return "String";
        if (t.equals("double") || t.equals("int") || t.equals("long") || t.equals("float") || t.equals("Double")) return "num";
        if (t.equals("boolean") || t.equals("Boolean")) return "bool";
        if (t.startsWith("HashMap") || t.startsWith("Map")) return "Map<String, dynamic>";
        if (t.startsWith("ArrayList<String>")) return "List<String>";
        if (t.startsWith("ArrayList<Double>")) return "List<num>";
        if (t.startsWith("ArrayList<HashMap")) return "List<Map<String, dynamic>>";
        return "dynamic";
    }

    private static String defaultValue(String dartType) {
        return switch (dartType) {
            case "String" -> "''";
            case "num" -> "0";
            case "bool" -> "false";
            case "dynamic" -> "null";
            default -> dartType.startsWith("Map") ? "{}" : "[]";
        };
    }

    /** Method suffix of a widget event that is wired in Flutter, or null. */
    private static String eventSuffix(String eventName) {
        return switch (eventName == null ? "" : eventName) {
            case "onClick" -> "Click";
            case "onLongClick" -> "LongClick";
            case "onCheckedChange" -> "CheckedChange";
            case "onTextChanged" -> "TextChanged";
            case "onProgressChanged" -> "ProgressChanged";
            case "onStartTrackingTouch" -> "StartTrackingTouch";
            case "onStopTrackingTouch" -> "StopTrackingTouch";
            case "onItemSelected" -> "ItemSelected";
            case "onItemClicked" -> "ItemClicked";
            default -> null;
        };
    }

    private static String viewIdOf(String targetId) {
        if (targetId == null) return "";
        return targetId.startsWith("_drawer_") ? targetId.substring("_drawer_".length()) : targetId;
    }

    private String eventMethodName(String viewId, String suffix) {
        return "on" + capitalize(ident(viewId)) + suffix;
    }

    private boolean isWired(String viewId, String eventName) {
        if (!wired.contains(viewId + ":" + eventName)) return false;
        /* the event is only wired to views of the right type */
        ViewBean v = screenScope.views.get(viewId);
        if (v == null) return true;
        return switch (eventName) {
            case "onCheckedChange" -> isCheckable(v);
            case "onTextChanged" -> isTextInput(v);
            case "onProgressChanged", "onStartTrackingTouch", "onStopTrackingTouch" -> isSeekBar(v);
            case "onItemSelected" -> v.type == SPINNER;
            case "onItemClicked" -> v.type == LISTVIEW || v.type == GRIDVIEW || v.type == RECYCLERVIEW;
            default -> true;
        };
    }

    private boolean hasClick(String viewId) {
        return screen != null && (screen.clickEvents.contains(viewId) || wired.contains(viewId + ":onClick")
                || screenScope != null && screenScope.has("OnClick", viewId));
    }

    /** onLongPress of a view: its onLongClick event and/or the listener set by a "When view long clicked" block. */
    private String longPressHandler(ViewBean v, Ctx ctx) {
        if (screen == null || ctx.item) return null;
        boolean event = isWired(v.id, "onLongClick");
        boolean listener = screenScope != null && screenScope.has("OnLongClick", v.id);
        if (!event && !listener) return null;
        String method = eventMethodName(v.id, "LongClick");
        if (!listener) return method;
        return event ? "(() => (" + ident(v.id) + "OnLongClick ?? " + method + ")())" : "(() => " + ident(v.id) + "OnLongClick?.call())";
    }

    /** onChanged / onPressed of a widget, null while it is disabled. */
    private String enabledOr(ViewBean v, Ctx ctx, String handler) {
        if (dyn(ctx, "enabled", v.id)) return ident(v.id) + "Enabled ? " + handler + " : null";
        return v.enabled != 0 ? handler : "null";
    }

    /** Widgets whose enabled state is part of the widget itself. */
    private static boolean handlesEnabled(ViewBean v) {
        return switch (v.type) {
            case BUTTON, MATERIALBUTTON, SIGNINBUTTON, CHECKBOX, SWITCH, SEEKBAR, SPINNER, EDITTEXT, AUTOCOMPLETE,
                 MULTIAUTOCOMPLETE, SEARCHVIEW, OTP -> true;
            default -> false;
        };
    }

    private static boolean isButton(ViewBean v) {
        return v.type == BUTTON || v.type == MATERIALBUTTON || v.type == SIGNINBUTTON;
    }

    /** Text of a widget: its state field when blocks change it, else the text of the designer. */
    private String textOf(ViewBean v, String designText, Ctx ctx) {
        if (dyn(ctx, "text", v.id)) return ident(v.id) + "Text";
        return str(designText == null ? "" : designText);
    }

    static boolean isTextInput(ViewBean v) {
        return switch (v.type) {
            case EDITTEXT, AUTOCOMPLETE, MULTIAUTOCOMPLETE, SEARCHVIEW, OTP -> true;
            default -> false;
        };
    }

    static boolean isCheckable(ViewBean v) {
        return v.type == CHECKBOX || v.type == SWITCH;
    }

    static boolean isRadio(ViewBean v) {
        return v.type == RADIOBUTTON;
    }

    static boolean isSeekBar(ViewBean v) {
        return v.type == SEEKBAR;
    }

    /* ---- used by FlutterBlockGenerator */

    /** Number of blocks of the whole project that couldn't be converted (after {@link #mainDart()}). */
    public int unsupportedBlocks() {
        return unsupportedBlocks;
    }

    void useImport(String name) {
        imports.add(name);
    }

    void useHelper(String name) {
        helpers.add(name);
        if (name.equals("random") || name.equals("orientation")) imports.add("math");
        if (name.equals("fileUtil") || name.equals("sketchImage") || name.equals("bitmap") || name.equals("video")) imports.add("io");
        if (name.equals("bitmap")) {
            androidPermissions.add("android.permission.READ_EXTERNAL_STORAGE");
            androidPermissions.add("android.permission.WRITE_EXTERNAL_STORAGE");
        }
        if (name.equals("video")) androidPermissions.add("android.permission.INTERNET");
        if (name.equals("fileUtil")) {
            androidPermissions.add("android.permission.READ_EXTERNAL_STORAGE");
            androidPermissions.add("android.permission.WRITE_EXTERNAL_STORAGE");
        }
        if (name.equals("sketchImage")) androidPermissions.add("android.permission.INTERNET");
        if (name.equals("urlLauncher")) androidPermissions.add("queries:url");
    }

    /** A view of the screen selected in a block, or null. */
    ViewBean logicView(String id) {
        if (id == null || id.isEmpty() || id.charAt(0) == '@') return null;
        String key = id.trim();
        ViewBean v = logicScope.views.get(key);
        return v != null ? v : logicScope.views.get(viewIdOf(key));
    }

    String moreBlockMethod(String name) {
        return "_" + ident(name == null ? "" : name.trim());
    }

    /** State field with the text of a TextView/Button/CheckBox/..., or null if the view has no text. */
    String textField(ViewBean v) {
        switch (v.type) {
            case TEXTVIEW, BUTTON, MATERIALBUTTON, SIGNINBUTTON, CHECKBOX, SWITCH, RADIOBUTTON -> {
            }
            default -> {
                return null;
            }
        }
        String text = v.text == null || v.text.text == null ? "" : v.text.text;
        if (v.type == SIGNINBUTTON && text.isEmpty()) text = "Sign in with Google";
        return dynamic(v, "text", "Text", "String", str(text));
    }

    String hintField(ViewBean v) {
        return dynamic(v, "hint", "Hint", "String", str(v.text == null || v.text.hint == null ? "" : v.text.hint));
    }

    String enabledField(ViewBean v) {
        return dynamic(v, "enabled", "Enabled", "bool", String.valueOf(v.enabled != 0));
    }

    String visibilityField(ViewBean v) {
        return dynamic(v, "visible", "Visibility", "String", "'VISIBLE'");
    }

    /** The state field of the RadioGroup a RadioButton belongs to (declared when the group is generated). */
    String radioGroupField(ViewBean v) {
        Map<String, ViewBean> logicViews = logicScope.views;
        ViewBean parent = v.parent == null ? null : logicViews.get(v.parent);
        int guard = 0;
        while (parent != null && parent.type != RADIOGROUP && guard++ < 100) {
            parent = parent.parent == null ? null : logicViews.get(parent.parent);
        }
        return ident(parent != null ? parent.id : v.id) + "Value";
    }

    /** Checked state of a CheckBox/Switch in a ListView item (a local variable of the item). */
    String checkedField(ViewBean v) {
        return dynamic(v, "checked", "Checked", "bool", String.valueOf(v.checked == 1));
    }

    /** Progress of a SeekBar in a ListView item. */
    String progressField(ViewBean v) {
        double max = v.max > 0 ? v.max : 100;
        return dynamic(v, "progress", "Progress", "double", num(Math.max(0, Math.min(v.progress, max))));
    }

    /** Text of an EditText in a ListView item. */
    String itemInputTextField(ViewBean v) {
        return dynamic(v, "text", "Text", "String", str(v.text == null || v.text.text == null ? "" : v.text.text));
    }

    String seekBarMaxField(ViewBean v) {
        return dynamic(v, "max", "Max", "double", num(v.max > 0 ? v.max : 100));
    }

    String titleField() {
        dynTitle = true;
        field("screenTitle", "String screenTitle = " + str(screen.title == null ? "" : screen.title) + ";");
        return "screenTitle";
    }

    String scaffoldKey() {
        usesScaffoldKey = true;
        field("scaffoldKey", "final GlobalKey<ScaffoldState> scaffoldKey = GlobalKey<ScaffoldState>();");
        return "scaffoldKey";
    }

    /** Sketchware's "finish activity": closes the screen (the app on the first screen). */
    String finishMethod() {
        imports.add("services");
        methods.putIfAbsent("finishScreen", """
                /// Closes this screen (finish): the app when it is the first screen.
                void finishScreen() {
                  if (Navigator.canPop(context)) {
                    Navigator.pop(context);
                  } else {
                    SystemNavigator.pop();
                  }
                }""");
        return "finishScreen";
    }

    /** Reads an extra of the Intent that opened this screen (the route arguments). */
    String extraMethod() {
        methods.putIfAbsent("intentExtra", """
                /// An extra (Intent.putExtra) of the screen that opened this one.
                String intentExtra(String key) {
                  final arguments = ModalRoute.of(context)?.settings.arguments;
                  return arguments is Map ? (arguments[key] ?? '').toString() : '';
                }""");
        return "intentExtra";
    }

    /** State field of an Intent component: {@code Route} (the screen) or {@code Extras}. */
    String intentField(String intent, String part) {
        String name = ident(intent == null || intent.isEmpty() ? "intent" : intent.trim()) + part;
        field(name, part.equals("Route") ? "String " + name + " = '/';"
                : part.equals("Data") || part.equals("Action") ? "String " + name + " = '';"
                : "final Map<String, dynamic> " + name + " = {};");
        return name;
    }

    // ---- components

    private Component component(String name) {
        for (Component c : screen.components) {
            if (c.name != null && c.name.equals(name)) return c;
        }
        return null;
    }

    /** State field with the file name of a SharedPreferences (File) component. */
    String prefsFile(String name) {
        helpers.add("prefs");
        Component c = component(name);
        String file = c == null || c.param1 == null || c.param1.isEmpty() ? name : c.param1;
        String field = ident(name) + "File";
        field(field, "String " + field + " = " + str(file) + ";");
        return field;
    }

    /** State field of a Calendar component. */
    String calendarVar(String name) {
        String field = ident(name);
        field(field, "DateTime " + field + " = DateTime.now();");
        return field;
    }

    /** State field of a Timer component (cancelled in dispose). */
    String timerVar(String name) {
        imports.add("async");
        String field = ident(name);
        if (!fields.containsKey(field)) {
            field(field, "Timer? " + field + ";");
            disposals.add(field + "?.cancel();");
        }
        return field;
    }

    /** Fields + display method of a Dialog component; returns the prefix of its fields. */
    String dialogVar(String name) {
        String d = ident(name);
        field(d + "Title", "String " + d + "Title = '';");
        field(d + "Message", "String " + d + "Message = '';");
        for (String b : new String[]{"Ok", "Cancel", "Neutral"}) {
            field(d + b + "Text", "String? " + d + b + "Text;");
            field(d + b, "VoidCallback? " + d + b + ";");
        }
        field(d + "Context", "BuildContext? " + d + "Context;");
        String method = dialogDisplayMethod(name);
        if (!methods.containsKey(method)) {
            StringBuilder actions = new StringBuilder();
            for (String b : new String[]{"Neutral", "Cancel", "Ok"}) {
                actions.append("          if (").append(d).append(b).append("Text != null)\n")
                        .append("            TextButton(\n")
                        .append("              onPressed: () {\n")
                        .append("                Navigator.pop(dialogBuildContext);\n")
                        .append("                ").append(d).append(b).append("?.call();\n")
                        .append("              },\n")
                        .append("              child: Text(").append(d).append(b).append("Text!),\n")
                        .append("            ),\n");
            }
            methods.put(method, "/// Shows the dialog " + name + " (Dialog component).\n"
                    + "void " + method + "() {\n"
                    + "  showDialog<void>(\n"
                    + "    context: context,\n"
                    + "    builder: (dialogBuildContext) {\n"
                    + "      " + d + "Context = dialogBuildContext;\n"
                    + "      return AlertDialog(\n"
                    + "        title: " + d + "Title.isEmpty ? null : Text(" + d + "Title),\n"
                    + "        content: " + d + "Message.isEmpty ? null : Text(" + d + "Message),\n"
                    + "        actions: [\n"
                    + actions
                    + "        ],\n"
                    + "      );\n"
                    + "    },\n"
                    + "  ).then((_) => " + d + "Context = null);\n"
                    + "}");
        }
        return d;
    }

    String dialogDisplayMethod(String name) {
        return "display" + capitalize(ident(name));
    }

    /** A component of the screen of the given type, or null. */
    private boolean isComponent(String name, int type) {
        Component c = component(name == null ? "" : name.trim());
        return c != null && c.type == type;
    }

    /** The first component of a type (blocks like "DatePickerDialog show" don't select one). */
    private Component firstComponent(int type) {
        for (Component c : screen.components) if (c.type == type && c.name != null) return c;
        return null;
    }

    /** Fields + listeners of a MediaPlayer component (audioplayers); null if it isn't one. */
    String mediaPlayerVar(String name) {
        if (!isComponent(name, Component.MEDIAPLAYER)) return null;
        helpers.add("audio");
        String mp = ident(name.trim());
        if (!fields.containsKey(mp)) {
            field(mp, "final AudioPlayer " + mp + " = AudioPlayer();");
            field(mp + "Ready", "Future<void> " + mp + "Ready = Future.value();");
            field(mp + "Position", "Duration " + mp + "Position = Duration.zero;");
            field(mp + "Duration", "Duration " + mp + "Duration = Duration.zero;");
            inits.add(mp + ".setReleaseMode(ReleaseMode.stop);");
            inits.add(mp + ".onPositionChanged.listen((position) => " + mp + "Position = position);");
            inits.add(mp + ".onDurationChanged.listen((duration) => " + mp + "Duration = duration);");
            String completion = componentEventCall(name.trim(), "onCompletion", "");
            if (completion != null) {
                inits.add(mp + ".onPlayerComplete.listen((_) {\n  if (mounted) " + completion + "\n});");
            }
            disposals.add(mp + ".dispose();");
        }
        return mp;
    }

    /** Asset path (in assets/, for AssetSource) of a sound resource, or null if the project has no such sound. */
    String soundAsset(String resName) {
        if (resName == null) return null;
        String name = resName.trim();
        if (name.startsWith("'") && name.endsWith("'") && name.length() >= 2) name = name.substring(1, name.length() - 1);
        if (name.startsWith("R.raw.")) name = name.substring(6);
        String file = project.sounds.get(name);
        if (file == null) return null;
        usedSounds.add(name);
        return "sounds/" + file;
    }

    /** Fields of a TextToSpeech component (flutter_tts); null if it isn't one. */
    String ttsVar(String name) {
        if (!isComponent(name, Component.TEXT_TO_SPEECH)) return null;
        helpers.add("tts");
        String tts = ident(name.trim());
        if (!fields.containsKey(tts)) {
            field(tts, "final FlutterTts " + tts + " = FlutterTts();");
            field(tts + "Speaking", "bool " + tts + "Speaking = false;");
            inits.add(tts + ".setQueueMode(1); // QUEUE_ADD (Android)");
            inits.add(tts + ".setStartHandler(() => " + tts + "Speaking = true);");
            inits.add(tts + ".setCompletionHandler(() => " + tts + "Speaking = false);");
            inits.add(tts + ".setCancelHandler(() => " + tts + "Speaking = false);");
            inits.add(tts + ".setErrorHandler((message) => " + tts + "Speaking = false);");
            disposals.add(tts + ".stop();");
        }
        return tts;
    }

    /** Fields + send method of a RequestNetwork component (http); null if it isn't one. */
    String requestNetworkVar(String name) {
        if (!isComponent(name, Component.REQUEST_NETWORK)) return null;
        helpers.add("requestNetwork");
        imports.add("convert");
        String rn = ident(name.trim());
        if (!fields.containsKey(rn + "Headers")) {
            field(rn + "Headers", "Map<String, dynamic> " + rn + "Headers = {};");
            field(rn + "Params", "Map<String, dynamic> " + rn + "Params = {};");
            field(rn + "ParamsAsBody", "bool " + rn + "ParamsAsBody = false;");
            String onResponse = componentEventCall(name.trim(), "onResponse",
                    "tag, response.body, Map<String, dynamic>.from(response.headers)");
            String onError = componentEventCall(name.trim(), "onErrorResponse", "tag, error.toString()");
            methods.put(rn + "Start", "/// Sends a request (RequestNetwork " + name.trim() + "): the answer goes to its onResponse /"
                    + " onErrorResponse event.\n"
                    + "Future<void> " + rn + "Start(String method, String url, String tag) async {\n"
                    + "  try {\n"
                    + "    final response = await requestNetwork(method, url, " + rn + "Headers, " + rn + "Params, " + rn + "ParamsAsBody);\n"
                    + "    if (!mounted) return;\n"
                    + (onResponse != null ? "    " + onResponse + "\n" : "    debugPrint('" + rn + ": ${response.statusCode}');\n")
                    + "  } catch (error) {\n"
                    + "    if (!mounted) return;\n"
                    + (onError != null ? "    " + onError + "\n" : "    debugPrint('" + rn + ": $error');\n")
                    + "  }\n"
                    + "}");
        }
        return rn;
    }

    // ---- Firebase (firebase_core + firebase_database / firebase_auth / firebase_storage) and AdMob (google_mobile_ads)

    /** Firebase is used: the Firebase settings of the Library page, or a Firebase component the blocks use. */
    private boolean usesFirebase() {
        return project.firebase != null || helpers.contains("firebase");
    }

    /** AdMob is used: enabled in the Library page, or an AdView / ad component the blocks use. */
    private boolean usesAdMob() {
        return project.admobAppId != null || helpers.contains("admob");
    }

    private void useFirebase(String plugin) {
        helpers.add("firebase");
        helpers.add(plugin);
        androidPermissions.add("android.permission.INTERNET");
        androidPermissions.add("minSdk:23");
    }

    private void useAdMob(String unit) {
        helpers.add("admob");
        helpers.add("admobUnits");
        helpers.add(unit);
        androidPermissions.add("android.permission.INTERNET");
        androidPermissions.add("minSdk:23");
    }

    /** "if (!mounted) return;" + the call of an event, or a debugPrint when the logic has no such event. */
    private static String orLog(String call, String name, String message) {
        return call != null ? call : "debugPrint('" + name + ": " + message + "');";
    }

    /** Reference + child listeners of a Firebase (Realtime Database) component; null if it isn't one. */
    String firebaseVar(String name) {
        if (!isComponent(name, Component.FIREBASE)) return null;
        useFirebase("firebaseDatabase");
        imports.add("async");
        String n = name.trim();
        String fb = ident(n);
        if (!fields.containsKey(fb)) {
            Component c = component(n);
            String path = c == null || c.param1 == null ? "" : c.param1.trim();
            field(fb, "late final DatabaseReference " + fb + " = FirebaseDatabase.instance.ref(" + (path.isEmpty() ? "" : str(path)) + ");");
            field(fb + "Listeners", "final List<StreamSubscription<DatabaseEvent>> " + fb + "Listeners = [];");
            String cancelled = componentEventCall(n, "onCancelled", "sketchDatabaseErrorCode(error), sketchFirebaseError(error)");
            StringBuilder m = new StringBuilder("/// Firebase " + n + " (path \"" + path.replace("\n", " ") + "\"): the child events of its data.\n")
                    .append("void ").append(fb).append("StartListen() {\n")
                    .append("  ").append(fb).append("StopListen();\n")
                    .append("  try {\n");
            boolean any = false;
            for (String event : new String[]{"onChildAdded", "onChildChanged", "onChildRemoved"}) {
                String call = componentEventCall(n, event, "event.snapshot.key ?? '', sketchFirebaseMap(event.snapshot.value)");
                if (call == null && (any || !event.equals("onChildRemoved"))) continue;
                any = true;
                m.append("    ").append(fb).append("Listeners.add(").append(fb).append('.').append(event).append(".listen(\n")
                        .append("      (event) {\n")
                        .append(call != null ? "        if (mounted) " + call + "\n" : "")
                        .append("      },\n")
                        .append("      onError: (Object error) {\n")
                        .append("        if (mounted) ").append(orLog(cancelled, fb, "$error")).append('\n')
                        .append("      },\n")
                        .append("    ));\n");
            }
            m.append("  } catch (error) {\n")
                    .append("    debugPrint('").append(fb).append(": $error');\n")
                    .append("  }\n")
                    .append("}");
            methods.put(fb + "StartListen", m.toString());
            methods.put(fb + "StopListen", "void " + fb + "StopListen() {\n"
                    + "  for (final listener in " + fb + "Listeners) {\n"
                    + "    listener.cancel();\n"
                    + "  }\n"
                    + "  " + fb + "Listeners.clear();\n"
                    + "}");
            disposals.add(fb + "StopListen();");
        }
        return fb;
    }

    /** FirebaseAuth blocks that don't select a component (is logged in, get uid, sign out). */
    void useFirebaseAuth() {
        useFirebase("firebaseAuth");
    }

    /** Methods of a FirebaseAuth component (create user, sign in, reset password); null if it isn't one. */
    String firebaseAuthVar(String name) {
        if (!isComponent(name, Component.FIREBASE_AUTH)) return null;
        useFirebaseAuth();
        String n = name.trim();
        String a = ident(n);
        if (!methods.containsKey(a + "CreateUser")) {
            String[][] ops = {
                    {"CreateUser", "String email, String password",
                            "FirebaseAuth.instance.createUserWithEmailAndPassword(email: email, password: password)", "onCreateUserComplete"},
                    {"SignInUser", "String email, String password",
                            "FirebaseAuth.instance.signInWithEmailAndPassword(email: email, password: password)", "onSignInUserComplete"},
                    {"SignInAnonymously", "", "FirebaseAuth.instance.signInAnonymously()", "onSignInUserComplete"},
                    {"ResetPassword", "String email", "FirebaseAuth.instance.sendPasswordResetEmail(email: email)", "onResetPasswordEmailSent"}};
            for (String[] op : ops) {
                boolean onlySuccess = op[3].equals("onResetPasswordEmailSent");
                String ok = componentEventCall(n, op[3], onlySuccess ? "true" : "true, ''");
                String fail = componentEventCall(n, op[3], onlySuccess ? "false" : "false, sketchFirebaseError(error)");
                methods.put(a + op[0], "/// FirebaseAuth " + n + ": the result goes to " + op[3] + ".\n"
                        + "Future<void> " + a + op[0] + "(" + op[1] + ") async {\n"
                        + "  try {\n"
                        + "    await " + op[2] + ";\n"
                        + "    if (!mounted) return;\n"
                        + "    " + orLog(ok, a, op[0] + " done") + "\n"
                        + "  } catch (error) {\n"
                        + "    if (!mounted) return;\n"
                        + "    " + orLog(fail, a, "$error") + "\n"
                        + "  }\n"
                        + "}");
            }
        }
        return a;
    }

    /** Reference + upload / download / delete methods of a FirebaseStorage component; null if it isn't one. */
    String firebaseStorageVar(String name) {
        if (!isComponent(name, Component.FIREBASE_STORAGE)) return null;
        useFirebase("firebaseStorage");
        imports.add("io");
        String n = name.trim();
        String fs = ident(n);
        if (!fields.containsKey(fs)) {
            Component c = component(n);
            String path = c == null || c.param1 == null ? "" : c.param1.trim();
            field(fs, "late final Reference " + fs + " = FirebaseStorage.instance.ref(" + (path.isEmpty() ? "" : str(path)) + ");");
            String upProgress = componentEventCall(n, "onUploadProgress", "progress");
            String downProgress = componentEventCall(n, "onDownloadProgress", "progress");
            String failure = componentEventCall(n, "onFailure", "sketchFirebaseError(error)");
            String fail = "  } catch (error) {\n"
                    + "    if (!mounted) return;\n"
                    + "    " + orLog(failure, fs, "$error") + "\n"
                    + "  }\n"
                    + "}";
            methods.put(fs + "Upload", "/// FirebaseStorage " + n + ": uploads a file; its download URL goes to onUploadSuccess.\n"
                    + "Future<void> " + fs + "Upload(String filePath, String fileName) async {\n"
                    + "  try {\n"
                    + "    final ref = " + fs + ".child(fileName);\n"
                    + "    final task = ref.putFile(File(filePath));\n"
                    + progressListener(upProgress)
                    + "    await task;\n"
                    + "    final url = await ref.getDownloadURL();\n"
                    + "    if (!mounted) return;\n"
                    + "    " + orLog(componentEventCall(n, "onUploadSuccess", "url"), fs, "$url") + "\n"
                    + fail);
            methods.put(fs + "Download", "/// FirebaseStorage " + n + ": downloads the file of a download URL to a local file.\n"
                    + "Future<void> " + fs + "Download(String url, String filePath) async {\n"
                    + "  try {\n"
                    + "    final file = File(filePath);\n"
                    + "    await file.parent.create(recursive: true);\n"
                    + "    final task = FirebaseStorage.instance.refFromURL(url).writeToFile(file);\n"
                    + progressListener(downProgress)
                    + "    final snapshot = await task;\n"
                    + "    if (!mounted) return;\n"
                    + "    " + orLog(componentEventCall(n, "onDownloadSuccess", "snapshot.totalBytes"), fs,
                    "${snapshot.totalBytes} bytes") + "\n"
                    + fail);
            methods.put(fs + "Delete", "/// FirebaseStorage " + n + ": deletes the file of a download URL.\n"
                    + "Future<void> " + fs + "Delete(String url) async {\n"
                    + "  try {\n"
                    + "    await FirebaseStorage.instance.refFromURL(url).delete();\n"
                    + "    if (!mounted) return;\n"
                    + "    " + orLog(componentEventCall(n, "onDeleteSuccess", ""), fs, "deleted") + "\n"
                    + fail);
        }
        return fs;
    }

    private static String progressListener(String call) {
        if (call == null) return "";
        return "    task.snapshotEvents.listen(\n"
                + "      (snapshot) {\n"
                + "        if (!mounted || snapshot.totalBytes <= 0) return;\n"
                + "        final progress = 100.0 * snapshot.bytesTransferred / snapshot.totalBytes;\n"
                + "        " + call + "\n"
                + "      },\n"
                + "      onError: (Object error) {},\n"
                + "    );\n";
    }

    /** FullScreenContentCallback of an interstitial / rewarded ad (the ad is disposed when it's closed). */
    private String fullScreenCallback(String n, String field) {
        String showed = componentEventCall(n, "onAdShowedFullScreenContent", "");
        String dismissed = componentEventCall(n, "onAdDismissedFullScreenContent", "");
        String failed = componentEventCall(n, "onAdFailedToShowFullScreenContent", "error.code, error.message");
        return "FullScreenContentCallback(\n"
                + "  onAdShowedFullScreenContent: (shownAd) {\n"
                + (showed != null ? "    if (mounted) " + showed + "\n" : "")
                + "  },\n"
                + "  onAdDismissedFullScreenContent: (shownAd) {\n"
                + "    shownAd.dispose();\n"
                + "    " + field + " = null;\n"
                + (dismissed != null ? "    if (mounted) " + dismissed + "\n" : "")
                + "  },\n"
                + "  onAdFailedToShowFullScreenContent: (shownAd, error) {\n"
                + "    shownAd.dispose();\n"
                + "    " + field + " = null;\n"
                + (failed != null ? "    if (mounted) " + failed + "\n" : "")
                + "  },\n"
                + ")";
    }

    private String adNotLoaded(String kind, String n) {
        return "  if (ad == null) {\n"
                + "    ScaffoldMessenger.of(context).showSnackBar(\n"
                + "      SnackBar(content: Text(" + str("Error: " + kind + " " + n + " hasn't been loaded yet!") + ")),\n"
                + "    );\n"
                + "    return;\n"
                + "  }\n";
    }

    /** Field + load / show methods of an InterstitialAd component (AdMob); null if it isn't one. */
    String interstitialVar(String name) {
        if (!isComponent(name, Component.INTERSTITIAL_AD)) return null;
        useAdMob("admobInterstitial");
        String n = name.trim();
        String ia = ident(n);
        if (!fields.containsKey(ia)) {
            field(ia, "InterstitialAd? " + ia + ";");
            disposals.add(ia + "?.dispose();");
            String loaded = componentEventCall(n, "onInterstitialAdLoaded", "");
            String failed = componentEventCall(n, "onInterstitialAdFailedToLoad", "error.code, error.message");
            methods.put(ia + "Load", "/// InterstitialAd " + n + " (AdMob): loads an ad (show it after onInterstitialAdLoaded).\n"
                    + "void " + ia + "Load() {\n"
                    + "  InterstitialAd.load(\n"
                    + "    adUnitId: sketchInterstitialAdUnit,\n"
                    + "    request: const AdRequest(),\n"
                    + "    adLoadCallback: InterstitialAdLoadCallback(\n"
                    + "      onAdLoaded: (ad) {\n"
                    + "        if (!mounted) {\n"
                    + "          ad.dispose();\n"
                    + "          return;\n"
                    + "        }\n"
                    + "        " + ia + "?.dispose();\n"
                    + "        " + ia + " = ad;\n"
                    + "        ad.fullScreenContentCallback = " + indentRest(fullScreenCallback(n, ia), "        ") + ";\n"
                    + (loaded != null ? "        " + loaded + "\n" : "")
                    + "      },\n"
                    + "      onAdFailedToLoad: (error) {\n"
                    + "        if (!mounted) return;\n"
                    + "        " + orLog(failed, ia, "${error.message}") + "\n"
                    + "      },\n"
                    + "    ),\n"
                    + "  );\n"
                    + "}");
            methods.put(ia + "Show", "void " + ia + "Show() {\n"
                    + "  final ad = " + ia + ";\n"
                    + adNotLoaded("InterstitialAd", n)
                    + "  ad.show();\n"
                    + "}");
        }
        return ia;
    }

    /** Field + load / show methods of a RewardedVideoAd component (AdMob); null if it isn't one. */
    String rewardedVar(String name) {
        if (!isComponent(name, Component.REWARDED_AD)) return null;
        useAdMob("admobRewarded");
        String n = name.trim();
        String ra = ident(n);
        if (!fields.containsKey(ra)) {
            field(ra, "RewardedAd? " + ra + ";");
            disposals.add(ra + "?.dispose();");
            String loaded = componentEventCall(n, "onRewardAdLoaded", "");
            String failed = componentEventCall(n, "onRewardAdFailedToLoad", "error.code, error.message");
            String reward = componentEventCall(n, "onUserEarnedReward", "earned.amount, earned.type");
            methods.put(ra + "Load", "/// RewardedVideoAd " + n + " (AdMob): loads an ad (show it after onRewardAdLoaded).\n"
                    + "void " + ra + "Load() {\n"
                    + "  RewardedAd.load(\n"
                    + "    adUnitId: sketchRewardedAdUnit,\n"
                    + "    request: const AdRequest(),\n"
                    + "    rewardedAdLoadCallback: RewardedAdLoadCallback(\n"
                    + "      onAdLoaded: (ad) {\n"
                    + "        if (!mounted) {\n"
                    + "          ad.dispose();\n"
                    + "          return;\n"
                    + "        }\n"
                    + "        " + ra + "?.dispose();\n"
                    + "        " + ra + " = ad;\n"
                    + "        ad.fullScreenContentCallback = " + indentRest(fullScreenCallback(n, ra), "        ") + ";\n"
                    + (loaded != null ? "        " + loaded + "\n" : "")
                    + "      },\n"
                    + "      onAdFailedToLoad: (error) {\n"
                    + "        if (!mounted) return;\n"
                    + "        " + orLog(failed, ra, "${error.message}") + "\n"
                    + "      },\n"
                    + "    ),\n"
                    + "  );\n"
                    + "}");
            methods.put(ra + "Show", "void " + ra + "Show() {\n"
                    + "  final ad = " + ra + ";\n"
                    + adNotLoaded("RewardedVideoAd", n)
                    + "  ad.show(\n"
                    + "    onUserEarnedReward: (shownAd, earned) {\n"
                    + "      if (mounted) " + orLog(reward, ra, "${earned.amount} ${earned.type}") + "\n"
                    + "    },\n"
                    + "  );\n"
                    + "}");
        }
        return ra;
    }

    /** BannerAd of an AdView (\"AdView load\" blocks); its id, or null if it isn't an AdView of the screen. */
    String bannerField(ViewBean v) {
        if (logicScope.item || v.type != ADVIEW) return null;
        useAdMob("admobBanner");
        String id = ident(v.id);
        String b = id + "Banner";
        if (!fields.containsKey(b)) {
            field(b, "BannerAd? " + b + ";");
            field(b + "Loaded", "bool " + b + "Loaded = false;");
            disposals.add(b + "?.dispose();");
            String loaded = componentEventCall(v.id, "onBannerAdLoaded", "");
            String failed = componentEventCall(v.id, "onBannerAdFailedToLoad", "error.code, error.message");
            StringBuilder m = new StringBuilder("/// AdView " + v.id + " (AdMob banner): loads an ad, shown once it's loaded.\n")
                    .append("void ").append(id).append("LoadAd() {\n")
                    .append("  ").append(b).append("?.dispose();\n")
                    .append("  ").append(b).append("Loaded = false;\n")
                    .append("  ").append(b).append(" = BannerAd(\n")
                    .append("    adUnitId: sketchBannerAdUnit,\n")
                    .append("    size: ").append(adSize(v.adSize)).append(",\n")
                    .append("    request: const AdRequest(),\n")
                    .append("    listener: BannerAdListener(\n")
                    .append("      onAdLoaded: (ad) {\n")
                    .append("        if (!mounted || !identical(ad, ").append(b).append(")) return;\n")
                    .append("        setState(() => ").append(b).append("Loaded = true);\n")
                    .append(loaded != null ? "        " + loaded + "\n" : "")
                    .append("      },\n")
                    .append("      onAdFailedToLoad: (ad, error) {\n")
                    .append("        ad.dispose();\n")
                    .append("        if (!identical(ad, ").append(b).append(")) return;\n")
                    .append("        ").append(b).append(" = null;\n")
                    .append("        if (!mounted) return;\n")
                    .append("        setState(() => ").append(b).append("Loaded = false);\n")
                    .append("        ").append(orLog(failed, id, "${error.message}")).append('\n')
                    .append("      },\n");
            String[][] others = {{"onAdOpened", "onBannerAdOpened"}, {"onAdClicked", "onBannerAdClicked"}, {"onAdClosed", "onBannerAdClosed"}};
            for (String[] o : others) {
                String call = componentEventCall(v.id, o[1], "");
                if (call == null) continue;
                m.append("      ").append(o[0]).append(": (ad) {\n")
                        .append("        if (mounted) ").append(call).append('\n')
                        .append("      },\n");
            }
            m.append("    ),\n")
                    .append("  )..load();\n")
                    .append("}");
            methods.put(id + "LoadAd", m.toString());
        }
        logicScope.dynamic.computeIfAbsent("banner", k -> new HashSet<>()).add(v.id);
        return id;
    }

    /** AdSize of the adSize property of an AdView. */
    private static String adSize(String size) {
        String s = size == null ? "" : size.trim().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "LARGE_BANNER" -> "AdSize.largeBanner";
            case "MEDIUM_RECTANGLE" -> "AdSize.mediumRectangle";
            case "FULL_BANNER" -> "AdSize.fullBanner";
            case "LEADERBOARD" -> "AdSize.leaderboard";
            default -> "AdSize.banner";
        };
    }

    /** Top-level helpers of the Firebase / AdMob blocks. */
    private String firebaseAdMobHelpers() {
        StringBuilder out = new StringBuilder();
        if (helpers.contains("firebase")) {
            out.append("""

                    /// The message of a Firebase error (FirebaseAuth / Database / Storage).
                    String sketchFirebaseError(Object error) =>
                        error is FirebaseException ? (error.message ?? error.code) : error.toString();
                    """);
        }
        if (helpers.contains("firebaseDatabase")) {
            out.append("""

                    /// A value of the Realtime Database as a Sketchware map (child maps / lists are converted too).
                    Map<String, dynamic> sketchFirebaseMap(Object? value) {
                      final converted = sketchFirebaseValue(value);
                      return converted is Map<String, dynamic> ? converted : <String, dynamic>{};
                    }

                    Object? sketchFirebaseValue(Object? value) {
                      if (value is Map) {
                        return value.map<String, dynamic>((key, child) => MapEntry(key.toString(), sketchFirebaseValue(child)));
                      }
                      if (value is List) {
                        return <String, dynamic>{
                          for (var i = 0; i < value.length; i++)
                            if (value[i] != null) '$i': sketchFirebaseValue(value[i]),
                        };
                      }
                      return value;
                    }

                    /// The children of a Realtime Database snapshot as a list of maps (Firebase get children).
                    List<Map<String, dynamic>> sketchFirebaseChildren(DataSnapshot snapshot) =>
                        [for (final child in snapshot.children) sketchFirebaseMap(child.value)];

                    /// DatabaseError codes of Android (onCancelled).
                    int sketchDatabaseErrorCode(Object error) {
                      final code = error is FirebaseException ? error.code : '';
                      return switch (code) {
                        'permission-denied' => -3,
                        'disconnected' => -4,
                        'network-error' => -24,
                        'expired-token' => -6,
                        'invalid-token' => -7,
                        'unavailable' => -10,
                        'max-retries' => -8,
                        'overridden-by-set' => -9,
                        'user-code-exception' => -11,
                        'write-canceled' => -25,
                        _ => -999,
                      };
                    }

                    /// Writes to the Realtime Database (errors are only logged, like Sketchware).
                    void sketchFirebaseWrite(String name, Future<void> Function() write) {
                      try {
                        write().catchError((Object error) => debugPrint('$name: $error'));
                      } catch (error) {
                        debugPrint('$name: $error');
                      }
                    }
                    """);
        }
        if (helpers.contains("firebaseAuth")) {
            out.append("""

                    /// The signed in user of FirebaseAuth (null: not signed in, or Firebase isn't set up).
                    User? sketchFirebaseUser() {
                      try {
                        return FirebaseAuth.instance.currentUser;
                      } catch (error) {
                        return null;
                      }
                    }

                    void sketchFirebaseSignOut() {
                      try {
                        FirebaseAuth.instance.signOut();
                      } catch (error) {
                        debugPrint('FirebaseAuth: $error');
                      }
                    }
                    """);
        }
        if (helpers.contains("admobUnits")) {
            out.append("\n/// AdMob ad units of Library (Design drawer). Debug builds show Google's test ads, like\n")
                    .append("/// Sketchware's debug builds; release builds show the ads of the project's ad units.\n");
            String[][] units = {
                    {"admobBanner", "sketchBannerAdUnit", project.admobBannerUnit, "ca-app-pub-3940256099942544/6300978111"},
                    {"admobInterstitial", "sketchInterstitialAdUnit", project.admobInterstitialUnit, "ca-app-pub-3940256099942544/1033173712"},
                    {"admobRewarded", "sketchRewardedAdUnit", project.admobRewardedUnit, "ca-app-pub-3940256099942544/5224354917"}};
            for (String[] u : units) {
                if (!helpers.contains(u[0])) continue;
                String release = u[2] == null || u[2].trim().isEmpty() ? u[3] : u[2].trim();
                out.append("const String ").append(u[1]).append(" =\n")
                        .append("    kReleaseMode ? ").append(str(release)).append(" : ").append(str(u[3])).append(";\n");
            }
        }
        return out.toString();
    }

    /** Part of configure_android.sh: minSdk 23 for the Firebase / AdMob plugins, AdMob app id without Library. */
    private String firebaseAdMobScript() {
        StringBuilder sb = new StringBuilder();
        if (androidPermissions.contains("minSdk:23")) {
            sb.append("""

                    # Firebase / AdMob plugins need Android 6.0 (API 23) or newer
                    if grep -q 'flutter.minSdkVersion' "$G"; then
                      case "$G" in
                        *.kts) sed -i -E 's/^([[:space:]]*minSdk[[:space:]]*=[[:space:]]*)flutter\\.minSdkVersion[[:space:]]*$/\\1maxOf(flutter.minSdkVersion, 23)/' "$G" ;;
                        *) sed -i -E 's/^([[:space:]]*minSdk(Version)?[[:space:]]*=?[[:space:]]*)flutter\\.minSdkVersion[[:space:]]*$/\\1Math.max(flutter.minSdkVersion, 23)/' "$G" ;;
                      esac
                    fi
                    grep -n 'minSdk' "$G" || true
                    """);
        }
        boolean testAppId = helpers.contains("admob") && project.admobAppId == null;
        if (testAppId || project.admobAppId != null) {
            /* the test app id of an earlier build is removed (Library may have the app id now) */
            sb.append("""

                    # AdMob blocks without AdMob in Library (Design drawer): Google's test app id
                    M=android/app/src/main/AndroidManifest.xml
                    sed -i '/<!-- sketchware:admob-test-app -->/,/<!-- \\/sketchware:admob-test-app -->/d' "$M"
                    """);
        }
        if (testAppId) {
            sb.append("""
                    sed -i '0,/<\\/application>/s#</application>#    <!-- sketchware:admob-test-app -->\\n        <meta-data android:name="com.google.android.gms.ads.APPLICATION_ID" android:value="ca-app-pub-3940256099942544~3347511713" />\\n        <!-- /sketchware:admob-test-app -->\\n    </application>#' "$M"
                    grep -n 'APPLICATION_ID' "$M"
                    """);
        }
        return sb.toString();
    }

    /** "DatePickerDialog show": a date picker; the date goes to onDateSet (month 0-11 like Android). */
    String showDatePickerCode() {
        Component c = firstComponent(Component.DATE_PICKER);
        String then = c == null ? null : componentEventCall(c.name, "onDateSet", "date.year, date.month - 1, date.day");
        String show = "showDatePicker(\n"
                + "  context: context,\n"
                + "  initialDate: DateTime.now(),\n"
                + "  firstDate: DateTime(1900),\n"
                + "  lastDate: DateTime(2100),\n"
                + ")";
        if (then == null) return show + ";";
        return show + ".then((date) {\n  if (date == null || !mounted) return;\n  " + then + "\n});";
    }

    /** "TimePickerDialog show": a time picker; the time goes to onTimeSet. */
    String showTimePickerCode(String name) {
        if (!isComponent(name, Component.TIME_PICKER)) return null;
        String then = componentEventCall(name.trim(), "onTimeSet", "time.hour, time.minute");
        String show = "showTimePicker(context: context, initialTime: TimeOfDay.now())";
        if (then == null) return show + ";";
        return show + ".then((time) {\n  if (time == null || !mounted) return;\n  " + then + "\n});";
    }

    // ---- SoundPool, ProgressDialog, ObjectAnimator, Gyroscope, Camera, FilePicker, SpeechToText, LocationManager,
    //      Notification

    /** Fields + methods of a SoundPool component (an audioplayers player per stream); null if it isn't one. */
    String soundPoolVar(String name) {
        if (!isComponent(name, Component.SOUNDPOOL)) return null;
        helpers.add("audio");
        String sp = ident(name.trim());
        if (!fields.containsKey(sp + "Sounds")) {
            field(sp + "MaxStreams", "int " + sp + "MaxStreams = 4;");
            field(sp + "Sounds", "final List<String> " + sp + "Sounds = [];");
            field(sp + "Streams", "final Map<int, AudioPlayer> " + sp + "Streams = {};");
            field(sp + "LastStream", "int " + sp + "LastStream = 0;");
            methods.put(sp + "Create", "/// SoundPool " + name.trim() + ": create (max streams playing at the same time).\n"
                    + "void " + sp + "Create(num maxStreams) {\n"
                    + "  " + sp + "Release();\n"
                    + "  " + sp + "Sounds.clear();\n"
                    + "  " + sp + "MaxStreams = maxStreams < 1 ? 1 : maxStreams.toInt();\n"
                    + "}");
            methods.put(sp + "Load", "/// SoundPool " + name.trim() + ": the sound id (1, 2, ...) of a sound.\n"
                    + "int " + sp + "Load(String asset) {\n"
                    + "  final index = " + sp + "Sounds.indexOf(asset);\n"
                    + "  if (index >= 0) return index + 1;\n"
                    + "  " + sp + "Sounds.add(asset);\n"
                    + "  return " + sp + "Sounds.length;\n"
                    + "}");
            methods.put(sp + "Play", "/// SoundPool " + name.trim() + ": plays a sound 1 + loop times (loop -1: forever); returns the"
                    + " stream id (0: the sound isn't loaded).\n"
                    + "int " + sp + "Play(num soundId, num loop) {\n"
                    + "  final id = soundId.toInt();\n"
                    + "  if (id < 1 || id > " + sp + "Sounds.length) return 0;\n"
                    + "  while (" + sp + "Streams.length >= " + sp + "MaxStreams) {\n"
                    + "    " + sp + "Stop(" + sp + "Streams.keys.first);\n"
                    + "  }\n"
                    + "  final streamId = ++" + sp + "LastStream;\n"
                    + "  final player = AudioPlayer();\n"
                    + "  " + sp + "Streams[streamId] = player;\n"
                    + "  var remaining = loop.toInt();\n"
                    + "  player.setReleaseMode(remaining < 0 ? ReleaseMode.loop : ReleaseMode.stop);\n"
                    + "  player.onPlayerComplete.listen((_) {\n"
                    + "    if (remaining > 0) {\n"
                    + "      remaining--;\n"
                    + "      player.resume();\n"
                    + "    } else if (remaining == 0) {\n"
                    + "      " + sp + "Stop(streamId);\n"
                    + "    }\n"
                    + "  });\n"
                    + "  player.play(AssetSource(" + sp + "Sounds[id - 1]));\n"
                    + "  return streamId;\n"
                    + "}");
            methods.put(sp + "Stop", "void " + sp + "Stop(num streamId) {\n"
                    + "  final player = " + sp + "Streams.remove(streamId.toInt());\n"
                    + "  if (player == null) return;\n"
                    + "  player.stop();\n"
                    + "  player.dispose();\n"
                    + "}");
            methods.put(sp + "Release", "void " + sp + "Release() {\n"
                    + "  for (final player in " + sp + "Streams.values) {\n"
                    + "    player.dispose();\n"
                    + "  }\n"
                    + "  " + sp + "Streams.clear();\n"
                    + "}");
            disposals.add(sp + "Release();");
        }
        return sp;
    }

    /** Field of a ProgressDialog component (SketchProgressDialog); null if it isn't one. */
    String progressDialogVar(String name) {
        if (!isComponent(name, Component.PROGRESS_DIALOG)) return null;
        helpers.add("progressDialog");
        String pd = ident(name.trim());
        if (!fields.containsKey(pd)) {
            field(pd, "final SketchProgressDialog " + pd + " = SketchProgressDialog();");
            disposals.add(pd + ".dismiss();");
        }
        return pd;
    }

    /** Fields + methods of an ObjectAnimator component (AnimationController); null if it isn't one. */
    String animatorVar(String name) {
        if (!isComponent(name, Component.OBJECTANIMATOR)) return null;
        String oa = ident(name.trim());
        if (!fields.containsKey(oa)) {
            usesTicker = true;
            String n = name.trim();
            field(oa, "late final AnimationController " + oa + " = AnimationController(vsync: this, duration: const Duration(milliseconds: 300));");
            field(oa + "Target", "String " + oa + "Target = '';");
            field(oa + "Property", "String " + oa + "Property = 'alpha';");
            field(oa + "Values", "List<double> " + oa + "Values = [];");
            field(oa + "Active", "List<double> " + oa + "Active = [];");
            field(oa + "Curve", "Curve " + oa + "Curve = Curves.easeInOutSine;");
            field(oa + "Reverse", "bool " + oa + "Reverse = false;");
            field(oa + "RepeatCount", "int " + oa + "RepeatCount = 0;");
            field(oa + "Repeated", "int " + oa + "Repeated = 0;");
            field(oa + "Running", "bool " + oa + "Running = false;");
            inits.add(oa + ".addListener(() {\n"
                    + "  if (" + oa + "Active.length < 2) return;\n"
                    + "  final t = " + oa + "Curve.transform(" + oa + ".value);\n"
                    + "  setState(() => " + oa + "Apply(" + oa + "Active.first + (" + oa + "Active.last - " + oa + "Active.first) * t));\n"
                    + "});");
            inits.add(oa + ".addStatusListener(" + oa + "Status);");
            disposals.add(oa + ".dispose();");
            String start = componentEventCall(n, "onAnimationStart", "");
            String end = componentEventCall(n, "onAnimationEnd", "");
            String cancel = componentEventCall(n, "onAnimationCancel", "");
            String repeat = componentEventCall(n, "onAnimationRepeat", "");
            methods.put(oa + "Start", "/// ObjectAnimator " + n + ": animates the property of the target view.\n"
                    + "void " + oa + "Start() {\n"
                    + "  if (" + oa + "Values.isEmpty) return;\n"
                    + "  " + oa + "Active = " + oa + "Values.length == 1 ? [" + oa + "Current(), " + oa + "Values.first] : [" + oa + "Values.first, " + oa + "Values.last];\n"
                    + "  " + oa + "Repeated = 0;\n"
                    + "  " + oa + "Running = false;\n"
                    + "  " + oa + ".value = 0;\n"
                    + "  " + oa + "Running = true;\n"
                    + (start != null ? "  " + start + "\n" : "")
                    + "  " + oa + ".forward();\n"
                    + "}");
            methods.put(oa + "Cancel", "void " + oa + "Cancel() {\n"
                    + "  if (!" + oa + "Running) return;\n"
                    + "  " + oa + "Running = false;\n"
                    + "  " + oa + ".stop();\n"
                    + (cancel != null ? "  " + cancel + "\n" : "")
                    + (end != null ? "  " + end + "\n" : "")
                    + "}");
            methods.put(oa + "Status", "void " + oa + "Status(AnimationStatus status) {\n"
                    + "  if (!" + oa + "Running || !(status == AnimationStatus.completed || status == AnimationStatus.dismissed)) return;\n"
                    + "  if (" + oa + "RepeatCount < 0 || " + oa + "Repeated < " + oa + "RepeatCount) {\n"
                    + "    " + oa + "Repeated++;\n"
                    + (repeat != null ? "    " + repeat + "\n" : "")
                    + "    if (!" + oa + "Reverse) {\n"
                    + "      " + oa + "Running = false;\n"
                    + "      " + oa + ".value = 0;\n"
                    + "      " + oa + "Running = true;\n"
                    + "      " + oa + ".forward();\n"
                    + "    } else if (status == AnimationStatus.completed) {\n"
                    + "      " + oa + ".reverse();\n"
                    + "    } else {\n"
                    + "      " + oa + ".forward();\n"
                    + "    }\n"
                    + "  } else {\n"
                    + "    " + oa + "Running = false;\n"
                    + (end != null ? "    " + end + "\n" : "")
                    + "  }\n"
                    + "}");
        }
        return oa;
    }

    /** "ObjectAnimator set target": the view (of the screen) it animates; null if it isn't one. */
    String animatorTarget(String name, String viewId) {
        String oa = animatorVar(name);
        ViewBean v = oa == null ? null : logicView(viewId);
        if (v == null || logicScope.item) return null;
        animatorTargets.computeIfAbsent(oa, k -> new LinkedHashSet<>()).add(v.id);
        return oa + "Target = " + str(v.id) + ";";
    }

    static final List<String> ANIMATOR_PROPERTIES = List.of("rotation", "translationX", "translationY", "alpha", "scaleX", "scaleY");

    /** "ObjectAnimator set property": alpha, rotation, translationX/Y, scaleX/Y. */
    String animatorProperty(String name, String property) {
        String oa = animatorVar(name);
        if (oa == null) return null;
        String value = property == null ? "" : property.trim();
        if (value.startsWith("'") && value.endsWith("'") && value.length() >= 2) value = value.substring(1, value.length() - 1);
        if (!ANIMATOR_PROPERTIES.contains(value)) return null;
        animatorProperties.computeIfAbsent(oa, k -> new LinkedHashSet<>()).add(value);
        return oa + "Property = " + str(value) + ";";
    }

    /** The methods that read / write the animated properties (the views' properties become dynamic). */
    private void finishAnimators() {
        logicScope = screenScope;
        for (Map.Entry<String, Set<String>> e : animatorTargets.entrySet()) {
            String oa = e.getKey();
            Set<String> props = animatorProperties.getOrDefault(oa, Collections.emptySet());
            if (props.isEmpty()) props = new LinkedHashSet<>(ANIMATOR_PROPERTIES);
            StringBuilder apply = new StringBuilder();
            StringBuilder current = new StringBuilder();
            for (String id : e.getValue()) {
                ViewBean v = screenScope.views.get(id);
                if (v == null) continue;
                for (String prop : props) {
                    String f = animatedField(v, prop);
                    String key = str(id + "." + prop);
                    apply.append("    case ").append(key).append(":\n      ").append(f).append(" = value;\n");
                    current.append("    ").append(key).append(" => ").append(f).append(",\n");
                }
            }
            methods.put(oa + "Apply", "void " + oa + "Apply(double value) {\n"
                    + "  switch ('$" + oa + "Target.$" + oa + "Property') {\n" + apply + "  }\n}");
            methods.put(oa + "Current", "double " + oa + "Current() {\n"
                    + "  return switch ('$" + oa + "Target.$" + oa + "Property') {\n" + current + "    _ => 0.0,\n  };\n}");
        }
        for (String oa : new ArrayList<>(fieldsOfAnimators())) {
            if (!methods.containsKey(oa + "Apply")) {
                methods.put(oa + "Apply", "void " + oa + "Apply(double value) {}");
                methods.put(oa + "Current", "double " + oa + "Current() => 0.0;");
            }
        }
    }

    private List<String> fieldsOfAnimators() {
        List<String> out = new ArrayList<>();
        for (Component c : screen.components) {
            if (c.type == Component.OBJECTANIMATOR && c.name != null && fields.containsKey(ident(c.name.trim()) + "Running")) {
                out.add(ident(c.name.trim()));
            }
        }
        return out;
    }

    /** Dynamic State field of an animated property of a view. */
    String animatedField(ViewBean v, String property) {
        return switch (property) {
            case "alpha" -> alphaField(v);
            case "rotation" -> rotationField(v);
            case "translationX" -> dynamic(v, "translationX", "TranslationX", "double", num(v.translationX));
            case "translationY" -> dynamic(v, "translationY", "TranslationY", "double", num(v.translationY));
            case "scaleX" -> dynamic(v, "scaleX", "ScaleX", "double", num(v.scaleX > 0f ? v.scaleX : 1f));
            default -> dynamic(v, "scaleY", "ScaleY", "double", num(v.scaleY > 0f ? v.scaleY : 1f));
        };
    }

    /** "ObjectAnimator set interpolator" → a Curve. */
    static String animatorCurve(String interpolator) {
        String v = interpolator == null ? "" : interpolator.trim();
        if (v.startsWith("'") && v.endsWith("'") && v.length() >= 2) v = v.substring(1, v.length() - 1);
        return switch (v) {
            case "Linear" -> "Curves.linear";
            case "Accelerate" -> "Curves.easeInQuad";
            case "Decelerate" -> "Curves.easeOutQuad";
            case "Bounce" -> "Curves.bounceOut";
            default -> "Curves.easeInOutSine";
        };
    }

    /** Fields + methods of a Gyroscope component (sensors_plus); null if it isn't one. */
    String gyroscopeVar(String name) {
        if (!isComponent(name, Component.GYROSCOPE)) return null;
        helpers.add("sensors");
        helpers.add("orientation");
        imports.add("async");
        imports.add("math");
        String g = ident(name.trim());
        if (!fields.containsKey(g + "Accelerometer")) {
            field(g + "Accelerometer", "StreamSubscription<AccelerometerEvent>? " + g + "Accelerometer;");
            field(g + "Magnetometer", "StreamSubscription<MagnetometerEvent>? " + g + "Magnetometer;");
            field(g + "Geomagnetic", "List<double>? " + g + "Geomagnetic;");
            String changed = componentEventCall(name.trim(), "onSensorChanged", "orientation[0], orientation[1], orientation[2]");
            methods.put(g + "StartListen", "/// Gyroscope " + name.trim() + ": the orientation of the device in degrees (x: azimuth,"
                    + " y: pitch, z: roll) goes to onSensorChanged.\n"
                    + "void " + g + "StartListen() {\n"
                    + "  " + g + "StopListen();\n"
                    + "  " + g + "Magnetometer = magnetometerEventStream().listen(\n"
                    + "    (event) => " + g + "Geomagnetic = [event.x, event.y, event.z],\n"
                    + "    onError: (error) => debugPrint('" + g + ": $error'),\n"
                    + "  );\n"
                    + "  " + g + "Accelerometer = accelerometerEventStream().listen(\n"
                    + "    (event) {\n"
                    + "      final orientation = sensorOrientation([event.x, event.y, event.z], " + g + "Geomagnetic);\n"
                    + "      if (orientation == null || !mounted) return;\n"
                    + (changed != null ? "      " + changed + "\n" : "      debugPrint('" + g + ": $orientation');\n")
                    + "    },\n"
                    + "    onError: (error) => debugPrint('" + g + ": $error'),\n"
                    + "  );\n"
                    + "}");
            methods.put(g + "StopListen", "void " + g + "StopListen() {\n"
                    + "  " + g + "Accelerometer?.cancel();\n"
                    + "  " + g + "Magnetometer?.cancel();\n"
                    + "  " + g + "Accelerometer = null;\n"
                    + "  " + g + "Magnetometer = null;\n"
                    + "}");
            disposals.add(g + "StopListen();");
        }
        return g;
    }

    /** Method of a Camera component (image_picker); null if it isn't one. */
    String cameraVar(String name) {
        if (!isComponent(name, Component.CAMERA)) return null;
        helpers.add("imagePicker");
        String c = ident(name.trim());
        if (!methods.containsKey(c + "TakePicture")) {
            String taken = componentEventCall(name.trim(), "onPictureTaken", "photo.path");
            String cancel = componentEventCall(name.trim(), "onPictureTakenCancel", "");
            methods.put(c + "TakePicture", "/// Camera " + name.trim() + ": takes a picture with the camera app; its file goes to"
                    + " onPictureTaken.\n"
                    + "Future<void> " + c + "TakePicture() async {\n"
                    + "  XFile? photo;\n"
                    + "  try {\n"
                    + "    photo = await ImagePicker().pickImage(source: ImageSource.camera);\n"
                    + "  } catch (error) {\n"
                    + "    debugPrint('" + c + ": $error');\n"
                    + "  }\n"
                    + "  if (!mounted) return;\n"
                    + "  if (photo != null) {\n"
                    + "    " + (taken != null ? taken : "debugPrint('" + c + ": ${photo.path}');") + "\n"
                    + "  } else {\n"
                    + "    " + (cancel != null ? cancel : "debugPrint('" + c + ": cancelled');") + "\n"
                    + "  }\n"
                    + "}");
        }
        return c;
    }

    /** Method of a FilePicker component (file_picker); null if it isn't one. */
    String filePickerVar(String name) {
        if (!isComponent(name, Component.FILE_PICKER)) return null;
        helpers.add("filePicker");
        String fp = ident(name.trim());
        if (!methods.containsKey(fp + "PickFiles")) {
            Component comp = component(name.trim());
            String mime = comp == null || comp.param1 == null ? "" : comp.param1.trim();
            String type = mime.startsWith("image/") ? "FileType.image"
                    : mime.startsWith("video/") ? "FileType.video"
                    : mime.startsWith("audio/") ? "FileType.audio" : "FileType.any";
            String picked = componentEventCall(name.trim(), "onFilesPicked", "files");
            String cancel = componentEventCall(name.trim(), "onFilesPickedCancel", "");
            methods.put(fp + "PickFiles", "/// FilePicker " + name.trim() + " (" + (mime.isEmpty() ? "*/*" : mime) + "): the paths of the"
                    + " picked files go to onFilesPicked.\n"
                    + "Future<void> " + fp + "PickFiles() async {\n"
                    + "  var files = <String>[];\n"
                    + "  try {\n"
                    + "    final picked = await FilePicker.pickFiles(type: " + type + ");\n"
                    + "    files = picked.map((file) => file.path ?? file.uri.toString()).toList();\n"
                    + "  } catch (error) {\n"
                    + "    debugPrint('" + fp + ": $error');\n"
                    + "  }\n"
                    + "  if (!mounted) return;\n"
                    + "  if (files.isNotEmpty) {\n"
                    + "    " + (picked != null ? picked : "debugPrint('" + fp + ": $files');") + "\n"
                    + "  } else {\n"
                    + "    " + (cancel != null ? cancel : "debugPrint('" + fp + ": cancelled');") + "\n"
                    + "  }\n"
                    + "}");
        }
        return fp;
    }

    /** Field + method of a SpeechToText component (speech_to_text); null if it isn't one. */
    String speechToTextVar(String name) {
        if (!isComponent(name, Component.SPEECH_TO_TEXT)) return null;
        helpers.add("speech");
        androidPermissions.add("android.permission.RECORD_AUDIO");
        androidPermissions.add("queries:android.speech.RecognitionService");
        String stt = ident(name.trim());
        if (!fields.containsKey(stt)) {
            field(stt, "final SpeechToText " + stt + " = SpeechToText();");
            disposals.add(stt + ".cancel();");
            String result = componentEventCall(name.trim(), "onSpeechResult", "result.recognizedWords");
            String error = componentEventCall(name.trim(), "onSpeechError", "message");
            methods.put(stt + "StartListening", "/// SpeechToText " + name.trim() + ": the recognized text goes to onSpeechResult.\n"
                    + "Future<void> " + stt + "StartListening() async {\n"
                    + "  void failed(String message) {\n"
                    + "    if (!mounted) return;\n"
                    + "    " + (error != null ? error : "debugPrint('" + stt + ": $message');") + "\n"
                    + "  }\n"
                    + "\n"
                    + "  try {\n"
                    + "    final available = await " + stt + ".initialize(onError: (error) => failed(error.errorMsg));\n"
                    + "    if (!available) {\n"
                    + "      failed('speech recognition is not available');\n"
                    + "      return;\n"
                    + "    }\n"
                    + "    if (!mounted) return;\n"
                    + "    await " + stt + ".listen(\n"
                    + "      onResult: (result) {\n"
                    + "        if (!result.finalResult || !mounted) return;\n"
                    + "        " + (result != null ? result : "debugPrint('" + stt + ": ${result.recognizedWords}');") + "\n"
                    + "      },\n"
                    + "      listenOptions: SpeechListenOptions(partialResults: false),\n"
                    + "    );\n"
                    + "  } catch (error) {\n"
                    + "    failed(error.toString());\n"
                    + "  }\n"
                    + "}");
        }
        return stt;
    }

    /** Field + methods of a LocationManager component (geolocator); null if it isn't one. */
    String locationVar(String name) {
        if (!isComponent(name, Component.LOCATION_MANAGER)) return null;
        helpers.add("location");
        imports.add("async");
        androidPermissions.add("android.permission.ACCESS_FINE_LOCATION");
        androidPermissions.add("android.permission.ACCESS_COARSE_LOCATION");
        String lm = ident(name.trim());
        if (!fields.containsKey(lm)) {
            field(lm, "StreamSubscription<Position>? " + lm + ";");
            disposals.add(lm + "?.cancel();");
            String changed = componentEventCall(name.trim(), "onLocationChanged", "position.latitude, position.longitude, position.accuracy");
            methods.put(lm + "RequestUpdates", "/// LocationManager " + name.trim() + ": the locations go to onLocationChanged (asks for the"
                    + " permission first).\n"
                    + "Future<void> " + lm + "RequestUpdates(bool gps, num minTime, num minDistance) async {\n"
                    + "  " + lm + "RemoveUpdates();\n"
                    + "  try {\n"
                    + "    var permission = await Geolocator.checkPermission();\n"
                    + "    if (permission == LocationPermission.denied) permission = await Geolocator.requestPermission();\n"
                    + "    if (permission == LocationPermission.denied || permission == LocationPermission.deniedForever || !mounted) return;\n"
                    + "    " + lm + "?.cancel();\n"
                    + "    " + lm + " = Geolocator.getPositionStream(\n"
                    + "      locationSettings: AndroidSettings(\n"
                    + "        accuracy: gps ? LocationAccuracy.high : LocationAccuracy.medium,\n"
                    + "        distanceFilter: minDistance.toInt(),\n"
                    + "        intervalDuration: Duration(milliseconds: minTime.toInt()),\n"
                    + "      ),\n"
                    + "    ).listen(\n"
                    + "      (position) {\n"
                    + "        if (!mounted) return;\n"
                    + "        " + (changed != null ? changed : "debugPrint('" + lm + ": $position');") + "\n"
                    + "      },\n"
                    + "      onError: (error) => debugPrint('" + lm + ": $error'),\n"
                    + "    );\n"
                    + "  } catch (error) {\n"
                    + "    debugPrint('" + lm + ": $error');\n"
                    + "  }\n"
                    + "}");
            methods.put(lm + "RemoveUpdates", "void " + lm + "RemoveUpdates() {\n"
                    + "  " + lm + "?.cancel();\n"
                    + "  " + lm + " = null;\n"
                    + "}");
        }
        return lm;
    }

    /** Notification component: the helpers (MethodChannel to the Android runner); false if it isn't one. */
    boolean notificationVar(String name) {
        if (!isComponent(name, Component.NOTIFICATION)) return false;
        helpers.add("notification");
        imports.add("services");
        androidPermissions.add("android.permission.POST_NOTIFICATIONS");
        androidPermissions.add("notification-runner");
        return true;
    }

    // ---- colors, images, list data

    /** Dart Color of a Sketchware color selector value, or null. */
    static String colorExpr(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.startsWith("'") && v.endsWith("'") && v.length() >= 2) v = v.substring(1, v.length() - 1);
        if (v.matches("(?i)0x[0-9a-f]{1,8}")) {
            String hex = v.substring(2).toUpperCase(Locale.ROOT);
            if (hex.length() <= 6) hex = "FF" + "000000".substring(hex.length()) + hex;
            while (hex.length() < 8) hex = "0" + hex;
            return "const Color(0x" + hex + ")";
        }
        if (v.matches("#[0-9a-fA-F]{6}|#[0-9a-fA-F]{8}")) {
            String hex = v.substring(1).toUpperCase(Locale.ROOT);
            return "const Color(0x" + (hex.length() == 6 ? "FF" + hex : hex) + ")";
        }
        if (v.startsWith("Color.")) {
            return switch (v.substring(6)) {
                case "TRANSPARENT" -> "Colors.transparent";
                case "WHITE" -> "Colors.white";
                case "BLACK" -> "Colors.black";
                case "RED" -> "const Color(0xFFFF0000)";
                case "GREEN" -> "const Color(0xFF00FF00)";
                case "BLUE" -> "const Color(0xFF0000FF)";
                case "YELLOW" -> "const Color(0xFFFFFF00)";
                case "CYAN" -> "const Color(0xFF00FFFF)";
                case "MAGENTA" -> "const Color(0xFFFF00FF)";
                case "GRAY" -> "const Color(0xFF888888)";
                case "DKGRAY" -> "const Color(0xFF444444)";
                case "LTGRAY" -> "const Color(0xFFCCCCCC)";
                default -> null;
            };
        }
        String attr = v;
        if (attr.startsWith("getMaterialColor(") && attr.endsWith(")")) attr = attr.substring(17, attr.length() - 1);
        if (attr.startsWith("R.attr.")) {
            String role = switch (attr.substring(7)) {
                case "colorPrimary" -> "primary";
                case "colorOnPrimary" -> "onPrimary";
                case "colorPrimaryContainer" -> "primaryContainer";
                case "colorOnPrimaryContainer" -> "onPrimaryContainer";
                case "colorSecondary", "colorAccent" -> "secondary";
                case "colorOnSecondary" -> "onSecondary";
                case "colorSecondaryContainer" -> "secondaryContainer";
                case "colorTertiary" -> "tertiary";
                case "colorSurface", "colorBackground", "android:colorBackground" -> "surface";
                case "colorOnSurface", "colorOnBackground" -> "onSurface";
                case "colorSurfaceVariant" -> "surfaceContainerHighest";
                case "colorOnSurfaceVariant" -> "onSurfaceVariant";
                case "colorOutline" -> "outline";
                case "colorError" -> "error";
                case "colorOnError" -> "onError";
                default -> null;
            };
            return role == null ? null : "Theme.of(context).colorScheme." + role;
        }
        return null;
    }

    String bgColorField(ViewBean v) {
        int c = v.layout == null ? 0 : v.layout.backgroundColor;
        return dynamic(v, "bg", "BgColor", "Color?", c != 0 && isSet(c) ? color(c) : "null");
    }

    /** null if the view has no text */
    static boolean hasText(ViewBean v) {
        return switch (v.type) {
            case TEXTVIEW, BUTTON, MATERIALBUTTON, SIGNINBUTTON, CHECKBOX, SWITCH, RADIOBUTTON -> true;
            default -> isTextInput(v);
        };
    }

    String textColorField(ViewBean v) {
        if (!hasText(v)) return null;
        int c = v.text == null ? 0 : v.text.textColor;
        return dynamic(v, "textColor", "TextColor", "Color?", c != 0 && isSet(c) ? color(c) : "null");
    }

    /** null if the view isn't an ImageView */
    String imageField(ViewBean v) {
        if (v.type != IMAGEVIEW && v.type != CIRCLEIMAGE) return null;
        String res = v.image == null ? null : v.image.resName;
        String path = imageAsset(res);
        return dynamic(v, "image", "Image", "String", str(path == null ? "" : path));
    }

    /** Asset path of an image resource, or null if the project has no such image. */
    String imageAsset(String resName) {
        if (resName == null) return null;
        String name = resName.trim();
        if (name.startsWith("'") && name.endsWith("'") && name.length() >= 2) name = name.substring(1, name.length() - 1);
        name = name.replace(".9", "");
        if (name.startsWith("R.drawable.")) name = name.substring(11);
        String file = project.images.get(name);
        return file == null ? null : "assets/images/" + file;
    }

    String alphaField(ViewBean v) {
        float a = v.alpha;
        return dynamic(v, "alpha", "Alpha", "double", num(a >= 0f && a <= 1f ? a : 1));
    }

    /** applicationId of the Android app */
    String androidPackage() {
        return project.packageName == null || project.packageName.isEmpty() ? "com.my.newproject" : project.packageName;
    }

        String alignField(ViewBean v) {
        if (!hasText(v)) return null;
        return dynamic(v, "align", "Align", "TextAlign?", "null");
    }

    String indeterminateField(ViewBean v) {
        if (v.type != PROGRESSBAR || !isHorizontalProgress(v)) return null;
        return dynamic(v, "indeterminate", "Indeterminate", "bool", "true".equals(v.indeterminate) || v.max <= 0 ? "true" : "false");
    }

    String elevationField(ViewBean v) {
        return dynamic(v, "elevation", "Elevation", "double", v.type == CARDVIEW ? "1.0" : "0.0");
    }

    String cardRadiusField(ViewBean v) {
        return v.type == CARDVIEW ? dynamic(v, "radius", "Radius", "double", "12.0") : null;
    }

    boolean isCard(ViewBean v) {
        return v.type == CARDVIEW;
    }

    /** Text size (sp) of a view with text (setTextSize), or null. */
    String textSizeField(ViewBean v) {
        if (!hasText(v)) return null;
        float size = v.text == null || v.text.textSize <= 0 ? 14 : v.text.textSize;
        return dynamic(v, "textSize", "TextSize", "double", num(size));
    }

    /** Typeface (bit 1: bold, bit 2: italic) of a view with text (setTypeface), or null. */
    String typefaceField(ViewBean v) {
        if (!hasText(v)) return null;
        int type = v.text == null ? 0 : v.text.textType;
        return dynamic(v, "typeface", "Typeface", "int", String.valueOf(Math.max(0, Math.min(3, type))));
    }

    /** Font family of a view with text (setTypeface with a font of the project), or null. */
    String fontField(ViewBean v, String font) {
        if (!hasText(v)) return null;
        String initial = v.text == null || v.text.textFont == null || !project.fonts.containsKey(v.text.textFont)
                ? "null" : str(v.text.textFont);
        if (font != null && project.fonts.containsKey(font)) usedFonts.add(font);
        return dynamic(v, "font", "Font", "String?", initial);
    }

    /** true if the project has the font (fonts/ of the project) */
    boolean hasFont(String font) {
        return font != null && project.fonts.containsKey(font);
    }

    String hintColorField(ViewBean v) {
        if (!isTextInput(v)) return null;
        int c = v.text == null ? 0 : v.text.hintColor;
        return dynamic(v, "hintColor", "HintColor", "Color?", c != 0 && isSet(c) ? color(c) : "null");
    }

    String clickableField(ViewBean v) {
        return dynamic(v, "clickable", "Clickable", "bool", "true");
    }

    String errorField(ViewBean v) {
        return isTextInput(v) ? dynamic(v, "error", "Error", "String?", "null") : null;
    }

    String maxLinesField(ViewBean v) {
        if (!isTextInput(v)) return null;
        TextBean t = v.text;
        String initial = t != null && t.singleLine == 1 ? "1" : t != null && t.line > 0 ? String.valueOf(t.line) : "null";
        return dynamic(v, "maxLines", "MaxLines", "int?", initial);
    }

    String colorFilterField(ViewBean v) {
        if (v.type != IMAGEVIEW && v.type != CIRCLEIMAGE) return null;
        return dynamic(v, "colorFilter", "ColorFilter", "Color?", "null");
    }

    String bgImageField(ViewBean v) {
        LayoutBean l = v.layout;
        String res = l == null || l.backgroundResource == null || "NONE".equals(l.backgroundResource) ? null : l.backgroundResource;
        String path = imageAsset(res);
        return dynamic(v, "bgImage", "BgImage", "String", str(path == null ? "" : path));
    }

    /** FocusNode of a text input of the screen (requestFocus), or null. */
    String focusNode(ViewBean v) {
        if (!isTextInput(v) || logicScope.item) return null;
        String name = ident(v.id) + "Focus";
        if (!fields.containsKey(name)) {
            field(name, "final FocusNode " + name + " = FocusNode();");
            disposals.add(name + ".dispose();");
        }
        logicScope.dynamic.computeIfAbsent("focus", k -> new HashSet<>()).add(v.id);
        return name;
    }

    /** GlobalKey of a widget of the screen (getWidth / getHeight), or null. */
    String sizeKey(ViewBean v) {
        if (logicScope.item) return null;
        String name = ident(v.id) + "Key";
        field(name, "final GlobalKey " + name + " = GlobalKey();");
        logicScope.dynamic.computeIfAbsent("size", k -> new HashSet<>()).add(v.id);
        return name;
    }

    /** ScrollController of a ListView/GridView of the screen (listSmoothScrollTo), or null. */
    String scrollController(ViewBean v) {
        if (logicScope.item || listDataField(v) == null) return null;
        String name = ident(v.id) + "Scroll";
        if (!fields.containsKey(name)) {
            field(name, "final ScrollController " + name + " = ScrollController();");
            disposals.add(name + ".dispose();");
        }
        logicScope.dynamic.computeIfAbsent("scroll", k -> new HashSet<>()).add(v.id);
        return name;
    }

    /** WebView of the screen whose URL / history the blocks read; the name of its controller, or null. */
    String webViewState(ViewBean v) {
        if (v.type != WEBVIEW || logicScope.item) return null;
        String id = ident(v.id);
        field(id + "Url", "String " + id + "Url = '';");
        field(id + "CanGoBack", "bool " + id + "CanGoBack = false;");
        field(id + "CanGoForward", "bool " + id + "CanGoForward = false;");
        logicScope.dynamic.computeIfAbsent("webState", k -> new HashSet<>()).add(v.id);
        return id;
    }

    /** Controller of a WebView of the screen, or null. */
    String webView(ViewBean v) {
        return v.type != WEBVIEW || logicScope.item ? null : ident(v.id);
    }

    /** The onClick method of a view (performClick), or null if the view has no onClick event. */
    String clickMethod(ViewBean v) {
        if (logicScope.item || !hasClick(v.id)) return null;
        return clickHandler(v.id, true);
    }

    String sizeOf(String key, boolean width) {
        return "((" + key + ".currentContext?.size?." + (width ? "width" : "height")
                + " ?? 0) * MediaQuery.of(context).devicePixelRatio).round()";
    }

    /** The intent opens a URI (intentSetData / intentSetAction blocks on the screen). */
    boolean launchesUri(String intent) {
        return launchIntents.contains(ident(intent == null || intent.isEmpty() ? "intent" : intent.trim()));
    }

    String rotationField(ViewBean v) {
        int r = v.image != null && (v.type == IMAGEVIEW || v.type == CIRCLEIMAGE) ? v.image.rotate : 0;
        return dynamic(v, "rotation", "Rotation", "double", String.valueOf(r));
    }

    /** State field with the data of a ListView/GridView/RecyclerView, or null. */
    String listDataField(ViewBean v) {
        if (logicScope.item || !(v.type == LISTVIEW || v.type == GRIDVIEW || v.type == RECYCLERVIEW || v.type == VIEWPAGER)) {
            return null;
        }
        logicScope.dynamic.computeIfAbsent("data", k -> new HashSet<>()).add(v.id);
        return ident(v.id) + "Data";
    }

    boolean isSpinner(ViewBean v) {
        return !logicScope.item && v.type == SPINNER;
    }

    // ---- blocks of the basic palette: string resources, FAB, CalendarView, ListView checks, pager, video, ...

    /** Value of a string resource (getResStr / getResString blocks) as a Dart string. */
    String resString(String name) {
        String n = name == null ? "" : name.trim();
        if (n.length() >= 2 && n.startsWith("'") && n.endsWith("'")) n = n.substring(1, n.length() - 1);
        if (n.startsWith("R.string.")) n = n.substring("R.string.".length());
        String value = project.strings.get(n);
        if (value == null && n.equals("app_name")) value = project.appName;
        String fallback = str(value != null ? value : n);
        for (Map<String, String> language : project.translations.values()) {
            if (language.containsKey(n)) {
                helpers.add("translations");
                return "sketchStr(" + str(n) + ", " + fallback + ")";
            }
        }
        return fallback;
    }

    /** Position (px) of a widget on the screen (getLocationX / getLocationY), or null. */
    String locationOf(ViewBean v, boolean x) {
        String key = sizeKey(v);
        if (key == null) return null;
        return "(((" + key + ".currentContext?.findRenderObject() as RenderBox?)?.localToGlobal(Offset.zero)."
                + (x ? "dx" : "dy") + " ?? 0) * MediaQuery.of(context).devicePixelRatio).round()";
    }

    boolean hasDrawer() {
        return screen != null && screen.drawerViews != null;
    }

    /**
     * State field of the FloatingActionButton changed by fabIcon ("Icon"), fabSize ("Mini") and fabVisibility
     * ("Visible") blocks, or null if the screen has no FAB.
     */
    String fabField(String kind) {
        if (screen == null || screen.fab == null || logicScope.item) return null;
        String name = "sketchFab" + kind;
        switch (kind) {
            case "Icon" -> field(name, "String " + name + " = '';");
            case "Mini" -> field(name, "bool " + name + " = false;");
            default -> field(name, "bool " + name + " = true;");
        }
        screenScope.dynamic.computeIfAbsent("fab" + kind, k -> new HashSet<>()).add(FAB_ID);
        return name;
    }

    /** Selected ("Date"), first ("Min") or last ("Max") date of a CalendarView (calendarView* blocks), or null. */
    String calendarField(ViewBean v, String kind) {
        if (logicScope.item || !(v.type == CALENDAR || v.type == DATEPICKER)) return null;
        calendarFields(v);
        logicScope.dynamic.computeIfAbsent("calendar", k -> new HashSet<>()).add(v.id);
        return ident(v.id) + kind;
    }

    private void calendarFields(ViewBean v) {
        String id = ident(v.id);
        field(id + "Date", "DateTime " + id + "Date = DateTime.now();");
        field(id + "Min", "DateTime " + id + "Min = DateTime(1900);");
        field(id + "Max", "DateTime " + id + "Max = DateTime(2100);");
    }

    /** Checked items of a ListView (listSetItemChecked / listGetChecked* blocks), or null. */
    String checkedItemsField(ViewBean v) {
        if (logicScope.item || v.type != LISTVIEW && v.type != GRIDVIEW) return null;
        String name = ident(v.id) + "CheckedItems";
        field(name, "final Set<int> " + name + " = <int>{};");
        logicScope.dynamic.computeIfAbsent("checkedItems", k -> new HashSet<>()).add(v.id);
        return name;
    }

    /** PageController + current page of a ViewPager (pagerSetCurrentItem / pagerGetCurrentItem); its id or null. */
    String pagerField(ViewBean v) {
        if (logicScope.item || v.type != VIEWPAGER) return null;
        String id = ident(v.id);
        if (!fields.containsKey(id + "Pager")) {
            field(id + "Pager", "final PageController " + id + "Pager = PageController();");
            disposals.add(id + "Pager.dispose();");
        }
        field(id + "Page", "int " + id + "Page = 0;");
        logicScope.dynamic.computeIfAbsent("pager", k -> new HashSet<>()).add(v.id);
        return id;
    }

    /** RatingBar of the screen: the name of its rating field, or null. */
    String ratingField(ViewBean v) {
        return logicScope.item || v.type != RATINGBAR ? null : ident(v.id);
    }

    String numStarsField(ViewBean v) {
        if (ratingField(v) == null) return null;
        return dynamic(v, "numStars", "NumStars", "int", String.valueOf(intAttr(v.inject, "numStars", 5)));
    }

    /** VideoPlayerController of a VideoView (videoview* blocks), or null. */
    String videoField(ViewBean v) {
        if (logicScope.item || v.type != VIDEOVIEW) return null;
        useHelper("video");
        String name = ident(v.id) + "Video";
        if (!fields.containsKey(name)) {
            field(name, "VideoPlayerController? " + name + ";");
            disposals.add(name + "?.dispose();");
        }
        logicScope.dynamic.computeIfAbsent("video", k -> new HashSet<>()).add(v.id);
        return name;
    }

    /** SwipeRefreshLayout whose refresh state the blocks control (setRefreshing / onSwipeRefreshLayout); its id or null. */
    String refreshField(ViewBean v) {
        if (logicScope.item || v.type != SWIPEREFRESH) return null;
        imports.add("async");
        String id = ident(v.id);
        field(id + "Refresh", "Completer<void>? " + id + "Refresh;");
        field(id + "RefreshManual", "bool " + id + "RefreshManual = false;");
        field(id + "OnRefresh", "VoidCallback? " + id + "OnRefresh;");
        field(id + "RefreshKey", "final GlobalKey<RefreshIndicatorState> " + id + "RefreshKey = GlobalKey<RefreshIndicatorState>();");
        logicScope.dynamic.computeIfAbsent("refresh", k -> new HashSet<>()).add(v.id);
        return id;
    }

    /**
     * Listener of a view set by an event block ("When view clicked" → "OnClick", "When view long clicked" →
     * "OnLongClick", "When checkbox checked" → "OnChecked"); the name of its field, or null.
     */
    String listenerField(ViewBean v, String kind) {
        if (logicScope.item) return null;
        String name = ident(v.id) + kind;
        field(name, (kind.equals("OnChecked") ? "ValueChanged<bool>? " : "VoidCallback? ") + name + ";");
        logicScope.dynamic.computeIfAbsent(kind, k -> new HashSet<>()).add(v.id);
        return name;
    }

    /** Background (radius, stroke, gradient) of a view set by blocks. */
    String decorationField(ViewBean v) {
        return dynamic(v, "decoration", "Decoration", "BoxDecoration?", "null");
    }

    /** Number of columns of a GridView (gridSetNumColumns), or null. */
    String columnsField(ViewBean v) {
        if (v.type != GRIDVIEW) return null;
        return dynamic(v, "columns", "Columns", "int", String.valueOf(Math.max(1, intAttr(v.inject, "numColumns", 2))));
    }

    /** Views whose parent is the given layout (removeView / removeAllViews / TextInputLayout blocks). */
    List<ViewBean> childrenOf(ViewBean parent) {
        List<ViewBean> out = new ArrayList<>();
        for (ViewBean v : logicScope.views.values()) {
            if (v != null && parent.id.equals(v.parent)) out.add(v);
        }
        out.sort((a, b) -> Integer.compare(a.index, b.index));
        return out;
    }

    /** Route of a screen selected in a block ("SecondActivity"), or null. */
    String routeOf(String activity) {
        String a = activity == null ? "" : activity.trim();
        if (a.endsWith(".class")) a = a.substring(0, a.length() - 6);
        for (Screen s : project.screens) {
            if (activityName(s.fileName).equals(a) || s.fileName.equals(a)) return s.route;
        }
        return null;
    }

    private void index(List<ViewBean> views) {
        children = new LinkedHashMap<>();
        byId = new HashMap<>();
        for (ViewBean v : views) {
            if (v == null || v.id == null) continue;
            byId.put(v.id, v);
        }
        for (ViewBean v : views) {
            if (v == null || v.id == null) continue;
            String parent = isRoot(v) ? "" : v.parent;
            children.computeIfAbsent(parent, k -> new ArrayList<>()).add(v);
        }
        for (List<ViewBean> list : children.values()) {
            list.sort((a, b) -> Integer.compare(a.index, b.index));
        }
    }

    private boolean isRoot(ViewBean v) {
        return v.parent == null || v.parent.isEmpty() || v.parent.equals("root") || !byId.containsKey(v.parent);
    }

    private List<ViewBean> rootsOf(List<ViewBean> views) {
        List<ViewBean> roots = children.get("");
        return roots == null ? new ArrayList<>() : roots;
    }

    private String rootColumn(List<ViewBean> roots) {
        // The root of every Sketchware layout is a vertical, match_parent LinearLayout
        return call("SizedBox",
                "width: double.infinity",
                "child: " + flex(true, roots, 0, new Ctx(1, true, true), true));
    }

    // ------------------------------------------------------------------ layout

    /** Layout context of the children of a view group. */
    private static final class Ctx {
        /** 0 = stack, 1 = vertical, 2 = horizontal */
        final int axis;
        /** width available to children is bounded */
        final boolean wB;
        /** height available to children is bounded */
        final boolean hB;
        /** inside a ListView/GridView item: no state */
        boolean item;
        /** id of the RadioGroup the children belong to */
        String radioGroup;

        Ctx(int axis, boolean wB, boolean hB) {
            this.axis = axis;
            this.wB = wB;
            this.hB = hB;
        }

        Ctx child(int axis, boolean wB, boolean hB) {
            Ctx c = new Ctx(axis, wB, hB);
            c.item = item;
            c.radioGroup = radioGroup;
            return c;
        }
    }

    /** Column/Row of {@code views}; {@code mainMax} = take all the space of the main axis. */
    private String flex(boolean vertical, List<ViewBean> views, int gravity, Ctx ctx, boolean mainMax) {
        List<String> args = new ArrayList<>();
        int h = gravity & 0x07, v = gravity & 0x70;
        int main = vertical ? (v == 0x10 ? 1 : v == 0x50 ? 2 : 0) : (h == 1 ? 1 : h == 5 ? 2 : 0);
        int cross = vertical ? (h == 1 ? 1 : h == 5 ? 2 : 0) : (v == 0x10 ? 1 : v == 0x50 ? 2 : 0);
        if (main != 0) args.add("mainAxisAlignment: MainAxisAlignment." + (main == 1 ? "center" : "end"));
        args.add("crossAxisAlignment: CrossAxisAlignment." + (cross == 1 ? "center" : cross == 2 ? "end" : "start"));
        if (!mainMax) args.add("mainAxisSize: MainAxisSize.min");
        List<String> items = new ArrayList<>();
        for (ViewBean child : views) {
            items.add(view(child, ctx));
        }
        args.add("children: " + list(items));
        return call(vertical ? "Column" : "Row", args.toArray(new String[0]));
    }

    private String stack(List<ViewBean> views, int gravity, Ctx ctx) {
        List<String> items = new ArrayList<>();
        for (ViewBean child : views) {
            String w = view(child, ctx);
            String align = relativeAlignment(child);
            if (align != null) w = call("Align", "alignment: " + align, "child: " + w);
            items.add(w);
        }
        String alignment = gravity == 0 ? null : "alignment: " + alignment(gravity);
        return call("Stack", alignment, "children: " + list(items));
    }

    /** RelativeLayout rules of a child (only the "align to parent" ones can be expressed in a Stack). */
    private static String relativeAlignment(ViewBean v) {
        Map<String, String> attrs = v.parentAttributes;
        if (attrs == null || attrs.isEmpty()) return null;
        int x = -1, y = -1;
        boolean any = false;
        for (Map.Entry<String, String> e : attrs.entrySet()) {
            if (!"true".equals(e.getValue())) continue;
            String key = e.getKey().replace("android:", "");
            switch (key) {
                case "layout_centerInParent" -> {
                    x = 0;
                    y = 0;
                }
                case "layout_centerHorizontal" -> x = 0;
                case "layout_centerVertical" -> y = 0;
                case "layout_alignParentRight", "layout_alignParentEnd" -> x = 1;
                case "layout_alignParentBottom" -> y = 1;
                case "layout_alignParentLeft", "layout_alignParentStart", "layout_alignParentTop" -> {
                }
                default -> {
                    continue;
                }
            }
            any = true;
        }
        if (!any || (x == -1 && y == -1)) return null;
        return "Alignment(" + x + ", " + y + ")";
    }

    private static String alignment(int gravity) {
        int h = gravity & 0x07, v = gravity & 0x70;
        String vy = v == 0x10 ? "center" : v == 0x50 ? "bottom" : "top";
        String hx = h == 1 ? "Center" : h == 5 ? "Right" : "Left";
        if (vy.equals("center")) return hx.equals("Center") ? "Alignment.center" : "Alignment.center" + hx;
        return "Alignment." + vy + hx;
    }

    /** One view with its size, margins, paddings, background and weight, laid out in {@code ctx}. */
    private String view(ViewBean v, Ctx ctx) {
        LayoutBean l = v.layout == null ? new LayoutBean() : v.layout;
        boolean wMatch = l.width == MATCH, hMatch = l.height == MATCH;
        boolean wFixed = l.width >= 0, hFixed = l.height >= 0;

        boolean expanded = false;
        int flexValue = Math.max(1, l.weight);
        if (ctx.axis == 1 && (l.weight > 0 || hMatch) && ctx.hB) expanded = true;
        if (ctx.axis == 2 && (l.weight > 0 || wMatch) && ctx.wB) expanded = true;

        /* constraints the content of this view gets */
        boolean wB, hB;
        if (ctx.axis == 1) {
            wB = ctx.wB || wFixed;
            hB = hFixed || expanded;
        } else if (ctx.axis == 2) {
            wB = wFixed || expanded;
            hB = ctx.hB || hFixed;
        } else {
            wB = wFixed || (wMatch && ctx.wB);
            hB = hFixed || (hMatch && ctx.hB);
        }

        Double width = null, height = null;
        if (wFixed) width = (double) l.width;
        else if (wMatch && !(ctx.axis == 2) && ctx.wB) width = Double.POSITIVE_INFINITY;
        if (hFixed) height = (double) l.height;
        else if (hMatch && ctx.axis != 1 && ctx.hB) height = Double.POSITIVE_INFINITY;
        if (expanded) {
            /* the Expanded decides the main axis size */
            if (ctx.axis == 1) height = null;
            else width = null;
        }

        String content = content(v, ctx, wB || width != null, hB || height != null,
                wMatch || wFixed || (expanded && ctx.axis == 2), hMatch || hFixed || (expanded && ctx.axis == 1));

        /* widgets that need a bounded size */
        if (needsWidth(v) && width == null && !(expanded && ctx.axis == 2) && !(ctx.axis != 2 && ctx.wB)) {
            if (ctx.axis == 2 && ctx.wB) {
                expanded = true;
                flexValue = Math.max(1, l.weight);
            } else {
                width = 220d;
            }
        }
        if (needsHeight(v) && height == null && !(expanded && ctx.axis == 1)) {
            height = 250d;
        }

        boolean ownBackground = v.type == BUTTON || v.type == MATERIALBUTTON || v.type == CARDVIEW || v.type == FAB;
        String bg = ownBackground ? null : background(l, dyn(ctx, "bg", v.id) ? ident(v.id) + "BgColor" : null,
                dyn(ctx, "bgImage", v.id) ? ident(v.id) + "BgImage" : null);
        if (dyn(ctx, "decoration", v.id)) {
            /* setCornerRadius / setStroke / setGradientBackground blocks */
            String fallback = bg == null ? "const BoxDecoration()" : bg.startsWith("decoration: ")
                    ? bg.substring("decoration: ".length()) : "BoxDecoration(" + bg + ")";
            bg = "decoration: " + ident(v.id) + "Decoration ?? " + fallback;
        }
        String padding = edgeInsets(l.paddingLeft, l.paddingTop, l.paddingRight, l.paddingBottom);
        String margin = edgeInsets(l.marginLeft, l.marginTop, l.marginRight, l.marginBottom);
        if (v.type == BUTTON || v.type == MATERIALBUTTON) {
            /* paddings are part of the button's style */
            padding = null;
        }

        String w = content;
        boolean tap = screen != null && !ctx.item && hasClick(v.id) && !isClickable(v);
        String longPress = isButton(v) ? null : longPressHandler(v, ctx);
        if (tap || longPress != null) {
            w = call("InkWell",
                    tap ? "onTap: " + clickHandler(v.id, true) : null,
                    longPress != null ? "onLongPress: " + longPress : null,
                    "child: " + w);
        }
        if (dyn(ctx, "enabled", v.id) && !handlesEnabled(v)) {
            w = call("IgnorePointer", "ignoring: !" + ident(v.id) + "Enabled", "child: " + w);
        }
        if (dyn(ctx, "elevation", v.id) && v.type != CARDVIEW) {
            w = call("Material", "elevation: " + ident(v.id) + "Elevation", "color: Colors.transparent", "child: " + w);
        }
        if (dyn(ctx, "clickable", v.id)) {
            w = call("IgnorePointer", "ignoring: !" + ident(v.id) + "Clickable", "child: " + w);
        }
        if (width != null || height != null || bg != null || padding != null || margin != null) {
            List<String> args = new ArrayList<>();
            if (width != null) args.add("width: " + dim(width));
            if (height != null) args.add("height: " + dim(height));
            if (margin != null) args.add("margin: " + margin);
            if (padding != null) args.add("padding: " + padding);
            if (bg != null) args.add(bg);
            args.add("child: " + w);
            w = call("Container", args.toArray(new String[0]));
        }
        if (dyn(ctx, "alpha", v.id)) {
            w = call("Opacity", "opacity: " + ident(v.id) + "Alpha.clamp(0.0, 1.0)", "child: " + w);
        } else if (v.alpha > 0f && v.alpha < 1f) {
            w = call("Opacity", "opacity: " + num(v.alpha), "child: " + w);
        }
        if (dyn(ctx, "rotation", v.id)) {
            w = call("Transform.rotate", "angle: " + ident(v.id) + "Rotation * 3.141592653589793 / 180", "child: " + w);
        } else if (v.image != null && v.image.rotate != 0 && (v.type == IMAGEVIEW || v.type == CIRCLEIMAGE)) {
            w = call("Transform.rotate", "angle: " + v.image.rotate + " * 3.141592653589793 / 180", "child: " + w);
        }
        if (!ctx.item && dyn(ctx, "size", v.id)) {
            /* getWidth / getHeight blocks read the size of the widget */
            w = call("KeyedSubtree", "key: " + ident(v.id) + "Key", "child: " + w);
        }
        /* scale / translation (the ObjectAnimator properties) */
        boolean dynScaleX = dyn(ctx, "scaleX", v.id), dynScaleY = dyn(ctx, "scaleY", v.id);
        float scaleX = v.scaleX > 0f ? v.scaleX : 1f, scaleY = v.scaleY > 0f ? v.scaleY : 1f;
        if (dynScaleX || dynScaleY || scaleX != 1f || scaleY != 1f) {
            w = call("Transform.scale",
                    "scaleX: " + (dynScaleX ? ident(v.id) + "ScaleX" : num(scaleX)),
                    "scaleY: " + (dynScaleY ? ident(v.id) + "ScaleY" : num(scaleY)),
                    "child: " + w);
        }
        boolean dynTx = dyn(ctx, "translationX", v.id), dynTy = dyn(ctx, "translationY", v.id);
        if (dynTx || dynTy || v.translationX != 0f || v.translationY != 0f) {
            w = call("Transform.translate",
                    "offset: Offset(" + (dynTx ? ident(v.id) + "TranslationX" : num(v.translationX)) + ", "
                            + (dynTy ? ident(v.id) + "TranslationY" : num(v.translationY)) + ")",
                    "child: " + w);
        }
        /* layout_gravity */
        int lg = l.layoutGravity;
        if (lg != 0 && !expanded) {
            if (ctx.axis == 1 && ctx.wB && (lg & 0x07) != 0 && (lg & 0x07) != 3) {
                w = call("Align", "alignment: " + ((lg & 0x07) == 1 ? "Alignment.center" : "Alignment.centerRight"),
                        "heightFactor: 1", "child: " + w);
            } else if (ctx.axis == 2 && ctx.hB && (lg & 0x70) != 0 && (lg & 0x70) != 0x30) {
                w = call("Align", "alignment: " + ((lg & 0x70) == 0x10 ? "Alignment.center" : "Alignment.bottomCenter"),
                        "widthFactor: 1", "child: " + w);
            } else if (ctx.axis == 0) {
                w = call("Align", "alignment: " + alignment(lg), "child: " + w);
            }
        }
        if (dyn(ctx, "visible", v.id)) {
            String field = ident(v.id) + "Visibility";
            w = call("Visibility",
                    "visible: " + field + " == 'VISIBLE'",
                    "maintainState: true",
                    "maintainAnimation: true",
                    "maintainSize: " + field + " == 'INVISIBLE'",
                    "child: " + w);
        }
        if (expanded) {
            w = flexValue == 1 ? call("Expanded", "child: " + w) : call("Expanded", "flex: " + flexValue, "child: " + w);
        }
        return w;
    }

    private static boolean needsWidth(ViewBean v) {
        return switch (v.type) {
            case EDITTEXT, AUTOCOMPLETE, MULTIAUTOCOMPLETE, SEARCHVIEW, SEEKBAR, OTP, TEXTINPUTLAYOUT, TABLAYOUT,
                 BOTTOMNAV, CALENDAR, DATEPICKER, LISTVIEW, GRIDVIEW, RECYCLERVIEW, WEBVIEW, VIEWPAGER, VIDEOVIEW,
                 MAPVIEW, YOUTUBE -> true;
            case PROGRESSBAR -> isHorizontalProgress(v);
            default -> false;
        };
    }

    private static boolean needsHeight(ViewBean v) {
        return switch (v.type) {
            case WEBVIEW, VIEWPAGER, VIDEOVIEW, MAPVIEW, YOUTUBE -> true;
            default -> false;
        };
    }

    private static boolean isClickable(ViewBean v) {
        return switch (v.type) {
            case BUTTON, MATERIALBUTTON, FAB, CHECKBOX, SWITCH, RADIOBUTTON, SIGNINBUTTON -> true;
            default -> false;
        };
    }

    private static boolean isHorizontalProgress(ViewBean v) {
        return v.progressStyle != null && v.progressStyle.toLowerCase(Locale.ROOT).contains("horizontal");
    }

    /** @param dynamicColor state field / local with the background color (setBackgroundColor block), or null */
    private String background(LayoutBean l, String dynamicColor, String dynamicImage) {
        String image = l.backgroundResource == null || l.backgroundResource.isEmpty() || "NONE".equals(l.backgroundResource)
                ? null : project.images.get(l.backgroundResource);
        boolean hasColor = dynamicColor != null || l.backgroundColor != 0 && isSet(l.backgroundColor);
        String colorExpr = dynamicColor != null ? dynamicColor : color(l.backgroundColor);
        if (image == null && dynamicImage == null) return hasColor ? "color: " + colorExpr : null;
        List<String> args = new ArrayList<>();
        if (hasColor) args.add("color: " + colorExpr);
        if (dynamicImage != null) {
            args.add("image: " + dynamicImage + ".isEmpty ? null : DecorationImage(image: AssetImage(" + dynamicImage
                    + "), fit: BoxFit.cover)");
        } else {
            args.add("image: " + call("DecorationImage", "image: AssetImage(" + str("assets/images/" + image) + ")", "fit: BoxFit.cover"));
        }
        return "decoration: " + call("BoxDecoration", args.toArray(new String[0]));
    }

    // ------------------------------------------------------------------ widgets

    /**
     * The widget itself (without size/margin decorations).
     *
     * @param wB      width given to the widget is bounded
     * @param hB      height given to the widget is bounded
     * @param wFill   the widget fills its width (match_parent / fixed / expanded)
     * @param hFill   the widget fills its height
     */
    private String content(ViewBean v, Ctx ctx, boolean wB, boolean hB, boolean wFill, boolean hFill) {
        String saved = colorOverride;
        String savedSize = textSizeOverride, savedTypeface = typefaceOverride, savedFont = fontOverride, savedAlign = alignOverride;
        alignOverride = dyn(ctx, "align", v.id) ? ident(v.id) + "Align" : null;
        colorOverride = dyn(ctx, "textColor", v.id) ? ident(v.id) + "TextColor" : null;
        textSizeOverride = dyn(ctx, "textSize", v.id) ? ident(v.id) + "TextSize" : null;
        typefaceOverride = dyn(ctx, "typeface", v.id) ? ident(v.id) + "Typeface" : null;
        fontOverride = dyn(ctx, "font", v.id) ? ident(v.id) + "Font" : null;
        try {
            return widget(v, ctx, wB, hB, wFill, hFill);
        } finally {
            colorOverride = saved;
            textSizeOverride = savedSize;
            typefaceOverride = savedTypeface;
            fontOverride = savedFont;
            alignOverride = savedAlign;
        }
    }

    private String widget(ViewBean v, Ctx ctx, boolean wB, boolean hB, boolean wFill, boolean hFill) {
        LayoutBean l = v.layout == null ? new LayoutBean() : v.layout;
        TextBean t = v.text == null ? new TextBean() : v.text;
        String id = ident(v.id);
        List<ViewBean> kids = children.getOrDefault(v.id, Collections.emptyList());
        boolean enabled = v.enabled != 0;

        switch (v.type) {
            case LINEAR, COLLAPSINGTOOLBAR, TEXTINPUTLAYOUT, RADIOGROUP -> {
                boolean vertical = l.orientation == LayoutBean.ORIENTATION_VERTICAL
                        || v.type == COLLAPSINGTOOLBAR || v.type == TEXTINPUTLAYOUT
                        || (v.type == RADIOGROUP && l.orientation != LayoutBean.ORIENTATION_HORIZONTAL);
                Ctx c = ctx.child(vertical ? 1 : 2, wB, hB);
                if (v.type == RADIOGROUP) {
                    c.radioGroup = v.id;
                    String group = radioGroup(v.id, kids, ctx.item);
                    return call("RadioGroup<String>", group, "child: " + flex(vertical, kids, l.gravity, c, vertical ? hFill : wFill));
                }
                return flex(vertical, kids, l.gravity, c, vertical ? hFill : wFill);
            }
            case RELATIVE -> {
                return stack(kids, l.gravity, ctx.child(0, wB, hB));
            }
            case VSCROLL, SWIPEREFRESH -> {
                Ctx c = ctx.child(1, wB, false);
                String column = flex(true, kids, l.gravity, c, false);
                if (wFill && wB) column = call("SizedBox", "width: double.infinity", "child: " + column);
                if (v.type == SWIPEREFRESH) {
                    String onRefresh = "() async {}";
                    String key = null;
                    if (!ctx.item && dyn(ctx, "refresh", v.id)) {
                        /* the indicator stays until a "setRefreshing false" block */
                        key = "key: " + id + "RefreshKey";
                        onRefresh = "() {\n"
                                + "  final completer = Completer<void>();\n"
                                + "  final manual = " + id + "RefreshManual;\n"
                                + "  " + id + "RefreshManual = false;\n"
                                + "  " + id + "Refresh = completer;\n"
                                + "  if (!manual) {\n"
                                + "    if (" + id + "OnRefresh != null) {\n"
                                + "      " + id + "OnRefresh!();\n"
                                + "    } else {\n"
                                + "      completer.complete();\n"
                                + "    }\n"
                                + "  }\n"
                                + "  return completer.future;\n"
                                + "}";
                    }
                    return call("RefreshIndicator",
                            key,
                            "onRefresh: " + onRefresh,
                            "child: " + call("SingleChildScrollView",
                                    "physics: const AlwaysScrollableScrollPhysics()", "child: " + column));
                }
                return call("SingleChildScrollView", "child: " + column);
            }
            case HSCROLL -> {
                Ctx c = ctx.child(2, false, hB);
                return call("SingleChildScrollView", "scrollDirection: Axis.horizontal",
                        "child: " + flex(false, kids, l.gravity, c, false));
            }
            case CARDVIEW -> {
                Ctx c = ctx.child(1, wB, hB);
                String col = kids.isEmpty() ? "SizedBox(width: 48, height: 48)" : flex(true, kids, l.gravity, c, hFill);
                boolean hasColor = l.backgroundColor != 0 && isSet(l.backgroundColor);
                String cardColor = dyn(ctx, "bg", v.id) ? "color: " + id + "BgColor" : hasColor ? "color: " + color(l.backgroundColor) : null;
                return call("Card", "margin: EdgeInsets.zero", cardColor,
                        dyn(ctx, "elevation", v.id) ? "elevation: " + id + "Elevation" : null,
                        dyn(ctx, "radius", v.id) ? "shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(" + id + "Radius))" : null,
                        "clipBehavior: Clip.antiAlias", "child: " + col);
            }
            case BUTTON, MATERIALBUTTON, SIGNINBUTTON -> {
                String handler = dyn(ctx, "enabled", v.id)
                        ? id + "Enabled ? " + clickHandler(v.id, !ctx.item) + " : null"
                        : enabled ? clickHandler(v.id, !ctx.item) : "null";
                List<String> style = new ArrayList<>();
                if (dyn(ctx, "bg", v.id)) style.add("backgroundColor: " + id + "BgColor");
                else if (l.backgroundColor != 0 && isSet(l.backgroundColor)) style.add("backgroundColor: " + color(l.backgroundColor));
                if (colorOverride != null) style.add("foregroundColor: " + colorOverride);
                else if (isSet(t.textColor) && t.textColor != 0) style.add("foregroundColor: " + color(t.textColor));
                String padding = edgeInsets(l.paddingLeft, l.paddingTop, l.paddingRight, l.paddingBottom);
                if (padding != null) style.add("padding: " + padding);
                String kind = v.type == MATERIALBUTTON ? "FilledButton" : v.type == SIGNINBUTTON ? "OutlinedButton" : "ElevatedButton";
                String label = v.type == SIGNINBUTTON && (t.text == null || t.text.isEmpty()) ? "Sign in with Google" : t.text;
                String longPress = longPressHandler(v, ctx);
                return call(kind,
                        "onPressed: " + handler,
                        longPress != null ? "onLongPress: " + longPress : null,
                        style.isEmpty() ? null : "style: " + call(kind + ".styleFrom", style.toArray(new String[0])),
                        "child: " + textWidget(textOf(v, label, ctx), t, l.gravity, false));
            }
            case TEXTVIEW -> {
                return textWidget(textOf(v, t.text, ctx), t, l.gravity, true);
            }
            case EDITTEXT, AUTOCOMPLETE, MULTIAUTOCOMPLETE, SEARCHVIEW, OTP -> {
                return textField(v, t, ctx);
            }
            case IMAGEVIEW, CIRCLEIMAGE -> {
                String fit = boxFit(v.image == null ? null : v.image.scaleType);
                String img = imageWidget(v.image == null ? null : v.image.resName, fit, v.type == CIRCLEIMAGE);
                if (img == null) img = "Icon(Icons.image, size: 48, color: Colors.grey)";
                if (dyn(ctx, "image", v.id)) {
                    /* setImage block: the asset is in the state */
                    String field = id + "Image";
                    String fitArg = v.type == CIRCLEIMAGE ? ", fit: BoxFit.cover" : fit != null ? ", fit: " + fit : "";
                    img = field + ".isEmpty\n    ? const Icon(Icons.image, size: 48, color: Colors.grey)\n    : "
                            + (helpers.contains("sketchImage") ? "sketchImage(" : "Image.asset(") + field + fitArg + ")";
                }
                if (dyn(ctx, "colorFilter", v.id)) {
                    img = call("ColorFiltered",
                            "colorFilter: ColorFilter.mode(" + id + "ColorFilter ?? Colors.white, BlendMode.modulate)", "child: " + img);
                }
                if (v.type == CIRCLEIMAGE) img = call("ClipOval", "child: " + img);
                return img;
            }
            case WEBVIEW -> {
                if (ctx.item) return placeholder("WebView");
                usesWebView = true;
                boolean state = dyn(ctx, "webState", v.id);
                field(id, "late final WebViewController " + id + " = WebViewController()\n"
                        + "    ..setJavaScriptMode(JavaScriptMode.unrestricted)\n"
                        + (state ? "    ..setNavigationDelegate(NavigationDelegate(onUrlChange: (change) => " + id
                        + "Changed(change.url), onPageFinished: " + id + "Changed))\n" : "")
                        + "    ..loadHtmlString('<html><body></body></html>');");
                if (state) {
                    methods.put(id + "Changed", "/// " + v.id + ": the URL and the history (getUrl, canGoBack, canGoForward blocks).\n"
                            + "Future<void> " + id + "Changed(String? url) async {\n"
                            + "  if (url != null) " + id + "Url = url;\n"
                            + "  " + id + "CanGoBack = await " + id + ".canGoBack();\n"
                            + "  " + id + "CanGoForward = await " + id + ".canGoForward();\n"
                            + "}");
                }
                return "WebViewWidget(controller: " + id + ")";
            }
            case PROGRESSBAR -> {
                if (isHorizontalProgress(v)) {
                    String value = v.max > 0 ? num(Math.max(0, Math.min(1, v.progress / (double) v.max))) : null;
                    if (dyn(ctx, "indeterminate", v.id)) {
                        return "LinearProgressIndicator(value: " + id + "Indeterminate ? null : " + (value == null ? "0.0" : value) + ")";
                    }
                    return value == null || "true".equals(v.indeterminate) ? "LinearProgressIndicator()"
                            : "LinearProgressIndicator(value: " + value + ")";
                }
                return "CircularProgressIndicator()";
            }
            case LISTVIEW, RECYCLERVIEW, GRIDVIEW -> {
                return listView(v, ctx);
            }
            case SPINNER -> {
                if (ctx.item) return "DropdownButton<String>(items: const [], onChanged: null)";
                field(id + "Items", "List<String> " + id + "Items = [];");
                field(id + "Value", "String? " + id + "Value;");
                return call("DropdownButton<String>",
                        "value: " + id + "Value",
                        "items: " + id + "Items.map((e) => DropdownMenuItem(value: e, child: Text(e))).toList()",
                        "onChanged: " + enabledOr(v, ctx, isWired(v.id, "onItemSelected")
                                ? "(value) {\n  setState(() => " + id + "Value = value);\n  "
                                + eventMethodName(v.id, "ItemSelected") + "(" + id + "Items.indexOf(value ?? ''));\n}"
                                : "(value) => setState(() => " + id + "Value = value)"));
            }
            case CHECKBOX, SWITCH -> {
                String value;
                String onChanged;
                if (ctx.item) {
                    value = dyn(ctx, "checked", v.id) ? id + "Checked" : v.checked == 1 ? "true" : "false";
                    onChanged = "(value) {}";
                } else {
                    field(id, "bool " + id + " = " + (v.checked == 1) + ";");
                    value = id;
                    String newValue = "value" + (v.type == CHECKBOX ? " ?? false" : "");
                    List<String> calls = new ArrayList<>();
                    if (isWired(v.id, "onCheckedChange")) calls.add(eventMethodName(v.id, "CheckedChange") + "(" + newValue + ");");
                    if (screenScope != null && screenScope.has("OnChecked", v.id)) calls.add(id + "OnChecked?.call(" + newValue + ");");
                    if (hasClick(v.id)) calls.add(clickHandler(v.id, true) + "();");
                    onChanged = calls.isEmpty() ? "(value) => setState(() => " + id + " = " + newValue + ")"
                            : "(value) {\n  setState(() => " + id + " = " + newValue + ");\n  " + String.join("\n  ", calls) + "\n}";
                    onChanged = enabledOr(v, ctx, onChanged);
                }
                String control = call(v.type == CHECKBOX ? "Checkbox" : "Switch", "value: " + value, "onChanged: " + onChanged);
                String label = (t.text == null || t.text.isEmpty()) && !dyn(ctx, "text", v.id)
                        ? null : textWidget(textOf(v, t.text, ctx), t, 0, false);
                if (label == null) return control;
                List<String> row = v.type == CHECKBOX ? Arrays.asList(control, label) : Arrays.asList(label, control);
                return call("Row", "mainAxisSize: MainAxisSize.min", "children: " + list(row));
            }
            case RADIOBUTTON -> {
                String radio = "Radio<String>(value: " + str(v.id) + ")";
                String label = (t.text == null || t.text.isEmpty()) && !dyn(ctx, "text", v.id)
                        ? null : textWidget(textOf(v, t.text, ctx), t, 0, false);
                String w = label == null ? radio
                        : call("Row", "mainAxisSize: MainAxisSize.min", "children: " + list(Arrays.asList(radio, label)));
                if (ctx.radioGroup == null) {
                    /* a RadioButton outside of a RadioGroup is its own group */
                    w = call("RadioGroup<String>", radioGroup(v.id, Collections.singletonList(v), ctx.item), "child: " + w);
                }
                return w;
            }
            case SEEKBAR -> {
                double max = v.max > 0 ? v.max : 100;
                if (ctx.item) {
                    String itemMax = dyn(ctx, "max", v.id) ? id + "Max" : num(max);
                    String itemValue = dyn(ctx, "progress", v.id) ? id + "Progress.clamp(0.0, " + itemMax + ")"
                            : num(Math.max(0, Math.min(v.progress, max)));
                    if (dyn(ctx, "max", v.id) && !dyn(ctx, "progress", v.id)) itemValue = itemValue + ".toDouble().clamp(0.0, " + itemMax + ")";
                    return "Slider(value: " + itemValue + ", max: " + itemMax + ", onChanged: " + enabledOr(v, ctx, "(value) {}") + ")";
                }
                field(id, "double " + id + " = " + num(Math.max(0, Math.min(v.progress, max))) + ";");
                String onChanged = isWired(v.id, "onProgressChanged")
                        ? "(value) {\n  setState(() => " + id + " = value);\n  " + eventMethodName(v.id, "ProgressChanged") + "(value);\n}"
                        : "(value) => setState(() => " + id + " = value)";
                return call("Slider", "value: " + id, "max: " + (dyn(ctx, "max", v.id) ? id + "Max" : num(max)),
                        "onChanged: " + enabledOr(v, ctx, onChanged),
                        isWired(v.id, "onStartTrackingTouch") ? "onChangeStart: (value) => " + eventMethodName(v.id, "StartTrackingTouch") + "()" : null,
                        isWired(v.id, "onStopTrackingTouch") ? "onChangeEnd: (value) => " + eventMethodName(v.id, "StopTrackingTouch") + "()" : null);
            }
            case CALENDAR, DATEPICKER -> {
                if (!ctx.item && dyn(ctx, "calendar", v.id)) {
                    /* calendarViewSetDate / SetMinDate / SetMaxDate blocks */
                    calendarFields(v);
                    String d = id + "Date", min = id + "Min", max = id + "Max";
                    return call("CalendarDatePicker",
                            "key: ValueKey(Object.hash(" + d + ", " + min + ", " + max + "))",
                            "initialDate: " + d + ".isBefore(" + min + ") ? " + min + " : " + d + ".isAfter(" + max + ") ? " + max + " : " + d,
                            "firstDate: " + min,
                            "lastDate: " + max,
                            "onDateChanged: (date) => setState(() => " + d + " = date)");
                }
                return call("CalendarDatePicker",
                        "initialDate: DateTime.now()",
                        "firstDate: DateTime(1900)",
                        "lastDate: DateTime(2100)",
                        "onDateChanged: (date) {}");
            }
            case TIMEPICKER -> {
                return call("OutlinedButton.icon",
                        "icon: const Icon(Icons.access_time)",
                        "label: const Text('Pick a time')",
                        "onPressed: () => showTimePicker(context: context, initialTime: TimeOfDay.now())");
            }
            case DIGITALCLOCK -> {
                return call("StreamBuilder<DateTime>",
                        "stream: Stream.periodic(const Duration(seconds: 1), (_) => DateTime.now())",
                        "builder: (context, snapshot) => Text(TimeOfDay.fromDateTime(snapshot.data ?? DateTime.now()).format(context)"
                                + (t.textSize > 0 ? ", style: TextStyle(fontSize: " + t.textSize + ")" : "") + ")");
            }
            case ANALOGCLOCK -> {
                return "Icon(Icons.access_time, size: 96)";
            }
            case RATINGBAR -> {
                int stars = intAttr(v.inject, "numStars", 5);
                if (ctx.item) {
                    return "Row(mainAxisSize: MainAxisSize.min, children: List.generate(" + stars
                            + ", (i) => const Icon(Icons.star_border, color: Colors.amber)))";
                }
                field(id, "double " + id + " = 0;");
                return call("Row", "mainAxisSize: MainAxisSize.min",
                        "children: List.generate(" + (dyn(ctx, "numStars", v.id) ? id + "NumStars" : String.valueOf(stars))
                                + ", (i) => " + call("IconButton",
                                "icon: Icon(i < " + id + " ? Icons.star : Icons.star_border, color: Colors.amber)",
                                "onPressed: () => setState(() => " + id + " = i + 1.0)") + ")");
            }
            case TABLAYOUT -> {
                return call("DefaultTabController", "length: 3",
                        "child: TabBar(tabs: const [Tab(text: 'Tab 1'), Tab(text: 'Tab 2'), Tab(text: 'Tab 3')])");
            }
            case VIEWPAGER -> {
                boolean custom = v.customView != null && project.customViews.containsKey(v.customView);
                if (custom || dyn(ctx, "pager", v.id) || dyn(ctx, "data", v.id)) return listView(v, ctx);
                return "PageView(children: const [Center(child: Text('Page 1')), Center(child: Text('Page 2')), Center(child: Text('Page 3'))])";
            }
            case BOTTOMNAV -> {
                String selected = "0";
                String onSelected = "(index) {}";
                if (!ctx.item) {
                    field(id + "Index", "int " + id + "Index = 0;");
                    selected = id + "Index";
                    onSelected = "(index) => setState(() => " + id + "Index = index)";
                }
                return call("NavigationBar",
                        "selectedIndex: " + selected,
                        "onDestinationSelected: " + onSelected,
                        "destinations: const [\n"
                                + "  NavigationDestination(icon: Icon(Icons.home), label: 'Home'),\n"
                                + "  NavigationDestination(icon: Icon(Icons.search), label: 'Search'),\n"
                                + "  NavigationDestination(icon: Icon(Icons.person), label: 'Profile'),\n"
                                + "]");
            }
            case BADGE -> {
                return "Badge(label: Text(" + str(t.text == null || t.text.isEmpty() ? "1" : t.text) + "))";
            }
            case ADVIEW -> {
                if (ctx.item) return placeholder(typeName(v));
                /* an AdView shows nothing until an "AdView load" block loads an ad */
                if (!dyn(ctx, "banner", v.id)) return "const SizedBox.shrink()";
                String b = id + "Banner";
                return b + " != null && " + b + "Loaded\n"
                        + "    ? SizedBox(\n"
                        + "        width: " + b + "!.size.width.toDouble(),\n"
                        + "        height: " + b + "!.size.height.toDouble(),\n"
                        + "        child: AdWidget(ad: " + b + "!),\n"
                        + "      )\n"
                        + "    : const SizedBox.shrink()";
            }
            case VIDEOVIEW -> {
                if (ctx.item || !dyn(ctx, "video", v.id)) return placeholder(typeName(v));
                String c = id + "Video";
                return c + " != null && " + c + "!.value.isInitialized\n"
                        + "    ? Center(child: AspectRatio(aspectRatio: " + c + "!.value.aspectRatio, child: VideoPlayer(" + c + "!)))\n"
                        + "    : const ColoredBox(color: Colors.black)";
            }
            case FAB -> {
                return call("FloatingActionButton", "onPressed: " + clickHandler(v.id, !ctx.item), "child: const Icon(Icons.add)");
            }
            default -> {
                if (!kids.isEmpty()) {
                    return flex(true, kids, l.gravity, ctx.child(1, wB, hB), hFill);
                }
                return placeholder(typeName(v));
            }
        }
    }

    private String text(String value, TextBean t, int gravity, boolean withColor) {
        return textWidget(str(value == null ? "" : value), t, gravity, withColor);
    }

    /** Text widget of a Dart String expression. */
    private String textWidget(String expr, TextBean t, int gravity, boolean withColor) {
        List<String> args = new ArrayList<>();
        args.add(expr);
        int h = gravity & 0x07;
        if (alignOverride != null) args.add("textAlign: " + alignOverride);
        else if (h == 1) args.add("textAlign: TextAlign.center");
        else if (h == 5) args.add("textAlign: TextAlign.right");
        if (t.singleLine == 1) {
            args.add("maxLines: 1");
            args.add("overflow: TextOverflow.ellipsis");
        } else if (t.line > 0) {
            args.add("maxLines: " + t.line);
        }
        String style = textStyle(t, withColor, false);
        if (style != null) args.add("style: " + style);
        return call("Text", args.toArray(new String[0]));
    }

    private String textStyle(TextBean t, boolean withColor, boolean hint) {
        List<String> args = new ArrayList<>();
        if (!hint && textSizeOverride != null) args.add("fontSize: " + textSizeOverride);
        else if (t.textSize > 0) args.add("fontSize: " + t.textSize);
        int c = hint ? t.hintColor : t.textColor;
        if (!hint && colorOverride != null) args.add("color: " + colorOverride);
        else if (withColor && c != 0 && isSet(c)) args.add("color: " + color(c));
        if (!hint) {
            if (typefaceOverride != null) {
                args.add("fontWeight: " + typefaceOverride + " & 1 != 0 ? FontWeight.bold : FontWeight.normal");
                args.add("fontStyle: " + typefaceOverride + " & 2 != 0 ? FontStyle.italic : FontStyle.normal");
            } else {
                if (t.textType == TextBean.TEXT_TYPE_BOLD || t.textType == TextBean.TEXT_TYPE_BOLDITALIC) {
                    args.add("fontWeight: FontWeight.bold");
                }
                if (t.textType == TextBean.TEXT_TYPE_ITALIC || t.textType == TextBean.TEXT_TYPE_BOLDITALIC) {
                    args.add("fontStyle: FontStyle.italic");
                }
            }
            if (fontOverride != null) {
                args.add("fontFamily: " + fontOverride);
            } else if (t.textFont != null && !t.textFont.isEmpty() && !"default_font".equals(t.textFont)
                    && project.fonts.containsKey(t.textFont)) {
                usedFonts.add(t.textFont);
                args.add("fontFamily: " + str(t.textFont));
            }
        }
        if (args.isEmpty()) return null;
        return call("TextStyle", args.toArray(new String[0]));
    }

    private String textField(ViewBean v, TextBean t, Ctx ctx) {
        String id = ident(v.id);
        List<String> args = new ArrayList<>();
        if (!ctx.item) {
            field(id, "final TextEditingController " + id + " = TextEditingController("
                    + (t.text == null || t.text.isEmpty() ? "" : "text: " + str(t.text)) + ");");
            disposals.add(id + ".dispose();");
            args.add("controller: " + id);
        }
        boolean outlined = false;
        ViewBean parent = v.parent == null ? null : byId.get(v.parent);
        if (parent != null && parent.type == TEXTINPUTLAYOUT) outlined = true;
        List<String> deco = new ArrayList<>();
        String hint = t.hint == null ? "" : t.hint;
        boolean dynamicHint = dyn(ctx, "hint", v.id);
        String hintExpr = dynamicHint ? id + "Hint" : str(hint);
        if (dynamicHint) hint = hint.isEmpty() ? " " : hint;
        if (outlined) {
            if (!hint.isEmpty()) deco.add("labelText: " + hintExpr);
            deco.add("border: const OutlineInputBorder()");
        } else if (!hint.isEmpty()) {
            deco.add("hintText: " + hintExpr);
            String hintStyle = textStyle(t, true, true);
            if (hintStyle != null && t.hintColor != 0 && isSet(t.hintColor)) deco.add("hintStyle: " + hintStyle);
        }
        if (v.type == SEARCHVIEW) {
            deco.add("prefixIcon: const Icon(Icons.search)");
            if (hint.isEmpty()) deco.add("hintText: 'Search'");
        }
        if (v.type == OTP) {
            deco.add("counterText: ''");
            if (hint.isEmpty()) deco.add("hintText: '••••••'");
        }
        if (dyn(ctx, "hintColor", v.id)) deco.add((outlined ? "labelStyle" : "hintStyle") + ": TextStyle(color: " + id + "HintColor)");
        if (dyn(ctx, "error", v.id)) deco.add("errorText: " + id + "Error");
        if (!deco.isEmpty()) args.add("decoration: " + call("InputDecoration", deco.toArray(new String[0])));
        if (!ctx.item && dyn(ctx, "focus", v.id)) args.add("focusNode: " + id + "Focus");
        String style = textStyle(t, true, false);
        if (v.type == OTP) {
            args.add("textAlign: TextAlign.center");
            args.add("maxLength: 6");
            args.add("keyboardType: TextInputType.number");
            style = "const TextStyle(fontSize: 24, letterSpacing: 12)";
        } else {
            String keyboard = keyboardType(t.inputType);
            if (keyboard != null) args.add("keyboardType: " + keyboard);
        }
        boolean password = isPassword(t.inputType);
        if (password) args.add("obscureText: true");
        if (style != null) args.add("style: " + style);
        int h = (v.layout == null ? 0 : v.layout.gravity) & 0x07;
        if (dyn(ctx, "align", v.id)) args.add("textAlign: " + id + "Align ?? TextAlign.start");
        else if (h == 1 && v.type != OTP) args.add("textAlign: TextAlign.center");
        if (dyn(ctx, "maxLines", v.id)) {
            args.add("maxLines: " + id + "MaxLines");
        } else if (password || t.singleLine == 1 || v.type == SEARCHVIEW || v.type == OTP) {
            args.add("maxLines: 1");
        } else if (t.line > 0) {
            args.add("maxLines: " + t.line);
        } else {
            args.add("maxLines: null");
        }
        if (dyn(ctx, "enabled", v.id)) args.add("enabled: " + id + "Enabled");
        else if (v.enabled == 0) args.add("enabled: false");
        if (!ctx.item && isWired(v.id, "onTextChanged")) args.add("onChanged: " + eventMethodName(v.id, "TextChanged"));
        if (ctx.item) {
            /* ListView item: no controller; the text set by onBindCustomView (or of the designer) is the initial value */
            boolean dynText = dyn(ctx, "text", v.id);
            String initial = dynText ? id + "Text" : t.text == null || t.text.isEmpty() ? null : str(t.text);
            if (initial != null) {
                if (dynText) args.add(0, "key: ValueKey(" + id + "Text)");
                args.add(dynText ? 1 : 0, "initialValue: " + initial);
                return call("TextFormField", args.toArray(new String[0]));
            }
        }
        return call("TextField", args.toArray(new String[0]));
    }

    private static String keyboardType(int inputType) {
        int cls = inputType & 0x0f;
        int variation = inputType & 0xff0;
        if (cls == 2) return (inputType & 0x2000) != 0 ? "const TextInputType.numberWithOptions(decimal: true)" : "TextInputType.number";
        if (cls == 3) return "TextInputType.phone";
        if (cls == 4) return "TextInputType.datetime";
        if (cls == 1 && variation == 0x20) return "TextInputType.emailAddress";
        if (cls == 1 && variation == 0x10) return "TextInputType.url";
        return null;
    }

    private static boolean isPassword(int inputType) {
        int cls = inputType & 0x0f;
        int variation = inputType & 0xff0;
        return (cls == 1 && (variation == 0x80 || variation == 0xe0 || variation == 0x90)) || (cls == 2 && variation == 0x10);
    }

    private String listView(ViewBean v, Ctx ctx) {
        String id = ident(v.id);
        String data = id + "Data";
        boolean grid = v.type == GRIDVIEW;
        String item;
        List<ViewBean> custom = v.customView == null || v.customView.isEmpty() || "none".equalsIgnoreCase(v.customView)
                ? null : project.customViews.get(v.customView);
        if (custom != null) {
            String method = "_build" + capitalize(id) + "Item";
            if (!methods.containsKey(method)) {
                /* the custom view is generated with its own index (it is a different layout file) */
                Map<String, List<ViewBean>> savedChildren = children;
                Map<String, ViewBean> savedById = byId;
                index(custom);
                /* onBindCustomView: its blocks set local variables the item's widgets use */
                String bind = "";
                Scope bindScope = null;
                List<BlockBean> bindCode = ctx.item ? null : bindBlocks.get(v.id);
                if (bindCode != null) {
                    Map<String, ViewBean> itemViews = new HashMap<>();
                    for (ViewBean iv : custom) if (iv != null && iv.id != null) itemViews.put(iv.id, iv);
                    bindScope = new Scope(true, itemViews, new LinkedHashMap<>());
                    Scope savedLogic = logicScope;
                    logicScope = bindScope;
                    bind = blocks(bindCode);
                    logicScope = savedLogic;
                }
                Scope savedItem = itemScope;
                itemScope = bindScope;
                Ctx itemCtx = new Ctx(1, true, false);
                itemCtx.item = true;
                String body = flex(true, rootsOf(custom), 0, itemCtx, false);
                itemScope = savedItem;
                children = savedChildren;
                byId = savedById;
                StringBuilder code = new StringBuilder();
                if (bindScope != null) {
                    if (bind.matches("(?s).*\\bposition\\b.*")) code.append("  final position = index;\n");
                    for (String decl : bindScope.decls.values()) code.append("  ").append(decl).append('\n');
                    if (!bind.isEmpty()) code.append(indent(bind, "  ")).append('\n');
                }
                methods.put(method, "/// Item of " + v.id + " (custom view " + v.customView + ".xml).\n"
                        + (bindScope != null ? "/// The onBindCustomView blocks set its widgets.\n"
                        : "/// " + data + "[index] holds the data of the item.\n")
                        + "Widget " + method + "(BuildContext context, int index) {\n"
                        + code
                        + "  return " + indentRest(body, "  ") + ";\n"
                        + "}");
            }
            item = "(context, index) => " + method + "(context, index)";
            if (!ctx.item && isWired(v.id, "onItemClicked")) {
                item = "(context, index) => InkWell(\n  onTap: () => " + eventMethodName(v.id, "ItemClicked")
                        + "(index),\n  child: " + method + "(context, index),\n)";
            }
        } else {
            boolean checked = !ctx.item && dyn(ctx, "checkedItems", v.id);
            String selected = checked ? "  selected: " + id + "CheckedItems.contains(index),\n" : "";
            if (!ctx.item && isWired(v.id, "onItemClicked")) {
                item = "(context, index) => ListTile(\n  title: Text('${" + data + "[index]}'),\n" + selected + "  onTap: () => "
                        + eventMethodName(v.id, "ItemClicked") + "(index),\n)";
            } else if (checked) {
                item = "(context, index) => ListTile(\n  title: Text('${" + data + "[index]}'),\n" + selected + ")";
            } else {
                item = "(context, index) => ListTile(title: Text('${" + data + "[index]}'))";
            }
        }
        if (ctx.item) {
            return placeholder(v.type == VIEWPAGER ? "ViewPager" : grid ? "GridView" : "ListView");
        }
        field(data, "List<dynamic> " + data + " = [];");
        if (v.type == VIEWPAGER) {
            boolean pager = dyn(ctx, "pager", v.id);
            return call("PageView.builder",
                    pager ? "controller: " + id + "Pager" : null,
                    pager ? "onPageChanged: (page) => setState(() => " + id + "Page = page)" : null,
                    "itemCount: " + data + ".length",
                    "itemBuilder: " + item);
        }
        if (grid) {
            int columns = intAttr(v.inject, "numColumns", 2);
            return call("GridView.builder",
                    "shrinkWrap: true",
                    dyn(ctx, "scroll", v.id) ? "controller: " + ident(v.id) + "Scroll" : null,
                    "gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(crossAxisCount: "
                            + (dyn(ctx, "columns", v.id) ? id + "Columns" : String.valueOf(Math.max(1, columns))) + ")",
                    "itemCount: " + data + ".length",
                    "itemBuilder: " + item);
        }
        return call("ListView.builder",
                "shrinkWrap: true",
                dyn(ctx, "scroll", v.id) ? "controller: " + ident(v.id) + "Scroll" : null,
                "itemCount: " + data + ".length",
                "itemBuilder: " + item);
    }

    /** groupValue + onChanged of a RadioGroup (the selected RadioButton id is kept in the state). */
    private String radioGroup(String groupId, List<ViewBean> kids, boolean item) {
        String initial = null;
        for (ViewBean kid : kids) {
            if (kid.type == RADIOBUTTON && kid.checked == 1) initial = kid.id;
        }
        if (item) {
            return "groupValue: " + (initial == null ? "null" : str(initial)) + ",\nonChanged: (value) {}";
        }
        String var = ident(groupId) + "Value";
        field(var, "String? " + var + (initial == null ? "" : " = " + str(initial)) + ";");
        return "groupValue: " + var + ",\nonChanged: (value) => setState(() => " + var + " = value)";
    }

    /** {@code Image.asset} of an image resource, or null if the project has no such image. */
    private String imageWidget(String resName, String fit, boolean circle) {
        if (resName == null || resName.isEmpty() || "NONE".equals(resName)) return null;
        String file = project.images.get(resName);
        if (file == null) return null;
        List<String> args = new ArrayList<>();
        args.add(str("assets/images/" + file));
        if (circle) args.add("fit: BoxFit.cover");
        else if (fit != null) args.add("fit: " + fit);
        return call("Image.asset", args.toArray(new String[0]));
    }

    private static String boxFit(String scaleType) {
        if (scaleType == null) return null;
        return switch (scaleType) {
            case "CENTER" -> "BoxFit.none";
            case "CENTER_CROP" -> "BoxFit.cover";
            case "CENTER_INSIDE" -> "BoxFit.scaleDown";
            case "FIT_XY" -> "BoxFit.fill";
            case "FIT_CENTER", "FIT_START", "FIT_END" -> "BoxFit.contain";
            default -> null;
        };
    }

    /** Handler for the onClick event of a view: a method (created once) or an empty closure. */
    private String clickHandler(String viewId, boolean stateful) {
        if (screen == null || !stateful) return "() {}";
        String name = eventMethodName(viewId, "Click");
        if (!methods.containsKey(name)) {
            boolean hasEvent = screen.clickEvents.contains(viewId);
            methods.put(name, "/// " + viewId + " onClick\n"
                    + "void " + name + "() {\n"
                    + (hasEvent ? "  // TODO: the blocks of this event aren't converted to Dart yet, write the code here.\n"
                    : "  // Called when " + viewId + " is clicked.\n")
                    + navigationHint()
                    + "}");
        }
        if (screenScope != null && screenScope.has("OnClick", viewId)) {
            /* a "When view clicked" block replaces the listener (like setOnClickListener) */
            return "(() => (" + ident(viewId) + "OnClick ?? " + name + ")())";
        }
        return name;
    }

    private String navigationHint() {
        for (Screen s : project.screens) {
            if (s != screen) {
                return "  // Open another screen: Navigator.pushNamed(context, " + str(s.route) + ");\n";
            }
        }
        return "";
    }

    private String placeholder(String name) {
        usesPlaceholder = true;
        return "SketchPlaceholder(" + str(name) + ")";
    }

    private void field(String name, String declaration) {
        fields.putIfAbsent(name, declaration);
    }

    private static String typeName(ViewBean v) {
        return switch (v.type) {
            case ADVIEW -> "AdView";
            case MAPVIEW -> "MapView";
            case VIDEOVIEW -> "VideoView";
            case PATTERNLOCK -> "PatternLockView";
            case WAVESIDEBAR -> "WaveSideBar";
            case LOTTIE -> "LottieAnimationView";
            case YOUTUBE -> "YouTubePlayerView";
            case CODEVIEW -> "CodeView";
            default -> v.convert != null && !v.convert.isEmpty() ? v.convert
                    : v.customView != null && !v.customView.isEmpty() ? v.customView : "View " + v.id;
        };
    }

    private static int intAttr(String inject, String attr, int fallback) {
        if (inject == null) return fallback;
        Matcher m = Pattern.compile(attr + "\\s*=\\s*\"(\\d+)\"").matcher(inject);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    // ------------------------------------------------------------------ code helpers

    static String call(String name, String... args) {
        List<String> list = new ArrayList<>();
        for (String a : args) if (a != null) list.add(a);
        if (list.isEmpty()) return name + "()";
        String flat = name + "(" + String.join(", ", list) + ")";
        if (flat.length() <= 80 && !flat.contains("\n")) return flat;
        StringBuilder sb = new StringBuilder(name).append("(\n");
        for (String a : list) sb.append(indent(a, "  ")).append(",\n");
        return sb.append(")").toString();
    }

    static String list(List<String> items) {
        if (items.isEmpty()) return "[]";
        String flat = "[" + String.join(", ", items) + "]";
        if (flat.length() <= 80 && !flat.contains("\n")) return flat;
        StringBuilder sb = new StringBuilder("[\n");
        for (String a : items) sb.append(indent(a, "  ")).append(",\n");
        return sb.append("]").toString();
    }

    static String indent(String code, String prefix) {
        StringBuilder sb = new StringBuilder();
        String[] lines = code.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            if (!lines[i].isEmpty()) sb.append(prefix).append(lines[i]);
        }
        return sb.toString();
    }

    /** Indents all lines but the first one. */
    static String indentRest(String code, String prefix) {
        int nl = code.indexOf('\n');
        if (nl < 0) return code;
        return code.substring(0, nl + 1) + indent(code.substring(nl + 1), prefix);
    }

    static String str(String value) {
        StringBuilder sb = new StringBuilder("'");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '$' -> sb.append("\\$");
                case '\n' -> sb.append("\\n");
                case '\r' -> {
                }
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('\'').toString();
    }

    static String color(int argb) {
        return String.format(Locale.US, "Color(0x%08X)", argb);
    }

    /** Sketchware stores "no color" as 0xffffff. */
    static boolean isSet(int color) {
        return color != 0xffffff;
    }

    static String edgeInsets(int left, int top, int right, int bottom) {
        if (left == 0 && top == 0 && right == 0 && bottom == 0) return null;
        if (left == top && top == right && right == bottom) return "EdgeInsets.all(" + left + ")";
        if (left == right && top == bottom) {
            if (top == 0) return "EdgeInsets.symmetric(horizontal: " + left + ")";
            if (left == 0) return "EdgeInsets.symmetric(vertical: " + top + ")";
            return "EdgeInsets.symmetric(horizontal: " + left + ", vertical: " + top + ")";
        }
        return "EdgeInsets.fromLTRB(" + left + ", " + top + ", " + right + ", " + bottom + ")";
    }

    static String dim(double value) {
        if (Double.isInfinite(value)) return "double.infinity";
        return num(value);
    }

    static String num(double value) {
        if (value == Math.rint(value)) return Long.toString((long) value);
        String s = String.format(Locale.US, "%.3f", value);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** A valid Dart identifier for a view id. */
    static String ident(String id) {
        if (id == null || id.isEmpty()) return "view";
        StringBuilder sb = new StringBuilder();
        for (char c : id.toCharArray()) {
            sb.append(Character.isLetterOrDigit(c) && c < 128 || c == '_' ? c : '_');
        }
        String s = sb.toString();
        if (Character.isDigit(s.charAt(0))) s = "v" + s;
        if (RESERVED.contains(s)) s = s + "View";
        return s;
    }

    static String capitalize(String s) {
        if (s.isEmpty()) return s;
        int i = 0;
        while (i < s.length() - 1 && s.charAt(i) == '_') i++;
        return Character.toUpperCase(s.charAt(i)) + s.substring(i + 1);
    }

    static String activityName(String fileName) {
        StringBuilder sb = new StringBuilder();
        for (String part : fileName.split("_")) {
            if (!part.isEmpty()) sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb + "Activity";
    }

    /** Dart package name (lowercase_with_underscores) from the last part of the Android package. */
    public static String packageName(String androidPackage) {
        String last = androidPackage == null ? "" : androidPackage.substring(androidPackage.lastIndexOf('.') + 1);
        String s = last.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (s.isEmpty() || !Character.isLetter(s.charAt(0)) || RESERVED.contains(s) || s.equals("flutter") || s.equals("test")) {
            s = "sketchware_" + (s.isEmpty() ? "app" : s.replaceAll("^[^a-z]+", ""));
            if (s.endsWith("_")) s = s + "app";
        }
        return s;
    }

    /** pubspec version (major.minor.patch+build). */
    static String version(String name, String code) {
        List<String> parts = new ArrayList<>();
        if (name != null) {
            for (String p : name.split("\\.")) {
                String digits = p.replaceAll("[^0-9]", "");
                if (!digits.isEmpty()) parts.add(String.valueOf(Integer.parseInt(digits.length() > 9 ? digits.substring(0, 9) : digits)));
                if (parts.size() == 3) break;
            }
        }
        while (parts.size() < 3) parts.add(parts.isEmpty() ? "1" : "0");
        String build = code == null ? "1" : code.replaceAll("[^0-9]", "");
        if (build.isEmpty()) build = "1";
        return String.join(".", parts) + "+" + build;
    }

    static String yaml(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"";
    }

    static String shell(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /** Dart class name of a screen from the Sketchware file name ({@code main} → {@code MainScreen}). */
    public static String screenClassName(String fileName) {
        StringBuilder sb = new StringBuilder();
        for (String part : fileName.split("[^A-Za-z0-9]")) {
            if (!part.isEmpty()) sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        if (sb.length() == 0 || Character.isDigit(sb.charAt(0))) sb.insert(0, "S");
        return sb + "Screen";
    }
}
