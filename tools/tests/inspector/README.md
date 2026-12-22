# Installed-app Code Inspector

Pure JVM regression test (no Gradle/Android runtime required):

    mkdir -p /tmp/inspector-tests
    javac -encoding UTF-8 -d /tmp/inspector-tests \
      app/src/main/java/pro/sketchware/inspector/CodeReferences.java \
      tools/tests/inspector/CodeReferencesTest.java
    java -cp /tmp/inspector-tests pro.sketchware.inspector.CodeReferencesTest

Covers named/numeric/hex ids, token boundaries, simple field-bound anonymous listeners,
missing ids and missing references. Matching is deliberately best-effort, not a semantic
or runtime source mapping.

Device checks (not covered by the JVM test):
- Confirm that opening Code alone does not launch decompilation; press Load Activity code.
- Enable Sketchware accessibility, visit an Activity in another installed app, inspect
  an id-bearing View, select Code. Confirm the component, view class and id.
- Check named/numeric references and inline listener context. Open the read-only class,
  jump to a reference and use Next id reference. No source changes should be possible.
- Change selection while loading; only the latest selection should be shown after loading.
- Reopen: result should come from cache; update the target app: cache should invalidate.
- Inspect an app using split APKs (Activity in a split).
- Inspect a Compose test tag, id-less view and Flutter/RN app: show limitations, never
  claim that missing references mean no code exists.
- Dialog window events must not replace a known Activity name. First enabling the
  service while already on a screen may require navigating to another screen first.
- Obfuscated/missing classes, unreadable/packed APKs and memory errors must show a
  failure message and retry, not attempt protection bypass.
- Sketchware Java/Kotlin projects retain block UI, event names, trace, editor jump and
  Apply Changes; source labels must use .java/.kt respectively.

Cache: private app cache, max 16 MiB of source across classes, max 1 MiB per class.
Key includes package, Activity, version/update timestamp and all base/split APK paths,
sizes and timestamps. No screen contents or component history is persisted.

Task 159 OOM regression: JADX must receive only a DEX slice of the Activity and its
nested classes, never the full installed APK list. Scan one DEX at a time with dexlib2,
copy chosen classes into immutable definitions (otherwise the backing whole DEX stays
reachable), cap each DEX at 32 MiB and selected family at 128 classes / 100k instructions.
Unresolved external dependencies are an intentional tradeoff for bounded loading.
A private :inspector_code process is exempt from IDE/BlackBox initialization, sends
only a cache path/error over Messenger, and is killed on last unbind. The client handles
Binder death/disconnection and a 90-second timeout. Cache schema v2 invalidates v1.

InspectorDexSliceTest.java uses the three smali fixtures in ./smali assembled into a
split APK, with an empty base APK. Run with the app dexlib2/JADX runtime classpath.
It verifies Activity+inner inclusion, unrelated-class exclusion, decompilation of the
slice, missing-class error, and rejection of a compressed DEX larger than 32 MiB.

Device-only regression checklist (not claimed by the desktop tests):
- OPPO CPH2043 / Android 12: inspect the original large target, repeat between screens.
- Kill only :inspector_code while loading: show failure/retry; do not close the IDE.
- Test a very large Activity or DEX: reject with a message rather than attempting full load.
- Timeout/unbind must dispose of the worker; repeat requests must not accumulate processes.
- Confirm the worker is not mistaken for a BlackBox engine process.
- Java/Kotlin Sketchware block view and trace remain unchanged.
