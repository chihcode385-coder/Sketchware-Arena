#!/usr/bin/env python3
# Sketchware Arena "Run on Cloud Emulator": screen streamer (generated file, updated automatically by the app).
#
# Android 5.0+ : scrcpy-server (H.264 at the device's full resolution, high bit rate) -> WebSocket -> WebCodecs
#                in the browser / WebView, drawn 1:1 on a canvas (sharp, no rescaling on the device).
# Android 4.x  : (or a browser without WebCodecs) PNG screenshots -> JPEG frames, input through `adb shell input`.
#
# The page sends scrcpy control messages (touch, key, text, scroll) on the same WebSocket.
# Usage: SCREEN_PORT=8000 LIVE_API=34 python3 screen.py
import asyncio
import collections
import io
import json
import os
import random
import shlex
import shutil
import socket
import sqlite3
import struct
import sys
import tempfile
import time

from aiohttp import WSMsgType, web

try:
    from PIL import Image
except ImportError:  # JPEG mode then sends PNG
    Image = None

API = float((os.environ.get("LIVE_API") or "30").split("-")[0] or 30)
PORT = int(os.environ.get("SCREEN_PORT", "8000"))
SERVER_JAR = os.environ.get("SCRCPY_SERVER", os.path.expanduser("~/scrcpy-server"))
SERVER_VERSION = os.environ.get("SCRCPY_VERSION", "3.3.4")
# The encoder runs inside the emulator (software H.264): a moderate bit rate / frame rate keeps the guest
# responsive (8 Mbps / 30 fps starved the emulator's CPUs and froze it).
BIT_RATE = int(os.environ.get("LIVE_BITRATE", "4000000"))
MAX_FPS = int(os.environ.get("LIVE_FPS", "24"))
MAX_SIZE = int(os.environ.get("LIVE_MAX_SIZE", "0"))
DEVICE_JAR_FORMAT = "/data/local/tmp/scrcpy-server-%08x.jar"
# Video frames the viewer hasn't confirmed yet. Above this the network (tunnel / phone connection) is behind:
# frames are dropped until the next key frame instead of queueing up, so the screen never lags behind the touches.
MAX_IN_FLIGHT = int(os.environ.get("LIVE_MAX_IN_FLIGHT", "6"))


def nodelay(writer):
    """Small control packets (touches) must not wait for Nagle / delayed ACKs (~40 ms each)."""
    try:
        sock = writer.get_extra_info("socket")
        if sock is not None:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    except Exception:
        pass

_push_lock = asyncio.Lock()
# the device's H.264 encoder doesn't work with scrcpy (Android 5.0 emulator): screenshots from then on
_scrcpy_broken = False


class EncoderBroken(Exception):
    """scrcpy-server started but couldn't encode a single frame."""
# Only one viewer streams at a time: every viewer has its own encoder on the device, and a page reconnecting
# (or the app + a browser tab) used to pile them up until the emulator hung.
_sessions = set()


def log(*args):
    print(time.strftime("%H:%M:%S"), *args, flush=True)


async def adb(*args, timeout=60):
    proc = await asyncio.create_subprocess_exec("adb", *args, stdout=asyncio.subprocess.PIPE,
                                                stderr=asyncio.subprocess.STDOUT)
    try:
        out, _ = await asyncio.wait_for(proc.communicate(), timeout)
    except asyncio.TimeoutError:
        proc.kill()
        return -1, b""
    return proc.returncode, out


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def to_i16fp(value):
    """scrcpy scroll values: [-16, 16] as signed 16-bit fixed point of value / 16."""
    v = max(-1.0, min(1.0, value / 16.0))
    i = int(round(v * 0x8000))
    return max(-0x8000, min(0x7FFF, i))


def convert_control(data):
    """Page -> scrcpy 3.x. Scroll events arrive in the old ws-scrcpy layout (int32 amounts)."""
    if len(data) >= 21 and data[0] == 3:
        x, y, w, h, hs, vs = struct.unpack(">iiHHii", data[1:21])
        return struct.pack(">BiiHHhhi", 3, x, y, w, h, to_i16fp(hs), to_i16fp(vs), 0)
    if len(data) == 1 and data[0] == 4:
        return bytes([4, 0]) + bytes([4, 1])
    return data


