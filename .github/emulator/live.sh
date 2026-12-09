#!/usr/bin/env bash
# Live Android emulator reachable from the browser - low latency version.
#
#   emulator (headless, KVM, 720p) --scrcpy H.264--> ws-scrcpy (WebCodecs in the browser)
#   --> Caddy (password / cookie) --> Cloudflare quick tunnel (https://*.trycloudflare.com)
#
# The browser decodes the H.264 stream itself (WebCodecs / MSE) and sends touches
# back over the same WebSocket - no X server, no VNC re-encoding.
#
# Usage: live.sh start            (boots everything, prints the link)
#        live.sh keep <minutes>
#        live.sh save             (shuts the emulator down and packs its data for the next run)
set -uo pipefail

API="${LIVE_API:-30}"
PW="${LIVE_PASSWORD:?LIVE_PASSWORD missing}"
PKG="pro.sketchware"
LOG="$HOME/live-logs"
WS_DIST="${WS_SCRCPY_DIST:-$HOME/ws-scrcpy-dist}"
# The device's data (apps, files, Ubuntu, settings) is kept between runs in the Actions cache
SAVED_DIR="$HOME/avd-saved"
SAVED="$SAVED_DIR/device.tar.zst"
# files of the AVD that hold the user's data (userdata-qemu.img is a sparse file)
SAVE_FILES="userdata-qemu.img userdata-qemu.img.qcow2 encryptionkey.img encryptionkey.img.qcow2 cache.img cache.img.qcow2 sdcard.img sdcard.img.qcow2"
mkdir -p "$LOG"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export PATH="$SDK/platform-tools:$SDK/emulator:$SDK/cmdline-tools/latest/bin:$PATH"
export ANDROID_AVD_HOME="$HOME/.android/avd"
export ANDROID_EMULATOR_HOME="$HOME/.android"
mkdir -p "$ANDROID_AVD_HOME"

# Device size (workflow inputs): RAM and internal storage in GB
RAM_GB="${LIVE_RAM_GB:-5}"; case "$RAM_GB" in ''|*[!0-9]*) RAM_GB=5 ;; esac
DISK_GB="${LIVE_STORAGE_GB:-64}"; case "$DISK_GB" in ''|*[!0-9]*) DISK_GB=64 ;; esac
HOST_MB=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)
RAM_MB=$(( RAM_GB * 1024 ))
# leave the host (software GPU, encoder, tunnel) at least 3 GB
[ "$RAM_MB" -gt $(( HOST_MB - 3072 )) ] && RAM_MB=$(( HOST_MB - 3072 ))
[ "$RAM_MB" -lt 2048 ] && RAM_MB=2048
[ "$DISK_GB" -lt 8 ] && DISK_GB=8
[ "$DISK_GB" -gt 256 ] && DISK_GB=256

# 720p: sharp enough on a phone, light for the software GPU and the H.264 encoder
LCD_W=720
LCD_H=1560
LCD_DPI=320

summary() { [ -n "${GITHUB_STEP_SUMMARY:-}" ] && echo "$*" >> "$GITHUB_STEP_SUMMARY"; echo "$*"; }

# --- public tunnels: Cloudflare quick tunnel (with retries), then localhost.run, then pinggy
wait_url() { # wait_url <logfile> <regex> <seconds>
  local u=""
  for _ in $(seq 1 "$3"); do
    # (cloudflared also logs its API host https://api.trycloudflare.com in errors: that isn't a tunnel)
    u=$(grep -oE "$2" "$1" 2>/dev/null | grep -v '^https://api\.trycloudflare\.com' | head -1)
    [ -n "$u" ] && { echo "$u"; return 0; }
    sleep 1
  done
  return 1
}

