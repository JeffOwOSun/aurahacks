<div align="center">

# AuraHacks

### Unlock the Full Hardware Potential of Your **XREAL Aura + Android XR Puck**

*Native Zero-Brick USB-C DP-In 4K60 / 16:10 / Ultrawide (`3440×1440@60/90` · `3840×2160@60` · `2560×1600@60` · `1920×1200@90` · `3840×1080@60`) · SpaceFlinger 4K Supersampling & Native Curved Home Space Panels · Hardware Bypass Charging · 3DoF Air Mouse & Spatial HUD · Multi-Video Audio · Self-Compiled macOS Virtual Multi-Monitor*

[![CI](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml/badge.svg)](https://github.com/JeffOwOSun/aurahacks/actions/workflows/ci.yml)
[![Docs](https://github.com/JeffOwOSun/aurahacks/actions/workflows/pages.yml/badge.svg)](https://jeffowosun.github.io/aurahacks/)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Android XR](https://img.shields.io/badge/Platform-Android_XR_14_(axrpuck)-00bcd4.svg)](https://jeffowosun.github.io/aurahacks/)
[![Discussions](https://img.shields.io/github/discussions/JeffOwOSun/aurahacks?color=8b5cf6)](https://github.com/JeffOwOSun/aurahacks/discussions)

**[📖 Full Documentation Site](https://jeffowosun.github.io/aurahacks/)** · **[🚀 Quick Start](#-choose-your-path)** · **[💬 Discussions & Q&A](https://github.com/JeffOwOSun/aurahacks/discussions)** · **[🐛 Report a Bug](https://github.com/JeffOwOSun/aurahacks/issues/new/choose)**

</div>

---

## Why AuraHacks?

The XREAL Aura hardware is genuinely impressive—4-lane MIPI CSI-2 DP-In silicon, 90 Hz capable micro-OLED displays, a 200 Hz onboard Puck IMU, and Qualcomm PMIC charge control—yet stock Android XR locks most of it behind frustrating software limits. **AuraHacks** unlocks what your hardware can already do, cleanly and reversibly:

| Stock XREAL Aura Pain Point | With AuraHacks | Root Required? |
|---|---|---|
| Wired USB-C DP-In stuck at **`1920×1080 @ 60/72 Hz`** (2-lane DP) | **Preset C (4-Lane HBR2 + 6-Mode CamX)**: Native **`3440×1440@60/90`**, **`3840×2160@60/30` (4K + macOS HiDPI)**, **`2560×1600@60`** & **`1920×1200@90/60`** (16:10), **`3840×1080@60`** (32:9), and **`1080p@90/60`** directly in stock `WiredMirrorGen3` — **zero host software** | Root (KernelSU) |
| Home Space 2D windows look blurry/mosaic up close & flat only | **SpaceFlinger Panel Mods (`xr-panel`)**: 2× offscreen precomposition supersampling (up to `4096×4096`, fixes Project Moohan / Aura blurry 2D UI & keeps 3440×1440/4K sharp at any size) + **Route 1 Native Cylindrical Curved Ultrawide Panels** with exact curved raycast hit-testing | Root (KernelSU) |
| Battery heats up / fast-charges continuously when plugged in | **True Hardware Bypass Charging** via Qualcomm PMIC (`charge_control_en` + 50–95% cap + 0.5A gentle trickle): verified `~0 mA` battery draw while USB-C powers the Puck | Root (KernelSU) |
| Locked to 72 Hz display refresh | Reproducible Docker ARM64 **KernelSU v3.3.1 + 60/72/90 Hz** unlock (`xr-hz` 1-tap switcher in app) | Root (KernelSU) |
| Hand gestures randomly hijack video playback | **Hand-Gesture Kill-Switch** (Mouse-Lock + zero-drift keepalive) without breaking into head-gaze cursor | Works **without root** |
| Touchpad palm accidents & two-handed gymnastics | **Edge Palm-Rejection Deadzone**, buttonless one-handed gestures, 62.5 Hz kinetic inertia scrollbars, live lower-FOV finger HUD | Works **without root** |
| No laser-pointer Air Mouse on the Puck | **200 Hz Roll-Invariant 3DoF Air Mouse** + **Flip-to-Pause** + **4-level click stabilization** + single-handed shake/button recenter | Works **without root** |
| Temple `+/-` buttons only control volume | **XREAL Native 3-Mode Temple HUD**: small key cycles `[ Brightness \| Dimming \| Volume ]`, `+/-` adjusts active item | Works **without root** |
| Only one video plays at a time | **Simultaneous Multi-Video Playback + Mixed Audio** via native Android `Multi Audio Focus` | Works **without root** |
| Locked-down corporate Mac needs 2–3 floating monitors | **`AuraDesk`**: 100% pure Swift source compiled locally with Apple `swiftc` (zero 3rd-party binaries/sudo/kexts), 60 fps VideoToolbox H.264 over USB | Works **without root** |

> **Zero Proprietary Blobs & 100% Reversible**: No vendor firmware, kernel binaries, or proprietary APKs are redistributed here. Every patcher extracts and patches files from your own device locally, includes 1-command stock recovery, and is backed by hardware disassembly proofs.

---

## Architecture at a Glance

```mermaid
flowchart LR
    subgraph Host["Host Mac / PC (Zero Software for DP-In)"]
        DP["USB-C DP Alt Mode<br/>3440×1440 / 3840×1080 / 1080p90"]
        AD["AuraDesk.swift<br/>(Optional 1-3 Virtual Monitors)"]
    end

    subgraph Puck["XREAL Aura Puck (Android XR 14 · axrpuck)"]
        LT["LT7911UXC Bridge<br/>5-Mode EDID + Hardware I2C-SPI Recovery"]
        CAM["Qualcomm CamX Camera 5<br/>KernelSU Bind-Mount sensormodule (CRC-64)"]
        WM["Stock WiredMirrorGen3<br/>Unmodified 2D Ultrawide + Native Audio"]
        DAEMON["aura_inputd (C · ARM64)<br/>uinput · evdev · PMIC Bypass · xr-hz"]
        APP["AuraHacks App (Java)<br/>200Hz IMU · Flip-to-Pause · Spatial HUD · MediaCodec Rx"]
    end

    DP --> LT --> CAM --> WM
    AD -- "USB adb forward (H.264 60fps)" --> APP
    APP <--> DAEMON
```

---

## Choose Your Path

### Path 1 — No Root Required (5 Minutes)
Get the **Air Mouse**, **Flip-to-Pause**, **4-level click stabilization**, **Edge Palm-Rejection Touchpad + HUD**, **XREAL 3-Mode Temple HUD**, **Hand-Gesture Kill-Switch**, **Multi-Video Audio**, and **`AuraDesk`** macOS virtual monitors immediately:

```bash
git clone https://github.com/JeffOwOSun/aurahacks.git
cd aurahacks
./build_and_install.sh
```
Need to stop all input hooks immediately? Run `./stop_daemon.sh`.

---

### Path 2 — Full Root + 60/72/90 Hz + Hardware Bypass + Boot Auto-Start
Targets stock firmware `androidxr/axros/axrpuck:14/UXP4.261012.001.O5/16646113:user/release-keys` (slot `_b`). Requires Docker and `adb` / `fastboot`.

```bash
cd kernel_build
./build_ksu_boot.sh
```
Then follow the step-by-step **[Root & 90 Hz Guide](https://jeffowosun.github.io/aurahacks/#root-guide)** (includes the exact blind factory reset combo and emergency stock recovery). Re-running `./build_and_install.sh` on a rooted Puck automatically installs `/data/adb/service.d/99_aurahacks.sh` for permanent boot auto-start and enables **True Hardware Bypass Charging**.

---

### Path 3 — Native Zero-Brick USB-C DP-In 4K60, 16:10, Ultrawide & `90 Hz`
Once rooted, unlock **4-lane HBR2 (`720 MHz`)** and **6-mode CamX (`maxRAWSizes=8`)** right on the Puck's USB-C DP-In port — **`3440×1440@60/90`**, **`3840×2160@60/30` (4K + macOS Retina HiDPI)**, **`2560×1600@60`**, **`1920×1200@90/60`**, **`3840×1080@60`**, and **`1920×1080@90/60`** with **zero host software**:

```bash
cd dpin_ultrawide
# Preset C (default): 4-lane HBR2 + 6-mode CamX (3440x1440@60/90 + 4K60/30 + 16:10 + 32:9 + 1080p90)
# Preset B (2-lane EDID-only): 3440x1440@60 + 3840x1080@60 + 1920x1080@90/72/60
# Preset A (2-lane EDID-only): 2560x1080@60 + 3840x1080@60 + 1920x1080@90/72/60
python3 build_dpin_ultrawide.py --pull --preset C --install
adb reboot
```
Then connect over **Wireless ADB**, unplug the Puck↔Host USB-C cable (keep glasses connected), and flash safely via the hardware I2C-to-SPI bridge:
```bash
adb -s <wireless-serial> shell 'su -c "dpin-edid flash-uw"'
# Instant 1-command restore to 100% stock anytime:
adb -s <wireless-serial> shell 'su -c "dpin-edid restore-stock"'
```
> **Why is this physically unbrickable?** Disassembly of `lontium-lt7911uxc.ko` and `dpin_cci_util.ko` proves flashing runs over LT7911UXC's silicon I2C-to-SPI bridge (`FF=E0, EE=01`) with host-controlled power/reset GPIOs—zero dependency on running 8051 code, HDCP keys at `0x050000` are never erased, and writing `2` to `firmware_upgrade` forces recovery even from a blank flash. See [dpin_ultrawide/README.md](dpin_ultrawide/README.md).

---

### Path 3b — SpaceFlinger 4K Panel Supersampling & Native Curved Ultrawide Panels
Fix blurry Android XR Home Space 2D precomposition (2×–4K offscreen composition buffer) and bend ultrawide Home Space windows (`WiredMirrorGen3`, etc.) into a **100-segment native cylindrical curved display** with pixel-accurate curved raycast hit-testing — without losing Home Space multi-window:

```bash
cd spaceflinger_mods
python3 build_spaceflinger_mods.py --pull --install
adb reboot
# Tune live anytime (no reboot):
adb shell 'su -c "xr-panel status"'
adb shell 'su -c "xr-panel curve 1.8"'         # 1.5, 1.8, 2.2, or off
adb shell 'su -c "xr-panel supersample 2.0"'   # 1.0..3.0 or off
adb shell 'su -c "xr-panel aspect uw"'         # uw (21:9/32:9 only) or all (includes 4K 16:9 & 16:10)
```
See [spaceflinger_mods/README.md](spaceflinger_mods/README.md).

---

### Path 4 — `AuraDesk`: Multi-Monitor macOS Streamer (Corporate-Mac Safe)
Want **2 or 3 independent floating virtual macOS monitors** (or ultrawide without a DP-capable cable)? Compile our ~580-line pure Swift tool locally with Apple's built-in `swiftc`:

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
| [`app/`](app/) + [`daemon/`](daemon/) | `AuraHacks` Android XR app + native ARM64 C `uinput`/`evdev`/sysfs daemon | [User Guide](https://jeffowosun.github.io/aurahacks/#aurahacks-guide) |
| [`dpin_ultrawide/`](dpin_ultrawide/) | Zero-brick LT7911UXC 4-lane HBR2 EDID + 6-mode CamX `sensormodule` & CHI patcher | [DP-In Deep-Dive](dpin_ultrawide/README.md) |
| [`spaceflinger_mods/`](spaceflinger_mods/) | Zero-brick SpaceFlinger 2×–4K supersampling & Route 1 native curved panel patcher (`xr-panel`) | [SpaceFlinger Guide](spaceflinger_mods/README.md) |
| [`kernel_build/`](kernel_build/) | Automated Docker ARM64 KernelSU v3.3.1 + 60/90 Hz boot builder | [Root Guide](https://jeffowosun.github.io/aurahacks/#root-guide) |
| [`mac_ultrawide/`](mac_ultrawide/) | `AuraDesk` self-compiled Swift virtual display & VideoToolbox streamer | [AuraDesk Guide](mac_ultrawide/README.md) |
| [`docs/`](docs/) | Static documentation site published to GitHub Pages | [Live Site](https://jeffowosun.github.io/aurahacks/) |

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
