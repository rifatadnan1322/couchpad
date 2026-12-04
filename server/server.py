#!/usr/bin/env python3
"""
CouchPad server - turns phones into virtual Xbox 360 controllers on Windows.

Every phone that opens the CouchPad page in its browser gets its own virtual
Xbox 360 controller (created through the ViGEmBus driver), so games see real
XInput gamepads. Phones talk to this server over a WebSocket on your Wi-Fi.

Run:  python server.py            (real virtual controllers)
      python server.py --mock     (no driver needed, for testing the UI)
"""
from __future__ import annotations

import argparse
import asyncio
import ipaddress
import json
import logging
import os
import re
import socket
import sys
import time
import webbrowser
from pathlib import Path

from aiohttp import WSMsgType, web

__version__ = "1.2.1"
DOWNLOAD_URL = "https://rifatadnan1322.github.io/couchpad/"   # where phones get the CouchPad app

FROZEN = getattr(sys, "frozen", False)          # running as the installed CouchPadServer.exe
HERE = Path(__file__).resolve().parent
# Packed exe: web files sit in PyInstaller's bundle folder, saved layouts in "data" next to the exe
# (the installer makes that folder writable). From source: both live next to server.py.
WEB_DIR = Path(getattr(sys, "_MEIPASS", HERE)) / "web"
DATA_DIR = Path(os.environ.get("COUCHPAD_DATA") or (Path(sys.executable).parent / "data" if FROZEN else HERE))
LAYOUTS_FILE = DATA_DIR / "layouts.json"

DISCOVERY_PORT = 8766   # UDP: the Android app broadcasts here to find this PC
MAX_PADS = 4           # XInput (what most games read) only supports 4 controllers
GRACE_SECONDS = 120     # a phone that drops off keeps its controller (and player slot) this long
STALE_SECONDS = 2.5     # no packets for this long -> center the sticks and release all buttons

# XInput button bits (same values the phone sends)
BUTTONS = {
    "Up": 0x0001, "Down": 0x0002, "Left": 0x0004, "Right": 0x0008,
    "Start": 0x0010, "Back": 0x0020, "LS": 0x0040, "RS": 0x0080,
    "LB": 0x0100, "RB": 0x0200, "Guide": 0x0400,
    "A": 0x1000, "B": 0x2000, "X": 0x4000, "Y": 0x8000,
}
ALL_BUTTON_BITS = sum(BUTTONS.values())

log = logging.getLogger("couchpad")


def num(value, lo: float, hi: float) -> float:
    try:
        v = float(value)
    except (TypeError, ValueError):
        return 0.0
    if v != v:  # NaN
        return 0.0
    return lo if v < lo else hi if v > hi else v


class PadState:
    __slots__ = ("buttons", "lx", "ly", "rx", "ry", "lt", "rt")

    def __init__(self, buttons=0, lx=0.0, ly=0.0, rx=0.0, ry=0.0, lt=0.0, rt=0.0):
        self.buttons, self.lx, self.ly, self.rx, self.ry, self.lt, self.rt = buttons, lx, ly, rx, ry, lt, rt

    @classmethod
    def from_msg(cls, d: dict) -> "PadState":
        try:
            buttons = int(d.get("b", 0)) & ALL_BUTTON_BITS
        except (TypeError, ValueError):
            buttons = 0
        return cls(buttons,
                   num(d.get("lx"), -1, 1), num(d.get("ly"), -1, 1),
                   num(d.get("rx"), -1, 1), num(d.get("ry"), -1, 1),
                   num(d.get("lt"), 0, 1), num(d.get("rt"), 0, 1))

    def is_neutral(self) -> bool:
        return not (self.buttons or self.lx or self.ly or self.rx or self.ry or self.lt or self.rt)

    def to_json(self) -> dict:
        return {"buttons": [n for n, b in BUTTONS.items() if self.buttons & b],
                "lx": round(self.lx, 2), "ly": round(self.ly, 2),
                "rx": round(self.rx, 2), "ry": round(self.ry, 2),
                "lt": round(self.lt, 2), "rt": round(self.rt, 2)}


