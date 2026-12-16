# AuraHacks v4.0 — Beginner Step-by-Step Setup Guide

> **Never opened Terminal before? Never heard of ADB, KernelSU, or EDID? You are in the right place.**
> This guide holds your hand through every cable, button press, Mac/Windows popup, and troubleshooting step so you can safely unlock your **XREAL Aura + Compute Puck** without bricking anything.

---

## Table of Contents

1. [Part 0 — Know Your Hardware & Cables (Read This First!)](#part-0--know-your-hardware--cables-read-this-first)
2. [Part 1 — Pick Your Path (Path 1 / Path 2 / Path 3)](#part-1--pick-your-path-path-1--path-2--path-3)
3. [Part 2 — Turn On Developer Options & USB Debugging on Your Glasses](#part-2--turn-on-developer-options--usb-debugging-on-your-glasses)
4. [Part 3 — Install `adb` on Your Computer (Mac / Windows / Linux)](#part-3--install-adb-on-your-computer-mac--windows--linux)
5. [Part 4 — Path 1: 2-Minute No-Root Install (Safest Starting Point)](#part-4--path-1-2-minute-no-root-install-safest-starting-point)
6. [Part 5 — Path 3: First-Time Root & PC-Free v4 Suite](#part-5--path-3-first-time-root--pc-free-v4-suite)
7. [Part 6 — Your First 5 Minutes Wearing the Glasses (Features & Gestures)](#part-6--your-first-5-minutes-wearing-the-glasses-features--gestures)
8. [Part 7 — Surviving Official System Updates (OTA) Without a Computer](#part-7--surviving-official-system-updates-ota-without-a-computer)
9. [Part 8 — Troubleshooting, Uninstall & Emergency Rescue](#part-8--troubleshooting-uninstall--emergency-rescue)
10. [Part 9 — Plain-English Glossary](#part-9--plain-english-glossary)

---

## Part 0 — Know Your Hardware & Cables (Read This First!)

### 1. The #1 Mistake: Do NOT Use the Stock Cable for Mac/PC Video!
The USB-C cable that came in your XREAL Aura box is **charge-only** (USB 2.0).
- It can charge the Puck and sometimes carry basic ADB commands, **but it will NEVER output video from your Mac/PC to WiredMirror**.
- To get wired **4K60 / Ultrawide Mac/PC display + USB mouse control + fast charging** over a single cord, use a **USB-C video cable (DP Alt Mode / USB 3.2 Gen2 / USB4 / Thunderbolt 4, rated 100W or 240W 5A)**:
  - Apple Thunderbolt 4 Pro Cable (1m — softest braided cable)
  - Anker Prime TB4 40Gbps 240W (1m)
  - Hagibis USB4 240W soft braided (1m)
  - Cable Matters braided TB4 / USB4 (1m)

### 2. Identify Your Puck's Ports & Buttons
```text
          ┌─────────────────────────────┐
          │      (Touchpad Surface)     │
          │                             │
 [Vol +] ─┤                             │
 [Vol -] ─┤        XREAL Aura           │
 [Power] ─┤       Compute Puck          │
          │         (axrpuck)           │
          │   [LED Status Indicator]    │
          └──────┬───────────────┬──────┘
                 │               │
         [Glasses Port]   [Host / Charge Port]
         (Plug glasses)   (Plug Mac / PC / Charger)
```
- **Glasses Temple Buttons** (on the right glasses arm):
  - **Small action button**: Short-press cycles AuraHacks' 3-Ring HUD (`Brightness | Dimming | Volume`); **long-press (1 s)** recenters your view.
  - **`+` / `-` rocker**: Adjusts whichever ring is currently focused on the HUD.

---

## Part 1 — Pick Your Path (Path 1 / Path 2 / Path 3)

Not sure which path fits you? Pick ONE:

| Path | Who It's For | File to Download (under **Assets** on Releases) | Computer Needed? | Wipes Puck? |
|---|---|---|---|---|
| **Path 1 — No Root (2 Min)** | Want to try AuraHacks right now with **zero risk & zero wipe** | **`aurahacks-userspace-v4.0.0.zip`** | Yes, once (`adb` only) | **No** |
| **Path 2 — Already Rooted (1 Min)** | Already have **KernelSU Manager** installed on your Puck | **`AuraHacks-Suite-v4.zip`** | **No! Flash right on glasses** | **No** |
| **Path 3 — First-Time Root (~15 Min)** | Want **ALL hardware unlocks** (90 Hz, 4K60/Ultrawide, Curved 4K, Swype VKB, Mac mouse, Bypass Charging, zero-PC future updates) | Docker + `AuraHacks-Suite-v4.zip` | Yes, **once** | **Yes, once** (bootloader unlock) |

- **What works on Path 1 (No Root)**:
  - ✅ **3DoF Air Mouse / Spatial Pointer** (software pointing) + **Auto-Sleep on rest**
  - ✅ **Improved Touchpad** (smooth scrolling, palm rejection, force-press / 2-finger tap right-click)
  - ✅ **Minimal 3-Ring Temple HUD** (Brightness, 5-level Electrochromic Dimming, Volume)
  - ✅ **Hand-Gesture Mute** (via Quick Settings tile or AuraHacks app)
  - *Catch*: Android stops background shell services when you fully reboot the Puck — just plug in and re-run `install_prebuilt.sh` once after a reboot (or rebooting is also an instant 100% stock undo!).
- **What Path 2 & Path 3 (KernelSU Root + `AuraHacks-Suite-v4.zip`) add on top**:
  - 🔒 **90 Hz Global Refresh Rate** + 3-second hardware drift watchdog (no 72 Hz flicker!)
  - 🔒 **4K60 / 16:10 / 21:9 / 32:9 Native Wired Display** (zero Mac/PC software)
  - 🔒 **Curved Spatial Panels (0–150%) & 2×–4K Crisp Text Supersampling** + curved resize handles
  - 🔒 **Top-Pill Direct Window Drag** + **Wrist-Twist drag distance**
  - 🔒 **Near-Field 2-Finger Direct Poke (0.32 m)** + **Thumb-Tuck hand laser auto-off**
  - 🔒 **1.35× Larger, Higher Virtual Keyboard + Gboard Swype**
  - 🔒 **26-Joint 6DoF Double-Clap hand mute** (with Clap-1 vibration tick)
  - 🔒 **WiredMirror Native USB Mouse Control** (zero Mac/PC software + hides duplicate Android cursor!)
  - 🔒 **Hardware Bypass Charging**, **3-Layer Multi-Video Audio**, **HV-LRA Haptics**, **Permanent Boot Auto-Start**, & **PC-Free OTA Survival**!

> **Already rooted (Path 2)?** Jump straight to **[Step 5.4 — Flash `AuraHacks-Suite-v4.zip`](#step-54--flash-aurahacks-suite-v4zip-path-2--path-3--zero-pc-needed)**!

---

## Part 2 — Turn On Developer Options & USB Debugging on Your Glasses

Put on your XREAL Aura glasses and follow these exact clicks:

1. Open **Settings** (or **设置**) on the glasses.
2. Scroll down to **About device** (or **关于设备**).
3. Find **Build number** (or **版本号**) and tap/pinch it **7 times quickly** until you see *"You are now a developer!"* (enter your PIN if asked).
4. Go back one screen to **Settings → System → Developer options** (or **系统 → 开发者选项**).
5. Turn **ON** **USB debugging** (or **USB 调试**).
6. *(Only if you plan to do **Path 3 First-Time Root**)*: Also turn **ON** **OEM unlocking** (or **OEM 解锁**), and turn **OFF** **Automatic system updates** (or **自动系统更新**) so the Puck never silently reboots into an OTA before you tap Preserve Root.

> **Path 1 USB Users: SKIP Wireless Debugging!** You do **not** need Wireless Debugging for USB setup — move straight to Part 3. *(Wireless ADB instructions are in [Part 6.3](#wireless-adb-optional-only-if-flashing-edid-via-cli) if you ever want them later.)*

---

## Part 3 — Install `adb` on Your Computer (Mac / Windows / Linux)

You only need Google's tiny free `adb` tool (no huge Android Studio download required!).

### macOS (Direct 2-Click Official Download — Recommended for Beginners)
1. Click to download Google's official **[SDK Platform-Tools for Mac](https://dl.google.com/android/repository/platform-tools-latest-darwin.zip)**.
   - *(Safari automatically unzips it into a folder named `platform-tools` in `Downloads`. On Chrome, double-click `platform-tools-latest-darwin.zip` in `Downloads` to unzip it.)*
2. Open the **Terminal** app (`Cmd + Space`, type `Terminal`, press **Return**).
3. Copy and paste this block into Terminal and press **Return** *(this unblocks macOS Gatekeeper so Mac doesn't complain `"adb cannot be opened because the developer cannot be verified"`, and adds `adb` to your Terminal)*:
   ```bash
   xattr -dr com.apple.quarantine ~/Downloads/platform-tools 2>/dev/null || true
   export PATH="$HOME/Downloads/platform-tools:$PATH"
   ```
   - *(If macOS pops up **"Terminal would like to access files in your Downloads folder"**, click **Allow**!)*
   - *(Already use Homebrew? You can just run `brew install android-platform-tools` instead!)*

### Windows (Git Bash — Required; Do NOT Use PowerShell)
1. Install **[Git for Windows](https://git-scm.com/downloads/win)** (free — includes **Git Bash**, which runs `.sh` scripts natively).
2. Download Google's official **[SDK Platform-Tools for Windows](https://dl.google.com/android/repository/platform-tools-latest-windows.zip)** and extract it to `C:\platform-tools`.
3. Open **Git Bash** (from the Start menu — **not** PowerShell or `cmd.exe`), and run:
   ```bash
   export PATH="/c/platform-tools:$PATH"
   ```
   *(Planning Path 3 Root on Windows? If `fastboot devices` shows blank later, install the official [Google USB Driver](https://developer.android.com/studio/run/win-usb) in Device Manager.)*

### Linux (Ubuntu / Debian)
```bash
sudo apt update && sudo apt install -y adb fastboot
```

### Verify Your Puck Is Connected!
Plug your Puck's **Host / Charging Port** into your computer with a **data-capable USB-C cable** (keep your glasses plugged into the Glasses Port and powered ON!).
- *(Apple Silicon Mac popup: If macOS asks **"Allow accessory to connect?"**, click **Allow**!)*

Now run:
```bash
adb devices -l
```
*(The very first time you run `adb`, seeing `* daemon not running; starting now at tcp:5037` and `* daemon started successfully` is 100% normal!)*

What you will see next:
- **`<serial>  device ... device:axrpuck`** → **SUCCESS!** Move to Part 4 (Path 1) or Part 5 (Path 3).
- **`<serial>  unauthorized`** → **Put on the glasses!** There is an **"Allow USB debugging?"** popup showing a string of letters/numbers (`RSA key fingerprint`). That's normal — check **"Always allow from this computer"** and tap **Allow**, then run `adb devices -l` again.
- **Empty list (nothing under `List of devices attached`)** → Wake the Puck screen, double-check **USB debugging** is ON, make sure you're plugged into the **Host / Charging Port**, and try a different USB-C cable (some charge-only cables lack data wires!).

---

## Part 4 — Path 1: 2-Minute No-Root Install (Safest Starting Point)

1. Open **[AuraHacks GitHub Releases](https://github.com/JeffOwOSun/aurahacks/releases)** in your computer's browser.
2. Scroll to the bottom of the latest release, click **Assets** to expand the file list, and click **`aurahacks-userspace-v4.0.0.zip`** to download it.
   > ⚠️ **Download Check**: Make sure the filename starts with **`aurahacks-userspace-`**. Do **NOT** click `Source code (zip)` and do **NOT** download `AuraHacks-Suite-v4.zip` for Path 1!
3. Copy and paste this single line into **Terminal** (Mac/Linux) or **Git Bash** (Windows) and press **Return**:
   ```bash
   cd ~/Downloads && ([ -d aurahacks-userspace-* ] || unzip -o aurahacks-userspace-*.zip) && cd aurahacks-userspace-* && bash install_prebuilt.sh
   ```
   *(This works automatically whether Safari auto-unzipped the folder or Chrome kept the `.zip` file, and auto-detects `~/Downloads/platform-tools/adb` even in a fresh Terminal window!)*
4. Wait ~5 seconds until you see:
   ```text
   Done! AuraHacks is live on your XREAL Aura Puck.
   You can safely unplug the USB-C cable now!
   ```
5. **You can safely unplug the USB-C cable now!** Put on your glasses — the **AuraHacks** app opens automatically (with a 5-gesture Quick Start card right at the top!). Jump straight to **[Part 6 — Your First 5 Minutes](#part-6--your-first-5-minutes-wearing-the-glasses-features--gestures)**.

> **Good to Know for Path 1 (No-Root)**:
> - If you ever **reboot** the Puck, Android stops the No-Root background service automatically. Just plug into your computer and run that same 1-liner again (or enjoy rebooting as an instant 100% stock undo!).
> - Root-only toggles on the **Quick toggles** page are clearly labeled **`Requires Root ·`** in No-Root mode so you always know which features work right away vs. which unlock in Path 3.

---

## Part 5 — Path 3: First-Time Root & PC-Free v4 Suite

> **Already have KernelSU Root installed (Path 2)?** Skip Steps 5.1–5.3 and jump straight to **[Step 5.4 — Flash `AuraHacks-Suite-v4.zip`](#step-54--flash-aurahacks-suite-v4zip-path-2--path-3--zero-pc-needed)**!

> ⚠️ **Important Warning Before Unlocking Bootloader**: Step 5.2 **factory-resets your Puck** (erases installed apps and accounts, just like setting up a brand-new phone). Charge your Puck above 50% and back up anything you care about first. You only ever do this **once**.

### Step 5.1 — Check Kernel Compatibility (KMI Safety Check) & Build Boot Image

Because AuraHacks never redistributes proprietary kernel binaries, your computer compiles the KernelSU root boot image cleanly from official open-source recipes using **[Docker Desktop](https://www.docker.com/products/docker-desktop/)** (install and start Docker Desktop first; allocate at least **8 GB RAM** in Docker Desktop settings).

1. **Check your Puck's kernel version (KMI) and active boot slot (`_a` or `_b`)**:
   ```bash
   adb shell 'uname -r; getprop ro.build.fingerprint; getprop ro.boot.slot_suffix'
   ```
   - **KMI Safety Rule**: Confirm the first line (`uname -r`) starts with **`6.1.162-android14-11`** *(this covers stock O5 and the Dec 14 OTA)*. **STOP and check [GitHub Issues](https://github.com/JeffOwOSun/aurahacks/issues) if your `uname -r` shows a different kernel version (e.g. `6.6.x`)** — flashing a mismatched kernel will not boot!
   - **Write down your slot letter** from the last line: **`a`** (if it printed `_a`) or **`b`** (if it printed `_b`).
2. **Clone AuraHacks and build `boot-ksu-avb.img`** *(always stay in the `aurahacks` root folder! Takes ~5–10 min on Apple Silicon Mac; ~20–40 min on Intel Mac / Windows / Linux x86_64 due to ARM64 QEMU emulation)*:
   ```bash
   git clone https://github.com/JeffOwOSun/aurahacks.git
   cd aurahacks
   ./kernel_build/build_ksu_boot.sh
   ```
   When it finishes, you will have `kernel_build/boot-ksu-avb.img` and `kernel_build/KernelSU_v3.3.1_32680-release.apk` right inside `aurahacks/kernel_build/`.

### Step 5.2 — Unlock the Bootloader & Blind Factory Reset (One-Time Only)

1. Confirm **OEM unlocking** is turned **ON** in the glasses under **Settings → System → Developer options**.
2. **Block 1 — Reboot Puck into fastboot mode**:
   ```bash
   adb shell 'input keyevent KEYCODE_WAKEUP && reboot bootloader'
   ```
   **WAIT ~5 seconds** until the Puck LED blinks **PURPLE**, then check `fastboot devices` lists your Puck.
3. **Block 2 — Unlock bootloader & reboot** *(set `SLOT=a` if Step 5.1 printed `_a`!)*:
   ```bash
   SLOT=b   # <-- CHANGE TO SLOT=a IF STEP 5.1 PRINTED _a !
   fastboot devices
   fastboot flashing unlock
   fastboot --set-active=$SLOT
   fastboot reboot
   ```
4. **DO NOT PANIC — Expected Headless Blind Factory Reset**:
   After unlocking, Android cannot read the old encrypted storage and boots into headless Recovery (**the glasses stay completely black — this is 100% normal!**).
   - **Wait 3 to 5 minutes** patiently until the Puck LED settles into a **steady blinking white light**.
   - Press this exact 4-button sequence on the **Puck's physical side buttons** (pause ~1 second between each press):
     1. Press **Volume Down** once *(selects "Factory data reset")*
     2. Press **Power** once *(confirms)*
     3. Press **Volume Down** once *(selects "Yes — wipe data")*
     4. Press **Power** once *(confirms & reboots)*
   - Wait ~2 minutes. The glasses will wake up to the normal XREAL Aura welcome setup screen!
5. Complete the normal XREAL Aura setup wizard, then repeat **[Part 2](#part-2--turn-on-developer-options--usb-debugging-on-your-glasses)** to turn **USB debugging** back ON (and turn **Automatic system updates** OFF).

### Step 5.3 — Flash KernelSU & Grant Root Permission

Make sure your Terminal is still inside the `aurahacks` folder (the one that contains `kernel_build/`):

1. **Block 1 — Reboot into fastboot mode**:
   ```bash
   adb shell 'input keyevent KEYCODE_WAKEUP && reboot bootloader'
   ```
   **WAIT ~5 seconds** until the Puck LED blinks **PURPLE**.
2. **Block 2 — Flash KernelSU boot image & reboot** *(use the same `SLOT` letter from Step 5.1!)*:
   ```bash
   SLOT=b   # <-- CHANGE TO SLOT=a IF STEP 5.1 PRINTED _a !
   fastboot --set-active=$SLOT
   fastboot flash boot_$SLOT kernel_build/boot-ksu-avb.img
   fastboot reboot
   ```
   **WAIT ~60 seconds** until the glasses finish booting and you unlock the PIN!
3. **Block 3 — Install KernelSU Manager**:
   ```bash
   adb install -r kernel_build/KernelSU_v3.3.1_32680-release.apk
   ```
4. **Grant Root to Shell (Important: Hidden Under "Show system apps"!)**:
   - Put on the glasses and open the **KernelSU** app.
   - Tap the **Superuser** (shield) tab at the bottom.
   - Tap the **`⋮` (three-dot menu)** in the top-right corner and check **Show system apps** *(otherwise `Shell` is hidden!)*.
   - Find **Shell** (`com.android.shell`) and toggle it **ON**.
5. **Verify Root works** on your computer:
   ```bash
   adb shell 'su -c id'
   ```
   It MUST print `uid=0(root)`.
6. *(Optional convenience)* Enable persistent root ADB:
   ```bash
   adb shell 'su -c "/data/adb/ksud feature set adb_root 1 && /data/adb/ksud feature save"'
   ```

### Step 5.4 — Flash `AuraHacks-Suite-v4.zip` (Path 2 & Path 3 · Zero PC Needed!)

From here on, **you never need a computer again** for AuraHacks installs, updates, or official Android XR OTAs!

1. On your glasses, open **Chrome** and visit **[github.com/JeffOwOSun/aurahacks/releases](https://github.com/JeffOwOSun/aurahacks/releases)**.
2. Expand **Assets** at the bottom of the latest release and download **`AuraHacks-Suite-v4.zip`** *(All-in-One Suite — recommended for 99% of rooted users)*.
   > ⚠️ **Never flash `aurahacks-userspace-v4.0.0.zip` in KernelSU Manager** — that ZIP is for No-Root computers only!
   > *(Prefer copying from your PC? Run `adb push AuraHacks-Suite-v4.zip /sdcard/Download/`.)*
   > *(Upgrading from standalone v4 modules or older legacy modules? `AuraHacks-Suite-v4.zip` automatically disables them cleanly so there are zero conflicts!)*
3. Open **KernelSU Manager** → **Modules** tab → **Install** → pick **`AuraHacks-Suite-v4.zip`**.
4. Wait ~10 seconds until it says **Done**, then tap **Reboot**.
5. On that first boot, AuraHacks' built-in on-device `aurahacks-patcher` automatically:
   - Patches `surfaceflinger` for **60 / 72 / 90 Hz** refresh rates,
   - Patches `libspaceflinger_jni_vulkan.so` in-memory via bind-mount with all **20 v4.0 hooks** (Curved 4K, 3D Laser, Swype VKB, Near-Field Direct Poke, Thumb-Tuck Laser Off, WiredMirror Cursor Hide, Double-Clap),
   - Stages the **4K60 / Ultrawide DP-In** CamX modes,
   - Installs/updates **`AuraHacks.apk`**, starts **`aura_inputd`**, grants all Android XR overlay & accessibility permissions, adds Quick Settings tiles, and enables 3-layer multi-video audio + bypass charging!

---

## Part 6 — Your First 5 Minutes Wearing the Glasses (Features & Gestures)

Open the **AuraHacks** app on your glasses! If any banner appears at the top of **Quick toggles** (`快捷开关`), tap **Grant permissions** (`一键授权`) once so all HUD overlays work everywhere.

### 1. Switch Language (`English` / `简体中文`) — ✅ Works on No-Root & Root
Go to **System** (`系统与守护`) → **App language** (`应用显示语言`) and pick **Follow system** (`跟随系统`) / **English** / **简体中文** — updates immediately across the whole app, overlays, and Quick Settings tiles!

### 2. Verify 90 Hz Smooth Display (Zero Flicker) — 🔒 Requires Root (Path 2/3)
- Go to **Quick toggles** (`快捷开关`) and turn **90 Hz high refresh rate** (`90 Hz 高刷输出`) **ON** — or choose **Auto / 60 Hz / 72 Hz / 90 Hz** in the **Refresh rate** (`刷新率`) tab.
- AuraHacks v4.0 runs a live **3-second hardware watchdog**: even if unlocking your PIN or a SystemUI reload tries to drop the glasses back to `72 Hz`, AuraHacks reads the true hardware refresh rate and automatically re-locks `90 Hz` (and shows an amber warning if hardware ever drifts!).

### 3. Activate 4K60 / 16:10 / Ultrawide Wired Display (One-Time Flash) — 🔒 Requires Root (Path 2/3)
After flashing `AuraHacks-Suite-v4.zip` and rebooting, there is **one safe ~5–10 second step** to write the 4-lane HBR2 resolution list (EDID) into the Puck's display bridge chip:
1. **Unplug the USB-C cable between your Mac/PC and Puck** *(keep your glasses plugged in! The hardware driver blocks flashing while a computer video cable is attached for safety).*
2. Open **AuraHacks → Wired display** (`有线显示`), tap **Enhanced EDID (Recommended)** (`增强 EDID（推荐）`), and tap **Switch now** (`确认切换`).
   *(Using standalone `aura-dpin-ultrawide-v4.zip` without the Suite app? Run `adb -s <wireless-ip:port> shell 'su -c "dpin-edid flash-uw"'` over Wireless ADB instead.)*
3. Wait **~5–10 seconds** until it confirms success.
4. Plug your **video-capable USB-C cable** back into your Mac/PC and open **WiredMirror**:
   - On macOS, open **System Settings → Displays → select AXR Puck UW → Show all resolutions** to pick **`2560×1600 @ 60 Hz`** (16:10 native), **`3440×1440 @ 90 Hz`** (21:9 ultrawide), **`3840×2160 @ 60 Hz`** (4K / `1920×1080` 2× Retina HiDPI), or **`3840×1080 @ 60 Hz`** (32:9).
   - *(Optional zero-install Mac Terminal shortcut if you cloned the repo)*:
     ```bash
     ./tools/aura-display 16:10       # 2560×1600 @ 60Hz (matches glasses ratio!)
     ./tools/aura-display 21:9-90     # 3440×1440 @ 90Hz ultrawide
     ./tools/aura-display 4k-hidpi    # Crisp 2x Retina 4K backing
     ./tools/aura-display 32:9        # 3840×1080 @ 60Hz super-ultrawide
     ```
     *(No repo clone? Run it directly via `curl -fsSL https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/tools/aura-display | python3 - 16:10`!)*

<details>
<summary id="wireless-adb-optional-only-if-flashing-edid-via-cli"><strong>Optional: How to Pair Wireless ADB Without Getting Tripped Up (Port Trap!)</strong></summary>

You only need Wireless ADB if you want to run `adb` commands while the computer USB-C cable is unplugged (for example, CLI `dpin-edid` recovery). Android shows **two DIFFERENT port numbers** — almost everyone mixes them up the first time:
1. On your glasses, go to **Settings → System → Developer options**, turn **Wireless debugging** **ON**, then **tap the words "Wireless debugging"** to open its detail page.
2. Note the **IP address & Port** at the top of that page (example: `192.168.1.50:38421`) — that is your **CONNECTION port**.
3. Tap **Pair device with pairing code** — a popup shows a **6-digit code** and a **DIFFERENT PAIRING port** (example: `192.168.1.50:44793`).
4. On your computer, run **pair** with the popup's port first, then **connect** with the main page's port:
   ```bash
   adb pair 192.168.1.50:44793      # Enter the 6-digit code when asked
   adb connect 192.168.1.50:38421   # Use the port from the Wireless debugging main page!
   ```
</details>

### 4. Control Your Mac/PC Directly Inside the Glasses (Zero Host Software!) — 🔒 Requires Root (Path 2/3)
1. Go to **AuraHacks → Wired display** (`有线显示`) and turn **Control computer from glasses** (`用眼镜直接控制电脑鼠标`) **ON**.
2. **Mac users (first time only)**: Look at your Mac screen for Apple's popup *"Allow accessory to connect?"* and click **Allow**.
3. Watch the live status line right below the toggle — wait ~1 second while AuraHacks runs its automatic optical screen lock. Now clicking/scrolling with your **Air Mouse** or **pinching with your hands** directly controls your Mac/PC!
4. **Clean Single Cursor**: Whenever your Air Mouse hovers over WiredMirror, AuraHacks automatically hides Android's duplicate static hand cursor so you only see your crisp Mac/PC cursor (and restores Android's cursor instantly on resize corners or other Android apps!).
5. Rearranged your Mac monitors? Just tap **Relock screen** (`重新锁定当前屏幕`) once.

### 5. Curve Windows & Sharpen 4K Text — 🔒 Requires Root (Path 2/3)
- Open **AuraHacks → Curved panels** (`曲面与锐度`) to adjust **Wrap strength** (`弯曲强度`, `0–150%`), **Window text sharpness** (`窗口文字锐度`, `2.0× Rec.` recommended for crisp code/text), and **Per-window overrides** (`单窗口独立设置` — set any app to Auto, Flat, or Custom %, or Follow mode).
- Tip: Open the Android XR **Quick Settings → Curved Panels** (`曲面与锐度`) tile anytime to pop open a **draggable floating sheet** right over your apps (double-tap its top bar to re-center).

### 6. Larger Swype Keyboard & 2-Finger Direct Touch — 🔒 Requires Root (Path 2/3)
- Enabled automatically! The Android XR Virtual Keyboard is **1.35× larger, lifted +10 cm higher, pulled 8 cm closer**, and supports **Gboard Swype glide typing** via Air Mouse drag or pinch. Customize in **Pointer & touch** (`指针与触控`) → **Virtual keyboard & Swype**.
- **Near-Field 2-Finger Direct Poke**: Pull any window close (down to **32 cm**) and poke keys/buttons directly with both index fingers! **Tuck your thumb inward** while pointing with your index finger and AuraHacks automatically turns OFF the distracting far-field hand laser (open your thumb to pinch far windows and the laser comes right back!).

### 7. Everyday Gesture & Control Cheat Sheet

| Want to Do This... | Works On | Do This Gesture / Control |
|---|:---:|---|
| **Point & click with the Puck (Air Mouse)** | ✅ Both *(3D laser beam requires Root)* | Hold Puck naturally at waist height — tap touchpad to left-click. On Root, a fading 3D laser beam appears (leaving a clear gap before text) and **overshooting the lens edge** auto-calibrates! |
| **Put the Puck down without stealing hand gestures** | ✅ Both | Just set the Puck flat on a desk or stop moving it — **Auto-sleep on rest** (`平放与静置自动休眠`, ON by default) pauses Air Mouse cleanly so hand gestures take over. *(Want vertical/pocket auto-lock while walking too? Enable **Pointer & touch → Advanced pointing → Vertical & pocket auto-lock**.)* |
| **Right-click with Air Mouse** | ✅ Both | **Firm press** on the Puck touchpad (Z-axis force), OR **2-finger tap**, OR **stationary long-press**. *(Calibrate force pressure under **Pointer & touch**!)* |
| **Zoom web pages / desktop** | ✅ Both | **Hold firm press** on the Puck touchpad and **twist your wrist** left/right (`Force-press wrist zoom`). |
| **Scroll smoothly like a touchscreen** | ✅ Both | Slide your finger directly on the Puck touchpad (native 90 Hz touch-swipe with smooth inertia; auto-switches to smooth wheel over WiredMirror!). |
| **Move any window easily (no tiny bottom bar!)** | 🔒 Root | Simply click/pinch and **drag the small pill at the TOP of any window**! Quick tap still expands the pill menu normally. |
| **Push / pull a window closer or farther while dragging** | 🔒 Root | **Twist your wrist (roll the Puck)** left/right while dragging a window! |
| **Type faster & poke near windows with 2 fingers** | 🔒 Root | Pull any window close (down to **32 cm**) and poke with both index fingers. **Tuck your thumb inward** to auto-hide the hand laser while poking! |
| **Mute / unmute hand tracking anywhere (eating, typing)** | 🔒 Root *(manual toggle works on No-Root)* | Hold both flat palms facing each other vertically and **Double-Clap** briskly (`~0.3–0.8 s` apart). Feel a **soft tick on Clap 1** and a **click + floating banner on Clap 2**! Double-clap again anytime to resume. |
| **Adjust Brightness, 5-Level Dimming, or Volume** | ✅ Both | Short-press the **small temple button** on the glasses arm to pop forward Brightness, 5-Level Electrochromic Dimming (`10–90%`), or Volume rings; press **`+` / `-`** to adjust. **Long-press (1 s)** the small button to Recenter. |
| **Curve screens & sharpen 4K text on the fly** | 🔒 Root | Open Quick Settings → **Curved Panels** (`曲面与锐度`) tile — drag freely anywhere in your view (double-tap header to re-center). |

---

## Part 7 — Surviving Official System Updates (OTA) Without a Computer

*(Applies to Path 2 & Path 3 Rooted Users)*

### Before Any OTA Arrives (One-Time Good Habit)
In your glasses under **Settings → System → Developer options**, turn **OFF** **Automatic system updates** (`自动系统更新`). That guarantees Android XR never silently reboots into a new update overnight before you tap **Preserve Root & prepare**.

### When an Official XREAL / Google Update Arrives
1. Let the system download and install the OTA in **Settings → System → System update**, then **STOP when it shows "Restart now" — DO NOT tap Restart yet!**
2. Open **AuraHacks → System** (`系统与守护`) → **System update Root guard** (`系统更新 Root 保护`) — you'll also see an amber banner right on **Quick toggles**!
3. Check the **Staged update** card:
   - If it says **Action needed** (`待保留 Root`, kernel compatible): tap **Preserve Root & prepare** (`保留 Root 并准备重启`) — takes ~5 seconds, backs up your stock boot image to `/data/adb/aurahacks/backups/`, and patches KernelSU onto the new slot.
   - If it says **Kernel mismatch** (`内核不兼容`): **STOP — do NOT reboot yet!** That means Google upgraded the major Android kernel version; wait for an updated `kernel_build` recipe on GitHub before installing that OTA.
4. Once it says **Root preserved** (`Root 已保留`), tap **Reboot to new system** (`重启进入新系统`)!
5. On boot, `AuraHacks-Suite` automatically detects the new system fingerprint, re-patches SpaceFlinger + 90 Hz + DP-In cleanly onto the updated binaries (or safely falls back any single drifted plugin without bootlooping), and brings you right back into your full setup — **zero PC required**!

> **What if I accidentally tapped "Restart now" before running Preserve Root?**
> Don't panic — **your data is 100% safe!** The Puck simply booted cleanly into stock (unrooted) Android XR on the updated slot. To get Root back without wiping data: just check `uname -r` (Step 5.1) and re-flash `boot-ksu-avb.img` onto your new active slot using **Step 5.3 only** (skip Step 5.2 — your bootloader is ALREADY unlocked, so zero factory reset!). Your KernelSU modules will automatically wake right back up on boot.

---

## Part 8 — Troubleshooting, Uninstall & Emergency Rescue

### "My Puck doesn't show up in `adb devices`"
1. Make sure you plugged into the Puck's **Host / Charging Port** (NOT the Glasses Port).
2. Try a different USB-C cable (many charging cables have no data wires).
3. Put on the glasses, wake the screen, and check **Settings → System → Developer options → USB debugging** is ON.
4. If it says `unauthorized`, put on the glasses and accept the **"Allow USB debugging?"** popup.
5. On macOS, if you get `"adb cannot be opened because the developer cannot be verified"`, run `xattr -dr com.apple.quarantine ~/Downloads/platform-tools`.

### "My Mac doesn't show 4K / 3440×1440 / any video on WiredMirror"
1. **Check your cable first!** The cable in the XREAL Aura box is charge-only and CANNOT carry video. Swap to a Thunderbolt 4 / USB4 / DP Alt Mode USB-C cable.
2. Make sure you completed the one-time **Enhanced EDID** switch in **AuraHacks → Wired display** with the Mac cable **unplugged** (Part 6.3).
3. On macOS, open **System Settings → Displays → select AXR Puck UW → Show all resolutions** (or run `./tools/aura-display list`).

### "The display looks flickery (feels like 72 Hz instead of 90 Hz)"
1. Open **AuraHacks → Refresh rate** (`刷新率`) — v4.0 displays your **actual live hardware refresh rate** (not just your saved setting).
2. Make sure **90 Hz** is selected and wait ~3 seconds for the hardware watchdog to enforce it. *(Note: 90 Hz unlock requires Path 2/3 KernelSU Root.)*

### "Air Mouse cursor is stuck or touchpad isn't responding!"
- **Path 1 (No-Root) Zero-PC Instant Fix**: Simply **reboot the Puck** — returns 100% stock input immediately!
- **Instant Panic Button (No Reboot, works on Both No-Root & Root)**:
  - Turn off **3DoF laser pointer** or **Pointer & touch → Touchpad advanced → Custom touchpad gestures** in the AuraHacks app, OR
  - From your downloaded `aurahacks-userspace-*` folder run `bash stop_daemon.sh`, OR run directly without any download:
    ```bash
    adb shell 'pkill -x aura_inputd || su -c "pkill -x aura_inputd"'
    ```

### "Hands are muted and I want them back right now"
- Double-clap flat palms vertically (`~0.5 s` apart — feel the tick on Clap 1!), OR open Quick Settings → tap **Hand Gestures**, OR *(Root only)* run:
  ```bash
  adb shell 'su -c "xr-panel hand on"'
  ```

### "My Mac cursor moves to the wrong monitor when using WiredMirror USB Control"
- Open **AuraHacks → Wired display** (`有线显示`) and tap **Relock screen** (`重新锁定当前屏幕`) (~1 s optical lock onto whichever Mac screen is currently displayed in WiredMirror).

### "How do I completely uninstall AuraHacks?"
- **Path 1 (No-Root)**:
  1. Reboot the Puck (stops the background service cleanly).
  2. Uninstall the **AuraHacks** app normally in **Settings → Apps → AuraHacks → Uninstall** (or run `adb uninstall com.xreal.aurahacks`). Done — 100% stock!
- **Path 2 / Path 3 (Rooted)**:
  1. *(If you flashed Enhanced EDID)*: Unplug the computer USB-C cable, open **AuraHacks → Wired display**, and tap **Standard EDID** (`原生 EDID`) → **Switch now**.
  2. Open **KernelSU Manager → Modules**, tap **Remove** on `AuraHacks-Suite` (and any standalone `aura_*` modules), and **Reboot**.
  3. Uninstall the **AuraHacks** app normally in **Settings → Apps** (or `adb uninstall com.xreal.aurahacks`).
  4. *(Optional: remove config folder)*: `adb shell 'su -c "rm -rf /data/adb/aurahacks"'`.

### "Something broke after flashing a module / Puck won't boot!" *(Root only)*
1. **KernelSU Safe Mode (Zero PC)**: Power on the Puck and press **Volume Down** repeatedly while booting — KernelSU automatically disables all modules and boots cleanly.
2. **Restore Stock SpaceFlinger or Stock Wired Display EDID**:
   ```bash
   adb shell 'su -c "xr-panel restore-stock"'
   # With Mac/PC USB-C cable UNPLUGGED (over Wireless ADB):
   adb -s <wireless-ip:port> shell 'su -c "dpin-edid restore-stock && reboot"'
   ```
3. **Restore Stock Boot Image (Full Fastboot Rescue)**:
   1. Hold **Power + Volume Up** on the Puck until the LED turns off.
   2. Immediately switch to holding **Power + Volume Down** until the LED blinks **purple** (fastboot mode).
   3. Flash back your stock boot image *(note: `stock_bins/boot_b.img` is the universal stock kernel image valid for BOTH `boot_a` and `boot_b`!)*:
      ```bash
      SLOT=b   # <-- CHANGE TO SLOT=a IF YOUR ACTIVE SLOT IS _a !
      gunzip -k -f kernel_build/xreal-aura-kernel-patches/stock_bins/boot_b.img.gz
      fastboot --set-active=$SLOT
      fastboot flash boot_$SLOT kernel_build/xreal-aura-kernel-patches/stock_bins/boot_b.img
      fastboot reboot
      ```

---

## Part 9 — Plain-English Glossary

- **Puck (`axrpuck`)**: The pocket-sized Android XR compute puck that plugs into your XREAL Aura glasses.
- **ADB (`Android Debug Bridge`)**: Google's free command-line tool that lets your Mac/PC talk to the Puck over USB or Wi-Fi.
- **Fastboot**: Android's low-level recovery/flashing mode (indicated by a **purple blinking LED** on the Puck).
- **KernelSU**: An open-source root manager for Android that loads mods ("modules") cleanly in memory without permanently modifying system partitions.
- **KMI (`Kernel Module Interface`)**: The Linux kernel version string (e.g. `6.1.162-android14-11`) printed by `uname -r`. Boot images must match your Puck's KMI.
- **WiredMirror (`WiredMirrorGen3`)**: The built-in XREAL app that displays your Mac/PC screen inside the glasses over a USB-C video cable.
- **EDID**: The list of supported resolutions (like 4K60 or 3440×1440) that the Puck advertises to your Mac/PC over DisplayPort-In (`DP-In`).
- **HDCP**: Copy-protection keys stored inside the Puck's display bridge chip so Netflix/Apple TV still play over wired display — AuraHacks never touches them.
- **SpaceFlinger**: Android XR's 3D window compositor (handles curved windows, laser beams, hand tracking, and 2-finger poking).
- **OTA (`Over-The-Air`)**: An official Android XR system software update pushed by XREAL/Google.
