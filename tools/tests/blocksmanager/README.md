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
  invalid colors/languages, path traversal, nesting/block-count limits and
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

## Manager review, undo, folder tests, content search and version diff (task168)

`BlockManagerFeaturesTest` runs 71 synthetic checks; with the same optional local
33-block fixture it runs **78 checks**. The fixture stays outside the repository.
Compile the new manager helper classes and test main with the app dependencies;
use desktop ECJ 3.26.0 first at runtime as above.

Checks cover:
- new/deleted/protected/existing classification, safe default selection, individual
  incoming-update vs existing-code/move decisions, hierarchy paths and filtering;
- both file and folder imports, recycled rows, preserved local chat IDs,
  stale-preview refusal when a selected destination row changed or appeared;
- durable latest-import checkpoint, fresh-file undo, consumed/path-bound history,
  three-way field-level preservation of later code/helper edits, later deletions,
  edited new blocks, renamed folders, later child/foreign content;
- stable palette IDs across reorders, removing unused imported palettes, rebasing
  subsequent palette indices, safe paired palette/folder reversal and missing
  original destinations; overlapping storage/history paths refused;
- local case-insensitive search of code/imports/dependencies/helpers/translations,
  line numbers, Unicode offsets, limits and optional recycled blocks;
- code/import/helper diff additions/removals, identical content, explicit display
  truncation (saved source never truncated); subtree inventory including palettes;
- serial batch testing with progress, explicit pass/error/skipped states, stop
  before/during a test, tester unavailability, and stale/deep-helper result checks
  before choosing failures for AI repair;
- private local fixture: all rows reviewable, one-block selection, complete
  33-block selection, safe undo and preservation of a later edited block.

UI entry points: manager overflow → content search / undo last import / test
current folder; folder long press → test subtree; Import JSON → file/folder →
selectable review, tap each row for diff and explicit update/move choice.
Folder batch results expose individual diagnostics and explicit failure selection
before opening AI. The AI chat restricts this repair to the selected names,
retests/fixes them serially, and refuses to save over rows changed during repair.
Dart/compiler-unavailable tests remain **not tested**, never passed.

Limitations: no live AI-provider/device/SAF/rotation tap test was run. Manager undo
is not project usage refactoring; a project that started referencing an imported
block is not rewritten. History covers the most recent import for the same manager
paths, not manual edits/deletions or an unlimited stack. File batches roll back
reported I/O failures, not a cross-file power-loss atomicity guarantee. Preview
choices and batch reports are session UI; leaving/rotating cancels folder tests.


## Large JSON files (task171)

The arbitrary 8 MiB byte/character ceiling has been removed from ordinary block
imports and single-file folder imports/exports. The UTF-8 stream reader decodes
incrementally into characters instead of retaining both a full byte buffer and
a second byte-array copy. Persisted manager state no longer has a separate
64 Mi-character ceiling. Structural validation, duplicate handling, nesting and
2,000-block limits are unchanged; this does not execute imported code or relax
missing-library recovery/rewrite/compiler gates.

`BlockLargeJsonTest` adds **14 JVM checks**: a real 9 MiB code payload, multibyte
UTF-8 above 8 MiB but below 8M characters, plain JSON parsing, folder bundle
export/import/plan, real three-file commit, reopened manager state and re-export.
`BlockImportRecoveryTest` still passes **97 assertions**, with its previous size
rejection replaced by acceptance; malformed UTF-8 still fails. Also rerun folder
round-trip (55), recycled/active restore (21) and manager features (71).

This is removal of a product size cap, not unlimited hardware memory. Parsing,
review and persistence still retain data in memory; exceptionally large files
can exhaust device memory/storage. Picker/rotation/device memory behavior needs
Android testing.

## Legacy destination import regression (task178)

A user reported `Invalid or duplicate block name in destination; repair the manager
file first` while importing JSON. The old entry point required every destination
row to have a unique nonempty name, rejecting an otherwise valid import because
of unrelated existing duplicates or unnamed/header rows.

- Reviewed plain-JSON and folder imports now use `readForImport`: parse/paths,
  stable palette IDs and valid folder hierarchies remain required, but unrelated
  existing block-name anomalies are retained. This is not a destructive repair
  or a global relaxation of the strict state reader.
- A destination name with multiple rows (including active + recycle-bin copies,
  or multiple recycled copies) is explicitly marked ambiguous and skipped. The
  checkbox and safe-select-all cannot enable it; tapping explains the number of
  copies. No arbitrary copy is compared, updated, moved, or restored. Other safe
  names can still import, restore or explicitly update as usual. If all names
  conflict, nothing is imported; no empty folder shell is created for that case.
- Both flat/folder planners enforce the same skip independently of UI decisions.
  Confirmation rechecks selected match counts and a detached baseline: a second
  copy appearing during review cannot silently redirect the update.
- The checkpoint commit rejects new duplicate/unnamed groups or changes to the
  existing legacy rows. It preserves those rows in relative order, without
  deleting, deduplicating or renaming them. Nested null fields and precise numeric
  metadata survive copies/checkpoint reloads without an Object-to-Double roundtrip.
- Undo skips untouched legacy groups instead of rejecting the entire checkpoint.
  A later duplicate of a changed/imported name is a conflict: keep every copy,
  while other unambiguous changes can still be undone. Unnamed headers are never
  targeted by a name-based Undo. A literal block named `null` does not alias an
  unnamed/header row.

`BlockLegacyImportTest` has **49 JVM checks** with real production readers,
review/planners, disk transactions, checkpoint/reopen and Undo. The fixture
contains active/recycled duplicate combinations, unnamed/empty/null/numeric-name
headers, nested null fields and high-precision numeric metadata. It reproduces
the old strict-reader error and verifies the import-specific success path,
cancellation/no-write preview, later edits/duplication and refused unsafe commits.
`tools/tests/block_legacy_import_ui_test.py` adds **28 static source/XML checks**.

This does not automatically clean an existing library, allow malformed JSON, or
relax validation of names *inside the incoming JSON*. Other tools that still need
unique block identities retain their strict behavior. The user's actual library
and the screenshot's device interaction were not available for direct testing;
whole Android/Flutter build results belong in the delivery message.
