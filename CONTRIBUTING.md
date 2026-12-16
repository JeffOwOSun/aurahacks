# Contributing to AuraHacks

Thank you for helping make **XREAL Aura** better for the entire community! Whether you are fixing a typo in the docs, proposing a new EDID timing preset, refining Air Mouse ergonomics, or digging into Android XR internals, your contributions are welcome.

---

## Non-Negotiable Ground Rules

1. **Zero Proprietary Vendor Binaries**: Never commit stock or patched vendor blobs (`*.bin`, `*.apk`, `*.img`, `*.ko`, `WiredMirrorGen3.apk`, `lt7911_fw.bin`, `sensormodule`, etc.). All modifications must be distributed as **reproducible open-source patchers or build scripts** that operate on files extracted from the user's own device.
2. **Hardware Safety First**: Any feature touching kernel configs, sysfs battery/charging nodes, CamX binaries, or LT7911UXC SPI flash **must** document:
   - Exact hardware bounds (e.g., 4-lane HBR2 `< 600.0 MHz` single-port MIPI ceiling / 2-lane HBR2 `<= 360.0 MHz` pixel clock for LT7911UXC @ 24bpp RGB; `Image <= 35,633,664 B` for `boot_b`),
   - Verification assertions (checksums, readback checks), and
   - A tested **1-command stock recovery path**.
3. **No Personal Data or Secrets**: Keep PRs free of hardcoded local paths, ADB serial numbers, local LAN IPs, or device HDCP keys. CI enforces an automated guard against these.

---

## Development Setup

### 1. Android App & Native Daemon (`app/`, `daemon/`)
- Requires Android SDK (`build-tools`, `platforms/android-34+`, `ndk`) and JDK 11+.
- Set `ANDROID_HOME` (or install via Homebrew `android-commandlinetools`).
- Build & test locally (no Gradle required—builds in ~2 seconds):
  ```bash
  ./build_and_install.sh
  ```
- C code (`daemon/aura_inputd.c`) must compile cleanly with `-O2 -Wall -Wextra -Werror`.

### 2. DP-In Ultrawide Patcher (`dpin_ultrawide/`)
- Requires Python 3.9+ (stdlib only—zero third-party pip packages).
- Run synthetic unit tests locally without needing a connected device:
  ```bash
  python3 -m unittest discover -s dpin_ultrawide -v
  ```
- When adding a new EDID timing preset, verify:
  - Pixel clock strictly `< 600.0 MHz` for 4-lane HBR2 Preset C (or `<= 360.0 MHz` for 2-lane HBR2 Presets A/B @ 8bpc RGB),
  - Even `HActive` (ideally divisible by 4),
  - Both 128-byte EDID block checksums equal `0 mod 256`,
  - Matching CamX RDI `2×` width, `pixelArraySize`, CSIPHY `outputPixelClock ≈ 2*pclk + 40 MHz`, preserved `frameRate = 30.0`, and recomputed `ParserCRC64`.

### 3. SpaceFlinger Curved Panels & Raycast Hooks (`spaceflinger_mods/`)
- Requires Python 3.9+ and Android NDK clang (`aarch64-linux-android34-clang`) for compiling `sf_hooks.c`.
- Run offline unit tests locally without a connected device:
  ```bash
  python3 -m unittest discover -s spaceflinger_mods -v
  ```

### 4. Documentation Site (`docs/`)
- Pure static HTML/CSS/JS served via GitHub Pages (zero build step required).
- Preview locally anytime:
  ```bash
  python3 -m http.server -d docs 8080
  ```

---

## Submitting a Pull Request

1. Fork the repository and create a descriptive branch (`feat/add-2560x1440-preset`, `fix/flip-gesture-threshold`, `docs/troubleshoot-usb-cable`).
2. Keep commits focused and run local checks before pushing:
   ```bash
   for s in build_and_install.sh install_prebuilt.sh stop_daemon.sh 99_aurahacks.sh kernel_build/*.sh suite/*.sh tests/vm/*.sh; do bash -n "$s"; done
   python3 -m unittest discover -s dpin_ultrawide -v
   python3 -m unittest discover -s spaceflinger_mods -v
   python3 -m unittest discover -s tests/hil -v
   python3 -m unittest discover -s tests/vm -v
   make -C patcher test
   ```
3. Open a PR using the repository PR template and wait for all **GitHub Actions CI** checks (lint, unit tests, Android build) to pass.

---

## Multi-Agent Centralized CI Train & Puck HIL Validation

Maintainers and concurrent coding agents developing multiple mods in parallel use the centralized GitHub PR CI Train (`.github/workflows/ci-train.yml`) backed by a self-hosted macOS ARM64 Hardware-in-the-Loop (HIL) runner (`puck-hil`):

```bash
# 1. Create an isolated worktree & branch (never edit main directly)
tools/ci-train worktree my-mod

# 2. Commit on your branch, push, open/update PR, and enqueue onto the train
tools/ci-train submit --agent "my-agent" --probes "dim,sf"

# 3. Subscribe for the exact landed main commit SHA or ejection report (zero polling)
tools/ci-train watch --pr <N> --format json

# 4. Inspect live queue & self-hosted runner health anytime
tools/ci-train status
```

- **Security**: Only non-fork branches owned by the repository maintainer pass the cloud `gatekeeper` job and run on the self-hosted Mac HIL runner; external fork PRs run strictly in GitHub-hosted cloud CI (`ci.yml`).
- **Orthogonal Live Verification & Auto-Rollback**: `tests/hil/run_hil.py` deploys each modified subsystem independently (userspace `app/`+`daemon/` AND/OR `spaceflinger_mods/` hot-swap with `com.android.systemui` reload), cryptographically verifies exact on-device SHA-256 hashes & live process mappings, enforces a strict `live_verified == true` merge gate in CI Train `finalize`, and automatically rolls back any failed deployment (while keeping `dpin_ultrawide/` hardware firmware strictly offline dry-run only). Use `tools/ci-train sync-puck` to bring a Puck into verified parity with `main`.

---

## License

By submitting a contribution, you agree that your work will be licensed under the **Apache License 2.0** (matching [LICENSE](LICENSE)).
