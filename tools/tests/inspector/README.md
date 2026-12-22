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

Cache: private app cache, max 16 MiB of source across classes, max 4 MiB per class.
Key includes package, Activity, version/update timestamp and all base/split APK paths,
sizes and timestamps. No screen contents or component history is persisted. JADX
still indexes DEX types and may load dependencies despite the requested-class filter.
