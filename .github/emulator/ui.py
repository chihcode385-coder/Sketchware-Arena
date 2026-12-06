#!/usr/bin/env python3
"""Tiny uiautomator helper for the emulator smoke test.

  ui.py tap|longpress|wait|exists  [--text REGEX] [--res ID] [--desc REGEX] [--timeout SEC] [--index N]
  ui.py texts                       print all visible texts
Exit code 0 = found (and tapped), 1 = not found.
"""
import argparse
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], capture_output=True, timeout=timeout)


def dump():
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", timeout=40)
        out = adb("exec-out", "cat", "/sdcard/ui.xml").stdout
        try:
            return ET.fromstring(out)
        except ET.ParseError:
            time.sleep(1)
    return None


def nodes(root):
    if root is None:
        return []
    return list(root.iter("node"))


def match(node, args):
    if args.text and not re.search(args.text, node.get("text", "") or ""):
        return False
    if args.res and node.get("resource-id", "") != args.res:
        return False
    if args.desc and not re.search(args.desc, node.get("content-desc", "") or ""):
        return False
    return True


def center(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def main():
    p = argparse.ArgumentParser()
    p.add_argument("action", choices=["tap", "longpress", "wait", "exists", "texts"])
    p.add_argument("--text")
    p.add_argument("--res")
    p.add_argument("--desc")
    p.add_argument("--timeout", type=float, default=15)
    p.add_argument("--index", type=int, default=0)
    args = p.parse_args()

    if args.action == "texts":
        for n in nodes(dump()):
            t = n.get("text") or n.get("content-desc")
            if t:
                print(f"{t!r} {n.get('resource-id', '')} {n.get('bounds')}")
        return 0

    deadline = time.time() + args.timeout
    while True:
        found = [n for n in nodes(dump()) if match(n, args)]
        if len(found) > args.index:
            node = found[args.index]
            if args.action in ("tap", "longpress"):
                c = center(node)
                if c is None:
                    return 1
                if args.action == "tap":
                    adb("shell", "input", "tap", str(c[0]), str(c[1]))
                else:
                    adb("shell", "input", "swipe", str(c[0]), str(c[1]), str(c[0]), str(c[1]), "900")
            print(f"found: text={node.get('text')!r} res={node.get('resource-id')} bounds={node.get('bounds')}")
            return 0
        if time.time() >= deadline or args.action == "exists":
            print(f"not found: text={args.text} res={args.res} desc={args.desc}", file=sys.stderr)
            return 1
        time.sleep(1.5)


if __name__ == "__main__":
    sys.exit(main())
