package pro.sketchware.importer;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;

/** One Activity -> Variables/events/MoreBlocks pipeline for pasted code, phone projects and GitHub ZIPs.
 * Unsupported statements fall back individually inside the converters; a Java parser fallback must NOT
 * disable native blocks for the whole Activity or mutate the next screen's conversion options.
 * No UI, network, project storage, or automatic source repair here. */
public final class ActivityImportPipeline {
    public static final String DESCRIPTION = "Structured Activity import: Variables / Activity events / MoreBlocks";

    private ActivityImportPipeline() { }

    public static final class Conversion {
        public final JavaLogicConverter.Result logic;
        public final boolean kotlin;
        public final String topLevelCode;
        public final List<String> topLevelImports;

        private Conversion(JavaLogicConverter.Result logic, boolean kotlin, SourceActivityConverter source) {
            this.logic = logic;
            this.kotlin = kotlin;
            topLevelCode = source == null ? null : source.topLevelCode;
            topLevelImports = source == null ? new ArrayList<>() : new ArrayList<>(source.topLevelImports);
        }

        /** Kotlin declarations outside the Activity must remain available to project and single-screen imports. */
        public String extrasSource(String targetPackage) {
            if (!kotlin || topLevelCode == null) return null;
            StringBuilder out = new StringBuilder("package ").append(targetPackage).append("\n\n");
            for (String imp : new LinkedHashSet<>(topLevelImports)) out.append("import ").append(imp).append('\n');
            return out.append('\n').append(topLevelCode).append('\n').toString();
        }
    }

    /** Same entry for activities discovered in a phone directory or an extracted repository ZIP. */
    public static Conversion convertFile(JavaLogicConverter.Context context, File source, String originalSimpleName)
            throws IOException, ConversionException {
        return convert(context, AndroidProjectScanner.readText(source), originalSimpleName,
                source.getName().endsWith(".kt"));
    }

    public static Conversion convert(JavaLogicConverter.Context context, String source, String originalSimpleName,
                                     boolean kotlin) throws ConversionException {
        if (kotlin) return structural(context, source, originalSimpleName, true);
        Exception javaFailure;
        try {
            return new Conversion(new JavaLogicConverter(copy(context)).convert(source, originalSimpleName), false, null);
        } catch (JavaLogicConverter.ConversionException | RuntimeException failed) {
            javaFailure = failed;
        }
        try {
            Conversion converted = structural(context, source, originalSimpleName, false);
            converted.logic.warnings.add(0, "Java parser fallback (" + describe(javaFailure)
                    + "): structured member import was used; only unsupported statements/members remain source");
            return converted;
        } catch (ConversionException failed) {
            ConversionException error = new ConversionException(describe(javaFailure) + "; structural fallback: " + failed.getMessage(), failed);
            error.addSuppressed(javaFailure);
            throw error;
        }
    }

    private static Conversion structural(JavaLogicConverter.Context context, String code, String name, boolean kotlin)
            throws ConversionException {
        SourceActivityConverter converter = new SourceActivityConverter(copy(context), kotlin);
        try {
            return new Conversion(converter.convert(code, name), kotlin, converter);
        } catch (SourceActivityConverter.ConversionException | RuntimeException failed) {
            throw new ConversionException(describe(failed), failed);
        }
    }

    private static String describe(Exception error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    /** The caller owns project-wide renames/settings; every parser attempt receives an independent snapshot. */
    private static JavaLogicConverter.Context copy(JavaLogicConverter.Context from) {
        JavaLogicConverter.Context to = new JavaLogicConverter.Context();
        to.activityName = from.activityName;
        to.targetPackage = from.targetPackage;
        to.convertBlocks = from.convertBlocks;
        to.views = new HashMap<>(from.views);
        to.classRenames = new HashMap<>(from.classRenames);
        to.fqcnRenames = new HashMap<>(from.fqcnRenames);
        to.layoutRenames = new HashMap<>(from.layoutRenames);
        to.screenNames = new HashSet<>(from.screenNames);
        to.packagesWithSources = new HashSet<>(from.packagesWithSources);
        return to;
    }

    public static final class ConversionException extends Exception {
        private ConversionException(String message, Exception cause) { super(message, cause); }
    }
}
