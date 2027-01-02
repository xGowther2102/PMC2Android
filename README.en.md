<p align="right">
  <a href="README.md">Español</a> | <b>English</b>
</p>

# PMC2Android — Midnight Club II (PC on Android)

<p align="center">
  <img src="mc2-pc-android/PMC2Android_logo.png" alt="PMC2Android Logo" width="540" />
</p>

> **Project Status:** **Active Development (`v0.9.4` Beta)** — Playable and actively improved.

**PMC2Android** lets you play **Midnight Club II (PC)** **natively on Android**, **without an emulator**, using the original PC game files. It runs directly on 64-bit phones with upgraded visuals, touch controls, and controller support.

---

## Screenshots

| Launcher (`v0.9.4`) | In-Game Main Menu (`60 FPS`) |
| :---: | :---: |
| ![PMC2Android Launcher](docs/screenshots/launcher.png) | ![Midnight Club II Main Menu](docs/screenshots/main_menu.png) |

---

## Highlights

* **Flexible graphics:** automatic profiles for your phone (*Recommended*, *Low*, *Mid*, *High*, or *Custom*), resolution scale (`50%` to `200%`), widescreen mode without stretched cars, adjustable camera view, night lighting polish, edge smoothing, and a **GLES 2.0** option for broader compatibility.
* **Smoother pacing:** steady `30` or `60 FPS` caps, vertical sync (VSync), and an optional on-screen performance bar.
* **`Velocity` touch controls & controllers:** 14 custom MC2-style icons, on-screen button editor, visual styles (`Velocity`, `Xbox`, `PlayStation`, `Switch`), stick or arrows, plus Bluetooth/USB controller remapping.
* **In-game Quick Menu:** adjust settings live, open the virtual keyboard, tweak optional visual/physics upgrades (`MC2HOOK`), and use save-safe cheats and unlocks.
* **Mods & easy backups:** `mods/` folder support with a rescan button and one-tap original backup before trying changes.
* **Clear, modern launcher:** 5 tabs, 4 color themes (*L.A. Midnight*, *Paris Noir*, *Tokyo Drift*, *Mono*), English and Spanish UI, option descriptions, menu music, and built-in update notifications.

---

## What's New in `v0.9.4`

* **Mali visual fix:** fixes missing menus and foreground elements on dark screens (e.g. Helio G85 / Mali-G52).
* **Stronger `GLES 2.0` compatibility mode:** uses the classic compatible rendering path for devices with display glitches.
* **Full viewport at low scale:** in `GLES 2.0` direct mode, the image fills the chosen aspect ratio instead of shrinking to a small center box.

Full version history is available in **[CHANGELOG.md](CHANGELOG.md)**.

---

## Requirements

* Android **8.0** or newer (**64-bit**).
* **OpenGL ES 2.0 / 3.0** compatible graphics.
* About **1.5 GB** of free internal storage for the game files.

---

## Quick Install

1. Download and install the **APK** from **[Releases](../../releases/latest)**.
2. Download the game files: **[Midnight Club II (Game Data)](https://1drv.ms/u/c/096fdc474672e2fd/IQDmJIvbFwmLSrw-XqS5-O2YAVZprXXCJn5VrMr5BR761F0?e=OniMUs)** *(the APK does not include the game assets)*.
3. Extract the folder directly to `/sdcard/Midnight Club II/` (avoid nested folders like `Midnight Club II/Midnight Club II/`).
4. Open **PMC2Android**, tap **Select game folder**, pick `Midnight Club II`, and once it shows **READY**, tap **PLAY**.

For step-by-step instructions, recommended settings per phone, controls, cheats, mods, and troubleshooting, see **[User Guide (`GUIA_USUARIO.md`)](GUIA_USUARIO.md)** *(Spanish)*.

---

## Documentation

* **[User Guide (`GUIA_USUARIO.md`)](GUIA_USUARIO.md)** — Install steps, recommended settings, controls, cheats, mods, and help.
* **[Changelog (`CHANGELOG.md`)](CHANGELOG.md)** — Complete list of changes from earlier versions.
* **[Technical Guide (`DEVELOPMENT.md`)](DEVELOPMENT.md)** — How to build the project from source.
