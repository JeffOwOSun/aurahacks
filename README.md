# XREAL Aura Hacks (`axrpuck` / Android XR)

A complete, reproducible open-source toolkit for the **XREAL Aura + Android XR Compute Puck** (`axrpuck` / `axros`), covering:

1. **Native Zero-Brick USB-C DP-In Ultrawide & 1080p@90Hz** (`dpin_ultrawide/`) — native **`3440×1440@60Hz`** (21:9), **`2560×1080@60Hz`** (21:9), **`3840×1080@60Hz`** (32:9), and **`1920×1080@90Hz`** over USB-C DP-In with **zero host software** and **unmodified stock `WiredMirrorGen3`**.
2. **KernelSU v3.3.1 Root + 60/72/90Hz Refresh Rate Unlock** (`kernel_build/`) — single-command Docker ARM64 build for `boot-ksu-avb.img` matching `androidxr/axros/axrpuck:14/UXP4.261012.001.O5/16646113:user/release-keys`.
3. **`AuraHacks v2.0-root` Input, HUD & Hardware Control Suite** (`daemon/` + `app/` + `99_aurahacks.sh`):
   - **True Hardware Bypass Charging**: Qualcomm `qti_battery_charger` (`charge_control_en` + `charge_control_{start,end}_threshold` + `restrict_chg/restrict_cur`) stops battery charging at configurable 50%–95% limit while powering the Puck directly from USB-C (verified `~0 mA` battery draw).
   - **Puck 3DoF Air Mouse + `AuraPointer` Ergonomics**: Roll-invariant 200Hz `icm45686` laser pointer, **Flip-to-Pause/Resume**, **4-level click target stabilization**, single-handed wrist-shake & side-button recenter with haptic feedback.
   - **Edge Palm-Rejection Touchpad + Head-Following HUD**: Configurable edge palm deadzone, buttonless one-handed gestures (1F move, tap left-click, hold right-click, double-tap+drag, hold+air-mouse drag, full-height right V-scroll & bottom H-scroll with 62.5Hz fling inertia), lower-FOV spatial overlay (`TYPE_ACCESSIBILITY_OVERLAY`).
   - **XREAL Native 3-Mode Temple Button HUD**: Short-press small temple button cycles **[ Brightness | Electrochromic Dimming | Volume ]**, `+/-` adjusts active mode, long-press retains native Recenter.
   - **Hand-Gesture Kill-Switch**: Mouse-Lock + zero-drift keepalive prevents accidental hand-tracking hijacks without dropping into head-gaze cursor.
   - **Simultaneous Multi-Video Playback + Mixed Audio**: Enables native Android `Multi Audio Focus` (`multi_audio_focus_enabled=1` + `service call audio 153 i32 1`).
   - **Permanent KernelSU Boot Auto-Start + 90Hz Display Lock** (`/data/adb/service.d/99_aurahacks.sh` auto-locks glasses to `90 Hz` via `xr-hz 90` to eliminate 60/72Hz OLED flicker).
4. **`AuraDesk` — Self-Compiled macOS Ultrawide & Multi-Monitor Streamer** (`mac_ultrawide/`) — pure Swift (`CGVirtualDisplay` + `ScreenCaptureKit` + `VideoToolbox` H.264) compiled locally with Apple `swiftc` (zero third-party binaries, zero sudo, zero kexts) streaming 1–3 virtual monitors (`2560×1080`, `3440×1440`, `3840×1080`, or dual/triple `1920×1080`) over USB `adb forward` to `AuraHacks`'s hardware `MediaCodec` multi-window receiver.

> **No Proprietary Binaries Included**: This repository contains only open-source source code, build scripts, and binary patchers. All stock firmware/kernel/CamX binaries are extracted from your own device or fetched directly from official upstream repositories at build time.

---

## Repository Structure

```text
├── app/                     # AuraHacks Android XR app (Java, HUD, Air Mouse IMU, VirtualMonitorActivity)
├── daemon/                  # Native ARM64 C uinput/evdev/sysfs daemon (aura_inputd.c)
├── 99_aurahacks.sh          # KernelSU /data/adb/service.d boot auto-start script
├── build_and_install.sh     # One-command build + deploy for daemon, APK, permissions & service.d
├── stop_daemon.sh           # Emergency stop & restore stock input hooks
├── kernel_build/            # Reproducible Docker ARM64 KernelSU v3.3.1 boot image builder
├── dpin_ultrawide/          # Zero-brick LT7911UXC EDID + CamX sensormodule ultrawide & 1080p90 patcher
└── mac_ultrawide/           # AuraDesk pure Swift virtual ultrawide/multi-monitor streamer for macOS
```

---

