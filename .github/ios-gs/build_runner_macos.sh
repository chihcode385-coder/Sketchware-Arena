#!/bin/bash
# Builds the app-independent macOS Runner executable (universal arm64 + x86_64) with clang + ld64.lld + llvm-lipo.
# Usage: build_runner_macos.sh <runner-macos dir> <FlutterMacOS.framework/Versions/A/FlutterMacOS> <out>
set -euo pipefail
RD=$(cd "$1" && pwd); FLB=$2; OUT=$3
pick(){ for c in "$@"; do command -v "$c" >/dev/null 2>&1 && { command -v "$c"; return; }; [ -x "$c" ] && { echo "$c"; return; }; done; return 1; }
CC=${CC:-$(pick clang /usr/lib/llvm-*/bin/clang)}
LD=${LD64:-$(pick ld64.lld ld64.lld-{21,20,19,18,17,16,15} /usr/lib/llvm-*/bin/ld64.lld)}
LIPO=${LIPO:-$(pick llvm-lipo llvm-lipo-{21,20,19,18,17,16,15} /usr/lib/llvm-*/bin/llvm-lipo)}
T=$(mktemp -d)
for a in arm64 x86_64; do
  "$CC" -target $a-apple-macos12.0 -Os -c "$RD/main.c" -o "$T/main-$a.o"
  "$LD" -execute -arch $a -platform_version macos 12.0 14.0 -o "$T/Runner-$a" "$T/main-$a.o" \
    "$RD/stubs/libSystem.tbd" "$RD/stubs/libobjc.tbd" "$RD/stubs/Foundation.tbd" "$RD/stubs/AppKit.tbd" "$FLB" \
    -rpath @executable_path/../Frameworks -adhoc_codesign
done
"$LIPO" -create "$T/Runner-arm64" "$T/Runner-x86_64" -output "$OUT"
rm -rf "$T"
