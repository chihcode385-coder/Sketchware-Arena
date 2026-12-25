# Structured code import regression

`StructuredImportTest.java` is a JVM main, using the real BlockBean/EventBean and
JavaLogicConverter/SourceActivityConverter/StructuredMemberImporter classes.
Compile with ECJ/Java 17+ and the app dependencies; run with the original desktop
JavaParser **3.28.2** first on the classpath (not a desugared D8 copy).
Android framework stubs and the compiled app dependency classes are needed for
model type loading; no emulator/network is used by the tests.

Checks native String/Number/Boolean Variables with initial assignments, integral
Variables kept typed, Activity lifecycle extraction, separate MoreBlocks,
parameter/return kinds, native calls/reporters and raw Kotlin numeric call
adaptation. Negative cases cover local shadowing, dependent/indirect field
initializers, Long parameter precision, unsupported overloads, Kotlin string-template parameter scope,
lossless Kotlin property expressions, interleaved init/field construction order,
and lifecycle super-call ordering. Events whose injected-super template would
change the call order stay as source with a warning. `d|int` is checked against the actual
return-type manager so integral returns are not emitted as Double.

Conversion is intentionally conservative. Integral Variables use editable typed
Variables (type 6) rather than a Custom Variable source block; they cannot safely
become Sketchware Number (Double). Unsupported members remain source, with a
visible warning, rather than silently changing their contracts.

## Full-project entry-point parity (task162)

Compile and run `ProjectImportPipelineTest.java` along with
`github/GitHubImportRouteTest.java`, the real `GitHubProjectImport.java`,
`AndroidProjectScanner`, `ActivityImportPipeline`, `ImportedLogicWriter` and the
three converter classes. As above, use the app's models/dependencies and the
original desktop JavaParser first on the runtime classpath. The desktop JVM
classpath must omit Android-packaged `org.w3c`, `org.xml` and `javax.xml` copies
(the JVM supplies java.xml).

The test creates a complete two-Activity Gradle fixture (Java + Kotlin), scans
it as a phone directory, wraps it in a GitHub-style `sample-main/` ZIP, calls the
real GitHub archive inspector, extracts/scans it again and runs the exact
`convertFile` entry used by AndroidProjectImporter. Results are compared with
single-screen `convert` for both languages and both project sources. It checks
Variables and values, typed Int Variables/returns, Activity events, separate
MoreBlocks/rewritten calls, Kotlin extras, Java parser fallback, explicit native
statement conversion on/off, and caller context isolation.

The **real eC model** and shared writer are exercised: Variables, event
registration/keys, MoreBlock name/spec/return tags, block graph read-back,
replacement without duplication, append-mode ID renumbering and isolation from
other screens. Only the cached Sketchware storage root is redirected via test
reflection to the temporary fixture directory, so BlockBean.clone's custom
component registry lookup does not call Android native storage APIs. No model
or converter is mocked. Project registration/UI, resource copying, live GitHub
downloads and a real-device build are not covered by this JVM test.

Both project entry points deliberately share the single-screen pipeline and
writer. Restoring an existing .swb backup is still a restore of saved blocks,
not a re-import/re-conversion of Android source. Existing imported projects are
not silently migrated; use a new source import to apply the current converter.

## Kotlin callback properties / empty functions (task163)

`kotlin/KotlinCallbackImportTest.java` (package `a.a.a`) reproduces the SAF
`registerForActivityResult(OpenDocumentTree()) { uri: Uri? -> ... }` property and
an empty `setupButtons()`, including an unrelated `${...}` string template.
Compile it with the real KotlinComponentGenerator/KotlinBlockGenerator,
CustomVariableUtil, KotlinPropertyDeclaration and the importer classes/dependencies.
It checks the same three entry points (code, phone project, GitHub ZIP), real eC
model serialization **and reload**, actual Kotlin field/MoreBlock generation,
nullable/generic/delegated properties, construction order and template parameter
aliases. Pass an output `.kt` path to export the generated fixture.

