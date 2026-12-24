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

## Single-file blocks-folder round trip (task166)

`BlockFolderJsonTest` adds **55 checks** using the real bundle codec, planner and
filesystem commit implementation:
- direct blocks at the exported root AND descendants, legacy palette blocks,
  empty subfolders, languages/imports/attachments/dependencies/translations;
- no unrelated folder contents or local AI chat IDs in the portable bundle;
- new local folder IDs, rebased palette indices, selected-parent placement,
  collision-safe folder naming, existing/reserved block-name skips;
- export → import → export gives the same portable tree; repeated imports never
  overwrite or rename existing blocks;
- malformed envelopes/version/names, duplicate names across subfolders,
  invalid palettes, folder/block/depth limits, cycles, missing destinations;
- real temp files: successful three-file commit, staging failure with no changes,
  failure after replacing the second/third file and restoration of originals,
  removal of newly created destinations and staged-file cleanup.

Run both mains with the current `BlockFoldersStore`, `BlockFolderJson`,
`BlockFolderFiles`, `BlockJsonImport` and the same dependencies described above.
SAF selection/rotation, screen taps and Android storage/process-death behavior
still require device testing. The file batch restores originals on reported I/O
failures; it is not a claim of cross-file crash atomicity.

Folder file format: `{ "format": "sketchware-block-folder", "version": 1,
"folder": { "name": "…", "blocks": [ … ], "palettes": [ { "name": "…",
"color": "#123456", "blocks": [ … ] } ], "folders": [ …same folder shape… ] } }`.
It contains no local palette indices or folder IDs. Import creates a new subtree
under the current folder; ordinary block-array import remains available in the
Import JSON chooser. Older multi-file directory exports are not this format.

## Recycled/active duplicate restoration (task167)

`BlockFolderRestoreTest` adds 21 synthetic checks. An optional local JSON path
runs the same restoration/read-back checks against that file as opaque data:
`BlockFolderRestoreTest /path/to/local-bundle.json`. It never compiles or executes
imported code, downloads attached dependencies, or uploads the fixture.

Coverage: deleted names (`-1`, `-1.0`, numeric `-1.0`) restore in-place from the
backup instead of being skipped; no duplicate block rows are appended. Active
name collisions remain unchanged by default. An explicit move-existing option
rebuilds folder/palette membership while preserving the live code, helper files,
name and local AI-chat identity. Built-in names remain protected. A legacy active
row takes priority over a recycled duplicate. All-skipped nonempty bundles are
no-ops: no empty folder/palette shells and no success/write. Genuinely empty
folder backups still restore. Fresh files + real `BlockFoldersStore` readback
are checked through the exact `isDirect`/`folderOf` visibility predicates used by
the UI.

The private 33-block local reproduction passed 61 checks, including every block
payload, clean import (33 added), recycle restore (33 restored), opt-in active
move (33 moved), all-active no-op and fresh-store visibility (33 visible).
The uploaded file and its helper source are **not** part of this repository.
The importer now derives reserved names from built-ins only, not
`ExtraBlockFile.getExtraBlockData()` (which also includes custom/recycled blocks
from the default file). Destination-file duplicates are checked separately by
the planner. SAF dialogs/taps still need device testing.
