#!/usr/bin/env python3
"""Sharper, smoother stream for the live emulator (patches the ws-scrcpy sources before the build).

ws-scrcpy's defaults are made for slow links: WebCodecs/Broadway ask the device for 512 kbit/s,
24 fps and a 480x480 box, and "fit to screen" sizes the video in CSS pixels (a phone browser is
~400 px wide), so the picture is tiny, blurry and choppy.

  - WebCodecs / MSE: 8 Mbit/s, 60 fps, full device resolution
  - Broadway / TinyH264 (JavaScript decoders, CPU bound): 4 Mbit/s, 30 fps, full resolution
  - fit to screen counts device pixels (devicePixelRatio), so phones get a sharp picture

Usage: ws-scrcpy-quality.py <ws-scrcpy source dir>
"""
import pathlib
import re
import sys

src = pathlib.Path(sys.argv[1]) / "src" / "app"
player = src / "player"


def patch(path, pairs):
    text = path.read_text()
    for old, new in pairs:
        if isinstance(old, re.Pattern):
            text, n = old.subn(new, text)
        else:
            n = text.count(old)
            text = text.replace(old, new)
        if n == 0:
            sys.exit(f"ws-scrcpy-quality: '{old}' not found in {path}")
    path.write_text(text)
    print(f"patched {path.relative_to(src.parent.parent)}")


FAST = [
    (re.compile(r"bitrate: (524288|7340032),"), "bitrate: 8000000,"),
    (re.compile(r"maxFps: (24|60),"), "maxFps: 60,"),
    (re.compile(r"bounds: new Size\((480, 480|720, 720)\),"), "bounds: new Size(2400, 2400),"),
]
SOFT = [
    ("bitrate: 524288,", "bitrate: 4000000,"),
    ("maxFps: 24,", "maxFps: 30,"),
    ("bounds: new Size(480, 480),", "bounds: new Size(2400, 2400),"),
]

patch(player / "WebCodecsPlayer.ts", FAST)
patch(player / "MsePlayer.ts", FAST)
patch(player / "BasePlayer.ts", FAST)
patch(player / "BroadwayPlayer.ts", SOFT)
patch(player / "TinyH264Player.ts", SOFT)

patch(src / "googDevice" / "client" / "StreamClientScrcpy.ts", [(
    """        const body = document.body;
        const width = (body.clientWidth - this.controlButtons.clientWidth) & ~15;
        const height = body.clientHeight & ~15;""",
    """        const body = document.body;
        // device pixels, not CSS pixels: a phone browser is ~400 CSS px wide (live emulator patch)
        const dpr = Math.min(Math.max(window.devicePixelRatio || 1, 1), 3);
        const width = Math.round((body.clientWidth - this.controlButtons.clientWidth) * dpr) & ~15;
        const height = Math.round(body.clientHeight * dpr) & ~15;""",
)])
