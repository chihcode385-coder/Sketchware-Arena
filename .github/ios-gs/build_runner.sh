#!/bin/bash
# Builds the app-independent iOS Runner executable (Flutter host app) with clang + ld64.lld, no Xcode/SDK.
# Usage: build_runner.sh <runner_dir> <Flutter.framework/Flutter> <out>
set -euo pipefail
RD=$(cd "$1" && pwd); FLB=$2; OUT=$3
pick(){ for c in "$@"; do command -v "$c" >/dev/null 2>&1 && { command -v "$c"; return; }; [ -x "$c" ] && { echo "$c"; return; }; done; return 1; }
CC=${CC:-$(pick clang /usr/lib/llvm-*/bin/clang)}
LD=${LD64:-$(pick ld64.lld ld64.lld-{21,20,19,18,17,16,15} /usr/lib/llvm-*/bin/ld64.lld)}
T=$(mktemp -d)
"$CC" -target arm64-apple-ios15.0 -Os -c "$RD/main.c" -o "$T/main.o"
"$LD" -execute -arch arm64 -platform_version ios 15.0 17.0 -o "$OUT" "$T/main.o" \
  "$RD/stubs/libSystem.tbd" "$RD/stubs/libobjc.tbd" "$RD/stubs/Foundation.framework/Foundation.tbd" \
  "$RD/stubs/UIKit.framework/UIKit.tbd" "$FLB" -rpath @executable_path/Frameworks -adhoc_codesign
rm -rf "$T"