class Scrcpy:
    """One scrcpy-server per viewer (H.264)."""

    def __init__(self, ws):
        self.ws = ws
        self.proc = None
        self.port = None
        self.video = None
        self.control = None
        self.scid = None
        self.sent = 0          # video packets sent
        self.acked = -1        # packets the page confirmed (-1: the page doesn't send acks)
        self.last_keyframe_request = 0.0
        self.dropped = 0

    def on_ack(self, n):
        try:
            self.acked = max(self.acked, int(n))
        except (TypeError, ValueError):
            pass

    async def run(self):
        await self.status("Starting the screen")
        no_frames = 0
        for attempt in range(4):
            header = None
            try:
                await self.launch()
                reader = self.video[0]
                header = struct.unpack(">III", await reader.readexactly(12))
                first = await self.packet(reader)
                break
            except (RuntimeError, asyncio.IncompleteReadError, ConnectionError, OSError) as e:
                # right after boot (Android 6.0) or while the previous viewer's server stops, a server can stop
                # before its first frame: start another one
                if self.ws.closed:
                    raise asyncio.IncompleteReadError(b"", None)
                await self.stop_server()
                if header is not None:
                    no_frames += 1
                    if no_frames >= 2:
                        raise EncoderBroken()
                if attempt == 3:
                    raise RuntimeError(str(e) or type(e).__name__)
                log("scrcpy-server stopped before the first frame, retrying")
                await asyncio.sleep(1.5 * (attempt + 1))
        asyncio.ensure_future(self.drain_device_messages())
        codec, width, height = header
        log("video", hex(codec), width, height)
        await self.ws.send_bytes(b"\x01" + struct.pack(">II", width, height))
        await self.ws.send_bytes(first)
        dropping = False
        while True:
            pkt = await self.packet(reader)
            kind = pkt[0]
            if kind == 3:
                dropping = False  # a key frame: the picture is complete again
            elif kind == 4:
                behind = self.acked >= 0 and self.sent - self.acked > MAX_IN_FLIGHT
                if dropping or behind:
                    if not dropping:
                        dropping = True
                    self.dropped += 1
                    now = time.monotonic()
                    if now - self.last_keyframe_request > 1.0:
                        self.last_keyframe_request = now
                        asyncio.ensure_future(self.keyframe())
                    continue
            if kind in (3, 4):
                self.sent += 1
            await self.ws.send_bytes(pkt)

    @staticmethod
    async def packet(reader):
        """The next H.264 packet: kind byte (2 config, 3 key frame, 4 frame) + data."""
        pts_flags, size = struct.unpack(">QI", await reader.readexactly(12))
        data = await reader.readexactly(size)
        if pts_flags & (1 << 63):
            kind = 2  # codec config (SPS/PPS)
        elif pts_flags & (1 << 62):
            kind = 3  # key frame
        else:
            kind = 4
        return bytes([kind]) + data

    async def launch(self):
        scid = random.randint(1, 0x7FFFFFFF)
        self.scid = scid
        self.video = None
        # scrcpy-server deletes its jar when it starts: every server gets its own copy
        jar = DEVICE_JAR_FORMAT % scid
        async with _push_lock:
            rc, out = await adb("push", SERVER_JAR, jar)
        if rc != 0:
            raise RuntimeError("adb push failed: " + out.decode(errors="replace")[-300:])
        self.port = free_port()
        await adb("forward", "tcp:%d" % self.port, "localabstract:scrcpy_%08x" % scid)
        args = ["scid=%08x" % scid, "log_level=info", "tunnel_forward=true", "audio=false", "control=true",
                "video_codec=h264", "max_size=%d" % MAX_SIZE, "video_bit_rate=%d" % BIT_RATE, "max_fps=%d" % MAX_FPS,
                "video_codec_options=i-frame-interval:int=3", "send_device_meta=false",
                "clipboard_autosync=true", "power_off_on_close=false"]
        # no stay_awake: live.sh keeps the screen on (svc power stayon), and on Android 6.0 scrcpy's cleanup
        # thread crashed saving that setting, taking the server down
        cmd = "CLASSPATH=%s app_process / com.genymobile.scrcpy.Server %s %s" % (jar, SERVER_VERSION, " ".join(args))
        self.proc = await asyncio.create_subprocess_exec("adb", "shell", cmd, stdout=asyncio.subprocess.PIPE,
                                                         stderr=asyncio.subprocess.STDOUT)
        asyncio.ensure_future(self.server_log(self.proc))

        for _ in range(150):
            if self.proc.returncode is not None:
                raise RuntimeError("scrcpy-server stopped")
            try:
                reader, writer = await asyncio.open_connection("127.0.0.1", self.port)
            except OSError:
                await asyncio.sleep(0.1)
                continue
            try:
                await asyncio.wait_for(reader.readexactly(1), 2)  # dummy byte: the server is listening
                nodelay(writer)
                self.video = (reader, writer)
                break
            except Exception:
                writer.close()
                await asyncio.sleep(0.15)
        if self.video is None:
            raise RuntimeError("scrcpy-server didn't start")
        self.control = await asyncio.open_connection("127.0.0.1", self.port)
        nodelay(self.control[1])

    async def server_log(self, proc):
        try:
            while True:
                line = await proc.stdout.readline()
                if not line:
                    break
                log("[scrcpy]", line.decode(errors="replace").rstrip())
        except Exception:
            pass

    async def drain_device_messages(self):
        """Device messages: the clipboard (synced to the Sketchware app through /clipboard), clipboard acks, UHID."""
        buf = b""
        try:
            while True:
                chunk = await self.control[0].read(65536)
                if not chunk:
                    break
                buf += chunk
                while buf:
                    kind = buf[0]
                    if kind == 0:  # clipboard: u32 length + UTF-8 text
                        if len(buf) < 5:
                            break
                        n = struct.unpack(">I", buf[1:5])[0]
                        if len(buf) < 5 + n:
                            break
                        text = buf[5:5 + n].decode("utf-8", "replace")
                        buf = buf[5 + n:]
                        if text != _clipboard["text"]:
                            _clipboard["text"] = text
                            _clipboard["seq"] += 1
                    elif kind == 1:  # clipboard ack: u64 sequence
                        if len(buf) < 9:
                            break
                        buf = buf[9:]
                    elif kind == 2:  # UHID output: u16 id + u16 size + data
                        if len(buf) < 5:
                            break
                        n = struct.unpack(">H", buf[3:5])[0]
                        if len(buf) < 5 + n:
                            break
                        buf = buf[5 + n:]
                    else:
                        buf = b""
        except Exception:
            pass

    async def set_clipboard(self, text):
        data = text.encode("utf-8")[:200000]
        await self.on_control(struct.pack(">BQBI", 9, 0, 0, len(data)) + data)

    async def on_control(self, data):
        if self.control is None:
            return
        self.control[1].write(convert_control(data))
        await self.control[1].drain()

    async def keyframe(self):
        await self.on_control(bytes([17]))  # TYPE_RESET_VIDEO: new config + key frame

    async def status(self, text):
        if not self.ws.closed:
            await self.ws.send_str(json.dumps({"status": text}))

    async def close(self):
        await self.stop_server()

    async def stop_server(self):
        for pair in (self.video, self.control):
            if pair:
                try:
                    pair[1].close()
                except Exception:
                    pass
        if self.proc and self.proc.returncode is None:
            try:
                self.proc.kill()
            except Exception:
                pass
        if self.port:
            await adb("forward", "--remove", "tcp:%d" % self.port, timeout=10)
        if self.scid is not None:
            await kill_device_servers("scid=%08x" % self.scid)
            # the jar is left when the server stopped before it started
            await adb("shell", "rm -f " + DEVICE_JAR_FORMAT % self.scid, timeout=10)
        self.video = self.control = self.proc = None
        self.port = self.scid = None


