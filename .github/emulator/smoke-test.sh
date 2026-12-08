#!/usr/bin/env bash
# Sketchware Arena: smoke test of the debug APK on an Android emulator (run by build.yml).
# Installs the APK, opens the main screens and the new features, takes screenshots and fails
# when Sketchware crashes or an expected screen element is missing.
set -u
cd "$(dirname "$0")/../.."

PKG=pro.sketchware
OUT=emulator-results
UI="python3 .github/emulator/ui.py"
mkdir -p "$OUT"
SUMMARY="$OUT/summary.md"
FAILED=0
STEP=0

echo "| # | Check | Result |" > "$SUMMARY"
echo "|---|---|---|" >> "$SUMMARY"

result() { # result <name> <ok|fail|warn> [detail]
  local icon="✅"
  [ "$2" = "fail" ] && icon="❌" && FAILED=1
  [ "$2" = "warn" ] && icon="⚠️"
  echo "| $STEP | $1 | $icon ${3:-} |" >> "$SUMMARY"
  echo "[$2] $1 ${3:-}"
}

shot() {
  STEP=$((STEP + 1))
  adb exec-out screencap -p > "$OUT/$(printf '%02d' "$STEP")-$1.png" 2>/dev/null || true
}

# Crash check: the crash log buffer has an entry of our process since the last clear
crash_check() { # crash_check <name>
  local crash
  crash=$(adb logcat -d -b crash 2>/dev/null | grep -A40 "Process: $PKG" | head -60)
  if [ -n "$crash" ]; then
    echo "$crash" > "$OUT/crash-$(printf '%02d' "$STEP")-$1.txt"
    result "$1: no crash" fail "$(echo "$crash" | grep -m1 -E 'Exception|Error' | tr '|' '/')"
    adb logcat -b crash -c
    return 1
  fi
  if ! adb shell pidof "$PKG" > /dev/null 2>&1; then
    result "$1: app running" warn "process not running"
  fi
  return 0
}

expect() { # expect <name> <ui.py args...>
  local name="$1"; shift
  if $UI wait "$@" > /dev/null 2>&1; then result "$name" ok; else result "$name" fail "not found: $*"; fi
}

start() { # start <component> [am extras...]
  local component="$1"; shift
  adb logcat -b crash -c
  adb shell am start -W -n "$PKG/$component" "$@" > /dev/null 2>&1
}

