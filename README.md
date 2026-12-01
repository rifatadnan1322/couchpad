# CouchPad

Turn Android phones into Xbox controllers for your Windows PC. Every phone shows up
in Windows as its own **Xbox 360 controller**, so games like Overcooked 2 (Epic Games
Store or anywhere else) see them exactly like real gamepads.

- **The PC is the hub.** It creates the virtual controllers, hands out player slots and stores
  every layout, so all phones share them.
- **Android app** (`CouchPad.apk`): finds the PC by itself, runs fullscreen in landscape, keeps
  the screen on, holds Wi-Fi in low-latency mode, and uses the phone's real vibration strength.
- **No-install option:** any phone (even a guest's iPhone) can open the address in a browser.
- **Fully customizable.** Move, resize, recolour and remap every button, add sticks/D-pads,
  choose a style. An AirConsole-style party layout is the default.
- **Up to 4 players**, with game rumble passed through to the phones.

## How it works

```
Android app / browser  --Wi-Fi-->  server.py on the PC  --ViGEmBus driver-->  4x "Xbox 360 Controller"  -->  game
```

Games read controllers through Windows' XInput, and ViGEmBus makes the virtual pads real XInput
devices. The Epic launcher has no controller layer of its own, so it doesn't get in the way.
ViGEmBus is a digitally signed driver by Nefarius (also used by tools like DS4Windows). The
installer adds it if it's missing. Its developer has stopped making new versions, but it still
works on Windows 10 and 11.

## Install

Download both files from the **[latest release](https://github.com/rifatadnan1322/couchpad/releases/latest)**.

### On the PC: `CouchPad-Server-Setup-x.y.z.exe`

Run it and click through. It:
- installs CouchPad Server (you can choose the folder, e.g. on `D:`) with Start-menu and desktop shortcuts
- installs the ViGEmBus driver if this PC doesn't have it yet
- allows phones on your **Private** (home) network through Windows Firewall
- starts the server when it's done

Windows SmartScreen may say "Windows protected your PC" because the installer isn't code-signed
with a paid certificate. Click *More info → Run anyway*. Your Wi-Fi must be set to *Private* in
Windows, and guest Wi-Fi networks usually block phones from talking to the PC.
Uninstall it from *Settings → Apps* like any program.

### On each Android phone: `CouchPad.apk`

Open the release page on the phone (or copy the file over) and tap the APK. Allow "install unknown
apps" for your browser or file manager when Android asks. It isn't on the Play Store; Play Protect
may ask you to confirm, since it doesn't know the app.

**No app?** Any phone (even an iPhone) can open the address shown on the PC
(e.g. `http://192.168.1.23:8765`) in a browser, or scan the QR code on the PC dashboard.

## Playing

1. Start **CouchPad Server** on the PC. A dashboard opens with the address, a QR code and the live controllers.
2. Open CouchPad on each phone. The PC appears in the list; tap it. (Or type the address.)
3. Enter a name, pick a layout, tap **Start playing**. Your screen turns your player colour
   (P1 blue, P2 red, P3 green, P4 yellow).
4. Start Overcooked 2 and have everyone press **A** to join.

On the dashboard, **Buzz** makes a phone vibrate and flash its player number; **Unplug** removes a
controller. In the app, press back **twice** to leave the controller (so one slip doesn't drop you).

## Built-in layouts

| Layout | What it is |
|---|---|
| **Party (AirConsole-style)** *(default)* | Screen in your player colour; touch anywhere on the left half for a stick that appears under your thumb; big round **A Grab**, **X Chop**, **B Dash**. |
| **Party zones** | Same, but the right half is two giant buttons (A and B). Great for kids. |
| **Overcooked 2** | Dark classic look, A/X/B/Y diamond, Start and Back. |
| **Full controller** | Every Xbox input: two sticks, D-pad, LB/RB/LT/RT, Start/Back. |
| **Simple** | One stick, A and B. |

You can slide your thumb between buttons without lifting it.

## Customizing

Tap **⚙** → **Customize layout**:
- **drag** any control to move it; drag its **blue dot** to resize (giant zones stretch width and height separately)
- **tap** a control to open its panel:
  - **Sends**: tap any Xbox input to remap it (A/B/X/Y, bumpers, triggers, Start/Back, stick clicks, D-pad, Guide)
  - label, colour, shape (circle, pill, rounded square, **giant zone**), size
  - sticks can act as the **left stick**, **right stick** or an **8-way D-pad**, fixed or floating
  - duplicate or delete
- **+ Button / + Stick / + D-pad** add controls; the style switch picks **Classic** or **Party colours**
- **Save** stores the layout on the PC (`server/layouts.json`), so every phone can pick it

The ⚙ menu also has stick dead zone, the tilt where you reach full speed, button opacity,
vibration on/off and whether floating sticks follow your thumb.

## Good to know

- **Latency** shows at the top of the phone. Home Wi-Fi is usually 5–20 ms; 5 GHz Wi-Fi is better.
- **If a phone drops out** (screen lock, Wi-Fi hiccup), its buttons and sticks are released
  immediately. When it comes back within 2 minutes it gets the **same** controller back.
- **Security:** anyone on your Wi-Fi can join as a controller. The dashboard's Unplug/Buzz only work
  on the PC itself. Don't run this on public Wi-Fi.
- Server options (add to the shortcut, or after `start.bat`): `--mock` (no virtual controllers,
  for testing), `--port 8766`, `--ip 192.168.x.x` (if the wrong address is detected), `--no-browser`.

## For developers

**Run from source** (no install): double-click `start.bat`. It makes a Python environment in
`server\.venv` and runs `server\server.py`. If Windows Firewall asks about Python, allow Private
networks, or right-click `allow-firewall.bat` → *Run as administrator*. Keep the folder at a short
path: deeply nested folders break the driver library because of Windows' path-length limit.

**Build the PC installer:** `installer\build-installer.bat` packs the server with PyInstaller and
wraps it with Inno Setup 6 into `dist\CouchPad-Server-Setup-<version>.exe`. The version comes
from `__version__` in `server/server.py`.

**Build the Android app:** `android\build-apk.bat` writes `dist\CouchPad.apk`. The app uses no
third-party libraries: one Java activity plus a connect screen. The controller screen itself is the
web page in `server/web/`, loaded from the PC, so UI and layout changes there reach every phone
without reinstalling the app.

Both scripts expect their tools in `D:\CouchPadTools` (set `COUCHPAD_TOOLS` to use another folder):
Python 3.12, Java 17, Gradle 8.7, Android SDK 34, Inno Setup 6. The APK is signed with
`android-user-home\debug.keystore` in that folder. **Keep that file safe:** updates only install
over an existing CouchPad if they're signed with the same key.

## Files

```
start.bat              run the PC server from source
allow-firewall.bat     firewall rules when running from source (run as admin)
server/server.py       PC server: virtual controllers, player slots, layouts, discovery
server/web/            controller screen + layout editor (index.html, app.js, app.css), PC dashboard (host.html)
android/               Android app source + build-apk.bat
installer/             Inno Setup script + build-installer.bat
assets/                icon (make_icon.py draws couchpad.ico)
```

## Credits

Virtual controllers by [ViGEmBus](https://github.com/nefarius/ViGEmBus) (BSD-3-Clause, bundled in the
installer) via [vgamepad](https://github.com/yannbouteiller/vgamepad) (MIT). Web server:
[aiohttp](https://github.com/aio-libs/aiohttp). QR codes: [qrcode](https://github.com/lincolnloop/python-qrcode).