async def kill_device_servers(match="com.genymobile.scrcpy.Server"):
    """Stops scrcpy-servers left on the device (killing `adb shell` doesn't always stop app_process)."""
    script = ("pkill -f %s 2>/dev/null || for f in /proc/[0-9]*/cmdline; do "
              "grep -q %s $f 2>/dev/null && kill -9 $(basename $(dirname $f)) 2>/dev/null; done; true") % (
        shlex.quote(match), shlex.quote(match))
    await adb("shell", script, timeout=15)


class Screenshots:
    """Android 4.x (no scrcpy) or no WebCodecs: screenshots as JPEG, input with `adb shell input`."""

    def __init__(self, ws):
        self.ws = ws
        self.down = None
        self.size = (0, 0)
        self.last_input = 0.0

    async def capture(self):
        if API >= 21:
            rc, data = await adb("exec-out", "screencap", "-p", timeout=20)
        else:
            rc, data = await adb("shell", "screencap", "-p", timeout=20)
            if data.startswith(b"\x89PNG\r\r\n"):  # old adb shell (pty) turned every LF into CRLF
                data = data.replace(b"\r\n", b"\n")
        return data if rc == 0 and data.startswith(b"\x89PNG") else None

    async def run(self):
        await self.ws.send_str(json.dumps({"status": "Starting the screen (screenshots)"}))
        last = None
        while not self.ws.closed:
            started = time.time()
            png = await self.capture()
            took = time.time() - started
            if png is None:
                await asyncio.sleep(1)
                continue
            if png != last:
                last = png
                payload, size = await asyncio.get_running_loop().run_in_executor(None, self.encode, png)
                if size != self.size:
                    self.size = size
                    await self.ws.send_bytes(b"\x01" + struct.pack(">II", *size))
                await self.ws.send_bytes(payload)
            # screencap is expensive on the device: poll fast only right after an input, and never more than
            # half of the time (polling every 50 ms kept old emulators at 100% CPU)
            busy = time.time() - self.last_input < 3
            await asyncio.sleep(max(took, 0.1 if busy else 0.6))

    @staticmethod
    def encode(png):
        if Image is None:
            w, h = struct.unpack(">II", png[16:24])
            return b"\x06" + png, (w, h)
        img = Image.open(io.BytesIO(png)).convert("RGB")
        out = io.BytesIO()
        img.save(out, "JPEG", quality=85)
        return b"\x05" + out.getvalue(), img.size

    async def shell_input(self, *args):
        await adb("shell", "input " + " ".join(args), timeout=20)

    async def on_control(self, data):
        kind = data[0]
        self.last_input = time.time()
        if kind == 2 and len(data) >= 22:
            action = data[1]
            x, y = struct.unpack(">ii", data[10:18])
            if action == 0:
                self.down = (x, y, time.time())
            elif action == 1 and self.down:
                x0, y0, t0 = self.down
                self.down = None
                if abs(x - x0) < 16 and abs(y - y0) < 16:
                    if time.time() - t0 > 0.6:
                        await self.shell_input("swipe", str(x0), str(y0), str(x), str(y), "800")
                    else:
                        await self.shell_input("tap", str(x), str(y))
                else:
                    ms = max(100, int((time.time() - t0) * 1000))
                    await self.shell_input("swipe", str(x0), str(y0), str(x), str(y), str(ms))
        elif kind == 0 and len(data) >= 14 and data[1] == 1:
            await self.shell_input("keyevent", str(struct.unpack(">i", data[2:6])[0]))
        elif kind == 1 and len(data) >= 5:
            n = struct.unpack(">I", data[1:5])[0]
            text = data[5:5 + n].decode(errors="replace").replace(" ", "%s")
            await self.shell_input("text", shlex.quote(text))
        elif kind == 4:
            await self.shell_input("keyevent", "4")
        elif kind == 3 and len(data) >= 21:
            x, y, w, h, hs, vs = struct.unpack(">iiHHii", data[1:21])
            dy = 300 if vs > 0 else -300 if vs < 0 else 0
            if dy:
                await self.shell_input("swipe", str(x), str(y), str(x), str(max(0, y + dy)), "200")

    async def keyframe(self):
        pass

    async def close(self):
        pass


async def websocket(request):
    ws = web.WebSocketResponse(max_msg_size=8 * 1024 * 1024, heartbeat=25)
    await ws.prepare(request)
    if request.transport is not None:
        try:
            request.transport.get_extra_info("socket").setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except Exception:
            pass
    mode = request.query.get("mode", "h264")
    session = Scrcpy(ws) if API >= 21 and mode != "jpeg" and os.path.isfile(SERVER_JAR) and not _scrcpy_broken \
        else Screenshots(ws)
    log("viewer connected", request.remote, type(session).__name__)
    for old in list(_sessions):  # a newer viewer replaces the older ones
        try:
            await old.ws.send_str(json.dumps({"status": "Opened in another window", "replaced": True}))
            await old.ws.close()
        except Exception:
            pass
    _sessions.add(session)

    async def stream():
        nonlocal session
        global _scrcpy_broken
        try:
            try:
                await session.run()
            except EncoderBroken:
                log("scrcpy couldn't encode the screen, using screenshots")
                _scrcpy_broken = True
                await session.close()
                _sessions.discard(session)
                session = Screenshots(ws)
                _sessions.add(session)
                await session.run()
        except (asyncio.IncompleteReadError, ConnectionError):
            pass
        except Exception as e:  # noqa
            log("stream error", repr(e))
            if not ws.closed:
                try:
                    await ws.send_str(json.dumps({"status": "Screen error: %s" % e}))
                except Exception:
                    pass
        finally:
            if not ws.closed:
                await ws.close()

    task = asyncio.ensure_future(stream())
    try:
        async for msg in ws:
            if msg.type == WSMsgType.BINARY and msg.data:
                try:
                    await session.on_control(msg.data)
                except Exception as e:  # noqa
                    log("control error", repr(e))
            elif msg.type == WSMsgType.TEXT:
                try:
                    cmd = json.loads(msg.data).get("cmd")
                except ValueError:
                    cmd = None
                if cmd == "keyframe":
                    await session.keyframe()
                elif cmd == "ack" and hasattr(session, "on_ack"):
                    session.on_ack(json.loads(msg.data).get("n"))
    finally:
        task.cancel()
        _sessions.discard(session)
        await session.close()
        log("viewer disconnected")
    return ws


