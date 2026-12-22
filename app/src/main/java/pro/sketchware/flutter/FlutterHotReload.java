package pro.sketchware.flutter;

import android.content.Context;
import android.content.Intent;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Sketchware Arena: Flutter Hot Reload / Hot Restart from the editor.
 *
 * <p>A hot reload session runs in the embedded Ubuntu terminal (the same Flutter SDK that builds the debug APK).
 * The debug app tells the session where its Dart VM service listens (see {@code sketchHotReloadHello} in the
 * generated main.dart; the terminal shares the phone's network, so 127.0.0.1 works both ways), and the session
 * runs {@code flutter attach --debug-url} through a "custom device" (no adb needed). Sketchware talks to the session
 * with small files in {@code <flutter project>/.sketchware/hot-reload}:
 * <ul>
 *     <li>{@code request}: "r &lt;time&gt;" hot reload, "R &lt;time&gt;" hot restart, "q &lt;time&gt;" stop;</li>
 *     <li>{@code status}: "state TAB epoch-seconds TAB message", state = waiting | attaching | attached | reloaded |
 *     restarted | error | stopped;</li>
 *     <li>{@code alive}: epoch seconds, rewritten every second while the session runs.</li>
 * </ul>
 */
public final class FlutterHotReload {

    /** The generated app reports its VM service URI to this port. */
    public static final int HELLO_PORT = 47115;
    /** Fixed VM service port asked with the launch Intent (honored by debug builds), for apps without the hello. */
    public static final int VM_SERVICE_PORT = 47116;
    private static final String SCRIPT = ".sketchware/flutter-hot-reload.sh";

    private FlutterHotReload() {
    }

    public static File dir(String scId) {
        return new File(FlutterProject.projectDir(scId), ".sketchware/hot-reload");
    }

    /** The session of this project is running in the terminal (it rewrites its heartbeat every second). */
    public static boolean isRunning(String scId) {
        String alive = read(new File(dir(scId), "alive"));
        if (alive == null) return false;
        try {
            long seconds = Long.parseLong(alive.trim());
            return Math.abs(System.currentTimeMillis() / 1000L - seconds) <= 8;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** @return {state, epochSeconds, message}, or null */
    @Nullable
    public static String[] status(String scId) {
        String text = read(new File(dir(scId), "status"));
        if (text == null) return null;
        String[] parts = text.trim().split("\t", 3);
        if (parts.length < 3) return null;
        return parts;
    }

    /** Asks the running session for a hot reload ({@code restart} false) or a hot restart. */
    public static long request(String scId, boolean restart) throws IOException {
        long now = System.currentTimeMillis();
        write(new File(dir(scId), "request"), (restart ? "R " : "r ") + now + "\n");
        return now;
    }

    public static void stop(String scId) {
        try {
            write(new File(dir(scId), "request"), "q " + System.currentTimeMillis() + "\n");
        } catch (IOException ignored) {
        }
    }

    /**
     * Waits for the result of a request (call from a background thread).
     *
     * @return {state, epochSeconds, message}; state "timeout" when the session didn't answer in time
     */
    public static String[] awaitResult(String scId, long requestedAt, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        long since = requestedAt / 1000L - 1;
        while (System.currentTimeMillis() < end) {
            String[] status = status(scId);
            if (status != null) {
                long at;
                try {
                    at = Long.parseLong(status[1]);
                } catch (NumberFormatException e) {
                    at = 0;
                }
                String state = status[0];
                if (at >= since && ("reloaded".equals(state) || "restarted".equals(state) || "error".equals(state))) {
                    return status;
                }
                if (at >= since && ("waiting".equals(state) || "stopped".equals(state)) && !isRunning(scId)) {
                    return status;
                }
            }
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                break;
            }
        }
        return new String[]{"timeout", "0", ""};
    }

    /**
     * Writes the hot reload script next to the Flutter project.
     *
     * @return the command to run in the terminal
     */
    public static String prepare(String scId, String appName, File flutterDir) throws IOException {
        File meta = new File(flutterDir, ".sketchware");
        File hr = new File(meta, "hot-reload");
        if (!hr.isDirectory() && !hr.mkdirs()) throw new IOException("Can't create " + hr);
        write(new File(hr, "listener.dart"), LISTENER);
        //noinspection ResultOfMethodCallIgnored
        new File(hr, "status").delete();
        //noinspection ResultOfMethodCallIgnored
        new File(hr, "alive").delete();
        File script = new File(flutterDir, SCRIPT);
        write(script, FlutterBuild.header(flutterDir.getAbsolutePath(), scId, appName)
                + "HELLO_PORT=" + HELLO_PORT + "\n"
                + "VM_PORT=" + VM_SERVICE_PORT + "\n"
                + pro.sketchware.gradle.TerminalBuild.TOOLCHAIN + FlutterBuild.FLUTTER_SDK + SESSION);
        return "clear; bash '" + script.getAbsolutePath().replace("'", "'\\''") + "'";
    }

    /**
     * Opens the installed app. A cold start gets a fixed VM service port without auth codes (debug builds honor
     * these launch flags), so apps without the hello of the generated code can be attached too.
     */
    public static boolean launchApp(Context context, String packageName, boolean withServiceFlags) {
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) return false;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (withServiceFlags) {
            launch.putExtra("vm-service-port", VM_SERVICE_PORT);
            launch.putExtra("disable-service-auth-codes", true);
        }
        try {
            context.startActivity(launch);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Nullable
    private static String read(File file) {
        if (!file.isFile()) return null;
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static void write(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    /** Receives the VM service URI that the app reports and writes it to the file given as argument. */
    private static final String LISTENER = """
            // Generated by Sketchware Arena: receives the Dart VM service URI of the debug app (Hot Reload).
            import 'dart:convert';
            import 'dart:io';

            Future<void> main(List<String> args) async {
              final server = await ServerSocket.bind(InternetAddress.loopbackIPv4, int.parse(args[1]), shared: true);
              await for (final client in server) {
                client.cast<List<int>>().transform(utf8.decoder).transform(const LineSplitter()).listen((line) {
                  final uri = line.trim();
                  if (uri.startsWith('http')) File(args[0]).writeAsStringSync('$uri\\n');
                }, onError: (_) {}, cancelOnError: true);
              }
            }
            """;

    /** The session: attach, then hot reload / restart on request, re-attach when the app is opened again. */
    private static final String SESSION = """

            # ---------------------------------------------------------------- hot reload session
            HR="$SRC/.sketchware/hot-reload"
            URIF="/tmp/sketchware-hot-reload-$SC_ID.uri"
            PIDF="/tmp/sketchware-hot-reload-$SC_ID.pid"
            LOG="/tmp/sketchware-hot-reload-$SC_ID.log"
            mkdir -p "$HR"
            status() { printf '%s\\t%s\\t%s\\n' "$1" "$(date +%s)" "$2" > "$HR/status.tmp" && mv -f "$HR/status.tmp" "$HR/status"; }
            alive() { date +%s > "$HR/alive"; }
            LISTENER_PID=; ATTACH_PID=
            cleanup() {
              [ -n "$ATTACH_PID" ] && kill "$ATTACH_PID" 2>/dev/null
              [ -s "$PIDF" ] && kill "$(cat "$PIDF")" 2>/dev/null
              [ -n "$LISTENER_PID" ] && kill "$LISTENER_PID" 2>/dev/null
              rm -f "$HR/alive" "$PIDF"
              status stopped "Hot reload stopped"
            }
            trap cleanup EXIT
            trap 'exit 0' INT TERM HUP

            [ -f "$WORK/pubspec.yaml" ] && [ -d "$WORK/android" ] \\
              || fail "Build and install the app with the terminal (Run) once, then start Hot Reload again."
            sync_sources() {
              ANDROID_EXCLUDES=(--exclude '/android')
              [ -f "$SRC/sketchware/keep_android" ] && ANDROID_EXCLUDES=(--exclude '/android/.gradle' --exclude '/android/build' \\
                --exclude '/android/app/build' --exclude '/android/local.properties' --exclude '/android/.kotlin')
              rsync -a --checksum --no-times --omit-dir-times "${ANDROID_EXCLUDES[@]}" --exclude '/.sw-cache' --exclude '/build' --exclude '/.dart_tool' --exclude '/.sketchware' \\
                --exclude '/.flutter-plugins*' --exclude '/.metadata' "$SRC/" "$WORK/"
            }
            step "Syncing the project to $WORK"
            sync_sources || fail "rsync failed"
            cd "$WORK" || fail "cd failed"
            sw_pub_get || fail "flutter pub get failed"

            # "This phone" custom device: flutter attach needs a device, the app is reached through --debug-url
            flutter config --enable-custom-devices >/dev/null 2>&1
            case "$(uname -m)" in aarch64|arm64) DEV_PLATFORM=linux-arm64 ;; *) DEV_PLATFORM=linux-x64 ;; esac
            DEV_JSON='{"id":"sketchware-phone","label":"This phone (Sketchware Arena)","sdkNameAndVersion":"Android",'
            DEV_JSON+='"platform":"'$DEV_PLATFORM'","enabled":true,"ping":["true"],"pingSuccessRegex":null,"postBuild":null,'
            DEV_JSON+='"install":["true"],"uninstall":["true"],"runDebug":["true"],"forwardPort":null,'
            DEV_JSON+='"forwardPortSuccessRegex":null,"screenshot":null}'
            if ! flutter custom-devices list 2>/dev/null | grep -q sketchware-phone; then
              flutter custom-devices add --no-check --json="$DEV_JSON" >/dev/null 2>&1 \\
                || fail "Couldn't register the custom device for flutter attach"
            fi

            rm -f "$URIF"
            "$FLUTTER/bin/dart" "$HR/listener.dart" "$URIF" "$HELLO_PORT" >/dev/null 2>&1 &
            LISTENER_PID=$!

            LAST_REQ=$(cat "$HR/request" 2>/dev/null)
            vm_uri() {
              if curl -sf -m 2 "http://127.0.0.1:$VM_PORT/getVersion" >/dev/null 2>&1; then echo "http://127.0.0.1:$VM_PORT/"; return 0; fi
              local u; u=$(head -1 "$URIF" 2>/dev/null | tr -d '\\r')
              [ -n "$u" ] && curl -sf -m 2 "${u%/}/getVersion" >/dev/null 2>&1 && { echo "$u"; return 0; }
              return 1
            }
            check_stop() {
              local req; req=$(cat "$HR/request" 2>/dev/null)
              [ "${req%% *}" = q ] && [ "$req" != "$LAST_REQ" ] && { LAST_REQ=$req; printf '\\nStopped from Sketchware Arena.\\n'; exit 0; }
            }

            while true; do
              step "Waiting for the app: open it on the phone (debug build from the terminal)"
              status waiting "Open the app (the debug build from the terminal) to connect Hot Reload"
              URI=
              while [ -z "$URI" ]; do
                alive; check_stop
                URI=$(vm_uri) || URI=
                [ -z "$URI" ] && sleep 1
              done
              ok "App found: $URI"
              status attaching "Connecting to the app…"
              rm -f "$PIDF"; : > "$LOG"
              flutter attach -d sketchware-phone --debug-url "$URI" --pid-file "$PIDF" < /dev/null > >(tee -a "$LOG") 2>&1 &
              ATTACH_PID=$!
              ATTACHED=0
              while kill -0 "$ATTACH_PID" 2>/dev/null; do
                alive; check_stop
                if [ "$ATTACHED" = 0 ] && grep -qiE 'hot reload|key commands|Syncing files' "$LOG" && [ -s "$PIDF" ]; then
                  ATTACHED=1
                  status attached "Hot Reload is connected"
                  printf '\\n\\033[1;32m✓ Hot Reload connected: press Hot reload in Sketchware Arena (or save the project).\\033[0m\\n'
                  command -v dapi >/dev/null 2>&1 && dapi toast "Hot Reload connected" >/dev/null 2>&1
                fi
                REQ=$(cat "$HR/request" 2>/dev/null)
                if [ "$ATTACHED" = 1 ] && [ -n "$REQ" ] && [ "$REQ" != "$LAST_REQ" ]; then
                  LAST_REQ=$REQ
                  MODE=${REQ%% *}
                  if ! sync_sources; then
                    status error "Source synchronization failed"
                    continue
                  fi
                  # Reuse the same manifest/lock/SDK/path validation as a full build.
                  # New native packages still require rebuilding and installing the app.
                  if ! sw_pub_get; then
                    status error "Package resolution failed; check the Terminal log"
                    continue
                  fi
                  START=$(wc -l < "$LOG")
                  if [ "$MODE" = R ]; then kill -USR2 "$(cat "$PIDF")"; WANT=Restarted; else kill -USR1 "$(cat "$PIDF")"; WANT=Reloaded; fi
                  RESULT=
                  for i in $(seq 1 240); do
                    alive
                    NEW=$(tail -n +"$((START + 1))" "$LOG")
                    if echo "$NEW" | grep -qE "^ *$WANT|Reloaded [0-9]|Restarted application"; then
                      RESULT=ok; break
                    fi
                    if echo "$NEW" | grep -qE "Error: |rejected|Try again after fixing|failed"; then
                      sleep 1; NEW=$(tail -n +"$((START + 1))" "$LOG"); RESULT=error; break
                    fi
                    kill -0 "$ATTACH_PID" 2>/dev/null || break
                    sleep 0.5
                  done
                  if [ "$RESULT" = ok ]; then
                    LINE=$(echo "$NEW" | grep -E "Reloaded|Restarted" | tail -1 | sed 's/^ *//')
                    [ "$MODE" = R ] && status restarted "$LINE" || status reloaded "$LINE"
                  elif [ "$RESULT" = error ]; then
                    MSG=$(echo "$NEW" | grep -E "Error|error|rejected|fixing" | head -8 | tr '\\t' ' ' | sed 's/^ *//' | paste -sd '|')
                    status error "$MSG"
                  else
                    status error "No answer from the app"
                  fi
                fi
                sleep 0.5
              done
              ATTACH_PID=
              printf '\\n\\033[1;33mThe app closed or the connection was lost.\\033[0m\\n'
              rm -f "$URIF"
              sleep 1
            done
            """;
}
