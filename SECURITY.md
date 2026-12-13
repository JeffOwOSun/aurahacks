# Security & Hardware Safety Policy

## Hardware Safety Scope
AuraHacks interacts with low-level Android XR hardware subsystems including:
- Bootloader (`boot_b`) and KernelSU root (`uid=0`),
- Qualcomm PMIC battery charging sysfs (`qti_battery_charger`),
- Lontium `LT7911UXC` DP-In SPI flash (`firmware_upgrade` via hardware I2C-SPI bridge), and
- Kernel `/dev/uinput` and `/dev/input/*` hooks.

### Built-In Safety Guarantees
- **Input Safety**: Running `./stop_daemon.sh` immediately releases all `EVIOCGRAB` hooks and restores stock input.
- **Boot Safety**: `kernel_build/container_build.sh` enforces the exact `35,633,664 B` fixed `AVB0` ceiling before packaging, and stock `boot_b.img.gz` can always be flashed back via fastboot (`Power + Vol-Up` → `Power + Vol-Down`).
- **LT7911UXC Safety**: `dpin_ultrawide/build_dpin_ultrawide.py` verifies stock CRC-8/CRC-64 before patching, never touches HDCP keys (`0x050000`), and `dpin-edid restore-stock` forces hardware I2C-SPI recovery (`echo 2 > firmware_upgrade`) regardless of 8051 state.
- **Network Safety**: `aura_inputd` binds strictly to `127.0.0.1:19837` (loopback only). `AuraDesk` defaults to USB `adb forward` over `127.0.0.1` so no LAN ports are required on untrusted networks.

## Reporting a Vulnerability or Hardware Safety Bug
If you discover a security vulnerability (e.g., unintended privilege escalation, network exposure, or a reproducible hardware brick / thermal / charging hazard):

1. **Please do NOT open a public issue** for exploitable security issues or severe hardware-damage bugs.
2. Use GitHub's **Private Vulnerability Reporting** (Security tab → *Report a vulnerability*) or contact the maintainer via GitHub profile.
3. Include reproduction steps, device firmware fingerprint, and suggested mitigation if known. We aim to acknowledge reports within 48 hours.