async def launch_app(pkg):
    if not pkg:
        return
    await adb("shell", "am", "force-stop", pkg, timeout=20)
    await adb("shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1", timeout=30)


def valid_package(pkg):
    return bool(pkg) and all(c.isalnum() or c in "._" for c in pkg)


async def install(request):
    """POST /install?pkg=<package>: body = APK. Installs it on the running emulator and opens the app."""
    pkg = request.query.get("pkg", "")
    if pkg and not valid_package(pkg):
        return web.json_response({"ok": False, "output": "invalid package"}, status=400)
    path = os.path.join(os.path.expanduser("~"), "live-update-%d.apk" % int(time.time()))
    size = 0
    with open(path, "wb") as f:
        async for chunk in request.content.iter_chunked(1 << 16):
            f.write(chunk)
            size += len(chunk)
    if size == 0:
        return web.json_response({"ok": False, "output": "empty APK"}, status=400)
    flags = ["-r"]
    if API >= 21:
        flags.append("-t")
    if API >= 23:
        flags.append("-g")
    log("installing an updated APK (%.1f MB)" % (size / 1048576.0))
    code, out = await adb("install", *flags, path, timeout=240)
    text = out.decode("utf-8", "replace").strip()
    if code != 0 and "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in text and pkg:
        # signed with another key: uninstall the old build first
        await adb("uninstall", pkg, timeout=60)
        code, out = await adb("install", *flags, path, timeout=240)
        text = out.decode("utf-8", "replace").strip()
    try:
        os.remove(path)
    except OSError:
        pass
    if code != 0:
        log("install failed:", text[-300:])
        return web.json_response({"ok": False, "output": text[-2000:]})
    await adb("logcat", "-c", timeout=10)
    await launch_app(pkg)
    return web.json_response({"ok": True, "output": text[-500:]})


async def open_app(request):
    """POST /open?pkg=<package>: brings the installed app to the front (restarts it)."""
    pkg = request.query.get("pkg", "")
    if not valid_package(pkg):
        return web.json_response({"ok": False, "output": "invalid package"}, status=400)
    code, out = await adb("shell", "pm", "path", pkg, timeout=20)
    if code != 0 or b"package:" not in out:
        return web.json_response({"ok": False, "installed": False, "output": "not installed"})
    await launch_app(pkg)
    return web.json_response({"ok": True, "installed": True})


# ------------------------------------------------------------------ device tools (Sketchware Arena)
# Used by the app's emulator tools (logcat, performance, files, app data, clipboard, screenshots, recording,
# device controls). Everything is behind the same password gate (Caddy) as the screen.

_clipboard = {"text": "", "seq": 0}
_log_lines = collections.deque(maxlen=8000)
_log_state = {"seq": 0}
_pids = {}          # package -> {"seen": set of pids, "now": set, "at": time}
_perf_prev = {}     # package -> previous sample
_record = {"proc": None, "started": 0.0}
_root = {"tried": False, "ok": False}
RECORD_PATH = "/sdcard/arena-record.mp4"


def json_error(text, status=200, **extra):
    data = {"ok": False, "error": text}
    data.update(extra)
    return web.json_response(data, status=status)


async def logcat_reader():
    """Keeps the device log in memory (the app polls /logcat)."""
    while True:
        try:
            args = ["logcat", "-v", "threadtime"]
            if API >= 21:
                args += ["-T", "300"]
            proc = await asyncio.create_subprocess_exec("adb", *args, stdout=asyncio.subprocess.PIPE,
                                                        stderr=asyncio.subprocess.STDOUT)
            while True:
                line = await proc.stdout.readline()
                if not line:
                    break
                _log_state["seq"] += 1
                _log_lines.append((_log_state["seq"], line.decode("utf-8", "replace").rstrip("\r\n")))
        except Exception as e:  # noqa
            log("logcat reader", repr(e))
        await asyncio.sleep(2)


async def pids_of(pkg, max_age=2.0):
    """Current processes of a package and every pid it ever had (crash lines come from a pid that is gone)."""
    entry = _pids.setdefault(pkg, {"seen": set(), "now": set(), "at": 0.0})
    if time.time() - entry["at"] > max_age:
        found = set()
        code, out = await adb("shell", "pidof %s 2>/dev/null || ps 2>/dev/null | grep %s" % (pkg, pkg), timeout=10)
        for line in out.decode(errors="replace").splitlines():
            parts = line.split()
            if not parts:
                continue
            if all(p.isdigit() for p in parts):  # pidof
                found.update(parts)
            elif len(parts) >= 9 and parts[-1] in (pkg,) or (len(parts) >= 2 and parts[-1].startswith(pkg + ":")):
                if parts[1].isdigit():
                    found.add(parts[1])
        entry["now"] = found
        entry["seen"].update(found)
        entry["at"] = time.time()
    return entry


async def logcat_api(request):
    """GET /logcat?after=<seq>&pkg=<package>: new log lines (only the app's when pkg is set)."""
    try:
        after = int(request.query.get("after", "0") or 0)
    except ValueError:
        after = 0
    pkg = request.query.get("pkg", "")
    lines = [(s, l) for (s, l) in list(_log_lines) if s > after]
    if pkg and valid_package(pkg):
        entry = await pids_of(pkg)
        seen = entry["seen"]

        def mine(line):
            parts = line.split(None, 4)
            return (len(parts) >= 3 and parts[2] in seen) or pkg in line
        lines = [(s, l) for (s, l) in lines if mine(l)]
    lines = lines[-2000:]
    return web.json_response({"ok": True, "seq": _log_state["seq"], "lines": [l for _, l in lines]})


async def crash_api(request):
    """GET /crash?pkg=<package>: the crash log buffer (the app's crashes only when pkg is set)."""
    pkg = request.query.get("pkg", "")
    if API >= 21:
        code, out = await adb("logcat", "-b", "crash", "-d", "-v", "threadtime", timeout=20)
    else:
        code, out = await adb("logcat", "-d", "-v", "threadtime", "-s", "AndroidRuntime:E", timeout=20)
    text = out.decode("utf-8", "replace")
    if pkg and valid_package(pkg):
        # keep the blocks that belong to the app
        blocks, cur = [], []
        for line in text.splitlines():
            if "FATAL EXCEPTION" in line and cur:
                blocks.append(cur)
                cur = []
            cur.append(line)
        if cur:
            blocks.append(cur)
        text = "\n".join("\n".join(b) for b in blocks if any(pkg in l for l in b))
    return web.json_response({"ok": True, "text": text[-60000:]})


