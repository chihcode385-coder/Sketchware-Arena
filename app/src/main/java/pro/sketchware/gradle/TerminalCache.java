package pro.sketchware.gradle;

/** Shared Ubuntu cache setup for Java/Kotlin Gradle, Flutter builds and Hot Reload. No per-project SDK copies. */
public final class TerminalCache {
    private TerminalCache() { }
    public static final String SHELL = """
            # Shared, persistent caches: retain existing /root caches from older builds.
            export GRADLE_USER_HOME="${SW_GRADLE_HOME:-/root/.gradle}"
            export PUB_CACHE="${SW_PUB_CACHE:-/root/.pub-cache}"
            export SW_BUILD_CACHE="${SW_BUILD_CACHE:-$GRADLE_USER_HOME/sketchware-build-cache}"
            mkdir -p "$GRADLE_USER_HOME/init.d" "$PUB_CACHE" "$SW_BUILD_CACHE" || fail "Cannot create shared build caches"
            sw_replace_if_changed() {
              if [ -f "$2" ] && cmp -s "$1" "$2"; then rm -f "$1"; else mv -f "$1" "$2"; fi
            }
            cat > "$GRADLE_USER_HOME/init.d/sketchware-cache.gradle.tmp.$$" <<'SW_GRADLE'
            // Shared task-output cache. Gradle validates task keys/inputs; app/build is NEVER shared between projects.
            gradle.startParameter.buildCacheEnabled = true
            gradle.settingsEvaluated { settings ->
                settings.buildCache {
                    local { directory = new File(System.getenv('SW_BUILD_CACHE') ?: new File(gradle.gradleUserHomeDir, 'sketchware-build-cache').path); enabled = true }
                }
            }
            SW_GRADLE
            sw_replace_if_changed "$GRADLE_USER_HOME/init.d/sketchware-cache.gradle.tmp.$$" "$GRADLE_USER_HOME/init.d/sketchware-cache.gradle"
            GP_SHARED="$GRADLE_USER_HOME/gradle.properties"
            { [ ! -f "$GP_SHARED" ] || sed '/^org.gradle.caching=/d;/^kotlin.incremental=/d' "$GP_SHARED"; } > "$GP_SHARED.tmp.$$"
            if [ -s "$GP_SHARED.tmp.$$" ] && [ -n "$(tail -c1 "$GP_SHARED.tmp.$$")" ]; then echo >> "$GP_SHARED.tmp.$$"; fi
            printf 'org.gradle.caching=true\\nkotlin.incremental=true\\n' >> "$GP_SHARED.tmp.$$"
            sw_replace_if_changed "$GP_SHARED.tmp.$$" "$GP_SHARED"
            ok "Shared Gradle dependencies: $GRADLE_USER_HOME; task cache: $SW_BUILD_CACHE; Pub: $PUB_CACHE"

            sw_pub_sum() {
              { printf '%s\\n' "$PUB_CACHE" "${FLUTTER:-}"; sha256sum pubspec.yaml pubspec.lock pubspec_overrides.yaml .dart_tool/package_config.json "${FLUTTER:-/opt/flutter}/bin/internal/engine.version" "${FLUTTER:-/opt/flutter}/bin/cache/flutter.version.json" 2>/dev/null || true; sw_pub_path_sum; } | sha256sum | cut -d' ' -f1
            }
            sw_pub_path_sum() {
              # Mutable path dependencies can change their own transitive dependencies without changing our lockfile.
              python3 -c 'import json,pathlib,urllib.parse,hashlib; p=pathlib.Path(".dart_tool/package_config.json").resolve(); d=json.loads(p.read_text()); roots=[pathlib.Path(urllib.parse.unquote(urllib.parse.urlparse(urllib.parse.urljoin(p.as_uri(),x["rootUri"])).path))/"pubspec.yaml" for x in d["packages"]]; print("".join(str(r)+hashlib.sha256(r.read_bytes()).hexdigest() for r in roots if r.is_file()))' 2>/dev/null || true
            }
            sw_pub_roots_exist() {
              command -v python3 >/dev/null 2>&1 || return 1
              python3 -c 'import json,pathlib,urllib.parse; p=pathlib.Path(".dart_tool/package_config.json").resolve(); d=json.loads(p.read_text()); assert all(pathlib.Path(urllib.parse.unquote(urllib.parse.urlparse(urllib.parse.urljoin(p.as_uri(),x["rootUri"])).path)).is_dir() for x in d["packages"])' >/dev/null 2>&1
            }
            sw_pub_get() {
              mkdir -p .sw-cache
              local sum; sum=$(sw_pub_sum)
              if [ -f .dart_tool/package_config.json ] && [ "$sum" = "$(cat .sw-cache/pub.stamp 2>/dev/null)" ] && sw_pub_roots_exist; then
                ok "Pub inputs unchanged; reusing package resolution"
                return 0
              fi
              step "Resolving packages from the shared Pub cache (network only if missing)"
              flutter pub get --offline || flutter pub get || return 1
              sw_pub_sum > .sw-cache/pub.stamp
            }
            sw_configure_android() {
              mkdir -p .sw-cache
              local sum
              sum=$(find sketchware -type f -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -d' ' -f1)
              if [ -f android/app/src/main/AndroidManifest.xml ] && [ "$sum" = "$(cat .sw-cache/android.stamp 2>/dev/null)" ]; then
                ok "Android runner configuration unchanged"
                return 0
              fi
              bash sketchware/configure_android.sh --no-ndk || return 1
              printf '%s\\n' "$sum" > .sw-cache/android.stamp
            }
            """;
}
