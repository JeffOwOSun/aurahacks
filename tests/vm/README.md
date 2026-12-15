# Android XR ARM64 VM Validation Harness (`tests/vm/`)

Zero-hardware local & pre-HIL validation harness for **AuraHacks v4** using Google's official Android 34 ARM64 XR Emulator (`system-images;android-34;google-xr;arm64-v8a`, `xr_headset_device`) on Apple Silicon (native Metal/Vulkan `-gpu host`, ~24s headless boot).

> **Hard Safety Invariant**: Both `xr_vm.sh` and `validate_vm.py` strictly enforce `^emulator-[0-9]+$` serials and verify `ro.product.device != axrpuck` and `ro.kernel.qemu == 1` before every ADB command. They **never** touch the physical XREAL Aura Puck or any attached USB Android device.

---

## Quick Start (macOS Apple Silicon)

```bash
# 1. Install Android Emulator + Android 34 XR ARM64 image & create AVD `aurahacks_xr_api34`
bash tests/vm/xr_vm.sh setup

# 2. Boot headless (Apple Silicon Metal/Vulkan host GPU) and wait for sys.boot_completed=1
bash tests/vm/xr_vm.sh start
# (Or launch interactively with a 3D XR window:)
# bash tests/vm/xr_vm.sh start --gui

# 3. Run the automated 4-pillar validation suite against emulator-5554
python3 tests/vm/validate_vm.py \
  --serial emulator-5554 \
  --patcher /tmp/v4_build/aurahacks-patcher \
  --pic /tmp/v4_build/sf_hooks_pic.bin \
  --apk /tmp/v4_build/AuraHacks.apk \
  --daemon /tmp/v4_build/aura_inputd \
  --screenshot /tmp/v4_build/vm_screen.png \
  --json-out /tmp/v4_build/vm_report.json

# 4. Cleanly shut down emulator-5554 (leaves no stray QEMU processes)
bash tests/vm/xr_vm.sh stop
```

## Offline CI Unit Tests (No Emulator Required)

```bash
python3 -m unittest discover -s tests/vm -v
bash -n tests/vm/xr_vm.sh
```

---

## Validation Matrix: Android XR VM vs Physical XREAL Aura Puck HIL

| Subsystem / Check | Android 34 XR ARM64 VM (`tests/vm/`) | Physical XREAL Aura Puck (`tests/hil/`) |
| --- | :---: | :---: |
| **Native ARM64 `aurahacks-patcher` ELF execution** (`--version`, `--help`, `ota-status`, `dpin`, `hz`, fail-closed `sf`) | **Yes** (real Android 14 Bionic ARM64) | **Yes** (real A/B partitions + stock blobs) |
| **SpaceFlinger 3D window compositing & `dumpsys spf_cpm`** (`space-transform-task-<id>`, `window-task-<id>`, 75 FPS Vulkan compositor, 2558×2558 PNG capture) | **Yes** (official Google XR `libspaceflinger_jni_vulkan.so`) | **Yes** (XREAL Aura SpaceFlinger + 20-hook live bind-mount) |
| **`AuraHacks.apk` UI & `AuraService` foreground lifecycle** (0 crashes, XR sensor registration, `input mouse`/`tap`) | **Yes** | **Yes** |
| **3DoF Spatial Mouse JSONL sensor trace replay** (`afjk/xreal-aura-sensor-lab` `aura.dataset.v1` `sensors.jsonl`) | **Yes** (deterministic offline + VM) | **Yes** (live `icm45686` 200 Hz IMU) |
| **Native ARM64 `aura_inputd` TCP 19837 & UDP 19838 protocol** (`AuraService` IPC, `CLAP` 16B & `WmInputPacket` 40B coordinate normalization) | **Yes** (loopback socket + real daemon logs) | **Yes** + closed-loop CoreGraphics cursor verification |
| **KernelSU-GXR feed schema** (`sources.json`, `update.json`, `suite/module.prop` cross-check) | **Yes** (offline CI + VM runner) | N/A |
| **SpaceFlinger 20-hook live bind-mount** (curved panels, 4K SS, AXRIF laser, curved handles, Direct Poke, VKB/Swype, WiredMirror cursor hide) | **Fail-closed probe only** (Moohan emulator `.so` has 1 `PT_NOTE`, no duplicate slot) | **Required** (Puck stock `.so`) |
| **Bootimg v4 A/B slot repacking & KernelSU OTA survival** | Synthetic `--mock-*` unit tests only | **Required** (live `boot_a`/`boot_b` UFS partitions) |
| **LT7911UXC 8051 SPI firmware, DP-In 4K60/Ultrawide CamX CSI-2 capture** | Out of scope (no LT7911UXC/CamX HW) | **Required** |
| **USB-C Gadget `/dev/hidg0` host enumeration (Mac/PC cursor)** | Out of scope (no DWC3 UDC) | **Required** |
| **PM8550B 233 Hz HV-LRA haptics, `qcom-battery` bypass charging, electrochromic dimming, 90 Hz OLED** | Out of scope (Puck/Glasses HW) | **Required** |

---

## KernelSU-GXR Community Source Feed (`modules.json`, `sources.json`, `update.json`, & `updates/*.json`)

The repo root publishes KernelSU-GXR-compatible feed metadata (`schemaVersion: 1`, HTTPS-only URLs, strict module ID & optional 64-hex SHA-256 validation matching `4uva4ek/KernelSU-GXR`'s `GitHubModuleSource.kt`), exposing both the all-in-one suite and all 4 standalone decoupled modules:

- `modules.json`: root catalogue fetched automatically by `KernelSU-GXR` (**Modules → Sources → `https://github.com/JeffOwOSun/aurahacks`**)
- `sources.json`: exact mirror of `modules.json` for tooling compatibility
- `update.json`: all-in-one `aurahacks_suite` (`AuraHacks-Suite-v4.zip`) synced 1:1 with `suite/module.prop`
- `updates/aura-refresh-rate.json`: standalone `aura_refresh_rate` (`aura-refresh-rate-v4.zip`)
- `updates/aura-dpin-ultrawide.json`: standalone `aura_dpin_ultrawide` (`aura-dpin-ultrawide-v4.zip`)
- `updates/aura-curved-panels.json`: standalone `aura_curved_panels` (`aura-curved-panels-v4.zip`)
- `updates/aura-spatial-mouse.json`: standalone `aura_spatial_mouse` (`aura-spatial-mouse-v4.zip`)
