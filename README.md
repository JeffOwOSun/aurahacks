<div align="center">

# AuraHacks v4.0

### Unlock the Full Potential of Your **XREAL Aura + Android XR Puck**

*Zero-proprietary-blob, self-healing, PC-free toolkit for **XREAL Aura (`axrpuck`)** — **90 Hz Auto-Enforced Refresh Rate** · **Wired 4K60 / 16:10 / Ultrawide DP-In** · **SpaceFlinger v4.0 Curved 4K Panels, Near-Field 2-Finger Poke & Top-Pill Drag** · **3DoF Waist Laser, Larger Swype Keyboard, Minimal 3-Ring HUD, Zero-Software Mac/PC Mouse Control & OTA Survival***

[![CI](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml/badge.svg)](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml)
[![Docs](https://github.com/JeffOwOSun/aurahacks/actions/workflows/pages.yml/badge.svg)](https://jeffowosun.github.io/aurahacks/)
[![Releases](https://img.shields.io/github/v/release/JeffOwOSun/aurahacks?include_prereleases&label=Release&color=0284c7)](https://github.com/JeffOwOSun/aurahacks/releases)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Android XR](https://img.shields.io/badge/Platform-Android_XR_14_(axrpuck)-00bcd4.svg)](https://jeffowosun.github.io/aurahacks/)
[![Languages](https://img.shields.io/badge/UI-English_%7C_%E7%AE%80%E4%BD%93%E4%B8%AD%E6%96%87-34d399.svg)](https://jeffowosun.github.io/aurahacks/)

**[🧭 Beginner Step-by-Step Guide (Start Here!)](docs/GETTING_STARTED.md)** · **[📖 Full Documentation Site](https://jeffowosun.github.io/aurahacks/)** · **[📦 Downloads (Releases)](https://github.com/JeffOwOSun/aurahacks/releases)** · **[🖼️ Screenshots](#screenshots--live-xr-ui)** · **[🆘 Emergency Undo](#emergency-undo-you-cannot-permanently-brick-this)**

</div>

---

## Start Here — Pick Your Setup Path

New to Android XR, Terminal, ADB, or rooting? **Read the [Hold-My-Hand Beginner Setup Guide (`docs/GETTING_STARTED.md`)](docs/GETTING_STARTED.md)** — it walks you through every single button press, cable, macOS/Windows popup, and command in plain English with zero assumptions.

| Your Situation | What to Download (under **Assets** on Releases) | Computer Needed? | Time | What You Unlock |
|---|---|---|---|---|
| **Path 1 — Just Try It (No Root · Zero Wipe)** | **`aurahacks-userspace-v4.0.0.zip`** | Yes, once (`adb` only) | ~2 min | Air Mouse / Pointer, Improved Touchpad & Force-Press Right-Click, 3-Ring Minimal Temple HUD (5-level dimming), Hand-Gesture Mute |
| **Path 2 — Full Power (Already Have KernelSU Root)** | **`AuraHacks-Suite-v4.zip`** | **No! Flash right on the glasses** | ~1 min | **Everything**: 90 Hz Auto-Enforced, 4K60 / 16:10 / Ultrawide Wired Display, Curved 4K Panels, Larger Swype Keyboard, Near-Field 2-Finger Poke, Top-Pill Drag, Mac/PC Mouse Control, Bypass Charging, Multi-Video Audio, PC-Free OTA Survival |
| **Path 3 — Want Full Power, Never Rooted Before** | Follow **[Beginner Guide · Part 5 (One-Time Root)](docs/GETTING_STARTED.md#part-5--path-3-first-time-root--pc-free-v4-suite)** | Yes, once (Docker + `adb`/`fastboot`) | ~15 min | Unlocks KernelSU Root once (one-time factory reset), then flashes `AuraHacks-Suite-v4.zip` — after that, updates & official OTAs work **with zero PC** |

> **Important Download Rule (Don't Grab the Wrong File!)**:
> On the [GitHub Releases](https://github.com/JeffOwOSun/aurahacks/releases) page, scroll down and click **Assets** to expand the file list:
> - **Path 1 (No Root)**: Download ONLY **`aurahacks-userspace-v4.0.0.zip`** *(never `Source code (zip)` and never `AuraHacks-Suite-v4.zip`)*.
> - **Path 2 / Path 3 (Rooted)**: Download **`AuraHacks-Suite-v4.zip`** *(all-in-one, recommended for 99% of rooted users — never flash `aurahacks-userspace-v4.0.0.zip` inside KernelSU Manager)*.
> - Want only **one** single rooted feature instead of the full suite? Pick one of the 4 standalone zero-blob ZIPs under Assets: `aura-refresh-rate-v4.zip`, `aura-dpin-ultrawide-v4.zip`, `aura-curved-panels-v4.zip`, or `aura-spatial-mouse-v4.zip`.

---

## Before You Start — 3 Things Every New User Should Know

1. **The USB-C cable in the XREAL Aura box is charge-only!**
   It cannot carry Mac/PC video. For wired 4K60 / ultrawide display (and reliable USB data), use a **USB-C video cable (DP Alt Mode / USB 3.2 Gen2 / USB4 / Thunderbolt 4, 100W/240W 5A)** — e.g., Apple Thunderbolt 4 Pro 1m, Anker Prime TB4 1m, or Hagibis USB4 240W braided 1m.
2. **Know the two USB-C ports on your Compute Puck**:
   - **Glasses Port**: Keep your XREAL Aura glasses plugged in here.
   - **Host / Charging Port**: Plug your Mac/PC (or charger) into this port.
3. **Zero Proprietary Blobs & 100% Reversible**:
   AuraHacks never ships copyrighted vendor firmware or Google system files. On-device `aurahacks-patcher` patches your Puck's own stock files safely via KernelSU bind-mount (never modifying `/system` or `/system_ext` partitions) and automatically falls back to stock if a future system update changes an internal offset.

---

## Quick Start Commands

### Path 1 — No-Root 2-Minute Install (Only `adb` Needed)

1. Turn on **Developer options → USB debugging** on your glasses ([exact taps here](docs/GETTING_STARTED.md#part-2--turn-on-developer-options--usb-debugging-on-your-glasses)).
2. Install `adb` if you don't have it yet ([2-click Mac/Windows/Linux guide](docs/GETTING_STARTED.md#part-3--install-adb-on-your-computer-mac--windows--linux)).
3. Download **`aurahacks-userspace-v4.0.0.zip`** from **[GitHub Releases](https://github.com/JeffOwOSun/aurahacks/releases)** (under **Assets**).
4. Plug your Puck's **Host / Charging Port** into your computer with a data USB-C cable (put on the glasses and tap **Allow** on the *"Allow USB debugging?"* popup if shown), then paste this single line in **Terminal** (Mac/Linux) or **Git Bash** (Windows — do not use PowerShell):
   ```bash
   cd ~/Downloads && ([ -d aurahacks-userspace-* ] || unzip -o aurahacks-userspace-*.zip) && cd aurahacks-userspace-* && bash install_prebuilt.sh
   ```
   *(Handles both Safari auto-unzip and Chrome `.zip` automatically, and auto-detects `~/Downloads/platform-tools/adb`! When it prints `Done!`, you can safely unplug the USB-C cable.)*

### Path 2 — Rooted PC-Free Install (Recommended Full v4.0 Suite)

1. On your glasses (in Chrome), visit **[GitHub Releases](https://github.com/JeffOwOSun/aurahacks/releases)**, expand **Assets**, and download **`AuraHacks-Suite-v4.zip`**.
2. Open **KernelSU Manager** → **Modules** tab → **Install** → select `AuraHacks-Suite-v4.zip`.
3. Tap **Reboot**.
4. Put the glasses back on and open the **AuraHacks** app! Everything (90 Hz, SpaceFlinger 20 hooks, `aura_inputd`, 3-Ring HUD, permissions, and Quick Settings tiles) configures itself automatically on boot.
5. *(Optional, for 4K60 / Ultrawide Mac/PC wired display)*: **Unplug** the Mac↔Puck USB-C cable (keep glasses connected), open **AuraHacks → Wired display** (`有线显示`), tap **Enhanced EDID (Recommended)** (`增强 EDID（推荐）`) → **Switch now** (`确认切换`) *(or over Wireless ADB: `adb -s <wireless-ip:port> shell 'su -c "dpin-edid flash-uw"'`)*, wait **~5–10 seconds**, then plug your video USB-C cable back in!

### Developer Build from Source (Requires Android SDK + NDK)

```bash
git clone https://github.com/JeffOwOSun/aurahacks.git
cd aurahacks
./build_and_install.sh         # Build & deploy userspace APK + ARM64 aura_inputd
./suite/build_suite.sh         # Build AuraHacks-Suite-v4.zip + all 4 standalone v4 module ZIPs
```

---

## What AuraHacks v4.0 Unlocks (4 Modular Pillars)

| Pillar | Standalone Module | No Root (Path 1) | With KernelSU Root (Path 2/3) | Highlights |
|---|---|:---:|:---:|---|
| **1. Refresh Rate** | `aura-refresh-rate-v4.zip` | — | ✅ Full | **Global 60 / 72 / 90 Hz unlock** + **3s Hardware Drift Watchdog** (automatically restores 90 Hz if unlock/SystemUI drops back to 72 Hz) + honest live hardware Hz readout in UI |
| **2. Wired Display (DP-In)** | `aura-dpin-ultrawide-v4.zip` | — | ✅ Zero host app | **4-Lane HBR2** native USB-C monitor: `2560×1600@60` (16:10 native), `3440×1440@90/60` (21:9), `3840×2160@60` (4K + 2× Retina HiDPI), `3840×1080@60` (32:9), `1920×1200@90`. Physically unbrickable I2C-to-SPI recovery + optional macOS `./tools/aura-display` CLI |
| **3. Curved Panels, 4K & Near-Field Spatial UX** | `aura-curved-panels-v4.zip` | — | ✅ Full (11 hooks) | **Adaptive 0–150% curved panels** with curved resize handles & zero 6DoF Z-stutter · **2×–4K panel supersampling** (razor-sharp text) · **Top Collapsed Pill Direct Drag** (grab the top pill to move windows!) · **Near-Field 0.32 m arm's-reach unlock & 2-Finger Direct Poke** · Per-window curvature overrides & draggable Quick Settings sheet |
| **4. Spatial Pointer, Keyboard, HUD v1.5 & Desktop Control** | `aura-spatial-mouse-v4.zip` | ✅ Core | ✅ Full (+9 hooks) | **3DoF Waist-Origin Laser Pointer** (software pointer on No-Root; native AXRIF 3D beam + optical FOV auto-calibration on Root) + Auto-Sleep · **Wrist-twist window drag distance** · **90 Hz direct touch-swipe scrolling** · **1.35× Larger/Higher Virtual Keyboard + Gboard Swype** (Root) · **26-Joint 6DoF Double-Clap hand mute** with Clap-1 haptic tick (Root) · **Thumb-Tucked Direct-Poke Laser Auto-Off** (Root) · **WiredMirror USB HID Mac/PC control** with automatic Android cursor hide (Root) · **Minimal 3-Ring Circular Temple HUD (v1.5)** · **English & 简体中文 UI** · **Hardware Bypass Charging** & **Multi-Video Audio** (Root) · **PC-Free OTA Root Guard** |

---

## Screenshots & Live XR UI

*Android XR Native Settings UI (Material 3 Spatial, English & 简体中文) and live overlays captured on **XREAL Aura (`axrpuck`)**:*

| Quick Toggles & Live Status (EN) | Curved Screen & 4K Sharpness (简体中文) |
|---|---|
| ![AuraHacks Quick Toggles](docs/assets/ui-quick-toggles.jpg) | ![Curved Panels and 4K Sharpness](docs/assets/ui-curved-zh.jpg) |

| Spatial Pointer, Larger Keyboard & 2-Finger Poke | System, Language Switcher & OTA Root Guard |
|---|---|
| ![Pointer, VKB and Direct Poke](docs/assets/ui-pointer-vkb.jpg) | ![System Modules and OTA Guard](docs/assets/ui-system-ota.jpg) |

| Live Spatial Touchpad & Temple HUD | Floating Curved Panel Sheet (Draggable) |
|---|---|
| ![Spatial Touchpad and Temple HUD](docs/assets/aurahacks-hud-overview.png) | ![Curved Panel Sheet](docs/assets/curved-panel-sheet.png) |

---

## Emergency Undo (You Cannot Permanently Brick This)

Keep these escape hatches handy — every single change is 100% reversible:

- **On Path 1 (No-Root) and want everything back to 100% stock right now?**
  Simply **reboot the Puck** — zero computer needed! Android automatically stops the No-Root background service on reboot. (To uninstall the app too, remove **AuraHacks** in Settings → Apps.)
- **Input / Touchpad / Air Mouse feels weird right now (No Reboot)?**
  Turn off **3DoF laser pointer** (`3DoF 激光指针`) or **Pointer & touch → Touchpad advanced → Custom touchpad gestures** (`自定义触控手势`) inside the AuraHacks app, OR run `bash stop_daemon.sh` from your downloaded `aurahacks-userspace-*` folder (or `adb shell pkill -x aura_inputd`).
- **Hands stuck muted after double-clapping?**
  Clap flat palms twice briskly (`~0.3–0.8 s` apart; feel a light vibration tick on Clap 1), OR toggle **Hand Gestures** in Quick Settings / AuraHacks app, OR *(Root only)* run `adb shell 'su -c "xr-panel hand on"'`.
- **Want to turn off Curved Panels / SpaceFlinger hooks *(Root only)*?**
  Run `adb shell 'su -c "xr-panel restore-stock && reboot"'` — or disable `AuraHacks-Suite` in **KernelSU Manager** and reboot.
- **Want to revert Wired Display (4K/Ultrawide) back to 100% stock EDID *(Root only)*?**
  Unplug the Mac↔Puck USB-C cable and tap **Standard EDID** (`原生 EDID`) in **AuraHacks → Wired display**, OR run over Wireless ADB:
  ```bash
  adb -s <wireless-ip:port> shell 'su -c "dpin-edid restore-stock && reboot"'
  ```
- **Bootloop after a bad module *(Root only)*?**
  KernelSU has built-in **Safe Mode** (press **Volume Down** repeatedly during boot to disable all modules automatically), and stock `boot_b.img` can always be flashed back in fastboot (see [Emergency Recovery Guide](docs/GETTING_STARTED.md#part-8--troubleshooting-uninstall--emergency-rescue)).

---

## Plain-English Glossary

- **Puck (`axrpuck`)**: The pocket-sized Android XR compute puck that plugs into your XREAL Aura glasses.
- **ADB (`Android Debug Bridge`)**: Google's free command-line tool that lets your Mac/PC talk to the Puck over USB or Wi-Fi.
- **KernelSU**: A modern, open-source root manager for Android that loads mods ("modules") cleanly in memory without permanently modifying your system partition.
- **WiredMirror (`WiredMirrorGen3`)**: The built-in XREAL app that shows your Mac/PC screen inside the glasses when plugged in via a USB-C video cable.
- **EDID**: The tiny list of resolutions (like 4K60 or 3440×1440) that the Puck tells your Mac/PC it supports over USB-C DisplayPort-In (`DP-In`).
- **HDCP**: Copy-protection keys stored inside the Puck's display chip so Netflix/Apple TV still play over wired display — AuraHacks never touches them.
- **SpaceFlinger**: Android XR's 3D window compositor (handles curving windows, rendering the laser beam, hand tracking, and 2-finger poking).
- **OTA**: An official Over-The-Air Android XR system software update from XREAL/Google. AuraHacks v4.0's **System update Root guard** lets you keep root and auto-repatch after an OTA without needing a PC.

---

## Architecture & Project Layout

```mermaid
flowchart LR
    subgraph Host["Host Mac / PC (Zero Host Software Required)"]
        DP["USB-C Video Cable (DP Alt Mode)<br/>4K60 · 3440×1440@90 · 2560×1600@60"]
        HID["Native OS USB Mouse/Pointer<br/>(Optical Auto-Lock + 5-Btn + Scroll)"]
        CLI["tools/aura-display<br/>(Optional macOS Mode Switcher)"]
    end

    subgraph Puck["XREAL Aura Puck (Android XR 14 · axrpuck)"]
        PATCHER["aurahacks-patcher (ARM64 C)<br/>Self-Healing On-Device ELF/EDID/Hz/OTA"]
        LT["LT7911UXC Bridge + CamX<br/>4-Lane HBR2 · 6-Mode EDID"]
        SF["SpaceFlinger v4.0 PIC (20 Hooks)<br/>Curved 4K · VKB/Swype · Near Poke · Thumb-Tuck · Cursor Hide · 3D Laser · Clap"]
        DAEMON["aura_inputd (ARM64 C)<br/>uinput · 90Hz Watchdog · HV-LRA · ConfigFS HID · PMIC · 5-Lv Dim"]
        APP["AuraHacks App (Android XR Native UI v1.5)<br/>EN/中文 · 3-Ring HUD v1.5 · 200Hz Laser IMU · OTA Guard"]
    end

    DP --> LT --> SF
    PATCHER -. "Auto-patches on boot/OTA" .-> SF
    PATCHER -. "Auto-patches on boot/OTA" .-> LT
    SF -- "UDP :19838/:19840" --> DAEMON
    DAEMON -- "USB-C /dev/hidg0" --> HID
    APP <--> DAEMON
```

| Directory / File | Purpose |
|---|---|
| [`docs/GETTING_STARTED.md`](docs/GETTING_STARTED.md) | **Beginner Hold-My-Hand Step-by-Step Setup, Gesture Cheat Sheet, Uninstall & Troubleshooting** |
| [`docs/`](docs/) | Static GitHub Pages documentation site ([jeffowosun.github.io/aurahacks](https://jeffowosun.github.io/aurahacks/)) |
| [`app/`](app/) + [`daemon/`](daemon/) | `AuraHacks` Android XR Native UI v1.5 app (EN/中文) + ARM64 `aura_inputd` daemon (90 Hz watchdog, HV-LRA, USB HID, bypass charging) |
| [`patcher/`](patcher/) | Pure-C ARM64 on-device `aurahacks-patcher` (SpaceFlinger PIC ELF relocator, DP-In/CamX patcher, 90 Hz patcher, AVB-safe OTA Root Guard) ([README](patcher/README.md)) |
| [`suite/`](suite/) | Zero-blob KernelSU module packager (`./suite/build_suite.sh` → `AuraHacks-Suite-v4.zip` + 4 standalone ZIPs) |
| [`spaceflinger_mods/`](spaceflinger_mods/) | SpaceFlinger v4.0 Position-Independent Code (20 hooks, 58 trampolines, 48 KB cave) ([Deep-Dive](spaceflinger_mods/README.md)) |
| [`dpin_ultrawide/`](dpin_ultrawide/) | Zero-brick LT7911UXC 4-lane HBR2 EDID + 6-mode CamX patcher ([Deep-Dive](dpin_ultrawide/README.md)) |
| [`kernel_build/`](kernel_build/) | Reproducible Docker ARM64 KernelSU v3.3.1 boot image builder |
| [`tools/`](tools/) | `aura-display` (optional macOS resolution switcher), `ota-inspect` (OTA diff checker), `ci-train` (multi-agent HIL workflow) |
| [`tests/`](tests/) | Hardware-in-the-Loop (`tests/hil/`) & Android 34 XR VM visual validator (`tests/vm/`) |
| [`install_prebuilt.sh`](install_prebuilt.sh) · [`build_and_install.sh`](build_and_install.sh) · [`stop_daemon.sh`](stop_daemon.sh) | Prebuilt bundle installer, source builder, and instant input-hook panic button |
| [`CHANGELOG.md`](CHANGELOG.md) | Release history & v4.0.0 feature summary |

---

## Community, Feedback & Contributing

- **Questions & tips**: [GitHub Discussions](https://github.com/JeffOwOSun/aurahacks/discussions)
- **Found a bug?** Open a [Bug Report](https://github.com/JeffOwOSun/aurahacks/issues/new?template=bug_report.yml)
- **Feature ideas**: Open a [Feature Request](https://github.com/JeffOwOSun/aurahacks/issues/new?template=feature_request.yml)
- **Want to contribute?** Read [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md)

---

## Credits & License

- KernelSU v3.3.1 build recipe & original `60_90_unlock` concept: **[shinyquagsire23/xreal-aura-kernel-patches](https://github.com/shinyquagsire23/xreal-aura-kernel-patches)**
- Flip-to-Pause state machine & radial click stabilization adapted from **[hamlet2k/AuraPointer](https://github.com/hamlet2k/AuraPointer)** (Apache License 2.0)
- KernelSU: **[tiann/KernelSU](https://github.com/tiann/KernelSU)**

Released under the **[Apache License 2.0](LICENSE)**. Hardware modifications are provided as-is; always follow the recovery steps before flashing.
