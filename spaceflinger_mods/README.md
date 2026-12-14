# XREAL Aura SpaceFlinger v3.4: Adaptive Curved Panels, Full Curved Resize Handles, 4K Supersampling, Strict Clap, WiredMirror HID & 3DoF Laser

Zero-brick KernelSU module (`xreal_spaceflinger_mods` v3.4) that patches `/system_ext/lib64/libspaceflinger_jni_vulkan.so` **in-place via bind-mount** (no `/system_ext` flashing, no AVB tampering, zero vendor binaries committed to this repo).

## Features

1. **Panel-Anchored Adaptive Curvature Engine (`0% ~ 150%` Wrap Strength — Zero 6DoF Z-Stutter)**
   - Reverse-engineered from `libspaceflinger_jni_vulkan.so` and live `dumpsys spf_cpm`: Android XR Home Space moves windows via `space-transform-task-<id>` (`NodeDistanceScaler`), applying **both** 3D translation ($D = \|P_{\text{panel}} - P_{\text{eye}}\|$) and uniform `Node` scale $S$. `PanelRenderer` lives on `window-task-<id>` (local meters $w_m, h_m$), while `PanelCollider` lives on child surfaces whose `worldScale` holds world half-extents $(W_{\text{world}}/2,\; H_{\text{world}}/2,\; 0.5 S)$.
   - Intuitive **Wrap Strength (`0% ~ 150%`)**:
     - `0%` = flat (stock `CreateSplitPanelMesh`)
     - `100%` = eye-centered equidistant cylinder ($R_{\text{world}} \approx D$)
     - `>100%` (up to `150%`) = tighter immersive wrap ($R_{\text{world}} \approx D / 1.5$)
   - **Panel-Anchored Stability**: Caches `vec3f built_pos` in `PanelCacheEntry` so adaptive curvature recalculates **only when the panel itself moves (`>5 cm`, dragged/recentered), resizes (`>2.5%`), or config `panel_ver` changes** — completely eliminating synchronous Vulkan mesh rebuilds during 6DoF head Z-translation.
   - **Full Curved Resize Handles, Interceptor Collider Sync & Arc-Length Corner Hit-Test (Hooks 13–17)**:
     - Syncs Google's built-in `HighlightVisual::SetCurvatureRadiusMeters(R_world / worldScale.x)` from both `ReformController::Update` (`0x4a36bd4`, Hook 14) and `HighlightVisual::Update` (`0x4a306c8`, Hook 13), and blocks `ReformHandler::SetOptions` (`0x480fbd0`, Hook 15) from resetting curvature back to `0.0f` on focus/layout updates.
     - Keeps `"Inside Interceptor Box"` (`[hv + 0x3a8]`) in lockstep by swapping between `CurvedQuadCollider(kOne2, R_world / int_worldScale.x)` and flat `BoxCollider`, eliminating flat-box edge protrusion.
     - Unwraps cylinder hit points `(x, y, z) -> (hl_pos.x + R_local * atan2(dx, R_local - dz), y, hl_pos.z)` in both `ReformController::GetCurrentRenderState` (`0x4a36708`, Hook 16) and `ReformController::UpdateCursorPosition` (`0x4a35cac`, Hook 17), fixing curved corner resize click rejection and hover glow up to `135°` wrap.
   - Smoothstep width fade-in across $W_{\text{world}} \in [0.40\text{m}, 1.05\text{m}]$ so small captions/dialogs stay flat, automatic max total wrap angle clamp ($\le 135^\circ$) to prevent over-curling, and **bit-exact synchronization** between `PanelRenderer` (`R_local = R_world / S`), `PanelCollider` (`curvature = 1 / R_world`), and `HighlightVisual` (`R_unit = R_world / worldScale.x`).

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

5. **Strict 3D Two-Hand Double/Triple-Clap Hand Tracking Mute/Unmute Toggle + XR HUD Toast**
   - Intercepts `AxrifInputManager::updateSourceStates()` (`0x48af638`, `Axrif_UpdateHandsSourceState`) every frame, reading live 3D OpenXR left & right palm poses (`Axrif_HandsSourceState` `+0x80` / `+0x16c`) through a strict false-positive-resistant clap state machine (`>20.0 cm → <7.8 cm → >17.5 cm → <7.8 cm`, `<=300 ms` closing stroke on every clap, `|Δy| < 7.0 cm` palm alignment, `180–650 ms` inter-clap rhythm, `2.0 s` refractory cooldown) — works even while muted because `populateHandsSourceState` stays live!
   - On every mute/unmute transition (clap or `xr-panel hand`), emits a non-blocking 16-byte loopback UDP `CLAP` packet (`0x434C4150`) to `aura_inputd` (`127.0.0.1:19838`), which immediately shows a head-following floating XR HUD toast + Puck haptic click via `AuraService` / `OverlayManager`.
   - When muted, suppresses all hand ray/pinch/poke/gaze-pinch/surface-touch inputs into AXRIF (keeping Puck Touchpad / Air Mouse uninterrupted and never falling back to `HMD_FALLBACK` head-gaze cursor), hides 3D hand wireframe/glow (`Hand::Update` @ `0x4aa91f0`), and suppresses the palm-facing Home/Back gesture navigation icon & pinch (`GestureNavigationInput::updateState` @ `0x4900928`).
   - Instant CLI control via `xr-panel hand <on|off>` and `xr-panel clap <on|triple|off>` (SELinux-clean `debug.aurahacks.*` + persisted in `/data/adb/aurahacks/hand.conf`).