## Quick Start

### 1. Root & 60/72/90Hz Unlock (Optional, Required for Bypass Charging / Auto-Start / Native DP-In Ultrawide)

Requires Docker (ARM64 Linux container) and `adb` / `fastboot`. Targets stock fingerprint `androidxr/axros/axrpuck:14/UXP4.261012.001.O5/16646113:user/release-keys` (slot `_b`).

```bash
cd kernel_build
./build_ksu_boot.sh
```

This automatically fetches `shinyquagsire23/xreal-aura-kernel-patches` (including LFS `stock_bins/boot_b.img.gz`), downloads `KernelSU_v3.3.1_32680-release.apk`, packages `60_90_unlock.zip`, and compiles `boot-ksu-avb.img` (`Image <= 35,633,664 B` verified).

Unlocking & flashing summary (check `fastboot getvar current-slot` first; bootloader unlock wipes userdata):
```bash
# 1. Enable OEM Unlocking in Developer Options on the Puck, then:
adb shell 'input keyevent KEYCODE_WAKEUP && reboot bootloader'
fastboot flashing unlock
fastboot --set-active=b
fastboot reboot
# Wait ~3-5 min until blinking white LED -> blind factory reset: Vol Down -> Power -> Vol Down -> Power
# Complete first-time setup and re-enable USB Debugging, then flash KernelSU boot_b:
adb shell 'input keyevent KEYCODE_WAKEUP && reboot bootloader'
fastboot --set-active=b
fastboot flash boot_b kernel_build/boot-ksu-avb.img
fastboot reboot
# Install KernelSU Manager APK + enable Superuser for Shell + install 60_90_unlock.zip:
adb install -r kernel_build/KernelSU_v3.3.1_32680-release.apk
adb push kernel_build/xreal-aura-kernel-patches/modules/60_90_unlock/60_90_unlock.zip /data/local/tmp/
adb shell 'su -c "/data/adb/ksud feature set adb_root 1 && /data/adb/ksud feature save && /data/adb/ksud module install /data/local/tmp/60_90_unlock.zip"'
adb reboot
```

### 2. Build & Deploy `AuraHacks v2.0-root`

Requires Android SDK (`build-tools`, `platforms/android-34+`, `ndk`). Automatically detects `axrpuck` serial and sets up `/data/adb/service.d/99_aurahacks.sh` if rooted (falls back to non-root `/data/local/tmp` mode if unrooted).

```bash
chmod +x build_and_install.sh stop_daemon.sh
./build_and_install.sh
```

### 3. Enable Native Zero-Brick USB-C DP-In Ultrawide + 1080p@90Hz

Full technical details and unbrickable recovery proof in [dpin_ultrawide/README.md](dpin_ultrawide/README.md).

```bash
cd dpin_ultrawide
# Preset B (default): 3440x1440@60 + 3840x1080@60 + 1920x1080@90/72/60
# Preset A:           2560x1080@60 + 3840x1080@60 + 1920x1080@90/72/60
python3 build_dpin_ultrawide.py --pull --preset B --install
adb reboot
```
Then connect over **Wireless ADB**, **unplug the Puck↔Host USB-C cable** (keep glasses connected), and flash the chip safely:
```bash
adb -s <wireless-serial> shell 'su -c "dpin-edid flash-uw"'
# Revert to 100% stock anytime:
adb -s <wireless-serial> shell 'su -c "dpin-edid restore-stock"'
```

### 4. Optional: `AuraDesk` Pure-Swift Virtual Multi-Monitor for macOS

For 2–3 simultaneous independent floating macOS monitors (or when you don't have a DP-capable USB-C cable), see [mac_ultrawide/README.md](mac_ultrawide/README.md):

```bash
cd mac_ultrawide
./build_and_run.sh wide       # 2560x1080 @ 60Hz
./build_and_run.sh ultrawide  # 3440x1440 @ 60Hz
./build_and_run.sh dual       # 2x independent 1920x1080 floating XR monitors
./build_and_run.sh triple     # 3x independent 1920x1080 floating XR monitors
```

---

## Credits & License

- KernelSU v3.3.1 build recipe & `60_90_unlock` module: [shinyquagsire23/xreal-aura-kernel-patches](https://github.com/shinyquagsire23/xreal-aura-kernel-patches)
- Flip-to-Pause gesture state machine (`FlipGesture.java`) & 4-level radial click stabilization math adapted from [hamlet2k/AuraPointer](https://github.com/hamlet2k/AuraPointer) (Apache License 2.0)
- KernelSU: [tiann/KernelSU](https://github.com/tiann/KernelSU)

Licensed under **Apache License 2.0** (compatible with all adapted upstream components).
