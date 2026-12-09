#!/usr/bin/env bash
# Emulator diagnostics (run by diag.yml): soft keyboard in the code editor.
set -u
OUT=diag-results; mkdir -p "$OUT"
PKG=pro.sketchware
adb root > /dev/null 2>&1; sleep 3; adb wait-for-device
APK=$(ls apk/*.apk | head -1)
adb install -r -g "$APK" > /dev/null 2>&1 && echo "installed $APK"
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow > /dev/null 2>&1
SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}
echo "screen $W x $H"
echo "show_ime_with_hard_keyboard=$(adb shell settings get secure show_ime_with_hard_keyboard)"
adb shell dumpsys input_method | grep -iE "hardkeyboard|mHardKeyboard" | head -3
adb shell 'echo "hello world" > /sdcard/Download/t.txt; cp /sdcard/Download/t.txt /sdcard/Download/T.java; cp /sdcard/Download/t.txt /sdcard/Download/logic.txt'
n=0
check() { # check <label>
  n=$((n+1))
  adb shell input tap $((W/2)) $((H/2)); sleep 3
  local shown
  shown=$(adb shell dumpsys input_method | grep -oE "mInputShown=(true|false)" | head -1)
  echo "[$1] $shown"
  adb shell dumpsys input_method | grep -E "mServedView|mCurFocusedWindowSoftInputMode|mCurAttribute|inputType" | head -4 | sed 's/^/    /'
  adb exec-out screencap -p > "$OUT/$(printf %02d $n)-$1.png"
  adb shell input keyevent KEYCODE_BACK; sleep 1; adb shell input keyevent KEYCODE_BACK; sleep 1
}
for mode in 0 1; do
  adb shell settings put secure show_ime_with_hard_keyboard $mode
  for f in t.txt T.java logic.txt; do
    adb shell am start -W -n "$PKG/mod.hey.studios.code.SrcCodeEditor" --es title "$f" --es content "/sdcard/Download/$f" > /dev/null
    sleep 4
    check "editor-$f-hwime$mode"
  done
done
adb logcat -d | grep -iE "inputmethod|FATAL|ime" | tail -40 > "$OUT/logcat.txt"
