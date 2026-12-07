#!/usr/bin/env python3
# Sketchware Arena: replays UI tests recorded on the cloud emulator (generated file, updated by the app).
#
# A test is a JSON file: {"name", "package", "steps": [{"type": "tap", "x": 0.5, "y": 0.3, "delay": 800}, ...]}
# Positions are relative to the screen (0..1). Step types: tap, long_press, swipe, scroll, text, key,
# assert_text (text or regex that must become visible), wait.
#
# For every test the app is reinstalled (clean data), started, and the steps are replayed with adb.
# A test fails when the app crashes or stops responding (ANR), or a checked text doesn't appear.
# Output (--out): results.json, summary.md, report.html, screenshots after every step and a video.
#
# Usage: replay.py --apk app.apk [--package com.my.app] --tests DIR_OR_FILES... --out DIR
import argparse
import glob
import html
import json
import os
import re
import subprocess
import sys
import time

ADB = os.environ.get("ADB", "adb")
MIN_DELAY = 0.35   # seconds between steps at least (lets the UI react)
MAX_DELAY = 5.0    # long pauses while recording are shortened
APP_START_TIMEOUT = 30


def adb(*args, timeout=60, binary=False):
    try:
        out = subprocess.run([ADB, *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
        return out.stdout if binary else out.stdout.decode("utf-8", "replace")
    except subprocess.TimeoutExpired:
        return b"" if binary else ""


def shell(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def screen_size():
    out = shell("wm size")
    m = re.search(r"Override size:\s*(\d+)x(\d+)", out) or re.search(r"Physical size:\s*(\d+)x(\d+)", out)
    if not m:
        return 720, 1560
    w, h = int(m.group(1)), int(m.group(2))
    # landscape: wm size reports the natural (portrait) size
    rot = re.search(r"mCurrentRotation=(?:ROTATION_)?(\d+)", shell("dumpsys input | grep -m1 -i rotation"))
    if rot and rot.group(1) in ("1", "90", "3", "270"):
        w, h = h, w
    return w, h


def package_of(apk):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    for aapt in sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "aapt")), reverse=True):
        try:
            out = subprocess.run([aapt, "dump", "badging", apk], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=60).stdout.decode()
            m = re.search(r"package: name='([^']+)'", out)
            if m:
                return m.group(1)
        except Exception:
            pass
    return ""


def crash_log(pkg):
    out = adb("logcat", "-d", "-b", "crash")
    lines = out.splitlines()
    for i, line in enumerate(lines):
        if "Process: " + pkg in line:
            start = max(0, i - 2)
            block = [lines[start]] if start < i else []
            for l in lines[i:i + 60]:
                block.append(l)
            return "\n".join(block).strip()
    return ""


def anr_log(pkg):
    out = adb("logcat", "-d", "-s", "ActivityManager:E")
    m = re.search(r"ANR in " + re.escape(pkg) + r".*", out)
    return m.group(0) if m else ""


def focused_package():
    out = shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
    m = re.search(r"\b([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/", out)
    return m.group(1) if m else ""


def ui_texts():
    """Texts and content descriptions on the screen (uiautomator)."""
    for _ in range(3):
        out = shell("uiautomator dump /sdcard/arena-ui.xml > /dev/null 2>&1; cat /sdcard/arena-ui.xml", timeout=30)
        if "<hierarchy" in out:
            texts = []
            for attr in ("text", "content-desc"):
                for m in re.finditer(attr + r'="([^"]*)"', out):
                    value = html.unescape(m.group(1)).strip()
                    if value:
                        texts.append(value)
            return texts
        time.sleep(0.5)
    return None


def type_text(text):
    """adb's input text only knows ASCII; spaces are %s and shell characters are escaped."""
    if any(ord(c) > 126 or (ord(c) < 32 and c != "\n") for c in text):
        return False
    for i, part in enumerate(text.split("\n")):
        if i > 0:
            shell("input keyevent 66")
        if part:
            escaped = re.sub(r"([\\'\"`$&|;<>()*~!#?\[\]{}^])", r"\\\1", part).replace(" ", "%s")
            shell("input text " + escaped)
    return True


