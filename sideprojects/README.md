# Side projects

Separate Android apps bundled with Sketchware Arena. CI builds them, signs them with
`testkey.keystore` and packs them into `app/src/main/assets/sideapps/`:

| Folder | Source | Used by |
| --- | --- | --- |
| `UbuntuTerminal` | https://github.com/AndroidEXL/UbuntuTerminal | Design → Drawer → **Terminal Android** |
| `NewBlackbox` | https://github.com/ALEX5402/NewBlackbox | Design → Run ▾ → **Run As Emulator** |

They stay separate apps because both rely on `targetSdk 28` behaviors and their own manifests
(PRoot binaries for Ubuntu, component stubs for the virtual engine).

Changes from upstream:
- `NewBlackbox`: added `RunApkActivity` (action `top.niunaijun.blackbox.action.RUN_APK`) that
  installs an APK given as a content Uri inside BlackBox and launches it directly.
