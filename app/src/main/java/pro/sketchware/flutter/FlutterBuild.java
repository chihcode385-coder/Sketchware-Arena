package pro.sketchware.flutter;

import android.app.Activity;
import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import a.a.a.wq;
import pro.sketchware.gradle.TerminalBuild;

/**
 * Flutter in the embedded Ubuntu terminal: installs the Flutter SDK (with the Android SDK) and builds the
 * generated Flutter project ({@link FlutterProject#projectDir}).
 * <p>
 * Google doesn't publish Android AOT compilers for ARM Linux hosts: debug (JIT) APKs build natively, release
 * APKs use a native ARM64 Android-target gen_snapshot for the exact engine when one is published
 * (github.com/ani1nonly/flutter-arm64-artifacts, checksum checked), otherwise Google's x86_64 one through qemu. The terminal also builds the web (opened in the browser by
 * {@link WebPreviewServer}), the Linux desktop (arm64) and, cross-compiled with MinGW-w64, the Windows desktop (x64,
 * official Windows engine + flutter_assets, no Windows needed; release: Windows' gen_snapshot.exe through Wine/box64)
 * targets.
 */
public final class FlutterBuild {

    public static final String FLUTTER_DIR = "/opt/flutter";
    /** Written by the setup script once the SDK is ready. */
    private static final String READY_MARKER = "opt/flutter/.sketchware-ready";
    private static final String SETUP_SCRIPT = "flutter-setup.sh";
    private static final String BUILD_SCRIPT = ".sketchware/flutter-build.sh";
    /** compileSdk of current Flutter templates (the Android Gradle Plugin downloads another one if needed). */
    private static final int COMPILE_SDK = 36;

    private FlutterBuild() {
    }

    private static File rootfs(Context context) {
        return new File(context.getFilesDir(), "ubuntu-rootfs");
    }

    /** The Ubuntu of the embedded terminal is installed. */
    public static boolean isUbuntuInstalled(Context context) {
        File rootfs = rootfs(context);
        return new File(rootfs, "usr/bin/bash").isFile() && new File(rootfs, "etc").isDirectory();
    }

    /** The Flutter SDK was installed by {@link #prepareSetup}. */
    public static boolean isFlutterInstalled(Context context) {
        File rootfs = rootfs(context);
        return new File(rootfs, READY_MARKER).isFile() && new File(rootfs, "opt/flutter/bin/flutter").isFile();
    }

    public static boolean isReady(Context context) {
        return isUbuntuInstalled(context) && isFlutterInstalled(context);
    }