Kotlin properties with complex initializers live in Variables (type 6) using a
versioned, one-line UTF-8/Base64 comment envelope. This is required because eC
Variable sections are line-based, not JSON; storing callback newlines directly
would corrupt save/reopen. The palette/name/removal helpers decode metadata and
the Kotlin generator emits the original property, not a Java translation or an
onCreate assignment. If no type is declared, the palette uses the generic Object
slot while Kotlin infers the real compiler type from the unchanged initializer.
Unsupported class/initializer ordering and non-representable function signatures
still stay source with warnings; this is not a promise to represent every Kotlin
construct as a native block.

Optional local Kotlin compiler smoke test (tested with compiler-embeddable 2.1.20,
stdlib 2.1.20 and its normal Maven dependencies):

```
java -cp "$TEST_CP" a.a.a.KotlinCallbackImportTest "$TMP/MainActivity.kt"
java -cp "$KOTLIN_COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 17 -classpath "$KOTLIN_STDLIB" \
  -d "$TMP/fixture.jar" "$TMP/MainActivity.kt" \
  tools/tests/importer/kotlin/CallbackStubs.kt
java -cp "$TMP/fixture.jar:$KOTLIN_STDLIB" fixture.CallbackStubsKt
```

The last test compiles the actual generated properties/MoreBlocks and checks
callback null/non-null branches, generic launcher inference, Arabic text,
initialization/delegation timing and template values. The Android-shaped test
doubles are JVM-only and do **not** test a real Android document picker/lifecycle.

## Import preview / selective source update / report (task164)

Phone folders, phone ZIPs and GitHub archives use `AndroidProjectImporter.preview`
(headless constructor available) before any project registration. The exact
prepared Activity conversions are reused at commit; changed source/layout files
or options invalidate that preview. The UI shows every Variable, event and
MoreBlock, class-member source rows, reasons/warnings and destinations. Code
import has the same inventory and an explicit Before / After selection review.

`ImportReviewModel`, `ImportReviewStore` and `ImportProjectAccess` provide:

* Stable member identities (type-6 Variable name, MoreBlock base name, event key),
  full source baselines and structural block-graph comparison that ignores only
  renumbering, palette colors and UI state — not code, specs or graph edges.
* New/clean source changes selected by default; local edits/deletions, unknown
  ownership and simultaneous changes kept by default. No append duplication.
  Source removals are reported and retained, never automatically deleted.
* Explicit field-order review: initialization order is executable semantics.
  Local/unimported fields keep their slots; local-order conflicts require consent.
  New Variables/callbacks require their order/body dependencies to be selected.
* Per-item selection including custom Variables, return-tag/spec changes, empty
  MoreBlocks, events, initializeLogic, and generated/pasted Java-manager helpers.
* Stale project/history rechecks, a pre-update model/history/helper-file recovery
  directory, batch rollback on failure, actual eC `.j()` project-data persistence,
  reload verification and `.k()` recovery-copy synchronization. Preview never
  switches jC's globally open project merely to inspect another project.
* A saved, actionable source report: current MoreBlock/event targets are resolved
  at tap time; missing/skipped/deleted targets are explained instead of opening an
  invalid editor. Preserved source resolves to its current block ID. Variables,
  Lists and Components open the corresponding palette and focus/flash their tag.

The existing-project option is deliberately **logic-only**, across uniquely
matched existing screens. New imports record original FQCN→screen and layout
renames. Older projects without history can match an exact Activity class name;
unknown/renamed screens are skipped with a warning (use per-screen Code import
or a new project import). Designer layouts/resources, project settings and the
kept original Gradle project are not overwritten. Thus these changes affect
Sketchware-generated builds, not the separate preserved original Gradle build.
A member/type change can still require manual changes to its locally edited
callers. A saved report describes the last source; it does not claim that a
user-skipped source change was applied.