open_tunnel() { # open_tunnel <local port>
  local port="$1" u
  curl -fsSL -o "$HOME/cloudflared" \
    https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64 && chmod +x "$HOME/cloudflared"
  for try in 1 2; do
    "$HOME/cloudflared" tunnel --no-autoupdate --protocol http2 --url "http://localhost:$port" \
      > "$LOG/tunnel-cloudflare-$try.txt" 2>&1 &
    local pid=$!
    if u=$(wait_url "$LOG/tunnel-cloudflare-$try.txt" 'https://[a-z0-9-]+\.trycloudflare\.com' 40); then
      echo "$u"; return 0
    fi
    kill "$pid" 2>/dev/null
    echo "cloudflare try $try failed: $(grep -m1 -i 'fail\|error' "$LOG/tunnel-cloudflare-$try.txt")" >&2
    sleep 20
  done

  mkdir -p "$HOME/.ssh"
  [ -f "$HOME/.ssh/id_ed25519" ] || ssh-keygen -q -t ed25519 -N "" -f "$HOME/.ssh/id_ed25519"
  local SSH_OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ServerAliveInterval=30 -o ServerAliveCountMax=3 -o ExitOnForwardFailure=yes"

  # shellcheck disable=SC2086
  # no tty: localhost.run prints plain text / JSON instead of its full-screen UI
  ( sleep infinity | ssh -T $SSH_OPTS -R "80:localhost:$port" nokey@localhost.run -- --output json ) > "$LOG/tunnel-localhostrun.txt" 2>&1 &
  if u=$(wait_url "$LOG/tunnel-localhostrun.txt" '[a-z0-9]{8,}(\.app)?\.lhr\.(life|pro)' 40); then
    echo "https://$u"; return 0
  fi
  echo "localhost.run failed" >&2

  # shellcheck disable=SC2086
  ( sleep infinity | ssh -tt -p 443 $SSH_OPTS "-R0:localhost:$port" free@a.pinggy.io ) > "$LOG/tunnel-pinggy.txt" 2>&1 &
  # free URLs look like https://abcde-1-2-3-4.free.pinggy.net (contain the runner IP)
  if u=$(wait_url "$LOG/tunnel-pinggy.txt" 'https://[a-z0-9]+-[0-9]+-[0-9]+-[0-9]+-[0-9]+\.[a-z0-9.-]+' 40); then
    echo "$u"; return 0
  fi
  echo "pinggy failed" >&2
  return 1
}