async def perf_api(request):
    """GET /perf?pkg=<package>: CPU (% of the whole device), memory (PSS, MB), frames per second, janky frames."""
    pkg = request.query.get("pkg", "")
    if not valid_package(pkg):
        return json_error("invalid package", 400)
    entry = await pids_of(pkg, max_age=0)
    if not entry["now"]:
        return web.json_response({"ok": True, "running": False})
    pid = sorted(entry["now"], key=int)[0]
    script = ("cat /proc/%s/stat; echo @@; head -1 /proc/stat; echo @@; dumpsys meminfo %s | grep -E 'TOTAL'; echo @@; "
              "dumpsys gfxinfo %s | grep -E 'Total frames rendered|Janky frames'") % (pid, pkg, pkg)
    code, out = await adb("shell", script, timeout=25)
    parts = out.decode(errors="replace").split("@@")
    result = {"ok": True, "running": True, "pid": pid}
    now = time.time()
    try:
        stat = parts[0].strip()
        fields = stat[stat.rindex(")") + 2:].split()
        proc_jiffies = int(fields[11]) + int(fields[12])
        result["threads"] = int(fields[17])
        total = sum(int(x) for x in parts[1].split()[1:])
    except (ValueError, IndexError):
        proc_jiffies = total = None
    mem = None
    for line in parts[2].splitlines() if len(parts) > 2 else []:
        nums = [w for w in line.replace(":", " ").split() if w.isdigit()]
        if "TOTAL" in line and nums:
            mem = int(nums[0]) / 1024.0
            break
    frames = janky = None
    for line in parts[3].splitlines() if len(parts) > 3 else []:
        nums = [w for w in line.replace(":", " ").replace("(", " ").split() if w.isdigit()]
        if "Total frames" in line and nums:
            frames = int(nums[0])
        elif "Janky" in line and nums:
            janky = int(nums[0])
    prev = _perf_prev.get(pkg)
    if prev and prev.get("pid") == pid:
        if proc_jiffies is not None and prev.get("total") and total > prev["total"]:
            result["cpu"] = round(100.0 * (proc_jiffies - prev["proc"]) / (total - prev["total"]), 1)
        if frames is not None and prev.get("frames") is not None and now > prev["t"]:
            df = max(0, frames - prev["frames"])
            result["fps"] = round(df / (now - prev["t"]), 1)
            if janky is not None and prev.get("janky") is not None and df > 0:
                result["jank"] = round(100.0 * max(0, janky - prev["janky"]) / df, 1)
    if mem is not None:
        result["mem_mb"] = round(mem, 1)
    _perf_prev[pkg] = {"pid": pid, "proc": proc_jiffies, "total": total, "frames": frames, "janky": janky, "t": now}
    return web.json_response(result)


async def adb_api(request):
    """POST /adb  {"args": [...], "timeout": seconds}: runs adb on the emulator (shell commands, emu console…)."""
    try:
        body = await request.json()
        args = [str(a) for a in body.get("args", [])]
        timeout = min(900, max(5, int(body.get("timeout", 60))))
    except Exception:
        return json_error("bad request", 400)
    if not args:
        return json_error("no command", 400)
    if args[0] == "root":
        ok = await ensure_root(force=True)
        return web.json_response({"ok": ok, "code": 0 if ok else 1, "output": "root" if ok else "adb root isn't allowed on this system image"})
    code, out = await adb(*args, timeout=timeout)
    text = out.decode("utf-8", "replace")
    return web.json_response({"ok": code == 0, "code": code, "output": text[-400000:]})


async def capture_png():
    if API >= 21:
        rc, data = await adb("exec-out", "screencap", "-p", timeout=25)
    else:
        rc, data = await adb("shell", "screencap", "-p", timeout=25)
        if data.startswith(b"\x89PNG\r\r\n"):
            data = data.replace(b"\r\n", b"\n")
    return data if rc == 0 and data.startswith(b"\x89PNG") else None


async def screenshot_api(request):
    png = await capture_png()
    if png is None:
        return json_error("screencap failed", 500)
    return web.Response(body=png, content_type="image/png", headers={"Cache-Control": "no-store"})