### Typed ActivityResult callback blocks

For a known Android `ActivityResultContracts` registration with an explicitly
named, simple typed parameter, native conversion extracts a callback MoreBlock
returning `(OriginalType) -> Unit`. The registration remains a property initializer
at construction time and delegates each result to that lambda. Each invocation
keeps its own typed local argument — no global argument fields, String coercion,
registration moved to onCreate, or numeric narrowing. The first source block is
a versioned signature comment; keep it when editing the body. Ordinary supported
statements become real blocks; other statements remain individual source blocks.

This extends task163's unchanged-source property handling only for that validated
subset. Implicit/generic/destructured parameters, unknown contracts, labeled or
non-local control flow, unsupported initialization ordering, and source-only
conversion stay exact source. It is not general Java/Kotlin callback conversion.

### Regression commands

Compile `ImportReviewTest.java` alongside the production importer/review classes
and the same real eC/beans/dependencies as the preceding suites, then run:

```
java -cp "$TEST_CP" pro.sketchware.importer.ImportReviewTest
java -cp "$TEST_CP" a.a.a.KotlinCallbackImportTest "$TMP/MainActivity.kt"
```

The first suite exercises real models and local files: no-write review,
idempotence, local edits/deletions/conflicts, signatures/empty functions,
field-order changes, source-file updates, concurrent history changes,
stale/batch rollback, real project-data save + reload, dependency checks,
recovery copies and navigation targets. The SAF suite also tests headless
phone/GitHub preview parity, native callback statements plus source fallback,
typed metadata, conservative callback rejection, source-only mode and actual
Kotlin output. The Kotlin smoke-test command above now uses an Android-shaped
**SAM callback interface**, not just a Kotlin function parameter. Tests remain
JVM-only: no Android picker, lifecycle, UI-tap or physical-device claim.

Callback `if` / `else` containers also become editable C blocks. Their conditions
use a marked raw Kotlin Boolean reporter to retain null checks and smart casts;
branches are converted statement-by-statement. Unmarked existing `asdBoolean`
blocks retain their previous generator behavior. Ambiguous dangling-else syntax
and overly deep nesting stay source. The SAF runtime test covers both branches,
including a native Toast inside `else` and a preserved custom Uri-taking call.

Report navigation goes through DesignActivity's existing pending-block route
before LogicEditor, including when the report was opened from Projects/GitHub
rather than an already-open Designer. This initializes project/resource managers
and preserves the normal editor/save lifecycle; the Variable/List/Component focus
extras are forwarded only after that project is loaded.

## Device XML design preservation (task169)

`LayoutDesignImportTest.java` runs the real `AndroidProjectScanner`, the importer's
layout detection and private `parseLayout` entry, `LayoutXmlConverter`,
`ViewBeanParser`/`ViewBeanFactory`, `InjectRootLayoutManager` disk persistence,
and real eC Designer serialization/reload. Its synthetic Gradle project is
scanned both as a device folder and after extraction through the **device ZIP
picker's actual unzip implementation**, including a top-level archive directory.
Use desktop **kxml2 2.3.0** first on the JVM runtime classpath, before Android's
XML pull classes; otherwise use the dependencies described above. The test
currently performs 116 checks plus the existing importer regression mains.

Coverage includes default-resource precedence, deterministic qualified-only
`layout-*` fallback, qualified/spaced R references, DataBindingUtil, nested and
variable inflation, Java/Kotlin binding root access (including nullable access,
non-null assertions and the LayoutParams overload) and delegates, acronym
binding names, Kotlin Activity layout constructors, comments/raw strings,
explicit dialog receivers, ambiguous-resource refusal, and missing-resource
reporting. Direct XML cases cover a single TextView/WebView root, an identified
container root, Data Binding, ConstraintLayout, MaterialCardView, merge,
unknown custom classes and malformed XML. The root text, original IDs,
hierarchy, view fields and root settings survive save/reopen. A custom test
ViewGroup is inspected without triggering its static initializer/constructor,
and modifying a selected qualified layout invalidates the prepared preview.

