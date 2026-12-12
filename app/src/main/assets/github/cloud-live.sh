#!/usr/bin/env bash
# Sketchware Arena "Run on Cloud Emulator" (generated file, updated automatically by the app).
#
#   emulator (headless, KVM, 720p, Android 4.0.3 - 17) --scrcpy-server H.264, full resolution--> screen.py
#   (WebSocket; WebCodecs in the browser / WebView; Android 4.x: screenshots) --> Caddy (password / cookie)
#   --> public tunnel (Cloudflare, localhost.run or pinggy)
#
# Usage: live.sh status <pending|success|failure|error> <description> [url]
#        live.sh boot             (starts the emulator in the background)
#        live.sh start            (waits for boot, installs run/app.apk, publishes the link)
#        live.sh keep <minutes>
#        live.sh tests            (waits for boot, replays the recorded tests in run/tests with replay.py)
set -uo pipefail

API="${LIVE_API:-30}"
case "$API" in ''|*[!0-9]*) API=30 ;; esac
[ "$API" -lt 15 ] && API=15
[ "$API" -eq 20 ] && API=21
[ "$API" -gt 37 ] && API=37
PKG="${LIVE_PACKAGE:-}"
LOG="$HOME/live-logs"
SCRCPY_VERSION="3.3.4"
SCREEN_PY="$(cd "$(dirname "$0")" && pwd)/screen.py"
mkdir -p "$LOG"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export PATH="$SDK/platform-tools:$SDK/emulator:$SDK/cmdline-tools/latest/bin:$PATH"
export ANDROID_AVD_HOME="$HOME/.android/avd"
export ANDROID_EMULATOR_HOME="$HOME/.android"
mkdir -p "$ANDROID_AVD_HOME"
LCD_W=720
LCD_H=1560
LCD_DPI=320

status() { # status <state> <description> [url]
  [ -n "${GH_TOKEN:-}" ] && [ -n "${GITHUB_REPOSITORY:-}" ] && [ -n "${GITHUB_SHA:-}" ] || { echo "status: $*"; return 0; }
  local args=(-X POST "repos/$GITHUB_REPOSITORY/statuses/$GITHUB_SHA" -f "state=$1" -f "context=cloud-emulator" -f "description=${2:0:139}")
  [ -n "${3:-}" ] && args+=(-f "target_url=$3")
  gh api "${args[@]}" > /dev/null 2>&1 || echo "couldn't publish status: $2"
  echo "status: $1 - $2"
}

wait_url() { # wait_url <logfile> <regex> <seconds>
  local u=""
  for _ in $(seq 1 "$3"); do
    u=$(grep -oE "$2" "$1" 2>/dev/null | head -1)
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
    sleep 15
  done
  mkdir -p "$HOME/.ssh"
  [ -f "$HOME/.ssh/id_ed25519" ] || ssh-keygen -q -t ed25519 -N "" -f "$HOME/.ssh/id_ed25519"
  local SSH_OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ServerAliveInterval=30 -o ServerAliveCountMax=3 -o ExitOnForwardFailure=yes"
  # shellcheck disable=SC2086
  ( sleep infinity | ssh -T $SSH_OPTS -R "80:localhost:$port" nokey@localhost.run -- --output json ) > "$LOG/tunnel-localhostrun.txt" 2>&1 &
  if u=$(wait_url "$LOG/tunnel-localhostrun.txt" '[a-z0-9]+\.lhr\.(life|pro)' 40); then
    echo "https://$u"; return 0
  fi
  # shellcheck disable=SC2086
  ( sleep infinity | ssh -tt -p 443 $SSH_OPTS "-R0:localhost:$port" free@a.pinggy.io ) > "$LOG/tunnel-pinggy.txt" 2>&1 &
  if u=$(wait_url "$LOG/tunnel-pinggy.txt" 'https://[a-z0-9]+-[0-9]+-[0-9]+-[0-9]+-[0-9]+\.[a-z0-9.-]+' 40); then
    echo "$u"; return 0
  fi
  return 1
}

