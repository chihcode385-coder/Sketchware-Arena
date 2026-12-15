/* Sketchware Pro: minimal Flutter iOS runner, no Xcode/SDK needed.
 * Built on Linux with clang + ld64.lld against .tbd stubs (.github/ios-gs/build_runner.sh); plain C on the ObjC runtime. */
typedef void *id;
typedef void *SEL;
typedef void *Class;
typedef signed char BOOL;
typedef struct { double x, y, w, h; } CGRect;
struct objc_super { id receiver; Class super_class; };

extern id objc_getClass(const char *);
extern SEL sel_registerName(const char *);
extern void objc_msgSend(void);
extern void objc_msgSendSuper(void);
extern Class objc_allocateClassPair(Class, const char *, unsigned long);
extern void objc_registerClassPair(Class);
extern BOOL class_addMethod(Class, SEL, void *, const char *);
extern void *objc_autoreleasePoolPush(void);
extern int UIApplicationMain(int, char **, id, id);

#define S(n) sel_registerName(n)
#define C(n) objc_getClass(n)
#define MSG0(r, o, s) ((r (*)(id, SEL))objc_msgSend)(o, S(s))
#define MSG1(r, o, s, a) ((r (*)(id, SEL, id))objc_msgSend)(o, S(s), a)

static Class g_super;

/* Optional: GeneratedPluginRegistrant (ObjC plugins only) if linked in. */
static void register_plugins(id registry) {
  id reg = C("GeneratedPluginRegistrant");
  if (reg) MSG1(void, reg, "registerWithRegistry:", registry);
}

static BOOL did_finish(id self, SEL cmd, id app, id opts) {
  id screen = MSG0(id, C("UIScreen"), "mainScreen");
  CGRect b = ((CGRect (*)(id, SEL))objc_msgSend)(screen, S("bounds"));
  id win = ((id (*)(id, SEL, CGRect))objc_msgSend)(MSG0(id, C("UIWindow"), "alloc"), S("initWithFrame:"), b);
  id vc = ((id (*)(id, SEL, id, id, id))objc_msgSend)(MSG0(id, C("FlutterViewController"), "alloc"),
                                                      S("initWithProject:nibName:bundle:"), 0, 0, 0);
  register_plugins(vc);
  MSG1(void, self, "setWindow:", win);
  MSG1(void, win, "setRootViewController:", vc);
  MSG0(void, win, "makeKeyAndVisible");
  struct objc_super sup = { self, g_super };
  return ((BOOL (*)(struct objc_super *, SEL, id, id))objc_msgSendSuper)(&sup, cmd, app, opts);
}

int main(int argc, char **argv) {
  objc_autoreleasePoolPush();
  g_super = C("FlutterAppDelegate");
  Class cls = objc_allocateClassPair(g_super, "SketchwareAppDelegate", 0);
  class_addMethod(cls, S("application:didFinishLaunchingWithOptions:"), (void *)did_finish, "c@:@@");
  objc_registerClassPair(cls);
  id name = ((id (*)(id, SEL, const char *))objc_msgSend)(C("NSString"), S("stringWithUTF8String:"),
                                                          "SketchwareAppDelegate");
  return UIApplicationMain(argc, argv, 0, name);
}