For full-project import only, an inert match-parent FrameLayout wraps the
converted XML so the parser's skipped root is synthetic. The original root is a
normal editable ViewBean, preserving its ID (including binding root references)
and allowing a leaf View as the entire layout. Single-screen code import keeps
its existing converter shape. Parser type lookup uses class metadata, never
widget construction, so parsing does not require an Android UI thread/Looper or
instantiate custom widgets just to identify them.

The Designer chooses one resource variant, not a live configuration-aware
preview; original qualified resources are still copied by the existing import
resource path. Layout detection is intentionally static/conservative, not a
Java/Kotlin interpreter. Arbitrary computed/inherited layouts, custom binding
class names, Compose/programmatic UI, and rendering unknown custom widget
classes are not promised. No failing user archive was supplied for this fix.
The JVM checks do not test interactive SAF, visual rendering, or a physical
phone; the whole app/Flutter CI build remains a separate delivery gate.

## External SWB / non-destructive update / Activity inheritance (task170)

Run the following mains from the repository root using the real app models,
Android framework/dependencies and desktop JavaParser/kxml2 described above:

* `ExternalSwbFileTest`: **46 checks**. Builds the app manifest's actual VIEW
  filters and uses Android `IntentFilter.match` against local file/content URIs,
  including opaque document IDs, common binary/ZIP/SWB MIME types, multiple-dot
  lowercase/uppercase backup filenames, and rejected network/image/text cases.
  The actual private-file staging/inspection code is tested for unique cache
  names, unknown/untrusted display names, byte preservation, local-library
  detection, invalid archives/paths and provider-read failure cleanup. Inspection
  does not extract a ZIP or change any project. The staging limits are 2 GiB
  stored data / declared expanded size and 50,000 entries.
* `ProjectUpdateSafetyTest`: **27 checks**. Creates real persisted main/recovery
  Designer and Logic data, including a newer unsaved `.bak/view`, local helper
  files/resources/settings and an unregistered block graph in another screen.
  Clears the in-memory Designer cache before a reviewed update. The new save
  path preserves all Designer/recovery bytes and unrelated Logic, saves both
  main/recovery Logic, verifies complete read-back, records indexed raw recovery
  copies, refuses stale disk changes and restores original bytes/model on a
  reported partial-write IO failure. Re-running the same test with the previous
  `ImportReviewStore` fails because its `eC.j()` path overwrites `data/.../view`.
  Nonempty Event/MoreBlock/onCreate -> empty source replacements are conflicts,
  unchecked by default; they still require explicit user selection. Removed
  source members continue to be retained (task164).
* `ActivityInheritanceTest`: **50 checks**. Java AST, structural Java fallback
  and Kotlin source conversions preserve superclass/interfaces as registered
  `extends` / `implements` Activity events with literal `addSourceDirectly`
  blocks. Tests cover class/FQCN renames, generics, Kotlin constructor commas,
  layout-Activity constructors and native read-only Kotlin collection types.
  Real eC serialization/reload and both full Activity generators are exercised;
  Java output is parsed as a compilation unit. Header events are not emitted
  as lifecycle methods or listed as unsupported Kotlin events. Palette restriction
  is paired with editor/save/generator validation against non-source blocks,
  reporter references and broken/disconnected/cyclic chains.

These three mains provide **123 new checks**. Also rerun all prior importer
mains, including the 116-check device XML suite. For the desktop full-generator
test, compile `BlockLoader.java` from the repository source too: an APK/D8-to-JAR
copy can have invalid JVM stack maps and fail during GC; this is not an Android
runtime test or an app-code workaround. No private project fixture is
included or required. To export the exact generated Activity code for additional
compiler verification:

