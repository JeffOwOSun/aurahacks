# Zero-Brick Native USB-C DP-In 4K60, 16:10, Ultrawide & 90 Hz (`aura_dpin_ultrawide`)

Enables native **4K60 (`3840×2160@60`)**, **16:10 (`2560×1600@60` & `1920×1200@90/60`)**, **21:9 (`3440×1440@60/90` or `2560×1080@60`)**, **32:9 (`3840×1080@60`)**, and **`1920×1080 @ 90 Hz`** wired DisplayPort-In on the **XREAL Aura Android XR Puck (`axrpuck`)** — requiring **zero software on the host Mac/PC** and **zero changes to stock `WiredMirrorGen3`**.

> **For End Users (Recommended PC-Free v4.0 Flow)**: You do **not** need to run Python on your PC! Flash **`AuraHacks-Suite-v4.zip`** (or standalone **`aura-dpin-ultrawide-v4.zip`**) from [GitHub Releases](https://github.com/JeffOwOSun/aurahacks/releases) in KernelSU Manager and reboot — the bundled ARM64 `aurahacks-patcher` patches your own Puck's LT7911UXC firmware and CamX files automatically on boot! Then unplug the Mac↔Puck USB-C cable and either:
> - **All-in-One Suite (`AuraHacks-Suite-v4.zip`)**: Open **AuraHacks → Wired display** (`有线显示`) → tap **Enhanced EDID (Recommended)** (`增强 EDID（推荐）`) → **Switch now** (`确认切换`), OR
> - **Standalone module (`aura-dpin-ultrawide-v4.zip`)**: Run `adb -s <wireless-ip:port> shell 'su -c "dpin-edid flash-uw"'` over Wireless ADB.
>
> See [`docs/GETTING_STARTED.md`](../docs/GETTING_STARTED.md).
>
> **Zero Proprietary Blobs**: This repo contains only open-source patchers (`patcher/dpin_patcher.c` and `build_dpin_ultrawide.py`). They extract and patch your own device's stock files on demand.

---

## Supported Presets

| Preset | DP Link & CamX | Included Modes |
|---|---|---|
| **C (Default, v2.0.1 / v4.0 Suite)** | **4-Lane HBR2** (`720 MHz`, `0x37F5..0x3816` 34B patch) + **6-Mode CamX** (`maxRAWSizes=8`) + **16:10 native EDID (`64×40 cm`, `2560×1600@60` Preferred)** matching Aura's 16:10 optical panel & MacBook Pro while ensuring macOS **System Settings → Show all resolutions** lists every aspect ratio (`resolutionsOfType(5)`) | **`2560×1600 @ 60 Hz`** (16:10, native), **`1920×1200 @ 90 & 60 Hz`** (16:10), **`3440×1440 @ 90 & 60 Hz`** (21:9), **`3840×2160 @ 60 & 30 Hz`** (4K 16:9 + `1920×1080` 2× HiDPI), **`3840×1080 @ 60 Hz`** (32:9), **`1920×1080 @ 90 & 60 Hz`** (16:9) |
| **B (2-Lane Safe)** | 2-Lane HBR2 (EDID-only FW) + 3-Mode CamX | `3440×1440 @ 60 Hz` + `3840×1080 @ 60 Hz` + `1920×1080 @ 90/72/60 Hz` |
| **A (2-Lane 1:1 Tall)** | 2-Lane HBR2 (EDID-only FW) + 3-Mode CamX | `2560×1080 @ 60 Hz` + `3840×1080 @ 60 Hz` + `1920×1080 @ 90/72/60 Hz` |

> **USB-C Cable Requirement**: The cable in the XREAL Aura box is charge-only (USB 2.0, no video). Use a DP Alt Mode / USB 3.2 Gen2 / USB4 / Thunderbolt 4 USB-C cable.
>
> **macOS Optional CLI Switcher**: In addition to native **System Settings → Displays → Show List → Show all resolutions** (zero host software), [`tools/aura-display`](../tools/aura-display) lets you switch presets from Terminal (`./tools/aura-display 21:9`, `21:9-90`, `32:9`, `4k`, `4k-hidpi`, `16:10`, `16:10-90`) using only built-in Apple frameworks.

All Preset C timings remain strictly below LT7911UXC's **`600.000 MHz` single-port MIPI threshold** (`@0x46D6`) and `< 2500 Mbps/lane` 4-lane MIPI D-PHY budget (`3840×2160@60 CVT-RB = 533.25 MHz / 2213 Mbps/ln`, `3440×1440@90 CVT-RB = 487.00 MHz / 2028 Mbps/ln`).

---

## Why This Is Physically Unbrickable (Disassembly-Verified)

Reverse engineering of `lontium-lt7911uxc.ko`, `dpin_cci_util.ko`, `lt7911_fw.bin` (14,053 8051 instructions), Qualcomm CamX `sensormodule` (QTI Parameter Parser V6.1.2), and `WiredMirrorGen3.apk` established:

1. **Silicon I2C-to-SPI Bridge Recovery (`dpin_cci_util.ko`)**:
   - The Qualcomm SoC controls LT7911UXC's power rails and `reset-gpio` directly and flashes SPI via hardware I2C-to-SPI bridge registers (`FF=E0, EE=01`) with **zero dependency on the running 8051 firmware**.
   - Only `0x000000..0x00FFFF` is erased/programmed (**HDCP keys at `0x050000` are never touched**).
   - Writing **`2`** to `/sys/devices/platform/soc/soc:lt7911uxc/firmware_upgrade` triggers a forced upgrade that skips chip version checks — even a blank/corrupt SPI flash is 100% recoverable from Linux!
2. **Safe 4-Lane HBR2 Firmware Patch (`0x37F5..0x3816`)**:
   - The Puck's USB-C DP-In port (`PS8822` mux) already negotiates **Pin Assignment C (`MaxLaneCount = 4`)**; stock LT7911UXC firmware artificially capped `XDATA[0x03BD] = 0x02`.
   - Preset C cleanly rewrites `0x37F5..0x3816` to explicitly set `[0x03B6..0x03B8]=0x01`, `[0x03BC]=0x14` (HBR2), `[0x03BD]=0x04` (4 lanes), and tail-jump cleanly to `0x0AEA`.
3. **6-Mode CamX `sensormodule` Expansion + `maxRAWSizes=8` + CHI `TargetRange`**:
   - Stock Camera ID 5 captures LT7911UXC YUV422 8-bit (`MIPI DT=0x1E`, 2 B/px) as 8-bit `RAW8`, so CamX stream width = `2 × video width`.
   - Preset C cleanly expands the QTI Parameter Parser V6.1.2 binary from 3 modes (`7,773 B`) to **6 modes (`11,073 B`)** (`3840×1080`, `6880×1440`, `7680×1080`, `3840×1200`, `5120×1600`, `7680×2160`), binds `/vendor/etc/camera/camxoverridesettings.txt` with `maxRAWSizes=8`, and patches 240 `TargetRange` `maxWidth` caps in `com.qti.chiusecaseselector.so` to `8192`.
4. **Dec 14 OTA (`WiredMirrorGen3` v773) Compatibility (`com.qti.chi.override.so` + `com.android.extensions.xr.jar` + `xr-dpin-watch`)**:
   - **32:9 (`3840×1080`) `CbYCrY_422_I -> RAW8` fix**: Dec 14 OTA switched `WiredMirrorGen3` to zero-copy `fmt=0x120 (CbYCrY_422_I)` and added a conversion guard in `/vendor/lib64/hw/com.qti.chi.override.so` that skips conversion whenever the sensor advertises both `1×W` and `2×W` (`3840×1080` & `7680×1080`), failing `configureStreams` with `-38 (ENOSYS)`. `aurahacks-patcher dpin` structurally locates that unique ARM64 `cbnz` guard and patches it to `NOP` (skipping cleanly on OTAs without the wrapper).
   - **16:10 / 21:9 / 32:9 zero-black-bar aspect unlock**: Dec 14 OTA `WiredMirrorGen3` v773 hardcodes `1.77778f` (16:9) in `XrExtensions.setPreferredAspectRatio(...)`. `aurahacks-patcher dpin` structurally patches `/system_ext/framework/com.android.extensions.xr.jar` in-place (zero size change, dynamic DEX symbol lookup, strictly scoped to `com.google.android.apps.vr.wiredmirror`) to clear the hardcoded 16:9 lock, and `xr-dpin-watch` automatically resizes the `WiredMirrorGen3` task to exact `16:10`, `21:9`, `32:9`, or `16:9` bounds on every DP-In stream change.

---

## Flashing & Recovery (Both v4.0 PC-Free & Developer CLI)

### 1. Flash LT7911UXC Firmware Safely (Mac/PC USB-C Cable MUST Be Unplugged!)
Unplug the Puck↔Host USB-C cable (keep glasses plugged in) and either tap **Enhanced EDID (Recommended)** (`增强 EDID（推荐）`) → **Switch now** (`确认切换`) inside **AuraHacks → Wired display** (All-in-One Suite), or run over Wireless ADB:
```bash
adb -s <wireless-ip:port> shell 'su -c "dpin-edid flash-uw"'
```
Wait **~5–10 seconds** until it reports `firmware upgrade succeeded`, `firmware version correct: 0x4020100`, and untouched HDCP keys. Plug your video-capable USB-C cable back in!

### 2. One-Command 100% Stock Recovery
Over Wireless ADB with USB-C DP cable unplugged (or via **AuraHacks → Wired display → Standard EDID** (`原生 EDID`)):
```bash
adb -s <wireless-ip:port> shell 'su -c "dpin-edid restore-stock"'
adb -s <wireless-ip:port> reboot
```

### 3. Legacy / Developer Local Python Patcher (Preset A/B/C Testing)
```bash
python3 -m unittest discover -s dpin_ultrawide -v
python3 dpin_ultrawide/build_dpin_ultrawide.py --pull --preset C --install
```