# Android version name of an API level (for the status messages)
android_name() {
  case "$1" in
    15) echo "4.0.3" ;; 16) echo "4.1" ;; 17) echo "4.2" ;; 18) echo "4.3" ;; 19) echo "4.4" ;;
    21) echo "5.0" ;; 22) echo "5.1" ;; 23) echo "6.0" ;; 24) echo "7.0" ;; 25) echo "7.1" ;;
    26) echo "8.0" ;; 27) echo "8.1" ;; 28) echo "9" ;; 29) echo "10" ;; 30) echo "11" ;; 31) echo "12" ;;
    32) echo "12L" ;; 33) echo "13" ;; 34) echo "14" ;; 35) echo "15" ;; 36) echo "16" ;; 37) echo "17" ;;
    *) echo "API $1" ;;
  esac
}

# System images to try, best first (x86_64 from Android 5.0, x86 for Android 4.x; Android 17 is "android-37.0")
image_candidates() {
  local p="android-$API"
  [ "$API" -ge 37 ] && p="android-$API.0"
  # chosen in the app: google_apis (default, Google Play services + root), google_apis_playstore (Play Store,
  # no root) or default (AOSP, no Google apps)
  case "${LIVE_IMAGE:-}" in
    google_apis_playstore|default)
      echo "system-images;$p;$LIVE_IMAGE;x86_64"
      [ "$API" -le 30 ] && echo "system-images;$p;$LIVE_IMAGE;x86"
      ;;
  esac
  if [ "$API" -ge 21 ] && [ "$API" -le 25 ]; then
    # Android 5.0 - 7.1: the x86_64 images can hang before adb starts (Android 6.0 did on the runners)
    echo "system-images;$p;google_apis;x86"
    echo "system-images;$p;google_apis;x86_64"
    echo "system-images;$p;default;x86"
    echo "system-images;$p;default;x86_64"
  elif [ "$API" -ge 21 ]; then
    echo "system-images;$p;google_apis;x86_64"
    echo "system-images;$p;default;x86_64"
    [ "$API" -le 30 ] && echo "system-images;$p;google_apis;x86"
  else
    echo "system-images;$p;google_apis;x86"
    echo "system-images;$p;default;x86"
  fi
}

# sdkmanager with every license prompt answered. `yes | sdkmanager` must not be used as is: with pipefail the
# pipeline fails (yes is killed by SIGPIPE, status 141) even when the install worked - every image "failed".
sdkm() {
  { yes 2>/dev/null || true; } | sdkmanager "$@"
}

# Last lines of the sdkmanager log (its progress bar uses carriage returns)
sdk_log_tail() {
  tr '\r' '\n' < "$LOG/sdkmanager.txt" | grep -v '^\s*\[' | grep -v '^\s*$' | tail -n 15
}