```
java -cp "$TEST_CP" pro.sketchware.importer.ActivityInheritanceTest "$TMP/generated"
# Compile inheritance/{BaseActivity,Marker,FixtureSupport}.java to $SUPPORT
# against the Android API, then compile the exported MainActivity.java with ECJ
# against Android API + org.json + $SUPPORT.
# Compile the exported MainActivity.kt with the desktop Kotlin compiler against
# Android API + org.json + desktop Kotlin stdlib + $SUPPORT.
```

Both exported full Activities have been compiled (Java 17 / desktop Kotlin),
not just the header snippets. The support fixtures provide only the project's
resource/helper classes and a real Android Activity subclass; no Android UI is
executed on the desktop JVM.

### User-visible contract and limits

* `Open with` is an Android resolver choice: Sketchware advertises supported
  local URI/MIME routes but cannot force a file manager to show a chooser if
  another default app is already set. Opaque content URIs require MIME routing,
  so Sketchware can also appear for ordinary ZIP/octet-stream files. A private
  staged archive is inspected and then confirmed as a **new project** before
  the existing restore manager runs; other project IDs are not replaced. The
  local-library opt-in warning remains. Cold launch, `onNewIntent`, deferred
  storage access and pending-URI/consumed-intent handling share one path.
* Existing-project source updates remain **Logic + explicitly reviewed helper
  files only**. They do not refresh layouts/resources/screen lists/project
  settings or the original Gradle tree. Never call the full-model `j()/k()` save
  from this path; it can overwrite a partially loaded Designer model and remove
  unsaved recovery data. The replacement API uses the existing project storage
  codec unchanged. This is rollback for reported errors, not a promise of
  power-loss/process-death atomicity across multiple files.
* Add the new events through Logic's Activity event picker. In `extends`, enter
  e.g. `BaseActivity` (Java) or `BaseActivity()` (Kotlin). In `implements`, enter
  e.g. `View.OnClickListener, Runnable`. Only connected literal Add source
  directly blocks are accepted; no lifecycle method is generated for either
  event. Leaving them empty retains the normal superclass/no interfaces. Native
  event/block persistence makes SWB backup/restore retain these events too;
  Android source import populates them from the incoming class declaration.
* Changing inheritance cannot make an arbitrary superclass Activity-compatible,
  supply missing libraries/constructor arguments, implement missing interface
  methods, or migrate arbitrary legacy source-injection tricks from old backups.
  Native Kotlin constructor expressions are retained (ordinary Android layout-ID
  constructors are normalized because the Designer now owns content inflation).
  Generic Activity class parameters/constraints and unusual delegated inheritance
  still require source review. Existing task164 selective/stale guards remain.

The JVM checks do not test a real file-manager picker, URI grants, interactive
permission/rotation UI, actual backup restoration on a phone, or on-device
rendering. A whole Android/Flutter CI build is a separate required delivery gate.

## Project clipboard (task172)

`ProjectClipboardTest.java` (package `pro.sketchware.clipboard`) is a desktop
main using the production clipboard classes, real `eC` model and private JSON
files. It checks workspace/project isolation, independent snapshots, persistent
multi-item ordering, concurrent copies, single deletion/clear, corruption/scope
rejection, graph remapping/validation and a 12,000-node iterative traversal;
read-only review, transitive/recursive More Block dependencies, dependency type
conflicts, renaming and recursive call rewriting, event target/type validation,
empty initialize-event fill versus nonempty-event rejection, argument and drawer
context, missing/changed resources, stale review and injected model rollback;
XML subtree/topological order, collision renaming, namespaced/plain ID reference
rewrites and missing IDs, invalid/cyclic hierarchies and one-child containers.
Resource inventory uses the real project image/sound/font directories.

