# Block JSON import / missing dependency recovery (task165)

`BlockImportRecoveryTest` is a JVM main in the blocksmanager package. Compile it
with the current `BlockJsonImport`, `BlockDependencyRecovery`, `BlockTester` and
`ProjectLibraryDownloader` and the app dependencies. Run with the **desktop ECJ
3.26.0** jar first (the version used by the app), Android/API stubs and app
classes. Desktop Java 17+ is needed to compile the regression source. Android
D8 dependencies may require the JVM bytecode-verification compatibility flags
used by the other headless tests.

97 assertions cover:
- a single block, exported array and AI `{ "blocks": [...] }` wrapper;
- preservation of language, code, imports, type/typeName, if/else spec2, files,
  dependencies and translations, with no adoption of local AI chat identities;
- relocation as direct blocks into the selected folder/root and duplicate skip
  without overwriting or renaming code references;
- strict JSON (including duplicate keys), required fields, malformed types,
  invalid colors/languages, path traversal, nesting/block/file size limits and
  malformed UTF-8;
- strict complete Maven-coordinate parsing instead of substring matching;
- recovery policy bans unavailable artifacts even under another version, requires
  actual implementation/import/helper rewrites and prohibits fake success/no-op;
- publication gating for pending/stopped/skipped/error recovery drafts;
- structured failed/partial dependency results instead of log-prefix guessing;
- the **real BlockTester screen generator and ECJ compile method**: missing-library
  fixture fails; deleting only its dependency still fails; rewriting to a Java
  platform implementation compiles and executes with the expected `HELLO` result.
  Minimal Android lifecycle stubs are used for this fixture, not a device.

The fixture is deterministic and does **not** call a live AI provider or Maven.
SAF picker/lifecycle, AtomicFile I/O on Android, real remote dependency failures,
Java/Kotlin recovery via a live provider and actual app UI need device testing.
Compilation is a readiness check, not a proof of arbitrary generated behavior.
Dart still requires a Flutter project build and is never marked compiler-tested
by the on-phone Java/Kotlin tester.
