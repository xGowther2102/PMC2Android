<p align="right">
  <a href="README.md">Español</a> | <b>English</b>
</p>

# PMC2Android — Midnight Club II (PC → Android ARM64)

<p align="center">
  <img src="mc2-pc-android/PMC2Android_logo.png" alt="PMC2Android Logo" width="540" />
</p>

> **Project Status:** **Active Development (`v0.9.2` Beta)** — Playable and actively improved.

**PMC2Android** is a native port of **Midnight Club II (PC)** for Android built through **static recompilation to ARM64** rather than traditional emulation. Instead of translating x86 instructions at runtime like an emulator, all `11,226` original game functions are compiled directly into native 64-bit code running on a custom **Win32 + Direct3D 9 → OpenGL ES 3.0**, **AAudio/DirectMusic**, and **FFmpeg** bridge.

---

## Screenshots

| Launcher (`v0.9.2`) | In-Game Main Menu (`60 FPS`) |
| :---: | :---: |
| ![PMC2Android Launcher](docs/screenshots/launcher.png) | ![Midnight Club II Main Menu](docs/screenshots/main_menu.png) |

---

## Features Beyond Vanilla Midnight Club II (PC)

In addition to running the full PC game natively on Android without an emulator, PMC2Android includes built-in visual upgrades, utilities, and patches:

### Graphics, Widescreen & Performance Upgrades (OpenGL ES 3.0)
* **Automatic Hardware Detection:** inspects your GPU, CPU cores, and RAM to recommend the best graphics profile (*Recommended*, *Low*, *Mid*, *High*, or *Custom*).
* **Resolution Scaling & Supersampling (`50%` – `200%`):** run below native resolution for maximum smoothness or supersample above native resolution for sharper visuals.
* **Widescreen Hor+ & 3D FOV (`85%` – `125%`):** `16:9`, `Full`, and `4:3` aspect modes, applying Hor+ strictly to 3D perspective projections so 2D UI stays properly scaled.
* **Modern Post-Processing & Quality:** selective **Bloom** for night lights and neon, **FXAA** anti-aliasing, **night contrast/sharpness** enhancement, **MSAA (`2x` / `4x`)**, anisotropic filtering (`up to 16x`), atmospheric fog, and 24-bit depth buffer.
* **PP4D-Style Performance Overlay:** configurable HUD bar (`FPS`, `COMP`, `FULL`) positioned `LEFT` / `CENTER` / `RIGHT` with dynamic touch-HUD avoidance, showing FPS, CPU usage, GPU frame time (`ms`), RAM, and temperature.
* **Fast Loading & Compatibility:** ~2.7× faster menu loading (`19.9 s → 7.3 s` on POCO F3 after removing redundant stock `.dat` mounts), **16 KB** page alignment (Android 15+), atomic cross-process settings (`ProcessPrefs`), Big-Core affinity, and **ADPF** support.

