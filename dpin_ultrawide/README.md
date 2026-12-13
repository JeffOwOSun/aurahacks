# Zero-Brick Native USB-C DP-In Ultrawide & 1080p@90Hz (`xreal_dpin_ultrawide`)

Enables native **21:9 / 32:9 ultrawide** and **1920×1080 @ 90 Hz** wired DisplayPort-In on the **XREAL Aura Android XR Puck (`axrpuck`)** — requiring **zero software on the host Mac/PC** and **zero changes to stock `WiredMirrorGen3`**.

> **Zero Proprietary Blobs**: This repo contains only the open-source patcher (`build_dpin_ultrawide.py`). It pulls and patches your own device's stock files on demand.

---

## Supported Presets

Both presets keep stock `1920×1080 @ 60/72 Hz` fallback and unlock `1920×1080 @ 90 Hz` (pairs with `xr-dpin-watch` from `60_90_unlock` to auto-switch glasses to 90 Hz!):

| Preset | Mode 0 (16:9) | Mode 1 (21:9 Ultrawide) | Mode 2 (32:9 Superwide) |
|---|---|---|---|
| **B (Default)** | `1920×1080 @ 60/72/90 Hz` | **`3440×1440 @ 60 Hz`** (CVT-RB, `319.90 MHz`, 88.9% DP link) | **`3840×1080 @ 60 Hz`** (CVT-RB, `266.64 MHz`, 74.1% DP link) |
| **A (1:1 Vertical)** | `1920×1080 @ 60/72/90 Hz` | **`2560×1080 @ 60 Hz`** (CVT-RB, `181.27 MHz`, 50.4% DP link) | **`3840×1080 @ 60 Hz`** (CVT-RB, `266.64 MHz`, 74.1% DP link) |

---

## Why This Is Physically Unbrickable (Disassembly-Verified)

Reverse engineering of `lontium-lt7911uxc.ko`, `dpin_cci_util.ko`, `lt7911_fw.bin` (14,053 8051 instructions), Qualcomm CamX `sensormodule`, and `WiredMirrorGen3.apk` established:

1. **Silicon I2C-to-SPI Bridge Recovery (`dpin_cci_util.ko`)**:
   - The Qualcomm SoC controls LT7911UXC's power rails and `reset-gpio` directly and flashes SPI via hardware I2C-to-SPI bridge registers (`FF=E0, EE=01`) with **zero dependency on the running 8051 firmware**.
   - Only `0x000000..0x00FFFF` is erased/programmed (**HDCP keys at `0x050000` are never touched**).
   - The Linux driver automatically computes CRC-8 (`poly=0x31`) into SPI `0x00FFFF` and performs a full byte-for-byte readback `bcmp` verification.
   - Writing **`2`** to `/sys/devices/platform/soc/soc:lt7911uxc/firmware_upgrade` triggers a forced upgrade that skips chip version checks — even a blank/corrupt SPI flash is 100% recoverable from Linux!
2. **CamX RDI `2×` Width Packing, `ParserCRC64` & CHI `TargetRange` Patch**:
   - Stock Camera ID 5 (`vendor_qti/5`) captures LT7911UXC YUV422 8-bit (`MIPI DT=0x1E`, 2 B/px) as 8-bit `RAW8` (`format=291`), so CamX stream width = `2 × video width` (`3840×1080` stock RDI = `1920×1080` video).
   - The KernelSU module bind-mounts a patched `com.qti.sensormodule.longxunlt7911uxc.bin` (raised `pixelArraySize`, matched CSIPHY `outputPixelClock`, `settle=22` / 110ns, preserved `frameRate=30.0` for `TEMPLATE_PREVIEW` matching, and recomputed 8-byte `ParserCRC64` trailer at `0x1e55`).
   - It also bind-mounts a patched `com.qti.chiusecaseselector.so` (reproducibly lifts 240 ELF `.data` `ChiStreamTargetInfo` `TargetRange` `maxWidth` caps from `4096..7680` to `8192`) so `UsecaseXR` accepts `6880×1440` (`3440×1440`) and `7680×1080` (`3840×1080`) RDI streams instead of returning `-38`.
3. **Stock `WiredMirrorGen3` Works Unmodified**:
   - `DisplayPortInManagerService` and `WiredMirrorGen3` have no resolution whitelist and no forced 3D SbS; `clampAspectRatio` allows `[1/12, 12.0]` and Android XR Home Space supports up to `4.30:1` (`2560dp` wide), displaying both 21:9 and 32:9 natively with DP-In audio.

---

## Step-by-Step Usage

### 1. Build & Install the KernelSU Module
```bash
cd dpin_ultrawide
python3 build_dpin_ultrawide.py --pull --preset B --install
adb reboot
```
*(Use `--preset A` if you prefer `2560×1080` instead of `3440×1440`.)*

### 2. Flash LT7911UXC EDID Safely (Over Wireless ADB, USB-C Host Cable Unplugged)
The Linux driver blocks SPI flashing while a DP-In cable is connected (`firmware upgrade not allowed while DP is connected`). Pair Wireless Debugging once, unplug the Puck↔Mac USB-C cable (keep glasses plugged in), and run:
```bash
adb -s <wireless-serial> shell 'su -c "dpin-edid flash-uw"'
```
Wait ~10 seconds until it reports `firmware upgrade succeeded`, `firmware version correct: 0x4020100`, and untouched HDCP keys. Plug a video-capable USB-C cable (USB 3.2 Gen2 / USB4 / TB4) into your Mac/PC — `AXR Puck UW` appears immediately with all 5 modes!

### 3. One-Command 100% Stock Recovery
Over Wireless ADB with USB-C DP cable unplugged:
```bash
adb -s <wireless-serial> shell 'su -c "dpin-edid restore-stock"'
adb -s <wireless-serial> reboot
```