urlenc() { python3 -c 'import sys,urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$1"; }

free_kb() { df -Pk "$1" 2>/dev/null | awk 'NR==2 {print $4}'; }

# The AVD (its data partition is a sparse file) goes to the disk with the most free space
pick_avd_home() {
  local best="$ANDROID_AVD_HOME" bestfree f
  bestfree=$(free_kb "$best")
  for d in /mnt; do
    [ -d "$d" ] || continue
    f=$(free_kb "$d"); [ -n "$f" ] || continue
    if [ "$f" -gt "${bestfree:-0}" ] && sudo -n mkdir -p "$d/avd" 2>/dev/null; then
      sudo -n chown "$(id -u):$(id -g)" "$d/avd"
      best="$d/avd"; bestfree=$f
    fi
  done
  export ANDROID_AVD_HOME="$best"
  mkdir -p "$ANDROID_AVD_HOME"
  echo "AVD home: $ANDROID_AVD_HOME ($(( ${bestfree:-0} / 1024 / 1024 )) GB free)"
  echo "$ANDROID_AVD_HOME" > "$LOG/avd-home.txt"
}

start() {
  pick_avd_home
  echo "::group::SDK packages (API $API)"
  IMG="system-images;android-$API;google_apis;x86_64"
  yes | sdkmanager --licenses > /dev/null 2>&1 || true
  sdkmanager --install emulator platform-tools "$IMG" > "$LOG/sdkmanager.txt" 2>&1 || { tail -n 20 "$LOG/sdkmanager.txt"; exit 1; }
  echo no | avdmanager create avd -n live -k "$IMG" -d pixel_5 -p "$ANDROID_AVD_HOME/live.avd" --force 2>&1 | tail -n 5
  if [ ! -f "$ANDROID_AVD_HOME/live.ini" ]; then
    INI=$(find "$HOME" -maxdepth 5 -name live.ini 2>/dev/null | head -1)
    [ -n "$INI" ] && cp "$INI" "$ANDROID_AVD_HOME/live.ini"
  fi
  [ -f "$ANDROID_AVD_HOME/live.ini" ] || { echo "::error::AVD not created"; exit 1; }
  CFG="$ANDROID_AVD_HOME/live.avd/config.ini"
  # drop keys we override, then append ours
  sed -i -E '/^(hw\.lcd\.(width|height|density)|hw\.cpu\.ncore|hw\.ramSize|vm\.heapSize|hw\.keyboard|disk\.dataPartition\.size|hw\.gpu\.(enabled|mode)|hw\.audioInput|hw\.audioOutput|hw\.camera\.(back|front)|hw\.gps|hw\.sensors\.[a-z_]+|showDeviceFrame|skin\.[a-z]+)\s*=/d' "$CFG"
  NCPU=$(nproc)
  {
    echo "hw.lcd.width=$LCD_W"
    echo "hw.lcd.height=$LCD_H"
    echo "hw.lcd.density=$LCD_DPI"
    echo "hw.cpu.ncore=$(( NCPU > 8 ? 8 : NCPU ))"
    echo "hw.ramSize=$RAM_MB"
    echo "vm.heapSize=576"
    echo "hw.keyboard=yes"
    echo "disk.dataPartition.size=${DISK_GB}G"
    echo "hw.gpu.enabled=yes"
    echo "hw.gpu.mode=swiftshader_indirect"
    echo "hw.audioInput=no"
    echo "hw.audioOutput=no"
    echo "hw.camera.back=none"
    echo "hw.camera.front=none"
    echo "hw.gps=no"
    echo "showDeviceFrame=no"
  } >> "$CFG"
  RESTORED=0
  if [ -s "$SAVED" ] && [ "${LIVE_FRESH:-false}" != "true" ]; then
    echo "Restoring the saved device ($(du -h "$SAVED" | cut -f1))"
    if tar --sparse -I zstd -xf "$SAVED" -C "$ANDROID_AVD_HOME/live.avd"; then
      RESTORED=1
      ls -lsh "$ANDROID_AVD_HOME/live.avd" | grep -E 'img' || true
    else
      echo "::warning::The saved device could not be restored - starting a clean one"
      ( cd "$ANDROID_AVD_HOME/live.avd" && rm -f $SAVE_FILES )
    fi
  fi
  echo "RESTORED=$RESTORED" > "$LOG/restored.txt"
  echo "::endgroup::"

  echo "::group::Boot emulator"
  emulator -avd live -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot \
    -accel on -netfast -memory "$RAM_MB" -partition-size $(( DISK_GB * 1024 )) -no-metrics > "$LOG/emulator.txt" 2>&1 &
  EMU_PID=$!
  sleep 10
  if ! kill -0 "$EMU_PID" 2>/dev/null; then
    # older emulators do not know -no-metrics
    emulator -avd live -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot \
      -accel on -netfast -memory "$RAM_MB" -partition-size $(( DISK_GB * 1024 )) > "$LOG/emulator.txt" 2>&1 &
    EMU_PID=$!
    sleep 10
    kill -0 "$EMU_PID" 2>/dev/null || { echo "::error::Emulator exited"; cat "$LOG/emulator.txt"; exit 1; }
  fi
  timeout 300 adb wait-for-device || { echo "::error::Emulator not reachable by adb"; tail -n 40 "$LOG/emulator.txt"; exit 1; }
  for i in $(seq 1 120); do
    kill -0 "$EMU_PID" 2>/dev/null || { echo "::error::Emulator crashed"; tail -n 40 "$LOG/emulator.txt"; exit 1; }
    [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
    sleep 5
  done
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard > /dev/null 2>&1 || adb shell input keyevent 82
  # snappier UI: no animations, screen always on
  adb shell settings put global window_animation_scale 0
  adb shell settings put global transition_animation_scale 0
  adb shell settings put global animator_duration_scale 0
  adb shell settings put system screen_off_timeout 2147483647
  adb shell svc power stayon true
  # free CPU: stop background apps the emulator image ships with
  for p in com.google.android.apps.youtube.music com.google.android.youtube com.google.android.projection.gearhead \
           com.google.android.apps.maps com.google.android.gm com.google.android.apps.photos com.google.android.apps.docs \
           com.google.android.videos com.google.android.music com.google.android.apps.tachyon \
           com.google.android.apps.wellbeing com.google.android.apps.googleassistant \
           com.google.android.googlequicksearchbox com.google.android.apps.messaging com.android.chrome \
           com.google.android.apps.youtube.kids com.google.android.feedback; do
    adb shell pm disable-user --user 0 "$p" > /dev/null 2>&1 || true
  done
  adb shell settings put global package_verifier_enable 0 > /dev/null 2>&1 || true
  adb shell settings put global verifier_verify_adb_installs 0 > /dev/null 2>&1 || true
  DEV_DATA=$(adb shell df -h /data 2>/dev/null | tail -1 | awk '{print $2}' | tr -d '\r')
  DEV_RAM=$(adb shell cat /proc/meminfo 2>/dev/null | awk '/MemTotal/ {printf "%.1f GB", $2/1024/1024}')
  echo "Device: $(adb shell nproc 2>/dev/null | tr -d '\r') cores, RAM $DEV_RAM, /data $DEV_DATA"
  echo "::endgroup::"

  APK=$(find apk -name '*.apk' 2>/dev/null | head -1)
  if [ -n "$APK" ]; then
    echo "::group::Install $APK"
    adb install -r -g "$APK" || true
    adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow > /dev/null 2>&1 || true
    adb shell pm grant "$PKG" android.permission.READ_LOGS > /dev/null 2>&1 || true
    # ahead-of-time compile Sketchware Arena: no JIT warm-up, much snappier UI
    timeout 300 adb shell cmd package compile -m speed -f "$PKG" || true
    adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1 || true
    echo "::endgroup::"
  fi

  echo "::group::ws-scrcpy (H.264 to the browser)"
  [ -f "$WS_DIST/index.js" ] || { echo "::error::ws-scrcpy not built at $WS_DIST"; exit 1; }
  cat > "$HOME/ws-scrcpy.yaml" <<'EOF'
runGoogTracker: true
runApplTracker: false
server:
  - secure: false
    port: 8000
EOF
  ( cd "$WS_DIST" && WS_SCRCPY_CONFIG="$HOME/ws-scrcpy.yaml" node index.js ) > "$LOG/ws-scrcpy.txt" 2>&1 &
  for i in $(seq 1 30); do curl -fs -o /dev/null http://localhost:8000/ && break; sleep 1; done
  curl -fs -o /dev/null http://localhost:8000/ || { echo "::error::ws-scrcpy did not start"; tail -n 30 "$LOG/ws-scrcpy.txt"; exit 1; }
  echo "::endgroup::"

  echo "::group::Password gate (Caddy)"
  KEY=$(python3 -c 'import sys,hashlib; print(hashlib.sha256(("arena:"+sys.argv[1]).encode()).hexdigest()[:32])' "$PW")
  echo "::add-mask::$KEY"
  HASH=$(caddy hash-password --plaintext "$PW")
  cat > "$HOME/Caddyfile" <<EOF
{
	admin off
	auto_https off
}
:8080 {
	@key query k=$PW
	@cookie header_regexp Cookie arena_k=$KEY
	handle @key {
		header Set-Cookie "arena_k=$KEY; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=86400"
		reverse_proxy localhost:8000
	}
	handle @cookie {
		reverse_proxy localhost:8000
	}
	handle {
		basicauth {
			arena $HASH
		}
		header Set-Cookie "arena_k=$KEY; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=86400"
		reverse_proxy localhost:8000
	}
}
EOF
  caddy run --config "$HOME/Caddyfile" --adapter caddyfile > "$LOG/caddy.txt" 2>&1 &
  for i in $(seq 1 15); do curl -s -o /dev/null http://localhost:8080/ && break; sleep 1; done
  CODE=$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8080/)
  [ "$CODE" = "401" ] || { echo "::error::Password gate not working (HTTP $CODE)"; tail -n 30 "$LOG/caddy.txt"; exit 1; }
  echo "::endgroup::"

  echo "::group::Public tunnel"
  URL=$(open_tunnel 8080)
  echo "::endgroup::"
  [ -n "$URL" ] || { echo "::error::No tunnel could be opened"; tail -n 20 "$LOG"/tunnel-*.txt; exit 1; }

  HOST="${URL#https://}"
  UDID="emulator-5554"
  WSURL="wss://$HOST/?action=proxy-adb&remote=tcp%3A8886&udid=$UDID"
  STREAM="#!action=stream&udid=$UDID&player=webcodecs&fitToScreen=1&ws=$(urlenc "$WSURL")"
  STREAM_MSE="#!action=stream&udid=$UDID&player=mse&fitToScreen=1&ws=$(urlenc "$WSURL")"
  STREAM_BW="#!action=stream&udid=$UDID&player=broadway&fitToScreen=1&ws=$(urlenc "$WSURL")"
  # links without the password (safe to show publicly)
  echo "$URL/$STREAM" > "$HOME/live-link.txt"
  {
    echo "LIVE_URL=$URL"
    echo "LIVE_STREAM=$STREAM"
  } >> "${GITHUB_ENV:-/dev/null}"

  # session log on the device itself: proves that the data survived the previous runs
  adb shell "echo \"$(date -u '+%F %H:%M') run ${GITHUB_RUN_ID:-local}\" >> /sdcard/Download/live-sessions.txt" || true
  SESSIONS=$(adb shell cat /sdcard/Download/live-sessions.txt 2>/dev/null | grep -c run)
  echo "Sessions on this device: $SESSIONS"
  if [ "$RESTORED" = 1 ]; then STATE="saved device restored, session #$SESSIONS (your files and apps are back)"; else STATE="new device"; fi
  SPEC="$(adb shell nproc 2>/dev/null | tr -d '\r') cores · RAM $DEV_RAM · storage $DEV_DATA · ${LCD_W}x${LCD_H} · stream 8 Mbit/s, 60 fps"
  echo "::notice title=Live emulator::$URL/$STREAM"
  summary "## 📱 Live emulator (ws-scrcpy)"
  summary ""
  summary "Device: $SPEC"
  summary ""
  summary "State: $STATE - it is saved again when the run ends or is cancelled."
  summary ""
  summary "| Player | Link |"
  summary "|---|---|"
  summary "| **WebCodecs** (fastest - Chrome / Edge / Android) | [open]($URL/$STREAM) |"
  summary "| H264 Converter (MSE) | [open]($URL/$STREAM_MSE) |"
  summary "| Broadway (works everywhere, slower) | [open]($URL/$STREAM_BW) |"
  summary "| Device list | [open]($URL/) |"
  summary ""
  summary "Login: user \`arena\` + the password given when the run was started (or append \`?k=<password>\` before the \`#\`)."
  summary "The link stops working when this run ends or is cancelled."

  if [ -n "${GH_TOKEN:-}" ] && [ -n "${GITHUB_REPOSITORY:-}" ]; then
    NUM=$(gh issue list -R "$GITHUB_REPOSITORY" --state open --search 'Live emulator in:title' \
          --json number,title -q '[.[] | select(.title=="Live emulator")][0].number' 2>/dev/null)
    if [ -z "$NUM" ] || [ "$NUM" = "null" ]; then
      NUM=$(gh issue create -R "$GITHUB_REPOSITORY" -t "Live emulator" \
            -b "Links of live emulator sessions are posted here." 2>/dev/null | grep -oE '[0-9]+$')
    fi
    [ -n "$NUM" ] && gh issue comment "$NUM" -R "$GITHUB_REPOSITORY" -b "📱 Live emulator is online for ${LIVE_MINUTES:-?} minutes (login: \`arena\` + your password)

- **Fast (WebCodecs):** $URL/$STREAM
- H264 Converter: $URL/$STREAM_MSE
- Broadway (any browser): $URL/$STREAM_BW

Device: $SPEC
State: $STATE - saved again when the run ends or is cancelled.

Run: ${GITHUB_SERVER_URL:-}/${GITHUB_REPOSITORY}/actions/runs/${GITHUB_RUN_ID:-}" > /dev/null 2>&1 || true
  fi
}

# Frees host disk space for big data partitions (low priority, after the link is out)
free_host_disk() {
  local need=$(( DISK_GB * 1024 * 1024 )) have
  have=$(free_kb "$(cat "$LOG/avd-home.txt" 2>/dev/null || echo "$ANDROID_AVD_HOME")")
  [ "${have:-0}" -ge "$need" ] && return 0
  sudo -n nice -n 19 ionice -c3 rm -rf /usr/share/dotnet /opt/ghc /usr/local/.ghcup /usr/local/share/boost \
    /opt/hostedtoolcache/CodeQL /usr/local/lib/android/sdk/ndk /usr/share/swift /usr/local/julia* 2>/dev/null || true
}

keep() {
  MIN="${1:-60}"
  ( free_host_disk ) > /dev/null 2>&1 &
  END=$(( $(date +%s) + MIN * 60 ))
  echo "Online until $(date -u -d "@$END" '+%H:%M UTC'). Cancel the run to stop earlier."
  while [ "$(date +%s)" -lt "$END" ]; do
    sleep 60
    if ! adb get-state > /dev/null 2>&1; then
      echo "::warning::Emulator went offline"; tail -n 30 "$LOG/emulator.txt"; break
    fi
    pgrep -f "cloudflared tunnel|localhost.run|pinggy.io" > /dev/null || { echo "::warning::Tunnel stopped"; break; }
    if ! curl -fs -o /dev/null http://localhost:8000/; then
      echo "ws-scrcpy died, restarting"
      ( cd "$WS_DIST" && WS_SCRCPY_CONFIG="$HOME/ws-scrcpy.yaml" node index.js ) >> "$LOG/ws-scrcpy.txt" 2>&1 &
    fi
    echo "$(date -u '+%H:%M') still online ($(( (END - $(date +%s)) / 60 )) min left)"
  done
}

# Shuts the emulator down cleanly and packs its data files (sparse-aware) for the Actions cache
save() {
  local avd
  avd="$(cat "$LOG/avd-home.txt" 2>/dev/null || echo "$ANDROID_AVD_HOME")/live.avd"
  [ -d "$avd" ] || { echo "No AVD at $avd - nothing to save"; return 1; }
  if adb get-state > /dev/null 2>&1; then
    echo "Flushing the device to disk"
    adb shell sync || true
    adb emu kill > /dev/null 2>&1 || true
  fi
  for i in $(seq 1 60); do
    pgrep -f "qemu-system|emulator -avd live" > /dev/null || break
    sleep 1
  done
  pkill -9 -f "qemu-system" 2>/dev/null || true
  rm -f "$avd"/*.lock "$avd"/hardware-qemu.ini.lock 2>/dev/null
  local files=""
  for f in $SAVE_FILES; do [ -f "$avd/$f" ] && files="$files $f"; done
  [ -n "$files" ] || { echo "No data files in $avd"; return 1; }
  mkdir -p "$SAVED_DIR"
  rm -f "$SAVED"
  echo "Packing:$files"
  ( cd "$avd" && ls -lsh $files )
  # --sparse: the 64 GB data partition only stores what is really used
  if ! ( cd "$avd" && tar --sparse -I 'zstd -T0 -3' -cf "$SAVED" $files ); then
    echo "::warning::Could not pack the device"; rm -f "$SAVED"; return 1
  fi
  echo "Saved device: $(du -h "$SAVED" | cut -f1)"
  echo "SAVE_OK=1" >> "${GITHUB_ENV:-/dev/null}"
}

case "${1:-}" in
  start) start ;;
  save) save ;;
  keep) keep "${2:-60}" ;;
  *) echo "usage: $0 start|keep <minutes>|save"; exit 2 ;;
esac
