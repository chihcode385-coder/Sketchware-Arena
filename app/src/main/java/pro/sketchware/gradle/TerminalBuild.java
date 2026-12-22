package pro.sketchware.gradle;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.yq;

/**
 * "Terminal Android" build system: the project is built by the real Gradle + Android Gradle Plugin inside the
 * Ubuntu terminal embedded in Sketchware. The generated script sets up everything the first time
 * (OpenJDK 17, Android SDK command-line tools, platform + build-tools, Gradle) and then builds the
 * Android Studio project of {@code mysc/<sc_id>-gradle}. Google's aapt2 is x86-only, so Sketchware's own
 * (static, ARM) aapt2 is given to AGP with {@code android.aapt2FromMavenOverride}.
 */
public final class TerminalBuild {

    public static final String OUTPUT_APK = ".sketchware/terminal-output.apk";
    private static final String SCRIPT = ".sketchware/terminal-build.sh";

    /**
     * Shared part of the Terminal build scripts: installs (first run only) a JDK, wget/curl/unzip/rsync, the
     * Android SDK command-line tools, the platform {@code $COMPILE_SDK} and build-tools, and Sketchware's ARM
     * aapt2 ({@code $SRC/.sketchware/aapt2} → {@code $SDK/sketchware/aapt2}). Needs {@code SDK}, {@code SRC},
     * {@code COMPILE_SDK} and the step/ok/fail helpers.
     */
    public static final String TOOLCHAIN = String.join("", """
                # ---------------------------------------------------------------- tools (first run only)
                pick_java() {
                  JAVA_HOME=""
                  for d in /usr/lib/jvm/java-21-openjdk-* /usr/lib/jvm/java-17-openjdk-*; do
                    [ -x "$d/bin/javac" ] && JAVA_HOME="$d"
                  done
                }
                pick_java
                NEED=""
                [ -z "$JAVA_HOME" ] && NEED="$NEED openjdk-17-jdk-headless"
                for t in wget curl unzip rsync; do command -v "$t" >/dev/null 2>&1 || NEED="$NEED $t"; done
                if [ -n "$NEED" ]; then
                  step "Installing:$NEED (first time only)"
                  apt-get update || { rm -rf /var/lib/apt/lists/partial/* /var/cache/apt/*.bin; apt-get update; } \\
                    || fail "apt-get update failed (check the internet connection)"
                  apt-get install -y $NEED ca-certificates || fail "apt-get install failed"
                  pick_java
                fi
                [ -n "$JAVA_HOME" ] || fail "No JDK 17+ found"
                export JAVA_HOME
                export PATH="$JAVA_HOME/bin:$PATH"
                ok "JDK: $JAVA_HOME"
                """, TerminalCache.SHELL, """

                # ---------------------------------------------------------------- Android SDK
                export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"
                SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
                if [ ! -x "$SDKMANAGER" ]; then
                  step "Downloading Android SDK command-line tools (first time only)"
                  mkdir -p "$SDK/cmdline-tools" && cd /tmp || fail "Can't create $SDK"
                  rm -rf /tmp/clt /tmp/clt.zip
                  wget -q --show-progress -O /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip \\
                    || wget -q --show-progress -O /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip \\
                    || fail "Download of the command-line tools failed"
                  unzip -q /tmp/clt.zip -d /tmp/clt || fail "unzip failed"
                  rm -rf "$SDK/cmdline-tools/latest" && mv /tmp/clt/cmdline-tools "$SDK/cmdline-tools/latest"
                  rm -rf /tmp/clt /tmp/clt.zip
                fi
                export PATH="$SDK/cmdline-tools/latest/bin:$PATH"
                if [ ! -f "$SDK/.licenses-accepted" ]; then
                  step "Accepting Android SDK licenses"
                  yes | "$SDKMANAGER" --sdk_root="$SDK" --licenses >/dev/null 2>&1
                  touch "$SDK/.licenses-accepted"
                fi
                SDK_LIST=""
                sdk_list() { [ -z "$SDK_LIST" ] && SDK_LIST=$("$SDKMANAGER" --sdk_root="$SDK" --list 2>/dev/null); printf '%s\n' "$SDK_LIST"; }
                # API 37+ platforms have a minor version: "platforms;android-37.0" (not "android-37")
                if ! ls -d "$SDK"/platforms/android-"$COMPILE_SDK" "$SDK"/platforms/android-"$COMPILE_SDK".* >/dev/null 2>&1 \
                   && ! ls -d "$SDK"/platforms/android-"$COMPILE_SDK".* >/dev/null 2>&1 \
                   && ! ls -d "$SDK"/platforms/android-"$COMPILE_SDK" >/dev/null 2>&1; then
                  PLAT=$(sdk_list | grep -oE "platforms;android-$COMPILE_SDK(\\.[0-9]+)?([[:space:]]|\\|)" | tr -d ' \\t|' \
                         | sort -u | sort -t- -k2 -V | head -1)
                  [ -z "$PLAT" ] && PLAT="platforms;android-$COMPILE_SDK.0"
                  step "Installing SDK $PLAT"
                  "$SDKMANAGER" --sdk_root="$SDK" "$PLAT" \
                    || echo "(couldn't install $PLAT, the Android Gradle Plugin will try to download it)"
                fi
                if ! ls -d "$SDK"/build-tools/* >/dev/null 2>&1; then
                  # newest STABLE build-tools not newer than compileSdk (skip -rc / beta)
                  BT=$(sdk_list | grep -oE 'build-tools;[0-9]+\\.[0-9]+\\.[0-9]+[^[:space:]|]*' | grep -vE 'rc|beta|alpha|preview' \
                       | awk -F'[;.]' -v max="$COMPILE_SDK" '$2 <= max' | sort -u | sort -t';' -k2 -V | tail -1)
                  [ -z "$BT" ] && BT="build-tools;$COMPILE_SDK.0.0"
                  step "Installing $BT"
                  "$SDKMANAGER" --sdk_root="$SDK" "$BT" \
                    || echo "(couldn't install $BT, the Android Gradle Plugin will try to download what it needs)"
                fi
                # Google's aapt2 is x86 only. Sketchware's own static ARM aapt2 (2.19) can't read the android.jar
                # of API 35+ ("failed to load include path .../android-36/android.jar"), so a newer static
                # aapt2 (2.20, build-tools 37.0.0 from lzhiyong/android-sdk-tools) is downloaded once.
                mkdir -p "$SDK/sketchware"
                AAPT2_NEW="$SDK/sketchware/aapt2-37"
                case "$(uname -m)" in
                  aarch64|arm64) AAPT2_ARCH=aarch64; AAPT2_SHA=f65d35d16c3ba766f9ea29edb15c2cf1696801b891c74ad2ec7190cfcd563e49 ;;
                  armv7*|armv8l|arm*) AAPT2_ARCH=arm; AAPT2_SHA=469c5a033171d56821625cdadfb2b8d5947b451e8e14bc691807bf0f487fa1c9 ;;
                  x86_64|amd64) AAPT2_ARCH=x86_64; AAPT2_SHA=ff4b602447f0528b39f2168e775e3f00b5636a574e097362c246fdc1034d080c ;;
                  i?86|x86) AAPT2_ARCH=x86; AAPT2_SHA=8f9d2509e6fd95530442e321ee8c8a5a4042da9ccdcc3800b12a7bb918403d44 ;;
                  *) AAPT2_ARCH="" ;;
                esac
                if [ -n "$AAPT2_ARCH" ] && [ ! -x "$AAPT2_NEW" ]; then
                  step "Downloading aapt2 2.20 for Android 15+ SDKs (first time only)"
                  rm -rf /tmp/aapt2dl && mkdir -p /tmp/aapt2dl
                  if wget -q --show-progress -O /tmp/aapt2dl/tools.zip \
                       "https://github.com/lzhiyong/android-sdk-tools/releases/download/37.0.0/android-sdk-tools-static-$AAPT2_ARCH.zip" \
                     && unzip -q -o -j /tmp/aapt2dl/tools.zip build-tools/aapt2 -d /tmp/aapt2dl \
                     && echo "$AAPT2_SHA  /tmp/aapt2dl/aapt2" | sha256sum -c --status; then
                    mv -f /tmp/aapt2dl/aapt2 "$AAPT2_NEW" && chmod 755 "$AAPT2_NEW"
                  else
                    echo "(couldn't download aapt2 2.20: compileSdk 35+ may fail with 'failed to load include path')"
                  fi
                  rm -rf /tmp/aapt2dl
                fi
                if [ -x "$AAPT2_NEW" ] && "$AAPT2_NEW" version >/dev/null 2>&1; then
                  cp -f "$AAPT2_NEW" "$SDK/sketchware/aapt2" && chmod 755 "$SDK/sketchware/aapt2"
                  ok "aapt2: $("$AAPT2_NEW" version 2>&1 | head -1)"
                elif [ -f "$SRC/.sketchware/aapt2" ]; then
                  cp -f "$SRC/.sketchware/aapt2" "$SDK/sketchware/aapt2" && chmod 755 "$SDK/sketchware/aapt2"
                fi
                ok "Android SDK: $SDK"
                """);