def px(v, size):
    return str(int(round(max(0.0, min(1.0, float(v))) * (size - 1))))


def describe(step):
    t = step.get("type")
    pct = lambda k: int(round(float(step.get(k, 0)) * 100))
    if t == "tap":
        return "Tap at %d%%, %d%%" % (pct("x"), pct("y"))
    if t == "long_press":
        return "Long press at %d%%, %d%%" % (pct("x"), pct("y"))
    if t == "swipe":
        return "Swipe %d%%,%d%% \u2192 %d%%,%d%%" % (pct("x1"), pct("y1"), pct("x2"), pct("y2"))
    if t == "scroll":
        return "Scroll %d" % int(step.get("v", 0))
    if t == "text":
        return 'Type "%s"' % step.get("text", "")
    if t == "key":
        return "Key %s" % step.get("name", step.get("code"))
    if t == "assert_text":
        return ("Check pattern /%s/" if step.get("regex") else 'Check text "%s"') % step.get("text", "")
    if t == "wait":
        return "Wait %d ms" % int(step.get("ms", 0))
    return str(t)


def matches(step, texts):
    want = step.get("text", "")
    if step.get("regex"):
        try:
            rx = re.compile(want)
        except re.error:
            return False
        return any(rx.search(t) for t in texts)
    return any(want in t for t in texts) or any(want.lower() == t.lower() for t in texts)


def run_step(step, w, h):
    """Performs one step. Returns (ok, message)."""
    t = step.get("type")
    if t == "tap":
        shell("input tap %s %s" % (px(step["x"], w), px(step["y"], h)))
    elif t == "long_press":
        x, y = px(step["x"], w), px(step["y"], h)
        shell("input swipe %s %s %s %s %d" % (x, y, x, y, max(600, int(step.get("ms", 800)))))
    elif t == "swipe":
        shell("input swipe %s %s %s %s %d" % (px(step["x1"], w), px(step["y1"], h), px(step["x2"], w), px(step["y2"], h),
                                              max(80, min(3000, int(step.get("ms", 300))))))
    elif t == "scroll":
        x, y = float(step.get("x", 0.5)), float(step.get("y", 0.5))
        dy = max(-0.4, min(0.4, 0.12 * int(step.get("v", 0))))
        dx = max(-0.4, min(0.4, 0.12 * int(step.get("h", 0))))
        shell("input swipe %s %s %s %s 250" % (px(x, w), px(y, h), px(x + dx, w), px(y + dy, h)))
    elif t == "text":
        if not type_text(step.get("text", "")):
            return True, "skipped: adb can only type ASCII text"
    elif t == "key":
        shell("input keyevent %d" % int(step.get("code", 4)))
    elif t == "wait":
        time.sleep(min(60, int(step.get("ms", 1000)) / 1000.0))
    elif t == "assert_text":
        deadline = time.time() + min(60, int(step.get("timeout", 8000)) / 1000.0)
        texts = []
        while True:
            texts = ui_texts() or []
            if matches(step, texts):
                return True, ""
            if time.time() >= deadline:
                break
            time.sleep(0.7)
        visible = ", ".join('"%s"' % x for x in texts[:12])
        return False, '%s not found on the screen. Visible: %s' % (
            "/" + step.get("text", "") + "/" if step.get("regex") else '"' + step.get("text", "") + '"', visible or "nothing")
    else:
        return True, "skipped: unknown step type " + str(t)
    return True, ""


def load_tests(paths):
    files = []
    for p in paths:
        if os.path.isdir(p):
            files += sorted(glob.glob(os.path.join(p, "*.json")))
        elif os.path.isfile(p):
            files.append(p)
    tests = []
    for f in files:
        try:
            with open(f, encoding="utf-8") as fh:
                data = json.load(fh)
            if isinstance(data.get("steps"), list):
                data.setdefault("name", os.path.splitext(os.path.basename(f))[0])
                data["file"] = os.path.basename(f)
                tests.append(data)
        except Exception as e:
            print("Skipping %s: %s" % (f, e))
    return tests


