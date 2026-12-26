# Task 175: legacy palettes, selected JSON, project Logic → custom blocks

## Scope and decisions

The user confirmed that palette/folder blocks mix or repeat; selected blocks should export to **one JSON file**; the conversion source is an **existing local Sketchware project**, producing reusable **custom Block Manager blocks** in a new folder, not rewriting the original project's Logic.

### Legacy palette interoperability

- Palette storage slots remain `index + 9`; direct-folder blocks remain `-2`; recycled blocks remain `-1`. Slot matching now accepts integral JSON numbers and numeric strings (`9`, `9.0`, `"9"`, `"9.0"`, `-2.0`) consistently in manager counts, direct-folder detection, details, runtime palette contents and block colors. Fractional/invalid values are not truncated into a valid slot.
- Palette deletion builds one immutable membership plan, rebases surviving slots once, and stages the blocks/palettes/folders files as one rollback-capable batch. Direct-folder/root/recycled rows are not renumbered as if they were old palette members. A changed on-disk palette is refused instead of deleting a different slot.
- Palette maintenance preserves unrelated legacy duplicate-name/header rows, rather than requiring a destructive repair before deletion. Strict import/AI publication validation still rejects ambiguous names. This is not an automatic renaming/deduplication of opcodes already used by projects.
- Palette drag swaps use the same numeric membership rules. Reusing the old palette-list builder clears its list and restarts numbering instead of duplicating rows.
- Returning to the Logic editor rebuilds its palette labels/content and refreshes the block loader. Clicks resolve the current adapter item rather than a previously captured row. Resetting to the first category on refresh is intentional: an old numeric selection must not point at another palette after deletion.
- Runtime block/palette/folder reads now use the manager's configured paths together, rather than mixing configured folders with default palettes. Existing path constants remain for compatibility with other callers.

These fixes cover reproducible membership/stale-view paths. The user's exact device reproduction was not available, so no device-level claim that every visual duplication cause is eliminated is made.

### Selected blocks → JSON

In Block Manager multi-selection, long press a row and choose **Export selected blocks to JSON**. It writes one validated plain JSON array under `resources/block/export/selected-blocks.json`, with a non-overwriting suffix for later exports. Selecting a palette/folder includes its blocks recursively; overlapping selections are de-duplicated by name. The operation uses a fresh state, refuses missing/recycled/ambiguous selected rows, strips local palette/folder/AI-chat identities and retains code/imports/dependencies/translations/helper files. It validates with the existing reviewed JSON importer. It does not change the live definitions or replace folder-tree export.

### Saved project Logic → AI-generated reusable custom blocks

Block Manager FAB → **Project Logic to blocks with AI**:

1. Select a local Java/Kotlin Android Sketchware project; locked projects use the existing unlock UI. Web/Flutter and external Java/Kotlin folders are outside this feature.
2. Read the saved `file`, `logic` and `view` through the existing project codec on a worker, using a separate model instead of live `jC` data. Select non-empty events/MoreBlocks. Unsaved editor changes are not captured.
3. Review the explicit provider/history/sensitive-literals warning. Name the new folder, optionally describe the intended core behaviors, and use **Preview Logic to send** to inspect the exact source prompt before confirming.
4. The request contains only selected Logic graphs, variable/list/MoreBlock/component context, view IDs/types and referenced custom-block definitions. Layout text/property values, images/resources, APKs, signing files and account configuration are not scanned. Language settings are read directly without the auto-repair/write path of `ProjectLanguage.get()`.
5. Confirmation creates a unique child folder under the current folder and starts the existing AI block chat. The larger context is handed over via an app-private file, not a Binder text extra. That file is cleaned when leaving the chat; process death can leave a private file. The warning also covers source persistence in normal block-chat history next to the block file.
6. The existing block JSON schema, per-block compiler, repair loop and missing-library **rewrite to a working alternative + retest** are reused. Tests cannot be disabled for this mode. Folder access/adoption and destination/language changes are disabled; AI-requested destination changes are ignored.
7. Only candidates with an actual `ok` compiler result may publish. Skipped/pending/failed tests remain unpublished drafts. A new name that collides with a manager/built-in name is made unique, never adopted. A later update checks the previously saved definition and refuses external edits/deletions. Writes are staged; saved identities and success logs advance only after the file replacement succeeds.

The source project is never written by this pipeline. The destination folder can remain empty after cancellation, provider failure or failed compilation. A 120,000-character request budget is checked while serializing, with no silent truncation; select fewer events if exceeded. Each project/definition input file is bounded to 32 MiB for the snapshot operation. These limits do **not** restore the removed 8 MiB limit on ordinary block/folder JSON imports.

The AI generalizes selected behavior; it does not promise lossless whole-project conversion. Missing unselected dependencies, UI/resource coupling and runtime semantics need human review. Compilation is per generated block in the existing dummy-project test, not proof that all helper files from several blocks integrate together or that behavior is equivalent on a real device. Normal block-chat process-death/provider limitations still apply.

## Automated checks

`BlockPaletteProjectTest.java` compiles against the real production planner/state/import/model classes and uses real temp files. It covers numeric/string/direct slots, mixed legacy/folder membership, single/batch palette deletion, recycled/permanent deletion, non-mutating plans, legacy duplicate/header preservation, disk reopen, folder import after deletion, portable selected JSON and fresh import, attachment/translation preservation, name collision protection, strict publication states, stale/deleted generated definitions, missing folders, and saved `eC`/`hC` snapshots of selected events/MoreBlocks. Request-budget errors never produce a partial prompt.

`python tools/tests/block_palette_project_ui_test.py` checks source/XML wiring, consent/preview, private transport, configured paths, compiler/publication gates and saved-identity ordering. It is static, not Android instrumentation.

Use the existing task173 importer/runtime classpath, prepend freshly compiled task175 production/test classes and the ECJ 3.26 test runtime. Compile-only extracted API jars must NOT precede real runtime classes when running tests (their placeholder methods can recurse).

Also rerun the prior folder JSON/restore/recovery/large JSON/manager tests, importer/clipboard suites, and GitHub editor test/static wiring. No live AI-provider request, physical-device taps, lock dialog, rotation/process-death, Android runtime conversion, or real-user-project modification test is implied by these checks. The full GitHub Actions Android and Flutter workflow is the build gate.
