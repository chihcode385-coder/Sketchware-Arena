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

## Task 160: approximate Kotlin + Views / ViewBinding

- The Inspector Code tab and full read-only source viewer offer Java / Kotlin (approx.).
  Conversion uses the existing offline JavaToKotlin converter in the disposable worker,
  max 200k Java characters per class. Failure leaves Java selectable, never silently
  labels Java as Kotlin. This is display-only reconstruction, not recovered original source.
- Source cache v3 separates .java / .kt variants, max 1 MiB combined source per variant,
  16 MiB aggregate. Kotlin references are recomputed against the converted source;
  changing language never reuses a Java line number for Kotlin.
- Slicing makes a second bounded pass for at most 8 directly referenced *Binding types
  (fields, method return types / parameters, and DEX type / field / method references).
  No recursive dependency closure; the existing 32 MiB DEX, 128-class and 100k-instruction
  safety limits and 90-second worker timeout remain unchanged.
- BindingFieldIndex follows common generated bind() numeric-id lookups through result
  registers to constructor arguments, then the constructor's iput fields. This is a
  best-effort straight-line provenance analysis, not general control-flow execution.
  No guessed snake_case -> camelCase mapping is used. DEX-proven candidate mappings
  are displayed as Inspector ViewBinding comments before the source headers.
- CodeReferences follows direct findViewById/findChildViewById assignments, id locals,
  simple View aliases and binding fields to other calls/properties/argument uses,
  not just click listeners. Textual scopes/aliases and optimized code are not exact.
- Multiple class sources have separate headers and package lines in one read-only
  display; this bundle is not a single compilable Java/Kotlin file. Lines refer to the
  combined display. Fragments, native/Dart/JS/Compose resource-less code remain outside
  this implementation; obfuscated Binding type names may not be discovered.

New pure JVM fixtures: binding-smali/BindingActivity and Unrelated go in the split APK;
binding-smali/ScreenBinding and UnreferencedBinding go in the base APK. BindingKotlinTest
asserts that the second pass includes exactly the Activity + referenced Binding (and
not the unrelated classes), follows 0x7f080123 to confirmAction (a deliberately different
name), displays Java + approximate Kotlin and finds binding aliases/other View calls.
Use the project's original javaparser-core 3.28.2 Maven JAR before Android-extracted
classes on a desktop JVM; extracted D8-desugared parser classes are not desktop bytecode.
No kotlinc or Android runtime is required by these tests.

Additional device checks: toggle Java/Kotlin both in the Code panel and full viewer;
verify syntax highlighting, Next reference, correct jump lines, conversion failure ->
Java fallback, switching language/selection during a pending load, cache reopening,
and no automatic full-APK load or main-process OOM regression.
