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
