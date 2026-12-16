# AuraHacks Changelog

All notable releases of **AuraHacks** for XREAL Aura Compute Puck (`axrpuck`) are documented here.

---

## v4.0.0 — Zero-Blob, PC-Free, Self-Healing XR Suite

### Architecture & OTA-Proof Self-Healing
- **100% Zero-Blob On-Device Patching (`aurahacks-patcher`)**: Pure freestanding ARM64 C ELF64/PIC relocator (`patcher/`) patches the Puck's own stock `libspaceflinger_jni_vulkan.so`, `lt7911_fw.bin`, `sensormodule`, and `libdisplayconfig.qti.so` directly on boot — zero proprietary binaries distributed.
- **20-Hook SpaceFlinger PIC Engine (`sf_hooks_pic.bin`)**: Decoupled `curved` (Hooks 1–4, 13–17, 19–20) + `input` (Hooks 5–12, 18) plugins with per-plugin fail-closed OTA safety.
- **PC-Free KernelSU-GXR Feed + In-App Updater**: Install or upgrade the all-in-one `AuraHacks-Suite-v4.zip` or any of the 4 standalone modules (`aura-refresh-rate-v4.zip`, `aura-dpin-ultrawide-v4.zip`, `aura-curved-panels-v4.zip`, `aura-spatial-mouse-v4.zip`) straight from inside the glasses with SHA-256 verification.
- **1-Tap OTA Root Preservation (`ota-preserve`)**: Automatically patches the inactive A/B boot slot before rebooting after a system OTA update so KernelSU Root survives without a computer.

### Display & Wired Mirroring
- **90 Hz Hardware Unlock + Live Hardware Hz Watchdog**: Unlocks 60/72/90 Hz OLED output and automatically recovers from lock-screen / Doze 60 Hz fallback, displaying true hardware panel Hz live in the app.
- **DP-In 4K60 / 16:10 / 21:9 / 32:9 + HDCP 1.4/2.2**: Single 4-lane HBR2 EDID (`2560×1600@60`, `1920×1200@90`, `3440×1440@60/90`, `3840×1080@60`, `3840×2160@60`) with safe in-app hardware EDID flash and 1-tap restore. Includes Dec 14 OTA `WiredMirrorGen3` v773 fixes: structural `com.qti.chi.override.so` `CbYCrY_422_I -> RAW8` patch (restores `3840×1080` 32:9 without `-38 ENOSYS`), in-place `com.android.extensions.xr.jar` aspect-ratio unlock (removes hardcoded 16:9 lock), and event-driven `xr-dpin-watch` auto-resizing (zero black bars on 16:10 and true ultrawide 21:9/32:9 windows).
- **Curved Spatial Panels & Crisp 4K Supersampling**: Live 1000R–3000R curvature, curved resize handles, per-window curvature overrides, and crisp supersampling.
- **WiredMirror Native USB HID Desktop Control + Auto Cursor Hide**: Aim and click on your Mac/PC desktop directly from the glasses via USB-C `/dev/hidg0` while automatically hiding the duplicate Android hand cursor over the mirrored window.

### Spatial Input, Gestures & Horizon-Style Ergonomics
- **3DoF Absolute Spatial Laser Pointer**: Wrist-level auto-fading laser beam, 1€ adaptive stabilization, Auto-Sleep when flat/idle, smooth inertial touchpad scrolling, Top-Pill direct window dragging, and Wrist-Twist drag depth control.
- **Near-Field 2-Finger Direct Poke & Thumb-Tuck Laser Auto-Off**: Tap close windows directly with your fingertips; tucking your thumb automatically suppresses the hand pinch laser so near-field typing feels clean.
- **Larger Ergonomic Swype Keyboard**: Wider, eye-level floating virtual keyboard with continuous swipe-typing support.
- **6DoF Double-Clap Hand-Tracking Mute**: Tuned flat-palm double-clap (`10.5 cm` rebound, `7.2 cm` contact, Clap-1 haptic confirmation tick) to instantly pause/resume hand tracking while eating or typing.
- **Native-Style 3-Ring Temple HUD & Android XR Native UI v1.5**: Minimal 3-ring Brightness / Dimming (5-level) / Volume HUD, full English + Simplified Chinese (`EN`/`中文`) i18n, and beginner-friendly Quick Start onboarding inside the app.