# --------------------------------------------------------------------------- backends

class MockPad:
    """Stands in for a virtual controller when running with --mock."""

    def apply(self, s: PadState) -> None:
        log.debug("mock pad <- %s", s.to_json())

    def close(self) -> None:
        pass


class MockBackend:
    name = "mock (no virtual controllers are created)"

    def create(self, on_feedback) -> MockPad:
        return MockPad()


# Unplugged controllers are parked here and never freed. ViGEmClient's rumble
# notification thread can still touch a target (and its Python callback) after
# it is unplugged; freeing them crashed the whole server (native access violation)
# when the next controller was plugged in. Keeping them costs a few hundred bytes each.
_UNPLUGGED: list = []


class VigemPad:
    """One virtual Xbox 360 controller."""

    def __init__(self, vg, on_feedback):
        from vgamepad.win import vigem_client
        self._vcli = vigem_client
        self._pad = vg.VX360Gamepad()
        self._pad.update()  # push a centred report right away (a fresh pad can read as slightly off-centre)
        self._buttons = 0
        alive = self._alive = [True]

        # Called from a ViGEm thread when the game sets rumble or Windows assigns
        # the player LED. Deliberately does not reference self.
        def _cb(client, target, large_motor, small_motor, led_number, user_data):
            if alive[0]:
                on_feedback(int(large_motor), int(small_motor), int(led_number))

        self._pad.register_notification(callback_function=_cb)

    def apply(self, s: PadState) -> None:
        p = self._pad
        if p is None:
            return
        changed = self._buttons ^ s.buttons
        if changed:
            for bit in BUTTONS.values():
                if changed & bit:
                    if s.buttons & bit:
                        p.press_button(button=bit)
                    else:
                        p.release_button(button=bit)
            self._buttons = s.buttons
        p.left_joystick_float(x_value_float=s.lx, y_value_float=s.ly)
        p.right_joystick_float(x_value_float=s.rx, y_value_float=s.ry)
        p.left_trigger_float(value_float=s.lt)
        p.right_trigger_float(value_float=s.rt)
        p.update()

    def close(self) -> None:
        pad, self._pad = self._pad, None
        if pad is None:
            return
        self._alive[0] = False
        try:
            pad.reset()
            pad.update()
        except Exception:
            pass
        try:
            self._vcli.vigem_target_remove(pad._busp, pad._devicep)  # unplug from Windows
        except Exception as e:
            log.warning("Could not unplug controller cleanly: %s", e)
        _UNPLUGGED.append(pad)  # never freed: see _UNPLUGGED above


class VigemBackend:
    name = "ViGEmBus (virtual Xbox 360 controllers)"

    def __init__(self):
        import vgamepad  # noqa: F401  (raises if the ViGEm client can't load)
        self.vg = vgamepad

    def create(self, on_feedback) -> VigemPad:
        return VigemPad(self.vg, on_feedback)


# --------------------------------------------------------------------------- sessions

class Session:
    """One phone = one controller. Survives short disconnects so players keep their slot."""

    def __init__(self, cid: str, name: str, slot: int, pad, hold: bool = False):
        self.cid = cid
        self.name = name
        # hold: the CouchPad Android app keeps its controller until the player presses
        # Disconnect or it is unplugged from the PC dashboard - it never times out.
        self.hold = hold
        self.slot = slot                    # our 1..4 slot
        self.xinput_index: int | None = None  # what Windows actually assigned (0..3)
        self.pad = pad
        self.state = PadState()
        self.ws: web.WebSocketResponse | None = None
        self.last_seen = time.monotonic()
        self.disconnected_at: float | None = None
        self.rumble = (0, 0)
        self.rtt: float | None = None

    @property
    def player(self) -> int:
        return self.xinput_index + 1 if self.xinput_index is not None else self.slot

    def set_state(self, s: PadState) -> None:
        self.state = s
        try:
            self.pad.apply(s)
        except Exception as e:  # never let one bad pad take the server down
            log.warning("Controller update failed for %s: %s", self.name, e)

    def neutral(self) -> None:
        if not self.state.is_neutral():
            self.set_state(PadState())