def safe(name):
    return re.sub(r"[^A-Za-z0-9._-]+", "_", name).strip("_")[:60] or "test"


def run_test(index, test, apk, pkg, out_dir, reinstall=True):
    name = test.get("name") or "Test %d" % (index + 1)
    folder = "%02d-%s" % (index + 1, safe(name))
    test_dir = os.path.join(out_dir, folder)
    os.makedirs(test_dir, exist_ok=True)
    result = {"name": name, "file": test.get("file", ""), "folder": folder, "passed": False, "error": "",
              "failed_step": -1, "crash": "", "steps": [], "video": ""}
    started = time.time()
    print("\n=== %s (%d steps)" % (name, len(test["steps"])))

    if reinstall:
        adb("uninstall", pkg, timeout=120)
        install = adb("install", "-r", "-g", "-t", apk, timeout=300)
        if "Success" not in install:
            result["error"] = "Installing the APK failed: " + install.strip().splitlines()[-1] if install.strip() else "Installing the APK failed"
            return result
        shell("appops set %s MANAGE_EXTERNAL_STORAGE allow" % pkg)
    else:
        shell("am force-stop " + pkg)
    adb("logcat", "-c")
    adb("logcat", "-b", "crash", "-c")
    shell("input keyevent KEYCODE_WAKEUP")
    shell("rm -f /sdcard/arena-test.mp4")
    recorder = subprocess.Popen([ADB, "shell", "screenrecord", "--time-limit", "180", "--bit-rate", "2000000", "/sdcard/arena-test.mp4"],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % pkg)
        deadline = time.time() + APP_START_TIMEOUT
        while time.time() < deadline and focused_package() != pkg:
            crash = crash_log(pkg)
            if crash:
                break
            time.sleep(0.5)
        time.sleep(1.5)
        crash = crash_log(pkg)
        if crash:
            result.update(error="The app crashed on start", crash=crash, failed_step=0)
            capture(test_dir, "start.png")
            return result
        if focused_package() != pkg:
            print("warning: %s isn't in the foreground (focused: %s)" % (pkg, focused_package()))
        w, h = screen_size()
        result["screen"] = {"w": w, "h": h}

        for i, step in enumerate(test["steps"]):
            delay = float(step.get("delay", 800)) / 1000.0
            time.sleep(max(MIN_DELAY, min(MAX_DELAY, delay)))
            desc = describe(step)
            ok, message = run_step(step, w, h)
            time.sleep(0.25)
            shot = "%02d.png" % (i + 1)
            capture(test_dir, shot)
            entry = {"index": i + 1, "type": step.get("type"), "description": desc, "ok": ok, "message": message, "screenshot": folder + "/" + shot}
            crash = crash_log(pkg)
            anr = "" if crash else anr_log(pkg)
            if ok and (crash or anr):
                ok = False
                entry["ok"] = False
                entry["message"] = "The app crashed" if crash else "The app stopped responding (ANR)"
                result["crash"] = crash or anr
            result["steps"].append(entry)
            print("  %s %d. %s%s" % ("\u2705" if ok else "\u274c", i + 1, desc, " \u2014 " + entry["message"] if entry["message"] else ""))
            if not ok:
                result["failed_step"] = i + 1
                result["error"] = "Step %d (%s): %s" % (i + 1, desc, entry["message"])
                return result

        time.sleep(1.5)
        crash = crash_log(pkg)
        if crash:
            result.update(error="The app crashed after the last step", crash=crash, failed_step=len(test["steps"]))
            return result
        capture(test_dir, "end.png")
        result["passed"] = True
        return result
    finally:
        result["seconds"] = round(time.time() - started, 1)
        shell("pkill -INT screenrecord")
        try:
            recorder.wait(timeout=10)
        except subprocess.TimeoutExpired:
            recorder.kill()
        time.sleep(1.5)
        video = os.path.join(test_dir, "video.mp4")
        adb("pull", "/sdcard/arena-test.mp4", video, timeout=120)
        if os.path.isfile(video) and os.path.getsize(video) > 0:
            result["video"] = folder + "/video.mp4"
        if result["crash"]:
            with open(os.path.join(test_dir, "crash.txt"), "w", encoding="utf-8") as fh:
                fh.write(result["crash"])


