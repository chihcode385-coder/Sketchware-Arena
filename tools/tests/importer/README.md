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
initializers, Long parameter precision, unsupported overloads, string templates
arbitrary Kotlin property expressions, interleaved init/field construction order,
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
