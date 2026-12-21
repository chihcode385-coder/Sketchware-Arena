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
                FIREBASE = 6, FIREBASE_AUTH = 12, INTERSTITIAL_AD = 13, FIREBASE_STORAGE = 14, REWARDED_AD = 22,
                BLUETOOTH = 20, GOOGLE_LOGIN = 31, FIREBASE_AUTH_PHONE = 28, CLOUD_MESSAGE = 30, ASYNCTASK = 36,
                FRAGMENT_ADAPTER = 27;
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
        /** menu resource name (res/menu of the Resource page) → its items {id name, title} ("Menu get menu from file") */
        public Map<String, List<String[]>> menus = new LinkedHashMap<>();

        /* ---- pages of the Design drawer (FlutterExtras) ---- */
        /** pub.dev packages of the Library page: {name, version constraint ("" = any), import ("1"/"0")} */
        public List<String[]> pubPackages = new ArrayList<>();
        /** Dart files of the Dart manager (paths under lib/) imported by main.dart */
        public List<String> dartImports = new ArrayList<>();
        /** contents of the Dart files of the Dart manager (path under lib/ → code): Widget classes for custom widgets */
        public Map<String, String> dartSources = new LinkedHashMap<>();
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
        /** Google Maps API key of the library manager (null: not set) */
        public String googleMapsKey;
        /** Web client id of the Firebase settings (Google sign-in: serverClientId), or null */
        public String googleWebClientId;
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
    /** Intents of the screen that open another app ("set app package" block) */
    private final Set<String> appIntents = new HashSet<>();
    /** ViewPagers with a FragmentAdapter (setFragmentAdapter block): pager id (ident) → adapter component */
    private final Map<String, String> pagerAdapters = new HashMap<>();
    /** Permissions removed by "Permission Command Block: remove" (they aren't requested / declared) */
    private final Set<String> removedPermissions = new LinkedHashSet<>();
    /** Permissions requested when the app starts ("Permission Command Block: add") */
    private final Set<String> requestedPermissions = new LinkedHashSet<>();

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
    /** activity events of the screen (onStart, onResume, onCreateOptionsMenu, ...) → their method body */
    private final Map<String, String> activityEvents = new LinkedHashMap<>();
    /** the screen has an options menu (onCreateOptionsMenu / menu blocks): AppBar actions */
    private boolean usesOptionsMenu;
    /** views of registerForContextMenu: a long press opens the context menu (onCreateContextMenu) */
    private final Set<String> contextMenuViews = new LinkedHashSet<>();
    /** the blocks of onCreateContextMenu are converted: the menu blocks fill the context menu */
    private boolean inContextMenu;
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

    /**
     * Sketchware Arena Hot Reload: a debug build reports the URI of its Dart VM service to the hot reload session
     * of the Ubuntu terminal (127.0.0.1:47115, the terminal shares the phone's network), which then runs
     * {@code flutter attach --debug-url}. Release builds skip it.
     */
    static final String HOT_RELOAD_HELLO = """
            /// Sketchware Arena Hot Reload: tells the hot reload session of the Ubuntu terminal where the Dart VM
            /// service of this debug build listens (127.0.0.1:47115). Does nothing in release builds.
            void sketchHotReloadHello() {
              if (const bool.fromEnvironment('dart.vm.product')) return;
              Future<void> hello() async {
                var delay = 3;
                while (true) {
                  try {
                    final uri = (await sketch_dev.Service.getInfo()).serverUri;
                    if (uri == null) return;
                    final socket = await sketch_io.Socket.connect('127.0.0.1', 47115, timeout: const Duration(seconds: 2));
                    socket.write('$uri\\n');
                    await socket.flush();
                    await socket.close();
                    delay = 10;
                  } catch (_) {
                    delay = 3;
                  }
                  await Future<void>.delayed(Duration(seconds: delay));
                }
              }
              hello();
            }

            """;

    public FlutterGenerator(Project project) {
        this.project = project;
    }

    // ------------------------------------------------------------------ public API

    /** @return {@code lib/main.dart} */
    public String mainDart() {
        prepareCustomWidgets();
        StringBuilder screensCode = new StringBuilder();
        for (Screen s : project.screens) {
            screensCode.append('\n').append(screenClass(s));
        }
        StringBuilder out = new StringBuilder();
        out.append("// Generated by Sketchware Arena from the project's design.\n")
                .append("// Each Sketchware activity is a screen (route); the Android widgets of the designer are\n")
                .append("// converted to the equivalent Flutter widgets.\n\n")
                .append(imports.contains("async") ? "import 'dart:async';\n" : "")
                // Sketchware Arena Hot Reload (debug builds only, see sketchHotReloadHello)
                .append("import 'dart:developer' as sketch_dev;\n")
                .append(imports.contains("convert") ? "import 'dart:convert';\n" : "")
                .append(imports.contains("io") ? "import 'dart:io';\n" : "")
                .append(imports.contains("math") ? "import 'dart:math' as math;\n" : "")
                .append(imports.contains("typed_data") ? "import 'dart:typed_data';\n" : "")
                .append("import 'dart:io' as sketch_io;\n")
                .append("\n")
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
        if (helpers.contains("firebaseMessaging")) out.append("import 'package:firebase_messaging/firebase_messaging.dart';\n");
        if (admob) out.append("import 'package:google_mobile_ads/google_mobile_ads.dart';\n");
        /* "show": these packages export names that other packages export too (Marker, PlayerState, ...) */
        if (helpers.contains("maps")) {
            out.append("import 'package:google_maps_flutter/google_maps_flutter.dart'\n")
                    .append("    show AssetMapBitmap, BitmapDescriptor, CameraPosition, CameraUpdate, GoogleMap, GoogleMapController, InfoWindow,\n")
                    .append("        LatLng, MapType, Marker, MarkerId;\n");
        }
        if (helpers.contains("googleSignIn")) {
            out.append("import 'package:google_sign_in/google_sign_in.dart'\n")
                    .append("    show GoogleSignIn, GoogleSignInAccount, GoogleSignInException, GoogleSignInExceptionCode;\n");
        }
        if (helpers.contains("lottie")) out.append("import 'package:lottie/lottie.dart' show Lottie, LottieComposition;\n");
        if (helpers.contains("youtube")) {
            out.append("import 'package:youtube_player_iframe/youtube_player_iframe.dart'\n")
                    .append("    show YoutubePlayer, YoutubePlayerController, YoutubePlayerParams;\n");
        }
        if (helpers.contains("patternHash")) out.append("import 'package:crypto/crypto.dart' show md5, sha1;\n");
        if (helpers.contains("codeView")) {
            out.append("import 'package:re_highlight/languages/all.dart' show builtinAllLanguages;\n")
                    .append("import 'package:re_highlight/re_highlight.dart' show Highlight, TextSpanRenderer;\n")
                    .append("import 'package:re_highlight/styles/all.dart' show builtinAllThemes;\n");
        }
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
        for (String lib : customImports) {
            String uri = lib.startsWith("package:") || lib.startsWith("dart:") ? lib : "package:" + lib;
            if (out.indexOf("import '" + uri + "'") < 0) out.append("import ").append(str(uri)).append(";\n");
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
        if (helpers.contains("firebaseMessaging")) {
            /* Cloud Message: background messages with a notification are shown by the system; the ones that come
               while the app is open are shown by the Android runner (like the Notification component) */
            init.append("  FirebaseMessaging.onBackgroundMessage(sketchFcmBackground);\n")
                    .append("  FirebaseMessaging.onMessage.listen(sketchFcmForeground);\n")
                    .append("  FirebaseMessaging.instance.onTokenRefresh.listen((token) => sketchFcmToken = token);\n");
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
        if (helpers.contains("assetTexts")) init.append("  await sketchLoadAssets();\n");
        if (helpers.contains("connectivity")) init.append("  sketchWatchConnection();\n");
        if (!requestedPermissions.isEmpty()) {
            List<String> perms = new ArrayList<>();
            for (String p : requestedPermissions) perms.add(str(p));
            /* Permission Command Block: requested when the app starts (like Sketchware's onCreate) */
            init.append("  sketchAppChannel.invokeMethod('requestPermissions', {'permissions': [")
                    .append(String.join(", ", perms)).append("]}).catchError((_) => null);\n");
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
                    .append("  sketchHotReloadHello();\n")
                    .append(init)
                    .append("  runApp(const SketchwareApp());\n")
                    .append("}\n\n");
        } else {
            out.append("\nvoid main() {\n  sketchHotReloadHello();\n  runApp(const SketchwareApp());\n}\n\n");
        }
        out.append(HOT_RELOAD_HELLO);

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
                .append(helpers.contains("routeObserver") ? "      navigatorObservers: [sketchRouteObserver],\n" : "")
                .append("      initialRoute: ").append(str(first == null ? "/" : first.route)).append(",\n")
                .append("      routes: {\n").append(routes)
                .append("      },\n")
                .append("    );\n")
                .append("  }\n")
                .append("}\n");
        if (first == null) {
            out.append("\n// The project has no activities.\n");
        }
        if (helpers.contains("routeObserver")) {
            out.append("\n/// The screens' onStart / onResume / onPause / onStop when another screen opens or closes.\n")
                    .append("final RouteObserver<ModalRoute<void>> sketchRouteObserver = RouteObserver<ModalRoute<void>>();\n");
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

                      static void copyDir(String from, String to) {
                        try {
                          final source = Directory(from);
                          Directory(to).createSync(recursive: true);
                          for (final entity in source.listSync(recursive: true)) {
                            final target = to + entity.path.substring(source.path.length);
                            if (entity is Directory) {
                              Directory(target).createSync(recursive: true);
                            } else if (entity is File) {
                              File(target).parent.createSync(recursive: true);
                              entity.copySync(target);
                            }
                          }
                        } catch (error) {
                          debugPrint('copyDir: $error');
                        }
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
        if (helpers.contains("appChannel")) {
            out.append("""

                    /// Native code of the blocks that use Android (MainActivity, MethodChannel "sketchware/app"):
                    /// launchApp (set app package), the permissions of the Permission Command Blocks.
                    const MethodChannel sketchAppChannel = MethodChannel('sketchware/app');
                    """);
        }
        if (helpers.contains("connectivity")) {
            out.append("""

                    /// isConnected block: the app checks the connection every few seconds (a DNS lookup), the block reads
                    /// the last result.
                    bool sketchOnline = true;
                    Timer? _sketchConnectionTimer;

                    void sketchWatchConnection() {
                      if (_sketchConnectionTimer != null) return;
                      Future<void> check() async {
                        try {
                          final result = await InternetAddress.lookup('google.com').timeout(const Duration(seconds: 5));
                          sketchOnline = result.isNotEmpty && result.first.rawAddress.isNotEmpty;
                        } catch (_) {
                          sketchOnline = false;
                        }
                      }
                      check();
                      _sketchConnectionTimer = Timer.periodic(const Duration(seconds: 5), (_) => check());
                    }

                    bool sketchIsConnected() {
                      sketchWatchConnection();
                      return sketchOnline;
                    }
                    """);
        }
        if (helpers.contains("assetTexts")) {
            out.append("""

                    /// getFileFromAsset / InputStream to String blocks: the text files of assets/ (Assets page), read when
                    /// the app starts.
                    final Map<String, String> sketchAssetTexts = {};

                    Future<void> sketchLoadAssets() async {
                      try {
                        final manifest = await AssetManifest.loadFromAssetBundle(rootBundle);
                        for (final key in manifest.listAssets()) {
                          if (!key.startsWith('assets/') || key.startsWith('assets/images/') || key.startsWith('assets/sounds/')
                              || key.startsWith('assets/fonts/')) {
                            continue;
                          }
                          try {
                            sketchAssetTexts[key.substring('assets/'.length)] = await rootBundle.loadString(key);
                          } catch (_) {
                            // not a text file
                          }
                        }
                      } catch (_) {
                        // no asset manifest
                      }
                    }

                    /// The text of a file of assets/ ('' if there is none).
                    String sketchAssetText(String path) {
                      var name = path.trim();
                      while (name.startsWith('/')) {
                        name = name.substring(1);
                      }
                      if (name.startsWith('assets/')) name = name.substring('assets/'.length);
                      return sketchAssetTexts[name] ?? '';
                    }
                    """);
        }
        if (helpers.contains("imageCrop")) {
            out.append("""

                    /// CropImageView block (Android's crop action: aspect 1:1, 280x280): the cropped image is saved next to the
                    /// original as <name>_crop.png. Returns its path ('' if the image can't be read).
                    Future<String> sketchCropImage(String path) async {
                      try {
                        final source = img.decodeImage(await File(path).readAsBytes());
                        if (source == null) return '';
                        final side = math.min(source.width, source.height);
                        final square = img.copyCrop(source,
                            x: (source.width - side) ~/ 2, y: (source.height - side) ~/ 2, width: side, height: side);
                        final cropped = img.copyResize(square, width: 280, height: 280);
                        final dot = path.lastIndexOf('.');
                        final target = '${dot > path.lastIndexOf('/') ? path.substring(0, dot) : path}_crop.png';
                        await File(target).writeAsBytes(img.encodePng(cropped));
                        return target;
                      } catch (_) {
                        return '';
                      }
                    }
                    """);
        }
        if (helpers.contains("visibleItems")) {
            out.append("""

                    /// ListView onScrolled: the first visible item and the number of visible items (the items are taken
                    /// as equally tall, Flutter builds only the visible ones).
                    (int, int) sketchVisibleItems(ScrollMetrics metrics, int total) {
                      if (total <= 0) return (0, 0);
                      final extent = (metrics.maxScrollExtent + metrics.viewportDimension) / total;
                      if (extent <= 0) return (0, total);
                      final first = (metrics.pixels / extent).floor().clamp(0, total - 1).toInt();
                      final visible = (metrics.viewportDimension / extent).ceil().clamp(1, total - first).toInt();
                      return (first, visible);
                    }

                    /// getLastVisiblePosition block.
                    int sketchLastVisible(ScrollMetrics metrics, int total) {
                      if (total <= 0) return -1;
                      final (first, visible) = sketchVisibleItems(metrics, total);
                      return (first + visible - 1).clamp(0, total - 1).toInt();
                    }
                    """);
        }
        if (helpers.contains("sketchFile")) {
            out.append("""

                    /// A File variable (the path of the file).
                    File sketchFile(Object path) => path is File ? path : File(path.toString());

                    /// canRead / canWrite / canExecute: the permission bits of the file (owner, group or others).
                    bool sketchFileMode(Object path, int mask) {
                      try {
                        final stat = sketchFile(path).statSync();
                        return stat.type != FileSystemEntityType.notFound && (stat.mode & mask) != 0;
                      } catch (_) {
                        return false;
                      }
                    }
                    """);
        }
        if (helpers.contains("tokens")) {
            out.append("""

                    /// MultiAutoCompleteTextView (comma tokenizer): the text after the last comma.
                    String sketchLastToken(String text) => text.substring(text.lastIndexOf(',') + 1).trimLeft();

                    /// MultiAutoCompleteTextView: replaces the last token with the selected suggestion.
                    String sketchTokenJoin(String text, String option) {
                      final comma = text.lastIndexOf(',');
                      return comma < 0 ? '$option, ' : '${text.substring(0, comma + 1)} $option, ';
                    }
                    """);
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
        if (helpers.contains("firebaseMessaging")) {
            out.append("""

                    /// Sketchware's Cloud Message component (Firebase Cloud Messaging).
                    String sketchFcmToken = '';

                    /// Asks for the notification permission (Android 13+) and gets the token of this device.
                    Future<String> fcmGetToken() async {
                      try {
                        await FirebaseMessaging.instance.requestPermission();
                        sketchFcmToken = await FirebaseMessaging.instance.getToken() ?? '';
                      } catch (error) {
                        debugPrint('Cloud Message: $error');
                      }
                      return sketchFcmToken;
                    }

                    Future<void> fcmSubscribe(String topic) async {
                      try {
                        await FirebaseMessaging.instance.subscribeToTopic(topic);
                      } catch (error) {
                        debugPrint('Cloud Message: $error');
                      }
                    }

                    Future<void> fcmUnsubscribe(String topic) async {
                      try {
                        await FirebaseMessaging.instance.unsubscribeFromTopic(topic);
                      } catch (error) {
                        debugPrint('Cloud Message: $error');
                      }
                    }

                    Future<void> fcmDeleteToken() async {
                      try {
                        await FirebaseMessaging.instance.deleteToken();
                        sketchFcmToken = '';
                      } catch (error) {
                        debugPrint('Cloud Message: $error');
                      }
                    }

                    /// A message while the app is open: Android doesn't show it, so it's shown here.
                    void sketchFcmForeground(RemoteMessage message) {
                      final notification = message.notification;
                      if (notification == null) return;
                      showNotification(message.hashCode & 0x7fffffff, notification.title ?? '', notification.body ?? '');
                    }

                    /// A message while the app is in the background: the system shows its notification.
                    @pragma('vm:entry-point')
                    Future<void> sketchFcmBackground(RemoteMessage message) async {
                      debugPrint('Cloud Message: ${message.messageId}');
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
        out.append(extraWidgetHelpers());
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
        if (helpers.contains("firebaseMessaging")) out.append("  firebase_messaging: '>=15.0.0 <19.0.0'\n");
        if (usesAdMob()) out.append("  google_mobile_ads: '>=5.0.0 <11.0.0'\n");
        if (helpers.contains("maps")) out.append("  google_maps_flutter: ^2.10.0\n");
        if (helpers.contains("googleSignIn")) out.append("  google_sign_in: ^7.0.0\n");
        if (helpers.contains("lottie")) out.append("  lottie: ^3.1.0\n");
        if (helpers.contains("youtube")) out.append("  youtube_player_iframe: '>=5.2.0 <7.0.0'\n");
        if (helpers.contains("patternHash")) out.append("  crypto: ^3.0.3\n");
        if (helpers.contains("codeView")) out.append("  re_highlight: ^0.0.3\n");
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
        /* Permission Command Block: remove */
        needs.removeAll(removedPermissions);
        String extras = drawerManifestScript(needs) + firebaseAdMobScript() + mapsKeyScript();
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
        if (needs.contains("app-runner")) {
            /* launchApp: the launcher activities of the other apps are visible (Android 11+ package visibility) */
            queries.add(new String[]{"sketchware-launch-query",
                    "<intent>\\n            <!-- sketchware-launch-query -->\\n            <action android:name=\"android.intent.action.MAIN\" \\/>\\n            <category android:name=\"android.intent.category.LAUNCHER\" \\/>\\n        <\\/intent>"});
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
        sb.append(mainActivityScript(needs.contains("notification-runner"), needs.contains("bluetooth-runner"),
                needs.contains("app-runner")));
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
            String actions = null;
            if (usesOptionsMenu) {
                /* onCreateOptionsMenu / onOptionsItemSelected: the menu items are in the state */
                String selected = hasActivityEvent("onOptionsItemSelected")
                        ? "onSelected: (menuItemId) => onOptionsItemSelected(menuItemId,\n"
                        + "    optionsMenu.firstWhere((menuEntry) => menuEntry.id == menuItemId).title)"
                        : "onSelected: (menuItemId) {}";
                actions = "actions: [\n  if (optionsMenu.isNotEmpty)\n    "
                        + indentRest(call("PopupMenuButton<int>", selected,
                        "itemBuilder: (menuContext) => [\n"
                                + "  for (final menuEntry in optionsMenu)\n"
                                + (fields.containsKey("optionsMenuHidden") ? "    if (!optionsMenuHidden.contains(menuEntry.id))\n" : "")
                                + "    PopupMenuItem(\n"
                                + "      value: menuEntry.id,\n"
                                + (fields.containsKey("optionsMenuDisabled") ? "      enabled: !optionsMenuDisabled.contains(menuEntry.id),\n" : "")
                                + "      child: Text(menuEntry.title),\n"
                                + "    ),\n"
                                + "]"), "    ")
                        + ",\n]";
            }
            scaffold.add("appBar: " + call("AppBar",
                    "title: Text(" + (dynTitle ? "screenTitle" : str(s.title)) + ")",
                    "backgroundColor: " + color(project.colorPrimary),
                    "foregroundColor: Colors.white",
                    actions));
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
        /* activity lifecycle: other screens (RouteAware) and the app (AppLifecycleListener) */
        boolean onStart = hasActivityEvent("onStart"), onResume = hasActivityEvent("onResume");
        boolean onPause = hasActivityEvent("onPause"), onStop = hasActivityEvent("onStop");
        boolean onSave = hasActivityEvent("onSaveInstanceState");
        boolean routeAware = onStart || onResume || onPause || onStop;
        boolean appLifecycle = routeAware || onSave;
        if (routeAware) helpers.add("routeObserver");
        List<String> firstFrame = new ArrayList<>();
        if (initializeLogic != null) firstFrame.add("initializeLogic();");
        if (hasActivityEvent("onPostCreate")) firstFrame.add("onPostCreate();");
        if (onStart) firstFrame.add("onStart();");
        if (onResume) firstFrame.add("onResume();");
        if (hasActivityEvent("onCreateOptionsMenu")) firstFrame.add("onCreateOptionsMenu();");
        List<String> mixins = new ArrayList<>();
        if (usesTicker) mixins.add("TickerProviderStateMixin");
        if (routeAware) mixins.add("RouteAware");
        out.append("class _").append(s.className).append("State extends State<").append(s.className).append(">")
                .append(mixins.isEmpty() ? "" : " with " + String.join(", ", mixins)).append(" {\n");
        for (String field : fields.values()) {
            out.append("  ").append(field).append('\n');
        }
        if (appLifecycle) out.append("  late final AppLifecycleListener lifecycleListener;\n");
        if (!fields.isEmpty() || appLifecycle) out.append('\n');
        if (!firstFrame.isEmpty() || !inits.isEmpty() || appLifecycle) {
            out.append("  @override\n  void initState() {\n")
                    .append("    super.initState();\n");
            for (String init : inits) out.append(indent(init, "    ")).append('\n');
            if (appLifecycle) {
                List<String> handlers = new ArrayList<>();
                if (onStart) handlers.add("onShow: () {\n  if (isCurrentScreen) onStart();\n}");
                if (onResume) handlers.add("onResume: () {\n  if (isCurrentScreen) onResume();\n}");
                if (onPause) handlers.add("onInactive: () {\n  if (isCurrentScreen) onPause();\n}");
                if (onStop || onSave) {
                    handlers.add("onHide: () {\n  if (!isCurrentScreen) return;\n"
                            + (onStop ? "  onStop();\n" : "") + (onSave ? "  onSaveInstanceState();\n" : "") + "}");
                }
                out.append("    // the app goes to the background / comes back (like the activity's lifecycle)\n")
                        .append("    lifecycleListener = ").append(indentRest(call("AppLifecycleListener", handlers.toArray(new String[0])), "    "))
                        .append(";\n");
            }
            if (firstFrame.size() == 1 && initializeLogic != null) {
                out.append("    // after the first frame: the blocks can use the context (SnackBar, Navigator, ...)\n")
                        .append("    WidgetsBinding.instance.addPostFrameCallback((_) => initializeLogic());\n");
            } else if (!firstFrame.isEmpty()) {
                out.append("    // after the first frame like onCreate → onStart → onResume: the blocks can use the context\n")
                        .append("    WidgetsBinding.instance.addPostFrameCallback((_) {\n")
                        .append("      if (!mounted) return;\n");
                for (String call : firstFrame) out.append("      ").append(call).append('\n');
                out.append("    });\n");
            }
            out.append("  }\n\n");
        }
        if (routeAware) {
            out.append("  @override\n  void didChangeDependencies() {\n")
                    .append("    super.didChangeDependencies();\n")
                    .append("    final route = ModalRoute.of(context);\n")
                    .append("    if (route != null) sketchRouteObserver.subscribe(this, route);\n")
                    .append("  }\n\n")
                    .append("  /// This screen is the one in front.\n")
                    .append("  bool get isCurrentScreen => mounted && (ModalRoute.of(context)?.isCurrent ?? true);\n\n")
                    .append("  /// Another screen was opened on top of this one.\n")
                    .append("  @override\n  void didPushNext() {\n")
                    .append(onPause ? "    onPause();\n" : "").append(onStop ? "    onStop();\n" : "")
                    .append("  }\n\n")
                    .append("  /// The screen on top of this one was closed.\n")
                    .append("  @override\n  void didPopNext() {\n")
                    .append(onStart ? "    onStart();\n" : "").append(onResume ? "    onResume();\n" : "")
                    .append("  }\n\n");
        } else if (appLifecycle) {
            out.append("  /// This screen is the one in front.\n")
                    .append("  bool get isCurrentScreen => mounted && (ModalRoute.of(context)?.isCurrent ?? true);\n\n");
        }
        if (!disposals.isEmpty() || onDestroy != null || appLifecycle) {
            out.append("  @override\n  void dispose() {\n");
            if (onDestroy != null) out.append(indent(onDestroy, "    ")).append('\n');
            for (String d : disposals) out.append("    ").append(d).append('\n');
            if (routeAware) out.append("    sketchRouteObserver.unsubscribe(this);\n");
            if (appLifecycle) out.append("    lifecycleListener.dispose();\n");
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
        appIntents.clear();
        pagerAdapters.clear();
        for (List<BlockBean> list : s.blocks.values()) {
            if (list == null) continue;
            for (BlockBean b : list) {
                if (b != null && "launchApp".equals(b.opCode) && b.parameters != null && !b.parameters.isEmpty()
                        && b.parameters.get(0) != null) {
                    appIntents.add(ident(b.parameters.get(0).trim().isEmpty() ? "intent" : b.parameters.get(0).trim()));
                    useHelper("appChannel");
                }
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
        activityEvents.clear();
        usesOptionsMenu = false;
        contextMenuViews.clear();
        inContextMenu = false;
        linkedPagers.clear();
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
            /* known before the blocks are converted: startActivity → onActivityResult, menu blocks → the menu */
            if (e.type == Event.ACTIVITY && ACTIVITY_EVENTS.contains(e.eventName)) activityEvents.put(e.eventName, "");
            if (e.type == Event.ACTIVITY && ("onCreateOptionsMenu".equals(e.eventName) || "onOptionsItemSelected".equals(e.eventName))) {
                optionsMenuField();
            }
            if (e.type == Event.ACTIVITY && ("onCreateContextMenu".equals(e.eventName) || "onContextItemSelected".equals(e.eventName))) {
                contextMenuField();
            }
            if ((e.type == Event.COMPONENT || e.type == Event.VIEW) && componentEventParams(e.targetId, e.eventName) != null) {
                componentEvents.add(e.targetId + ":" + e.eventName);
                /* the account of onAccountPicker is a GoogleSignInAccount */
                Component c = component(e.targetId);
                if (c != null && c.type == Component.GOOGLE_LOGIN) useHelper("googleSignIn");
            }
        }
        /* Sketchware listens to the child events of a Firebase component from onCreate */
        for (Component c : s.components) {
            if (c.type != Component.FIREBASE || c.name == null) continue;
            String n = c.name.trim();
            if (componentEvents.contains(n + ":onChildAdded") || componentEvents.contains(n + ":onChildChanged")
                    || componentEvents.contains(n + ":onChildRemoved") || componentEvents.contains(n + ":onChildMoved")
                    || componentEvents.contains(n + ":onCancelled")) {
                inits.add(firebaseVar(n) + "StartListen();");
            }
        }
        for (Event e : events) {
            List<BlockBean> blocks = s.blocks.get(e.key());
            if (blocks == null && e.type == Event.DRAWER_VIEW && !e.targetId.startsWith("_drawer_")) {
                blocks = s.blocks.get("_drawer_" + e.key());
            }
            boolean bind = "onBindCustomView".equals(e.eventName);
            eventTarget = e.type == Event.COMPONENT ? e.targetId : null;
            inContextMenu = e.type == Event.ACTIVITY && "onCreateContextMenu".equals(e.eventName);
            String code = bind ? "" : blocks(blocks);
            inContextMenu = false;
            eventTarget = null;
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
                    default -> {
                        if (ACTIVITY_EVENTS.contains(e.eventName)) activityEvent(e.eventName, code);
                        else unsupportedEvent(e, code);
                    }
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
            if ("onSuccessLink".equals(e.eventName) || "onFailureLink".equals(e.eventName)) {
                dynamicLinkEvent(e, code);
                continue;
            }
            String suffix = eventSuffix(e.eventName);
            if ((e.type != Event.VIEW && e.type != Event.DRAWER_VIEW) || suffix == null) {
                unsupportedEvent(e, code);
                continue;
            }
            String viewId = viewIdOf(e.targetId);
            String name = eventMethodName(viewId, suffix);
            String params = viewEventParams(e.eventName);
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
        if (!contextMenuViews.isEmpty()) contextMenuMethod();
        finishAnimators();
    }

    /** Firebase Dynamic Links (OnSuccessListener / OnFailureListener): the service was shut down by Google. */
    private void dynamicLinkEvent(Event e, String code) {
        boolean success = "onSuccessLink".equals(e.eventName);
        String name = componentEventMethod(e.targetId, e.eventName);
        methods.put(name, "/// " + e.targetId + " " + e.eventName + ": Firebase Dynamic Links was shut down by Google (August 2025)\n"
                + "/// and has no Flutter package, so nothing calls it. Use App Links / deep links (go_router, app_links) instead.\n"
                + "@Deprecated('Firebase Dynamic Links was shut down')\n"
                + "void " + name + "(" + (success ? "String link" : "String errorMessage") + ") {\n"
                + (code.isEmpty() ? "  // Called on " + e.eventName + ".\n" : stateBody(code))
                + "}");
    }

    /** The items + title of the context menu (onCreateContextMenu): the name of the list field. */
    String contextMenuField() {
        field("contextMenu", "final List<({int id, String title})> contextMenu = [];");
        field("contextMenuTitle", "String contextMenuTitle = '';");
        return "contextMenu";
    }

    /** The blocks / Java code of onCreateContextMenu are being converted. */
    boolean inContextMenu() {
        return inContextMenu;
    }

    /** registerForContextMenu(view): a long press of the view opens the context menu; false if it isn't a view. */
    boolean registerContextMenu(String viewId) {
        ViewBean v = logicView(viewId);
        if (v == null || logicScope.item) return false;
        contextMenuViews.add(v.id);
        contextMenuField();
        return true;
    }

    /** showContextMenu: onCreateContextMenu, a floating list of its items (like Android), then onContextItemSelected. */
    private void contextMenuMethod() {
        boolean create = activityEvents.containsKey("onCreateContextMenu");
        boolean select = activityEvents.containsKey("onContextItemSelected");
        boolean hidden = fields.containsKey("contextMenuHidden"), disabled = fields.containsKey("contextMenuDisabled");
        methods.put("showContextMenu", "/// registerForContextMenu: a long press of the view opens its context menu\n"
                + "Future<void> showContextMenu(String view) async {\n"
                + (create ? "  onCreateContextMenu(view);\n" : "  contextMenu.clear();\n")
                + "  final items = [for (final item in contextMenu)"
                + (hidden ? " if (!contextMenuHidden.contains(item.id))" : "") + " item];\n"
                + "  if (items.isEmpty) return;\n"
                + "  final selected = await showDialog<({int id, String title})>(\n"
                + "    context: context,\n"
                + "    builder: (context) => SimpleDialog(\n"
                + "      title: contextMenuTitle.isEmpty ? null : Text(contextMenuTitle),\n"
                + "      children: [\n"
                + "        for (final item in items)\n"
                + "          SimpleDialogOption(\n"
                + "            onPressed: " + (disabled ? "contextMenuDisabled.contains(item.id) ? null : " : "")
                + "() => Navigator.pop(context, item),\n"
                + "            child: Text(item.title),\n"
                + "          ),\n"
                + "      ],\n"
                + "    ),\n"
                + "  );\n"
                + (select ? "  if (selected != null && mounted) onContextItemSelected(selected.id, selected.title);\n"
                : "  if (selected != null) debugPrint('context menu: ${selected.title}');\n")
                + "}");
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
            if (v == null) return null;
            return switch (v.type) {
                case ADVIEW -> switch (eventName) {
                    case "onBannerAdLoaded", "onBannerAdOpened", "onBannerAdClicked", "onBannerAdClosed" -> "";
                    case "onBannerAdFailedToLoad" -> "int errorCode, String errorMessage";
                    default -> null;
                };
                case MAPVIEW -> switch (eventName) {
                    case "onMapReady" -> "";
                    case "onMarkerClicked" -> "String id";
                    default -> null;
                };
                case PATTERNLOCK -> switch (eventName) {
                    case "onPatternLockStarted", "onPatternLockCleared" -> "";
                    case "onPatternLockProgress", "onPatternLockComplete" -> "List<String> pattern";
                    default -> null;
                };
                case WAVESIDEBAR -> "onLetterSelected".equals(eventName) ? "String index" : null;
                default -> null;
            };
        }
        if (c == null || eventName == null) return null;
        boolean fullScreenAd = c.type == Component.INTERSTITIAL_AD || c.type == Component.REWARDED_AD;
        return switch (eventName) {
            /* Firebase, FirebaseAuth, FirebaseStorage */
            case "onChildAdded", "onChildChanged", "onChildRemoved", "onChildMoved" ->
                    c.type == Component.FIREBASE ? "String childKey, Map<String, dynamic> childValue" : null;
            case "onCancelled" -> c.type == Component.FIREBASE ? "int errorCode, String errorMessage" : null;
            case "onCreateUserComplete", "onSignInUserComplete" ->
                    c.type == Component.FIREBASE_AUTH ? "bool success, String errorMessage" : null;
            case "onResetPasswordEmailSent" -> c.type == Component.FIREBASE_AUTH ? "bool success" : null;
            case "onUpdateEmailComplete", "onUpdatePasswordComplete", "onUpdateProfileComplete", "onDeleteUserComplete",
                 "onEmailVerificationSent", "signInWithPhoneAuthComplete" ->
                    c.type == Component.FIREBASE_AUTH ? "bool success, String errorMessage" : null;
            /* FirebasePhoneAuth */
            case "onVerificationCompleted" -> c.type == Component.FIREBASE_AUTH_PHONE ? "PhoneAuthCredential credential" : null;
            case "onVerificationFailed" -> c.type == Component.FIREBASE_AUTH_PHONE ? "String exception" : null;
            case "onCodeSent" -> c.type == Component.FIREBASE_AUTH_PHONE ? "String verificationId, int? token" : null;
            case "onGoogleSignIn" -> c.type == Component.FIREBASE_AUTH ? "bool success, String errorMessage" : null;
            /* Google sign-in (FirebaseGoogleLogin) */
            case "onAccountPicker" -> c.type == Component.GOOGLE_LOGIN ? "GoogleSignInAccount task" : null;
            case "onAccountPickerCancelled" -> c.type == Component.GOOGLE_LOGIN ? "" : null;
            /* BluetoothConnect */
            case "onConnected" -> c.type == Component.BLUETOOTH ? "String tag, Map<String, dynamic> deviceData" : null;
            case "onDataReceived", "onDataSent" -> c.type == Component.BLUETOOTH ? "String tag, String data" : null;
            case "onConnectionError" -> c.type == Component.BLUETOOTH ? "String tag, String connectionState, String errorMessage" : null;
            case "onConnectionStopped" -> c.type == Component.BLUETOOTH ? "String tag" : null;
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
            /* FragmentAdapter of a ViewPager: the page (screen) and the tab title of each position */
            case "onFragmentAdded", "onTabAdded" -> c.type == Component.FRAGMENT_ADAPTER ? "int position" : null;
            /* AsyncTask */
            case "onPreExecute" -> c.type == Component.ASYNCTASK ? "" : null;
            case "doInBackground" -> c.type == Component.ASYNCTASK ? "String param" : null;
            case "onProgressUpdate" -> c.type == Component.ASYNCTASK ? "int value" : null;
            case "onPostExecute" -> c.type == Component.ASYNCTASK ? "String result" : null;
            default -> null;
        };
    }

    private String componentEventMethod(String componentId, String eventName) {
        /* signInWithPhoneAuthComplete has no "on" */
        String event = eventName.startsWith("on") && eventName.length() > 2 && Character.isUpperCase(eventName.charAt(2))
                ? eventName.substring(2) : eventName;
        return "on" + capitalize(ident(componentId)) + capitalize(event);
    }

    private void componentEvent(Event e, String code) {
        String name = componentEventMethod(e.targetId, e.eventName);
        if ("onFragmentAdded".equals(e.eventName) || "onTabAdded".equals(e.eventName)) {
            /* FragmentAdapter getItem / getPageTitle: they return the page widget / the tab title of a position */
            boolean page = "onFragmentAdded".equals(e.eventName);
            String last = code.substring(code.lastIndexOf('\n') + 1);
            methods.put(name, "/// " + e.targetId + " " + e.eventName + ": the " + (page ? "page (screen)" : "tab title")
                    + " of a position of the ViewPager\n"
                    + (page ? "Widget " : "String ") + name + "(int position) {\n"
                    + (code.isEmpty() ? "" : indent(code, "  ") + "\n")
                    + (last.startsWith("return ") ? "" : page ? "  return const SizedBox.shrink();\n" : "  return '';\n")
                    + "}");
            return;
        }
        if ("doInBackground".equals(e.eventName)) {
            /* AsyncTask doInBackground returns the result of onPostExecute (its blocks don't change the widgets) */
            String last = code.substring(code.lastIndexOf('\n') + 1);
            methods.put(name, "/// " + e.targetId + " doInBackground: its result goes to onPostExecute\n"
                    + "String " + name + "(String param) {\n"
                    + (code.isEmpty() ? "" : indent(code, "  ") + "\n")
                    + (last.startsWith("return ") ? "" : "  return '';\n")
                    + "}");
            return;
        }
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
            case "beforeTextChanged" -> "BeforeTextChanged";
            case "afterTextChanged" -> "AfterTextChanged";
            case "onProgressChanged" -> "ProgressChanged";
            case "onStartTrackingTouch" -> "StartTrackingTouch";
            case "onStopTrackingTouch" -> "StopTrackingTouch";
            case "onItemSelected" -> "ItemSelected";
            case "onNothingSelected" -> "NothingSelected";
            case "onItemClicked" -> "ItemClicked";
            case "onItemLongClicked" -> "ItemLongClicked";
            case "onRatingChanged" -> "RatingChanged";
            case "onTimeChanged" -> "TimeChanged";
            case "onDateChanged" -> "DateChanged";
            case "onDateChange" -> "DateChange";
            case "onPrepared" -> "Prepared";
            case "onError" -> "Error";
            case "onCompletion" -> "Completion";
            case "onQueryTextSubmit" -> "QueryTextSubmit";
            case "onQueryTextChanged" -> "QueryTextChanged";
            case "onScrollChanged" -> "ScrollChanged";
            case "onScrolled" -> "Scrolled";
            case "onRecyclerScrollChanged" -> "RecyclerScrollChanged";
            case "onRecyclerScrolled" -> "RecyclerScrolled";
            case "onPageScrolled" -> "PageScrolled";
            case "onPageSelected" -> "PageSelected";
            case "onPageChanged" -> "PageChanged";
            case "onTabSelected" -> "TabSelected";
            case "onTabUnselected" -> "TabUnselected";
            case "onTabReselected" -> "TabReselected";
            case "onNavigationItemSelected" -> "NavigationItemSelected";
            case "onPageStarted" -> "PageStarted";
            case "onPageFinished" -> "PageFinished";
            default -> null;
        };
    }

    /** Dart parameters of a widget event: the names of the event's parameter blocks (_charSeq → charSeq). */
    private static String viewEventParams(String eventName) {
        return switch (eventName) {
            case "onCheckedChange" -> "bool isChecked";
            case "onTextChanged", "onQueryTextSubmit", "onQueryTextChanged" -> "String charSeq";
            case "onProgressChanged" -> "double progressValue";
            case "onItemSelected", "onItemClicked", "onItemLongClicked", "onTabSelected", "onTabUnselected",
                 "onTabReselected" -> "int position";
            case "onRatingChanged" -> "double value";
            case "onTimeChanged" -> "int hour, int minute";
            /* the month starts at 0 like in Android */
            case "onDateChanged", "onDateChange" -> "int year, int month, int day";
            case "onError" -> "int what, int extra";
            case "onScrollChanged", "onRecyclerScrollChanged", "onPageChanged" -> "int scrollState";
            case "onScrolled" -> "int firstVisibleItem, int visibleItemCount, int totalItemCount";
            case "onRecyclerScrolled" -> "int offsetX, int offsetY";
            case "onPageScrolled" -> "int position, double positionOffset, int positionOffsetPixels";
            case "onPageSelected" -> "List<dynamic> data, int position";
            case "onNavigationItemSelected" -> "int itemId";
            case "onPageStarted", "onPageFinished" -> "String url";
            default -> "";
        };
    }

    /** Call of the method of a widget event if it is wired for the view, else null. */
    String viewEventCall(ViewBean v, String eventName, String args) {
        if (v == null || logicScope.item || !isWired(v.id, eventName)) return null;
        return eventMethodName(v.id, eventSuffix(eventName)) + "(" + args + ");";
    }

    /** Activity events that are converted to methods of the State (besides initializeLogic / onBackPressed / onDestroy). */
    private static final Set<String> ACTIVITY_EVENTS = new HashSet<>(Arrays.asList("onPostCreate", "onStart", "onResume",
            "onPause", "onStop", "onSaveInstanceState", "onRestoreInstanceState", "onActivityResult",
            "onCreateOptionsMenu", "onOptionsItemSelected", "onCreateContextMenu", "onContextItemSelected", "onTabLayoutNewTabAdded"));

    private void activityEvent(String eventName, String code) {
        activityEvents.put(eventName, code);
        String params = switch (eventName) {
            case "onActivityResult" -> "int requestCode, int resultCode, Map<String, dynamic> data";
            case "onOptionsItemSelected", "onContextItemSelected" -> "int id, String title";
            case "onCreateContextMenu" -> "String view";
            case "onTabLayoutNewTabAdded" -> "int position";
            default -> "";
        };
        String doc = switch (eventName) {
            case "onPostCreate" -> "after initializeLogic (first frame)";
            case "onStart" -> "the screen becomes visible: first frame, another screen closed, the app shown";
            case "onResume" -> "the screen is in front: first frame, another screen closed, the app resumed";
            case "onPause" -> "another screen opens on top or the app becomes inactive";
            case "onStop" -> "another screen opens on top or the app is hidden";
            case "onSaveInstanceState" -> "the app is hidden (its state can be saved here)";
            case "onRestoreInstanceState" -> "Flutter restores no state after the process is killed: call it from your code";
            case "onActivityResult" -> "a screen opened by startActivity closed (resultCode -1 = RESULT_OK when it returned data)";
            case "onCreateOptionsMenu" -> "builds the menu of the AppBar (Menu add blocks)";
            case "onOptionsItemSelected" -> "an item of the AppBar menu is selected";
            case "onCreateContextMenu" -> "builds the context menu of a view (registerForContextMenu), opened by a long press";
            case "onContextItemSelected" -> "an item of the context menu is selected";
            case "onTabLayoutNewTabAdded" -> "the tab title of a position of a ViewPager linked to a TabLayout";
            default -> "";
        };
        if (eventName.equals("onTabLayoutNewTabAdded")) {
            /* getPageTitle of the pager adapters: it returns the title (returnTitle block) */
            String last = code.substring(code.lastIndexOf('\n') + 1);
            methods.put(eventName, "/// " + eventName + ": " + doc + "\n"
                    + "String " + eventName + "(" + params + ") {\n"
                    + (code.isEmpty() ? "" : indent(code, "  ") + "\n")
                    + (last.startsWith("return ") ? "" : "  return '';\n")
                    + "}");
            return;
        }
        StringBuilder body = new StringBuilder();
        if (eventName.equals("onCreateOptionsMenu")) body.append("  if (!mounted) return;\n  optionsMenu.clear();\n");
        else if (eventName.equals("onCreateContextMenu")) body.append("  if (!mounted) return;\n  contextMenu.clear();\n  contextMenuTitle = '';\n");
        else if (!eventName.equals("onOptionsItemSelected") && !eventName.equals("onContextItemSelected")) {
            body.append("  if (!mounted) return;\n");
        }
        body.append(code.isEmpty() ? "  // Called on " + eventName + ".\n" : stateBody(code));
        methods.put(eventName, "/// " + eventName + ": " + doc + "\n"
                + "void " + eventName + "(" + params + ") {\n" + body + "}");
    }

    /** The screen has this activity event (onActivityResult, onStart, ...). */
    boolean hasActivityEvent(String eventName) {
        return activityEvents.containsKey(eventName);
    }

    /** Items of the options menu (the AppBar's PopupMenuButton): the name of the field. */
    String optionsMenuField() {
        /* menu blocks in onCreateContextMenu fill the context menu */
        if (inContextMenu) return contextMenuField();
        usesOptionsMenu = true;
        field("optionsMenu", "final List<({int id, String title})> optionsMenu = [];");
        return "optionsMenu";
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
            case "onItemSelected", "onNothingSelected" -> v.type == SPINNER;
            case "onItemClicked", "onItemLongClicked" -> v.type == LISTVIEW || v.type == GRIDVIEW || v.type == RECYCLERVIEW;
            case "beforeTextChanged", "afterTextChanged" -> isTextInput(v);
            case "onRatingChanged" -> v.type == RATINGBAR;
            case "onTimeChanged" -> v.type == TIMEPICKER;
            case "onDateChanged", "onDateChange" -> v.type == DATEPICKER || v.type == CALENDAR;
            case "onPrepared", "onError", "onCompletion" -> v.type == VIDEOVIEW;
            case "onQueryTextSubmit", "onQueryTextChanged" -> v.type == SEARCHVIEW;
            case "onScrollChanged", "onScrolled" -> v.type == LISTVIEW || v.type == GRIDVIEW;
            case "onRecyclerScrollChanged", "onRecyclerScrolled" -> v.type == RECYCLERVIEW;
            case "onPageScrolled", "onPageSelected", "onPageChanged" -> v.type == VIEWPAGER;
            case "onTabSelected", "onTabUnselected", "onTabReselected" -> v.type == TABLAYOUT;
            case "onNavigationItemSelected" -> v.type == BOTTOMNAV;
            case "onPageStarted", "onPageFinished" -> v.type == WEBVIEW;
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
        /* registerForContextMenu: the context menu opens when no long click listener consumes the long press */
        boolean contextMenu = contextMenuViews.contains(v.id);
        if (!event && !listener) return contextMenu ? "() => showContextMenu(" + str(v.id) + ")" : null;
        String method = eventMethodName(v.id, "LongClick");
        if (!listener) return method;
        if (contextMenu && !event) {
            return "(() => " + ident(v.id) + "OnLongClick != null ? " + ident(v.id) + "OnLongClick!() : showContextMenu(" + str(v.id) + "))";
        }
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
        if (name.equals("appChannel") || name.equals("assetTexts")) imports.add("services");
        if (name.equals("connectivity")) {
            imports.add("io");
            imports.add("async");
            androidPermissions.add("android.permission.INTERNET");
        }
        if (name.equals("imageCrop")) {
            useHelper("bitmap");
            imports.add("io");
            imports.add("math");
        }
        if (name.equals("appChannel")) androidPermissions.add("app-runner");
        if (name.equals("random") || name.equals("orientation")) imports.add("math");
        if (name.equals("fileUtil") || name.equals("sketchImage") || name.equals("bitmap") || name.equals("video")
                || name.equals("sketchFile")) imports.add("io");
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
        if (name.equals("bluetooth")) {
            imports.add("services");
            imports.add("math");
            androidPermissions.add("android.permission.BLUETOOTH");
            androidPermissions.add("android.permission.BLUETOOTH_ADMIN");
            androidPermissions.add("android.permission.BLUETOOTH_CONNECT");
            androidPermissions.add("bluetooth-runner");
        }
        if (name.equals("lottie")) {
            imports.add("convert");
            imports.add("typed_data");
        }
        if (name.equals("patternHash")) {
            helpers.add("pattern");
            imports.add("convert");
        }
        if (name.equals("itemBanner")) useAdMob("admobBanner");
        if (name.equals("itemWebView")) usesWebView = true;
        if (name.equals("maps") || name.equals("lottie") || name.equals("youtube") || name.equals("googleSignIn")
                || name.equals("itemWebView")) {
            androidPermissions.add("android.permission.INTERNET");
        }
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
                : part.equals("Data") || part.equals("Action") || part.equals("Package") ? "String " + name + " = '';"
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
        field(d + "Icon", "String " + d + "Icon = '';");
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
                    + "        icon: " + d + "Icon.isEmpty ? null : Image.asset(" + d + "Icon, width: 48, height: 48),\n"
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
            for (String event : new String[]{"onChildAdded", "onChildChanged", "onChildRemoved", "onChildMoved"}) {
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

    /** Name of the first FirebaseAuth / FirebasePhoneAuth component of the screen, or null. */
    String firstComponentName(int type) {
        Component c = firstComponent(type);
        return c == null ? null : c.name.trim();
    }

    boolean isFirebaseAuth(String name) {
        return isComponent(name, Component.FIREBASE_AUTH);
    }

    boolean isPhoneAuth(String name) {
        return isComponent(name, Component.FIREBASE_AUTH_PHONE);
    }

    /**
     * The user operations of a FirebaseAuth component (update email / password / profile, delete, verification email,
     * sign in with a phone credential): a method whose result goes to the event of the operation; its name or null.
     */
    String firebaseAuthUserOp(String name, String op) {
        if (!isComponent(name, Component.FIREBASE_AUTH)) return null;
        useFirebaseAuth();
        String n = name.trim();
        String method = ident(n) + op;
        if (methods.containsKey(method)) return method;
        String params, body, event;
        switch (op) {
            case "UpdateEmail" -> {
                /* updateEmail was removed from Firebase: the new address is changed after the user verifies it */
                params = "String email";
                body = "await sketchFirebaseCurrentUser().verifyBeforeUpdateEmail(email);";
                event = "onUpdateEmailComplete";
            }
            case "UpdatePassword" -> {
                params = "String password";
                body = "await sketchFirebaseCurrentUser().updatePassword(password);";
                event = "onUpdatePasswordComplete";
            }
            case "UpdateProfile" -> {
                params = "{String? displayName, String? photoUrl}";
                body = "final user = sketchFirebaseCurrentUser();\n"
                        + "    if (displayName != null) await user.updateDisplayName(displayName);\n"
                        + "    if (photoUrl != null) await user.updatePhotoURL(photoUrl);";
                event = "onUpdateProfileComplete";
            }
            case "DeleteUser" -> {
                params = "";
                body = "await sketchFirebaseCurrentUser().delete();";
                event = "onDeleteUserComplete";
            }
            case "SendEmailVerification" -> {
                params = "";
                body = "await sketchFirebaseCurrentUser().sendEmailVerification();";
                event = "onEmailVerificationSent";
            }
            case "SignInWithPhone" -> {
                params = "AuthCredential credential";
                body = "await FirebaseAuth.instance.signInWithCredential(credential);";
                event = "signInWithPhoneAuthComplete";
            }
            default -> {
                return null;
            }
        }
        helpers.add("firebaseCurrentUser");
        String ok = componentEventCall(n, event, "true, ''");
        String fail = componentEventCall(n, event, "false, sketchFirebaseError(error)");
        methods.put(method, "/// FirebaseAuth " + n + ": the result goes to " + event + ".\n"
                + "Future<void> " + method + "(" + params + ") async {\n"
                + "  try {\n"
                + "    " + body + "\n"
                + "    if (!mounted) return;\n"
                + "    " + orLog(ok, ident(n), op + " done") + "\n"
                + "  } catch (error) {\n"
                + "    if (!mounted) return;\n"
                + "    " + orLog(fail, ident(n), "$error") + "\n"
                + "  }\n"
                + "}");
        return method;
    }

    /**
     * FirebasePhoneAuth component: a method that sends the SMS code (onCodeSent) or verifies the number by itself
     * (onVerificationCompleted); its errors go to onVerificationFailed. Its name or null.
     */
    String phoneAuthVerify(String name) {
        if (!isComponent(name, Component.FIREBASE_AUTH_PHONE)) return null;
        useFirebaseAuth();
        String n = name.trim();
        String ph = ident(n);
        String method = ph + "Verify";
        if (methods.containsKey(method)) return method;
        field(ph + "ResendToken", "int? " + ph + "ResendToken;");
        String completed = componentEventCall(n, "onVerificationCompleted", "phoneCredential");
        String failed = componentEventCall(n, "onVerificationFailed", "phoneError.message ?? phoneError.code");
        String failedOther = componentEventCall(n, "onVerificationFailed", "'$phoneError'");
        String sent = componentEventCall(n, "onCodeSent", "phoneVerificationId, phoneToken");
        methods.put(method, "/// FirebasePhoneAuth " + n + ": sends the code by SMS (onCodeSent) or verifies the number by itself\n"
                + "/// (onVerificationCompleted); resend uses the token of the last onCodeSent.\n"
                + "Future<void> " + method + "(String phoneNumber, int timeoutSeconds, {bool resend = false}) async {\n"
                + "  try {\n"
                + "    await FirebaseAuth.instance.verifyPhoneNumber(\n"
                + "      phoneNumber: phoneNumber,\n"
                + "      timeout: Duration(seconds: timeoutSeconds.clamp(0, 120)),\n"
                + "      forceResendingToken: resend ? " + ph + "ResendToken : null,\n"
                + "      verificationCompleted: (phoneCredential) {\n"
                + "        if (mounted) " + orLog(completed, ph, "verification completed") + "\n"
                + "      },\n"
                + "      verificationFailed: (phoneError) {\n"
                + "        if (mounted) " + orLog(failed, ph, "${phoneError.message}") + "\n"
                + "      },\n"
                + "      codeSent: (phoneVerificationId, phoneToken) {\n"
                + "        " + ph + "ResendToken = phoneToken;\n"
                + "        if (mounted) " + orLog(sent, ph, "code sent") + "\n"
                + "      },\n"
                + "      codeAutoRetrievalTimeout: (phoneVerificationId) {},\n"
                + "    );\n"
                + "  } catch (phoneError) {\n"
                + "    if (mounted) " + orLog(failedOther, ph, "$phoneError") + "\n"
                + "  }\n"
                + "}");
        return method;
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
        if (helpers.contains("firebaseCurrentUser")) {
            out.append("""

                    /// The signed in user for the user operations of FirebaseAuth (an error if nobody is signed in).
                    User sketchFirebaseCurrentUser() {
                      final user = FirebaseAuth.instance.currentUser;
                      if (user == null) {
                        throw FirebaseAuthException(code: 'no-current-user', message: 'No user is signed in');
                      }
                      return user;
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

    // ---- MapView (google_maps_flutter), BluetoothConnect, Google sign-in (google_sign_in), LottieAnimation (lottie),
    //      YoutubePlayer (youtube_player_iframe), PatternLockView, WaveSideBar, CodeView (re_highlight), BadgeView,
    //      OTPView, SignInButton

    /** An attribute of the "inject" text of a view (app:lottie_fileName="x.json" → x.json), or null. */
    static String injectAttr(ViewBean v, String name) {
        if (v == null || v.inject == null || v.inject.isEmpty()) return null;
        Matcher m = Pattern.compile("(?:^|\\s)(?:\\w+:)?" + Pattern.quote(name) + "\\s*=\\s*\"([^\"]*)\"").matcher(v.inject);
        return m.find() ? m.group(1) : null;
    }

    /** MapView of the screen selected in a block: the prefix of its fields (controller, map type, markers), or null. */
    String mapField(ViewBean v) {
        if (logicScope.item || v.type != MAPVIEW) return null;
        return mapState(v);
    }

    private String mapState(ViewBean v) {
        useHelper("maps");
        String m = ident(v.id);
        if (!fields.containsKey(m + "Map")) {
            field(m + "Map", "GoogleMapController? " + m + "Map;");
            field(m + "MapType", "MapType " + m + "MapType = MapType.normal;");
            field(m + "Markers", "final Map<String, Marker> " + m + "Markers = {};");
            disposals.add(m + "Map?.dispose();");
            String click = componentEventCall(v.id, "onMarkerClicked", "id");
            methods.put(m + "AddMarker", "/// MapView " + v.id + ": adds a marker (its id is passed to onMarkerClicked); works after onMapReady.\n"
                    + "void " + m + "AddMarker(String id, double lat, double lng) {\n"
                    + "  if (" + m + "Map == null) return;\n"
                    + "  " + m + "Markers[id] = Marker(\n"
                    + "    markerId: MarkerId(id),\n"
                    + "    position: LatLng(lat, lng),\n"
                    + (click != null ? "    onTap: () {\n      if (mounted) " + click + "\n    },\n" : "")
                    + "  );\n"
                    + "}");
            methods.put(m + "Marker", "/// MapView " + v.id + ": changes a marker added before (nothing if there's no marker with this id).\n"
                    + "void " + m + "Marker(String id, Marker Function(Marker marker) change) {\n"
                    + "  final marker = " + m + "Markers[id];\n"
                    + "  if (marker != null) " + m + "Markers[id] = change(marker);\n"
                    + "}");
        }
        return m;
    }

    private String mapWidget(ViewBean v, Ctx ctx) {
        if (ctx.item) {
            return "const ColoredBox(color: Color(0xFFE0E0E0), child: Center(child: Icon(Icons.map, color: Colors.grey)))";
        }
        String m = mapState(v);
        String ready = componentEventCall(v.id, "onMapReady", "");
        return call("GoogleMap",
                "initialCameraPosition: const CameraPosition(target: LatLng(0, 0), zoom: 2)",
                "mapType: " + m + "MapType",
                "markers: Set<Marker>.of(" + m + "Markers.values)",
                "onMapCreated: (controller) {\n  " + m + "Map = controller;\n"
                        + (ready != null ? "  if (mounted) " + ready + "\n" : "") + "}");
    }

    /** Part of configure_android.sh: the Google Maps API key of MapView (Library page). */
    private String mapsKeyScript() {
        if (!helpers.contains("maps")) return "";
        String key = project.googleMapsKey == null ? "" : project.googleMapsKey.trim();
        boolean valid = key.matches("[A-Za-z0-9_-]+");
        String value = valid ? key : "YOUR_GOOGLE_MAPS_API_KEY";
        return "\n# MapView: the Google Maps API key (Library > Google Maps in the Design drawer)\n"
                + "M=android/app/src/main/AndroidManifest.xml\n"
                + "sed -i '/<!-- sketchware:maps-key -->/,/<!-- \\/sketchware:maps-key -->/d' \"$M\"\n"
                + "if ! grep -q 'com.google.android.geo.API_KEY' \"$M\"; then\n"
                + "  sed -i '0,/<\\/application>/s#</application>#    <!-- sketchware:maps-key -->\\n        <meta-data android:name=\"com.google.android.geo.API_KEY\" android:value=\""
                + value + "\" />\\n        <!-- /sketchware:maps-key -->\\n    </application>#' \"$M\"\n"
                + "fi\n"
                + (valid ? "" : "echo \"WARNING: MapView needs a Google Maps API key: enable Google Maps in Library (Design drawer)\"\n")
                + "grep -n 'geo.API_KEY' \"$M\" || true\n";
    }

    /** Field of a BluetoothConnect component (classic Bluetooth through MainActivity); null if it isn't one. */
    String bluetoothVar(String name) {
        if (!isComponent(name, Component.BLUETOOTH)) return null;
        useHelper("bluetooth");
        String n = name.trim();
        String bt = ident(n);
        if (!fields.containsKey(bt)) {
            field(bt, "final SketchBluetooth " + bt + " = SketchBluetooth();");
            disposals.add(bt + ".dispose();");
            String[][] events = {
                    {"onConnected", "tag, deviceData"},
                    {"onDataReceived", "tag, data"},
                    {"onDataSent", "tag, data"},
                    {"onConnectionError", "tag, connectionState, errorMessage"},
                    {"onConnectionStopped", "tag"}};
            for (String[] e : events) {
                String call = componentEventCall(n, e[0], e[1]);
                String params = "(" + e[1] + ")";
                if (call != null) {
                    inits.add(bt + "." + e[0] + " = " + params + " {\n  if (mounted) " + call + "\n};");
                } else if (e[0].equals("onConnectionError")) {
                    inits.add(bt + ".onConnectionError = (tag, connectionState, errorMessage) => debugPrint('" + bt + ": $errorMessage');");
                }
            }
        }
        return bt;
    }

    /** Google sign-in component (FirebaseGoogleLogin): the prefix of its sign-in method, or null. */
    String googleLoginVar(String name) {
        if (!isComponent(name, Component.GOOGLE_LOGIN)) return null;
        useHelper("googleSignIn");
        String n = name.trim();
        String gl = ident(n);
        if (!methods.containsKey(gl + "SignIn")) {
            String picked = componentEventCall(n, "onAccountPicker", "account");
            String cancelled = componentEventCall(n, "onAccountPickerCancelled", "");
            List<String> authCalls = new ArrayList<>();
            boolean auth = false;
            for (Component c : screen.components) {
                if (c.type != Component.FIREBASE_AUTH || c.name == null) continue;
                auth = true;
                String call = componentEventCall(c.name.trim(), "onGoogleSignIn", "%s");
                if (call != null) authCalls.add(call);
            }
            if (auth) useFirebase("firebaseAuth");
            StringBuilder m = new StringBuilder("/// " + n + " (Google sign-in): the Google account picker; onAccountPicker gets the account"
                    + (auth ? ",\n/// then it signs in to Firebase Auth with it (onGoogleSignIn)." : ".") + "\n")
                    .append("Future<void> ").append(gl).append("SignIn() async {\n")
                    .append("  GoogleSignInAccount? account;\n")
                    .append("  String error = '';\n")
                    .append("  try {\n")
                    .append("    await sketchGoogleSignIn();\n")
                    .append("    account = await GoogleSignIn.instance.authenticate();\n")
                    .append("  } on GoogleSignInException catch (e) {\n")
                    .append("    if (e.code != GoogleSignInExceptionCode.canceled) error = e.description ?? e.code.name;\n")
                    .append("  } catch (e) {\n")
                    .append("    error = '$e';\n")
                    .append("  }\n")
                    .append("  if (!mounted) return;\n")
                    .append("  if (account == null) {\n")
                    .append("    if (error.isNotEmpty) debugPrint('").append(gl).append(": $error');\n");
            if (!authCalls.isEmpty()) {
                m.append("    if (error.isNotEmpty) {\n");
                for (String call : authCalls) m.append("      ").append(call.replace("%s", "false, error")).append('\n');
                m.append("      return;\n").append("    }\n");
            }
            if (cancelled != null) m.append("    ").append(cancelled).append('\n');
            m.append("    return;\n").append("  }\n");
            if (picked != null) m.append("  ").append(picked).append('\n');
            if (auth) {
                m.append("  try {\n")
                        .append("    await FirebaseAuth.instance.signInWithCredential(\n")
                        .append("        GoogleAuthProvider.credential(idToken: account.authentication.idToken));\n")
                        .append("    if (!mounted) return;\n");
                for (String call : authCalls) m.append("    ").append(call.replace("%s", "true, ''")).append('\n');
                m.append("  } on FirebaseAuthException catch (e) {\n")
                        .append("    if (!mounted) return;\n");
                if (authCalls.isEmpty()) m.append("    debugPrint('").append(gl).append(": ${e.message ?? e.code}');\n");
                for (String call : authCalls) m.append("    ").append(call.replace("%s", "false, e.message ?? e.code")).append('\n');
                m.append("  }\n");
            }
            m.append("}");
            methods.put(gl + "SignIn", m.toString());
        }
        return gl;
    }

    /** The first Google sign-in component of the screen (SignInButton starts it), or null. */
    private String screenGoogleLogin() {
        Component c = firstComponent(Component.GOOGLE_LOGIN);
        return c == null ? null : googleLoginVar(c.name);
    }

    /** SignInButton: Google's button; it starts the Google sign-in component of the screen (and runs onClick). */
    private String signInButtonWidget(ViewBean v, Ctx ctx) {
        useHelper("googleButton");
        String id = ident(v.id);
        TextBean t = v.text == null ? new TextBean() : v.text;
        String handler = ctx.item ? "() {}" : clickHandler(v.id, true);
        if (!ctx.item) {
            /* the Google sign-in component of the screen starts with the button, then the onClick event runs */
            String gl = screenGoogleLogin();
            if (gl != null) {
                String click = handler.matches("\\w+") ? handler + "();" : "(" + handler + ")();";
                handler = "() {\n  " + gl + "SignIn();\n  " + click + "\n}";
            }
        }
        if (dyn(ctx, "enabled", v.id)) handler = id + "Enabled ? " + handler + " : null";
        else if (v.enabled == 0) handler = "null";
        boolean dynamicStyle = !ctx.item && dyn(ctx, "signIn", v.id);
        return call("SketchGoogleButton",
                "onPressed: " + handler,
                dynamicStyle ? "dark: " + id + "SignInDark" : null,
                dynamicStyle ? "size: " + id + "SignInSize" : null,
                t.text == null || t.text.isEmpty() ? null : "label: " + str(t.text));
    }

    /** SignInButton whose color scheme / size the blocks change: its id, or null. */
    String signInButtonField(ViewBean v) {
        if (logicScope.item || v.type != SIGNINBUTTON) return null;
        dynamic(v, "signIn", "SignInDark", "bool", "false");
        dynamic(v, "signIn", "SignInSize", "int", "1");
        return ident(v.id);
    }

    /** LottieAnimation whose animation the blocks change: the prefix of its fields, or null. */
    String lottieField(ViewBean v) {
        if (logicScope.item || v.type != LOTTIE) return null;
        useHelper("lottie");
        dynamic(v, "lottie", "Lottie", "String", lottieSource(v));
        dynamic(v, "lottie", "LottieRepeat", "int", "false".equals(injectAttr(v, "lottie_loop")) ? "0" : "-1");
        dynamic(v, "lottie", "LottieSpeed", "double", "1.0");
        return ident(v.id);
    }

    /** Animation of a LottieAnimation of the designer (app:lottie_fileName / lottie_url) as a Dart string. */
    private static String lottieSource(ViewBean v) {
        String file = injectAttr(v, "lottie_fileName");
        if (file != null && !file.trim().isEmpty()) return str("assets/" + file.trim().replaceFirst("^/+", ""));
        String url = injectAttr(v, "lottie_url");
        return str(url == null ? "" : url.trim());
    }

    private String lottieWidget(ViewBean v, Ctx ctx) {
        useHelper("lottie");
        String id = ident(v.id);
        boolean autoPlay = !"false".equals(injectAttr(v, "lottie_autoPlay"));
        if (!ctx.item && dyn(ctx, "lottie", v.id)) {
            return call("SketchLottie", "source: " + id + "Lottie", "repeatCount: " + id + "LottieRepeat",
                    "speed: " + id + "LottieSpeed", autoPlay ? null : "autoPlay: false");
        }
        return call("const SketchLottie", "source: " + lottieSource(v),
                "false".equals(injectAttr(v, "lottie_loop")) ? "repeatCount: 0" : null, autoPlay ? null : "autoPlay: false");
    }

    /** YoutubePlayer of the screen selected in a block: its controller, or null. */
    String youtubeField(ViewBean v) {
        if (logicScope.item || v.type != YOUTUBE) return null;
        return youtubeState(v);
    }

    private String youtubeState(ViewBean v) {
        useHelper("youtube");
        String y = ident(v.id) + "Player";
        if (!fields.containsKey(y)) {
            boolean fullscreen = !"false".equals(injectAttr(v, "showFullScreenButton"));
            field(y, "final YoutubePlayerController " + y + " = YoutubePlayerController(\n"
                    + "  params: const YoutubePlayerParams(" + (fullscreen ? "showFullscreenButton: true" : "") + "),\n"
                    + ");");
            disposals.add(y + ".close();");
        }
        return y;
    }

    private String youtubeWidget(ViewBean v, Ctx ctx) {
        if (ctx.item) {
            return "const ColoredBox(color: Colors.black, child: Center(child: Icon(Icons.play_circle, color: Colors.white, size: 48)))";
        }
        return "YoutubePlayer(controller: " + youtubeState(v) + ")";
    }

    /** PatternLockView whose dots / colors / mode the blocks change: its id, or null. */
    String patternField(ViewBean v, String kind) {
        if (logicScope.item || v.type != PATTERNLOCK) return null;
        useHelper("pattern");
        switch (kind) {
            case "dots" -> dynamic(v, "patternDots", "PatternDots", "int", "3");
            case "colors" -> {
                dynamic(v, "patternColors", "PatternNormal", "Color", "const Color(0xFF607D8B)");
                dynamic(v, "patternColors", "PatternCorrect", "Color", "const Color(0xFF4CAF50)");
                dynamic(v, "patternColors", "PatternWrong", "Color", "const Color(0xFFF4511E)");
            }
            case "mode" -> dynamic(v, "patternMode", "PatternMode", "String", "'AUTO_DRAW'");
            default -> dynamic(v, "patternClear", "PatternClear", "int", "0");
        }
        return ident(v.id);
    }

    private String patternWidget(ViewBean v, Ctx ctx) {
        useHelper("pattern");
        String id = ident(v.id);
        List<String> args = new ArrayList<>();
        boolean screenView = !ctx.item;
        if (screenView && dyn(ctx, "patternDots", v.id)) args.add("dotCount: " + id + "PatternDots");
        if (screenView && dyn(ctx, "patternColors", v.id)) {
            args.add("normalColor: " + id + "PatternNormal");
            args.add("correctColor: " + id + "PatternCorrect");
            args.add("wrongColor: " + id + "PatternWrong");
        }
        boolean mode = screenView && dyn(ctx, "patternMode", v.id);
        if (mode) args.add("viewMode: " + id + "PatternMode");
        if (screenView && dyn(ctx, "patternClear", v.id)) args.add("clearCount: " + id + "PatternClear");
        if (screenView) {
            String started = componentEventCall(v.id, "onPatternLockStarted", "");
            if (mode || started != null) {
                args.add("onStarted: () {\n" + (mode ? "  " + id + "PatternMode = 'AUTO_DRAW';\n" : "")
                        + (started != null ? "  " + started + "\n" : "") + "}");
            }
            String progress = componentEventCall(v.id, "onPatternLockProgress", "pattern");
            if (progress != null) args.add("onProgress: (pattern) => " + progress.substring(0, progress.length() - 1));
            String complete = componentEventCall(v.id, "onPatternLockComplete", "pattern");
            if (complete != null) args.add("onComplete: (pattern) => " + complete.substring(0, complete.length() - 1));
            String cleared = componentEventCall(v.id, "onPatternLockCleared", "");
            if (cleared != null) args.add("onCleared: () => " + cleared.substring(0, cleared.length() - 1));
        }
        return call(args.isEmpty() ? "const SketchPatternLock" : "SketchPatternLock", args.toArray(new String[0]));
    }

    /** WaveSideBar whose letters the blocks change: its id, or null. */
    String sideBarField(ViewBean v) {
        if (logicScope.item || v.type != WAVESIDEBAR) return null;
        useHelper("sideBar");
        dynamic(v, "sideBar", "Letters", "List<String>", "List<String>.of(SketchSideBar.defaultLetters)");
        return ident(v.id);
    }

    private String sideBarWidget(ViewBean v, Ctx ctx) {
        useHelper("sideBar");
        String id = ident(v.id);
        boolean letters = !ctx.item && dyn(ctx, "sideBar", v.id);
        String selected = ctx.item ? null : componentEventCall(v.id, "onLetterSelected", "index");
        return call(letters || selected != null ? "SketchSideBar" : "const SketchSideBar",
                letters ? "letters: " + id + "Letters" : null,
                selected != null ? "onSelected: (index) => " + selected.substring(0, selected.length() - 1) : null);
    }

    /** CodeView whose code / theme / language the blocks change: its id, or null. */
    String codeViewField(ViewBean v) {
        if (logicScope.item || v.type != CODEVIEW) return null;
        useHelper("codeView");
        dynamic(v, "code", "Code", "String", "''");
        dynamic(v, "code", "CodeTheme", "String", "'default'");
        dynamic(v, "code", "CodeLanguage", "String", "'auto'");
        return ident(v.id);
    }

    private String codeViewWidget(ViewBean v, Ctx ctx) {
        useHelper("codeView");
        String id = ident(v.id);
        if (!ctx.item && dyn(ctx, "code", v.id)) {
            return call("SketchCodeView", "code: " + id + "Code", "theme: " + id + "CodeTheme", "language: " + id + "CodeLanguage");
        }
        return "const SketchCodeView(code: '')";
    }

    /** BadgeView whose text / colors / size the blocks change: its id, or null. */
    String badgeField(ViewBean v) {
        if (logicScope.item || v.type != BADGE) return null;
        TextBean t = v.text == null ? new TextBean() : v.text;
        dynamic(v, "badge", "Badge", "String", str(t.text == null || t.text.isEmpty() ? "1" : t.text));
        dynamic(v, "badge", "BadgeBg", "Color?", "null");
        dynamic(v, "badge", "BadgeTextColor", "Color?", "null");
        dynamic(v, "badge", "BadgeTextSize", "double?", "null");
        return ident(v.id);
    }

    /** OTPView: the number of fields (setFieldCount) / the listener of the entered code (setOTPListener). */
    String otpField(ViewBean v, boolean listener) {
        if (logicScope.item || v.type != OTP) return null;
        if (listener) return dynamic(v, "otpListener", "OnOtp", "void Function(String otp)?", "null");
        return dynamic(v, "otpCount", "OtpCount", "int", "6");
    }

    /** Native code of MainActivity (configure_android.sh): notifications and / or classic Bluetooth. */
    private String mainActivityScript(boolean notification, boolean bluetooth, boolean app) {
        if (!notification && !bluetooth && !app) return "";
        StringBuilder check = new StringBuilder();
        List<String> parts = new ArrayList<>();
        if (notification) {
            check.append(" || ! grep -q 'sketchware/notification' \"$MAIN\"");
            parts.add("notification blocks");
        }
        if (bluetooth) {
            check.append(" || ! grep -q 'sketchware/bluetooth' \"$MAIN\"");
            parts.add("Bluetooth");
        }
        if (app) {
            check.append(" || ! grep -q 'sketchware/app' \"$MAIN\"");
            parts.add("app blocks");
        }
        StringBuilder sb = new StringBuilder("# MainActivity: native code of the blocks (MethodChannels \"sketchware/...\")\n")
                .append("MAIN=$(find android/app/src/main -name MainActivity.kt | head -1)\n")
                .append("if [ -n \"$MAIN\" ] && { false").append(check).append("; }; then\n")
                .append("  MAIN_PKG=$(sed -n 's/^package //p' \"$MAIN\" | head -1)\n")
                .append("  echo \"package $MAIN_PKG\" > \"$MAIN\"\n")
                .append("  cat >> \"$MAIN\" <<'KOTLIN'\n")
                .append(MAIN_ACTIVITY_IMPORTS)
                .append("\nclass MainActivity : FlutterActivity() {\n")
                .append("    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {\n")
                .append("        super.configureFlutterEngine(flutterEngine)\n");
        if (notification) sb.append(NOTIFICATION_CHANNEL);
        if (bluetooth) sb.append("        btSetup(flutterEngine)\n");
        if (app) sb.append(APP_CHANNEL);
        sb.append("    }\n");
        if (bluetooth) sb.append(BLUETOOTH_KOTLIN);
        sb.append("}\n")
                .append("KOTLIN\n")
                .append("  echo \"MainActivity: ").append(String.join(", ", parts)).append("\"\n")
                .append("fi\n");
        return sb.toString();
    }

    private static final String MAIN_ACTIVITY_IMPORTS = """

            import android.Manifest
            import android.annotation.SuppressLint
            import android.app.Notification
            import android.app.NotificationChannel
            import android.app.NotificationManager
            import android.app.PendingIntent
            import android.bluetooth.BluetoothAdapter
            import android.bluetooth.BluetoothDevice
            import android.bluetooth.BluetoothManager
            import android.bluetooth.BluetoothServerSocket
            import android.bluetooth.BluetoothSocket
            import android.content.BroadcastReceiver
            import android.content.Context
            import android.content.Intent
            import android.content.IntentFilter
            import android.content.pm.PackageManager
            import android.os.Build
            import io.flutter.embedding.android.FlutterActivity
            import io.flutter.embedding.engine.FlutterEngine
            import io.flutter.plugin.common.MethodChannel
            import java.util.UUID
            import java.util.concurrent.Executors
            import kotlin.concurrent.thread
            """;

    /** "sketchware/app": launchApp (set app package) and the runtime permissions of the Permission Command Blocks. */
    private static final String APP_CHANNEL = """
                    MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "sketchware/app").setMethodCallHandler { call, result ->
                        when (call.method) {
                            "launchApp" -> {
                                val launch = packageManager.getLaunchIntentForPackage(call.argument<String>("package") ?: "")
                                if (launch == null) {
                                    result.success(false)
                                } else {
                                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    startActivity(launch)
                                    result.success(true)
                                }
                            }
                            "requestPermissions" -> {
                                val wanted = (call.argument<List<String>>("permissions") ?: emptyList()).filter {
                                    Build.VERSION.SDK_INT >= 23 && checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
                                }
                                if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1003)
                                result.success(wanted.isEmpty())
                            }
                            else -> result.notImplemented()
                        }
                    }
            """;

    private static final String NOTIFICATION_CHANNEL = """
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
            """;

    /** BluetoothConnect of Sketchware (BluetoothController) in Kotlin: one RFCOMM connection, server or client. */
    private static final String BLUETOOTH_KOTLIN = """

                // ---- BluetoothConnect component (MethodChannel "sketchware/bluetooth"): one RFCOMM connection like Sketchware
                private var btChannel: MethodChannel? = null
                private var btReceiver: BroadcastReceiver? = null
                private val btWriter = Executors.newSingleThreadExecutor()
                @Volatile private var btState = "none"
                @Volatile private var btSocket: BluetoothSocket? = null
                @Volatile private var btServer: BluetoothServerSocket? = null
                @Volatile private var btGeneration = 0

                @SuppressLint("MissingPermission")
                private fun btSetup(flutterEngine: FlutterEngine) {
                    val channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "sketchware/bluetooth")
                    btChannel = channel
                    channel.setMethodCallHandler { call, result ->
                        val tag = call.argument<String>("tag") ?: ""
                        val uuid = call.argument<String>("uuid") ?: "00001101-0000-1000-8000-00805F9B34FB"
                        when (call.method) {
                            "init" -> {
                                btRegisterReceiver()
                                btRequestPermission()
                                result.success(btStatus())
                            }
                            "activate" -> {
                                if (!btAllowed()) {
                                    btRequestPermission()
                                    result.success(false)
                                } else {
                                    try {
                                        startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                                        result.success(true)
                                    } catch (e: Exception) {
                                        result.error("bluetooth", e.message, null)
                                    }
                                }
                            }
                            "listen" -> {
                                btListen(tag, uuid)
                                result.success(null)
                            }
                            "connect" -> {
                                btConnect(call.argument<String>("address") ?: "", tag, uuid)
                                result.success(null)
                            }
                            "stop" -> {
                                btStop(tag)
                                result.success(null)
                            }
                            "send" -> {
                                btSend(call.argument<String>("data") ?: "", tag)
                                result.success(null)
                            }
                            else -> result.notImplemented()
                        }
                    }
                }

                override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
                    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
                    if (requestCode == 1002) btEmit("status", btStatus())
                }

                override fun onDestroy() {
                    btReceiver?.let {
                        try {
                            unregisterReceiver(it)
                        } catch (e: Exception) {
                        }
                    }
                    btReceiver = null
                    synchronized(this) {
                        btGeneration++
                        btClose()
                        btState = "none"
                    }
                    btWriter.shutdown()
                    super.onDestroy()
                }

                private fun btAdapter(): BluetoothAdapter? =
                    (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

                private fun btAllowed(): Boolean = Build.VERSION.SDK_INT < 31 ||
                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

                private fun btRequestPermission() {
                    if (!btAllowed()) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1002)
                }

                private fun btEmit(method: String, args: Map<String, Any?>) {
                    runOnUiThread { btChannel?.invokeMethod(method, args) }
                }

                @SuppressLint("MissingPermission")
                private fun btStatus(): Map<String, Any?> {
                    val adapter = btAdapter()
                    var activated = false
                    val paired = ArrayList<Map<String, Any?>>()
                    try {
                        activated = adapter?.isEnabled == true
                        if (adapter != null && btAllowed()) {
                            adapter.bondedDevices?.forEach { device ->
                                paired.add(mapOf("name" to (device.name ?: ""), "address" to device.address))
                            }
                        }
                    } catch (e: SecurityException) {
                    }
                    return mapOf("enabled" to (adapter != null), "activated" to activated, "state" to btState, "paired" to paired)
                }

                private fun btRegisterReceiver() {
                    if (btReceiver != null) return
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            btEmit("status", btStatus())
                        }
                    }
                    btReceiver = receiver
                    val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
                    filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                    if (Build.VERSION.SDK_INT >= 33) {
                        registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                    } else {
                        registerReceiver(receiver, filter)
                    }
                }

                private fun btClose() {
                    try {
                        btServer?.close()
                    } catch (e: Exception) {
                    }
                    try {
                        btSocket?.close()
                    } catch (e: Exception) {
                    }
                    btServer = null
                    btSocket = null
                }

                private fun btFail(generation: Int, tag: String, message: String) {
                    synchronized(this) {
                        if (generation != btGeneration) return
                        btGeneration++
                        btClose()
                        btState = "none"
                    }
                    btEmit("onConnectionError", mapOf("tag" to tag, "state" to "none", "message" to message))
                }

                @SuppressLint("MissingPermission")
                private fun btListen(tag: String, uuid: String) {
                    if (btState != "none") return
                    val adapter = btAdapter()
                    val generation = synchronized(this) {
                        btGeneration++
                        btState = "listen"
                        btGeneration
                    }
                    thread {
                        try {
                            if (adapter == null) throw IllegalStateException("Bluetooth isn't supported")
                            if (!btAllowed()) throw SecurityException("The Bluetooth permission isn't granted")
                            val server = adapter.listenUsingRfcommWithServiceRecord(tag, UUID.fromString(uuid))
                            btServer = server
                            if (generation != btGeneration) {
                                server.close()
                            } else {
                                val socket = server.accept()
                                try {
                                    server.close()
                                } catch (e: Exception) {
                                }
                                btConnected(generation, tag, socket)
                            }
                        } catch (e: Exception) {
                            btFail(generation, tag, e.message ?: e.toString())
                        }
                    }
                }

                @SuppressLint("MissingPermission")
                private fun btConnect(address: String, tag: String, uuid: String) {
                    val adapter = btAdapter()
                    val generation = synchronized(this) {
                        btGeneration++
                        btClose()
                        btState = "connecting"
                        btGeneration
                    }
                    thread {
                        try {
                            if (adapter == null) throw IllegalStateException("Bluetooth isn't supported")
                            if (!btAllowed()) throw SecurityException("The Bluetooth permission isn't granted")
                            val socket = adapter.getRemoteDevice(address).createRfcommSocketToServiceRecord(UUID.fromString(uuid))
                            btSocket = socket
                            socket.connect()
                            btConnected(generation, tag, socket)
                        } catch (e: Exception) {
                            btFail(generation, tag, e.message ?: e.toString())
                        }
                    }
                }

                @SuppressLint("MissingPermission")
                private fun btConnected(generation: Int, tag: String, socket: BluetoothSocket) {
                    synchronized(this) {
                        if (generation != btGeneration) {
                            try {
                                socket.close()
                            } catch (e: Exception) {
                            }
                            return
                        }
                        btSocket = socket
                        btState = "connected"
                    }
                    val device = socket.remoteDevice
                    val name = try {
                        device.name ?: ""
                    } catch (e: SecurityException) {
                        ""
                    }
                    btEmit("onConnected", mapOf("tag" to tag, "state" to "connected", "name" to name, "address" to device.address))
                    val buffer = ByteArray(1024)
                    try {
                        val input = socket.inputStream
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            btEmit("onDataReceived", mapOf("tag" to tag, "data" to String(buffer, 0, count)))
                        }
                    } catch (e: Exception) {
                    }
                    btFail(generation, tag, "Bluetooth connection is disconnected")
                }

                private fun btStop(tag: String) {
                    synchronized(this) {
                        btGeneration++
                        btClose()
                        btState = "none"
                    }
                    btEmit("onConnectionStopped", mapOf("tag" to tag, "state" to "none"))
                }

                private fun btSend(data: String, tag: String) {
                    val socket = btSocket
                    if (btState != "connected" || socket == null) {
                        btEmit("onConnectionError", mapOf("tag" to tag, "state" to btState, "message" to "Bluetooth is not connected yet"))
                        return
                    }
                    btWriter.execute {
                        try {
                            socket.outputStream.write(data.toByteArray())
                            btEmit("onDataSent", mapOf("tag" to tag, "data" to data))
                        } catch (e: Exception) {
                            // the reading thread reports the lost connection
                        }
                    }
                }
            """;

    /** CODEVIEW_THEME of Sketchware (ATOM_ONE_DARK) → a theme of re_highlight ('atom-one-dark'). */
    static String codeViewTheme(String raw) {
        String t = raw.trim().replaceAll("^'|'$", "").replaceFirst("^Theme\\.", "").toUpperCase(Locale.ROOT);
        if (t.isEmpty()) return "'default'";
        if (!t.matches("[A-Z0-9_]+")) return "(" + raw + ").toLowerCase().replaceAll('_', '-')";
        String key;
        if (t.startsWith("ATELIER_")) key = "base16-" + t.toLowerCase(Locale.ROOT).replace('_', '-').replace("-dark", "");
        else key = switch (t) {
            case "DARCULA", "DARKULA" -> "base16-darcula";
            case "GITHUB_GIST" -> "github";
            case "GRUVBOX_DARK" -> "base16-gruvbox-dark-medium";
            case "GRUVBOX_LIGHT" -> "base16-gruvbox-light-medium";
            case "TOMORROW_NIGHT_EIGHTIES" -> "base16-eighties";
            default -> t.toLowerCase(Locale.ROOT).replace('_', '-');
        };
        return str(key);
    }

    /** CODEVIEW_LANGUAGE of Sketchware (C_SHARP) → a language of re_highlight ('csharp'), 'auto' detects it. */
    static String codeViewLanguage(String raw) {
        String l = raw.trim().replaceAll("^'|'$", "").replaceFirst("^Language\\.", "").toUpperCase(Locale.ROOT);
        if (l.isEmpty()) return "'auto'";
        if (!l.matches("[A-Z0-9_]+")) return "(" + raw + ").toLowerCase().replaceAll('_', '')";
        String key = switch (l) {
            case "ARM_ASSEMBLY" -> "armasm";
            case "AVR_ASSEMBLER" -> "avrasm";
            case "CACHE_OBJECT_SCRIPT" -> "cos";
            case "CLOJURE_REPL" -> "clojure-repl";
            case "DEVICE_TREE" -> "dts";
            case "ERLANG_REPL" -> "erlang-repl";
            case "HTML" -> "xml";
            case "HTMLBARS" -> "handlebars";
            case "JBOSS_CLI" -> "jboss-cli";
            case "MIPS_ASSEMBLY" -> "mipsasm";
            case "NIMROD" -> "nim";
            case "PROTOCOL_BUFFERS" -> "protobuf";
            case "ORACLE_RULES_LANGUAGE" -> "ruleslanguage";
            case "TEX" -> "latex";
            case "VBSCRIPT_HTML" -> "vbscript-html";
            case "X86_ASSEMBLY" -> "x86asm";
            default -> l.toLowerCase(Locale.ROOT).replace("_", "");
        };
        return str(key);
    }

    /** HUE_RED, ... (BitmapDescriptorFactory) → the hue of a marker. */
    static String markerHue(String raw) {
        String h = raw.trim().replaceAll("^'|'$", "").replaceFirst("^BitmapDescriptorFactory\\.", "").toUpperCase(Locale.ROOT);
        return switch (h) {
            case "HUE_RED" -> "BitmapDescriptor.hueRed";
            case "HUE_ORANGE" -> "BitmapDescriptor.hueOrange";
            case "HUE_YELLOW" -> "BitmapDescriptor.hueYellow";
            case "HUE_GREEN" -> "BitmapDescriptor.hueGreen";
            case "HUE_CYAN" -> "BitmapDescriptor.hueCyan";
            case "HUE_AZURE" -> "BitmapDescriptor.hueAzure";
            case "HUE_BLUE" -> "BitmapDescriptor.hueBlue";
            case "HUE_VIOLET" -> "BitmapDescriptor.hueViolet";
            case "HUE_MAGENTA" -> "BitmapDescriptor.hueMagenta";
            case "HUE_ROSE" -> "BitmapDescriptor.hueRose";
            default -> h.matches("-?\\d+(\\.\\d+)?") ? h : "BitmapDescriptor.hueRed";
        };
    }

    /** MAP_TYPE_NORMAL, ... → MapType.normal */
    static String mapType(String raw) {
        String t = raw.trim().replaceAll("^'|'$", "").replaceFirst("^GoogleMap\\.", "").toUpperCase(Locale.ROOT);
        return switch (t) {
            case "MAP_TYPE_NONE" -> "MapType.none";
            case "MAP_TYPE_SATELLITE" -> "MapType.satellite";
            case "MAP_TYPE_TERRAIN" -> "MapType.terrain";
            case "MAP_TYPE_HYBRID" -> "MapType.hybrid";
            default -> "MapType.normal";
        };
    }

    /** Top-level helpers of MapView, Bluetooth, Google sign-in, Lottie, YouTube, PatternLock, WaveSideBar, CodeView, ... */
    private String extraWidgetHelpers() {
        StringBuilder out = new StringBuilder();
        if (helpers.contains("bluetooth")) {
            out.append("""

                    /// BluetoothConnect component: classic Bluetooth (RFCOMM) through MainActivity (MethodChannel
                    /// "sketchware/bluetooth"); one connection at a time like Sketchware. The events go to the component
                    /// that called readyConnection / startConnection / stopConnection / sendData last.
                    class SketchBluetooth {
                      SketchBluetooth() {
                        _start();
                      }

                      void Function(String tag, Map<String, dynamic> deviceData)? onConnected;
                      void Function(String tag, String data)? onDataReceived;
                      void Function(String tag, String data)? onDataSent;
                      void Function(String tag, String connectionState, String errorMessage)? onConnectionError;
                      void Function(String tag)? onConnectionStopped;

                      static const String defaultUuid = '00001101-0000-1000-8000-00805F9B34FB';
                      static const MethodChannel _channel = MethodChannel('sketchware/bluetooth');
                      static SketchBluetooth? _listener;
                      static bool _started = false;
                      static bool _enabled = false;
                      static bool _activated = false;
                      static String _state = 'none';
                      static List<Map<String, dynamic>> _paired = [];

                      static void _start() {
                        if (_started) return;
                        _started = true;
                        _channel.setMethodCallHandler(_onCall);
                        _channel.invokeMethod<Object?>('init').then(_status, onError: (Object e) => debugPrint('Bluetooth: $e'));
                      }

                      static void _status(Object? status) {
                        if (status is! Map) return;
                        if (status.containsKey('enabled')) _enabled = status['enabled'] == true;
                        if (status.containsKey('activated')) _activated = status['activated'] == true;
                        if (status['state'] != null) _state = status['state'].toString();
                        final paired = status['paired'];
                        if (paired is List) {
                          _paired = [
                            for (final device in paired)
                              if (device is Map)
                                <String, dynamic>{'name': '${device['name'] ?? ''}', 'address': '${device['address'] ?? ''}'},
                          ];
                        }
                      }

                      static Future<Object?> _onCall(MethodCall call) async {
                        final args = call.arguments is Map ? call.arguments as Map : const {};
                        _status(args);
                        final tag = '${args['tag'] ?? ''}';
                        final listener = _listener;
                        switch (call.method) {
                          case 'onConnected':
                            listener?.onConnected?.call(tag, {'name': '${args['name'] ?? ''}', 'address': '${args['address'] ?? ''}'});
                          case 'onDataReceived':
                            listener?.onDataReceived?.call(tag, '${args['data'] ?? ''}');
                          case 'onDataSent':
                            listener?.onDataSent?.call(tag, '${args['data'] ?? ''}');
                          case 'onConnectionError':
                            listener?.onConnectionError?.call(tag, _state, '${args['message'] ?? ''}');
                          case 'onConnectionStopped':
                            listener?.onConnectionStopped?.call(tag);
                        }
                        return null;
                      }

                      /// The device has Bluetooth
                      bool get isBluetoothEnabled => _enabled;

                      /// Bluetooth is on
                      bool get isBluetoothActivated => _activated;

                      /// Asks the user to turn Bluetooth on
                      void activateBluetooth() => _invoke('activate', {});

                      String getRandomUuid() {
                        final random = math.Random.secure();
                        final bytes = List<int>.generate(16, (_) => random.nextInt(256));
                        bytes[6] = (bytes[6] & 0x0f) | 0x40;
                        bytes[8] = (bytes[8] & 0x3f) | 0x80;
                        final hex = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
                        return '${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}';
                      }

                      /// Adds the paired devices ({name, address}) to the list
                      void getPairedDevices(List<Map<String, dynamic>> results) {
                        results.addAll(_paired.map((device) => Map<String, dynamic>.of(device)));
                      }

                      /// Waits for a device to connect (server)
                      void readyConnection(String tag, [String uuid = defaultUuid]) {
                        _listener = this;
                        if (_state == 'none') _invoke('listen', {'tag': tag, 'uuid': uuid});
                      }

                      /// Connects to the device with this address
                      void startConnection(String address, String tag, [String uuid = defaultUuid]) {
                        _listener = this;
                        _state = 'connecting';
                        _invoke('connect', {'address': address, 'tag': tag, 'uuid': uuid});
                      }

                      void stopConnection(String tag) {
                        _listener = this;
                        _invoke('stop', {'tag': tag});
                      }

                      void sendData(String data, String tag) {
                        _listener = this;
                        if (_state != 'connected') {
                          onConnectionError?.call(tag, _state, 'Bluetooth is not connected yet');
                          return;
                        }
                        _invoke('send', {'data': data, 'tag': tag});
                      }

                      void _invoke(String method, Map<String, Object?> args) {
                        _channel.invokeMethod<Object?>(method, args).then((_) {}, onError: (Object e) {
                          onConnectionError?.call('${args['tag'] ?? ''}', _state, '$e');
                        });
                      }

                      void dispose() {
                        if (identical(_listener, this)) _listener = null;
                      }
                    }
                    """);
        }
        if (helpers.contains("googleSignIn")) {
            String clientId = project.googleWebClientId == null ? "" : project.googleWebClientId.trim();
            out.append("\n/// google_sign_in: initialized once; serverClientId is the web client id of Firebase (for the id token).\n")
                    .append("Future<void>? _sketchGoogleSignIn;\n\n")
                    .append("Future<void> sketchGoogleSignIn() {\n")
                    .append(clientId.isEmpty()
                            ? "  // Add the web client id of Firebase (Authentication > Sign-in method > Google) as serverClientId\n"
                            + "  return _sketchGoogleSignIn ??= GoogleSignIn.instance.initialize();\n"
                            : "  return _sketchGoogleSignIn ??= GoogleSignIn.instance.initialize(serverClientId: " + str(clientId) + ");\n")
                    .append("}\n");
        }
        if (helpers.contains("googleButton")) {
            out.append("""

                    /// SignInButton: Google's sign-in button (size: 0 icon only, 1 standard, 2 wide).
                    class SketchGoogleButton extends StatelessWidget {
                      const SketchGoogleButton({super.key, required this.onPressed, this.dark = false, this.size = 1, this.label = 'Sign in'});

                      final VoidCallback? onPressed;
                      final bool dark;
                      final int size;
                      final String label;

                      @override
                      Widget build(BuildContext context) {
                        final logo = Container(
                          width: 22,
                          height: 22,
                          alignment: Alignment.center,
                          decoration: BoxDecoration(color: Colors.white, borderRadius: BorderRadius.circular(2)),
                          child: const Text('G', style: TextStyle(color: Color(0xFF4285F4), fontWeight: FontWeight.bold, fontSize: 16)),
                        );
                        return ElevatedButton(
                          onPressed: onPressed,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: dark ? const Color(0xFF4285F4) : Colors.white,
                            foregroundColor: dark ? Colors.white : Colors.black87,
                            padding: EdgeInsets.symmetric(horizontal: size == 0 ? 6 : 12, vertical: 8),
                            minimumSize: const Size(40, 40),
                          ),
                          child: size == 0
                              ? logo
                              : Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [logo, const SizedBox(width: 12), Text(size == 2 && label == 'Sign in' ? 'Sign in with Google' : label)],
                                ),
                        );
                      }
                    }
                    """);
        }
        if (helpers.contains("lottie")) {
            out.append("""

                    /// LottieAnimation: an animation of the assets ('assets/x.json'), a URL or JSON text; repeatCount -1 repeats
                    /// it forever, speed 2.0 plays it twice as fast.
                    class SketchLottie extends StatefulWidget {
                      const SketchLottie({super.key, required this.source, this.repeatCount = -1, this.speed = 1, this.autoPlay = true});

                      final String source;
                      final int repeatCount;
                      final double speed;
                      final bool autoPlay;

                      @override
                      State<SketchLottie> createState() => _SketchLottieState();
                    }

                    class _SketchLottieState extends State<SketchLottie> with SingleTickerProviderStateMixin {
                      late final AnimationController _controller = AnimationController(vsync: this);
                      Duration? _duration;
                      int _played = 0;
                      String _jsonSource = '';
                      Uint8List _json = Uint8List(0);

                      @override
                      void initState() {
                        super.initState();
                        _controller.addStatusListener((status) {
                          if (status != AnimationStatus.completed) return;
                          _played++;
                          if (widget.repeatCount < 0 || _played <= widget.repeatCount) _controller.forward(from: 0);
                        });
                      }

                      @override
                      void didUpdateWidget(SketchLottie oldWidget) {
                        super.didUpdateWidget(oldWidget);
                        if (oldWidget.source != widget.source) {
                          _duration = null;
                          _controller.reset();
                        } else if (oldWidget.speed != widget.speed || oldWidget.repeatCount != widget.repeatCount) {
                          _play();
                        }
                      }

                      void _play() {
                        final duration = _duration;
                        if (duration == null || !widget.autoPlay) return;
                        final speed = widget.speed <= 0 ? 1.0 : widget.speed;
                        _controller.duration = duration * (1 / speed);
                        _played = 0;
                        _controller.forward(from: 0);
                      }

                      void _loaded(LottieComposition composition) {
                        _duration = composition.duration;
                        _play();
                      }

                      Widget _error(BuildContext context, Object error, StackTrace? stackTrace) {
                        return const Icon(Icons.animation, size: 48, color: Colors.grey);
                      }

                      @override
                      void dispose() {
                        _controller.dispose();
                        super.dispose();
                      }

                      @override
                      Widget build(BuildContext context) {
                        final source = widget.source.trim();
                        if (source.isEmpty) return _error(context, 'empty', null);
                        if (source.startsWith('{')) {
                          if (_jsonSource != source) {
                            _jsonSource = source;
                            _json = Uint8List.fromList(utf8.encode(source));
                          }
                          return Lottie.memory(_json, controller: _controller, onLoaded: _loaded, errorBuilder: _error);
                        }
                        if (source.startsWith('http://') || source.startsWith('https://')) {
                          return Lottie.network(source, controller: _controller, onLoaded: _loaded, errorBuilder: _error);
                        }
                        return Lottie.asset(source, controller: _controller, onLoaded: _loaded, errorBuilder: _error);
                      }
                    }
                    """);
        }
        if (helpers.contains("youtube")) {
            out.append("""

                    /// YoutubePlayer: the id of a video (a YouTube link works too).
                    String sketchYoutubeId(String video) {
                      final id = video.trim();
                      if (!id.contains('://')) return id;
                      return YoutubePlayerController.convertUrlToId(id) ?? id;
                    }
                    """);
        }
        if (helpers.contains("pattern")) {
            out.append("""

                    /// PatternLockView: dotCount x dotCount dots joined by dragging; the pattern is the list of the dot ids
                    /// (row * dotCount + column) like PatternLockView. viewMode: CORRECT, WRONG or AUTO_DRAW.
                    class SketchPatternLock extends StatefulWidget {
                      const SketchPatternLock({
                        super.key,
                        this.dotCount = 3,
                        this.normalColor = const Color(0xFF607D8B),
                        this.correctColor = const Color(0xFF4CAF50),
                        this.wrongColor = const Color(0xFFF4511E),
                        this.viewMode = 'AUTO_DRAW',
                        this.clearCount = 0,
                        this.onStarted,
                        this.onProgress,
                        this.onComplete,
                        this.onCleared,
                      });

                      final int dotCount;
                      final Color normalColor;
                      final Color correctColor;
                      final Color wrongColor;
                      final String viewMode;

                      /// Changed by the clearPattern block
                      final int clearCount;
                      final VoidCallback? onStarted;
                      final ValueChanged<List<String>>? onProgress;
                      final ValueChanged<List<String>>? onComplete;
                      final VoidCallback? onCleared;

                      @override
                      State<SketchPatternLock> createState() => _SketchPatternLockState();
                    }

                    class _SketchPatternLockState extends State<SketchPatternLock> {
                      final List<int> _dots = [];
                      Offset? _finger;
                      String _mode = 'AUTO_DRAW';

                      int get _count => widget.dotCount < 2 ? 2 : widget.dotCount;

                      @override
                      void initState() {
                        super.initState();
                        _mode = widget.viewMode;
                      }

                      @override
                      void didUpdateWidget(SketchPatternLock oldWidget) {
                        super.didUpdateWidget(oldWidget);
                        if (oldWidget.viewMode != widget.viewMode) _mode = widget.viewMode;
                        if (oldWidget.clearCount != widget.clearCount || oldWidget.dotCount != widget.dotCount) {
                          _dots.clear();
                          _finger = null;
                          if (oldWidget.clearCount != widget.clearCount) {
                            _mode = 'AUTO_DRAW';
                            WidgetsBinding.instance.addPostFrameCallback((_) {
                              if (mounted) widget.onCleared?.call();
                            });
                          }
                        }
                      }

                      List<String> get _pattern => [for (final dot in _dots) '$dot'];

                      void _add(Offset position, double size) {
                        final cell = size / _count;
                        final column = (position.dx / cell).floor();
                        final row = (position.dy / cell).floor();
                        if (column < 0 || row < 0 || column >= _count || row >= _count) return;
                        final center = Offset((column + 0.5) * cell, (row + 0.5) * cell);
                        if ((position - center).distance > cell * 0.35) return;
                        final dot = row * _count + column;
                        if (_dots.contains(dot)) return;
                        _dots.add(dot);
                        widget.onProgress?.call(_pattern);
                      }

                      @override
                      Widget build(BuildContext context) {
                        return LayoutBuilder(builder: (context, constraints) {
                          final width = constraints.maxWidth.isFinite ? constraints.maxWidth : 280.0;
                          final height = constraints.maxHeight.isFinite ? constraints.maxHeight : width;
                          final size = width < height ? width : height;
                          final color = _mode == 'WRONG'
                              ? widget.wrongColor
                              : _mode == 'CORRECT'
                                  ? widget.correctColor
                                  : widget.normalColor;
                          return Center(
                            child: GestureDetector(
                              onPanStart: (details) {
                                _dots.clear();
                                _mode = 'AUTO_DRAW';
                                _finger = details.localPosition;
                                widget.onStarted?.call();
                                _add(details.localPosition, size);
                                setState(() {});
                              },
                              onPanUpdate: (details) {
                                _finger = details.localPosition;
                                _add(details.localPosition, size);
                                setState(() {});
                              },
                              onPanEnd: (_) {
                                _finger = null;
                                setState(() {});
                                if (_dots.isNotEmpty) widget.onComplete?.call(_pattern);
                              },
                              child: CustomPaint(
                                size: Size.square(size),
                                painter: _SketchPatternPainter(_count, List<int>.of(_dots), _finger, color, widget.normalColor),
                              ),
                            ),
                          );
                        });
                      }
                    }

                    class _SketchPatternPainter extends CustomPainter {
                      _SketchPatternPainter(this.count, this.dots, this.finger, this.color, this.dotColor);

                      final int count;
                      final List<int> dots;
                      final Offset? finger;
                      final Color color;
                      final Color dotColor;

                      @override
                      void paint(Canvas canvas, Size size) {
                        final cell = size.width / count;
                        Offset center(int dot) => Offset((dot % count + 0.5) * cell, (dot ~/ count + 0.5) * cell);
                        final line = Paint()
                          ..color = color
                          ..strokeWidth = cell * 0.08
                          ..strokeCap = StrokeCap.round
                          ..style = PaintingStyle.stroke;
                        for (var i = 1; i < dots.length; i++) {
                          canvas.drawLine(center(dots[i - 1]), center(dots[i]), line);
                        }
                        final end = finger;
                        if (end != null && dots.isNotEmpty) canvas.drawLine(center(dots.last), end, line);
                        for (var i = 0; i < count * count; i++) {
                          final selected = dots.contains(i);
                          canvas.drawCircle(center(i), cell * (selected ? 0.12 : 0.08), Paint()..color = selected ? color : dotColor);
                        }
                      }

                      @override
                      bool shouldRepaint(covariant CustomPainter oldDelegate) => true;
                    }

                    /// PatternLockView: the pattern as text / MD5 / SHA-1 (PatternLockUtils).
                    String sketchPatternString(List<dynamic> pattern) => pattern.join();
                    """);
            if (helpers.contains("patternHash")) {
                out.append("""
                        String sketchPatternMd5(List<dynamic> pattern) => md5.convert(utf8.encode(sketchPatternString(pattern))).toString();
                        String sketchPatternSha1(List<dynamic> pattern) => sha1.convert(utf8.encode(sketchPatternString(pattern))).toString();
                        """);
            }
        }
        if (helpers.contains("sideBar")) {
            out.append("""

                    /// WaveSideBar: an index bar of letters; touching / dragging selects a letter (onLetterSelected).
                    class SketchSideBar extends StatefulWidget {
                      const SketchSideBar({super.key, this.letters = defaultLetters, this.onSelected});

                      static const List<String> defaultLetters = [
                        'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I', 'J', 'K', 'L', 'M', 'N', 'O', 'P', 'Q', 'R', 'S', 'T', 'U', //
                        'V', 'W', 'X', 'Y', 'Z', '#',
                      ];

                      final List<String> letters;
                      final ValueChanged<String>? onSelected;

                      @override
                      State<SketchSideBar> createState() => _SketchSideBarState();
                    }

                    class _SketchSideBarState extends State<SketchSideBar> {
                      int _selected = -1;

                      void _select(double y, double letterHeight) {
                        final letters = widget.letters;
                        if (letters.isEmpty) return;
                        final row = (y / letterHeight).floor();
                        final index = row < 0 ? 0 : row >= letters.length ? letters.length - 1 : row;
                        if (index == _selected) return;
                        setState(() => _selected = index);
                        widget.onSelected?.call(letters[index]);
                      }

                      @override
                      Widget build(BuildContext context) {
                        final letters = widget.letters;
                        return LayoutBuilder(builder: (context, constraints) {
                          var letterHeight = 18.0;
                          if (constraints.maxHeight.isFinite && letters.isNotEmpty && letters.length * letterHeight > constraints.maxHeight) {
                            letterHeight = constraints.maxHeight / letters.length;
                          }
                          return GestureDetector(
                            behavior: HitTestBehavior.opaque,
                            onTapDown: (details) => _select(details.localPosition.dy, letterHeight),
                            onTapUp: (_) => setState(() => _selected = -1),
                            onVerticalDragStart: (details) => _select(details.localPosition.dy, letterHeight),
                            onVerticalDragUpdate: (details) => _select(details.localPosition.dy, letterHeight),
                            onVerticalDragEnd: (_) => setState(() => _selected = -1),
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                for (var i = 0; i < letters.length; i++)
                                  SizedBox(
                                    width: 28,
                                    height: letterHeight,
                                    child: Center(
                                      child: Text(
                                        letters[i],
                                        style: TextStyle(
                                          fontSize: letterHeight * 0.6,
                                          fontWeight: i == _selected ? FontWeight.bold : FontWeight.normal,
                                          color: i == _selected ? Theme.of(context).colorScheme.primary : Colors.grey.shade700,
                                        ),
                                      ),
                                    ),
                                  ),
                              ],
                            ),
                          );
                        });
                      }
                    }
                    """);
        }
        if (helpers.contains("codeView")) {
            out.append("""

                    /// CodeView: highlighted code (re_highlight); theme 'atom-one-dark', ..., language 'java', ... or 'auto'.
                    class SketchCodeView extends StatelessWidget {
                      const SketchCodeView({super.key, required this.code, this.theme = 'default', this.language = 'auto'});

                      final String code;
                      final String theme;
                      final String language;

                      static final Highlight _highlight = Highlight()..registerLanguages(builtinAllLanguages);
                      static const List<String> _autoLanguages = [
                        'java', 'kotlin', 'dart', 'javascript', 'typescript', 'python', 'xml', 'json', 'cpp', 'c', 'csharp', //
                        'css', 'bash', 'sql', 'php', 'go', 'swift', 'yaml', 'markdown',
                      ];

                      @override
                      Widget build(BuildContext context) {
                        final style = builtinAllThemes[theme] ?? builtinAllThemes['base16-$theme'] ?? builtinAllThemes['default']
                            ?? const <String, TextStyle>{};
                        final base = TextStyle(fontFamily: 'monospace', fontSize: 13, color: style['root']?.color ?? Colors.black87);
                        InlineSpan span = TextSpan(text: code, style: base);
                        try {
                          final result = builtinAllLanguages.containsKey(language)
                              ? _highlight.highlight(code: code, language: language)
                              : _highlight.highlightAuto(code, _autoLanguages);
                          final renderer = TextSpanRenderer(base, style);
                          result.render(renderer);
                          span = renderer.span ?? span;
                        } catch (e) {
                          debugPrint('CodeView: $e');
                        }
                        return Container(
                          color: style['root']?.backgroundColor ?? const Color(0xFFF6F8FA),
                          padding: const EdgeInsets.all(8),
                          child: SingleChildScrollView(
                            scrollDirection: Axis.horizontal,
                            child: SelectableText.rich(TextSpan(children: [span])),
                          ),
                        );
                      }
                    }
                    """);
        }
        if (helpers.contains("itemWebView")) {
            out.append("""

                    /// WebView of a ListView item (its own controller).
                    class SketchWebView extends StatefulWidget {
                      const SketchWebView({super.key, this.url = ''});

                      final String url;

                      @override
                      State<SketchWebView> createState() => _SketchWebViewState();
                    }

                    class _SketchWebViewState extends State<SketchWebView> {
                      late final WebViewController _controller = WebViewController()..setJavaScriptMode(JavaScriptMode.unrestricted);

                      @override
                      void initState() {
                        super.initState();
                        _load();
                      }

                      @override
                      void didUpdateWidget(SketchWebView oldWidget) {
                        super.didUpdateWidget(oldWidget);
                        if (oldWidget.url != widget.url) _load();
                      }

                      void _load() {
                        if (widget.url.isEmpty) {
                          _controller.loadHtmlString('<html><body></body></html>');
                        } else {
                          _controller.loadRequest(Uri.parse(widget.url));
                        }
                      }

                      @override
                      Widget build(BuildContext context) => WebViewWidget(controller: _controller);
                    }
                    """);
        }
        if (helpers.contains("itemBanner")) {
            out.append("""

                    /// AdView of a ListView item: loads its own banner (AdMob).
                    class SketchBannerAd extends StatefulWidget {
                      const SketchBannerAd({super.key, this.size = AdSize.banner});

                      final AdSize size;

                      @override
                      State<SketchBannerAd> createState() => _SketchBannerAdState();
                    }

                    class _SketchBannerAdState extends State<SketchBannerAd> {
                      BannerAd? _ad;
                      bool _loaded = false;

                      @override
                      void initState() {
                        super.initState();
                        _ad = BannerAd(
                          adUnitId: sketchBannerAdUnit,
                          size: widget.size,
                          request: const AdRequest(),
                          listener: BannerAdListener(
                            onAdLoaded: (ad) {
                              if (mounted) setState(() => _loaded = true);
                            },
                            onAdFailedToLoad: (ad, error) {
                              ad.dispose();
                              if (identical(ad, _ad)) _ad = null;
                              debugPrint('AdView: ${error.message}');
                            },
                          ),
                        )..load();
                      }

                      @override
                      void dispose() {
                        _ad?.dispose();
                        super.dispose();
                      }

                      @override
                      Widget build(BuildContext context) {
                        final ad = _ad;
                        if (ad == null || !_loaded) return const SizedBox.shrink();
                        return SizedBox(width: ad.size.width.toDouble(), height: ad.size.height.toDouble(), child: AdWidget(ad: ad));
                      }
                    }
                    """);
        }
        return out.toString();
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

    /** Cloud Message component (firebase_messaging); false if it isn't one. */
    boolean cloudMessageVar(String name) {
        if (!isComponent(name, Component.CLOUD_MESSAGE)) return false;
        useFirebase("firebaseMessaging");
        /* the messages that come while the app is open are shown like the Notification component's */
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

    /** The Intent opens another app (its "set app package" block). */
    boolean launchesApp(String intent) {
        return appIntents.contains(ident(intent == null || intent.isEmpty() ? "intent" : intent.trim()));
    }

    /**
     * ViewPager setFragmentAdapter: the pages of the PageView come from the adapter's onFragmentAdded event (a screen
     * per position), the number of pages is in the state. Returns the field of the page count, or null.
     */
    String fragmentAdapter(ViewBean pager, String adapter) {
        if (logicScope.item || pager.type != VIEWPAGER || adapter == null || adapter.trim().isEmpty()) return null;
        if (pagerField(pager) == null) return null;
        pagerAdapters.put(ident(pager.id), adapter.trim());
        return dynamic(pager, "fragments", "Fragments", "int", "0");
    }

    /** The page widget of a position of a ViewPager with a FragmentAdapter. */
    private String fragmentPage(String pagerIdent, String index) {
        String adapter = pagerAdapters.get(pagerIdent);
        if (adapter == null || !componentEvents.contains(adapter + ":onFragmentAdded")) return "const SizedBox.shrink()";
        return componentEventMethod(adapter, "onFragmentAdded") + "(" + index + ")";
    }

    /** The tab title of a position of a ViewPager with a FragmentAdapter (its onTabAdded event). */
    private String fragmentTitle(String pagerIdent, String index) {
        String adapter = pagerAdapters.get(pagerIdent);
        if (adapter == null || !componentEvents.contains(adapter + ":onTabAdded")) return "''";
        return componentEventMethod(adapter, "onTabAdded") + "(" + index + ")";
    }

    /** Screen selected in a block ("Fragment1FragmentActivity", "second"), or null. */
    Screen screenOf(String activity) {
        String a = activity == null ? "" : activity.trim();
        if (a.endsWith(".class")) a = a.substring(0, a.length() - 6);
        for (Screen s : project.screens) {
            if (activityName(s.fileName).equals(a) || s.fileName.equals(a) || screenClassName(s.fileName).equals(a)) return s;
        }
        return null;
    }

    /** "Menu get menu from file": the items of the menu resource go to the AppBar menu; null if there is no such menu. */
    String inflateMenu(String menu) {
        String name = menu == null ? "" : menu.trim();
        if (name.startsWith("R.menu.")) name = name.substring(7);
        List<String[]> items = project.menus.get(name);
        if (items == null) return null;
        String field = optionsMenuField();
        List<String> lines = new ArrayList<>();
        lines.add("// menu " + name + ".xml");
        int id = 1;
        for (String[] item : items) {
            String title = item[1] == null ? "" : item[1];
            if (title.startsWith("@string/")) title = project.strings.getOrDefault(title.substring(8), title.substring(8));
            lines.add(field + ".add((id: " + id++ + ", title: " + str(title) + ")); // " + item[0]);
        }
        return String.join("\n", lines);
    }

    /** "Custom Variable Block: add variable": a Java declaration becomes a dynamic field; null if it has no name. */
    String customVariable(String declaration) {
        String raw = declaration == null ? "" : declaration.trim();
        if (raw.isEmpty()) return "";
        String head = raw.contains("=") ? raw.substring(0, raw.indexOf('=')) : raw;
        Matcher m = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*;?\\s*$").matcher(head.trim());
        if (!m.find()) return null;
        String name = ident(m.group(1));
        field(name, "dynamic " + name + "; // " + raw.replace("\n", " "));
        return "";
    }

    /** "Permission Command Block": add (declared and requested at start) / remove (not requested, not declared). */
    void permission(String permission, boolean add) {
        String p = permission == null ? "" : permission.trim();
        if (p.startsWith("'") && p.endsWith("'") && p.length() > 1) p = p.substring(1, p.length() - 1);
        if (p.startsWith("Manifest.permission.")) p = p.substring("Manifest.permission.".length());
        if (p.isEmpty()) return;
        if (!p.contains(".")) p = "android.permission." + p;
        if (add) {
            removedPermissions.remove(p);
            requestedPermissions.add(p);
            androidPermissions.add(p);
            useHelper("appChannel");
        } else {
            requestedPermissions.remove(p);
            removedPermissions.add(p);
        }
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

    // ---- extra blocks (BlocksHandler / ExtraBlocks / ExtraPaletteBlock)

    /** Ids of the options menu items that are disabled / hidden (menuItemSetEnabled / menuItemSetVisible). */
    String optionsMenuStateField(String kind) {
        String name = (optionsMenuField().equals("contextMenu") ? "contextMenu" : "optionsMenu") + kind;
        field(name, "final Set<int> " + name + " = <int>{};");
        return name;
    }

    /** Method: the screen was opened with an extra (Intent hasExtra). */
    String hasExtraMethod() {
        methods.putIfAbsent("intentHasExtra", """
                /// The screen that opened this one put this extra (Intent.putExtra).
                bool intentHasExtra(String key) {
                  final arguments = ModalRoute.of(context)?.settings.arguments;
                  return arguments is Map && arguments.containsKey(key);
                }""");
        return "intentHasExtra";
    }

    /** The icon (an image asset, '' = none) of a Dialog component (Dialog setIcon). */
    String dialogIconField(String name) {
        return dialogVar(name) + "Icon";
    }

    /** The component of the event whose blocks are being converted (AsyncTask publishProgress). */
    private String eventTarget;

    /** AsyncTask execute: onPreExecute, doInBackground (after the current frame), then onPostExecute. */
    String asyncTaskExecute(String task, String param) {
        Component c = component(task == null ? "" : task.trim());
        if (c == null || c.type != Component.ASYNCTASK) return null;
        String n = c.name.trim();
        String pre = componentEventCall(n, "onPreExecute", "");
        boolean background = componentEvents.contains(n + ":doInBackground");
        String post = componentEventCall(n, "onPostExecute", background ? "result" : "''");
        StringBuilder sb = new StringBuilder("/* AsyncTask ").append(n).append(": the work runs after the current frame */\n")
                .append("() async {\n");
        if (pre != null) sb.append("  ").append(pre).append('\n');
        if (background) {
            sb.append("  final result = await Future(() => ").append(componentEventMethod(n, "doInBackground")).append("(")
                    .append(param).append(".toString()));\n");
        }
        if (post != null) sb.append("  if (mounted) ").append(post).append('\n');
        return sb.append("}();").toString();
    }

    /** AsyncTask publishProgress in doInBackground: onProgressUpdate of that AsyncTask. */
    String asyncTaskProgress(String value) {
        if (eventTarget == null) return null;
        Component c = component(eventTarget);
        if (c == null || c.type != Component.ASYNCTASK) return null;
        String call = componentEventCall(c.name.trim(), "onProgressUpdate", value);
        return call == null ? "" : "if (mounted) " + call;
    }

    /** Loading progress (0-100) of a WebView (webviewGetProgress). */
    String webProgressField(ViewBean v) {
        if (logicScope.item || v.type != WEBVIEW) return null;
        return dynamic(v, "webProgress", "Progress", "int", "0");
    }

    /** EditText disable suggestions: enableSuggestions / autocorrect of the TextField. */
    String suggestionsField(ViewBean v) {
        return dynamic(v, "suggestions", "Suggestions", "bool", "true");
    }

    /** RecyclerView with a horizontal LayoutManager. */
    String horizontalField(ViewBean v) {
        if (logicScope.item || listDataField(v) == null || v.type == VIEWPAGER) return null;
        return dynamic(v, "horizontal", "Horizontal", "bool", "false");
    }

    /** GridView vertical / horizontal spacing. */
    String gridSpacingField(ViewBean v, boolean vertical) {
        if (logicScope.item || v.type != GRIDVIEW) return null;
        return vertical ? dynamic(v, "gridSpacingV", "SpacingV", "double", "0")
                : dynamic(v, "gridSpacingH", "SpacingH", "double", "0");
    }

    /** TimePicker setIs24HourView. */
    String time24Field(ViewBean v) {
        if (timePickerField(v) == null) return null;
        return dynamic(v, "time24", "Time24", "bool", "false");
    }

    /** The suggestions of an AutoCompleteTextView / MultiAutoCompleteTextView (setListData). */
    String autoDataField(ViewBean v) {
        if (logicScope.item || !(v.type == AUTOCOMPLETE || v.type == MULTIAUTOCOMPLETE)) return null;
        return dynamic(v, "autoData", "Options", "List<String>", "[]");
    }

    /** setThreshold: the number of characters typed before the suggestions show (2 like in Android). */
    String thresholdField(ViewBean v) {
        if (autoDataField(v) == null) return null;
        return dynamic(v, "threshold", "Threshold", "int", "2");
    }

    /** Tabs added by "TabLayout addTab" blocks. */
    String tabsField(ViewBean v) {
        if (logicScope.item || v.type != TABLAYOUT) return null;
        return dynamic(v, "tabs", "Tabs", "List<String>", "[]");
    }

    /** TabLayout setupWithViewPager: the ViewPager linked to the tabs (by TabLayout id). */
    private final Map<String, String> linkedPagers = new HashMap<>();

    String linkTabs(ViewBean tab, ViewBean pager) {
        if (logicScope.item || tab.type != TABLAYOUT || pager.type != VIEWPAGER) return null;
        String p = pagerField(pager);
        if (p == null) return null;
        linkedPagers.put(tab.id, p);
        logicScope.dynamic.computeIfAbsent("tabPager", k -> new HashSet<>()).add(tab.id);
        return p;
    }

    /** Colors / indicator of a TabLayout (setTabTextColors, setSelectedTabIndicatorColor, ...). */
    String tabStyleField(ViewBean v, String suffix, String type) {
        if (logicScope.item || v.type != TABLAYOUT) return null;
        return dynamic(v, "tab" + suffix, "Tab" + suffix, type, "null");
    }

    /** Items added by "BottomNavigationView add item" blocks. */
    String navItemsField(ViewBean v) {
        if (logicScope.item || v.type != BOTTOMNAV) return null;
        return dynamic(v, "navItems", "Items", "List<({int id, String title, String icon})>", "[]");
    }

    /** ViewPager setOffscreenPageLimit (kept for getOffscreenPageLimit). */
    String offscreenField(ViewBean v) {
        if (logicScope.item || v.type != VIEWPAGER) return null;
        return dynamic(v, "offscreen", "OffscreenPageLimit", "int", "1");
    }

    /** Box / counter of a TextInputLayout: Fill, Stroke (Color?), Mode (0 none, 1 filled, 2 outline), Radii, Counter, MaxLength. */
    String tilField(ViewBean v, String kind) {
        if (logicScope.item || v.type != TEXTINPUTLAYOUT) return null;
        return switch (kind) {
            case "Fill", "Stroke" -> dynamic(v, "til" + kind, "Box" + kind, "Color?", "null");
            case "Mode" -> dynamic(v, "tilMode", "BoxMode", "int", "2");
            case "Radii" -> dynamic(v, "tilRadii", "BoxRadii", "BorderRadius?", "null");
            case "Counter" -> dynamic(v, "tilCounter", "Counter", "bool", "false");
            default -> dynamic(v, "tilMaxLength", "CounterMaxLength", "int", "0");
        };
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

    // ------------------------------------------------------------------ custom widgets (Widgets creator / "convert")
    //
    // A custom widget is a view of a base type (Button, LinearLayout, ...) whose class is "convert" (a library class
    // in Java) with "inject" XML attributes. In Flutter:
    //  - the XML attributes that the designer has properties for (text, textSize, background, padding, ...) are applied;
    //  - a known Android class (FrameLayout, MaterialCardView, NestedScrollView, ToggleButton, Space, ...) becomes the
    //    equivalent widget;
    //  - a Widget class of the Dart files (Dart manager) with the same name is used directly: its constructor gets the
    //    children / text / click handler of the view; "flutter:<parameter>" attributes are passed to it as Dart code,
    //    "flutter:widget" picks a class (also of a pub.dev package, "flutter:import" imports its library).

    /** Internal view type: android.widget.Space */
    static final int SPACE = 1000;

    private final Set<ViewBean> normalized = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final Set<ViewBean> dartClicks = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final Set<String> customImports = new LinkedHashSet<>();
    private Map<String, DartWidget> dartWidgets;

    /** A Widget class of the project's Dart files and the named parameters of its constructor. */
    static final class DartWidget {
        final String name;
        /** parameter name → declared type ("" if unknown) */
        final Map<String, String> params = new LinkedHashMap<>();
        final Set<String> required = new HashSet<>();
        /** the constructor has required positional parameters: it can't be created from the designer */
        boolean positional;

        DartWidget(String name) {
            this.name = name;
        }
    }

    /** XML attributes of an "inject" text: {@code android:text="Hi" app:x="1"} → {android:text=Hi, app:x=1}. */
    static Map<String, String> parseInject(String inject) {
        Map<String, String> out = new LinkedHashMap<>();
        if (inject == null || inject.isEmpty()) return out;
        Matcher m = Pattern.compile("([\\w.]+:)?([\\w.]+)\\s*=\\s*(\"([^\"]*)\"|'([^']*)')").matcher(inject);
        while (m.find()) {
            String prefix = m.group(1) == null ? "" : m.group(1);
            String value = m.group(4) != null ? m.group(4) : m.group(5);
            out.put(prefix + m.group(2), xmlUnescape(value));
        }
        return out;
    }

    private static String xmlUnescape(String s) {
        return s.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** "16dp", "12sp", "4px", "8" → 16 / 12 / 4 / 8; null if it isn't a size */
    static Integer dimension(String value) {
        if (value == null) return null;
        Matcher m = Pattern.compile("\\s*(-?\\d+(?:\\.\\d+)?)\\s*(dp|dip|sp|px|pt)?\\s*").matcher(value);
        if (!m.matches()) return null;
        return (int) Math.round(Double.parseDouble(m.group(1)));
    }

    /** "#RGB", "#ARGB", "#RRGGBB", "#AARRGGBB", "@android:color/white", "white" → ARGB; null if unknown */
    static Integer xmlColor(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.startsWith("#")) {
            String hex = v.substring(1);
            if (!hex.matches("[0-9a-fA-F]+")) return null;
            if (hex.length() == 3 || hex.length() == 4) {
                StringBuilder sb = new StringBuilder();
                for (char c : hex.toCharArray()) sb.append(c).append(c);
                hex = sb.toString();
            }
            if (hex.length() == 6) hex = "FF" + hex;
            if (hex.length() != 8) return null;
            return (int) Long.parseLong(hex, 16);
        }
        String name = v.replaceFirst("^@(android:)?color/", "").toLowerCase(Locale.ROOT);
        return switch (name) {
            case "white" -> 0xFFFFFFFF;
            case "black" -> 0xFF000000;
            case "transparent" -> 0x00000000;
            case "red", "holo_red_dark" -> 0xFFF44336;
            case "green", "holo_green_dark" -> 0xFF4CAF50;
            case "blue", "holo_blue_dark" -> 0xFF2196F3;
            case "darker_gray", "gray", "grey" -> 0xFFAAAAAA;
            default -> null;
        };
    }

    /** "center_horizontal|bottom" → Gravity bits */
    static int xmlGravity(String value) {
        int g = 0;
        for (String part : value.toLowerCase(Locale.ROOT).split("\\|")) {
            switch (part.trim()) {
                case "left", "start" -> g |= 0x03;
                case "right", "end" -> g |= 0x05;
                case "center_horizontal" -> g |= 0x01;
                case "top" -> g |= 0x30;
                case "bottom" -> g |= 0x50;
                case "center_vertical" -> g |= 0x10;
                case "center" -> g |= 0x11;
                default -> {
                }
            }
        }
        return g;
    }

    /** View type of a known Android class (simple name), or -1 */
    static int convertType(String className) {
        if (className == null) return -1;
        String c = className.trim();
        c = c.substring(c.lastIndexOf('.') + 1);
        return switch (c) {
            case "LinearLayout", "TableLayout", "TableRow", "GridLayout", "LinearLayoutCompat" -> LINEAR;
            case "RelativeLayout", "FrameLayout", "CoordinatorLayout", "ConstraintLayout", "MotionLayout" -> RELATIVE;
            case "HorizontalScrollView" -> HSCROLL;
            case "ScrollView", "NestedScrollView" -> VSCROLL;
            case "Space" -> SPACE;
            case "Button", "AppCompatButton" -> BUTTON;
            case "MaterialButton" -> MATERIALBUTTON;
            case "ImageButton", "AppCompatImageButton", "ImageView", "AppCompatImageView", "ShapeableImageView" -> IMAGEVIEW;
            case "CircleImageView" -> CIRCLEIMAGE;
            case "ToggleButton", "CompoundButton", "Switch", "SwitchCompat", "SwitchMaterial", "MaterialSwitch" -> SWITCH;
            case "TextView", "AppCompatTextView", "MaterialTextView" -> TEXTVIEW;
            case "EditText", "TextInputEditText", "AppCompatEditText" -> EDITTEXT;
            case "AutoCompleteTextView", "MaterialAutoCompleteTextView", "AppCompatAutoCompleteTextView" -> AUTOCOMPLETE;
            case "MultiAutoCompleteTextView" -> MULTIAUTOCOMPLETE;
            case "TextInputLayout" -> TEXTINPUTLAYOUT;
            case "VideoView" -> VIDEOVIEW;
            case "WebView" -> WEBVIEW;
            case "ProgressBar", "IndeterminateProgressBar", "CircularProgressIndicator", "LinearProgressIndicator" -> PROGRESSBAR;
            case "SeekBar", "AppCompatSeekBar", "Slider", "VerticalSeekBar" -> SEEKBAR;
            case "RatingBar", "AppCompatRatingBar" -> RATINGBAR;
            case "CheckBox", "AppCompatCheckBox", "MaterialCheckBox" -> CHECKBOX;
            case "RadioButton", "AppCompatRadioButton", "MaterialRadioButton" -> RADIOBUTTON;
            case "RadioGroup" -> RADIOGROUP;
            case "Spinner", "AppCompatSpinner" -> SPINNER;
            case "ListView", "ExpandableListView" -> LISTVIEW;
            case "GridView" -> GRIDVIEW;
            case "RecyclerView" -> RECYCLERVIEW;
            case "ViewPager", "ViewPager2" -> VIEWPAGER;
            case "TabLayout" -> TABLAYOUT;
            case "BottomNavigationView" -> BOTTOMNAV;
            case "CardView", "MaterialCardView" -> CARDVIEW;
            case "SwipeRefreshLayout" -> SWIPEREFRESH;
            case "FloatingActionButton", "ExtendedFloatingActionButton" -> FAB;
            case "CalendarView" -> CALENDAR;
            case "SearchView" -> SEARCHVIEW;
            default -> -1;
        };
    }

    private static boolean isContainer(int type) {
        return switch (type) {
            case LINEAR, RELATIVE, HSCROLL, VSCROLL, CARDVIEW, SWIPEREFRESH, TEXTINPUTLAYOUT, RADIOGROUP, COLLAPSINGTOOLBAR -> true;
            default -> false;
        };
    }

    /** Sketchware Arena (web projects): applies "convert" / "inject" of a view exactly like for Flutter. */
    public void applyConvertAndInject(ViewBean v) {
        normalize(v);
    }

    /** Applies the class ("convert") and the XML attributes ("inject") of a view once (custom widgets). */
    private void normalize(ViewBean v) {
        if (v == null || !normalized.add(v)) return;
        String cls = v.convert == null ? "" : v.convert.trim();
        Map<String, String> attrs = parseInject(v.inject);
        if (cls.isEmpty() && attrs.isEmpty()) return;
        if (v.layout == null) v.layout = new LayoutBean();
        if (v.text == null) v.text = new TextBean();
        LayoutBean l = v.layout;
        TextBean t = v.text;

        String simple = cls.substring(cls.lastIndexOf('.') + 1);
        int target = attrs.containsKey("flutter:widget") || dartWidget(simple) != null ? -1 : convertType(cls);
        if (target != -1 && target != v.type && isContainer(target) == isContainer(v.type)) v.type = target;
        if (v.type == PROGRESSBAR) {
            if (simple.equals("LinearProgressIndicator")) v.progressStyle = "?android:progressBarStyleHorizontal";
            if (simple.equals("CircularProgressIndicator") || simple.equals("IndeterminateProgressBar")) {
                v.progressStyle = "?android:progressBarStyle";
            }
        }

        for (Map.Entry<String, String> e : attrs.entrySet()) {
            String key = e.getKey();
            String value = e.getValue().trim();
            String name = key.substring(key.indexOf(':') + 1);
            if (key.startsWith("tools:") || key.startsWith("flutter:") || key.startsWith("xmlns")) continue;
            Integer dim = dimension(value);
            switch (name) {
                case "text" -> {
                    if (!value.startsWith("@")) t.text = e.getValue();
                }
                case "hint" -> {
                    if (!value.startsWith("@")) t.hint = e.getValue();
                }
                case "textSize" -> {
                    if (dim != null) t.textSize = dim;
                }
                case "textColor" -> {
                    Integer c = xmlColor(value);
                    if (c != null) t.textColor = c;
                }
                case "textColorHint" -> {
                    Integer c = xmlColor(value);
                    if (c != null) t.hintColor = c;
                }
                case "textStyle" -> {
                    String s = value.toLowerCase(Locale.ROOT);
                    t.textType = (s.contains("bold") ? 1 : 0) | (s.contains("italic") ? 2 : 0);
                }
                case "textAllCaps" -> {
                    if ("true".equals(value) && t.text != null) t.text = t.text.toUpperCase(Locale.ROOT);
                }
                case "maxLines", "lines" -> {
                    if (dim != null) t.line = dim;
                }
                case "singleLine" -> t.singleLine = "true".equals(value) ? 1 : 0;
                case "background", "backgroundTint", "cardBackgroundColor" -> {
                    Integer c = xmlColor(value);
                    if (c != null) l.backgroundColor = c;
                    else if (value.startsWith("@drawable/") || value.startsWith("@mipmap/")) {
                        l.backgroundResource = value.substring(value.indexOf('/') + 1);
                    }
                }
                case "src", "srcCompat" -> {
                    if ((value.startsWith("@drawable/") || value.startsWith("@mipmap/")) && v.image != null) {
                        v.image.resName = value.substring(value.indexOf('/') + 1);
                    }
                }
                case "scaleType" -> {
                    if (v.image != null) v.image.scaleType = value.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
                }
                case "alpha" -> {
                    try {
                        v.alpha = Float.parseFloat(value);
                    } catch (NumberFormatException ignored) {
                    }
                }
                case "scaleX", "scaleY", "translationX", "translationY" -> {
                    try {
                        float f = Float.parseFloat(value.replaceAll("[a-z]+$", ""));
                        switch (name) {
                            case "scaleX" -> v.scaleX = f;
                            case "scaleY" -> v.scaleY = f;
                            case "translationX" -> v.translationX = f;
                            default -> v.translationY = f;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                case "enabled" -> v.enabled = "false".equals(value) ? 0 : 1;
                case "checked" -> v.checked = "true".equals(value) ? 1 : 0;
                case "max", "valueTo" -> {
                    if (dim != null) v.max = dim;
                }
                case "progress", "value" -> {
                    if (dim != null) v.progress = dim;
                }
                case "orientation" -> l.orientation = "horizontal".equals(value)
                        ? LayoutBean.ORIENTATION_HORIZONTAL : LayoutBean.ORIENTATION_VERTICAL;
                case "gravity" -> l.gravity = xmlGravity(value);
                case "layout_gravity" -> l.layoutGravity = xmlGravity(value);
                case "layout_weight" -> {
                    if (dim != null) l.weight = dim;
                }
                case "layout_width", "layout_height" -> {
                    Integer size = "match_parent".equals(value) || "fill_parent".equals(value) ? Integer.valueOf(MATCH)
                            : "wrap_content".equals(value) ? Integer.valueOf(WRAP) : dim;
                    if (size != null) {
                        if (name.equals("layout_width")) l.width = size;
                        else l.height = size;
                    }
                }
                case "padding" -> {
                    if (dim != null) l.paddingLeft = l.paddingTop = l.paddingRight = l.paddingBottom = dim;
                }
                case "paddingHorizontal" -> {
                    if (dim != null) l.paddingLeft = l.paddingRight = dim;
                }
                case "paddingVertical" -> {
                    if (dim != null) l.paddingTop = l.paddingBottom = dim;
                }
                case "paddingLeft", "paddingStart" -> {
                    if (dim != null) l.paddingLeft = dim;
                }
                case "paddingRight", "paddingEnd" -> {
                    if (dim != null) l.paddingRight = dim;
                }
                case "paddingTop" -> {
                    if (dim != null) l.paddingTop = dim;
                }
                case "paddingBottom" -> {
                    if (dim != null) l.paddingBottom = dim;
                }
                case "layout_margin" -> {
                    if (dim != null) l.marginLeft = l.marginTop = l.marginRight = l.marginBottom = dim;
                }
                case "layout_marginHorizontal" -> {
                    if (dim != null) l.marginLeft = l.marginRight = dim;
                }
                case "layout_marginVertical" -> {
                    if (dim != null) l.marginTop = l.marginBottom = dim;
                }
                case "layout_marginLeft", "layout_marginStart" -> {
                    if (dim != null) l.marginLeft = dim;
                }
                case "layout_marginRight", "layout_marginEnd" -> {
                    if (dim != null) l.marginRight = dim;
                }
                case "layout_marginTop" -> {
                    if (dim != null) l.marginTop = dim;
                }
                case "layout_marginBottom" -> {
                    if (dim != null) l.marginBottom = dim;
                }
                default -> {
                    /* RelativeLayout rules of the child (layout_centerInParent, ...) */
                    if (name.startsWith("layout_") && ("true".equals(value) || "false".equals(value))) {
                        if (v.parentAttributes == null) v.parentAttributes = new HashMap<>();
                        v.parentAttributes.put("android:" + name, value);
                    }
                }
            }
        }
    }

    /** Widget classes of the Dart files of the project (Dart manager), parsed once. */
    private DartWidget dartWidget(String name) {
        if (dartWidgets == null) {
            dartWidgets = new HashMap<>();
            for (String code : project.dartSources.values()) parseDartWidgets(code, dartWidgets);
        }
        return name == null || name.isEmpty() ? null : dartWidgets.get(name);
    }

    /** Finds {@code class X extends ...Widget} and the named parameters of its unnamed constructor. */
    static void parseDartWidgets(String code, Map<String, DartWidget> out) {
        String src = code.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", "");
        Matcher m = Pattern.compile("\\bclass\\s+([A-Z]\\w*)\\s*(?:<[^>\\{]*>)?\\s+extends\\s+(\\w+)").matcher(src);
        while (m.find()) {
            String name = m.group(1);
            String parent = m.group(2);
            if (!parent.endsWith("Widget") && !parent.equals("StatelessWidget") && !parent.equals("StatefulWidget")) continue;
            int open = src.indexOf('{', m.end());
            if (open < 0) continue;
            int close = matching(src, open, '{', '}');
            if (close < 0) continue;
            String body = src.substring(open + 1, close);
            DartWidget w = new DartWidget(name);
            Matcher ctor = Pattern.compile("(?:^|[\\s;\\}])(?:const\\s+)?" + name + "\\s*\\(").matcher(body);
            if (ctor.find()) {
                int po = body.indexOf('(', ctor.start() + (ctor.group().startsWith(name) ? 0 : 1));
                int pc = matching(body, po, '(', ')');
                if (pc < 0) continue;
                String params = body.substring(po + 1, pc);
                int brace = params.indexOf('{');
                String positional = brace >= 0 ? params.substring(0, brace) : params;
                String named = brace >= 0 ? params.substring(brace + 1, Math.max(brace + 1, params.lastIndexOf('}'))) : "";
                if (brace < 0 && positional.contains("[")) {
                    /* optional positional parameters: nothing is required */
                    positional = positional.substring(0, positional.indexOf('['));
                }
                if (!positional.trim().isEmpty() && !positional.trim().equals(",")) w.positional = true;
                for (String item : splitTopLevel(named)) {
                    String p = item.trim();
                    if (p.isEmpty()) continue;
                    boolean required = p.startsWith("required ");
                    if (required) p = p.substring(9).trim();
                    int eq = p.indexOf('=');
                    if (eq >= 0) p = p.substring(0, eq).trim();
                    Matcher id = Pattern.compile("(\\w+)\\s*$").matcher(p);
                    if (!id.find()) continue;
                    String pName = id.group(1);
                    String before = p.substring(0, id.start()).trim();
                    String type;
                    if (before.endsWith("this.") || before.endsWith("super.")) {
                        if (before.endsWith("super.")) {
                            if (pName.equals("key")) continue;
                            type = "";
                        } else {
                            Matcher field = Pattern.compile("(?:final|late|var)?\\s*([\\w<>?,. ()]+?)\\s+" + pName + "\\s*[;=]")
                                    .matcher(body);
                            type = field.find() ? field.group(1).replaceFirst("^(final|late)\\s+", "").trim() : "";
                        }
                    } else {
                        type = before;
                    }
                    if (pName.equals("key")) continue;
                    w.params.put(pName, type);
                    if (required) w.required.add(pName);
                }
            }
            out.put(name, w);
        }
    }

    private static int matching(String s, int open, char o, char c) {
        if (open < 0) return -1;
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == o) depth++;
            else if (ch == c && --depth == 0) return i;
        }
        return -1;
    }

    /** "a, b<c, d>, e(f, g)" → [a, b<c, d>, e(f, g)] */
    private static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '(' || ch == '<' || ch == '[' || ch == '{') depth++;
            else if (ch == ')' || ch == '>' || ch == ']' || ch == '}') depth--;
            else if (ch == ',' && depth == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    /**
     * A view whose class is a Widget of the Dart files ("convert" / "flutter:widget"): the Dart widget with the
     * children, text and click handler of the view; null if the view isn't one (or a required parameter can't be filled).
     */
    private String dartCustomWidget(ViewBean v, Ctx ctx, boolean wB, boolean hB, boolean wFill, boolean hFill) {
        Map<String, String> attrs = parseInject(v.inject);
        String cls = v.convert == null ? "" : v.convert.trim();
        String explicit = attrs.get("flutter:widget");
        String name = explicit != null && !explicit.trim().isEmpty() ? explicit.trim() : cls.substring(cls.lastIndexOf('.') + 1);
        if (name.isEmpty() || !name.matches("[A-Za-z_]\\w*(\\.\\w+)?")) return null;
        DartWidget w = dartWidget(name);
        if (w == null && explicit == null) return null;
        if (w != null && w.positional) return null;

        Map<String, String> args = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : attrs.entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("flutter:")) continue;
            String param = key.substring(8);
            if (param.equals("widget") || param.equals("import")) continue;
            if (param.matches("[A-Za-z_]\\w*")) args.put(param, e.getValue());
        }
        String importLib = attrs.get("flutter:import");
        if (importLib != null && importLib.trim().matches("(package:|dart:)?[\\w./-]+\\.dart|dart:\\w+")) {
            customImports.add(importLib.trim());
        }

        if (w != null) {
            List<ViewBean> kids = children.getOrDefault(v.id, Collections.emptyList());
            TextBean t = v.text == null ? new TextBean() : v.text;
            LayoutBean l = v.layout == null ? new LayoutBean() : v.layout;
            boolean vertical = l.orientation != LayoutBean.ORIENTATION_HORIZONTAL;
            String text = t.text != null && !t.text.isEmpty() ? t.text : t.hint;
            for (Map.Entry<String, String> p : w.params.entrySet()) {
                String param = p.getKey();
                String type = p.getValue();
                boolean required = w.required.contains(param);
                if (args.containsKey(param)) continue;
                String value = null;
                switch (param) {
                    case "children" -> {
                        if (!kids.isEmpty() || required) {
                            List<String> items = new ArrayList<>();
                            Ctx c = ctx.child(vertical ? 1 : 2, wB, hB);
                            for (ViewBean kid : kids) items.add(view(kid, c));
                            value = list(items);
                        }
                    }
                    case "child", "body", "content" -> {
                        if (!kids.isEmpty()) {
                            Ctx c = ctx.child(vertical ? 1 : 2, wB, hB);
                            value = kids.size() == 1 ? view(kids.get(0), c) : flex(vertical, kids, l.gravity, c, vertical ? hFill : wFill);
                        } else if (required) {
                            value = "const SizedBox.shrink()";
                        }
                    }
                    case "text", "label", "title", "data", "caption", "message", "name", "hint" -> {
                        if ((text != null && !text.isEmpty()) || required) {
                            String s = str(text == null ? "" : text);
                            value = type.contains("Widget") ? "Text(" + s + ")" : s;
                        }
                    }
                    case "onPressed", "onTap", "onClick", "onPress" -> {
                        boolean click = !ctx.item && screen != null && hasClick(v.id);
                        if (click) {
                            value = clickHandler(v.id, true);
                            dartClicks.add(v);
                        } else if (required) {
                            value = "() {}";
                        }
                    }
                    case "color", "backgroundColor" -> {
                        if (type.contains("Color") && l.backgroundColor != 0 && isSet(l.backgroundColor)) value = color(l.backgroundColor);
                    }
                    case "textColor", "foregroundColor" -> {
                        if (type.contains("Color") && t.textColor != 0) value = color(t.textColor);
                    }
                    case "enabled" -> {
                        if (type.contains("bool") && v.enabled == 0) value = "false";
                    }
                    case "value", "checked", "selected" -> {
                        if (type.contains("bool") && (v.checked != 0 || required)) value = v.checked != 0 ? "true" : "false";
                    }
                    default -> {
                    }
                }
                if (value == null && required) return null;
                if (value != null) args.put(param, value);
            }
        }
        List<String> list = new ArrayList<>();
        for (Map.Entry<String, String> e : args.entrySet()) list.add(e.getKey() + ": " + e.getValue());
        return call(name, list.toArray(new String[0]));
    }

    /** Custom widgets: every view with a class / XML attributes is replaced by a normalized copy (the project isn't changed). */
    private void prepareCustomWidgets() {
        for (Screen s : project.screens) {
            s.views = normalizedCopy(s.views);
            if (s.drawerViews != null) s.drawerViews = normalizedCopy(s.drawerViews);
        }
        for (Map.Entry<String, List<ViewBean>> e : project.customViews.entrySet()) e.setValue(normalizedCopy(e.getValue()));
    }

    private List<ViewBean> normalizedCopy(List<ViewBean> views) {
        if (views == null) return null;
        boolean any = false;
        for (ViewBean v : views) {
            if (v != null && !normalized.contains(v) && (notEmpty(v.convert) || notEmpty(v.inject))) any = true;
        }
        if (!any) return views;
        List<ViewBean> out = new ArrayList<>(views.size());
        for (ViewBean v : views) {
            if (v != null && !normalized.contains(v) && (notEmpty(v.convert) || notEmpty(v.inject))) {
                ViewBean copy = v.clone();
                normalize(copy);
                out.add(copy);
            } else {
                out.add(v);
            }
        }
        return out;
    }

    private static boolean notEmpty(String s) {
        return s != null && !s.trim().isEmpty();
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
        boolean tap = screen != null && !ctx.item && hasClick(v.id) && !isClickable(v) && !dartClicks.contains(v);
        String longPress = isButton(v) ? null : longPressHandler(v, ctx);
        if (tap || longPress != null) {
            w = call("InkWell",
                    tap ? "onTap: " + clickHandler(v.id, true) : null,
                    longPress != null ? "onLongPress: " + longPress : null,
                    "child: " + w);
        }
        if (!ctx.item && screenScope != null && screenScope.has("OnTouch", v.id)) {
            /* "When view touched" block */
            w = call("Listener", "onPointerDown: (_) => " + ident(v.id) + "OnTouch?.call()", "child: " + w);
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
                 MAPVIEW, YOUTUBE, PATTERNLOCK, CODEVIEW -> true;
            case PROGRESSBAR -> isHorizontalProgress(v);
            default -> false;
        };
    }

    private static boolean needsHeight(ViewBean v) {
        return switch (v.type) {
            case WEBVIEW, VIEWPAGER, VIDEOVIEW, MAPVIEW, YOUTUBE, PATTERNLOCK -> true;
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

        if (notEmpty(v.convert) || notEmpty(v.inject)) {
            String dart = dartCustomWidget(v, ctx, wB, hB, wFill, hFill);
            if (dart != null) return dart;
        }
        switch (v.type) {
            case SPACE -> {
                return "const SizedBox.shrink()";
            }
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
            case SIGNINBUTTON -> {
                return signInButtonWidget(v, ctx);
            }
            case MAPVIEW -> {
                return mapWidget(v, ctx);
            }
            case LOTTIE -> {
                return lottieWidget(v, ctx);
            }
            case YOUTUBE -> {
                return youtubeWidget(v, ctx);
            }
            case PATTERNLOCK -> {
                return patternWidget(v, ctx);
            }
            case WAVESIDEBAR -> {
                return sideBarWidget(v, ctx);
            }
            case CODEVIEW -> {
                return codeViewWidget(v, ctx);
            }
            case BUTTON, MATERIALBUTTON -> {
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
                String kind = v.type == MATERIALBUTTON ? "FilledButton" : "ElevatedButton";
                String label = t.text;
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
                if (ctx.item) {
                    useHelper("itemWebView");
                    return "const SketchWebView()";
                }
                usesWebView = true;
                boolean state = dyn(ctx, "webState", v.id);
                /* onPageStarted / onPageFinished events, the URL and history of the blocks */
                String started = viewEventCall(v, "onPageStarted", "pageUrl");
                String finished = viewEventCall(v, "onPageFinished", "pageUrl");
                List<String> delegate = new ArrayList<>();
                if (state) delegate.add("onUrlChange: (change) => " + id + "Changed(change.url)");
                if (dyn(ctx, "webProgress", v.id)) delegate.add("onProgress: (loadProgress) => " + id + "Progress = loadProgress");
                if (started != null) delegate.add("onPageStarted: (pageUrl) {\n  if (mounted) " + started + "\n}");
                if (state && finished == null) delegate.add("onPageFinished: " + id + "Changed");
                else if (finished != null) {
                    delegate.add("onPageFinished: (pageUrl) {\n" + (state ? "  " + id + "Changed(pageUrl);\n" : "")
                            + "  if (mounted) " + finished + "\n}");
                }
                field(id, "late final WebViewController " + id + " = WebViewController()\n"
                        + "    ..setJavaScriptMode(JavaScriptMode.unrestricted)\n"
                        + (delegate.isEmpty() ? "" : "    ..setNavigationDelegate(" + indentRest(call("NavigationDelegate",
                        delegate.toArray(new String[0])), "    ") + ")\n")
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
                        "onChanged: " + enabledOr(v, ctx, spinnerChanged(v, id)));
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
                /* onDateChange (CalendarView) / onDateChanged (DatePicker): the month starts at 0 like in Android */
                String dateChanged = ctx.item ? null : viewEventCall(v, v.type == CALENDAR ? "onDateChange" : "onDateChanged",
                        "date.year, date.month - 1, date.day");
                if (dateChanged == null && !ctx.item) {
                    dateChanged = viewEventCall(v, v.type == CALENDAR ? "onDateChanged" : "onDateChange", "date.year, date.month - 1, date.day");
                }
                if (!ctx.item && dyn(ctx, "calendar", v.id)) {
                    /* calendarViewSetDate / SetMinDate / SetMaxDate blocks */
                    calendarFields(v);
                    String d = id + "Date", min = id + "Min", max = id + "Max";
                    return call("CalendarDatePicker",
                            "key: ValueKey(Object.hash(" + d + ", " + min + ", " + max + "))",
                            "initialDate: " + d + ".isBefore(" + min + ") ? " + min + " : " + d + ".isAfter(" + max + ") ? " + max + " : " + d,
                            "firstDate: " + min,
                            "lastDate: " + max,
                            dateChanged == null ? "onDateChanged: (date) => setState(() => " + d + " = date)"
                                    : "onDateChanged: (date) {\n  setState(() => " + d + " = date);\n  " + dateChanged + "\n}");
                }
                return call("CalendarDatePicker",
                        "initialDate: DateTime.now()",
                        "firstDate: DateTime(1900)",
                        "lastDate: DateTime(2100)",
                        dateChanged == null ? "onDateChanged: (date) {}" : "onDateChanged: (date) => " + dateChanged.substring(0, dateChanged.length() - 1));
            }
            case TIMEPICKER -> {
                if (ctx.item) {
                    return call("OutlinedButton.icon",
                            "icon: const Icon(Icons.access_time)",
                            "label: const Text('Pick a time')",
                            "onPressed: () => showTimePicker(context: context, initialTime: TimeOfDay.now())");
                }
                /* the time is kept in the state; onTimeChanged when a time is picked */
                String time = timePickerField(v);
                String changed = viewEventCall(v, "onTimeChanged", "picked.hour, picked.minute");
                boolean h24 = dyn(ctx, "time24", v.id);
                return call("OutlinedButton.icon",
                        "icon: const Icon(Icons.access_time)",
                        h24 ? "label: Text(MaterialLocalizations.of(context).formatTimeOfDay(" + time + ", alwaysUse24HourFormat: " + id + "Time24))"
                                : "label: Text(" + time + ".format(context))",
                        "onPressed: () async {\n"
                                + "  final picked = await showTimePicker(context: context, initialTime: " + time
                                + (h24 ? ",\n      builder: (timeContext, timeChild) => MediaQuery(\n"
                                + "          data: MediaQuery.of(timeContext).copyWith(alwaysUse24HourFormat: " + id + "Time24),\n"
                                + "          child: timeChild!)" : "") + ");\n"
                                + "  if (picked == null || !mounted) return;\n"
                                + "  setState(() => " + time + " = picked);\n"
                                + (changed == null ? "" : "  " + changed + "\n")
                                + "}");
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
                                isWired(v.id, "onRatingChanged")
                                        ? "onPressed: () {\n  setState(() => " + id + " = i + 1.0);\n  "
                                        + eventMethodName(v.id, "RatingChanged") + "(" + id + ");\n}"
                                        : "onPressed: () => setState(() => " + id + " = i + 1.0)") + ")");
            }
            case TABLAYOUT -> {
                String selected = ctx.item ? null : viewEventCall(v, "onTabSelected", "index");
                String unselected = ctx.item ? null : viewEventCall(v, "onTabUnselected", "previous");
                String reselected = ctx.item ? null : viewEventCall(v, "onTabReselected", "index");
                String pagerLink = ctx.item || !dyn(ctx, "tabPager", v.id) ? null : linkedPagers.get(v.id);
                String onTap = null;
                if (selected != null || unselected != null || reselected != null || pagerLink != null) {
                    /* onTabSelected / onTabUnselected / onTabReselected: the selected tab is kept in the state */
                    /* with setupWithViewPager the selected tab is the page of the ViewPager */
                    String current = pagerLink != null ? pagerLink + "Page" : id + "Tab";
                    if (pagerLink == null) field(id + "Tab", "int " + id + "Tab = 0;");
                    onTap = "onTap: (index) {\n"
                            + "  final previous = " + current + ";\n"
                            + "  if (index == previous) {\n"
                            + (reselected == null ? "    return;\n" : "    " + reselected + "\n    return;\n")
                            + "  }\n"
                            + (pagerLink == null ? "  " + id + "Tab = index;\n" : "")
                            + (pagerLink == null ? "" : "  " + pagerLink + "Pager.animateToPage(index, duration: const Duration(milliseconds: 300), curve: Curves.easeOut);\n")
                            + (unselected == null ? "" : "  " + unselected + "\n")
                            + (selected == null ? "" : "  " + selected + "\n")
                            + "}";
                }
                boolean dynTabs = !ctx.item && dyn(ctx, "tabs", v.id);
                /* setupWithViewPager with a FragmentAdapter: a tab per page, its title from onTabAdded */
                boolean adapterTabs = !dynTabs && pagerLink != null && pagerAdapters.containsKey(pagerLink);
                /* setupWithViewPager with a ViewPager of a list (custom view): a tab per item, its title from onTabLayoutNewTabAdded */
                boolean titleTabs = !dynTabs && !adapterTabs && pagerLink != null && activityEvents.containsKey("onTabLayoutNewTabAdded");
                if (titleTabs) field(pagerLink + "Data", "List<dynamic> " + pagerLink + "Data = [];");
                List<String> bar = new ArrayList<>();
                bar.add(dynTabs ? "tabs: [for (final tabTitle in " + id + "Tabs) Tab(text: tabTitle)]"
                        : adapterTabs ? "tabs: [for (var tabPosition = 0; tabPosition < " + pagerLink + "Fragments; tabPosition++) Tab(text: "
                        + fragmentTitle(pagerLink, "tabPosition") + ")]"
                        : titleTabs ? "tabs: [for (var tabPosition = 0; tabPosition < " + pagerLink + "Data.length; tabPosition++) "
                        + "Tab(text: onTabLayoutNewTabAdded(tabPosition))]"
                        : "tabs: const [Tab(text: 'Tab 1'), Tab(text: 'Tab 2'), Tab(text: 'Tab 3')]");
                if (!ctx.item) {
                    /* setTabTextColors / setSelectedTabIndicatorColor / setSelectedTabIndicatorHeight / setTabRippleColor */
                    if (dyn(ctx, "tabSelectedColor", v.id)) bar.add("labelColor: " + id + "TabSelectedColor");
                    if (dyn(ctx, "tabTextColor", v.id)) bar.add("unselectedLabelColor: " + id + "TabTextColor");
                    if (dyn(ctx, "tabIndicatorColor", v.id)) bar.add("indicatorColor: " + id + "TabIndicatorColor");
                    if (dyn(ctx, "tabIndicatorHeight", v.id)) bar.add("indicatorWeight: " + id + "TabIndicatorHeight ?? 2.0");
                    if (dyn(ctx, "tabRipple", v.id)) {
                        bar.add("overlayColor: " + id + "TabRipple == null ? null : WidgetStatePropertyAll(" + id + "TabRipple)");
                    }
                }
                bar.add(onTap);
                String length = dynTabs ? id + "Tabs.length" : adapterTabs ? pagerLink + "Fragments" : titleTabs ? pagerLink + "Data.length" : "3";
                String key = dynTabs || pagerLink != null ? "key: ValueKey(Object.hash(" + length + ", "
                        + (pagerLink != null ? pagerLink + "Page" : "0") + "))" : null;
                String initial = pagerLink != null ? "initialIndex: " + length + " == 0 ? 0 : " + pagerLink + "Page.clamp(0, " + length + " - 1)" : null;
                String tabs = call("DefaultTabController", key, "length: " + length, initial,
                        "child: " + call("TabBar", bar.toArray(new String[0])));
                if (adapterTabs) return pagerLink + "Fragments == 0 ? const SizedBox.shrink() : " + tabs;
                if (titleTabs) return pagerLink + "Data.isEmpty ? const SizedBox.shrink() : " + tabs;
                return dynTabs ? id + "Tabs.isEmpty ? const SizedBox.shrink() : " + tabs : tabs;
            }
            case VIEWPAGER -> {
                boolean custom = v.customView != null && project.customViews.containsKey(v.customView);
                if (custom || dyn(ctx, "pager", v.id) || dyn(ctx, "data", v.id)
                        || (!ctx.item && pagerAdapters.containsKey(ident(v.id)))) return listView(v, ctx);
                String pageSelected = ctx.item ? null : viewEventCall(v, "onPageSelected", "const [], page");
                String pages = call("PageView",
                        pageSelected == null ? null : "onPageChanged: (page) => " + pageSelected.substring(0, pageSelected.length() - 1),
                        "children: const [Center(child: Text('Page 1')), Center(child: Text('Page 2')), Center(child: Text('Page 3'))]");
                return ctx.item ? pages : pageScrollListener(v, pages);
            }
            case BOTTOMNAV -> {
                String selected = "0";
                String onSelected = "(index) {}";
                if (!ctx.item) {
                    field(id + "Index", "int " + id + "Index = 0;");
                    selected = id + "Index";
                    onSelected = "(index) => setState(() => " + id + "Index = index)";
                    String navSelected = viewEventCall(v, "onNavigationItemSelected",
                            dyn(ctx, "navItems", v.id) ? id + "Items[index].id" : "index");
                    if (navSelected != null) {
                        onSelected = "(index) {\n  setState(() => " + id + "Index = index);\n  " + navSelected + "\n}";
                    }
                }
                if (!ctx.item && dyn(ctx, "navItems", v.id)) {
                    /* the items added by blocks (a NavigationBar needs two of them) */
                    String items = id + "Items";
                    return items + ".length < 2\n    ? const SizedBox.shrink()\n    : " + indentRest(call("NavigationBar",
                            "selectedIndex: " + selected + ".clamp(0, " + items + ".length - 1)",
                            "onDestinationSelected: " + onSelected,
                            "destinations: [\n"
                                    + "  for (final navItem in " + items + ")\n"
                                    + "    NavigationDestination(\n"
                                    + "      icon: navItem.icon.isEmpty ? const Icon(Icons.circle_outlined) : Image.asset(navItem.icon, width: 24, height: 24),\n"
                                    + "      label: navItem.title,\n"
                                    + "    ),\n"
                                    + "]"), "      ");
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
                if (!ctx.item && dyn(ctx, "badge", v.id)) {
                    return call("Badge",
                            "label: Text(" + id + "Badge, style: TextStyle(color: " + id + "BadgeTextColor, fontSize: " + id + "BadgeTextSize))",
                            "backgroundColor: " + id + "BadgeBg");
                }
                return "Badge(label: Text(" + str(t.text == null || t.text.isEmpty() ? "1" : t.text) + "))";
            }
            case ADVIEW -> {
                if (ctx.item) {
                    useHelper("itemBanner");
                    String size = adSize(v.adSize);
                    return size.equals("AdSize.banner") ? "const SketchBannerAd()" : "const SketchBannerAd(size: " + size + ")";
                }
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
                /* black until a "VideoView set video" block (a ListView item has no controller) */
                if (ctx.item || !dyn(ctx, "video", v.id)) return "const ColoredBox(color: Colors.black)";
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

    /** onChanged of a Spinner: onItemSelected with the position, onNothingSelected without a value. */
    private String spinnerChanged(ViewBean v, String id) {
        String nothing = isWired(v.id, "onNothingSelected") ? eventMethodName(v.id, "NothingSelected") + "();" : null;
        String selected = isWired(v.id, "onItemSelected") ? eventMethodName(v.id, "ItemSelected") + "(" + id
                + (nothing == null ? "Items.indexOf(value ?? ''));" : "Items.indexOf(value));") : null;
        if (selected == null && nothing == null) return "(value) => setState(() => " + id + "Value = value)";
        return "(value) {\n  setState(() => " + id + "Value = value);\n"
                + (nothing == null ? "" : "  if (value == null) {\n    " + nothing + "\n    return;\n  }\n")
                + (selected == null ? "" : "  " + selected + "\n")
                + "}";
    }

    /** TimeOfDay of a TimePicker of the screen (the time picked, timepicker blocks), or null. */
    String timePickerField(ViewBean v) {
        if (logicScope.item || v.type != TIMEPICKER) return null;
        String name = ident(v.id) + "Time";
        field(name, "TimeOfDay " + name + " = TimeOfDay.now();");
        return name;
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
        String til = outlined ? ident(parent.id) : null;
        if (outlined) {
            if (!hint.isEmpty()) deco.add("labelText: " + hintExpr);
            boolean mode = dyn(ctx, "tilMode", parent.id), stroke = dyn(ctx, "tilStroke", parent.id), radii = dyn(ctx, "tilRadii", parent.id);
            if (mode || stroke || radii) {
                /* setBoxBackgroundMode / setBoxStrokeColor / setBoxCornerRadii of the TextInputLayout */
                String side = stroke ? "BorderSide(color: " + til + "BoxStroke ?? Colors.grey)" : "const BorderSide(color: Colors.grey)";
                String outline = "OutlineInputBorder(borderRadius: " + (radii ? til + "BoxRadii ?? const BorderRadius.all(Radius.circular(4))"
                        : "const BorderRadius.all(Radius.circular(4))") + ", borderSide: " + side + ")";
                String border = mode ? til + "BoxMode == 0 ? InputBorder.none : " + til + "BoxMode == 1 ? UnderlineInputBorder(borderSide: "
                        + side + ") : " + outline : outline;
                deco.add("border: " + border);
                deco.add("enabledBorder: " + border);
            } else {
                deco.add("border: const OutlineInputBorder()");
            }
            if (dyn(ctx, "tilFill", parent.id)) {
                deco.add("filled: " + til + "BoxFill != null");
                deco.add("fillColor: " + til + "BoxFill");
            }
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
            args.add("maxLength: " + (!ctx.item && dyn(ctx, "otpCount", v.id) ? id + "OtpCount" : "6"));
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
        if (dyn(ctx, "suggestions", v.id)) {
            /* EditText disable suggestions */
            args.add("enableSuggestions: " + id + "Suggestions");
            args.add("autocorrect: " + id + "Suggestions");
        }
        if (til != null && dyn(ctx, "tilCounter", parent.id) && v.type != OTP) {
            /* setCounterEnabled / setCounterMaxLength of the TextInputLayout: the counter only counts like in Android */
            String max = dyn(ctx, "tilMaxLength", parent.id) ? til + "CounterMaxLength > 0 ? " + til + "CounterMaxLength : TextField.noMaxLength"
                    : "TextField.noMaxLength";
            args.add("maxLength: " + til + "Counter ? (" + max + ") : null");
            imports.add("services");
            args.add("maxLengthEnforcement: MaxLengthEnforcement.none");
        }
        boolean otpListener = !ctx.item && v.type == OTP && dyn(ctx, "otpListener", v.id);
        List<String> changed = new ArrayList<>();
        if (!ctx.item) {
            for (String[] event : new String[][]{{"beforeTextChanged", ""}, {"onTextChanged", "value"},
                    {"onQueryTextChanged", "value"}, {"afterTextChanged", ""}}) {
                if (isWired(v.id, event[0])) changed.add(eventMethodName(v.id, eventSuffix(event[0])) + "(" + event[1] + ");");
            }
        }
        if (otpListener) {
            /* setOTPListener: called when all the fields are filled */
            String count = dyn(ctx, "otpCount", v.id) ? id + "OtpCount" : "6";
            changed.add("if (value.length == " + count + ") " + id + "OnOtp?.call(value);");
        }
        if (changed.size() == 1 && changed.get(0).equals(eventMethodName(v.id, "TextChanged") + "(value);")) {
            args.add("onChanged: " + eventMethodName(v.id, "TextChanged"));
        } else if (!changed.isEmpty()) {
            args.add("onChanged: (value) {\n  " + String.join("\n  ", changed) + "\n}");
        }
        if (!ctx.item && isWired(v.id, "onQueryTextSubmit")) {
            args.add("onSubmitted: " + eventMethodName(v.id, "QueryTextSubmit"));
        }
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
        if (!ctx.item && (v.type == AUTOCOMPLETE || v.type == MULTIAUTOCOMPLETE) && dyn(ctx, "autoData", v.id)) {
            return autocomplete(v, args, ctx);
        }
        return call("TextField", args.toArray(new String[0]));
    }

    /**
     * AutoCompleteTextView / MultiAutoCompleteTextView with suggestions (setListData): a RawAutocomplete around the
     * TextField. The multi one completes the value after the last comma.
     */
    private String autocomplete(ViewBean v, List<String> args, Ctx ctx) {
        String id = ident(v.id);
        boolean multi = v.type == MULTIAUTOCOMPLETE;
        String focus;
        if (dyn(ctx, "focus", v.id)) {
            focus = id + "Focus";
        } else {
            focus = id + "AutoFocus";
            if (!fields.containsKey(focus)) {
                field(focus, "final FocusNode " + focus + " = FocusNode();");
                disposals.add(focus + ".dispose();");
            }
        }
        if (multi) helpers.add("tokens");
        String threshold = dyn(ctx, "threshold", v.id) ? id + "Threshold" : "2";
        List<String> fieldArgs = new ArrayList<>();
        for (String a : args) {
            if (a.startsWith("focusNode:") || a.startsWith("controller:")) continue;
            fieldArgs.add(a);
        }
        fieldArgs.add(0, "focusNode: autoFocusNode");
        fieldArgs.add(0, "controller: autoController");
        String query = multi ? "sketchLastToken(autoValue.text)" : "autoValue.text";
        return call("RawAutocomplete<String>",
                "textEditingController: " + id,
                "focusNode: " + focus,
                multi ? "displayStringForOption: (autoOption) => sketchTokenJoin(" + id + ".text, autoOption)" : null,
                "optionsBuilder: (autoValue) {\n"
                        + "  final query = " + query + ".toLowerCase();\n"
                        + "  if (query.length < " + threshold + ") return const Iterable<String>.empty();\n"
                        + "  return " + id + "Options.where((autoOption) => autoOption.toLowerCase().contains(query));\n"
                        + "}",
                "fieldViewBuilder: (autoContext, autoController, autoFocusNode, autoSubmitted) => "
                        + call("TextField", fieldArgs.toArray(new String[0])),
                "optionsViewBuilder: (autoContext, autoSelected, autoOptions) => Align(\n"
                        + "  alignment: Alignment.topLeft,\n"
                        + "  child: Material(\n"
                        + "    elevation: 4,\n"
                        + "    child: ConstrainedBox(\n"
                        + "      constraints: const BoxConstraints(maxHeight: 200, maxWidth: 320),\n"
                        + "      child: ListView(\n"
                        + "        padding: EdgeInsets.zero,\n"
                        + "        shrinkWrap: true,\n"
                        + "        children: [\n"
                        + "          for (final autoOption in autoOptions)\n"
                        + "            ListTile(title: Text(autoOption), onTap: () => autoSelected(autoOption)),\n"
                        + "        ],\n"
                        + "      ),\n"
                        + "    ),\n"
                        + "  ),\n"
                        + ")");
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
        if (v.type == VIEWPAGER && !ctx.item && pagerAdapters.containsKey(id)) {
            /* setFragmentAdapter: a page (screen of onFragmentAdded) for each position of the adapter */
            String pageSelected = viewEventCall(v, "onPageSelected", "const [], page");
            String onPage = pageSelected == null ? "onPageChanged: (page) => setState(() => " + id + "Page = page)"
                    : "onPageChanged: (page) {\n  setState(() => " + id + "Page = page);\n  " + pageSelected + "\n}";
            return pageScrollListener(v, call("PageView.builder",
                    "controller: " + id + "Pager",
                    onPage,
                    "itemCount: " + id + "Fragments",
                    "itemBuilder: (context, index) => " + fragmentPage(id, "index")));
        }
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
            if (!ctx.item && (isWired(v.id, "onItemClicked") || isWired(v.id, "onItemLongClicked"))) {
                item = "(context, index) => InkWell(\n"
                        + (isWired(v.id, "onItemClicked") ? "  onTap: () => " + eventMethodName(v.id, "ItemClicked") + "(index),\n" : "")
                        + (isWired(v.id, "onItemLongClicked") ? "  onLongPress: () => " + eventMethodName(v.id, "ItemLongClicked") + "(index),\n" : "")
                        + "  child: " + method + "(context, index),\n)";
            }
        } else {
            boolean checked = !ctx.item && dyn(ctx, "checkedItems", v.id);
            String selected = checked ? "  selected: " + id + "CheckedItems.contains(index),\n" : "";
            boolean tap = !ctx.item && isWired(v.id, "onItemClicked");
            boolean longTap = !ctx.item && isWired(v.id, "onItemLongClicked");
            if (tap || longTap) {
                item = "(context, index) => ListTile(\n  title: Text('${" + data + "[index]}'),\n" + selected
                        + (tap ? "  onTap: () => " + eventMethodName(v.id, "ItemClicked") + "(index),\n" : "")
                        + (longTap ? "  onLongPress: () => " + eventMethodName(v.id, "ItemLongClicked") + "(index),\n" : "")
                        + ")";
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
            String pageSelected = viewEventCall(v, "onPageSelected", data + ", page");
            String onPage = pager ? (pageSelected == null ? "onPageChanged: (page) => setState(() => " + id + "Page = page)"
                    : "onPageChanged: (page) {\n  setState(() => " + id + "Page = page);\n  " + pageSelected + "\n}")
                    : pageSelected == null ? null : "onPageChanged: (page) => " + pageSelected.substring(0, pageSelected.length() - 1);
            return pageScrollListener(v, call("PageView.builder",
                    pager ? "controller: " + id + "Pager" : null,
                    onPage,
                    "itemCount: " + data + ".length",
                    "itemBuilder: " + item));
        }
        if (grid) {
            int columns = intAttr(v.inject, "numColumns", 2);
            String spacing = (dyn(ctx, "gridSpacingV", v.id) ? ", mainAxisSpacing: " + id + "SpacingV" : "")
                    + (dyn(ctx, "gridSpacingH", v.id) ? ", crossAxisSpacing: " + id + "SpacingH" : "");
            return listScrollListener(v, data, call("GridView.builder",
                    "shrinkWrap: true",
                    dyn(ctx, "scroll", v.id) ? "controller: " + ident(v.id) + "Scroll" : null,
                    "gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(crossAxisCount: "
                            + (dyn(ctx, "columns", v.id) ? id + "Columns" : String.valueOf(Math.max(1, columns))) + spacing + ")",
                    "itemCount: " + data + ".length",
                    "itemBuilder: " + item));
        }
        boolean horizontal = dyn(ctx, "horizontal", v.id);
        String list = listScrollListener(v, data, call("ListView.builder",
                "shrinkWrap: true",
                horizontal ? "scrollDirection: " + id + "Horizontal ? Axis.horizontal : Axis.vertical" : null,
                dyn(ctx, "scroll", v.id) ? "controller: " + ident(v.id) + "Scroll" : null,
                "itemCount: " + data + ".length",
                "itemBuilder: " + item));
        /* a horizontal list needs a height (setLayoutManager horizontal) */
        return horizontal ? call("SizedBox", "height: " + id + "Horizontal ? 120 : null", "child: " + list) : list;
    }

    /**
     * Scroll events of a ListView / GridView (onScrollChanged, onScrolled) or a RecyclerView (onRecyclerScrollChanged,
     * onRecyclerScrolled): a NotificationListener around the list. The scroll states are those of Android
     * (0 idle, 1 touch scroll / dragging, 2 fling / settling).
     */
    private String listScrollListener(ViewBean v, String data, String list) {
        boolean recycler = v.type == RECYCLERVIEW;
        String state = viewEventCall(v, recycler ? "onRecyclerScrollChanged" : "onScrollChanged", "%s");
        String scrolled;
        if (recycler) {
            scrolled = viewEventCall(v, "onRecyclerScrolled", "0, (scrollNotification.scrollDelta ?? 0).round()");
        } else {
            scrolled = viewEventCall(v, "onScrolled", "visibleItems.$1, visibleItems.$2, " + data + ".length");
            if (scrolled != null) {
                helpers.add("visibleItems");
                scrolled = "final visibleItems = sketchVisibleItems(scrollNotification.metrics, " + data + ".length);\n" + scrolled;
            }
        }
        return scrollListener(list, state, scrolled);
    }

    /** onPageScrolled / onPageChanged (scroll state) of a ViewPager: a NotificationListener around the PageView. */
    private String pageScrollListener(ViewBean v, String pages) {
        String state = viewEventCall(v, "onPageChanged", "%s");
        String scrolled = viewEventCall(v, "onPageScrolled",
                "pagePosition, pageOffset, (pageOffset * scrollNotification.metrics.viewportDimension).round()");
        if (scrolled != null) {
            scrolled = "if (scrollNotification.metrics.viewportDimension > 0) {\n"
                    + "  final page = scrollNotification.metrics.pixels / scrollNotification.metrics.viewportDimension;\n"
                    + "  final pagePosition = page.floor();\n"
                    + "  final pageOffset = page - pagePosition;\n"
                    + "  " + scrolled + "\n"
                    + "}";
        }
        return scrollListener(pages, state, scrolled);
    }

    /** NotificationListener: {@code state} (with %s = the Android scroll state) and the code run while it scrolls. */
    private static String scrollListener(String child, String state, String scrolled) {
        if (state == null && scrolled == null) return child;
        StringBuilder sb = new StringBuilder("(scrollNotification) {\n")
                .append("  if (scrollNotification.depth != 0) return false;\n");
        String sep = "  ";
        if (state != null) {
            sb.append("  if (scrollNotification is ScrollStartNotification) {\n")
                    .append("    ").append(state.replace("%s", "scrollNotification.dragDetails != null ? 1 : 2")).append('\n')
                    .append("  } else if (scrollNotification is ScrollEndNotification) {\n")
                    .append("    ").append(state.replace("%s", "0")).append('\n')
                    .append("  }");
            sep = " else ";
        }
        if (scrolled != null) {
            sb.append(sep).append("if (scrollNotification is ScrollUpdateNotification) {\n")
                    .append(indent(scrolled, "    ")).append('\n')
                    .append("  }");
        }
        sb.append("\n  return false;\n}");
        return call("NotificationListener<ScrollNotification>", "onNotification: " + sb, "child: " + child);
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
