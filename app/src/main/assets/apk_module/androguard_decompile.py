# APK -> Module (Sketchware Arena): Androguard's DAD decompiler, one .java file per class.
# usage: python3 androguard_decompile.py <apk> <out dir> <skipped packages a/b,c/d or ->
# prints "TOTAL n" then "PROGRESS done total class" lines (the app shows them), "DONE written errors" at the end.
import os
import re
import sys
import time

apk, out = sys.argv[1], sys.argv[2]
skip = [p for p in (sys.argv[3] if len(sys.argv) > 3 else "-").split(",") if p and p != "-"]

try:
    from loguru import logger
    logger.remove()
except Exception:
    pass
from androguard.misc import AnalyzeAPK

print("STAGE analyse", flush=True)
a, dexes, dx = AnalyzeAPK(apk)


def skipped(name):
    return any(name == p or name.startswith(p + "/") for p in skip)


classes = []
for d in dexes:
    for c in d.get_classes():
        name = c.get_name()[1:-1]
        top = name.rsplit("/", 1)
        simple = top[-1]
        # inner classes are written inside their outer class by DAD
        if "$" in simple[1:]:
            continue
        pkg = top[0] if len(top) == 2 else ""
        if skipped(pkg):
            continue
        classes.append((name, c))
print("TOTAL %d" % len(classes), flush=True)
written = errors = 0
last = 0
for i, (name, c) in enumerate(classes, 1):
    try:
        src = c.get_source()
    except Exception as e:  # DAD fails on some methods / classes
        errors += 1
        src = "// Androguard (DAD) could not decompile %s: %s\n" % (name.replace("/", "."), e)
    if "/" not in name:
        # DAD keeps the descriptor's L in default-package class names ("class La")
        src = re.sub(r"\b(class|interface|enum) L" + re.escape(name) + r"\b", r"\1 " + name, src, count=1)
    path = os.path.join(out, name + ".java")
    os.makedirs(os.path.dirname(path) or out, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        pkg = name.rsplit("/", 1)[0].replace("/", ".") if "/" in name else ""
        if pkg and not src.lstrip().startswith("package "):
            f.write("package %s;\n\n" % pkg)
        f.write(src)
    written += 1
    now = time.time()
    if now - last > 0.5 or i == len(classes):
        last = now
        print("PROGRESS %d %d %s" % (i, len(classes), name.replace("/", ".")), flush=True)
print("DONE %d %d" % (written, errors), flush=True)