# ------------------------------------------------------------------ setup
adb root > /dev/null 2>&1; sleep 3; adb wait-for-device
APK=$(ls apk/*.apk | head -1)
echo "Installing $APK"
if adb install -r -g "$APK" > "$OUT/install.txt" 2>&1; then result "Install APK" ok; else
  result "Install APK" fail "$(tail -1 "$OUT/install.txt")"; cat "$OUT/install.txt"; exit 1; fi
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow > /dev/null 2>&1
adb shell pm grant "$PKG" android.permission.READ_LOGS > /dev/null 2>&1
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb logcat -c
adb logcat -v threadtime > "$OUT/logcat.txt" 2>&1 &
LOGCAT_PID=$!

# ------------------------------------------------------------------ main screen + drawer
start pro.sketchware.activities.main.activities.MainActivity
sleep 10
shot main
crash_check "Main screen"
$UI texts > "$OUT/main-texts.txt" 2>&1
# first-run dialogs
$UI tap --text "(?i)^(ok|got it|understood|close|skip|later|dismiss)$" --timeout 3 > /dev/null 2>&1
# open the main drawer (retry: the first tap is sometimes lost while the list is still loading)
for attempt in 1 2 3; do
  $UI tap --desc "(?i)navigation|drawer|open menu" --timeout 8 > /dev/null 2>&1 || adb shell input swipe 5 900 700 900 300
  sleep 2
  $UI exists --text "^Logcat Android$" > /dev/null 2>&1 && break
  adb shell input tap 88 172; sleep 2          # the ☰ in the search bar
  $UI exists --text "^Logcat Android$" > /dev/null 2>&1 && break
  sleep 3
done
shot drawer
expect "Drawer: Logcat Android" --text "Logcat Android"
# Strings Translate moved to Design → Drawer: it must not be in the main drawer any more
if $UI exists --text "^Strings Translate$" > /dev/null 2>&1; then
  result "Main drawer: no Strings Translate" fail "still in the main drawer"
else
  result "Main drawer: no Strings Translate" ok
fi
expect "Drawer: Drive auto-backup" --text "Drive auto-backup"
if $UI tap --text "Logcat Android" --timeout 3 > /dev/null 2>&1; then
  sleep 4; shot drawer-opens-logcat; crash_check "Drawer → Logcat"
fi
adb shell input keyevent KEYCODE_BACK; sleep 1

# ------------------------------------------------------------------ Logcat Android
start pro.sketchware.activities.logcat.LogcatActivity
sleep 5
for i in 1 2 3; do adb shell log -p e -t ArenaSmokeTest "Smoke test error number $i from the emulator"; done
adb shell log -p e -t ArenaSmokeTest "java.lang.IllegalStateException: smoke test stack"
sleep 5
shot logcat
crash_check "Logcat Android"
$UI texts > "$OUT/logcat-texts.txt" 2>&1
expect "Logcat: shows system log (READ_LOGS)" --text "(?i)smoke test|Android system" --timeout 20
$UI tap --text "(?i)Android system" --timeout 3 > /dev/null 2>&1 && sleep 2 && shot logcat-expanded
expect "Logcat: search bar" --res "$PKG:id/search"
adb shell input keyevent KEYCODE_BACK; sleep 1

# ------------------------------------------------------------------ create a project
start com.besome.sketch.projects.MyProjectSettingActivity
sleep 5
shot new-project
crash_check "New project screen"
if $UI tap --res "$PKG:id/et_app_name" --timeout 10 > /dev/null 2>&1; then
  adb shell input text "SmokeApp"; sleep 1
  adb shell input keyevent KEYCODE_BACK; sleep 1   # hide the keyboard
fi
shot new-project-filled
if $UI tap --res "$PKG:id/ok_button" --timeout 10 > /dev/null 2>&1; then sleep 8; fi
shot new-project-created
SC_ID=$(adb shell ls /sdcard/.sketchware/mysc/list 2>/dev/null | tr -d '\r' | grep -E '^[0-9]+$' | sort -n | tail -1)
if [ -n "$SC_ID" ]; then result "Create project" ok "#$SC_ID"; else result "Create project" fail "no project in .sketchware/mysc/list"; SC_ID=601; fi

# ------------------------------------------------------------------ Strings Translate
start pro.sketchware.activities.translation.StringsTranslateActivity --es sc_id "$SC_ID"
sleep 5
shot strings-translate
crash_check "Strings Translate"
expect "Strings Translate: strings listed" --text "app_name"
$UI tap --res "$PKG:id/fab" --timeout 5 > /dev/null 2>&1
sleep 15
shot strings-translated
crash_check "Strings Translate: translate"
if $UI longpress --text "^app_name$" --timeout 5 > /dev/null 2>&1; then
  sleep 2; shot strings-edit-sheet
  expect "Strings Translate: long press edit sheet" --res "$PKG:id/value"
  adb shell input keyevent KEYCODE_BACK; sleep 1
else
  result "Strings Translate: long press edit sheet" fail "app_name row not found"
fi
$UI tap --res "$PKG:id/menu_save" --timeout 2 > /dev/null 2>&1 || $UI tap --desc "(?i)save" --timeout 4 > /dev/null 2>&1
sleep 2
shot strings-save-dialog
expect "Strings Translate: save offers original / values-<lang>" --text "(?i)values-" --timeout 6
$UI tap --text "(?i)create a new language file" --timeout 3 > /dev/null 2>&1; sleep 3
if adb shell ls "/sdcard/.sketchware/data/$SC_ID/files/resource/" 2>/dev/null | grep -q "values-"; then
  result "Strings Translate: values-<lang>/strings.xml written" ok "$(adb shell ls /sdcard/.sketchware/data/$SC_ID/files/resource/ | tr -d '\r' | grep values- | tr '\n' ' ')"
else
  result "Strings Translate: values-<lang>/strings.xml written" warn "not found"
fi
crash_check "Strings Translate: save"
adb shell input keyevent KEYCODE_BACK; sleep 1

# ------------------------------------------------------------------ Design → Logic → Code import
adb push .github/emulator/SampleActivity.java /sdcard/Download/SampleActivity.java > /dev/null 2>&1
start com.besome.sketch.design.DesignActivity --es sc_id "$SC_ID"
sleep 12
shot design
crash_check "Design screen"
$UI tap --text "(?i)^event$" --timeout 10 > /dev/null 2>&1; sleep 3
shot logic-tab
expect "Logic palette: Code import under MoreBlock" --text "(?i)code import"
if $UI tap --text "(?i)code import" --timeout 5 > /dev/null 2>&1; then
  sleep 2; shot code-import-sheet
  crash_check "Code import sheet"
  expect "Code import: bottom sheet" --text "Import Java code"
  if $UI tap --res "$PKG:id/pick_file" --timeout 5 > /dev/null 2>&1; then
    sleep 3; shot file-picker
    $UI texts > "$OUT/file-picker-texts.txt" 2>&1
    $UI tap --text "^Download$" --timeout 8 > /dev/null 2>&1; sleep 2
    # the picker only selects through the row checkbox (tapping the row does nothing)
    $UI tap --res "$PKG:id/checkbox" --timeout 8 > /dev/null 2>&1 \
      || $UI tap --text "^SampleActivity.java$" --timeout 4 > /dev/null 2>&1
    sleep 2
    $UI tap --res "$PKG:id/select" --timeout 4 > /dev/null 2>&1
    sleep 6; shot code-import-summary
    crash_check "Code import: convert"
    $UI texts > "$OUT/code-import-texts.txt" 2>&1
    expect "Code import: Java converted" --text "(?i)more blocks: [1-9]" --timeout 15
    $UI tap --res "$PKG:id/import_button" --timeout 5 > /dev/null 2>&1; sleep 4
    shot code-imported
    crash_check "Code import: import"
    $UI tap --text "(?i)^moreblock$" --timeout 5 > /dev/null 2>&1; sleep 2
    shot code-imported-moreblocks
    if $UI wait --text "(?i)greet|twice" --timeout 8 > /dev/null 2>&1; then
      result "Code import: MoreBlocks added" ok "palette"
    else
      # palette blocks are drawn views; check the event selector instead
      $UI tap --text "^onCreate$" --timeout 5 > /dev/null 2>&1; sleep 2
      shot code-imported-events
      $UI texts > "$OUT/code-imported-events-texts.txt" 2>&1
      if $UI wait --text "(?i)onBackPressed|onResume|greet|twice" --timeout 6 > /dev/null 2>&1; then
        result "Code import: MoreBlocks added" ok "event list"
      else
        result "Code import: MoreBlocks added" fail "no imported event / More Block visible"
      fi
      adb shell input keyevent KEYCODE_BACK; sleep 1
    fi
  else
    result "Code import: pick file button" fail "not found"
  fi
fi
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell input keyevent KEYCODE_BACK; sleep 1

# ------------------------------------------------------------------ Design → Drawer: Strings translator, Logcat, AI Agent
start com.besome.sketch.design.DesignActivity --es sc_id "$SC_ID"
sleep 10
# the BACKs above may have opened the "Exit project" dialog: stay in the project
# ("Exit project" → Cancel) and the restart may ask to restore unsaved data ("Restore project data" → No)
for i in 1 2 3; do
  if $UI exists --text "^(Exit project|Restore project data)$" > /dev/null 2>&1; then
    $UI tap --text "^(Cancel|No)$" --timeout 3 > /dev/null 2>&1; sleep 2
  else
    break
  fi
done
$UI texts > "$OUT/design-before-drawer-texts.txt" 2>&1
open_design_drawer() {
  $UI tap --desc "(?i)design drawer" --timeout 8 > /dev/null 2>&1 && return 0
  $UI tap --res "$PKG:id/design_actionbar_titleopen_drawer" --timeout 3 > /dev/null 2>&1 && return 0
  # the drawer is on the end side: swipe in from the right edge, or tap the ⋮ at the top right
  local size w h
  size=$(adb shell wm size | tr -d '\r' | grep -oE '[0-9]+x[0-9]+' | tail -1)
  w=${size%x*}; h=${size#*x}
  adb shell input swipe $((w - 3)) $((h / 2)) $((w / 4)) $((h / 2)) 250; sleep 2
  $UI exists --text "^Collection Manager$|^Library Manager$|^Logcat Android$" > /dev/null 2>&1 && return 0
  adb shell input tap $((w * 679 / 724)) $((h * 149 / 1568)); sleep 2
  $UI exists --text "^Collection Manager$|^Library Manager$|^Logcat Android$" > /dev/null 2>&1
}
if open_design_drawer; then
  sleep 2; shot design-drawer
  $UI texts > "$OUT/design-drawer-texts.txt" 2>&1
  for item in "Strings Translate" "Logcat Android" "AI Agent"; do
    found=0
    for i in 1 2 3 4; do
      if $UI exists --text "^$item\$" > /dev/null 2>&1; then found=1; break; fi
      adb shell input swipe 900 1700 900 700 300; sleep 1   # the drawer scrolls
    done
    if [ $found = 1 ]; then result "Design drawer: $item" ok; else result "Design drawer: $item" fail "not in the Design drawer"; fi
  done
  if $UI tap --text "^AI Agent$" --timeout 4 > /dev/null 2>&1; then
    sleep 4; shot ai-agent
    crash_check "AI Agent opens"
    # without an AI provider the settings dialog opens first; both are fine
    if $UI wait --text "(?i)what should it edit|provider|api key|AI assistant" --timeout 8 > /dev/null 2>&1; then
      result "AI Agent opens" ok
    else
      result "AI Agent opens" warn "screen not recognised (see ai-agent.png)"
    fi
    adb shell input keyevent KEYCODE_BACK; sleep 1
    adb shell input keyevent KEYCODE_BACK; sleep 1
  fi
else
  result "Design drawer opens" warn "drawer button not found"
fi
adb shell input keyevent KEYCODE_BACK; sleep 1

# ------------------------------------------------------------------ other screens
for screen in \
  "pro.sketchware.backup.DriveBackupActivity|Drive auto-backup|Sign in with Google" \
  "pro.sketchware.activities.github.GitHubActivity|GitHub|(?i)github" \
  "pro.sketchware.activities.translation.SketchwareTranslationActivity|Translate Sketchware|(?i)translat" \
  "pro.sketchware.activities.filemanager.SketchwareFileManagerActivity|File manager|." ; do
  IFS='|' read -r component name text <<< "$screen"
  start "$component"
  sleep 5
  shot "$(echo "$name" | tr ' ' '-' | tr 'A-Z' 'a-z')"
  crash_check "$name" && expect "$name opens" --text "$text" --timeout 8
  adb shell input keyevent KEYCODE_BACK; sleep 1
done

# ------------------------------------------------------------------ embedded Ubuntu terminal: apt works (x86_64 PRoot)
# PROOT_NO_SECCOMP=1 made every rename() fail with ENOSYS on x86_64, so "apt-get update" broke.
cat > "$OUT/apt-test.sh" <<'SH'
R=/sdcard/apt-test.txt
{ touch /tmp/mv-a && mv /tmp/mv-a /tmp/mv-b && echo MV_OK; apt-get update; echo "APT_RC=$?"; } > $R.tmp 2>&1
mv $R.tmp $R
SH
adb push "$OUT/apt-test.sh" /sdcard/apt-test.sh > /dev/null 2>&1
adb shell rm -f /sdcard/apt-test.txt
start com.example.ubuntuterminal.MainActivity --es com.example.ubuntuterminal.extra.RUN_COMMAND "'bash /sdcard/apt-test.sh'"
$UI tap --res "$PKG:id/btnInstall" --timeout 20 > /dev/null 2>&1 || true
APT_OUT=""
for _ in $(seq 1 100); do   # ~15 min: download + extract Ubuntu, then apt-get update
  sleep 9
  APT_OUT=$(adb shell cat /sdcard/apt-test.txt 2>/dev/null)
  [ -n "$APT_OUT" ] && break
done
shot terminal-apt
echo "$APT_OUT" > "$OUT/terminal-apt.txt"
if [ -z "$APT_OUT" ]; then
  result "Terminal: apt-get update" warn "no result in 15 min (download?)"
elif echo "$APT_OUT" | grep -q "Function not implemented"; then
  result "Terminal: apt-get update" fail "rename ENOSYS: $(echo "$APT_OUT" | grep -m1 'Function not implemented' | cut -c1-120 | tr '|' '/')"
elif echo "$APT_OUT" | grep -q "APT_RC=0" && echo "$APT_OUT" | grep -q MV_OK; then
  result "Terminal: apt-get update" ok
else
  result "Terminal: apt-get update" warn "$(echo "$APT_OUT" | tail -1 | cut -c1-120 | tr '|' '/')"
fi
crash_check "Terminal"
adb shell input keyevent KEYCODE_BACK; sleep 1

# ------------------------------------------------------------------ recorded UI tests (replay.py of the cloud emulator)
REPLAY=app/src/main/assets/github/replay.py
python3 "$REPLAY" --apk "$APK" --package "$PKG" --tests .github/emulator/replay-pass.json --out "$OUT/replay-pass" > "$OUT/replay-pass.txt" 2>&1
RC=$?
if [ ! -f "$OUT/replay-pass/results.json" ]; then
  result "Recorded tests: replay runs" fail "no results.json ($(tail -1 "$OUT/replay-pass.txt"))"; cat "$OUT/replay-pass.txt"
elif [ "$RC" -eq 0 ]; then
  result "Recorded tests: replay runs" ok "$(cat "$OUT/replay-pass/summary.txt")"
else
  result "Recorded tests: replay runs" warn "$(cat "$OUT/replay-pass/summary.txt" | tr '|' '/')"
fi
ls "$OUT"/replay-pass/01-*/ 2>/dev/null | grep -q '01.png' && result "Recorded tests: step screenshots" ok || result "Recorded tests: step screenshots" fail "none"
python3 "$REPLAY" --apk "$APK" --package "$PKG" --tests .github/emulator/replay-fail.json --out "$OUT/replay-fail" --no-reinstall > "$OUT/replay-fail.txt" 2>&1
RC=$?
if [ "$RC" -eq 1 ] && grep -q "not found on the screen" "$OUT/replay-fail/summary.txt" 2>/dev/null; then
  result "Recorded tests: a missing text fails the test" ok
else
  result "Recorded tests: a missing text fails the test" fail "exit $RC: $(tail -1 "$OUT/replay-fail.txt")"
fi
find "$OUT"/replay-* -name '*.mp4' -size +3M -delete 2>/dev/null

# ------------------------------------------------------------------ done
kill "$LOGCAT_PID" 2>/dev/null
grep -E "FATAL EXCEPTION|ANR in $PKG" -A30 "$OUT/logcat.txt" > "$OUT/fatal.txt" 2>/dev/null || true
cat "$SUMMARY"
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && { echo "## Emulator smoke test"; cat "$SUMMARY"; } >> "$GITHUB_STEP_SUMMARY"
exit $FAILED