async def record_api(request):
    """POST /record?action=start|stop: screen recording with screenrecord (max 3 minutes); stop returns the MP4."""
    action = request.query.get("action", "")
    if action == "start":
        old = _record.get("proc")
        if old is not None and old.returncode is None:
            await adb("shell", "pkill -INT screenrecord 2>/dev/null || killall -INT screenrecord 2>/dev/null", timeout=10)
            await asyncio.sleep(1)
        await adb("shell", "rm -f " + RECORD_PATH, timeout=10)
        _record["proc"] = await asyncio.create_subprocess_exec(
            "adb", "shell", "screenrecord", "--bit-rate", "6000000", "--time-limit", "180", RECORD_PATH,
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        _record["started"] = time.time()
        await asyncio.sleep(1.0)
        if _record["proc"].returncode is not None:
            out = (await _record["proc"].stdout.read()).decode(errors="replace")
            return json_error("screenrecord didn't start: " + out[-300:])
        return web.json_response({"ok": True})
    if action == "stop":
        proc = _record.get("proc")
        if proc is not None and proc.returncode is None:
            await adb("shell", "pkill -INT screenrecord 2>/dev/null || killall -INT screenrecord 2>/dev/null", timeout=10)
            try:
                await asyncio.wait_for(proc.wait(), 15)
            except asyncio.TimeoutError:
                proc.kill()
        await asyncio.sleep(1.5)  # the MP4 is finished after screenrecord exits
        _record["proc"] = None
        local = os.path.join(tempfile.gettempdir(), "arena-record-%d.mp4" % int(time.time()))
        code, out = await adb("pull", RECORD_PATH, local, timeout=120)
        if code != 0 or not os.path.isfile(local):
            return json_error("no recording: " + out.decode(errors="replace")[-300:])
        with open(local, "rb") as f:
            data = f.read()
        os.remove(local)
        return web.Response(body=data, content_type="video/mp4")
    return json_error("action must be start or stop", 400)


async def ensure_root(force=False):
    """adb root (google_apis / default images): app data under /data/data becomes readable. Restarts adbd once."""
    code, out = await adb("shell", "id -u", timeout=10)
    if out.decode(errors="replace").strip() == "0":
        _root["ok"] = True
        return True
    if _root["tried"] and not force:
        return False
    _root["tried"] = True
    code, out = await adb("root", timeout=20)
    await asyncio.sleep(2)
    await adb("wait-for-device", timeout=60)
    code, out = await adb("shell", "id -u", timeout=10)
    _root["ok"] = out.decode(errors="replace").strip() == "0"
    log("adb root:", _root["ok"])
    return _root["ok"]


def private_path(path):
    return path.startswith("/data/data/") or path.startswith("/data/user/")


async def pull_file(path, local, pkg=""):
    if private_path(path):
        await ensure_root()
    code, out = await adb("pull", path, local, timeout=300)
    if code == 0 and os.path.isfile(local):
        return True, ""
    error = out.decode(errors="replace").strip()
    if pkg and valid_package(pkg) and API >= 21:  # debuggable app: run-as
        code, data = await adb("exec-out", "run-as", pkg, "cat", path, timeout=300)
        if code == 0 and data and b"run-as:" not in data[:100] and b"No such file" not in data[:200]:
            with open(local, "wb") as f:
                f.write(data)
            return True, ""
    return False, error[-500:]


async def push_file(local, path, pkg=""):
    if private_path(path):
        await ensure_root()
    code, out = await adb("push", local, path, timeout=600)
    error = out.decode(errors="replace").strip()
    if code == 0:
        if private_path(path) and pkg and valid_package(pkg):
            # files pushed as root belong to root: give them back to the app
            await adb("shell", "u=$(stat -c %%u:%%g /data/data/%s); chown $u %s; chmod 660 %s; restorecon %s 2>/dev/null; true"
                      % (pkg, shlex.quote(path), shlex.quote(path), shlex.quote(path)), timeout=20)
        return True, ""
    if pkg and valid_package(pkg) and private_path(path) and API >= 21:
        tmp = "/data/local/tmp/arena-push-%d" % int(time.time())
        code, out = await adb("push", local, tmp, timeout=600)
        if code == 0:
            await adb("shell", "chmod 666 " + tmp, timeout=10)
            code, out = await adb("shell", "run-as %s cp %s %s && echo copied" % (pkg, tmp, shlex.quote(path)), timeout=60)
            await adb("shell", "rm -f " + tmp, timeout=10)
            if b"copied" in out:
                return True, ""
        error = out.decode(errors="replace").strip()
    return False, error[-500:]


async def pull_api(request):
    """GET /pull?path=<device path>&pkg=<package>: downloads a file from the emulator."""
    path = request.query.get("path", "")
    pkg = request.query.get("pkg", "")
    if not path.startswith("/"):
        return json_error("absolute path needed", 400)
    local = os.path.join(tempfile.gettempdir(), "arena-pull-%d" % random.randint(1, 1 << 30))
    ok, error = await pull_file(path, local, pkg)
    if not ok:
        return json_error(error or "couldn't read " + path, 404)
    with open(local, "rb") as f:
        data = f.read()
    os.remove(local)
    return web.Response(body=data, content_type="application/octet-stream")


async def push_api(request):
    """POST /push?path=<device path>&pkg=<package>: body = file content."""
    path = request.query.get("path", "")
    pkg = request.query.get("pkg", "")
    if not path.startswith("/"):
        return json_error("absolute path needed", 400)
    local = os.path.join(tempfile.gettempdir(), "arena-push-%d" % random.randint(1, 1 << 30))
    with open(local, "wb") as f:
        async for chunk in request.content.iter_chunked(1 << 16):
            f.write(chunk)
    ok, error = await push_file(local, path, pkg)
    os.remove(local)
    return web.json_response({"ok": ok, "error": error})


async def clipboard_get(request):
    return web.json_response({"ok": True, "text": _clipboard["text"], "seq": _clipboard["seq"]})


async def clipboard_set(request):
    """POST /clipboard: body = text for the device clipboard (through scrcpy, the screen must be open)."""
    text = (await request.read()).decode("utf-8", "replace")
    for s in list(_sessions):
        if isinstance(s, Scrcpy) and s.control is not None:
            await s.set_clipboard(text)
            _clipboard["text"] = text
            return web.json_response({"ok": True})
    return json_error("the screen isn't open (H.264 mode needed)")


async def ui_api(request):
    """GET /ui: the window hierarchy (uiautomator dump XML)."""
    for _ in range(3):
        await adb("shell", "uiautomator dump /sdcard/arena-ui.xml", timeout=30)
        if API >= 21:
            code, out = await adb("exec-out", "cat", "/sdcard/arena-ui.xml", timeout=20)
        else:
            code, out = await adb("shell", "cat", "/sdcard/arena-ui.xml", timeout=20)
        text = out.decode("utf-8", "replace")
        if "<hierarchy" in text:
            return web.Response(text=text[text.index("<"):], content_type="text/xml")
        await asyncio.sleep(1)
    return json_error("uiautomator dump failed", 500)


async def sql_api(request):
    """POST /sql {"path", "query", "pkg"}: runs SQL on a database of the app (copied out, written back after changes)."""
    try:
        body = await request.json()
        path = str(body.get("path", ""))
        query = str(body.get("query", "")).strip()
        pkg = str(body.get("pkg", ""))
    except Exception:
        return json_error("bad request", 400)
    if not path.startswith("/") or not query:
        return json_error("path and query needed", 400)
    work = tempfile.mkdtemp(prefix="arena-sql-")
    local = os.path.join(work, "db")
    try:
        ok, error = await pull_file(path, local, pkg)
        if not ok:
            return json_error(error or "couldn't read the database")
        for suffix in ("-wal", "-shm"):
            await pull_file(path + suffix, local + suffix, pkg)
        first = query.split(None, 1)[0].lower() if query.split() else ""
        write = first not in ("select", "pragma", "explain", "with")
        con = sqlite3.connect(local)
        try:
            cur = con.execute(query)
            columns = [d[0] for d in cur.description] if cur.description else []
            rows = []
            for row in cur.fetchmany(500):
                out = []
                for v in row:
                    if isinstance(v, bytes):
                        out.append("<blob %d bytes>" % len(v))
                    else:
                        out.append(v)
                rows.append(out)
            changes = con.total_changes
            if write:
                con.commit()
                con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        except sqlite3.Error as e:
            return json_error(str(e))
        finally:
            con.close()
        if write:
            if pkg and valid_package(pkg):
                await adb("shell", "am", "force-stop", pkg, timeout=20)
            ok, error = await push_file(local, path, pkg)
            if not ok:
                return json_error("the change couldn't be written back: " + error)
            script = "rm -f %s %s" % (shlex.quote(path + "-wal"), shlex.quote(path + "-shm"))
            if _root["ok"] or not pkg:
                await adb("shell", script, timeout=10)
            else:
                await adb("shell", "run-as %s %s" % (pkg, script), timeout=10)
        return web.json_response({"ok": True, "columns": columns, "rows": rows, "changes": changes, "written": write})
    finally:
        shutil.rmtree(work, ignore_errors=True)


async def index(request):
    return web.Response(text=PAGE, content_type="text/html", headers={"Cache-Control": "no-store"})


async def health(request):
    return web.Response(text="ok")


PAGE = r"""<!doctype html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>Cloud emulator</title>
<style>
html,body{margin:0;height:100%;background:#000;overflow:hidden;-webkit-user-select:none;user-select:none;touch-action:none}
#wrap{position:absolute;left:0;top:0;right:0;bottom:44px;display:flex;align-items:center;justify-content:center}
canvas{max-width:100%;max-height:100%;touch-action:none;image-rendering:auto;outline:none}
#bar{position:absolute;left:0;right:0;bottom:0;height:44px;display:flex;justify-content:space-around;align-items:center;background:#121212}
#bar button{background:none;border:0;color:#ddd;font-size:20px;width:64px;height:44px;cursor:pointer}
#msg{position:absolute;top:10px;left:0;right:0;text-align:center;color:#bbb;font:13px sans-serif;pointer-events:none}
</style></head><body>
<div id="wrap"><canvas id="screen" tabindex="0" width="1" height="1"></canvas></div>
<div id="msg">Connecting…</div>
<div id="bar"><button data-k="4" title="Back">&#9664;</button><button data-k="3" title="Home">&#9679;</button>
<button data-k="187" title="Recent apps">&#9632;</button><button id="rot" title="Rotate">&#10227;</button></div>
<script>
(function(){
var q=new URLSearchParams(location.search);
var mode=q.get('mode')||(typeof VideoDecoder==='function'?'h264':'jpeg');
var cv=document.getElementById('screen'),ctx=cv.getContext('2d'),msg=document.getElementById('msg');
var W=0,H=0,ws=null,dec=null,cfg=null,codec=null,needKey=true,ts=0,down={},got=0,pend={},raf=0;
function show(t){msg.textContent=t||'';msg.style.display=t?'block':'none';}
function size(w,h){if(w!==W||h!==H){W=w;H=h;cv.width=w;cv.height=h;}}
function hx(x){return (x<16?'0':'')+x.toString(16).toUpperCase();}
function codecOf(c){for(var i=0;i+6<c.length;i++){if(c[i]===0&&c[i+1]===0&&c[i+2]===1&&(c[i+3]&31)===7){return 'avc1.'+hx(c[i+4])+hx(c[i+5])+hx(c[i+6]);}}return 'avc1.42E01F';}
function closeDec(){if(dec){try{dec.close();}catch(e){}}dec=null;codec=null;needKey=true;}
function makeDec(c){closeDec();codec=c;
 dec=new VideoDecoder({output:function(f){size(f.displayWidth,f.displayHeight);ctx.drawImage(f,0,0,W,H);f.close();show('');},
  error:function(e){console.log(e);dec=null;codec=null;needKey=true;if(ws&&ws.readyState===1)ws.send(JSON.stringify({cmd:'keyframe'}));}});
 dec.configure({codec:c,optimizeForLatency:true});}
function onFrame(b){var t=b[0],d=b.subarray(1);
 if(t===1){var v=new DataView(b.buffer,b.byteOffset+1,8);size(v.getUint32(0),v.getUint32(4));return;}
 if(t===2){cfg=d.slice();var c=codecOf(cfg);if(!dec||c!==codec)makeDec(c);needKey=true;return;}
 if(t===3||t===4){got++;if((got&1)===0&&ws&&ws.readyState===1)ws.send('{"cmd":"ack","n":'+got+'}');
  if(!dec)return;if(t===4&&needKey)return;var data=d;
  if(t===3){if(cfg){data=new Uint8Array(cfg.length+d.length);data.set(cfg);data.set(d,cfg.length);}needKey=false;}
  try{dec.decode(new EncodedVideoChunk({type:t===3?'key':'delta',timestamp:(ts+=16666),data:data}));}
  catch(e){closeDec();if(ws.readyState===1)ws.send(JSON.stringify({cmd:'keyframe'}));}
  return;}
 if(t===5||t===6){var blob=new Blob([d],{type:t===5?'image/jpeg':'image/png'});
  if(window.createImageBitmap){createImageBitmap(blob).then(function(img){size(img.width,img.height);ctx.drawImage(img,0,0);if(img.close)img.close();show('');});}
  else{var u=URL.createObjectURL(blob),im=new Image();im.onload=function(){size(im.width,im.height);ctx.drawImage(im,0,0);URL.revokeObjectURL(u);show('');};im.src=u;}}}
function connect(){
 ws=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/ws?mode='+mode);
 ws.binaryType='arraybuffer';window.__arenaWs=ws;
 ws.onopen=function(){retry=0;got=0;show('Starting the screen…');};
 ws.onmessage=function(e){if(typeof e.data==='string'){try{var m=JSON.parse(e.data);if(m.replaced)replaced=true;if(m.status!==undefined)show(m.status);}catch(x){}return;}onFrame(new Uint8Array(e.data));};
 ws.onclose=function(){closeDec();if(replaced){show('Opened in another window - tap to show it here');return;}
  show('Disconnected, reconnecting…');retry=Math.min(retry*2||2000,15000);setTimeout(connect,retry);};}
var replaced=false,retry=0;
document.addEventListener('click',function(){if(replaced){replaced=false;retry=0;connect();}},true);
function send(buf){if(ws&&ws.readyState===1)ws.send(buf);}
function pos(e){var r=cv.getBoundingClientRect();var x=Math.round((e.clientX-r.left)*W/r.width),y=Math.round((e.clientY-r.top)*H/r.height);
 return [Math.max(0,Math.min(W-1,x)),Math.max(0,Math.min(H-1,y))];}
function ptr(e){return e.pointerType==='mouse'?-2:e.pointerId;}
function touch(a,id,e){if(!W)return;var p=pos(e),b=new ArrayBuffer(32),v=new DataView(b);
 v.setUint8(0,2);v.setUint8(1,a);if(id<0){v.setUint32(2,0xFFFFFFFF);v.setUint32(6,0x100000000+id);}else{v.setUint32(2,0);v.setUint32(6,id);}
 v.setInt32(10,p[0]);v.setInt32(14,p[1]);v.setUint16(18,W);v.setUint16(20,H);v.setUint16(22,a===1?0:0xFFFF);v.setInt32(24,0);v.setInt32(28,0);send(b);}
cv.addEventListener('pointerdown',function(e){cv.focus();try{cv.setPointerCapture(e.pointerId);}catch(x){}down[e.pointerId]=1;touch(0,ptr(e),e);e.preventDefault();});
function flushMoves(){raf=0;for(var k in pend){var m=pend[k];if(down[k])touch(2,m.id,m);}pend={};}
cv.addEventListener('pointermove',function(e){if(down[e.pointerId]){
 // one move per frame and pointer: swipes don't flood the connection with stale positions
 pend[e.pointerId]={id:ptr(e),clientX:e.clientX,clientY:e.clientY};if(!raf)raf=requestAnimationFrame(flushMoves);e.preventDefault();}});
['pointerup','pointercancel'].forEach(function(n){cv.addEventListener(n,function(e){if(down[e.pointerId]){
 if(pend[e.pointerId]){var m=pend[e.pointerId];delete pend[e.pointerId];touch(2,m.id,m);}
 delete down[e.pointerId];touch(1,ptr(e),e);}});});
cv.addEventListener('wheel',function(e){e.preventDefault();if(!W)return;var p=pos(e),b=new ArrayBuffer(21),v=new DataView(b);
 v.setUint8(0,3);v.setInt32(1,p[0]);v.setInt32(5,p[1]);v.setUint16(9,W);v.setUint16(11,H);v.setInt32(13,-Math.sign(e.deltaX));v.setInt32(17,-Math.sign(e.deltaY));send(b);},{passive:false});
function key(c){[0,1].forEach(function(a){var b=new ArrayBuffer(14),v=new DataView(b);v.setUint8(0,0);v.setUint8(1,a);v.setInt32(2,c);v.setInt32(6,0);v.setInt32(10,0);send(b);});}
function text(s){var u=new TextEncoder().encode(s),b=new Uint8Array(5+u.length);new DataView(b.buffer).setUint32(1,u.length);b[0]=1;b.set(u,5);send(b.buffer);}
var KEYS={Backspace:67,Enter:66,Tab:61,Escape:111,ArrowUp:19,ArrowDown:20,ArrowLeft:21,ArrowRight:22,Delete:112,Home:122,End:123,PageUp:92,PageDown:93};
document.addEventListener('keydown',function(e){if(e.ctrlKey||e.metaKey||e.altKey)return;if(KEYS[e.key]){key(KEYS[e.key]);e.preventDefault();}
 else if(e.key&&e.key.length===1){text(e.key);e.preventDefault();}});
document.addEventListener('paste',function(e){var t=(e.clipboardData||window.clipboardData).getData('text');if(t)text(t.slice(0,300));});
Array.prototype.forEach.call(document.querySelectorAll('#bar button[data-k]'),function(b){b.addEventListener('click',function(){key(parseInt(b.getAttribute('data-k')));});});
document.getElementById('rot').addEventListener('click',function(){send(new Uint8Array([11]).buffer);});
connect();
})();
</script></body></html>
"""


async def on_startup(app):
    app["logcat"] = asyncio.ensure_future(logcat_reader())
    if API >= 21:
        await kill_device_servers()  # servers left by a previous streamer process
        await adb("shell", "rm -f /data/local/tmp/scrcpy-server-*.jar", timeout=10)


def main():
    app = web.Application(client_max_size=512 * 1024 * 1024)
    app.on_startup.append(on_startup)
    app.router.add_get("/", index)
    app.router.add_get("/index.html", index)
    app.router.add_get("/health", health)
    app.router.add_get("/ws", websocket)
    app.router.add_post("/install", install)
    app.router.add_post("/open", open_app)
    app.router.add_get("/logcat", logcat_api)
    app.router.add_get("/crash", crash_api)
    app.router.add_get("/perf", perf_api)
    app.router.add_post("/adb", adb_api)
    app.router.add_get("/screenshot", screenshot_api)
    app.router.add_post("/record", record_api)
    app.router.add_get("/pull", pull_api)
    app.router.add_post("/push", push_api)
    app.router.add_get("/clipboard", clipboard_get)
    app.router.add_post("/clipboard", clipboard_set)
    app.router.add_get("/ui", ui_api)
    app.router.add_post("/sql", sql_api)
    log("screen streamer on port", PORT, "API", API, "scrcpy" if API >= 21 and os.path.isfile(SERVER_JAR) else "screenshots")
    web.run_app(app, host="127.0.0.1", port=PORT, print=None, access_log=None)


if __name__ == "__main__":
    sys.exit(main())