6. **WiredMirror Air-Tap & Puck Mouse Desktop Control (Hooks 9 & 10)**
   - Intercepts `InputFlingerProxy::addPointer` at both ongoing (`0x48c13a8`) and hover/down (`0x48c1930`) dispatch sites.
   - When a hand raycast (hover, air-tap pinch, drag) or Puck mouse/Air Mouse (hover, left/right/middle click, drag, scroll) hits `WiredMirrorGen3`'s exact `taskId` (`debug.aurahacks.wm_task`), emits a non-blocking 40-byte loopback UDP packet (`magic=0x41555241`) to `127.0.0.1:19838` with curved-panel-exact pixel coordinates `(hit_x, hit_y)`, button state, clicking flag, and `(scroll_x, scroll_y)`.
   - `aura_inputd` converts these directly into native Linux ConfigFS USB HID pointer/mouse reports over `/dev/hidg0` on the same DP-In USB-C cable (zero host software required; caption bars and other XR windows remain local).

## Binary Patch Layout (`axrpuck` Android XR 14 `UXP4.261012.001.O5`)

- **RW `.bss` extension**: Extends stock `PT_LOAD[4]` (`vaddr=0x4d37330`) `p_memsz` `0x11818 -> 0x12cd0` for 5 KB zero-init state at `0x4d48c00..0x4d4a000`.
- **Appended RX segment**: Repurposes duplicate `PT_NOTE` (`0x318`, mirrored by `GNU_PROPERTY`) into a sorted 32 KB `PF_R|PF_X` `PT_LOAD[5]` at `vaddr=0x4d4a000`, `offset=align_up(eof, 0x1000)`.
- **17 Hook Sites**:
  - `0x486dd10` (`PrecompositedPanelController::Update`) -> `aurahacks_calc_precomp_size` (`0x4d4a000`)
  - `0x495cc20` (`PanelRenderer::UpdateMesh(int)`) -> `aurahacks_panel_update_mesh` (`0x4d4a0a8`)
  - `0x48eefe8` (`PanelCollider::HasIntersection`) -> `aurahacks_ray_intersect` (`0x4d4a0c0`)
  - `0x495b6d4` (`PanelRenderer::Update`) -> `aurahacks_panel_update_hook` (`0x4d4a100`)
  - `0x48af638` (`AxrifInputManager::updateSourceStates`) -> `aurahacks_axrif_update_hands` (`0x4d4a110`)
  - `0x48de6b8` (`InputTransitionManager::Update`) -> `aurahacks_handle_input_mode` (`0x4d4a9f0`)
  - `0x4aa91f0` (`Hand::Update`) -> `aurahacks_hand_set_draw_mode` (`0x4d4aa74`)
  - `0x4900928` (`GestureNavigationInput::updateState`) -> `aurahacks_is_gnav_displayed` (`0x4d4aa8c`)
  - `0x48c13a8` (`InputFlingerProxy::addPointer` ongoing) -> `aurahacks_wm_input_ongoing` (`0x4d4aaa8`)
  - `0x48c1930` (`InputFlingerProxy::addPointer` hover/down) -> `aurahacks_wm_input_hover` (`0x4d4aae4`)
  - `0x48af644` (`AxrifInputManager::updateSourceStates` mouse) -> `aurahacks_mouse_update_pointer` (`0x4d4aaf8`)
  - `0x49ce358` (`MousePlatform::Update`) -> `aurahacks_mouse_render_laser` (`0x4d4b62c`)
  - `0x4a306c8` (`HighlightVisual::Update`) -> `aurahacks_highlight_update_hook` (`0x4d4b9e0`)
  - `0x4a36bd4` (`ReformController::Update`) -> `aurahacks_rc_update_hook` (`0x4d4b9f0`)
  - `0x480fbd0` (`ReformHandler::SetOptions`) -> `aurahacks_set_options_curve_hook` (`0x4d4ba00`)
  - `0x4a36708` (`ReformController::GetCurrentRenderState`) -> `aurahacks_rc_unwrap_local_point_hook` (`0x4d4ba10`)
  - `0x4a35cac` (`ReformController::UpdateCursorPosition`) -> `aurahacks_rc_unwrap_local_point_hook` (`0x4d4ba10`)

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
xr-panel hand off                                           # Mute hands + 3D glow + palm gnav (locks MOUSE)
xr-panel hand on                                            # Restore RAYCAST_HANDS immediately
xr-panel clap on                                            # Strict 3D double-clap toggle (default)
xr-panel clap triple                                        # Ultra-strict 3-clap toggle
xr-panel clap off                                           # Disable clap toggle
xr-panel restore-stock                                      # Instant revert to stock
```
