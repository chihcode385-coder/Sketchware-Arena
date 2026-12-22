# Terminal shared/incremental cache regression

Compile the changed Terminal/Flutter classes plus `DumpScripts.java` with the app
classpath and Java 17+. Run `pro.sketchware.gradle.DumpScripts <output-dir>` to
extract the **actual Java string values**, not a separately maintained script.
Check all emitted `.sh` files with `bash -n` except `*-LISTENER.sh` (Dart code).

```
bash tools/tests/terminal/cache-test.sh <output-dir>/cache.sh
python3 tools/tests/terminal/sync-test.py <output-dir>/FlutterBuild-BUILD.sh
```

The cache test isolates all directories in a temporary folder and uses a fake
Flutter executable. It checks config content/mtime stability, repeated Pub
resolution skips, manifest/lock/SDK invalidation, missing cached-package roots,
offline-first/online fallback, a second project with the same shared caches,
Android configure skip/invalidation, and stable replacement. The sync test needs
real `rsync`; it executes the emitted Flutter sync section and checks source
mtime preservation despite re-export, changed/deleted files, retained build and
resolution state, and source-provided versus generated locks.

No real Flutter/Gradle dependency downloads or phone builds are claimed by these
unit tests. Gradle still decides which tasks are UP-TO-DATE/FROM-CACHE using its
input fingerprints. New dependency versions/platforms and uncached artifacts
still require downloads. Project build directories are never shared with a
different project; only dependency and keyed Gradle task caches are shared.
