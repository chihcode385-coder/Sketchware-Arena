#!/usr/bin/env bash
# Live Android emulator reachable from the browser.
#   Xvfb (virtual display) -> emulator window -> x11vnc (password) -> noVNC/websockify
#   -> Cloudflare quick tunnel (public https://*.trycloudflare.com link)
# Usage: live.sh start    (boots everything, prints the link)
#        live.sh keep <minutes>
set -uo pipefail

API="${LIVE_API:-30}"
PW="${LIVE_PASSWORD:?LIVE_PASSWORD missing}"
PKG="pro.sketchware"
LOG="$HOME/live-logs"
mkdir -p "$LOG"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export PATH="$SDK/platform-tools:$SDK/emulator:$SDK/cmdline-tools/latest/bin:$PATH"
export DISPLAY=:99
export ANDROID_AVD_HOME="$HOME/.android/avd"
export ANDROID_EMULATOR_HOME="$HOME/.android"
mkdir -p "$ANDROID_AVD_HOME"

summary() { [ -n "${GITHUB_STEP_SUMMARY:-}" ] && echo "$*" >> "$GITHUB_STEP_SUMMARY"; echo "$*"; }

start() {
  echo "::group::SDK packages (API $API)"
  IMG="system-images;android-$API;google_apis;x86_64"
  yes | sdkmanager --licenses > /dev/null 2>&1 || true
  sdkmanager --install emulator platform-tools "$IMG" > "$LOG/sdkmanager.txt" 2>&1 || { tail -20 "$LOG/sdkmanager.txt"; exit 1; }
  echo no | avdmanager create avd -n live -k "$IMG" -d pixel_5 -p "$ANDROID_AVD_HOME/live.avd" --force 2>&1 | tail -5
  if [ ! -f "$ANDROID_AVD_HOME/live.ini" ]; then
    # avdmanager wrote it somewhere else (XDG / ANDROID_USER_HOME); link it in
    INI=$(find "$HOME" -maxdepth 5 -name live.ini 2>/dev/null | head -1)
    [ -n "$INI" ] && cp "$INI" "$ANDROID_AVD_HOME/live.ini"
  fi
  [ -f "$ANDROID_AVD_HOME/live.ini" ] || { echo "::error::AVD not created"; exit 1; }
  emulator -list-avds
  CFG="$ANDROID_AVD_HOME/live.avd/config.ini"
  {
    echo "hw.keyboard=yes"
    echo "hw.ramSize=4096"
    echo "disk.dataPartition.size=6000M"
    echo "hw.gpu.enabled=yes"
    echo "hw.gpu.mode=swiftshader_indirect"
  } >> "$CFG"
  echo "::endgroup::"

  echo "::group::Virtual display + VNC"
  Xvfb :99 -screen 0 1080x1920x24 -ac > "$LOG/xvfb.txt" 2>&1 &
  sleep 2
  fluxbox > "$LOG/fluxbox.txt" 2>&1 &
  mkdir -p "$HOME/.vnc"
  x11vnc -storepasswd "$PW" "$HOME/.vnc/passwd" > /dev/null 2>&1
  x11vnc -display :99 -forever -shared -rfbauth "$HOME/.vnc/passwd" -rfbport 5900 \
    -noxdamage -bg -o "$LOG/x11vnc.txt" > /dev/null 2>&1
  NOVNC=/usr/share/novnc
  [ -f "$NOVNC/index.html" ] || ln -sf "$NOVNC/vnc.html" "$NOVNC/index.html" 2>/dev/null || true
  websockify --web "$NOVNC" 6080 localhost:5900 > "$LOG/websockify.txt" 2>&1 &
  echo "::endgroup::"

  echo "::group::Boot emulator"
  emulator -avd live -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot \
    -camera-back none -camera-front none > "$LOG/emulator.txt" 2>&1 &
  EMU_PID=$!
  sleep 10
  if ! kill -0 "$EMU_PID" 2>/dev/null; then
    echo "::error::Emulator exited"; cat "$LOG/emulator.txt"; exit 1
  fi
  timeout 300 adb wait-for-device || { echo "::error::Emulator not reachable by adb"; tail -40 "$LOG/emulator.txt"; exit 1; }
  for i in $(seq 1 120); do
    kill -0 "$EMU_PID" 2>/dev/null || { echo "::error::Emulator crashed"; tail -40 "$LOG/emulator.txt"; exit 1; }
    [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
    sleep 5
  done
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard > /dev/null 2>&1 || adb shell input keyevent 82
  adb shell settings put global window_animation_scale 0.5
  adb shell settings put global transition_animation_scale 0.5
  adb shell settings put global animator_duration_scale 0.5
  echo "::endgroup::"

  APK=$(find apk -name '*.apk' 2>/dev/null | head -1)
  if [ -n "$APK" ]; then
    echo "::group::Install $APK"
    adb install -r -g "$APK" || true
    adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow > /dev/null 2>&1 || true
    adb shell pm grant "$PKG" android.permission.READ_LOGS > /dev/null 2>&1 || true
    adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1 || true
    echo "::endgroup::"
  fi

  echo "::group::Public tunnel"
  curl -fsSL -o "$HOME/cloudflared" \
    https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64
  chmod +x "$HOME/cloudflared"
  "$HOME/cloudflared" tunnel --no-autoupdate --url http://localhost:6080 > "$LOG/cloudflared.txt" 2>&1 &
  URL=""
  for i in $(seq 1 60); do
    URL=$(grep -oE 'https://[a-z0-9-]+\.trycloudflare\.com' "$LOG/cloudflared.txt" | head -1)
    [ -n "$URL" ] && break
    sleep 2
  done
  echo "::endgroup::"
  [ -n "$URL" ] || { echo "::error::Tunnel did not start"; tail -30 "$LOG/cloudflared.txt"; exit 1; }

  LINK="$URL/vnc.html?autoconnect=true&resize=scale&reconnect=true&show_dot=true"
  echo "$LINK" > "$HOME/live-link.txt"
  echo "::notice title=Live emulator::$LINK"
  summary "## 📱 Live emulator"
  summary ""
  summary "**Link:** $LINK"
  summary ""
  summary "The VNC password is the one given when the run was started. The link stops working when this run ends or is cancelled."

  # Post the link on the \"Live emulator\" issue so it reaches the owner's notifications
  if [ -n "${GH_TOKEN:-}" ] && [ -n "${GITHUB_REPOSITORY:-}" ]; then
    NUM=$(gh issue list -R "$GITHUB_REPOSITORY" --state open --search 'Live emulator in:title' \
          --json number,title -q '[.[] | select(.title=="Live emulator")][0].number' 2>/dev/null)
    if [ -z "$NUM" ] || [ "$NUM" = "null" ]; then
      NUM=$(gh issue create -R "$GITHUB_REPOSITORY" -t "Live emulator" \
            -b "Links of live emulator sessions are posted here." 2>/dev/null | grep -oE '[0-9]+$')
    fi
    [ -n "$NUM" ] && gh issue comment "$NUM" -R "$GITHUB_REPOSITORY" \
      -b "📱 Live emulator is online for ${LIVE_MINUTES:-?} minutes: $LINK (run: ${GITHUB_SERVER_URL:-}/${GITHUB_REPOSITORY}/actions/runs/${GITHUB_RUN_ID:-})" \
      > /dev/null 2>&1 || true
  fi
}

keep() {
  MIN="${1:-60}"
  END=$(( $(date +%s) + MIN * 60 ))
  echo "Online until $(date -u -d "@$END" '+%H:%M UTC'). Cancel the run to stop earlier."
  while [ "$(date +%s)" -lt "$END" ]; do
    sleep 60
    if ! adb get-state > /dev/null 2>&1; then
      echo "::warning::Emulator went offline"; tail -30 "$LOG/emulator.txt"; break
    fi
    pgrep -f "cloudflared tunnel" > /dev/null || { echo "::warning::Tunnel stopped"; break; }
    echo "$(date -u '+%H:%M') still online ($(( (END - $(date +%s)) / 60 )) min left)"
  done
}

case "${1:-}" in
  start) start ;;
  keep) keep "${2:-60}" ;;
  *) echo "usage: $0 start|keep <minutes>"; exit 2 ;;
esac
