# `aurahacks-patcher` — Unified Pure-C ARM64 On-Device Self-Healing Patcher

Single dependency-free ARM64 C11 binary (~138 KB) bundled inside `AuraHacks-Suite-v4.zip` and each standalone v4 KernelSU module. Runs automatically in `post-fs-data.sh` on boot (with fingerprint caching and fail-closed isolation) so users **never need a PC, Python, or Android NDK** to install AuraHacks or survive Android XR OTA updates.

## Subcommands

| Subcommand | Subsystem | What It Patches Safely On-Device |
|---|---|---|
| `aurahacks-patcher sf` | SpaceFlinger v4.0 PIC (`curved`, `input`, or `curved,input`) | Relocates `sf_hooks_pic.bin` (48 KB RX cave, 16 KB RW `.bss`, 58 dynamically resolved PLT/dynsym trampolines, 20 hooks, 16 binary ABI checks, Abseil `lts_*` wildcard & section-stripped `PT_DYNAMIC` fallback) onto stock `libspaceflinger_jni_vulkan.so`. Automatic single-plugin fallback on partial OTA drift. |
| `aurahacks-patcher dpin` | Wired Display DP-In (Preset A/B/C) | Patches LT7911UXC 8051 firmware (4-lane HBR2 + 6-mode EDID), expands CamX `sensormodule` (3 → 6 modes + recomputed `ParserCRC64`), updates `com.qti.chiusecaseselector.so` (`maxWidth=8192`), and generates `camxoverridesettings.txt`. |
| `aurahacks-patcher hz` | Global 60 / 72 / 90 Hz Unlock | Patches `surfaceflinger`, `libsurfaceflinger.so`, and `runtime_policy_config.json` dynamically across OTAs. |
| `aurahacks-patcher ota-prepare` | OTA Boot Guardian | Reads inactive slot boot image (`boot_a`/`boot_b`), preserves dual-offset `AVB0` + `AVBf` footers, writes backup under `/data/adb/aurahacks/backups/`, and implants KernelSU cleanly with `BLKROSET` UFS safety. |
| `aurahacks-patcher all` | Unified Suite Driver | Runs enabled modules (`--modules hz,dpin,curved,input`) with strict per-module isolation and emits machine-readable `status.json`. |

## Build & Verify Locally

```bash
# Compile host + ARM64 binaries (-std=c11 -O3 -Wall -Wextra -Werror)
make -C patcher all

# Run full 7-stage SpaceFlinger relocator + fail-closed test suite
bash patcher/test_sf_patcher_c.sh

# Run DP-In / Hz / OTA Boot Guardian C unit tests
make -C patcher test
```
