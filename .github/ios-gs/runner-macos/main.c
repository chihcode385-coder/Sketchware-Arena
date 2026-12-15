/* Sketchware Pro: minimal Flutter macOS runner, no Xcode/SDK needed.
 * Built on Linux with clang + ld64.lld against .tbd stubs (.github/ios-gs/build_runner_macos.sh), universal
 * (arm64 + x86_64) with llvm-lipo; plain C on the Objective-C runtime. The app name comes from Info.plist. */
typedef void *id;
typedef void *SEL;
typedef void *Class;
typedef signed char BOOL;
typedef struct { double x, y, w, h; } NSRect;
struct objc_super { id receiver; Class super_class; };

extern id objc_getClass(const char *);
extern SEL sel_registerName(const char *);
extern void objc_msgSend(void);
extern void objc_msgSendSuper(void);
extern Class objc_allocateClassPair(Class, const char *, unsigned long);
extern void objc_registerClassPair(Class);
extern BOOL class_addMethod(Class, SEL, void *, const char *);
extern void *class_getInstanceMethod(Class, SEL);
extern void *objc_autoreleasePoolPush(void);

#define S(n) sel_registerName(n)
#define C(n) objc_getClass(n)
#define MSG0(r, o, s) ((r (*)(id, SEL))objc_msgSend)(o, S(s))
#define MSG1(r, o, s, a) ((r (*)(id, SEL, id))objc_msgSend)(o, S(s), a)
#define MSGL(r, o, s, a) ((r (*)(id, SEL, long))objc_msgSend)(o, S(s), a)
#define MSGB(r, o, s, a) ((r (*)(id, SEL, BOOL))objc_msgSend)(o, S(s), a)

static Class g_super;

static id str(const char *s) {
  return ((id (*)(id, SEL, const char *))objc_msgSend)(C("NSString"), S("stringWithUTF8String:"), s);
}

static id g_name;

/* "APP_NAME" in menu titles -> CFBundleName of the app */
static id title_str(const char *t) {
  id s = str(t);
  return g_name ? ((id (*)(id, SEL, id, id))objc_msgSend)(s, S("stringByReplacingOccurrencesOfString:withString:"),
      str("APP_NAME"), g_name) : s;
}

static id menu_item(id menu, const char *title, const char *action, const char *key, long mods) {
  id item = ((id (*)(id, SEL, id, SEL, id))objc_msgSend)(MSG0(id, C("NSMenuItem"), "alloc"),
      S("initWithTitle:action:keyEquivalent:"), title_str(title), action ? S(action) : 0, str(key));
  if (mods) MSGL(void, item, "setKeyEquivalentModifierMask:", mods);
  MSG1(void, menu, "addItem:", item);
  return item;
}

static id submenu(id bar, const char *title) {
  id item = menu_item(bar, title, 0, "", 0);
  id menu = MSG1(id, MSG0(id, C("NSMenu"), "alloc"), "initWithTitle:", title_str(title));
  MSG1(void, item, "setSubmenu:", menu);
  return menu;
}

static BOOL terminate_after_last_window(id self, SEL cmd, id app) { return 1; }
static BOOL secure_restorable_state(id self, SEL cmd, id app) { return 1; }

int main(int argc, char **argv) {
  objc_autoreleasePoolPush();
  id app = MSG0(id, C("NSApplication"), "sharedApplication");
  MSGL(void, app, "setActivationPolicy:", 0); /* NSApplicationActivationPolicyRegular */

  g_name = MSG1(id, MSG0(id, C("NSBundle"), "mainBundle"), "objectForInfoDictionaryKey:", str("CFBundleName"));
  g_super = C("FlutterAppDelegate");
  Class cls = objc_allocateClassPair(g_super, "SketchwareAppDelegate", 0);
  class_addMethod(cls, S("applicationShouldTerminateAfterLastWindowClosed:"), (void *)terminate_after_last_window, "c@:@");
  class_addMethod(cls, S("applicationSupportsSecureRestorableState:"), (void *)secure_restorable_state, "c@:@");
  objc_registerClassPair(cls);
  id delegate = MSG0(id, MSG0(id, cls, "alloc"), "init");

  /* menu bar */
  id bar = MSG0(id, MSG0(id, C("NSMenu"), "alloc"), "init");
  id appMenu = submenu(bar, "APP_NAME");
  menu_item(appMenu, "About APP_NAME", "orderFrontStandardAboutPanel:", "", 0);
  MSG1(void, appMenu, "addItem:", MSG0(id, C("NSMenuItem"), "separatorItem"));
  menu_item(appMenu, "Hide APP_NAME", "hide:", "h", 0);
  menu_item(appMenu, "Hide Others", "hideOtherApplications:", "h", (1L << 19) | (1L << 20));
  menu_item(appMenu, "Show All", "unhideAllApplications:", "", 0);
  MSG1(void, appMenu, "addItem:", MSG0(id, C("NSMenuItem"), "separatorItem"));
  menu_item(appMenu, "Quit APP_NAME", "terminate:", "q", 0);
  id edit = submenu(bar, "Edit");
  menu_item(edit, "Undo", "undo:", "z", 0);
  menu_item(edit, "Redo", "redo:", "Z", 0);
  MSG1(void, edit, "addItem:", MSG0(id, C("NSMenuItem"), "separatorItem"));
  menu_item(edit, "Cut", "cut:", "x", 0);
  menu_item(edit, "Copy", "copy:", "c", 0);
  menu_item(edit, "Paste", "paste:", "v", 0);
  menu_item(edit, "Select All", "selectAll:", "a", 0);
  id view = submenu(bar, "View");
  menu_item(view, "Enter Full Screen", "toggleFullScreen:", "f", (1L << 20) | (1L << 18));
  id win = submenu(bar, "Window");
  menu_item(win, "Minimize", "performMiniaturize:", "m", 0);
  menu_item(win, "Zoom", "performZoom:", "", 0);
  MSG1(void, app, "setMainMenu:", bar);
  MSG1(void, app, "setWindowsMenu:", win);

  /* main window with the Flutter view */
  id vc = ((id (*)(id, SEL, id))objc_msgSend)(MSG0(id, C("FlutterViewController"), "alloc"), S("initWithProject:"), 0);
  NSRect frame = { 0, 0, 800, 600 };
  id window = ((id (*)(id, SEL, NSRect, unsigned long, unsigned long, BOOL))objc_msgSend)(
      MSG0(id, C("NSWindow"), "alloc"), S("initWithContentRect:styleMask:backing:defer:"), frame,
      1 | 2 | 4 | 8 /* titled, closable, miniaturizable, resizable */, 2 /* buffered */, 0);
  MSGB(void, window, "setReleasedWhenClosed:", 0);
  MSG1(void, window, "setContentViewController:", vc);
  ((void (*)(id, SEL, NSRect, BOOL))objc_msgSend)(window, S("setFrame:display:"), frame, 1);
  if (g_name) MSG1(void, window, "setTitle:", g_name);
  MSG0(void, window, "center");
  id reg = C("GeneratedPluginRegistrant");
  if (reg) MSG1(void, reg, "registerWithRegistry:", vc);
  MSG1(void, delegate, "setMainFlutterWindow:", window);
  MSG1(void, delegate, "setApplicationMenu:", appMenu);
  MSG1(void, app, "setDelegate:", delegate);
  MSG1(void, window, "makeKeyAndOrderFront:", 0);
  MSGB(void, app, "activateIgnoringOtherApps:", 1);
  MSG0(void, app, "run");
  return 0;
}
