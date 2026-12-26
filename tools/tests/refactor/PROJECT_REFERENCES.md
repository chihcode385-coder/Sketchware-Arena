# Expansion batch 1 — project references, MoreBlock call hierarchy, local JSON report

Feature tracker: `tools/FEATURE_EXPANSION_76.md`. This batch implements F01, F07 and F08, not all 76 features. Existing per-screen refactoring and cross-project text search are not counted as new features.

## Entry points

- Open a Java/Kotlin Sketchware project → options beside Run → **Project references / مراجع المشروع** in the code/design group.
- Existing **Refactor** screen → toolbar → Project references. Long-press a variable, list or MoreBlock in the existing symbol list to open its exact project-reference list. The old tap/rename/delete actions retain their existing behavior; this feature does not authorize or invoke them.
- Search the new explorer by symbol name or block opcode. Choose declaration screen/layout scope and kind. Opcode screen filtering uses the screen of the actual block; non-opcode symbols use declaration scope, and their details retain cross-screen references (for example a Custom View child used by an Activity binding).
- Tap a symbol to inspect locations, with possible text matches independently hideable. Tap a registered location to open its actual event and highlight the block. Unknown/ambiguous routes or invalid/duplicate block IDs are shown but are not navigable.
- MoreBlock details → **Call hierarchy**. Toggle callers/callees and direct/multiple levels. Each edge opens the actual call site. Self and mutual recursion terminate because traversal is iterative with a visited-node set. The UI displays up to 1,000 edges with an explicit limitation notice; the report contains all indexed call sites.
- **Export JSON report** asks for consent and writes the *full snapshot*, not just the current search, under `<Sketchware workspace>/reports/project-usages/`. Every report gets a unique UUID filename. This report is not a project backup or importable blocks JSON.

## Source and identity rules

`ProjectUsageCapture` copies primitive/String data from the currently open `eC`/`hC` models on the UI thread. It never invokes `jC` loaders, project save methods, `ProjectLanguage.get`, project settings repair, AI, generation or network code. It does not save the project before inspecting it. The detached index is built on a worker; the dialog's generation/cancellation gates prevent a replaced, closed or destroyed session from receiving stale results. Search input is debounced and lists use RecyclerView.

All catalog activities and custom layouts are inventoried, including empty ones. Custom Views have an **empty** `ProjectFileBean.getJavaName()` in Sketchware; using it as identity would collapse unrelated layouts. They therefore receive `layout:<xml name>` declaration scopes and do not pretend to own a standalone Logic graph. Main-layout IDs and namespaced drawer IDs are distinct. For `onBindCustomView`, child menu references resolve against the bound custom layout, not a same-named Activity child. Unknown bindings do not produce a confirmed main-layout match. Legacy non-namespaced drawer references are not guessed.

Variables, lists and MoreBlocks keep screen-local identity even if another screen has the same name. Type-6 Java custom Variables and Kotlin properties use their parsed variable names; type-9 imports are not Variables. MoreBlock logical names omit the return annotation for call matching, but retain the exact annotated stored event key for hierarchy edges/navigation. Different stored declarations resolving to the same logical name are rejected rather than silently merged.

The opcode inventory includes actual built-in **and** custom opcodes. It does not promise to identify which opcode came from which manager definition/library or resolve code embedded inside those definitions.

## Evidence, scope and limitations

- **STRUCTURED:** an actual opcode occurrence, variable getter, MoreBlock call, or matching declared symbol in a recognized variable/list/view/component menu.
- **EVENT_TARGET:** an explicitly registered event target, including events with no body.
- **POSSIBLE_TEXT:** a matching identifier in a recognized raw-code block parameter. These may be comments, strings, local variables or unrelated names. Repeated matches in the same block count once per symbol. This is deliberately *not* a language-aware reference resolver.

Arbitrary custom menu semantics, custom block implementation bodies, unregistered event routes, raw code member resolution, external Java/Kotlin/XML/Dart/JS files, reflection, dynamic references and resource contents are outside this index. A missing result is **not proof of non-use** and must not authorize deletion or automatic rename. Java/Kotlin project support here means saved/open Sketchware block-model inspection; it is not a new general Java/Kotlin compiler or editor.

Before opening a result, the code revalidates the current project, catalog screen, registered event, Custom View binding, unique live block ID and exact opcode/spec/parameter values. If these have changed, it asks the user to refresh instead of highlighting a reused block ID. This is a navigation guard, not a transactional edit system. Changes to an unrelated block do not invalidate a still-identical result. Returning from another editor does not silently rebuild the snapshot; press Refresh after edits. Background code changing the model concurrently with UI capture may cause a reported indexing failure rather than partial results.

Complete-snapshot budgets: 2,000 catalog entries, 40,000 graphs, 40,000 blocks, 20,000 symbols, 16,000,000 copied characters and 300,000 references. Exceeding them fails without publishing partial index results. Hierarchy display truncation is separate and explicitly labeled.

## JSON report and privacy

Version 1 format `sketchware-project-usages` contains project ID, export and snapshot timestamps, provenance `open-project-model`, limitations, counts, symbol identities, evidence-classified locations, bounded block-spec previews and the structured call graph. It deliberately omits raw parameter values, component parameters, variable declaration initializers and layout/resource values. Names and block specs can still contain private text; the consent warns users to review before sharing. Nothing is uploaded by this feature.

The UTF-8 report streams through a 64 MiB byte budget into a sibling temporary file, flushes/fsyncs, then moves to a new unique destination without replacement. Failure/cancellation cleans the staged file. It never overwrites another report, backup or project file. Cancelling after a completed file publication can leave the complete report, but never a reported-success truncated JSON file. Process death/storage failure behavior still depends on the filesystem; this is not a backup durability guarantee.

## Automated checks

- `tools/tests/refactor/ProjectUsageTest.java`: **96** checks against production classes and real `eC`/`hC` models; typed reference separation, scope collisions, code text boundaries, custom Java/Kotlin Variables, empty events/layouts, drawer namespace, annotated MoreBlocks, 2,000-node cyclic call graph, cancellation/budgets, detached immutable state, real model serialization/reopen, stale navigation and a 270,000-reference streamed-report byte-limit test. Real temp-file report export is exercised. Project Logic/Designer/catalog serialization remains byte-identical before and after the read-only operations.
- `python tools/tests/project_usage_ui_test.py`: **44** static source/XML checks for entries, lifecycle gates, typed and conservative evidence, localization, readonly/offline paths, navigation and report publication. These are not runtime UI tests.
- Rerun task175's 65-check palette/project test, the prior 16 importer/clipboard/folder JVM mains, the GitHub editor JVM test and existing static suites. Full Android + Flutter GitHub Actions is a separate build gate.

No device/emulator taps, rotation/process-death instrumentation, Arabic RTL screenshot validation or live-account/AI-provider behavior is implied by the JVM/static checks. The new feature itself is offline and makes no AI request.