def capture(test_dir, name):
    data = adb("exec-out", "screencap", "-p", timeout=30, binary=True)
    if data and data[:4] == b"\x89PNG":
        with open(os.path.join(test_dir, name), "wb") as fh:
            fh.write(data)


def write_report(out_dir, results, pkg):
    passed = sum(1 for r in results if r["passed"])
    total = len(results)
    with open(os.path.join(out_dir, "results.json"), "w", encoding="utf-8") as fh:
        json.dump({"package": pkg, "passed": passed, "total": total, "tests": results}, fh, ensure_ascii=False, indent=1)

    md = ["## Recorded UI tests: %d/%d passed" % (passed, total), "", "| Test | Result | Time |", "|---|---|---|"]
    for r in results:
        md.append("| %s | %s | %ss |" % (r["name"].replace("|", "/"), "\u2705 passed" if r["passed"] else "\u274c " + r["error"].replace("|", "/")[:200], r.get("seconds", "")))
    with open(os.path.join(out_dir, "summary.md"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(md) + "\n")

    parts = ["<!doctype html><meta charset=utf-8><title>UI tests</title><style>body{font-family:sans-serif;margin:16px}"
             "img{width:180px;border:1px solid #ccc;margin:4px}figure{display:inline-block;margin:4px;vertical-align:top;width:190px}"
             "figcaption{font-size:12px}.bad{color:#c00}.ok{color:#080}pre{background:#f4f4f4;padding:8px;overflow:auto}</style>",
             "<h1>%d/%d passed</h1>" % (passed, total)]
    for r in results:
        parts.append("<h2 class=%s>%s %s</h2>" % ("ok" if r["passed"] else "bad", "\u2705" if r["passed"] else "\u274c", html.escape(r["name"])))
        if r["error"]:
            parts.append("<p class=bad>%s</p>" % html.escape(r["error"]))
        if r["video"]:
            parts.append('<video src="%s" controls width=270></video><br>' % html.escape(r["video"]))
        for s in r["steps"]:
            parts.append('<figure><img src="%s" loading=lazy><figcaption class=%s>%d. %s %s</figcaption></figure>' % (
                html.escape(s["screenshot"]), "ok" if s["ok"] else "bad", s["index"], html.escape(s["description"]), html.escape(s["message"])))
        if r["crash"]:
            parts.append("<pre>%s</pre>" % html.escape(r["crash"]))
    with open(os.path.join(out_dir, "report.html"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(parts))

    if passed == total:
        line = "All %d recorded test%s passed" % (total, "" if total == 1 else "s")
    else:
        first = next(r for r in results if not r["passed"])
        line = "%d of %d test%s failed. %s: %s" % (total - passed, total, "" if total == 1 else "s", first["name"], first["error"])
    with open(os.path.join(out_dir, "summary.txt"), "w", encoding="utf-8") as fh:
        fh.write(line)
    return passed == total, line


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--package", default="")
    ap.add_argument("--tests", nargs="+", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--no-reinstall", action="store_true", help="keep the installed app and its data")
    args = ap.parse_args()

    os.makedirs(args.out, exist_ok=True)
    tests = load_tests(args.tests)
    pkg = args.package or next((t.get("package") for t in tests if t.get("package")), "") or package_of(args.apk)
    if not tests:
        write_report(args.out, [], pkg)
        print("No tests found")
        return 2
    if not pkg:
        print("Couldn't find the package name of the app")
        return 2
    shell("settings put global window_animation_scale 0")
    shell("settings put global transition_animation_scale 0")
    shell("settings put global animator_duration_scale 0")
    shell("settings put system screen_off_timeout 2147483647")
    results = [run_test(i, t, args.apk, pkg, args.out, not args.no_reinstall) for i, t in enumerate(tests)]
    ok, line = write_report(args.out, results, pkg)
    print("\n" + line)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as fh, open(os.path.join(args.out, "summary.md"), encoding="utf-8") as md:
            fh.write(md.read())
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
