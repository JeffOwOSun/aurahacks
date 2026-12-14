/*
 * AuraHacks SpaceFlinger Native Hooks v4.0 (ARM64 freestanding Position-Independent ELF64)
 *
 * Precompiled once as 100% Position-Independent ARM64 machine code (`sf_hooks_pic.bin`)
 * with zero hardcoded virtual addresses and zero GOT/.data/ABS64 relocations.
 * Loaded by on-device `aurahacks-patcher sf` into an appended 24 KB RX PT_LOAD at any
 * 4KB-aligned `cave_va` with 8 KB zero-initialized RW .bss at `bss_va = cave_va - 0x2000`
 * (extending stock RW PT_LOAD[3] p_memsz) in /system_ext/lib64/libspaceflinger_jni_vulkan.so.
 *
 * Modular plugin split (zero cross-plugin dependencies):
 *   - sf_core.h          : shared ABI header, 45 trampolines, BaseView cache, property/node helpers
 *   - sf_plugin_curved.c : Feature 3 `aura-curved-panels` (Hooks 1-4 & 13-17)
 *   - sf_plugin_input.c  : Feature 4 `aura-spatial-mouse` (Hooks 5-12)
 *
 * Runtime Android system properties in `debug.aurahacks.*` (u:object_r:debug_prop:s0,
 * natively readable by com.android.systemui `platform_app` under Enforcing SELinux):
 *   debug.aurahacks.panel_ver    (int)   : monotonic config generation counter
 *   debug.aurahacks.panel_ss     (float) : 2D precomposition supersampling multiplier (1.0..3.0)
 *   debug.aurahacks.curve_str    (float) : global wrap strength % (0 = flat, 100 = R == D, max 150)
 *   debug.aurahacks.curve_asp    (float) : minimum aspect ratio for Auto mode (1.85 / 1.50 / 0)
 *   debug.aurahacks.curve_ov     (str)   : per-window overrides "taskId:strength,..."
 *   debug.aurahacks.curve_ov2    (str)   : optional overflow per-window overrides
 *   debug.aurahacks.hand_muted   (str)   : "1" mutes hand tracking/glow/gnav, "0" enables
 *   debug.aurahacks.clap_toggle  (str)   : "1" enables 26-joint 6DoF double-clap, "3" triple, "0" off
 *   debug.aurahacks.wm_task      (int)   : WiredMirror taskId for USB HID forwarding (UDP 19838)
 *   debug.aurahacks.fov_clamp    (int)   : 1 = real optical FOV soft leash + 2D overshoot calibration
 *   debug.aurahacks.fov_scale    (int)   : optical FOV clamp scale % (55..115, default 88)
 *   debug.aurahacks.laser_mode   (int)   : 1 = unified absolute 3DoF laser + auto-sleep + touch swipe
 *   debug.aurahacks.laser_beam   (int)   : 1 = proximal fading 3D Vulkan laser tail
 *   debug.aurahacks.laser_sens   (float) : Angular sensitivity multiplier 0.40..2.50 (default 1.0)
 *
 * Build flags:
 *   - Default: builds unified v4.0 PIC blob containing both `curved` and `input` plugins.
 *   - `-DSF_ENABLE_CURVED=1 -DSF_ENABLE_INPUT=0` / `-DSF_ENABLE_CURVED=0 -DSF_ENABLE_INPUT=1`:
 *     optional single-plugin compilation for strict compile-time & relocation isolation audits.
 *   - `-DSF_LEGACY_FIXED_VA`: legacy v3.4 fixed-VA `--defsym` build mode.
 */

#ifndef SF_ENABLE_CURVED
#define SF_ENABLE_CURVED 1
#endif

#ifndef SF_ENABLE_INPUT
#define SF_ENABLE_INPUT 1
#endif

#include "sf_core.h"

#if SF_ENABLE_CURVED
#include "sf_plugin_curved.c"
#endif

#if SF_ENABLE_INPUT
#include "sf_plugin_input.c"
#endif