class CouchPadServer:
    def __init__(self, backend, url: str):
        self.backend = backend
        self.url = url
        self.sessions: dict[str, Session] = {}
        self.loop: asyncio.AbstractEventLoop | None = None
        self.layouts = self._load_layouts()

    # ---- layouts shared between phones -------------------------------------
    def _load_layouts(self) -> dict:
        try:
            data = json.loads(LAYOUTS_FILE.read_text(encoding="utf-8"))
            return data if isinstance(data, dict) else {}
        except FileNotFoundError:
            return {}
        except Exception as e:
            log.warning("Could not read %s (%s); starting with no saved layouts", LAYOUTS_FILE.name, e)
            return {}

    def _save_layouts(self) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        tmp = LAYOUTS_FILE.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.layouts, indent=1), encoding="utf-8")
        os.replace(tmp, LAYOUTS_FILE)

    # ---- controller lifecycle ----------------------------------------------
    def _free_slot(self) -> int | None:
        used = {s.slot for s in self.sessions.values()}
        return next((i for i in range(1, MAX_PADS + 1) if i not in used), None)

    def _remove(self, s: Session, reason: str) -> None:
        self.sessions.pop(s.cid, None)
        try:
            s.pad.close()
        except Exception as e:
            log.warning("Error unplugging controller: %s", e)
        log.info("Controller %d (%s) unplugged: %s", s.player, s.name, reason)

    def _feedback(self, cid: str, large: int, small: int, led: int) -> None:
        # ViGEm thread -> event loop
        if self.loop:
            self.loop.call_soon_threadsafe(self._on_feedback, cid, large, small, led)

    def _on_feedback(self, cid: str, large: int, small: int, led: int) -> None:
        s = self.sessions.get(cid)
        if not s:
            return
        if 0 <= led <= 3 and s.xinput_index != led:
            s.xinput_index = led
            self._send(s, {"t": "player", "n": s.player})
        if (large, small) != s.rumble:
            s.rumble = (large, small)
            self._send(s, {"t": "rumble", "l": large, "s": small})

    def _send(self, s: Session, msg: dict) -> None:
        ws = s.ws
        if ws is not None and not ws.closed:
            asyncio.ensure_future(self._safe_send(ws, msg))

    @staticmethod
    async def _safe_send(ws, msg: dict) -> None:
        try:
            await ws.send_str(json.dumps(msg))
        except Exception:
            pass

    async def attach(self, ws, cid: str, name: str, hold: bool = False) -> Session | None:
        s = self.sessions.get(cid)
        if s is not None:
            old = s.ws
            if old is not None and old is not ws and not old.closed:
                await self._safe_send(old, {"t": "replaced"})
                await old.close()
            s.name = name or s.name
            s.hold = hold
            log.info("Controller %d (%s) reconnected", s.player, s.name)
        else:
            if len(self.sessions) >= MAX_PADS:
                # make room by dropping the browser phone that has been gone the longest
                # (app phones are held until they disconnect or are unplugged on the PC)
                idle = [x for x in self.sessions.values() if x.ws is None and not x.hold]
                if idle:
                    self._remove(min(idle, key=lambda x: x.disconnected_at or 0), "slot needed by a new phone")
            slot = self._free_slot()
            if slot is None:
                await ws.send_str(json.dumps({"t": "error", "msg": f"All {MAX_PADS} controllers are in use. "
                                              "Unplug one on the PC dashboard to make room."}))
                return None
            try:
                pad = self.backend.create(lambda l, sm, led, _cid=cid: self._feedback(_cid, l, sm, led))
            except Exception as e:
                log.error("Could not create a virtual controller: %s", e)
                await ws.send_str(json.dumps({"t": "error", "msg": "The PC could not create a virtual controller. Check the server window."}))
                return None
            s = Session(cid, name or f"Player {slot}", slot, pad, hold)
            self.sessions[cid] = s
            log.info("Controller %d plugged in for %s%s", s.player, s.name, " (app)" if hold else "")
        s.ws = ws
        s.disconnected_at = None
        s.last_seen = time.monotonic()
        await ws.send_str(json.dumps({"t": "welcome", "player": s.player, "hold": s.hold,
                                      "mock": isinstance(self.backend, MockBackend)}))
        return s

    def detach(self, ws, s: Session) -> None:
        if s.ws is ws:
            s.ws = None
            s.disconnected_at = time.monotonic()
            s.neutral()
            if s.hold:
                log.info("Controller %d (%s) lost its phone; holding it until the phone returns or "
                         "you unplug it on the dashboard", s.player, s.name)
            else:
                log.info("Controller %d (%s) lost its phone; keeping it for %ds", s.player, s.name, GRACE_SECONDS)

    async def watchdog(self) -> None:
        while True:
            await asyncio.sleep(0.5)
            now = time.monotonic()
            for s in list(self.sessions.values()):
                if s.ws is not None and now - s.last_seen > STALE_SECONDS:
                    s.neutral()   # phone froze / Wi-Fi hiccup: don't leave a stick held
                elif (s.ws is None and not s.hold and s.disconnected_at
                      and now - s.disconnected_at > GRACE_SECONDS):
                    self._remove(s, "phone did not come back")

    def shutdown(self) -> None:
        for s in list(self.sessions.values()):
            self._remove(s, "server stopped")

    # ---- HTTP handlers -----------------------------------------------------
    async def ws_handler(self, request: web.Request) -> web.WebSocketResponse:
        ws = web.WebSocketResponse(heartbeat=4.0, max_msg_size=16 * 1024)
        await ws.prepare(request)
        session: Session | None = None
        try:
            async for msg in ws:
                if msg.type != WSMsgType.TEXT:
                    continue
                try:
                    d = json.loads(msg.data)
                except ValueError:
                    continue
                if not isinstance(d, dict):
                    continue
                t = d.get("t")
                if session is not None:
                    session.last_seen = time.monotonic()
                if t == "s" and session is not None:
                    session.set_state(PadState.from_msg(d))
                elif t == "p":
                    if session is not None and isinstance(d.get("rtt"), (int, float)):
                        session.rtt = float(d["rtt"])
                    await ws.send_str(json.dumps({"t": "p", "ts": d.get("ts")}))
                elif t == "hello" and session is None:
                    cid = str(d.get("id", ""))[:64]
                    if not re.fullmatch(r"[A-Za-z0-9_-]{8,64}", cid):
                        await ws.send_str(json.dumps({"t": "error", "msg": "Bad client id"}))
                        break
                    name = re.sub(r"[\x00-\x1f]", "", str(d.get("name", "")))[:20].strip()
                    session = await self.attach(ws, cid, name, hold=d.get("hold") is True)
                    if session is None:
                        break
                elif t == "name" and session is not None:
                    name = re.sub(r"[\x00-\x1f]", "", str(d.get("name", "")))[:20].strip()
                    if name:
                        session.name = name
                elif t == "bye" and session is not None:
                    self._remove(session, "player left")
                    session = None
                    break
        finally:
            if session is not None:
                self.detach(ws, session)
        return ws

    async def index(self, request):
        return web.FileResponse(WEB_DIR / "index.html")

    async def host_page(self, request):
        return web.FileResponse(WEB_DIR / "host.html")

    async def get_layouts(self, request):
        return web.json_response(self.layouts)

    async def put_layout(self, request):
        name = request.match_info["name"].strip()[:40]
        if not name:
            raise web.HTTPBadRequest(text="name required")
        if request.content_length and request.content_length > 64 * 1024:
            raise web.HTTPRequestEntityTooLarge(max_size=64 * 1024, actual_size=request.content_length)
        try:
            data = await request.json()
        except ValueError:
            raise web.HTTPBadRequest(text="invalid JSON")
        if not isinstance(data, dict) or not isinstance(data.get("controls"), list) or len(data["controls"]) > 64:
            raise web.HTTPBadRequest(text="not a layout")
        if name not in self.layouts and len(self.layouts) >= 100:
            raise web.HTTPBadRequest(text="too many saved layouts")
        data["name"] = name
        self.layouts[name] = data
        self._save_layouts()
        log.info("Layout saved: %s", name)
        return web.json_response({"ok": True})

    async def delete_layout(self, request):
        name = request.match_info["name"]
        if self.layouts.pop(name, None) is not None:
            self._save_layouts()
            log.info("Layout deleted: %s", name)
        return web.json_response({"ok": True})

    # host-only (this PC) endpoints
    @staticmethod
    def _require_local(request):
        try:
            if ipaddress.ip_address(request.remote or "").is_loopback:
                return
        except ValueError:
            pass
        raise web.HTTPForbidden(text="Only available on the PC running CouchPad")

    async def status(self, request):
        self._require_local(request)
        now = time.monotonic()
        players = []
        for s in sorted(self.sessions.values(), key=lambda x: x.player):
            players.append({
                "id": s.cid, "name": s.name, "player": s.player, "connected": s.ws is not None, "hold": s.hold,
                "gone_for": None if s.ws is not None else round(now - (s.disconnected_at or now)),
                "rtt": s.rtt, "state": s.state.to_json(), "rumble": s.rumble,
            })
        return web.json_response({"url": self.url, "mock": isinstance(self.backend, MockBackend),
                                  "backend": self.backend.name, "max": MAX_PADS, "players": players})

    async def qr(self, request):
        try:
            import qrcode
            import qrcode.image.svg
        except ImportError:
            raise web.HTTPNotFound(text="qrcode package not installed")
        # ?target=download: the "get the app" code; default: this PC's address (the app scans that to connect)
        text = DOWNLOAD_URL if request.query.get("target") == "download" else self.url
        img = qrcode.make(text, image_factory=qrcode.image.svg.SvgPathImage, box_size=12, border=2)
        return web.Response(body=img.to_string(), content_type="image/svg+xml")

    async def buzz(self, request):
        self._require_local(request)
        s = self.sessions.get(request.match_info["cid"])
        if s:
            self._send(s, {"t": "buzz", "n": s.player})
        return web.json_response({"ok": bool(s)})

    async def kick(self, request):
        self._require_local(request)
        s = self.sessions.get(request.match_info["cid"])
        if s:
            ws = s.ws
            self._remove(s, "removed from the PC")
            if ws is not None and not ws.closed:
                await self._safe_send(ws, {"t": "kicked"})
                await ws.close()
        return web.json_response({"ok": bool(s)})