    private TerminalBuild() {
    }

    public static File outputApk(String scId) {
        return new File(GradleBuildMode.getGradleProjectDir(scId), OUTPUT_APK);
    }

    /** @return true if the folder can be reached from inside the Ubuntu terminal (shared storage is bound there) */
    public static boolean isReachableFromTerminal(File dir) {
        String path = dir.getAbsolutePath();
        return path.startsWith("/storage/") || path.startsWith("/sdcard/");
    }

    /**
     * Writes the build script and Sketchware's aapt2 next to the Gradle project.
     *
     * @return the shell command to type in the terminal
     */
    public static String prepare(Context context, yq q, File gradleDir, File aapt2) throws IOException {
        File meta = new File(gradleDir, ".sketchware");
        if (!meta.isDirectory() && !meta.mkdirs()) throw new IOException("Can't create " + meta);
        if (aapt2.isFile()) {
            Files.copy(aapt2.toPath(), new File(meta, "aapt2").toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        boolean release = GradleBuildMode.isRelease(q.sc_id, GradleBuildMode.BUILD_SYSTEM_TERMINAL);
        File signing = new File(meta, "release-debug-signing.gradle");
        if (release) {
            try (java.io.InputStream in = context.getAssets().open(
                    pro.sketchware.activities.github.GitHubActionsBuild.RELEASE_DEBUG_SIGNING_ASSET)) {
                Files.copy(in, signing.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        File script = new File(gradleDir, SCRIPT);
        String content = script(gradleDir, q.sc_id, q.applicationName == null ? q.sc_id : q.applicationName, compileSdk(gradleDir),
                GradleBuildMode.appModule(gradleDir), new File(gradleDir, GradleBuildMode.ORIGINAL_MARKER).isFile(), release);
        Files.write(script.toPath(), content.getBytes(StandardCharsets.UTF_8));
        File output = new File(gradleDir, OUTPUT_APK);
        //noinspection ResultOfMethodCallIgnored
        output.delete();
        return "clear; bash " + quote(script.getAbsolutePath());
    }

    /** Opens the embedded Ubuntu terminal and runs {@code command} in a new session. */
    public static void launch(Activity activity, String command) {
        Intent intent = new Intent(activity, com.example.ubuntuterminal.MainActivity.class);
        intent.putExtra(com.example.ubuntuterminal.MainActivity.EXTRA_RUN_COMMAND, command);
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        activity.startActivity(intent);
    }

    private static int compileSdk(File gradleDir) {
        try {
            String module = GradleBuildMode.appModule(gradleDir);
            File buildGradle = new File(gradleDir, module + "/build.gradle");
            if (!buildGradle.isFile()) buildGradle = new File(gradleDir, module + "/build.gradle.kts");
            String script = new String(Files.readAllBytes(buildGradle.toPath()), StandardCharsets.UTF_8);
            Matcher matcher = Pattern.compile("compileSdk(?:Version)?\\s*(?:=\\s*)?(\\d+)").matcher(script);
            if (matcher.find()) return Integer.parseInt(matcher.group(1));
        } catch (Exception ignored) {
        }
        return 37;
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static String script(File gradleDir, String scId, String appName, int compileSdk, String module, boolean original,
                                 boolean release) {
        String header = "#!/bin/bash\n"
                + "# Generated by Sketchware Arena: \"Terminal Android\" build (runs inside the embedded Ubuntu).\n"
                + "SRC=" + quote(gradleDir.getAbsolutePath()) + "\n"
                + "SC_ID=" + quote(scId) + "\n"
                + "APP_NAME=" + quote(appName) + "\n"
                + "COMPILE_SDK=" + compileSdk + "\n"
                + "MODULE=" + quote(module) + "\n"
                // the original project of an import is built with its own Gradle wrapper (its AGP may need that Gradle)
                + "USE_WRAPPER=" + (original ? "1" : "0") + "\n"
                // build type (long press on Terminal in the build sheet); a release without a keystore is debug-signed
                + "TASK=" + (release ? "assembleRelease" : "assembleDebug") + "\n"
                + "INIT_ARGS=(" + (release ? "-I \"$SRC/.sketchware/release-debug-signing.gradle\"" : "") + ")\n";
        return header + """
                WORK="/root/sketchware-builds/$SC_ID"
                SDK=/opt/android-sdk
                OUT="$SRC/.sketchware/terminal-output.apk"
                export DEBIAN_FRONTEND=noninteractive
                set -o pipefail

                step() { printf '\\n\\033[1;36m==> %s\\033[0m\\n' "$*"; }
                ok()   { printf '\\033[1;32m✓ %s\\033[0m\\n' "$*"; }
                fail() { printf '\\n\\033[1;31m✗ %s\\033[0m\\n' "$*"; exit 1; }

                step "Sketchware Arena · Terminal Android build: $APP_NAME"
                [ -d "$SRC" ] || fail "Can't see $SRC from Ubuntu. Allow storage access for Sketchware Arena and try again."

                """ + TOOLCHAIN + """

                # ---------------------------------------------------------------- Gradle
                GRADLE=$(ls -d /opt/gradle/gradle-9*/bin/gradle 2>/dev/null | sort -V | tail -1)
                if [ -z "$GRADLE" ]; then
                  GV=$(curl -fsSL https://services.gradle.org/versions/all 2>/dev/null | grep -o '"version" *: *"9\\.[0-9.]*"' | grep -o '9\\.[0-9.]*' | sort -V | tail -1)
                  [ -z "$GV" ] && GV=9.2.1
                  step "Downloading Gradle $GV (first time only)"
                  mkdir -p /opt/gradle
                  wget -q --show-progress -O /tmp/gradle.zip "https://services.gradle.org/distributions/gradle-$GV-bin.zip" || fail "Gradle download failed"
                  unzip -q -o /tmp/gradle.zip -d /opt/gradle || fail "unzip failed"
                  rm -f /tmp/gradle.zip
                  GRADLE=$(ls -d /opt/gradle/gradle-9*/bin/gradle | sort -V | tail -1)
                fi
                GRADLE_CMD=("$GRADLE")
                ok "Gradle: $GRADLE"

                # ---------------------------------------------------------------- project
                step "Syncing the project to $WORK"
                mkdir -p "$WORK"
                rsync -a --checksum --no-times --omit-dir-times --delete --exclude '/.kotlin' --exclude '/.sw-cache' --exclude '/build' --exclude '/app/build' --exclude '/.gradle' --exclude '/.sketchware' \\
                  --exclude 'build/' --exclude '.gradle/' --exclude '.kotlin/' --exclude '/local.properties' --exclude '/gradle.properties' "$SRC/" "$WORK/" || fail "rsync failed"
                # Seed only THIS project's existing outputs once; never transplant another app's build tree.
                if [ ! -d "$WORK/$MODULE/build" ] && [ -d "$SRC/$MODULE/build" ]; then
                  mkdir -p "$WORK/$MODULE/build"
                  rsync -a "$SRC/$MODULE/build/" "$WORK/$MODULE/build/" || fail "Cannot seed this project's outputs"
                fi
                ok "Reusing this project's build outputs and .gradle state in $WORK"
                if [ "$USE_WRAPPER" = 1 ] && [ -f "$WORK/gradlew" ] && [ -f "$WORK/gradle/wrapper/gradle-wrapper.properties" ]; then
                  GRADLE_CMD=(bash "$WORK/gradlew")
                  ok "Using the project's Gradle wrapper ($(grep -o 'gradle-[0-9.]*' "$WORK/gradle/wrapper/gradle-wrapper.properties" | head -1))"
                fi
                printf 'sdk.dir=%s\\n' "$SDK" > "$WORK/local.properties.tmp.$$"
                sw_replace_if_changed "$WORK/local.properties.tmp.$$" "$WORK/local.properties"
                GP="$WORK/gradle.properties"
                GP_SOURCE="$SRC/gradle.properties"
                [ -f "$GP_SOURCE" ] || GP_SOURCE=/dev/null
                # older projects: the last line had no newline, so appended keys were glued to it ("trueandroid.…")
                sed -E 's/^(.+[^[:space:]])(android\\.aapt2FromMavenOverride=|org\\.gradle\\.jvmargs=)/\\1\\n\\2/' "$GP_SOURCE" > "$GP.fix.$$"
                sed '/^android.aapt2FromMavenOverride/d;/^org.gradle.jvmargs/d;/^org.gradle.daemon/d' "$GP.fix.$$" > "$GP.tmp.$$"
                rm -f "$GP.fix.$$"
                if [ -s "$GP.tmp.$$" ] && [ -n "$(tail -c1 "$GP.tmp.$$")" ]; then echo >> "$GP.tmp.$$"; fi
                if [ -x "$SDK/sketchware/aapt2" ]; then echo "android.aapt2FromMavenOverride=$SDK/sketchware/aapt2" >> "$GP.tmp.$$"; fi
                # Gradle in English (an Arabic/Persian locale of the phone breaks the build) and without a daemon
                export JAVA_OPTS='-Xmx1536m -Dfile.encoding=UTF-8 -Duser.country -Duser.language=en -Duser.variant'
                export GRADLE_OPTS="$JAVA_OPTS"
                echo "org.gradle.jvmargs=$JAVA_OPTS" >> "$GP.tmp.$$"
                echo "org.gradle.daemon=false" >> "$GP.tmp.$$"
                sw_replace_if_changed "$GP.tmp.$$" "$GP"

                step "Building with Gradle (verbose: --info --stacktrace; the first build downloads the dependencies and takes a while)"
                cd "$WORK" || fail "cd failed"
                step "Gradle task: $TASK"
                "${GRADLE_CMD[@]}" --no-daemon --build-cache "$TASK" "${INIT_ARGS[@]}" --console=plain --info --stacktrace || fail "Gradle build failed (see the log above)"

                APK=$(find "$WORK/$MODULE/build/outputs/apk" -name '*.apk' -printf '%T@ %p\\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
                [ -f "$APK" ] || APK=$(find "$WORK" -path '*/build/outputs/apk/*' -name '*.apk' -not -path '*/.gradle/*' -printf '%T@ %p\\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
                [ -f "$APK" ] || fail "No APK was produced"
                cp -f "$APK" "$OUT" || fail "Can't copy the APK to $OUT"
                ok "APK ready: $OUT"
                printf '\\nGo back to Sketchware Arena to install it.\\n'
                """;
    }

    /** Copies the APK built in the terminal to where Sketchware's installer expects it. */
    public static boolean adoptOutput(String scId, yq q) {
        File apk = outputApk(scId);
        if (!apk.isFile()) return false;
        try {
            File target = new File(q.finalToInstallApkPath);
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.copy(apk.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
