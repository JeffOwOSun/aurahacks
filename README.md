<div align="center">

# AuraHacks

### Unlock the Full Hardware Potential of Your **XREAL Aura + Android XR Puck**

*Native Zero-Brick USB-C DP-In 4K60 / 16:10 / Ultrawide (`2560×1600@60` · `3440×1440@90/60` · `3840×2160@60 + HiDPI` · `1920×1200@90` · `3840×1080@60`) · SpaceFlinger v2.2 Adaptive Curved Panels, 4K Supersampling & Double-Clap Hand Mute · WiredMirror Air-Tap Native USB HID Desktop Control · 5-Level Bidirectional Electrochromic HUD · 3-Layer Multi-Video Audio · PMIC Bypass Charging · 90 Hz Unlock*

[![CI](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml/badge.svg)](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml)
[![Docs](https://github.com/JeffOwOSun/aurahacks/actions/workflows/pages.yml/badge.svg)](https://jeffowosun.github.io/aurahacks/)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Android XR](https://img.shields.io/badge/Platform-Android_XR_14_(axrpuck)-00bcd4.svg)](https://jeffowosun.github.io/aurahacks/)
[![Discussions](https://img.shields.io/github/discussions/JeffOwOSun/aurahacks?color=8b5cf6)](https://github.com/JeffOwOSun/aurahacks/discussions)

**[📖 Full Documentation Site](https://jeffowosun.github.io/aurahacks/)** · **[🖼️ Live UI Screenshots](#-live-ui--spatial-hud-screenshots)** · **[🚀 Quick Start](#-choose-your-path)** · **[💬 Discussions](https://github.com/JeffOwOSun/aurahacks/discussions)** · **[🐛 Report a Bug](https://github.com/JeffOwOSun/aurahacks/issues/new/choose)**

</div>

---

## Live UI & Spatial HUD Screenshots

*Captured live on an **XREAL Aura Compute Puck (`axrpuck`)** running Android XR 14 + AuraHacks + SpaceFlinger v2.2:*

<p align="center">
  <img src="docs/assets/aurahacks-hud-overview.png" alt="AuraHacks Control Center with live 3-Mode Temple HUD and Spatial Touchpad HUD" width="96%" />
</p>

| SpaceFlinger Quick Settings Curved & 4K Sheet | Multi-Video, WiredMirror USB HID, Bypass & 90 Hz |
|---|---|
| ![SpaceFlinger Curved Panel Sheet](docs/assets/curved-panel-sheet.png) | ![AuraHacks Root Hardware Controls](docs/assets/aurahacks-root-controls.png) |

<p align="center">
  <img src="docs/assets/temple-3mode-hud.png" alt="Bidirectional 5-Level Electrochromic 3-Mode Temple HUD" width="460" /><br/>
  <sub><em>XREAL 3-Mode Temple HUD — bidirectional 5-level electrochromic dimming (10% ↔ 30% ↔ 50% ↔ 70% ↔ 90%) synced 1:1 with SystemUI Quick Settings.</em></sub>
</p>

---

## Why AuraHacks?

The XREAL Aura hardware is genuinely impressive—4-lane MIPI CSI-2 DP-In silicon, 90 Hz capable micro-OLED displays, a 200 Hz onboard Puck IMU, built-in USB HID gadget kernel support, and Qualcomm PMIC charge control—yet stock Android XR locks most of it behind frustrating software limits. **AuraHacks** unlocks what your hardware can already do, cleanly and reversibly:

| Stock XREAL Aura Pain Point | With AuraHacks | Root Required? |
|---|---|---|
| Wired USB-C DP-In stuck at **`1920×1080 @ 60/72 Hz`** (2-lane DP) | **Preset C v2.0.1 (4-Lane HBR2 + 6-Mode CamX)**: Native **`2560×1600@60`** & **`1920×1200@90/60`** (16:10), **`3440×1440@90/60`** (21:9), **`3840×2160@60/30`** (4K + macOS HiDPI), **`3840×1080@60`** (32:9), and **`1080p@90/60`** directly in stock `WiredMirrorGen3` — **zero host software** (+ optional [`tools/aura-display`](tools/aura-display) CLI) | Root (KernelSU) |
| Home Space 2D windows look blurry up close & flat only | **SpaceFlinger v3.1 (`xr-panel`)**: `2×–4K` offscreen supersampling (up to `4096×4096`) + **Panel-Anchored Adaptive Curved Panels (`0–150%`)** with zero 6DoF Z-translation stutter, **native curved resize handles & `CurvedQuadCollider`** (zero occlusion), 3DoF absolute laser beam, per-window overrides, Android XR Quick Settings tile (`曲面与锐度`), and exact curved raycast hit-testing | Root (KernelSU) |
| Can't click your Mac/PC inside `WiredMirrorGen3` via air-tap or Puck | **WiredMirror Native USB HID Control**: Air-tap pinch/drag and Puck clicks/scroll on the curved mirroring panel drive your Mac/Windows/Linux cursor directly over the same DP-In USB-C cable — **zero host software**, with **pure-Puck automatic optical screen lock** onto the exact displayed monitor even in extended multi-monitor setups | Root (KernelSU) |
| Battery heats up / fast-charges continuously when plugged in | **True Hardware Bypass Charging** via Qualcomm PMIC (`charge_control_en` + 50–95% cap + 0.5A cool trickle): halts battery charging while USB-C powers the Puck directly | Root (KernelSU) |
| Locked to 72 Hz display refresh | Reproducible Docker ARM64 **KernelSU v3.3.1 + 60/72/90 Hz** unlock (`xr-hz` 1-tap switcher in app) | Root (KernelSU) |
| Hand gestures randomly hijack video playback | **3D Two-Hand Double-Clap Mute/Unmute** (SpaceFlinger v2.2, hides 3D glow & palm icon cleanly) + **Non-Root Hand-Gesture Kill-Switch** (Mouse-Lock, never breaks into head-gaze cursor) | Both (No Root & Root) |
| Touchpad palm accidents & two-handed gymnastics | **Edge Palm-Rejection Deadzone**, buttonless one-handed gestures, 62.5 Hz kinetic inertia scrollbars, live lower-FOV finger HUD | Works **without root** |
| No laser-pointer Air Mouse on the Puck | **200 Hz Roll-Invariant 3DoF Air Mouse** + **Flip-to-Pause** + **4-level click stabilization** + single-handed shake/button recenter | Works **without root** |
| Temple `+/-` only controls volume & dimming only steps one way | **XREAL Native 3-Mode Temple HUD**: small key cycles `[ Brightness \| 5-Level Dimming (10–90%) \| Volume ]`, `+/-` smoothly steps **both directions** synced 1:1 with SystemUI Quick Settings | Works **without root** |
| Only one video plays at a time (even across Chrome windows) | **3-Layer Simultaneous Multi-Video + Mixed Audio**: System `Multi Audio Focus` + Qualcomm multi-stream offload + Chrome `AudioFocusEnforcement` bypass (live-verified 3 concurrent streams) | Partial No Root / Full Root |
| Locked-down corporate Mac needs 2–3 floating monitors | **`AuraDesk`**: 100% pure Swift source compiled locally with Apple `swiftc` (zero 3rd-party binaries/sudo/kexts), 60 fps VideoToolbox H.264 over USB | Works **without root** |

> **Zero Proprietary Blobs & 100% Reversible**: No vendor firmware, kernel binaries, or proprietary APKs are redistributed here. Every patcher extracts and patches files from your own device locally, includes 1-command stock recovery, and is backed by hardware disassembly proofs.

---

## Architecture at a Glance

```mermaid
flowchart LR
    subgraph Host["Host Mac / PC (Zero Software Needed for DP-In & USB HID)"]
        DP["USB-C DP Alt Mode<br/>4K60 / 3440×1440@90 / 2560×1600"]
        HID["Native OS USB HID Mouse/Pointer<br/>(Absolute + Relative + 5-Btn + Scroll)"]
        AD["AuraDesk.swift / aura-display<br/>(Optional CLI & Multi-Monitor)"]
    end

    subgraph Puck["XREAL Aura Puck (Android XR 14 · axrpuck)"]
        LT["LT7911UXC Bridge<br/>4-Lane HBR2 + 6-Mode EDID + I2C-SPI Recovery"]
        CAM["Qualcomm CamX Camera 5<br/>KernelSU Bind-Mount 6-Mode sensormodule"]
        WM["Stock WiredMirrorGen3<br/>Curved 4K-Supersampled Panel + Audio"]
        SF["SpaceFlinger v3.1 (13 Hooks)<br/>Adaptive Curve · Curved Handles · 3D Beam · 4K SS · Strict Clap · WM Raycast"]
        DAEMON["aura_inputd (C · ARM64)<br/>uinput · evdev · ConfigFS HID · PMIC · 5-Lv Dim · xr-hz"]
        APP["AuraHacks App (Java)<br/>200Hz IMU · Spatial HUD · QS Curve Sheet · MediaCodec"]
    end

    DP --> LT --> CAM --> WM
    SF -- "UDP :19838 (Curved Raycast)" --> DAEMON
    DAEMON -- "USB-C /dev/hidg0" --> HID
    AD -- "USB adb forward (Optional)" --> APP
    APP <--> DAEMON
```

---

## Choose Your Path

### Path 1 — No Root Required (5 Minutes)
Get the **Air Mouse**, **Flip-to-Pause**, **4-level click stabilization**, **Edge Palm-Rejection Touchpad + HUD**, **XREAL 3-Mode Temple HUD (with 5-level bidirectional electrochromic dimming)**, **Hand-Gesture Kill-Switch**, **Multi Audio Focus**, and **`AuraDesk`** macOS virtual monitors immediately:

```bash
git clone https://github.com/JeffOwOSun/aurahacks.git
cd aurahacks
./build_and_install.sh
```
Need to stop all input hooks immediately? Run `./stop_daemon.sh`.

---

### Path 2 — Full Root + 60/72/90 Hz + Hardware Bypass + 3-Layer Multi-Video
Targets stock firmware `androidxr/axros/axrpuck:14/UXP4.261012.001.O5/16646113:user/release-keys` (slot `_b`). Requires Docker and `adb` / `fastboot`.

```bash
cd kernel_build
./build_ksu_boot.sh
```
Then follow the step-by-step **[Root & 90 Hz Guide](https://jeffowosun.github.io/aurahacks/#root-guide)** (includes the exact blind factory reset combo and emergency stock recovery). Re-running `./build_and_install.sh` on a rooted Puck automatically installs `/data/adb/service.d/99_aurahacks.sh` for permanent boot auto-start, **True Hardware Bypass Charging**, and full **3-Layer Simultaneous Multi-Video Playback** (including Chrome multi-window audio).

---

### Path 3 — Native Zero-Brick USB-C DP-In 4K60, 16:10, Ultrawide & `90 Hz`
Once rooted, unlock **4-lane HBR2 (`720 MHz`)** and **6-mode CamX (`maxRAWSizes=8`)** right on the Puck's USB-C DP-In port — **`2560×1600@60`**, **`1920×1200@90/60`**, **`3440×1440@90/60`**, **`3840×2160@60/30` (4K + macOS Retina HiDPI)**, **`3840×1080@60`**, and **`1920×1080@90/60`** with **zero host software**:

```bash
cd dpin_ultrawide
# Preset C (default v2.0.1): 4-lane HBR2 + 6-mode CamX (all 6 aspect ratios)
# Preset B (2-lane safe):    3440x1440@60 + 3840x1080@60 + 1920x1080@90/72/60
# Preset A (2-lane 1:1):     2560x1080@60 + 3840x1080@60 + 1920x1080@90/72/60
python3 build_dpin_ultrawide.py --pull --preset C --install
adb reboot
```
Then connect over **Wireless ADB**, unplug the Puck↔Host USB-C cable (keep glasses connected), and flash safely via the hardware I2C-to-SPI bridge:
```bash
adb -s <wireless-serial> shell 'su -c "dpin-edid flash-uw"'
# Instant 1-command restore to 100% stock anytime:
adb -s <wireless-serial> shell 'su -c "dpin-edid restore-stock"'
```
Optional macOS CLI resolution switcher & USB HID extended-display calibrator:
```bash
./tools/aura-display 21:9-90    # Switch to 3440x1440 @ 90Hz
./tools/aura-display 4k-hidpi   # Switch to 1920x1080 2x Retina (4K backing)
./tools/aura-display sync-hid   # Sync extended multi-monitor bounds to WiredMirror USB HID
```
> **Why is this physically unbrickable?** Disassembly of `lontium-lt7911uxc.ko` and `dpin_cci_util.ko` proves flashing runs over LT7911UXC's silicon I2C-to-SPI bridge (`FF=E0, EE=01`) with host-controlled power/reset GPIOs—zero dependency on running 8051 code, HDCP keys at `0x050000` are never erased, and writing `2` to `firmware_upgrade` forces recovery even from a blank flash. See [dpin_ultrawide/README.md](dpin_ultrawide/README.md).

---

### Path 3b — SpaceFlinger v2.2: Adaptive Curved Panels, 4K Supersampling, Double-Clap & WiredMirror USB HID
Upgrade Android XR Home Space with **panel-anchored adaptive curvature (`0–150%`, zero 6DoF Z-stutter)**, **per-window overrides**, **Android XR Quick Settings tile (`曲面与锐度`)**, **`2×–4K` supersampling**, **3D two-hand double-clap hand mute/unmute**, and **WiredMirror air-tap & Puck click USB HID desktop control**:

```bash
cd spaceflinger_mods
python3 build_spaceflinger_mods.py --pull --install
adb reboot

# Tune live anytime (no reboot, or open the Quick Settings "曲面与锐度" tile):
adb shell 'su -c "xr-panel status"'
adb shell 'su -c "xr-panel strength 100"'      # 0..150% wrap strength (100 = eye-centered R≈D)
adb shell 'su -c "xr-panel supersample 2.0"'   # 1.0..3.0x (clamped 4096px)
adb shell 'su -c "xr-panel aspect all"'        # uw (21:9+) | 16:10 | all
adb shell 'su -c "xr-panel override com.xreal.aurahacks flat"'
adb shell 'su -c "xr-panel clap on"'           # Double-clap hands in 3D space to mute/unmute hands
```
To control your Mac/PC by air-tapping or clicking inside `WiredMirrorGen3`, toggle ON **AuraHacks → Section 5B** (on Apple Silicon Macs, click **Allow** once when macOS prompts for the new USB accessory). See [spaceflinger_mods/README.md](spaceflinger_mods/README.md).

---

### Path 4 — `AuraDesk`: Multi-Monitor macOS Streamer (Corporate-Mac Safe)
Want **2 or 3 independent floating virtual macOS monitors** (or ultrawide without a DP-capable cable)? Compile our pure-Swift tool locally with Apple's built-in `swiftc`:

```bash
cd mac_ultrawide
./build_and_run.sh wide       # 1x 2560x1080 @ 60Hz (21:9)
./build_and_run.sh ultrawide  # 1x 3440x1440 @ 60Hz (21:9)
./build_and_run.sh dual       # 2x independent 1920x1080 floating XR monitors
./build_and_run.sh triple     # 3x independent 1920x1080 floating XR monitors
```

---

## Documentation & Project Layout

| Directory | Purpose | Docs |
|---|---|---|
| [`app/`](app/) + [`daemon/`](daemon/) | `AuraHacks` Android XR app + native ARM64 C `uinput`/ConfigFS USB HID/PMIC/dimming daemon | [User Guide](https://jeffowosun.github.io/aurahacks/#aurahacks-guide) |
| [`dpin_ultrawide/`](dpin_ultrawide/) | Zero-brick LT7911UXC 4-lane HBR2 EDID + 6-mode CamX `sensormodule` & CHI patcher | [DP-In Deep-Dive](dpin_ultrawide/README.md) |
| [`spaceflinger_mods/`](spaceflinger_mods/) | Zero-brick SpaceFlinger v2.2 adaptive curved panels, 4K supersampling, double-clap & WiredMirror raycast patcher (`xr-panel`) | [SpaceFlinger Guide](spaceflinger_mods/README.md) |
| [`tools/aura-display`](tools/aura-display) | Optional zero-dependency macOS CLI for instant DP-In mode switching & `sync-hid` multi-monitor calibration | [DP-In Guide](https://jeffowosun.github.io/aurahacks/#dpin-ultrawide) |
| [`kernel_build/`](kernel_build/) | Automated Docker ARM64 KernelSU v3.3.1 + 60/90 Hz boot builder | [Root Guide](https://jeffowosun.github.io/aurahacks/#root-guide) |
| [`mac_ultrawide/`](mac_ultrawide/) | `AuraDesk` self-compiled Swift virtual display & VideoToolbox streamer | [AuraDesk Guide](mac_ultrawide/README.md) |
| [`docs/`](docs/) | Static documentation site & live UI screenshots published to GitHub Pages | [Live Site](https://jeffowosun.github.io/aurahacks/) |

---

## Community, Feedback & Contributing

We welcome bug reports, device compatibility data, new EDID timing presets, ergonomics tweaks, and pull requests!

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
