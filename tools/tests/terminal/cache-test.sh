#!/bin/bash
# Usage: cache-test.sh path/to/extracted/cache.sh
set -eu -o pipefail
CACHE=$(realpath "$1")
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
export SW_GRADLE_HOME="$TMP/shared/gradle" SW_PUB_CACHE="$TMP/shared/pub" SW_BUILD_CACHE="$TMP/shared/tasks"
export FLUTTER="$TMP/flutter"; mkdir -p "$FLUTTER/bin/internal" "$TMP/app" "$TMP/bin"
printf engine > "$FLUTTER/bin/internal/engine.version"
export CALLS="$TMP/calls"; : > "$CALLS"
cat > "$TMP/bin/flutter" <<'MOCK'
#!/bin/bash
printf '%s\n' "$*" >> "$CALLS"
[ ! -f online-only ] || [ "$*" != 'pub get --offline' ] || exit 1
mkdir -p .dart_tool "$PUB_CACHE/test-package"
printf '{"packages":[{"name":"p","rootUri":"file://%s/test-package"}]}' "$PUB_CACHE" > .dart_tool/package_config.json
printf lock > pubspec.lock
MOCK
chmod +x "$TMP/bin/flutter"; export PATH="$TMP/bin:$PATH"
step() { :; }; ok() { :; }; fail() { echo "$*" >&2; exit 1; }
export -f step ok fail
source "$CACHE"
GP="$SW_GRADLE_HOME/gradle.properties"
first=$(sha256sum "$GP"); touch -d '2020-01-01' "$GP"; stamp=$(stat -c %Y "$GP")
source "$CACHE"
[ "$first" = "$(sha256sum "$GP")" ] && [ "$stamp" = "$(stat -c %Y "$GP")" ] || { echo 'shared config changes on every run'; exit 1; }
cd "$TMP/app"; printf name:app > pubspec.yaml
sw_pub_get; [ "$(wc -l < "$CALLS")" = 1 ]
sw_pub_get; [ "$(wc -l < "$CALLS")" = 1 ]
printf changed >> pubspec.yaml
sw_pub_get; [ "$(wc -l < "$CALLS")" = 2 ]
rm -rf "$PUB_CACHE/test-package"
sw_pub_get; [ "$(wc -l < "$CALLS")" = 3 ]
printf sdk-changed >> "$FLUTTER/bin/internal/engine.version"
sw_pub_get; [ "$(wc -l < "$CALLS")" = 4 ]
touch online-only; printf new:dependency >> pubspec.yaml
sw_pub_get; [ "$(wc -l < "$CALLS")" = 6 ]
mkdir -p "$TMP/another"; cd "$TMP/another"; printf name:other > pubspec.yaml
sw_pub_get; [ "$(wc -l < "$CALLS")" = 7 ]
[ -d "$PUB_CACHE/test-package" ] && [ "$GRADLE_USER_HOME" = "$SW_GRADLE_HOME" ]
mkdir -p sketchware
cat > sketchware/configure_android.sh <<'MOCK'
#!/bin/bash
printf config >> configured
mkdir -p android/app/src/main
printf manifest > android/app/src/main/AndroidManifest.xml
MOCK
sw_configure_android; [ "$(cat configured)" = config ]
sw_configure_android; [ "$(cat configured)" = config ]
printf changed > sketchware/app_name
sw_configure_android; [ "$(cat configured)" = configconfig ]
rm android/app/src/main/AndroidManifest.xml
sw_configure_android; [ "$(cat configured)" = configconfigconfig ]
# Check content-stable replacement without sleeps.
printf same > original; touch -d '2020-01-01' original
printf same > incoming; sw_replace_if_changed incoming original
[ "$(stat -c %Y original)" = 1577836800 ]
printf change > incoming; sw_replace_if_changed incoming original
[ "$(cat original)" = change ]
echo 'PASS shared cache/stable config, unchanged resolution, manifest/SDK invalidation, missing packages, offline fallback, second project and Android configure skips'
