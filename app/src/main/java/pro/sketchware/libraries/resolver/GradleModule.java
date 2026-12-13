package pro.sketchware.libraries.resolver;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Gradle Module Metadata (the {@code .module} file next to the POM): the variants of a library. Kotlin Multiplatform
 * and newer AndroidX libraries publish their real Android / JVM code in another module ({@code available-at}, e.g.
 * kotlinx-coroutines-core → kotlinx-coroutines-core-jvm) and declare dependency constraints the POM doesn't have.
 */
final class GradleModule {

    static final class Dependency {
        String group = "", module = "";
        String requires = "", strictly = "", prefer = "";
        boolean platform;
        final List<String[]> excludes = new ArrayList<>();

        String version() {
            if (!strictly.isEmpty()) return strictly;
            if (!requires.isEmpty()) return requires;
            return prefer;
        }
    }

    static final class Variant {
        String name = "";
        final Map<String, String> attributes = new HashMap<>();
        final List<Dependency> dependencies = new ArrayList<>();
        final List<Dependency> constraints = new ArrayList<>();
        /** {name, url} */
        final List<String[]> files = new ArrayList<>();
        /** {group, module, version} of the module that has this variant, or null */
        @Nullable
        String[] availableAt;
    }

    final List<Variant> variants = new ArrayList<>();

    static GradleModule parse(String json) throws Exception {
        GradleModule m = new GradleModule();
        JSONObject root = new JSONObject(json);
        JSONArray variants = root.optJSONArray("variants");
        if (variants == null) return m;
        for (int i = 0; i < variants.length(); i++) {
            JSONObject v = variants.getJSONObject(i);
            Variant variant = new Variant();
            variant.name = v.optString("name");
            JSONObject attrs = v.optJSONObject("attributes");
            if (attrs != null) {
                for (java.util.Iterator<String> it = attrs.keys(); it.hasNext(); ) {
                    String k = it.next();
                    variant.attributes.put(k, String.valueOf(attrs.opt(k)));
                }
            }
            JSONObject at = v.optJSONObject("available-at");
            if (at != null) {
                variant.availableAt = new String[]{at.optString("group"), at.optString("module"), at.optString("version")};
            }
            readDeps(v.optJSONArray("dependencies"), variant.dependencies);
            readDeps(v.optJSONArray("dependencyConstraints"), variant.constraints);
            JSONArray files = v.optJSONArray("files");
            if (files != null) {
                for (int f = 0; f < files.length(); f++) {
                    JSONObject file = files.getJSONObject(f);
                    variant.files.add(new String[]{file.optString("name"), file.optString("url")});
                }
            }
            m.variants.add(variant);
        }
        return m;
    }

    private static void readDeps(@Nullable JSONArray array, List<Dependency> out) {
        if (array == null) return;
        for (int i = 0; i < array.length(); i++) {
            JSONObject d = array.optJSONObject(i);
            if (d == null) continue;
            Dependency dep = new Dependency();
            dep.group = d.optString("group");
            dep.module = d.optString("module");
            JSONObject version = d.optJSONObject("version");
            if (version != null) {
                dep.requires = version.optString("requires");
                dep.strictly = version.optString("strictly");
                dep.prefer = version.optString("prefer");
            }
            JSONObject attrs = d.optJSONObject("attributes");
            if (attrs != null) {
                String category = attrs.optString("org.gradle.category");
                dep.platform = category.equals("platform") || category.equals("enforced-platform");
            }
            JSONArray excludes = d.optJSONArray("excludes");
            if (excludes != null) {
                for (int e = 0; e < excludes.length(); e++) {
                    JSONObject ex = excludes.optJSONObject(e);
                    if (ex != null) dep.excludes.add(new String[]{ex.optString("group", "*"), ex.optString("module", "*")});
                }
            }
            out.add(dep);
        }
    }

    /**
     * The variant an Android app uses: runtime before api, Android before JVM, release builds, libraries (no docs,
     * sources or platforms). Null when the library has no Android / JVM variant (e.g. a native-only KMP library).
     */
    @Nullable
    Variant select() {
        Variant best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Variant v : variants) {
            String usage = v.attributes.getOrDefault("org.gradle.usage", "");
            String category = v.attributes.getOrDefault("org.gradle.category", "library");
            String platform = v.attributes.get("org.jetbrains.kotlin.platform.type");
            String environment = v.attributes.get("org.gradle.jvm.environment");
            String buildType = v.attributes.get("com.android.build.api.attributes.BuildTypeAttr");
            String elements = v.attributes.get("org.gradle.libraryelements");
            if (!category.equals("library")) continue;
            if (v.attributes.containsKey("org.gradle.docstype")) continue;
            int score;
            switch (usage) {
                case "java-runtime", "kotlin-runtime", "java-runtime-jars" -> score = 20;
                case "java-api", "kotlin-api" -> score = 10;
                default -> {
                    continue;
                }
            }
            if (platform != null) {
                switch (platform) {
                    case "androidJvm" -> score += 8;
                    case "jvm" -> score += 4;
                    default -> {
                        continue; // common, native, js, wasm
                    }
                }
            } else {
                score += 2;
            }
            if ("android".equals(environment)) score += 3;
            else if ("standard-jvm".equals(environment)) score += 1;
            if ("release".equals(buildType)) score += 2;
            else if (buildType != null) score -= 6;
            if (elements != null && !elements.equals("jar") && !elements.equals("aar")) score -= 1;
            String name = v.name.toLowerCase(java.util.Locale.ROOT);
            if (name.contains("test") || name.contains("fixtures") || name.contains("sources")) score -= 15;
            if (score > bestScore) {
                bestScore = score;
                best = v;
            }
        }
        return best;
    }

    /** The dependency constraints of the platform variant (a BOM published with Gradle metadata). */
    List<Dependency> platformConstraints() {
        List<Dependency> out = new ArrayList<>();
        for (Variant v : variants) {
            String category = v.attributes.getOrDefault("org.gradle.category", "");
            if (category.equals("platform") || category.equals("enforced-platform")) {
                out.addAll(v.constraints);
                for (Dependency d : v.dependencies) out.add(d);
                break;
            }
        }
        return out;
    }
}
