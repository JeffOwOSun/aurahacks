# XREAL Aura SpaceFlinger v2.0: Adaptive Curved Panels, Per-Window Overrides & 4K Supersampling

Zero-brick KernelSU module (`xreal_spaceflinger_mods` v2.0) that patches `/system_ext/lib64/libspaceflinger_jni_vulkan.so` **in-place via bind-mount** (no `/system_ext` flashing, no AVB tampering, zero vendor binaries committed to this repo).

## Features

1. **Adaptive Distance & Size Curvature Engine (`0% ~ 150%` Wrap Strength)**
   - Reverse-engineered from `libspaceflinger_jni_vulkan.so` and live `dumpsys spf_cpm`: Android XR Home Space moves windows via `space-transform-task-<id>` (`NodeDistanceScaler`), applying **both** 3D translation ($D = \|P_{\text{panel}} - P_{\text{eye}}\|$) and uniform `Node` scale $S$. `PanelRenderer` lives on `window-task-<id>` (local meters $w_m, h_m$), while `PanelCollider` lives on child surfaces whose `worldScale` holds world half-extents $(W_{\text{world}}/2,\; H_{\text{world}}/2,\; 0.5 S)$.
   - Intuitive **Wrap Strength (`0% ~ 150%`)**:
     - `0%` = flat (stock `CreateSplitPanelMesh`)
     - `100%` = eye-centered equidistant cylinder ($R_{\text{world}} \approx D$)
     - `>100%` (up to `150%`) = tighter immersive wrap ($R_{\text{world}} \approx D / 1.5$)
   - Smoothstep width fade-in across $W_{\text{world}} \in [0.40\text{m}, 1.05\text{m}]$ so small captions/dialogs stay flat, automatic max total wrap angle clamp ($\le 135^\circ$) to prevent over-curling, and **bit-exact synchronization** between `PanelRenderer` (`R_local = R_world / S`) and `PanelCollider` (`curvature = 1 / R_world`).

2. **Per-Window Independent Overrides & Live Hot-Reload**
   - Resolves `TaskId` directly from Impress `Node` names (`window-task-<id>` at `NodeImpl + 0x50`) in both `PanelRenderer` and `PanelCollider` (walking parent chain and excluding `Caption` bars).
   - Supports per-window `Auto` (follow global), `Force Flat` (`0%`), or `Custom` (`1% ~ 150%`, bypassing global aspect ratio filter).
   - Hook 4 (`PanelRenderer::Update` @ `0x495b6d4`) polls SELinux-readable `debug.aurahacks.*` properties (`u:object_r:debug_prop:s0`) and rebuilds only changed panels live at runtime — **zero SystemUI restart, zero window resize hack**.
   - Persisted across reboots via `/data/adb/aurahacks/panel.conf` and `/data/adb/aurahacks/panel_overrides.conf` (restored by `post-fs-data.sh` before SystemUI boots and auto-synced onto newly launched tasks by `aura_inputd`).

3. **2×–4K Panel Precomposition Supersampling**
   - Hooks `PrecompositedPanelController::Update` @ `0x486dd10` with runtime tunable `1.0× ~ 3.0×` multiplier (clamped to `4096×4096`) to eliminate blurry 2D Home Space UI and ultrawide DP-In mirroring.

4. **Android XR SystemUI Quick Settings Control Center (`曲面与锐度`)**
   - Integrated via `CurvedPanelTileService` in `com.xreal.aurahacks` (placed at the front of `sysui_qs_tiles` alongside Wi-Fi / Bluetooth / Recenter).
   - Tap opens a translucent frosted-glass floating sheet without leaving your active Home Space windows, offering live `0% ~ 150%` wrap slider + presets, aspect ratio scope (`仅超宽 / 含 16:10 / 全部`), active window Per-Window Override controls, and `1.0× ~ 3.0×` supersampling slider.

## Binary Patch Layout (`axrpuck` Android XR 14 `UXP4.261012.001.O5`)

- **RW `.bss` extension**: Extends stock `PT_LOAD[4]` (`vaddr=0x4d37330`) `p_memsz` `0x11818 -> 0x12cd0` for 5 KB zero-init state at `0x4d48c00..0x4d4a000`.
- **Appended RX segment**: Repurposes duplicate `PT_NOTE` (`0x318`, mirrored by `GNU_PROPERTY`) into a sorted 16 KB `PF_R|PF_X` `PT_LOAD[5]` at `vaddr=0x4d4a000`, `offset=align_up(eof, 0x1000)`.
- **4 Hook Sites**:
  - `0x486dd10` (`PrecompositedPanelController::Update`) -> `aurahacks_calc_precomp_size` (`0x4d4a000`)
  - `0x495cc20` (`PanelRenderer::UpdateMesh(int)`) -> `aurahacks_panel_update_mesh` (`0x4d4a0a8`)
  - `0x48eefe8` (`PanelCollider::HasIntersection`) -> `aurahacks_ray_intersect` (`0x4d4a0c0`)
  - `0x495b6d4` (`PanelRenderer::Update`) -> `aurahacks_panel_update_hook` (`0x4d4a100`)

## Build, Test & Install

```bash
# Run offline unit tests (zero vendor binaries needed)
python3 -m unittest discover -s spaceflinger_mods -p "test_*.py" -v

# Pull stock .so from your own rooted Puck, patch locally, and install via KernelSU
python3 spaceflinger_mods/build_spaceflinger_mods.py --pull --install --serial <PUCK_SERIAL>

# Optional: recompile sf_hooks.c from source with Android NDK clang + lld
python3 spaceflinger_mods/build_spaceflinger_mods.py --ndk-bin <NDK_LLVM_BIN> --pull --install --serial <PUCK_SERIAL>
```

## CLI Usage (`xr-panel`)

```bash
xr-panel status
xr-panel strength 100                                       # 0..150% or off
xr-panel aspect 16:10                                       # uw (1.85) | 16:10 (1.50) | all (0)
xr-panel supersample 2.0                                    # 1.0..3.0x or off
xr-panel override com.google.android.apps.vr.wiredmirror 130 # auto | flat | 0..150
xr-panel override com.xreal.aurahacks flat
xr-panel tasks
xr-panel sync-tasks
xr-panel restore-stock                                      # Instant revert to stock
```