### Integrated `mc2hook` Framework (Native ARM64 Port of [jtxredline/mc2hook](https://github.com/jtxredline/mc2hook))
Configurable directly from *Settings → MC2HOOK / Online* (based on the [mc2hook](https://github.com/jtxredline/mc2hook) fork):
* **Built-in OpenSpy Support:** toggleable option to restore multiplayer connectivity after GameSpy shutdown.
* **HD Vehicle Reflections:** scalable reflection resolution (`128` up to `1024 px`), no-skip reflection updates, and car body shaders.
* **World & Traffic:** extended draw and traffic distance (`1.0x` – `2.5x`), player car models for AI racers, adjustable vehicle shadows (`50%` – `150%`), and expanded world map boundaries.
* **Physics & Classic Fixes:** 60 FPS *burnout/nitro* fix, controller fast menu scroll fix, manual transmission reverse fix, **Time Warp (`0.5x` – `1.5x`)**, and **adjustable gravity** (live-synced).

### Mod Manager, Extensive Verifier & Original Backup
* **Extensive Verifier (2-tier):** single-pass cached boot scan plus deep verification under *Files → SAF Data* (`mc2.exe`, `assets_p.dat` `Dave`/ZIP, `streams_pc.dat`, 27 `cpvs`, 27 `texture_x`, 83 `.bik` videos, 26 `.dls`, 48 `.sgt`, `userdata/`, free storage, and FD headroom).
* **Overhauled Mods Engine (`is_mod` + `mods_overlay.zip`):** tags mods by origin without scanning stock `.dat`s, packs loose overrides into cached `cache/mods_overlay.zip` (`STORED`, covering `model/`, `geometry/`, `fonts/`, `tune/`, etc.), supports `.dat`/`.zip` packs, and auto-enables `multi_dat` only when mods exist.
* **Original Backup:** create and restore a one-tap backup of your original game files before installing mods.

### `Velocity` Controls, Cheats / Trainer & Launcher
* **`Velocity` Touch HUD:** 14 custom MC2-styled icons, interactive layout editor (`60%` – `165%`), in-app button guide, and templates (`Velocity`, `Xbox`, `PlayStation`, `Switch`).
* **Upgraded Controller Support:** full remapping, radial deadzone with hysteresis, Bluetooth `BACK→SELECT` fix, and automatic touch-HUD hide when a physical gamepad connects.
* **In-Game Quick Menu (`PAD | CFG | FPS | MC2 | CHT`):** live tweaks, virtual keyboard, and a full **`CHT` (Cheats / Trainer)** tab with built-in MC2 PC codes (save-safe), granular campaign-safe unlocks, quick actions (*Car Hop*, *Repair*, *Forward Boost*, *Instant Stop*, *Instant Race Win*), live external trainer toggles (*Auto-repair*, *Super grip*, *Super accel*, *No cops*, *Freeze timer/AI*), and environment overrides.
* **5-Tab Launcher & 4 Themes:** *L.A. Midnight*, *Paris Noir*, *Tokyo Drift*, and *Mono*, *Google Sans Flex* typography, native `dmsynth.dll`-rendered menu BGM, GitHub auto-updater (*Info → Updates*), clean zero-emoji UI, and full **Android 8.0 – 16+ (Scoped Storage / SAF)** support.
* **Diagnostics & Crash Reporting:** zero-overhead async `mc2_session.log` / `.prev.log`, `CrashReporter` with `ApplicationExitInfo` + startup crash prompt, and one-tap `.zip` log bundle export/share from *Info → Logs & Crash* or *FPS*.

---

## Requirements
* Android **8.0** or higher (**64-bit / `arm64-v8a`**).
* **OpenGL ES 3.0** compatible GPU.
* ~1.5 GB of free internal storage for game data.

---

## How to Install & Play

### 1. Download the App and Game Data
1. Download and install the latest **APK** from the **[Releases](../../releases/latest)** tab.
2. Download the game data archive: **[Midnight Club II (Game Data)](https://1drv.ms/u/c/096fdc474672e2fd/IQDmJIvbFwmLSrw-XqS5-O2YAVZprXXCJn5VrMr5BR761F0?e=OniMUs)**.

> [!NOTE]
> The APK does not include the game's media assets. Downloading and extracting this archive is required to play.

### 2. Extract to the Exact Path
Extract the downloaded archive (using **ZArchiver** or **RAR** on Android, or from a PC) into the root of your phone's internal storage, at this exact path:

```text
/sdcard/Midnight Club II/
```

*(In Android file managers this corresponds to `Internal Storage/Midnight Club II/`).*

Make sure the main files and folders are **directly inside** that folder (avoid nested folders like `Midnight Club II/Midnight Club II/`):

```text
/sdcard/Midnight Club II/
├── assets_p.dat
├── streams_pc.dat
├── mc2.exe
├── audio/
├── city/
├── texture_x/
├── userdata/
├── video/
└── mods/              ← optional, place your mods here (e.g. ProyectR)
```

### 3. First Launch
1. Open **PMC2Android**.
2. Tap **Select game folder** and pick the `Midnight Club II` folder in internal storage to grant access.
3. Once the integrity check shows all required files ready, tap **Play**.

### Save Files (`.sav`)
Game saves are stored in:
```text
/sdcard/Android/data/com.pmc2android.xgowther2102/files/Midnight Club II/userdata/
```
*(If you switch between a debug test build and a release APK signed with a different key, back up your `.sav` first because uninstalling deletes the private `Android/data` folder).*

---

## Version Notes & Changelog

* **`v0.9.2` (Current — Development Beta):**
  * **~2.7× faster loading:** eliminated 54 redundant stock `.dat` mounts (`19.95 s → 7.3–7.6 s` menu load on POCO F3) and removed freelist `madvise` churn (`minflt -80%`, lower RSS).
  * **Redesigned launcher & full `INFO`:** 5 zero-flicker tabs, 4 themes (*L.A. Midnight*, *Paris Noir*, *Tokyo Drift*, *Mono*), *Google Sans Flex*, `dmsynth.dll` menu BGM, 9-section `INFO`, zero emojis, and GitHub updater (*Info → Updates*).
  * **`Velocity` HUD, Widescreen Hor+ & PP4D-style metrics:** 14 custom MC2 icons, interactive layout editor, controller remapper, `16:9`/`Full`/`4:3` with Hor+ & 3D FOV (`85%–125%`), and `FPS/COMP/FULL` bar (`LEFT/CENTER/RIGHT`) with dynamic control avoidance.
  * **Quick Menu `CHT` (Cheats / Trainer):** built-in MC2 PC codes, granular campaign-safe unlocks, and external trainer (*Auto-repair*, *Super grip*, *Super accel*, *Forward boost*, *Instant stop*, *Car hop*, *Repair*, *Instant race win*, *No cops*, *Freeze timer/AI*).
  * **Extensive Verifier, `MODS` & Logs:** cached single-pass SAF scan + deep verifier (226 files, `mc2.exe`, `Dave`/ZIP, `cpvs`, `texture_x`, `.bik`, `.dls`/`.sgt`, `StatFs`, FDs), `is_mod` + `cache/mods_overlay.zip` mod engine, async `mc2_session.log` (deduped init), `CrashReporter` (`ApplicationExitInfo`), and `.zip` log export/share.
  * **Stability & compatibility:** `16 KB` page alignment (Android 15+), atomic cross-process `ProcessPrefs`, Big-Core affinity, and ADPF.
* **`v0.9.0`:**
  * **English & Spanish UI Support:** added language selector (`Automatic`, `Español`, `English`) in *Settings → Interface / Lang* plus a quick `🌐 EN → ES` header toggle with instant switching across launcher, settings, mods, credits, and in-game quick menu.
  * Neutralized Spanish UI wording and updated bilingual Credits dialog.
* **`v0.8.9`:**
  * Fixed automatic left/right steering pull when accelerating, boosting (nitro), or reversing on devices configured with `InputDevice: 0` (`mouse.map`).
  * Disabled touch mouse injection by default (with a `RATÓN: OFF/ON` toggle in the in-game quick menu `⚙`) to prevent stray steering/throttle touches near buttons.
* **`v0.8.x`:**
  * Native ARM64 integration of **mc2hook** with a dedicated *Settings* tab (OpenSpy, up to 1024 px reflections, 60 FPS burnout fix, manual reverse, extended traffic distance, time warp, and gravity).
  * New visual **Mods** manager with priority ordering, `.zip` import, and **Original Backup** / restore support.
* **`v0.4.x` – `v0.7.x`:**
  * Full D3D9 → OpenGL ES 3.0 renderer supporting palettized (`P8`) textures, `DXT1/3/5` compression, fog, night post-processing (Bloom/FXAA), and automatic GPU tier detection.
  * Low-latency AAudio stereo output, MP3 soundtrack streaming from `streams_pc.dat`, and `.bik` video decoding via FFmpeg.
  * Storage engine adapted to **Scoped Storage / SAF** on modern Android versions without root or restricted permissions.
* **`v0.2.0` – `v0.3.0` (Early Foundations):**
  * Transition from initial research to full PC binary recompilation (`11,226` functions on ARM64), first complete frontend boot, and initial live touch controls.

### In Progress / Known Limitations
* Still under **active development**: optional features like OpenSpy rely on active community servers, heavier graphics settings (high MSAA + supersampling) require mid-to-high-end GPUs, and in-race validation of the newest external trainer actions (`Instant Race Win`, boost/hop) and `cache/mods_overlay.zip` packs continues in the next release.

---

## Development & Source Code

If you want to build the project from source, inspect the recompiled runtime, or see how **Debug** / **Release** variants and branches are structured, check the technical guide in **[DEVELOPMENT.md](DEVELOPMENT.md)**.