boot() {
  status pending "Booting the Android $(android_name "$API") emulator"
  sdkm --licenses > /dev/null 2>&1 || true
  echo "disk: $(df -h "$SDK" | awk 'NR==2 {print $4 " free"}')"
  if ! sdkm --install emulator platform-tools > "$LOG/sdkmanager.txt" 2>&1 \
      || [ ! -x "$SDK/emulator/emulator" ] || [ ! -x "$SDK/platform-tools/adb" ]; then
    sdk_log_tail; status failure "Couldn't install the emulator"; exit 1
  fi
  IMG=""
  for c in $(image_candidates); do
    # an image that didn't boot (device_ready retries with the next one)
    grep -qxF "$c" "$HOME/live-tried-images" 2>/dev/null && continue
    DIR="$SDK/$(echo "$c" | tr ';' '/')"
    echo "installing $c"
    sdkm --install "$c" >> "$LOG/sdkmanager.txt" 2>&1 || echo "sdkmanager returned an error for $c"
    # the install worked if the image is there (whatever sdkmanager returned)
    if [ -f "$DIR/system.img" ] || [ -f "$DIR/system.img.qcow2" ] || ls "$DIR"/*.img > /dev/null 2>&1; then
      IMG="$c"; break
    fi
    rm -rf "$DIR"  # a half-installed image only takes disk space
  done
  [ -n "$IMG" ] || { sdk_log_tail; status failure "No Android $(android_name "$API") system image could be installed"; exit 1; }
  echo "system image: $IMG"
  echo "$IMG" > "$HOME/live-image"
  RAM=4096
  [ "$API" -lt 21 ] && RAM=1536
  case "$IMG" in *";x86") [ "$RAM" -gt 2048 ] && RAM=2048 ;; esac
  echo no | avdmanager create avd -n live -k "$IMG" -d pixel_5 -p "$ANDROID_AVD_HOME/live.avd" --force > /dev/null 2>&1
  if [ ! -f "$ANDROID_AVD_HOME/live.ini" ]; then
    INI=$(find "$HOME" -maxdepth 5 -name live.ini 2>/dev/null | head -1)
    [ -n "$INI" ] && cp "$INI" "$ANDROID_AVD_HOME/live.ini"
  fi
  [ -f "$ANDROID_AVD_HOME/live.ini" ] || { status failure "Couldn't create the emulator"; exit 1; }
  CFG="$ANDROID_AVD_HOME/live.avd/config.ini"
  sed -i -E '/^(hw\.lcd\.(width|height|density)|hw\.cpu\.ncore|hw\.ramSize|vm\.heapSize|hw\.keyboard|disk\.dataPartition\.size|hw\.gpu\.(enabled|mode)|hw\.audioInput|hw\.audioOutput|hw\.camera\.(back|front)|hw\.gps|showDeviceFrame|skin\.[a-z]+)\s*=/d' "$CFG"
  NCPU=$(nproc)
  # Leave a CPU to the host side (GPU emulation, adb, the streamer, the tunnel): an emulator on every vCPU
  # froze under load. 4 vCPUs (ubuntu-latest) -> 3 cores, 2 vCPUs -> 2 cores.
  NCORE=$(( NCPU - 1 )); [ "$NCORE" -gt 4 ] && NCORE=4; [ "$NCORE" -lt 2 ] && NCORE=2
  {
    echo "hw.lcd.width=$LCD_W"
    echo "hw.lcd.height=$LCD_H"
    echo "hw.lcd.density=$LCD_DPI"
    echo "hw.cpu.ncore=$NCORE"
    echo "hw.ramSize=$RAM"
    echo "vm.heapSize=512"
    echo "hw.keyboard=yes"
    echo "disk.dataPartition.size=6000M"
    echo "hw.gpu.enabled=yes"
    echo "hw.gpu.mode=swiftshader_indirect"
    echo "hw.audioInput=no"
    echo "hw.audioOutput=no"
    echo "hw.camera.back=none"
    echo "hw.camera.front=none"
    echo "hw.gps=yes"
    echo "showDeviceFrame=no"
  } >> "$CFG"
  ACCEL=on
  if [ ! -w /dev/kvm ]; then
    sudo chmod 666 /dev/kvm 2>/dev/null || true
    if [ ! -w /dev/kvm ]; then
      echo "::warning::/dev/kvm isn't available: the emulator runs without hardware acceleration (very slow)"
      ACCEL=off
    fi
  fi
  echo "emulator: $NCORE cores, ${RAM} MB, accel $ACCEL"
  nohup emulator -avd live -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot \
    -accel "$ACCEL" -netfast -no-metrics -camera-back none -camera-front none > "$LOG/emulator.txt" 2>&1 &
  echo $! > "$HOME/emulator.pid"
  sleep 8
  if ! kill -0 "$(cat "$HOME/emulator.pid")" 2>/dev/null; then
    RETRY_GPU=swiftshader_indirect
    [ "$API" -lt 21 ] && RETRY_GPU=guest
    nohup emulator -avd live -no-window -gpu "$RETRY_GPU" -noaudio -no-boot-anim -no-snapshot \
      -accel "$ACCEL" > "$LOG/emulator.txt" 2>&1 &
    echo $! > "$HOME/emulator.pid"
  fi
}

# Waits for adb and sys.boot_completed; 1 if the emulator didn't come up.
wait_boot() {
  EMU_PID=$(cat "$HOME/emulator.pid" 2>/dev/null)
  timeout "$1" adb wait-for-device || { echo "adb didn't see the emulator after $1 s"; return 1; }
  for _ in $(seq 1 120); do
    kill -0 "$EMU_PID" 2>/dev/null || { echo "the emulator stopped"; return 1; }
    [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && return 0
    sleep 4
  done
  echo "Android didn't finish booting"
  return 1
}

device_ready() {
  status pending "Waiting for Android to finish booting"
  if ! wait_boot 240; then
    tail -n 25 "$LOG/emulator.txt"
    # the image hung: boot the next image of this Android version once
    cat "$HOME/live-image" >> "$HOME/live-tried-images" 2>/dev/null
    kill "$(cat "$HOME/emulator.pid" 2>/dev/null)" 2>/dev/null; sleep 3
    pkill -9 -f qemu-system 2>/dev/null; adb kill-server > /dev/null 2>&1
    if ! (boot); then exit 1; fi
    status pending "Waiting for Android to finish booting (another system image)"
    wait_boot 300 || { tail -n 40 "$LOG/emulator.txt"; status failure "The emulator didn't start"; exit 1; }
  fi
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard > /dev/null 2>&1 || adb shell input keyevent 82
  if [ "$API" -ge 17 ]; then
    adb shell settings put global window_animation_scale 0
    adb shell settings put global transition_animation_scale 0
    adb shell settings put global animator_duration_scale 0
  fi
  adb shell settings put system screen_off_timeout 2147483647 > /dev/null 2>&1 || true
  # "System UI isn't responding" / ANR dialogs made the screen look frozen
  adb shell settings put global hide_error_dialogs 1 > /dev/null 2>&1 || true
  adb shell settings put global package_verifier_enable 0 > /dev/null 2>&1 || true
  adb shell svc power stayon true > /dev/null 2>&1 || true
  [ "$API" -lt 21 ] && adb shell input keyevent 82 > /dev/null 2>&1
  for p in com.google.android.apps.youtube.music com.google.android.youtube com.google.android.projection.gearhead \
           com.google.android.apps.maps com.google.android.gm com.google.android.apps.photos com.google.android.apps.docs \
           com.google.android.videos com.google.android.music com.google.android.apps.tachyon \
           com.google.android.apps.wellbeing com.google.android.apps.googleassistant; do
    adb shell pm disable-user --user 0 "$p" > /dev/null 2>&1 || true
  done
}

detect_package() {
  if [ -z "$PKG" ]; then
    AAPT=$(ls -d "$SDK"/build-tools/*/aapt 2>/dev/null | sort -V | tail -1)
    [ -n "$AAPT" ] && PKG=$("$AAPT" dump badging "$1" 2>/dev/null | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
  fi
}

