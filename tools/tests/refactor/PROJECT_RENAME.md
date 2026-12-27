# F02 — preview-first project declaration rename

## User flow

Java/Kotlin project editor → Run options → **Project references** → choose a declaration → **Rename with preview**. The existing screen-local Refactor rename button now routes to the same guarded engine, including MoreBlocks; its old optional regex-replacement checkbox is no longer exposed.

1. Enter an unreserved ASCII identifier (1–100 characters). Drawer declarations retain the `_drawer_` UI namespace prefix.
2. Prepare a detached, bounded plan off the UI thread. The preview lists before/after changes and separate possible manual-review locations, 20 per page; it does not silently drop later entries.
3. Read the limitations and explicitly acknowledge manual review. All supported changes in the plan are applied together, not an individually selectable inconsistent subset.
4. Apply only if the exact source model, complete captured state and project file catalog still match. Otherwise the user must preview again; no partial edits are made.
5. Immediate guarded Undo is offered in the result dialog. It restores the pre-rename model only if the model still exactly matches the applied result. It does not overwrite subsequent edits and is not persisted after closing the result/process death.
6. All current editor tabs refresh after the result closes. The usual unsaved view/Logic cache is updated; this is **not** the full project Save operation. Review, build/test, then use Save as usual.

Renaming is unavailable if the project editor no longer exists, a foreground build is active, or source Code mode is active. This avoids overwriting a separate open source draft. No network/AI request is made.

## Supported structural edits

- Variables: primitive declarations and exact `getVar`/allowlisted typed variable menu references in all captured graphs on the owning screen, including unregistered graph bodies with unique valid block IDs.
- Lists: declaration/type preservation and exact allowlisted typed list menus.
- Custom Variables: conservative full-match Java declaration-name token replacement; encoded Kotlin properties are decoded, declaration-name edited, validated and re-encoded with `KotlinPropertyDeclaration`. Initializer/type/modifiers are retained; unsupported forms refuse rather than guess.
- MoreBlocks: declaration/name/spec, return annotation, exact stored graph key and normal/self structured `definedFunc` calls. Argument values, `getArg`, IDs, next/substack links and body content are preserved. Existing destination graphs are never overwritten.
- Components: component ID, exact typed menus, matching registered component event targets and corresponding graph keys, preserving component parameters.
- Views: physical Designer ID, matching runtime name/prior ID, child parent/prior-parent links, allowlisted exact relative-layout anchors, typed menus, registered event targets/graph keys. Main and drawer identities are separate. A Custom View child rename also updates recognized Activity `onBindCustomView` child references while leaving same-named children in other layouts alone.
- The preview is declaration-scoped: other screens' same-named Variables/lists/MoreBlocks/components/main Views are not globally renamed.

Reserved/generated names, conflicting declarations/MoreBlock arguments, duplicate declarations/reference IDs/event keys, ambiguous main/drawer identities and destination graph conflicts fail closed. The entire model is staged before publication; a runtime publication failure restores the original map references. One-use apply/Undo guards prevent replay.

Old block/Designer Undo/Redo entries and positions are cleared **in place**, retaining active history instances rather than disposing them. This prevents old history from replaying old names. The result dialog provides the explicit immediate whole-rename Undo instead. Runtime bean selection/collapse metadata is retained; derived class-info caches can be recomputed by their getters.

## Deliberate limitations / manual work

This is not a Java/Kotlin/XML compiler refactoring engine. Raw source blocks, comments, string values, injected source, unknown menu types/attributes, external project files, custom block source templates, dynamically constructed references, resource names and screen/file names are **not** rewritten. Known raw-code token matches, custom declaration source and some injected/attribute matches are surfaced as possible locations; absence of a warning never proves absence of an unresolved reference. Synthetic root/FAB IDs and global custom opcode renames are unsupported.

The user must acknowledge these limitations even when no uncertain token match was found. There is no all-source correctness guarantee or automatic build after Apply. Changes in unrelated captured model content also invalidate the plan/Undo conservatively.

The complete before/after model encoding is bounded at 32 Mi characters per snapshot, on top of the existing complete usage-index budgets. Oversized or malformed projects produce no partial plan. Serialization is Gson-based, so safe publication needs memory for before/after and staged models. Apply's exact-state comparison runs on the UI thread; very large but accepted projects may pause briefly. Cancel stops publication of prepared work, not an already-running bounded serialization task. Cache-write failures are logged and do not falsely claim the in-memory rename was rolled back; use the ordinary Save operation.

The core's transaction covers the captured Designer/Logic state, not unrelated resources/external files that it neither reads nor edits. UI lifecycle/process death can discard the ephemeral immediate Undo, as explained in the result dialog.

## Local tests

- `ProjectRenameTest`: **100 checks** using real production plans, `eC`/`hC`, bean codecs and history objects. Covers no-write preview/core application, immutable changes, acknowledgement, all supported kinds, same-name scope isolation, annotated/self MoreBlocks, custom/drawer Views, literal/raw-code preservation, Java/Kotlin custom declarations, complete state budget rejection, collisions/duplicates, exact staleness, injected publication failure rollback, immediate Undo/replay/stale Undo and real model serialization/reopen.
- `tools/tests/project_rename_ui_test.py`: **48 static source/XML checks** of entries, dialog gates, paged preview, lifecycle/model checks, Code-mode/build guards, history/cache/refresh wiring and EN/AR resources.
- Existing project-usage JVM/static and palette/importer/clipboard/archive/GitHub regression suites are also run for the delivery.

These are not instrumentation, touch, accessibility, RTL rendering, physical-device or generated-user-app execution tests. Whole Android and Flutter-template CI build outcomes are recorded in the delivery message, not inferred from these local tests.

## Device checks still recommended

On a backed-up project: rename a Variable/list, annotated recursive MoreBlock, a main layout container with children/relative anchors, drawer View, Custom View binding child, and component with events. Inspect all preview pages; cancel once to confirm no change; apply and immediately Undo; apply again, review source warnings, Save and reopen; build/run the user's project. Confirm Designer, event/component tabs and click handlers show new IDs. Try foreground build/Code mode, rotate during preview/result and verify the stated ephemeral-Undo behavior. Test Arabic RTL layout and narrow screens. These scenarios have not been exercised on a physical device in this batch.