Compile with ECJ Java 17 and the app dependencies as above. The test redirects
only the cached workspace root to its temporary directory. It does not simulate
Android taps, dragging, rendering, activity lifecycle, undo/redo UI or process
termination. `tools/tests/project_clipboard_ui_test.py` separately checks static
menu/event/designer/logic wiring and EN/AR string coverage. Android + Flutter CI
is still required; neither desktop test substitutes for a physical-device test.

Usage: the clipboard toolbar icon opens history/copy actions. Copying a block
via the existing drag-to-Copy action also retains a clipboard item while keeping
the existing local duplicate behavior. Event rows offer Copy, and the clipboard
has an Event/More Block picker. Designer copy supports the selected subtree or
all design nodes. Paste preflight lists additions and manual review warnings;
existing nonempty events are never replaced, and conflicting More Blocks require
a different name. Empty built-in events can be filled after explicit review.
Block groups are placed beside the event and must be connected normally (as with
block collections); only connected blocks are saved by the existing editor.
XML additions join Designer add-history; block groups join Logic add-history.
New dependency declarations/whole events/More Blocks are model additions, not a
single combined editor undo transaction. Save the project normally afterwards.

The clipboard is app-private and scoped to the canonical workspace path and
project ID; it is not the Android system clipboard and is not exported in SWB.
No fixed clipboard history size is imposed; available memory/storage still
limits large histories. Raw source, helper files, custom blocks/widgets,
libraries and event-specific semantics need manual review; they are not cloned
or installed. Drawer events are not retargeted across drawers. UI/pane rollback
on ordinary insertion exceptions is best-effort; no process-death/power-loss
transaction is claimed.

## Sketchub Android Studio downloads (task173)

Sketchub's account/API download and captcha-page download now share one
content-based router (`SketchubProjectArchive`). Raw SWB, SWB inside ZIP/SH,
Android Studio source ZIP and ZIP-wrapped source ZIP are supported. Source ZIPs
are never sent to BackupRestoreManager, and an Android project's arbitrary ZIP
assets/dependencies are not mistaken for the downloaded project. Multiple
packaged source/backup candidates prompt the user instead of selecting the first.
The existing Android import sheet still controls options, source review,
new-project/update choices, Java/Kotlin/XML conversion and unsupported-code
warnings. This is source import, not APK/AAB decompilation and not a promise of
lossless Compose conversion or a successful build without manual fixes.

`SketchubProjectArchiveTest.java` is a desktop main in package
`pro.sketchware.activities.main.fragments.projects_store`. It uses real ZIPs,
production routing and the actual sheet ZIP extractor, scanner, source inventory
preview, Java/Kotlin Activity pipeline, XML-to-Designer parser and eC writer plus
Logic/Designer save/reopen. It also tests SWB byte preservation/library detection,
wrappers, mixed downloads/multiple backups, asset ZIP isolation, cache isolation
and cleanup, HTML/APK/AAR/empty/incomplete inputs, traversal/duplicate/path-prefix
collisions, CRC/truncation, nested archive/depth limits, declared oversize and
streamed download limits. No account credentials, live Sketchub download,
Gradle execution, Android taps or physical-device test is involved.
`tools/tests/sketchub_import_ui_test.py` checks the UI wiring/resources separately
and must not be described as a runtime UI test.

Downloads are uniquely staged in app-private cache. Files stay owned by the
import sheet until dismissal AND completion of background reads; failed
extraction directories are also cleaned. Ordinary cancel/failure/success cleanup
is tested where it is JVM-testable; process death can still leave cache files.
The router limits a download to 2 GiB, aggregate streamed expanded data to 2 GiB,
50,000 entries, 64 archives and three nested wrapper levels. All archive entries
are path-checked and read/CRC-checked before routing. The source extractor uses
the same central-directory interpretation, not unreviewed local-header-only
entries (a local/central-name disagreement fixture is included). These limits intentionally
apply to Sketchub downloads, not to the block JSON size policy from task171.
Local SWB libraries retain an explicit copy/do-not-copy choice. Authentication,
API-key handling and the captcha flow are otherwise unchanged.