tests() {
  device_ready
  APK=run/app.apk
  [ -f "$APK" ] || { status failure "No APK to test"; exit 1; }
  detect_package "$APK"
  N=$(ls run/tests/*.json 2>/dev/null | wc -l)
  [ "$N" -gt 0 ] || { status failure "No recorded tests were uploaded"; exit 1; }
  RUN_URL="${GITHUB_SERVER_URL:-https://github.com}/${GITHUB_REPOSITORY:-}/actions/runs/${GITHUB_RUN_ID:-}"
  status pending "Running $N recorded test(s)" "$RUN_URL"
  OUT="${GITHUB_WORKSPACE:-$PWD}/test-report"
  python3 .github/emulator/replay.py --apk "$APK" ${PKG:+--package "$PKG"} --tests run/tests --out "$OUT"
  RC=$?
  LINE=$(cat "$OUT/summary.txt" 2>/dev/null || echo "The test runner failed (see the run log)")
  if [ "$RC" -eq 0 ]; then status success "$LINE" "$RUN_URL"; else status failure "$LINE" "$RUN_URL"; fi
  return "$RC"
}

# Screen streamer: screen.py (aiohttp) + scrcpy-server (Android 5.0+) on localhost:8000
start_screen() {
  if [ ! -x "$HOME/screen-venv/bin/python" ]; then
    python3 -m venv "$HOME/screen-venv" > "$LOG/screen-venv.txt" 2>&1 || return 1
    "$HOME/screen-venv/bin/pip" install -q aiohttp pillow >> "$LOG/screen-venv.txt" 2>&1 || return 1
  fi
  if [ "$API" -ge 21 ] && [ ! -s "$HOME/scrcpy-server" ]; then
    curl -fsSL -o "$HOME/scrcpy-server" \
      "https://github.com/Genymobile/scrcpy/releases/download/v$SCRCPY_VERSION/scrcpy-server-v$SCRCPY_VERSION" \
      || echo "couldn't download scrcpy-server, using screenshots"
  fi
  [ -f "$SCREEN_PY" ] || return 1
  SCREEN_PORT=8000 LIVE_API="$API" SCRCPY_SERVER="$HOME/scrcpy-server" SCRCPY_VERSION="$SCRCPY_VERSION" \
    nohup "$HOME/screen-venv/bin/python" "$SCREEN_PY" >> "$LOG/screen.txt" 2>&1 &
  for _ in $(seq 1 30); do curl -fs -o /dev/null http://localhost:8000/health && return 0; sleep 1; done
  return 1
}

start() {
  device_ready

  APK=run/app.apk
  [ -f "$APK" ] || { status failure "No APK to install"; exit 1; }
  detect_package "$APK"
  status pending "Installing the app"
  INSTALL_FLAGS=(-r)
  [ "$API" -ge 21 ] && INSTALL_FLAGS+=(-t)
  [ "$API" -ge 23 ] && INSTALL_FLAGS+=(-g)
  if ! adb install "${INSTALL_FLAGS[@]}" "$APK" > "$LOG/install.txt" 2>&1; then
    cat "$LOG/install.txt"
    status failure "Installing the APK failed: $(tail -n 1 "$LOG/install.txt")"
    exit 1
  fi
  if [ -n "$PKG" ]; then
    adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow > /dev/null 2>&1 || true
    adb logcat -c || true
    adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1 || true
  fi

  status pending "Starting the screen stream"
  start_screen || { tail -n 30 "$LOG/screen.txt"; status failure "The screen streamer didn't start"; exit 1; }

  PW="${LIVE_PASSWORD:?}"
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
  for _ in $(seq 1 15); do curl -s -o /dev/null http://localhost:8080/ && break; sleep 1; done

  status pending "Opening the public link"
  URL=$(open_tunnel 8080)
  [ -n "$URL" ] || { status failure "No tunnel could be opened"; exit 1; }
  END=$(( $(date +%s) + ${LIVE_MINUTES:-30} * 60 ))
  echo "$URL" > "$HOME/live-url.txt"
  echo "::notice title=Cloud emulator::$URL"
  status success "Online until $(date -u -d "@$END" '+%H:%M') UTC${PKG:+ · $PKG}" "$URL"
}

keep() {
  MIN="${1:-30}"
  END=$(( $(date +%s) + MIN * 60 ))
  URL=$(cat "$HOME/live-url.txt" 2>/dev/null)
  CRASHES=0
  STUCK=0
  while [ "$(date +%s)" -lt "$END" ]; do
    sleep 20
    # adb (or the device) stopped answering: reconnect instead of leaving a frozen screen
    if ! timeout 15 adb shell echo ok > /dev/null 2>&1; then
      STUCK=$(( STUCK + 1 ))
      echo "::warning::The emulator isn't answering ($STUCK)"
      timeout 15 adb reconnect > /dev/null 2>&1 || true
      if [ "$STUCK" -ge 2 ]; then
        adb kill-server > /dev/null 2>&1 || true
        timeout 20 adb start-server > /dev/null 2>&1 || true
        timeout 60 adb wait-for-device || true
      fi
      if [ "$STUCK" -ge 6 ]; then
        kill -0 "$(cat "$HOME/emulator.pid" 2>/dev/null)" 2>/dev/null || { echo "::warning::Emulator went offline"; break; }
      fi
      continue
    fi
    STUCK=0
    adb get-state > /dev/null 2>&1 || { echo "::warning::Emulator went offline"; break; }
    # dismiss an ANR dialog ("isn't responding") left on the screen: Wait
    WINDOWS=$(timeout 10 adb shell dumpsys window 2>/dev/null || true)
    if printf '%s' "$WINDOWS" | grep -c "mCurrentFocus=.*Application Not Responding" > /dev/null; then
      echo "dismissing an ANR dialog"
      adb shell input keyevent KEYCODE_BACK > /dev/null 2>&1 || true
    fi
    pgrep -f "cloudflared tunnel|localhost.run|pinggy.io" > /dev/null || { echo "::warning::Tunnel stopped"; break; }
    if ! curl -fs -o /dev/null http://localhost:8000/health; then
      echo "the screen streamer stopped, restarting"
      start_screen || true
    fi
    if [ -n "$PKG" ]; then
      if [ "$API" -ge 21 ]; then
        N=$(adb logcat -b crash -d 2>/dev/null | grep -c "Process: $PKG" || true)
      else
        N=$(adb logcat -d -s AndroidRuntime:E 2>/dev/null | grep -c "Process: $PKG" || true)
      fi
      if [ "${N:-0}" -gt "$CRASHES" ]; then
        CRASHES=$N
        status success "The app crashed ($N) - see the crash screen · online until $(date -u -d "@$END" '+%H:%M') UTC" "$URL"
      fi
    fi
  done
}

case "${1:-}" in
  status) status "${2:-pending}" "${3:-}" "${4:-}" ;;
  boot) boot ;;
  start) start ;;
  keep) keep "${2:-30}" ;;
  tests) tests; exit $? ;;
  *) echo "usage: $0 status|boot|start|keep|tests"; exit 2 ;;
esac