class Discovery(asyncio.DatagramProtocol):
    """Answers 'COUCHPAD_DISCOVER' broadcasts so the Android app finds this PC by itself."""

    def __init__(self, server: "CouchPadServer"):
        self.server = server
        self.transport = None

    def connection_made(self, transport):
        self.transport = transport

    def datagram_received(self, data, addr):
        if data.strip() != b"COUCHPAD_DISCOVER":
            return
        reply = {"app": "couchpad", "name": socket.gethostname(), "url": self.server.url,
                 "players": len(self.server.sessions), "max": MAX_PADS}
        self.transport.sendto(json.dumps(reply).encode(), addr)


@web.middleware
async def no_cache(request, handler):
    resp = await handler(request)
    resp.headers["Cache-Control"] = "no-store"
    return resp


def lan_ip() -> str:
    """Best guess at this PC's Wi-Fi/LAN address (no packets are actually sent)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))
        return s.getsockname()[0]
    except OSError:
        return socket.gethostbyname(socket.gethostname())
    finally:
        s.close()


def qr_lines(text: str) -> list[str]:
    """
    The QR code as console text, two module rows per line using half blocks (▀ ▄ █).
    Console text is light on a dark background, so the LIGHT modules are the ones drawn, and a
    3-module light border (quiet zone) is drawn around it so phone scanners can find the code.
    """
    try:
        import qrcode
        import qrcode.constants
    except ImportError:
        return []
    q = qrcode.QRCode(border=3, error_correction=qrcode.constants.ERROR_CORRECT_M)
    q.add_data(text)
    q.make(fit=True)
    m = q.get_matrix()                       # True = dark module
    if len(m) % 2:
        m.append([False] * len(m[0]))        # pad with a light row
    chars = {(False, False): "█", (False, True): "▀", (True, False): "▄", (True, True): " "}
    return ["".join(chars[(top, bottom)] for top, bottom in zip(m[y], m[y + 1])) for y in range(0, len(m), 2)]


def show_banner(url: str, port: int, backend_name: str) -> None:
    """Connection info + QR code. Printed at start and again whenever Enter is pressed in the console."""
    out = ["",
           f"  CouchPad {__version__} is running   -   backend: {backend_name}",
           "",
           "  In the CouchPad app tap 'Scan QR code' and point the phone at this code",
           "  (or open the address below in a phone browser):",
           ""]
    out += ["    " + line for line in qr_lines(url)]
    out += ["",
            f"      {url}",
            "",
            f"  No app yet? Get it at {DOWNLOAD_URL}",
            f"  Host dashboard (this PC):  http://localhost:{port}/host",
            "  Press Enter to show this QR code again. Ctrl+C or closing this window stops CouchPad",
            "  (controllers unplug).",
            ""]
    try:
        print("\n".join(out), flush=True)
    except UnicodeEncodeError:               # console that can't show block characters
        print("\n".join(line for line in out if "█" not in line and "▀" not in line and "▄" not in line), flush=True)


def watch_enter_key(loop: asyncio.AbstractEventLoop, show) -> None:
    """Background thread: every Enter in the console re-prints the QR code (it scrolls away as phones connect)."""
    import threading

    def run():
        try:
            while sys.stdin.readline():
                loop.call_soon_threadsafe(show)
        except Exception:
            pass

    if sys.stdin is not None and sys.stdin.isatty():
        threading.Thread(target=run, name="enter-key", daemon=True).start()


def prepare_console() -> None:
    """Name the window and make it tall enough for the whole QR code (classic Windows console)."""
    if os.name != "nt" or not sys.stdout.isatty():
        return
    try:
        os.system("title CouchPad Server")
        os.system("mode con: cols=100 lines=48 >nul 2>&1")
    except Exception:
        pass


def explain_driver_problem(err: Exception) -> None:
    if getattr(err, "winerror", None) == 206:
        print("\n" + "=" * 70)
        print(" The CouchPad folder is buried too deep for Windows (path too long).")
        print(f" It is currently in: {HERE.parent}")
        print(" Move the whole CouchPad folder somewhere short, e.g. C:\\CouchPad,")
        print(" delete the server\\.venv folder inside it, and run start.bat again.")
        print("=" * 70 + "\n")
        return
    print("\n" + "=" * 70)
    print(" Could not create a virtual Xbox controller.")
    print(f" Reason: {err}")
    print()
    print(" CouchPad needs the ViGEmBus driver (made by Nefarius, digitally signed).")
    print(" The 'vgamepad' package ships its installer. You can run it from:")
    try:
        import vgamepad
        root = Path(vgamepad.__file__).parent
        for msi in sorted(root.rglob("*.msi")) + sorted(root.rglob("*Setup*.exe")):
            print("   ", msi)
    except Exception:
        print("    (install the 'vgamepad' package first: pip install vgamepad)")
    print(" ...or get it from https://github.com/nefarius/ViGEmBus/releases")
    print(" Then start CouchPad again. To try the phone UI without the driver:")
    print("    CouchPadServer.exe --mock" if FROZEN else "    start.bat --mock")
    print("=" * 70 + "\n")


async def amain(args) -> None:
    ip = args.ip or lan_ip()
    url = f"http://{ip}:{args.port}"

    if args.mock:
        backend = MockBackend()
    else:
        try:
            backend = VigemBackend()   # importing vgamepad connects to ViGEmBus, so a missing driver fails here
        except Exception as e:
            explain_driver_problem(e)
            sys.exit(1)

    server = CouchPadServer(backend, url)
    server.loop = asyncio.get_running_loop()

    app = web.Application(middlewares=[no_cache])
    app.router.add_get("/", server.index)
    app.router.add_get("/host", server.host_page)
    app.router.add_get("/ws", server.ws_handler)
    app.router.add_get("/api/layouts", server.get_layouts)
    app.router.add_put("/api/layouts/{name}", server.put_layout)
    app.router.add_delete("/api/layouts/{name}", server.delete_layout)
    app.router.add_get("/api/status", server.status)
    app.router.add_get("/api/qr.svg", server.qr)
    app.router.add_post("/api/buzz/{cid}", server.buzz)
    app.router.add_post("/api/kick/{cid}", server.kick)
    app.router.add_static("/static/", WEB_DIR)

    runner = web.AppRunner(app, access_log=None)
    await runner.setup()
    try:
        await web.TCPSite(runner, args.bind, args.port).start()
    except OSError as e:
        print(f"\nPort {args.port} is busy ({e}). Is CouchPad already running in another window?\n")
        sys.exit(1)

    watchdog = asyncio.create_task(server.watchdog())
    discovery = None
    try:
        discovery, _ = await server.loop.create_datagram_endpoint(
            lambda: Discovery(server), local_addr=("0.0.0.0", DISCOVERY_PORT))
    except OSError as e:
        log.warning("Auto-discovery for the Android app is off (UDP %d busy: %s)", DISCOVERY_PORT, e)

    banner = lambda: show_banner(url, args.port, backend.name)   # noqa: E731
    banner()
    watch_enter_key(server.loop, banner)

    if not args.no_browser:
        webbrowser.open(f"http://localhost:{args.port}/host")

    try:
        await asyncio.Event().wait()
    finally:
        watchdog.cancel()
        if discovery is not None:
            discovery.close()
        server.shutdown()
        await runner.cleanup()


def main() -> None:
    ap = argparse.ArgumentParser(description="CouchPad: phones as virtual Xbox controllers")
    ap.add_argument("--version", action="version", version=f"CouchPad {__version__}")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--bind", default="0.0.0.0", help="address to listen on (default: all)")
    ap.add_argument("--ip", help="address to show phones, if auto-detection picks the wrong network")
    ap.add_argument("--mock", action="store_true", help="don't create virtual controllers (UI testing)")
    ap.add_argument("--no-browser", action="store_true", help="don't open the host dashboard")
    ap.add_argument("-v", "--verbose", action="store_true")
    args = ap.parse_args()

    prepare_console()
    try:
        sys.stdout.reconfigure(encoding="utf-8")  # for the QR code in old consoles
    except Exception:
        pass
    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.INFO,
                        format="  %(asctime)s  %(message)s", datefmt="%H:%M:%S")
    logging.getLogger("aiohttp").setLevel(logging.WARNING)
    code = 0
    try:
        asyncio.run(amain(args))
    except KeyboardInterrupt:
        print("\n  CouchPad stopped. All virtual controllers unplugged.")
    except SystemExit as e:
        code = e.code if isinstance(e.code, int) else 1
    if code and FROZEN:
        # started from a shortcut: keep the window open so the message can be read
        try:
            input("  Press Enter to close this window...")
        except Exception:
            pass
    # Controllers are already unplugged. Skip Python's teardown, where the ViGEm
    # client library can crash while its background threads are still running.
    sys.stdout.flush()
    sys.stderr.flush()
    os._exit(code)


if __name__ == "__main__":
    main()
