<div align="center">

# AuraHacks

### Unlock the Full Hardware Potential of Your **XREAL Aura + Android XR Puck**

*Modular, 100% reproducible, zero-proprietary-blob toolkit organized into **3 Functional Modules + 1 Horizontal Root Layer** — Input v2 (3DoF Laser + HV-LRA Haptics) · Wired 4K60/Ultrawide + SpaceFlinger v3.1 Curved Panels & Native Resize Handles + Zero-Software USB HID · Bypass Charging / 90 Hz / Multi-Video QoL*

[![CI](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml/badge.svg)](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml)
[![Docs](https://github.com/JeffOwOSun/aurahacks/actions/workflows/pages.yml/badge.svg)](https://jeffowosun.github.io/aurahacks/)
[![Releases](https://img.shields.io/github/v/release/JeffOwOSun/aurahacks?include_prereleases&label=Release&color=0284c7)](https://github.com/JeffOwOSun/aurahacks/releases)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Android XR](https://img.shields.io/badge/Platform-Android_XR_14_(axrpuck)-00bcd4.svg)](https://jeffowosun.github.io/aurahacks/)
[![Discussions](https://img.shields.io/github/discussions/JeffOwOSun/aurahacks?color=8b5cf6)](https://github.com/JeffOwOSun/aurahacks/discussions)

**[📖 Full Documentation Site](https://jeffowosun.github.io/aurahacks/)** · **[📦 Releases & Downloads](https://github.com/JeffOwOSun/aurahacks/releases)** · **[🖼️ Screenshots](#-live-ui--spatial-hud-screenshots)** · **[💬 Discussions](https://github.com/JeffOwOSun/aurahacks/discussions)** · **[🐛 Report a Bug](https://github.com/JeffOwOSun/aurahacks/issues/new/choose)**

</div>

---

## Modular Overview (3 Functional Modules + 1 Horizontal Root Layer)

AuraHacks is organized by **functional module** (matching the Android Settings-style two-pane navigation inside the app). Core input enhancements work immediately on a stock Puck without root and automatically unlock full hardware capabilities once you enable the standalone **Horizontal Root Layer (KernelSU)**.

| Module | Feature | Stock (No Root) | With KernelSU Root | How You Install It |
|---|---|:---:|:---:|---|
| **1. Input & Controls** | **3DoF Absolute Laser Pointer & Air Mouse** (200 Hz gravity-locked `GameRotationVector`, Walk-Sleep, Flip-to-Pause, 4-level stabilization) | ✅ 3DoF Laser + Air Mouse | ✅ + **3D Vulkan Beam & Optical FOV Leash** | [Userspace Bundle](https://github.com/JeffOwOSun/aurahacks/releases) (+ `spaceflinger_mods/`) |
| **1. Input & Controls** | **Input v2 Touchpad, Z-Force Crown & HV-LRA Haptics** (full-pad 2D inertia scroll, IQS9150 force-press right-click/recenter, roll-zoom crown, edge palm deadzone, spatial HUD) | ✅ Full Pad + Force Layer | ✅ + **PM8550B 233 Hz HV-LRA Haptics** | [Userspace Bundle](https://github.com/JeffOwOSun/aurahacks/releases) |
| **1. Input & Controls** | **Hand-Gesture Kill-Switch** (stops accidental gestures without falling back to head-gaze cursor) | ✅ Mouse-Lock | ✅ + **Strict 3D Double-Clap** + XR HUD Toast | Userspace Bundle + `spaceflinger_mods/` |
| **1. Input & Controls** | **XREAL 3-Mode Temple HUD** (`Brightness \| 5-Level Dimming 10–90% \| Volume`, bidirectional `+/-` synced 1:1 with SystemUI) | ✅ Full | ✅ + Boot Auto-Start | [Userspace Bundle](https://github.com/JeffOwOSun/aurahacks/releases) |
| **2. Wired Display & Spatial** | **Native DP-In 4K60 / 16:10 / Ultrawide / 90 Hz** (`2560×1600@60`, `3440×1440@90`, `4K60 + HiDPI`, `3840×1080@60`, `1920×1200@90`) | — | ✅ Zero host software | Local patcher (`dpin_ultrawide/`) |
| **2. Wired Display & Spatial** | **SpaceFlinger v3.1 Curved Panels & 4K Supersampling** (13 hooks: `0–150%` adaptive wrap, **native curved resize handles & `CurvedQuadCollider`**, zero 6DoF Z-stutter, `曲面与锐度` QS sheet) | — | ✅ Full | Local patcher (`spaceflinger_mods/`) |
| **2. Wired Display & Spatial** | **WiredMirror Native USB HID Control** (air-tap & Puck mouse/scroll directly over the DP-In USB-C cable + **pure-Puck zero-software optical auto-lock** onto the displayed monitor) | — | ✅ Zero host software | Userspace Bundle + `spaceflinger_mods/` |
| **3. Quality of Life & Misc** | **True Hardware Bypass Charging** (Qualcomm PMIC `charge_control_en` + 50–95% cap + 0.5A cool trickle) | — | ✅ Full + Boot Persist | Userspace Bundle (Root) |
| **3. Quality of Life & Misc** | **Global 60 / 72 / 90 Hz Refresh Rate Unlock** (`xr-hz` 1-tap switcher + boot 90 Hz lock) | — | ✅ Full | `kernel_build/` (`60_90_unlock`) |
| **3. Quality of Life & Misc** | **Simultaneous Multi-Video & Mixed Audio** (3-layer: System Multi Focus + Offload + Chrome bypass) | ⚠️ Layer 1 (System) | ✅ All 3 Layers (Chrome + XR) | Userspace Bundle (Root auto-upgrades) |
| **Horizontal Prerequisite** | **KernelSU v3.3.1 Root & Boot Auto-Start** (cross-cutting capability shared by all modules above) | — | Unlocks Root tier | Local Docker builder (`kernel_build/`) |

> **Zero Proprietary Blobs & 100% Reversible**: No stock vendor firmware, kernel images, or proprietary APKs are redistributed in this repo or in Releases. Every hardware patcher extracts and patches files locally from your own Puck, includes 1-command stock recovery, and is backed by hardware disassembly proofs.

---

## Live UI & Spatial HUD Screenshots

*Captured live on an **XREAL Aura Compute Puck (`axrpuck`)** running Android XR 14 + AuraHacks + SpaceFlinger:*

<p align="center">
  <img src="docs/assets/aurahacks-hud-overview.png" alt="AuraHacks Spatial Touchpad HUD and 3-Mode Temple HUD overlays" width="96%" />
</p>

| SpaceFlinger Quick Settings Curved & 4K Sheet | Bidirectional 5-Level Electrochromic Temple HUD |
|---|---|
| ![SpaceFlinger Curved Panel Sheet](docs/assets/curved-panel-sheet.png) | ![Bidirectional 5-Level Electrochromic 3-Mode Temple HUD](docs/assets/temple-3mode-hud.png) |

---

## Quick Start & Distribution (GitHub Releases)

### Step 0 — Install the Userspace Bundle (Works Without Root · Auto-Upgrades if Rooted)

> **Why a bundle instead of a standalone APK?** Installing `AuraHacks.apk` by itself cannot hook `/dev/input/*` or `/dev/uinput`. Each GitHub Release ships a complete **`aurahacks-userspace-<tag>.zip`** containing `AuraHacks.apk`, the compiled ARM64 `aura_inputd` daemon, `99_aurahacks.sh`, `stop_daemon.sh`, and a zero-SDK 1-command installer (`install_prebuilt.sh`).

**Option A — Prebuilt Release Bundle (Recommended · Only `adb` Required, Zero Android SDK/NDK):**
1. Download the latest `aurahacks-userspace-*.zip` from **[GitHub Releases](https://github.com/JeffOwOSun/aurahacks/releases)**.
2. Connect your XREAL Aura Puck with USB Debugging enabled (USB or Wireless ADB) and run:
   ```bash
   unzip aurahacks-userspace-*.zip
   cd aurahacks-userspace-*
   ./install_prebuilt.sh
   ```

**Option B — Build & Install from Source (Requires Android SDK + NDK):**
```bash
git clone https://github.com/JeffOwOSun/aurahacks.git
cd aurahacks
./build_and_install.sh
```

- **Auto-detects Root**: On a rooted Puck, both scripts automatically install `/data/adb/service.d/99_aurahacks.sh` for permanent boot auto-start, hardware bypass charging, PM8550B HV-LRA haptics, and full 3-layer multi-video audio.
- **Instant Safety Escape**: Run `./stop_daemon.sh` anytime to immediately release all `EVIOCGRAB` hooks and restore stock input.

---

## Architecture at a Glance

```mermaid
flowchart LR
    subgraph Host["Host Mac / PC (Zero Host Software Required)"]
        DP["USB-C DP Alt Mode<br/>4K60 / 3440×1440@90 / 2560×1600"]
        HID["Native OS USB HID Mouse/Pointer<br/>(Optical Auto-Lock + Relative + 5-Btn + Scroll)"]
        CLI["tools/aura-display<br/>(Optional macOS Mode Switcher CLI)"]
    end

    subgraph Puck["XREAL Aura Puck (Android XR 14 · axrpuck)"]
        LT["LT7911UXC Bridge<br/>4-Lane HBR2 + 6-Mode EDID + I2C-SPI Recovery"]
        CAM["Qualcomm CamX Camera 5<br/>KernelSU Bind-Mount 6-Mode sensormodule"]
        WM["Stock WiredMirrorGen3<br/>Curved 4K-Supersampled Panel + Audio"]
        SF["SpaceFlinger v3.1 (13 Hooks)<br/>Adaptive Curve · Curved Handles · 3D Beam · 4K SS · Strict Clap · WM Raycast"]
        DAEMON["aura_inputd (C · ARM64)<br/>uinput · evdev · HV-LRA · ConfigFS HID + Optical Lock · PMIC · 5-Lv Dim · xr-hz"]
        APP["AuraHacks App (Java)<br/>Settings Two-Pane UI · 200Hz Laser IMU · Spatial HUD · QS Curve Sheet"]
    end

    DP --> LT --> CAM --> WM
    SF -- "UDP :19838 (Curved Raycast & Clap)" --> DAEMON
    DAEMON -- "USB-C /dev/hidg0" --> HID
    APP <--> DAEMON
```

---

## Module 1 — Input & Controls

Everything in Module 1 works immediately after running `./install_prebuilt.sh` (or `./build_and_install.sh`), **no root required** (with optional Root upgrades for 3D Vulkan laser beam, optical FOV soft leash, HV-LRA kernel haptics, and strict 3D double-clap):

- **Input v2 3DoF Absolute Laser Pointer & Air Mouse**: Gravity-locked 200 Hz `GameRotationVector` absolute pointing (zero drift — return your wrist, cursor returns to origin), **Walk-Sleep** auto-lock when Puck hangs vertically (>55°) or in pocket, **Flip-to-Pause**, 4-level click stabilization, plus **SpaceFlinger v3.1 3D Vulkan Laser Beam** & **Optical FOV Soft Leash** (overshoot discards cleanly at lens edge and snaps back smoothly on return).
- **Input v2 Touchpad, Z-Axis Force Layer & PM8550B 233 Hz HV-LRA Haptics**: Full-pad 2D kinetic inertia scrolling, IQS9150 Z-axis force press (single firm press = right-click; double firm press = 1-frame recenter; **firm press + wrist roll = ratchet zoom crown** `Ctrl+Wheel`), handedness-aware edge palm deadzone, lower-FOV spatial pressure HUD, and direct kernel **233 Hz HV-LRA** linear motor ticks/clicks/thuds.
- **Hand-Gesture Kill-Switch**: Non-root **Mouse-Lock** keepalive stops Android XR from reverting to hand tracking after 5–8s (never degrades into head-gaze cursor). With **KernelSU Root + SpaceFlinger v3.1**, also unlocks **Strict 3D Two-Hand Double-Clap (v2.3)** with floating XR HUD Toast to mute/unmute hand rays, 3D glow, and palm icons from anywhere in space.
- **XREAL 3-Mode Temple Button HUD**: Short-press the small temple button to cycle `[ Brightness | 5-Level Dimming (10–90%) | Volume ]`, and step **bidirectionally** with `+/-` synced 1:1 with Android XR SystemUI Quick Settings (long-press keeps native Recenter).

See the full **[Input & Gesture Reference](https://jeffowosun.github.io/aurahacks/#module-input)**.

---

## Module 2 — Wired Display & Spatial Panel Enhancement (`Root`)

One giant, curved, razor-sharp, interactive wired monitor directly over USB-C — **zero software installed on your Mac, Windows PC, Steam Deck, or corporate laptop**. Requires the [Horizontal Root Layer](#-horizontal-prerequisite--root-bootloader-unlock--auto-start) first.

### 2A. Native Zero-Brick USB-C DP-In 4K60, 16:10, Ultrawide & `90 Hz` (`dpin_ultrawide/`)
Unlocks **4-lane HBR2 (`720 MHz`)** and **6-mode CamX (`maxRAWSizes=8`)** directly inside stock `WiredMirrorGen3` with native DP-In audio:
- `2560×1600 @ 60 Hz` (16:10 native Aura ratio, preferred) · `1920×1200 @ 90 / 60 Hz`
- `3440×1440 @ 90 / 60 Hz` (21:9 ultrawide) · `3840×1080 @ 60 Hz` (32:9 super-ultrawide)
- `3840×2160 @ 60 / 30 Hz` (4K + macOS `1920×1080` 2× Retina HiDPI) · `1920×1080 @ 90 / 60 Hz`

```bash
cd dpin_ultrawide
python3 build_dpin_ultrawide.py --pull --preset C --install   # Preset B/A also available for 2-lane
adb reboot

# Pair Wireless ADB, unplug Puck<->Host USB-C cable (keep glasses connected), then flash:
adb -s <wireless-serial> shell 'su -c "dpin-edid flash-uw"'
# Instant 1-command restore to 100% stock anytime:
adb -s <wireless-serial> shell 'su -c "dpin-edid restore-stock"'
```
Optional zero-install macOS CLI resolution switcher:
```bash
./tools/aura-display 16:10      # 2560x1600 @ 60Hz
./tools/aura-display 21:9-90    # 3440x1440 @ 90Hz
./tools/aura-display 4k-hidpi   # 1920x1080 2x Retina (4K backing)
./tools/aura-display 32:9       # 3840x1080 @ 60Hz super-ultrawide
```
> **Disassembly-Verified 100% Unbrickable**: Flashing runs over LT7911UXC's hardware I2C-to-SPI bridge (`FF=E0, EE=01`) with host-controlled power/reset GPIOs, never erases HDCP keys (`0x050000`), verifies CRC-8 + full `bcmp` readback, and recovers even from a blank flash. See [dpin_ultrawide/README.md](dpin_ultrawide/README.md).

### 2B. SpaceFlinger v3.1 — Adaptive Curved Panels, Native Curved Handles & 4K Supersampling (`spaceflinger_mods/`)
Zero-brick KernelSU bind-mount module (**13 ARM64 hooks** on `libspaceflinger_jni_vulkan.so`):
- **Panel-Anchored Adaptive Curvature (`0–150%`) + Native Curved Resize Handles (Hook 13)**: Drives Google's built-in `HighlightVisual::SetCurvatureRadiusMeters` so all 4 resize corner handles and `CurvedQuadCollider` curve seamlessly with the window (zero flat-handle occlusion) and zero 6DoF head Z-translation Vulkan rebuild stutter.
- **Android XR Quick Settings Tile (`曲面与锐度`)** for live global curvature, aspect filters (`21:9+ / 16:10+ / All`), per-window overrides (`Auto / Force Flat / Custom`), and **`2×–4K` supersampling** (up to `4096×4096`).

```bash
cd spaceflinger_mods
python3 build_spaceflinger_mods.py --pull --install
adb reboot
```
See [spaceflinger_mods/README.md](spaceflinger_mods/README.md).

### 2C. WiredMirror Native USB HID Desktop Control (Zero-Software Optical Auto-Lock)
Reuse the **same DP-In USB-C cable** to expose a native USB HID Absolute Pointer + Relative Mouse (`hid.usb0`). Air-tap pinch/drag and Puck clicks/scroll directly inside the curved `WiredMirrorGen3` window control your Mac/PC with **zero host software**:
- **Pure-Puck Automatic Optical Screen Lock**: Automatically runs a ~0.8 s 3-frame video-immune optical scan directly on the Puck to map `0..1` strictly onto **the exact display shown in `WiredMirrorGen3`**—even across extended multi-monitor setups or locked-down corporate laptops.
- Toggle ON in **AuraHacks → 有线大屏增强 → 有线投屏直控电脑** (click **Allow** once on Apple Silicon Macs; tap **自动锁定当前屏** anytime after rearranging displays).

---

## Module 3 — Quality of Life & Misc

- **True Hardware Bypass Charging (`Root`)**: Qualcomm PMIC `charge_control_en` + configurable `50–95%` cap + `0.5A` cool trickle eliminates fast-charge heat while plugged in; USB-C powers the Puck directly and persists across reboots via `99_aurahacks.sh`.
- **Global `60 / 72 / 90 Hz` Refresh Rate Unlock (`Root`)**: Powered by the KernelSU `60_90_unlock` module (`xr-hz`), switchable live inside **AuraHacks → 系统杂项与优化 → 全局刷新率** and locked to `90 Hz` on boot.
- **3-Layer Simultaneous Multi-Video & Mixed Audio (`No Root` Layer 1 / `Root` All 3 Layers)**: Combines Android System `Multi Audio Focus` + Qualcomm multi-stream offload + Chrome `AudioFocusEnforcement` bypass so 2+ Chrome windows + YouTube XR + WiredMirror play simultaneously with mixed audio.

---

## Horizontal Prerequisite — Root, Bootloader Unlock & Auto-Start

Root (`KernelSU v3.3.1`) is a standalone platform layer rather than a feature of any single module. Targets stock fingerprint `androidxr/axros/axrpuck:14/UXP4.261012.001.O5/16646113:user/release-keys` (slot `_b`). Requires Docker and `adb` / `fastboot`:

```bash
cd kernel_build
./build_ksu_boot.sh
```

Follow the complete step-by-step **[Root, Bootloader Unlock & Recovery Guide](https://jeffowosun.github.io/aurahacks/#root-guide)** (includes the headless blind factory-reset key combo, `fastboot --set-active=b`, KernelSU Manager setup, `60_90_unlock.zip`, and 1-command stock `boot_b` recovery).

---

## Project Layout

| Directory / File | Module | Purpose & Docs |
|---|---|---|
| [`app/`](app/) + [`daemon/`](daemon/) | Module 1 / 2C / 3 | `AuraHacks` Android Settings-style XR app + native ARM64 `aura_inputd` (uinput, HV-LRA, ConfigFS HID + optical lock, PMIC, dimming) ([Docs](https://jeffowosun.github.io/aurahacks/#module-input)) |
| [`install_prebuilt.sh`](install_prebuilt.sh) · [`build_and_install.sh`](build_and_install.sh) | Distribution | Zero-SDK release bundle installer & source build/deploy script |
| [`99_aurahacks.sh`](99_aurahacks.sh) · [`stop_daemon.sh`](stop_daemon.sh) | Horizontal / Safety | KernelSU permanent boot auto-start & instant input hook safety escape |
| [`dpin_ultrawide/`](dpin_ultrawide/) | Module 2A | Zero-brick LT7911UXC 4-lane HBR2 EDID + 6-mode CamX `sensormodule` & CHI patcher ([Deep-Dive](dpin_ultrawide/README.md)) |
| [`spaceflinger_mods/`](spaceflinger_mods/) | Module 2B / 2C / 1 | Zero-brick SpaceFlinger v3.1 (13 hooks): adaptive curved panels + native curved handles, 3D laser beam, 4K supersampling, strict double-clap & WiredMirror raycast ([Guide](spaceflinger_mods/README.md)) |
| [`tools/aura-display`](tools/aura-display) | Module 2A | Optional zero-dependency macOS CLI for instant DP-In mode switching |
| [`kernel_build/`](kernel_build/) | Horizontal Root | Automated Docker ARM64 KernelSU v3.3.1 + `60_90_unlock` boot image builder ([Root Guide](https://jeffowosun.github.io/aurahacks/#root-guide)) |
| [`docs/`](docs/) | Documentation | Static GitHub Pages documentation site ([Live Site](https://jeffowosun.github.io/aurahacks/)) |

---

## Community, Feedback & Contributing

- **Questions, tips & show-and-tell**: Start a thread in **[GitHub Discussions](https://github.com/JeffOwOSun/aurahacks/discussions)**
- **Bugs & hardware issues**: Open a structured **[Bug Report](https://github.com/JeffOwOSun/aurahacks/issues/new?template=bug_report.yml)**
- **Feature ideas & new resolutions**: Submit a **[Feature Request](https://github.com/JeffOwOSun/aurahacks/issues/new?template=feature_request.yml)**
- **Want to contribute code or docs?** Read **[CONTRIBUTING.md](CONTRIBUTING.md)** and **[SECURITY.md](SECURITY.md)** first.

---

## Credits & License

- KernelSU v3.3.1 build recipe & `60_90_unlock` module: **[shinyquagsire23/xreal-aura-kernel-patches](https://github.com/shinyquagsire23/xreal-aura-kernel-patches)**
- Flip-to-Pause state machine (`FlipGesture.java`) & 4-level radial click stabilization adapted from **[hamlet2k/AuraPointer](https://github.com/hamlet2k/AuraPointer)** (Apache License 2.0)
- KernelSU: **[tiann/KernelSU](https://github.com/tiann/KernelSU)**

Released under the **[Apache License 2.0](LICENSE)**. Hardware modifications are provided as-is; always verify your firmware fingerprint and active slot before flashing.