    /**
     * Writes the setup script (Flutter SDK + Android SDK) to the shared storage.
     *
     * @return the command to run in the terminal
     */
    public static String prepareSetup() throws IOException {
        File dir = new File(wq.q(), "flutter");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
        File script = new File(dir, SETUP_SCRIPT);
        String content = header(dir.getAbsolutePath(), "flutter-setup", "Flutter setup") + TerminalBuild.TOOLCHAIN + FLUTTER_SDK
                + """

                step "Flutter is ready"
                flutter --version
                printf '\\nGo back to Sketchware Arena: your Flutter project is created there.\\n'
                """;
        Files.write(script.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return "clear; bash " + quote(script.getAbsolutePath());
    }

    /** Starts the setup in the terminal (the terminal installs Ubuntu first when needed, then runs it). */
    public static void launchSetup(Activity activity) throws IOException {
        TerminalBuild.launch(activity, prepareSetup());
    }

    /**
     * Writes the build script next to the Flutter project (plus Sketchware's ARM aapt2).
     *
     * @return the command to run in the terminal
     */
    public static String prepareBuild(String scId, String appName, File flutterDir, File aapt2) throws IOException {
        return prepareBuild(scId, appName, flutterDir, aapt2, pro.sketchware.gradle.GradleBuildMode.TARGET_ANDROID, false);
    }

    /**
     * @param target  {@code android} (APK), {@code web}, {@code linux} or {@code windows} (debug, cross-compiled):
     *                GradleBuildMode.TARGET_*
     * @param release release build (Android: APK; Windows: data/app.so compiled by Windows' gen_snapshot through Wine)
     */
    public static String prepareBuild(String scId, String appName, File flutterDir, File aapt2, String target,
                                      boolean release) throws IOException {
        File meta = new File(flutterDir, ".sketchware");
        if (!meta.isDirectory() && !meta.mkdirs()) throw new IOException("Can't create " + meta);
        if (aapt2 != null && aapt2.isFile()) {
            Files.copy(aapt2.toPath(), new File(meta, "aapt2").toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        File script = new File(flutterDir, BUILD_SCRIPT);
        String content = header(flutterDir.getAbsolutePath(), scId, appName)
                + "TARGET=" + quote(target == null ? "android" : target) + "\n"
                + "MODE=" + (release ? "release" : "debug") + "\n"
                + TerminalBuild.TOOLCHAIN + FLUTTER_SDK + BUILD;
        Files.write(script.toPath(), content.getBytes(StandardCharsets.UTF_8));
        //noinspection ResultOfMethodCallIgnored
        new File(flutterDir, FlutterProject.OUTPUT_APK).delete();
        //noinspection ResultOfMethodCallIgnored
        new File(flutterDir, FlutterProject.OUTPUT_LINUX).delete();
        //noinspection ResultOfMethodCallIgnored
        new File(flutterDir, FlutterProject.OUTPUT_WINDOWS).delete();
        //noinspection ResultOfMethodCallIgnored
        new File(flutterDir, ".sketchware/windows-x64.mode").delete();
        //noinspection ResultOfMethodCallIgnored
        new File(flutterDir, FlutterProject.OUTPUT_WEB + "/.sketchware-built").delete();
        return "clear; bash " + quote(script.getAbsolutePath());
    }

    static String header(String src, String scId, String appName) {
        return "#!/bin/bash\n"
                + "# Generated by Sketchware Arena: Flutter in the embedded Ubuntu terminal.\n"
                + "SRC=" + quote(src) + "\n"
                + "SC_ID=" + quote(scId) + "\n"
                + "APP_NAME=" + quote(appName == null ? scId : appName) + "\n"
                + "COMPILE_SDK=" + COMPILE_SDK + "\n"
                + """
                SDK=/opt/android-sdk
                FLUTTER=/opt/flutter
                WORK="/root/flutter-builds/$SC_ID"
                OUT="$SRC/.sketchware/terminal-output.apk"
                export DEBIAN_FRONTEND=noninteractive
                set -o pipefail

                step() { printf '\\n\\033[1;36m==> %s\\033[0m\\n' "$*"; }
                ok()   { printf '\\033[1;32m✓ %s\\033[0m\\n' "$*"; }
                fail() { printf '\\n\\033[1;31m✗ %s\\033[0m\\n' "$*"; exit 1; }

                step "Sketchware Arena · Flutter: $APP_NAME"
                [ -d "$SRC" ] || fail "Can't see $SRC from Ubuntu. Allow storage access for Sketchware Arena and try again."

                """;
    }

    /** Installs the Flutter SDK (stable) into /opt/flutter, first run only. */
    static final String FLUTTER_SDK = """

            # ---------------------------------------------------------------- Flutter SDK
            NEED=""
            for t in git xz:xz-utils zip unzip curl; do
              c=${t%%:*}; p=${t#*:}
              command -v "$c" >/dev/null 2>&1 || NEED="$NEED $p"
            done
            if [ -n "$NEED" ]; then
              step "Installing:$NEED (first time only)"
              apt-get update || { rm -rf /var/lib/apt/lists/partial/* /var/cache/apt/*.bin; apt-get update; } \\
                || fail "apt-get update failed (check the internet connection)"
              apt-get install -y $NEED ca-certificates || fail "apt-get install failed"
            fi
            # the SDK is a git checkout owned by another uid when the rootfs was extracted by Android
            git config --global --get-all safe.directory 2>/dev/null | grep -qx '\\*' \\
              || git config --global --add safe.directory '*'
            if [ ! -x "$FLUTTER/bin/flutter" ]; then
              step "Downloading the Flutter SDK, stable channel (first time only)"
              rm -rf "$FLUTTER"
              git clone --depth 1 -b stable https://github.com/flutter/flutter.git "$FLUTTER" \\
                || fail "Download of the Flutter SDK failed (check the internet connection)"
            fi
            export PATH="$FLUTTER/bin:$PATH"
            export FLUTTER_SUPPRESS_ANALYTICS=true
            export PUB_CACHE=/root/.pub-cache
            export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"
            if [ ! -f "$FLUTTER/.sketchware-ready" ]; then
              step "Preparing Flutter (downloads the Dart SDK and the Android engine, first time only)"
              flutter --disable-analytics >/dev/null 2>&1
              flutter config --no-analytics --android-sdk "$SDK" --jdk-dir "$JAVA_HOME" \\
                --no-enable-web --no-enable-linux-desktop >/dev/null 2>&1
              flutter precache --android || fail "flutter precache failed"
              yes | flutter doctor --android-licenses >/dev/null 2>&1
              touch "$FLUTTER/.sketchware-ready"
            fi
            ok "Flutter: $FLUTTER"
            """;

    /** Builds the generated project in $WORK and copies the APK to $OUT. */
    private static final String BUILD = """

            # ---------------------------------------------------------------- project
            step "Syncing the project to $WORK"
            mkdir -p "$WORK"
            # android/, build/ and .dart_tool/ only exist in $WORK (created by flutter create / flutter build).
            # Imported Flutter projects (sketchware/keep_android) bring their own android/ folder.
            ANDROID_EXCLUDES=(--exclude '/android')
            if [ -f "$SRC/sketchware/keep_android" ]; then
              ANDROID_EXCLUDES=(--exclude '/android/.gradle' --exclude '/android/build' --exclude '/android/app/build' \\
                --exclude '/android/local.properties' --exclude '/android/.kotlin')
            fi
            # runners of other platforms added by flutter create (web, linux) are kept in $WORK
            for p in web linux windows macos ios; do
              [ -d "$SRC/$p" ] || ANDROID_EXCLUDES+=(--exclude "/$p")
            done
            rsync -a --delete "${ANDROID_EXCLUDES[@]}" --exclude '/build' --exclude '/.dart_tool' --exclude '/.sketchware' \\
              --exclude '/.flutter-plugins*' --exclude '/.metadata' "$SRC/" "$WORK/" || fail "rsync failed"
            cd "$WORK" || fail "cd failed"
            # Gradle in English (an Arabic/Persian locale of the phone breaks the build) and without a daemon
            export JAVA_OPTS='-Xmx1536m -Dfile.encoding=UTF-8 -Duser.country -Duser.language=en -Duser.variant'
            export GRADLE_OPTS="$JAVA_OPTS"

            # ---------------------------------------------------------------- web / Linux desktop
            eval "$(grep -E '^(ORG|NAME)=' sketchware/configure_android.sh 2>/dev/null)"
            # flutter create adds the runner of a platform the project doesn't have yet (nothing else is changed)
            add_platform() {
              [ -d "$1" ] && return 0
              local had_test=0
              [ -f test/widget_test.dart ] && had_test=1
              step "Adding the $1 runner (flutter create --platforms $1)"
              flutter create --org "${ORG:-com.sketchware}" --project-name "${NAME:-app}" --platforms "$1" --no-pub . \\
                || fail "flutter create failed"
              [ $had_test = 1 ] || rm -f test/widget_test.dart
            }
            if [ "$TARGET" = web ]; then
              flutter config --enable-web >/dev/null 2>&1
              add_platform web
              step "flutter pub get"
              flutter pub get || fail "flutter pub get failed (see the log above)"
              step "Building for the web: flutter build web --release (the first build downloads the web SDK)"
              flutter build web --release || fail "Flutter web build failed (see the log above)"
              WEB_OUT="$SRC/.sketchware/web"
              rm -rf "$WEB_OUT"
              mkdir -p "$WEB_OUT" || fail "Can't create $WEB_OUT"
              cp -r build/web/. "$WEB_OUT/" || fail "Can't copy the web build to $WEB_OUT"
              date +%s > "$WEB_OUT/.sketchware-built"
              ok "Web build ready: $WEB_OUT"
              printf '\\nGo back to Sketchware Arena: it opens the app in the browser.\\n'
              exit 0
            fi
            if [ "$TARGET" = linux ]; then
              NEED=""
              for t in clang cmake ninja:ninja-build pkg-config; do
                c=${t%%:*}; p=${t#*:}
                command -v "$c" >/dev/null 2>&1 || NEED="$NEED $p"
              done
              for p in libgtk-3-dev liblzma-dev; do
                dpkg -s "$p" >/dev/null 2>&1 || NEED="$NEED $p"
              done
              if [ -n "$NEED" ]; then
                step "Installing the Linux desktop toolchain:$NEED (first time only)"
                apt-get update || fail "apt-get update failed (check the internet connection)"
                apt-get install -y $NEED || fail "apt-get install failed"
                apt-get install -y libstdc++-12-dev >/dev/null 2>&1 || true
              fi
              flutter config --enable-linux-desktop >/dev/null 2>&1
              add_platform linux
              step "flutter pub get"
              flutter pub get || fail "flutter pub get failed (see the log above)"
              step "Building the Linux desktop app: flutter build linux --release"
              flutter build linux --release || fail "Flutter Linux build failed (see the log above)"
              BUNDLE=$(ls -d build/linux/*/release/bundle 2>/dev/null | head -1)
              [ -d "$BUNDLE" ] || fail "No Linux bundle was produced"
              ARCH=$(basename "$(dirname "$(dirname "$BUNDLE")")")
              LINUX_OUT="$SRC/.sketchware/linux-bundle.tar.gz"
              tar czf "$LINUX_OUT" -C "$BUNDLE" . || fail "Can't write $LINUX_OUT"
              ok "Linux app ready ($ARCH): $LINUX_OUT"
              printf '\\nRun it on a %s Linux PC: tar xzf linux-bundle.tar.gz && ./%s\\n' "$ARCH" "${NAME:-app}"
              printf 'Go back to Sketchware Arena to save or share it.\\n'
              exit 0
            fi

            # ---------------------------------------------------------------- Windows desktop (experimental)
            # Flutter only builds Windows apps on Windows. Here only the pieces a Windows app needs: the official
            # Windows engine (flutter_windows.dll, debug = JIT), the C++ runner cross-compiled with MinGW-w64 and
            # flutter_assets (kernel_blob.bin) from `flutter build bundle`. No Windows, Visual Studio or Windows SDK.
            # Release (AOT, data/app.so) needs Windows' gen_snapshot: GitHub Actions builds it.
            win_zipget() {
              # win_zipget URL DEST MEMBER... : extracts members of a remote zip with HTTP ranges (skips the big .pdb)
              python3 - "$@" <<'PY'
            import sys, os, zipfile, fnmatch, urllib.request
            url, dest, pats = sys.argv[1], sys.argv[2], sys.argv[3:]
            class Remote:
                def __init__(self, u):
                    self.u, self.p, self.bs, self.b = u, 0, 0, b''
                    self.n = int(urllib.request.urlopen(urllib.request.Request(u, method='HEAD'), timeout=60).headers['Content-Length'])
                def seekable(self): return True
                def tell(self): return self.p
                def seek(self, o, w=0):
                    self.p = o if w == 0 else (self.p + o if w == 1 else self.n + o)
                    return self.p
                def read(self, k=-1):
                    if k is None or k < 0: k = self.n - self.p
                    k = min(k, self.n - self.p)
                    if k <= 0: return b''
                    if not (self.bs <= self.p and self.p + k <= self.bs + len(self.b)):
                        end = min(self.n, self.p + max(k, 4 << 20)) - 1
                        req = urllib.request.Request(self.u, headers={'Range': 'bytes=%d-%d' % (self.p, end)})
                        for attempt in range(3):
                            try:
                                self.b = urllib.request.urlopen(req, timeout=120).read(); break
                            except Exception:
                                if attempt == 2: raise
                        self.bs = self.p
                    d = self.b[self.p - self.bs:self.p - self.bs + k]
                    self.p += len(d)
                    return d
            z = zipfile.ZipFile(Remote(url))
            os.makedirs(dest, exist_ok=True)
            for i in z.infolist():
                if any(fnmatch.fnmatch(i.filename, p) for p in pats):
                    z.extract(i, dest)
                    print('  ' + i.filename)
            PY
            }

            # Release (data/app.so): Dart's AOT compiler for Windows (gen_snapshot) only exists as a Windows program. It
            # runs through Wine (x86_64 build by Kron4ek; on ARM through box64), the rest is `flutter assemble`, exactly
            # like `flutter build windows`.
            WIN_WINE_VER=11.23
            WIN_WINE_DIR=/opt/sketchware-wine
            win_setup_wine() {
              local url tmp sum
              if [ ! -x "$WIN_WINE_DIR/bin/wine" ]; then
                step "Downloading Wine $WIN_WINE_VER (runs Windows' release compiler; about 95 MB, first time only)"
                url="https://github.com/Kron4ek/Wine-Builds/releases/download/$WIN_WINE_VER"
                tmp=$(mktemp -d)
                curl -fL --retry 2 -o "$tmp/wine.tar.xz" "$url/wine-$WIN_WINE_VER-amd64-wow64.tar.xz" || { rm -rf "$tmp"; return 1; }
                sum=$(curl -fsL --retry 2 "$url/sha256sums.txt" | grep "wine-$WIN_WINE_VER-amd64-wow64.tar.xz" | cut -d' ' -f1)
                if [ -n "$sum" ] && [ "$sum" != "$(sha256sum "$tmp/wine.tar.xz" | cut -d' ' -f1)" ]; then
                  echo "! The checksum of Wine doesn't match"; rm -rf "$tmp"; return 1
                fi
                command -v xz >/dev/null 2>&1 || apt-get install -y xz-utils >/dev/null 2>&1
                rm -rf "$WIN_WINE_DIR.tmp"; mkdir -p "$WIN_WINE_DIR.tmp"
                tar xJf "$tmp/wine.tar.xz" -C "$WIN_WINE_DIR.tmp" --strip-components=1 || { rm -rf "$tmp" "$WIN_WINE_DIR.tmp"; return 1; }
                rm -rf "$tmp" "$WIN_WINE_DIR"; mv "$WIN_WINE_DIR.tmp" "$WIN_WINE_DIR" || return 1
              fi
              WINE_RUN=("$WIN_WINE_DIR/bin/wine")
              case "$(uname -m)" in
                aarch64|arm64)
                  if ! command -v box64 >/dev/null 2>&1; then
                    step "Installing box64 (runs x86_64 Wine on ARM, first time only)"
                    apt-get install -y box64 || { apt-get update && apt-get install -y box64; } || return 1
                  fi
                  WINE_RUN=(box64 "$WIN_WINE_DIR/bin/wine") ;;
              esac
              export WINEPREFIX="$FLUTTER/bin/cache/sketchware-wineprefix" WINEDEBUG=-all
              export WINEDLLOVERRIDES="mscoree=;mshtml=;winemenubuilder.exe=d"
              if [ ! -f "$WINEPREFIX/system.reg" ]; then
                step "Preparing Wine (first time only, can take a few minutes)"
                "${WINE_RUN[@]}" wineboot -i >/dev/null 2>&1
                "${WINE_RUN[@]/%wine/wineserver}" -w >/dev/null 2>&1
                [ -f "$WINEPREFIX/system.reg" ] || { echo "! Wine didn't start"; return 1; }
              fi
              return 0
            }

            # win_release_engine ENGINE BASE: release engine + gen_snapshot (through Wine) where flutter assemble looks
            win_release_engine() {
              local E="$1" base="$2" tmp R
              ENGR="$FLUTTER/bin/cache/artifacts/engine/sketchware-windows-x64-release"
              if [ "$(cat "$ENGR/engine.version" 2>/dev/null)" != "$E" ]; then
                step "Downloading the release Windows engine of Flutter (engine ${E:0:10}, about 15 MB, first time only)"
                rm -rf "$ENGR"; tmp="$ENGR.tmp"; rm -rf "$tmp"; mkdir -p "$tmp"
                win_zipget "$base/windows-x64-release/windows-x64-flutter.zip" "$tmp" 'flutter_windows.dll' \\
                  'flutter_windows.dll.lib' 'flutter_windows.dll.exp' '*.h' 'gen_snapshot.exe' || return 1
                [ -f "$tmp/flutter_windows.dll" ] && [ -f "$tmp/gen_snapshot.exe" ] || return 1
                echo "$E" > "$tmp/engine.version"
                mv "$tmp" "$ENGR" || return 1
              fi
              win_setup_wine || return 1
              # On Linux, flutter assemble takes engine/windows-x64-release/gen_snapshot (no .exe): a wrapper that
              # converts the paths to Wine's Z: drive
              R="$FLUTTER/bin/cache/artifacts/engine/windows-x64-release"
              mkdir -p "$R"
              cp -f "$ENGR"/flutter_windows.dll "$ENGR"/flutter_windows.dll.lib "$ENGR"/flutter_windows.dll.exp "$ENGR"/*.h "$R/" \\
                2>/dev/null
              [ -f "$R/flutter_windows.dll.pdb" ] || : > "$R/flutter_windows.dll.pdb"
              { declare -p WINE_RUN; echo "export WINEPREFIX=$(printf '%q' "$WINEPREFIX")"
                echo "EXE=$(printf '%q' "$ENGR/gen_snapshot.exe")"; } > "$R/gen_snapshot.env"
              cat > "$R/gen_snapshot" <<'GENSNAPSHOT'
            #!/bin/bash
            # Sketchware Arena: Windows' gen_snapshot.exe through Wine (Google ships it for Windows only)
            . "$(dirname "$0")/gen_snapshot.env"
            export WINEDEBUG=-all WINEDLLOVERRIDES="mscoree=;mshtml=;winemenubuilder.exe=d"
            args=()
            for a in "$@"; do
              case "$a" in
                /*) a="Z:${a//\\//\\\\}" ;;
                --*=/*) v="${a#*=}"; a="${a%%=*}=Z:${v//\\//\\\\}" ;;
              esac
              args+=("$a")
            done
            exec "${WINE_RUN[@]}" "$EXE" "${args[@]}"
            GENSNAPSHOT
              chmod +x "$R/gen_snapshot"
              # quick check: it must run (prints its version)
              if ! "$R/gen_snapshot" --version >/dev/null 2>&1 && ! "$R/gen_snapshot" --help >/dev/null 2>&1; then
                echo "! Windows' gen_snapshot doesn't run through Wine here"
                return 1
              fi
              ok "Release compiler: Windows' gen_snapshot.exe through ${WINE_RUN[0]##*/}"
              return 0
            }

            windows_build() {
              local cxx=x86_64-w64-mingw32-g++-posix windres=x86_64-w64-mingw32-windres NEED="" t
              command -v "$cxx" >/dev/null 2>&1 || NEED="$NEED g++-mingw-w64-x86-64-posix"
              command -v "$windres" >/dev/null 2>&1 || NEED="$NEED binutils-mingw-w64-x86-64"
              for t in zip unzip python3 curl; do command -v "$t" >/dev/null 2>&1 || NEED="$NEED $t"; done
              if [ -n "$NEED" ]; then
                step "Installing the Windows cross-compiler (MinGW-w64):$NEED (first time only)"
                apt-get update || fail "apt-get update failed (check the internet connection)"
                apt-get install -y $NEED || fail "apt-get install failed"
              fi
              flutter config --enable-windows-desktop >/dev/null 2>&1
              add_platform windows
              step "flutter pub get"
              flutter pub get || fail "flutter pub get failed (see the log above)"

              local E base ENG WRAP HOSTENG tmp
              E=$(tr -d '[:space:]' < "$FLUTTER/bin/cache/engine.stamp" 2>/dev/null)
              [ -n "$E" ] || E=$(tr -d '[:space:]' < "$FLUTTER/bin/internal/engine.version" 2>/dev/null)
              [ -n "$E" ] || fail "Can't find the Flutter engine version"
              base="https://storage.googleapis.com/flutter_infra_release/flutter/$E"
              ENG="$FLUTTER/bin/cache/artifacts/engine/sketchware-windows-x64-debug"
              WRAP="$ENG/cpp_client_wrapper"
              HOSTENG="$FLUTTER/bin/cache/artifacts/engine/windows-x64"
              if [ "$(cat "$ENG/engine.version" 2>/dev/null)" != "$E" ]; then
                step "Downloading the Windows engine of Flutter (engine ${E:0:10}, about 25 MB, first time only)"
                rm -rf "$ENG"; tmp="$ENG.tmp"; rm -rf "$tmp"; mkdir -p "$tmp"
                win_zipget "$base/windows-x64-debug/windows-x64-flutter.zip" "$tmp" 'flutter_windows.dll' '*.h' \\
                  || fail "Can't download the Windows engine"
                win_zipget "$base/windows-x64/artifacts.zip" "$tmp/host" 'icudtl.dat' '*isolate_snapshot*' \\
                  || fail "Can't download the Windows engine artifacts"
                curl -fsL --retry 2 -o "$tmp/wrapper.zip" "$base/windows-x64/flutter-cpp-client-wrapper.zip" \\
                  && unzip -qo "$tmp/wrapper.zip" -d "$tmp" && rm -f "$tmp/wrapper.zip" \\
                  || fail "Can't download the Flutter C++ wrapper"
                [ -f "$tmp/flutter_windows.dll" ] && [ -f "$tmp/host/icudtl.dat" ] || fail "The Windows engine is incomplete"
                echo "$E" > "$tmp/engine.version"
                mv "$tmp" "$ENG" || fail "Can't install the Windows engine"
              fi
              # `flutter build bundle --target-platform windows-x64` takes the JIT snapshots of the Windows engine
              mkdir -p "$HOSTENG"
              cp -f "$ENG"/host/* "$HOSTENG/" 2>/dev/null
              [ -d "$HOSTENG/cpp_client_wrapper" ] || cp -r "$WRAP" "$HOSTENG/" 2>/dev/null

              local WMODE=debug DLL="$ENG/flutter_windows.dll" ASSETS=build/flutter_assets APPSO="" ENGR="" DFLAGS=() f
              if [ "$MODE" = release ]; then
                if win_release_engine "$E" "$base"; then
                  WMODE=release
                else
                  printf '\\n\\033[1;33m! The release compiler (Windows gen_snapshot through Wine) is not available here: building\\n'
                  printf '  a debug app instead. GitHub Actions builds the release one.\\033[0m\\n'
                fi
              fi
              if [ "$WMODE" = release ]; then
                DLL="$ENGR/flutter_windows.dll"
                for f in $(cat sketchware/build_flags 2>/dev/null); do
                  case "$f" in
                    --obfuscate) DFLAGS+=(-dDartObfuscation=true) ;;
                    --split-debug-info=*) DFLAGS+=("-dSplitDebugInfo=${f#*=}") ;;
                  esac
                done
                step "Compiling the Dart code for release (AOT, the compiler runs through Wine and takes a while)"
                rm -rf build/windows-release-assemble
                flutter assemble --no-version-check --output=build/windows-release-assemble -dTargetPlatform=windows-x64 \\
                  -dBuildMode=release -dTargetFile=lib/main.dart -dTreeShakeIcons=true -dTrackWidgetCreation=false \\
                  "${DFLAGS[@]}" release_bundle_windows-x64_assets || fail "The release build of the Dart code failed (see the log above)"
                ASSETS=build/windows-release-assemble/flutter_assets
                APPSO=build/windows-release-assemble/windows/app.so
                [ -s "$APPSO" ] || fail "No app.so was produced"
              else
                step "Compiling the Dart code: flutter build bundle --debug --target-platform windows-x64"
                rm -rf build/flutter_assets
                flutter build bundle --debug --target-platform windows-x64 || fail "flutter build bundle failed (see the log above)"
                [ -f build/flutter_assets/kernel_blob.bin ] || fail "No kernel_blob.bin was produced"
              fi

              local OUTD=build/windows-mingw SHIM BIN VER VNUM M m p b objs="" s o
              rm -rf "$OUTD"; mkdir -p "$OUTD/obj" "$OUTD/Release/data" "$OUTD/shim"
              SHIM="$OUTD/shim"
              BIN=$(sed -n 's/^ *set(BINARY_NAME "\\(.*\\)")/\\1/p' windows/CMakeLists.txt | head -1)
              [ -n "$BIN" ] || BIN="${NAME:-app}"
              VER=$(sed -n 's/^version: *\\([^ ]*\\).*/\\1/p' pubspec.yaml | head -1); [ -n "$VER" ] || VER=1.0.0+1
              VNUM=${VER%%+*}; b=${VER#*+}; [ "$b" = "$VER" ] && b=0
              IFS=. read -r M m p <<< "$VNUM"
              printf '#include <winresrc.h>\\n#ifndef IDC_STATIC\\n#define IDC_STATIC (-1)\\n#endif\\n' > "$SHIM/winres.h"
              printf '#pragma once\\n#ifndef UNICODE_STRING_MAX_CHARS\\n#define UNICODE_STRING_MAX_CHARS 32767\\n#endif\\n' > "$SHIM/compat.h"
              local CXXFLAGS=(-std=c++17 -O2 -DNDEBUG -DUNICODE -D_UNICODE -DNOMINMAX
                "-DFLUTTER_VERSION=\\"$VER\\"" "-DFLUTTER_VERSION_MAJOR=${M:-1}" "-DFLUTTER_VERSION_MINOR=${m:-0}"
                "-DFLUTTER_VERSION_PATCH=${p:-0}" "-DFLUTTER_VERSION_BUILD=${b:-0}"
                -include "$SHIM/compat.h" -I"$SHIM" -Iwindows -Iwindows/runner -Iwindows/flutter -I"$ENG" -I"$WRAP/include" -I"$WRAP")
              cc_one() { # cc_one SOURCE OBJECT EXTRA_FLAGS...
                local src="$1" obj="$2"; shift 2
                "$cxx" "${CXXFLAGS[@]}" "$@" -c "$src" -o "$obj"
              }

              # native plugins: each one is compiled with the same flags; one that doesn't build is left out
              local plugins="" pname ppath inc fn stubs="$OUTD/plugin_stubs.cc" pobjs dropped=""
              : > "$stubs"
              plugins=$(python3 - <<'PY'
            import json
            try:
                d = json.load(open('.flutter-plugins-dependencies'))
                for p in d.get('plugins', {}).get('windows', []):
                    if p.get('native_build', True) and not p.get('ffi_plugin', False):
                        print(p['name'] + '\\t' + p['path'])
            except Exception:
                pass
            PY
            )
              if [ -n "$plugins" ]; then step "Compiling the Windows code of the plugins"; fi
              while IFS=$'\\t' read -r pname ppath; do
                [ -n "$pname" ] || continue
                CXXFLAGS+=(-I"$ppath/windows/include")
                pobjs=""; local okp=1
                while IFS= read -r s; do
                  o="$OUTD/obj/plugin_${pname}_$(basename "$s").o"
                  if cc_one "$s" "$o" -DFLUTTER_PLUGIN_IMPL -I"$ppath/windows/include" -I"$ppath/windows" 2>"$OUTD/plugin_$pname.log"; then
                    pobjs="$pobjs $o"
                  else okp=0; break; fi
                done < <(find "$ppath/windows" \\( -name test -o -name tests \\) -prune -o -type f \\( -name '*.cpp' -o -name '*.cc' \\) -print)
                if [ $okp = 1 ] && [ -n "$pobjs" ]; then
                  objs="$objs$pobjs"; echo "  $pname"
                else
                  echo "! $pname: its Windows code doesn't build with MinGW (left out: $OUTD/plugin_$pname.log)"
                  dropped="$dropped $pname"
                  for inc in $(grep -rl 'RegisterWithRegistrar' "$ppath/windows/include" 2>/dev/null); do
                    for fn in $(grep -o '[A-Za-z0-9_]*RegisterWithRegistrar' "$inc" | sort -u); do
                      { echo "#define FLUTTER_PLUGIN_IMPL"; echo "#include \\"$inc\\""
                        echo "void $fn(FlutterDesktopPluginRegistrarRef) {}"; } >> "$stubs"
                    done
                  done
                fi
              done <<< "$plugins"

              step "Cross-compiling the Windows runner ($BIN.exe) with MinGW-w64"
              for s in windows/runner/*.cpp windows/flutter/generated_plugin_registrant.cc \\
                       "$WRAP"/core_implementations.cc "$WRAP"/standard_codec.cc "$WRAP"/plugin_registrar.cc \\
                       "$WRAP"/flutter_engine.cc "$WRAP"/flutter_view_controller.cc; do
                [ -f "$s" ] || continue
                o="$OUTD/obj/$(basename "$s").o"
                # plugins are linked into the exe (not DLLs): their functions aren't imported
                cc_one "$s" "$o" -DFLUTTER_PLUGIN_IMPL || fail "Can't compile $s (see the log above)"
                objs="$objs $o"
              done
              if [ -s "$stubs" ]; then
                cc_one "$stubs" "$OUTD/obj/plugin_stubs.o" || fail "Can't compile the plugin stubs"
                objs="$objs $OUTD/obj/plugin_stubs.o"
              fi
              # resources: icon + version (Runner.rc) and the manifest (DPI awareness), with forward slashes
              {
                echo "#define FLUTTER_VERSION \\"$VER\\""
                echo "#define FLUTTER_VERSION_MAJOR ${M:-1}"; echo "#define FLUTTER_VERSION_MINOR ${m:-0}"
                echo "#define FLUTTER_VERSION_PATCH ${p:-0}"; echo "#define FLUTTER_VERSION_BUILD ${b:-0}"
                sed -e 's#\\\\\\\\#/#g' windows/runner/Runner.rc
                echo '1 24 "runner.exe.manifest"'
              } > windows/runner/sketchware-runner.rc
              (cd windows/runner && "$windres" -I"../../$SHIM" -I. -O coff sketchware-runner.rc -o "../../$OUTD/obj/runner_res.o") \\
                && objs="$objs $OUTD/obj/runner_res.o" || echo "! The icon/version resources didn't compile (the app works without them)"
              rm -f windows/runner/sketchware-runner.rc
              # shellcheck disable=SC2086
              "$cxx" -o "$OUTD/Release/$BIN.exe" $objs "$DLL" -municode -mwindows \\
                -static -static-libgcc -static-libstdc++ -ldwmapi -lshell32 -luser32 -lgdi32 -lole32 -loleaut32 -luuid \\
                -lshlwapi -ladvapi32 -lcomdlg32 -lversion -lwinmm -lws2_32 -lbcrypt -lcrypt32 -lsetupapi \\
                || fail "Linking $BIN.exe failed (see the log above)"
              x86_64-w64-mingw32-strip "$OUTD/Release/$BIN.exe" 2>/dev/null

              cp -f "$DLL" "$OUTD/Release/" || fail "Can't copy flutter_windows.dll"
              cp -f "$ENG/host/icudtl.dat" "$OUTD/Release/data/" || fail "Can't copy icudtl.dat"
              cp -r "$ASSETS" "$OUTD/Release/data/flutter_assets" || fail "Can't copy flutter_assets"
              [ -n "$APPSO" ] && { cp -f "$APPSO" "$OUTD/Release/data/app.so" || fail "Can't copy app.so"; }
              WIN_OUT="$SRC/.sketchware/windows-x64.zip"
              rm -f "$WIN_OUT"
              echo "$WMODE" > "$SRC/.sketchware/windows-x64.mode"
              (cd "$OUTD/Release" && zip -qr -X "$WIN_OUT.tmp" .) && mv -f "$WIN_OUT.tmp" "$WIN_OUT" || fail "Can't write $WIN_OUT"
              ok "Windows app ready (x64, $WMODE): $WIN_OUT ($(du -h "$WIN_OUT" | cut -f1))"
              [ -n "$dropped" ] && echo "! Plugins left out (their features won't work on Windows):$dropped"
              printf '\\nUnzip it on a Windows 10/11 PC (x64) and run %s.exe.\\n' "$BIN"
              [ "$WMODE" = debug ] && printf 'Debug build (JIT): it starts a bit slower than a release build.\\n'
              printf 'Go back to Sketchware Arena to save or share it.\\n'
            }
            if [ "$TARGET" = windows ]; then
              windows_build
              exit 0
            fi

            bash sketchware/configure_android.sh --no-ndk || fail "flutter create failed"
            echo "sdk.dir=$SDK" > android/local.properties
            echo "flutter.sdk=$FLUTTER" >> android/local.properties
            P=android/gradle.properties
            touch "$P"
            sed -i '/^org.gradle.jvmargs/d;/^android.aapt2FromMavenOverride/d;/^kotlin.compiler.execution.strategy/d;/^org.gradle.daemon/d' "$P"
            if [ -n "$(tail -c1 "$P")" ]; then echo >> "$P"; fi
            {
              echo "org.gradle.jvmargs=$JAVA_OPTS"
              echo "org.gradle.daemon=false"
              echo "kotlin.compiler.execution.strategy=in-process"
              [ -x "$SDK/sketchware/aapt2" ] && echo "android.aapt2FromMavenOverride=$SDK/sketchware/aapt2"
            } >> "$P"

            step "flutter pub get"
            flutter pub get || fail "flutter pub get failed (see the log above)"

            if [ -s sketchware/build_flags ] && [ "$MODE" != release ]; then
              echo "Code shrinking: obfuscation ($(cat sketchware/build_flags)) applies to release builds"
            fi
            # The Android NDK only exists for x86_64 Linux: its llvm-strip (used by Gradle to strip the native
            # libraries) can't run on this ARM host. It's replaced by a wrapper that uses the host's strip, or
            # copies the library unchanged.
            fix_ndk_strip() {
              case "$(uname -m)" in aarch64|arm*) ;; *) return 1 ;; esac
              local fixed=1 b s
              for b in "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin; do
                [ -d "$b" ] || continue
                s="$b/llvm-strip"
                grep -qs 'Sketchware Arena' "$s" && continue
                [ -e "$s" ] && "$s" --version >/dev/null 2>&1 && continue
                command -v strip >/dev/null 2>&1 || apt-get install -y binutils >/dev/null 2>&1 || true
                [ -e "$s" ] && mv -f "$s" "$s.x86_64"
                cat > "$s" <<'STRIP'
            #!/bin/bash
            # Sketchware Arena: the NDK's llvm-strip is an x86_64 program that can't run on this ARM host.
            # Strips with the host's strip (same options) or copies the library unchanged.
            out=; prev=
            for a in "$@"; do [ "$prev" = "-o" ] && out=$a; prev=$a; done
            in=${!#}
            if command -v strip >/dev/null 2>&1 && strip "$@" 2>/dev/null; then exit 0; fi
            if [ -n "$out" ] && [ "$out" != "$in" ]; then cp -f "$in" "$out"; exit $?; fi
            exit 0
            STRIP
                chmod +x "$s"
                echo "NDK strip tool replaced for this ARM host: $s"
                fixed=0
              done
              return $fixed
            }
            fix_ndk_strip

            # Google publishes no Android AOT compiler (gen_snapshot) for ARM Linux hosts. First choice: a native ARM64,
            # Android-target build of it for the exact engine (github.com/ani1nonly/flutter-arm64-artifacts, glibc,
            # sha256 checked); otherwise Google's x86_64 one through qemu (slow, but compiled exactly like on a PC).
            AOT_VIA=qemu
            setup_native_aot() {
              local engine="$1" dir="$2" store tag url tmp rc missing
              store="$FLUTTER/bin/cache/artifacts/engine/sketchware-arm64-android-release"
              missing="$store/.missing-$engine"
              mkdir -p "$store"
              if [ ! -x "$store/gen_snapshot" ] || [ "$(tr -d '[:space:]' < "$store/engine.version" 2>/dev/null)" != "$engine" ]; then
                # no native build for this engine (checked less than 12 hours ago): qemu, without asking again
                if [ -f "$missing" ] && [ -n "$(find "$missing" -mmin -720 2>/dev/null)" ]; then return 1; fi
                tag=$(sed -n 's/.*"frameworkVersion"[[:space:]]*:[[:space:]]*"\\([^"]*\\)".*/\\1/p' \\
                  "$FLUTTER/bin/cache/flutter.version.json" 2>/dev/null | head -1)
                [ -n "$tag" ] || tag=$(tr -d '[:space:]' < "$FLUTTER/version" 2>/dev/null)
                [ -n "$tag" ] || tag=$(git -C "$FLUTTER" describe --tags --abbrev=0 2>/dev/null)
                if [ -z "$tag" ]; then touch "$missing"; return 1; fi
                step "Looking for a native ARM64 release compiler for Flutter $tag (engine ${engine:0:10})"
                url="https://github.com/ani1nonly/flutter-arm64-artifacts/releases/download/$tag/flutter-gen_snapshot-glibc-$tag-aarch64.tar.gz"
                tmp=$(mktemp -d)
                if ! curl -fsL --retry 2 -o "$tmp/g.tgz" "$url" || ! curl -fsL --retry 2 -o "$tmp/g.sha256" "$url.sha256"; then
                  echo "No native ARM64 compiler for Flutter $tag yet: the x86_64 one runs through qemu"
                  rm -rf "$tmp"; touch "$missing"; return 1
                fi
                if [ "$(cut -d' ' -f1 "$tmp/g.sha256")" != "$(sha256sum "$tmp/g.tgz" | cut -d' ' -f1)" ]; then
                  echo "! The checksum of the native compiler doesn't match: the x86_64 one runs through qemu"
                  rm -rf "$tmp"; touch "$missing"; return 1
                fi
                tar xzf "$tmp/g.tgz" -C "$tmp" 2>/dev/null
                if [ "$(tr -d '[:space:]' < "$tmp/linux-arm64-android-release/engine.version" 2>/dev/null)" != "$engine" ] \\
                    || [ ! -f "$tmp/linux-arm64-android-release/gen_snapshot" ]; then
                  echo "The native compiler is for another Flutter engine: the x86_64 one runs through qemu"
                  rm -rf "$tmp"; touch "$missing"; return 1
                fi
                cp -f "$tmp/linux-arm64-android-release/gen_snapshot" "$store/gen_snapshot" && chmod +x "$store/gen_snapshot"
                echo "$engine" > "$store/engine.version"
                rm -rf "$tmp" "$missing"
              fi
              # it must run on this Ubuntu (an ARM64 glibc binary)
              "$store/gen_snapshot" --version >/dev/null 2>&1; rc=$?
              case "$rc" in 126|127|132|134|135|139) false ;; *) true ;; esac
              if [ $? -ne 0 ]; then
                echo "! The native compiler doesn't run here (exit $rc): the x86_64 one runs through qemu"
                rm -f "$store/gen_snapshot"; touch "$missing"; return 1
              fi
              mkdir -p "$dir/linux-arm64"
              rm -f "$dir/linux-arm64/gen_snapshot"
              cp -f "$store/gen_snapshot" "$dir/linux-arm64/gen_snapshot" && chmod +x "$dir/linux-arm64/gen_snapshot" || return 1
              AOT_VIA=native
              ok "Release compiler: native ARM64 gen_snapshot (Android target, engine ${engine:0:10})"
              return 0
            }

            setup_release_aot() {
              case "$(uname -m)" in aarch64|arm64) ;; *) return 0 ;; esac
              local engine dir qemu
              engine=$(cat "$FLUTTER/bin/cache/engine.stamp" 2>/dev/null)
              [ -n "$engine" ] || engine=$(cat "$FLUTTER/bin/internal/engine.version" 2>/dev/null)
              engine=$(printf '%s' "$engine" | tr -d '[:space:]')
              [ -n "$engine" ] || fail "Can't read the Flutter engine version"
              dir="$FLUTTER/bin/cache/artifacts/engine/android-arm64-release"
              setup_native_aot "$engine" "$dir" && return 0
              qemu=$(command -v qemu-x86_64-static || command -v qemu-x86_64)
              if [ -z "$qemu" ] || [ ! -e /usr/x86_64-linux-gnu/lib/libc.so.6 ]; then
                step "Installing qemu and the x86_64 C library (for the release compiler, first time only)"
                apt-get update || fail "apt-get update failed (check the internet connection)"
                apt-get install -y qemu-user-static libc6-amd64-cross || apt-get install -y qemu-user libc6-amd64-cross \\
                  || fail "Installing qemu failed"
                qemu=$(command -v qemu-x86_64-static || command -v qemu-x86_64)
                [ -n "$qemu" ] || fail "qemu-x86_64 isn't available"
              fi
              if [ ! -e /usr/x86_64-linux-gnu/lib64/ld-linux-x86-64.so.2 ]; then
                mkdir -p /usr/x86_64-linux-gnu/lib64
                ln -sf ../lib/ld-linux-x86-64.so.2 /usr/x86_64-linux-gnu/lib64/ld-linux-x86-64.so.2
              fi
              if [ ! -f "$dir/linux-x64/gen_snapshot" ] || [ "$(cat "$dir/linux-x64/.sketchware-engine" 2>/dev/null)" != "$engine" ]; then
                step "Downloading Flutter's release compiler (gen_snapshot x86_64, engine ${engine:0:10})"
                mkdir -p "$dir/linux-x64"
                curl -fL --retry 3 -o /tmp/gen_snapshot.zip \\
                  "https://storage.googleapis.com/flutter_infra_release/flutter/$engine/android-arm64-release/linux-x64.zip" \\
                  || fail "Download of gen_snapshot failed (check the internet connection)"
                unzip -o -q /tmp/gen_snapshot.zip -d "$dir/linux-x64" || fail "unzip of gen_snapshot failed"
                rm -f /tmp/gen_snapshot.zip
                chmod +x "$dir/linux-x64/gen_snapshot"
                echo "$engine" > "$dir/linux-x64/.sketchware-engine"
              fi
              mkdir -p "$dir/linux-arm64"
              cat > "$dir/linux-arm64/gen_snapshot" <<GENSNAPSHOT
            #!/bin/bash
            # Sketchware Arena: Google's x86_64 gen_snapshot run through qemu (there is no ARM Linux build)
            exec "$qemu" -L /usr/x86_64-linux-gnu "$dir/linux-x64/gen_snapshot" "\\$@"
            GENSNAPSHOT
              chmod +x "$dir/linux-arm64/gen_snapshot"
              ok "Release compiler: gen_snapshot through $(basename "$qemu")"
            }

            # Gradle directly, as in a manual build: cd android && ./gradlew --no-daemon assembleDebug
            gradle_build() {
              step "Building with Gradle directly: ./gradlew --no-daemon assembleDebug"
              chmod +x android/gradlew 2>/dev/null
              (cd android && ./gradlew --no-daemon assembleDebug -Ptarget-platform=android-arm64)
            }
            if [ "$MODE" = release ]; then
              setup_release_aot
              # the release compiler changed (native <-> qemu): don't reuse AOT snapshots built by the other one
              if [ "$(cat .dart_tool/sketchware-aot 2>/dev/null)" != "$AOT_VIA" ]; then
                rm -rf .dart_tool/flutter_build build/app/intermediates/flutter
                mkdir -p .dart_tool && echo "$AOT_VIA" > .dart_tool/sketchware-aot
              fi
              if [ "$AOT_VIA" = native ]; then
                step "Building the APK (release, arm64, native release compiler)"
              else
                step "Building the APK (release, arm64; the release compiler runs through qemu and takes a while)"
              fi
              # shellcheck disable=SC2046
              if ! flutter build apk -v --release --target-platform android-arm64 $(cat sketchware/build_flags 2>/dev/null); then
                fix_ndk_strip && step "The NDK's strip tool was replaced"
                flutter build apk -v --release --target-platform android-arm64 $(cat sketchware/build_flags 2>/dev/null) \\
                  || fail "Flutter release build failed (see the log above)"
              fi
              APK=$(ls -t "$WORK"/build/app/outputs/flutter-apk/app-release.apk "$WORK"/build/app/outputs/apk/release/*.apk 2>/dev/null | head -1)
            else
              step "Building the APK (debug, arm64, verbose -v; the first build downloads Gradle and takes a while)"
              if ! flutter build apk -v --debug --target-platform android-arm64; then
                # the first build can download the NDK during the build: fix its strip tool and build again
                fix_ndk_strip && step "The NDK's strip tool was replaced"
                if ! gradle_build; then
                  fix_ndk_strip
                  flutter build apk -v --debug --target-platform android-arm64 || fail "Flutter build failed (see the log above)"
                fi
              fi
              APK=$(ls -t "$WORK"/build/app/outputs/flutter-apk/*.apk 2>/dev/null | head -1)
            fi

            [ -f "$APK" ] || APK=$(ls -t "$WORK"/build/app/outputs/apk/debug/*.apk "$WORK"/android/app/build/outputs/apk/debug/*.apk 2>/dev/null | head -1)
            [ -f "$APK" ] || fail "No APK was produced"
            cp -f "$APK" "$OUT" || fail "Can't copy the APK to $OUT"
            ok "APK ready: $OUT"
            printf '\\nGo back to Sketchware Arena to install it.\\n'
            """;

    /** Copies the APK built in the terminal to {@code target} (where Sketchware's installer expects it). */
    public static boolean adoptOutput(String scId, File target) {
        File apk = FlutterProject.outputApk(scId);
        if (!apk.isFile()) return false;
        try {
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.copy(apk.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
