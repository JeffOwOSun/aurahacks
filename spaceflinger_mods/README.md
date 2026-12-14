# SpaceFlinger 4K Panel Supersampling & Native Curved Ultrawide Panels (`xreal_spaceflinger_mods`)

Fixes Android XR Home Space's blurry 2D panel precomposition (the well-known Project Moohan / XREAL Aura low-res 2D UI mosaic issue) **and** unlocks **native cylindrical curved ultrawide panels right inside Home Space** — preserving full multi-window support and pixel-accurate curved raycast hit-testing.

> **Zero Proprietary Blobs & Zero-Brick**: No Google/XREAL `.so` binaries are redistributed here. `build_spaceflinger_mods.py` pulls your own Puck's stock `/system_ext/lib64/libspaceflinger_jni_vulkan.so`, injects the 1,010-byte freestanding ARM64 hook cave compiled from [`sf_hooks.c`](sf_hooks.c) into the unused zero-padded RX page tail (`0x4cd9a30..0x4cda000`), and packages a KernelSU bind-mount module with instant rollback.

---

## What It Fixes (Disassembly-Verified)

1. **Why Home Space Panels Looked Blurry (`PrecompositedPanelController::Update` @ `0x486dd10`)**:
   - Stock Android XR pre-composites every 2D app window (including high-res `SurfaceView` layers like `WiredMirrorGen3`'s `3440×1440` / `4K` stream or 4K YouTube video) into a flat 2D offscreen texture sized strictly to `root2DSurfaceBoundsInPixels` (e.g. `1892×792` by default — discarding ~70% of `3440×1440` pixels before 3D rendering!). Even when you lean closer to the window, you are magnifying that downsampled 2D bitmap.
   - **Fix**: `aurahacks_calc_precomp_size` multiplies `CpmPanelCompositor`'s offscreen composition buffer (`outputBufferSize`) by `persist.aurahacks.panel_supersample` (default `2.0×`, clamped cleanly to `4096×4096` preserving aspect ratio) while keeping logical Android layout bounds (`rootSurfaceSize`) untouched. Default small `WiredMirrorGen3` (`1892×792`) renders into a **`3784×1584`** texture (100% native `3440×1440` pixels even without enlarging!), and 4K / YouTube / Chrome windows stay razor-sharp up close.
2. **Native Cylindrical Curved Ultrawide Panels in Home Space (Route 1)**:
   - **`PanelRenderer::UpdateMesh(int)` @ `0x495cc20`**: Replaces flat `CreateSplitPanelMesh` with Impress's built-in 100-segment cylindrical mesh generator `imp::MeshFactory::CreatePanel` (radius `R = persist.aurahacks.curve_radius`, default `1.8m` = 1800R) for wide Home Space panels (`aspect >= 1.85` & `width >= 0.65m`, so `21:9` / `32:9` ultrawide monitors curve automatically while regular `16:9` / `4:3` windows stay flat unless you set `xr-panel aspect all`).
   - **`PanelCollider::HasIntersection` @ `0x48eefe8`**: Injects the exact matching curvature (`1.0f / R`) into `android::hasRayInputIntersection`, so gaze, hand-pinch, touchpad, and Air Mouse raycasts track the exact curved surface with zero offset.

---

## Build, Install & Runtime Tuning

```bash
cd spaceflinger_mods
python3 build_spaceflinger_mods.py --pull --install
adb reboot
```

Tune live at any time via **`xr-panel`** (no reboot required):
```bash
adb shell 'su -c "xr-panel status"'
adb shell 'su -c "xr-panel supersample 2.0"'   # 1.0..3.0 or off (stock 1x)
adb shell 'su -c "xr-panel curve 1.8"'         # 1800R curve (1.5 = tighter, 2.2 = gentler, off = flat)
adb shell 'su -c "xr-panel aspect uw"'         # auto-curve 21:9/32:9 only (default 1.85)
adb shell 'su -c "xr-panel aspect all"'        # curve all wide windows (including 16:9 4K & 16:10)
```

### Instant 1-Command Stock Recovery
```bash
adb shell 'su -c "xr-panel restore-stock"'
```
