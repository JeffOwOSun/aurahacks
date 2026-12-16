# XREAL Aura SpaceFlinger v4.0 (PIC): Curved 4K Panels, Near-Field Direct Poke, Larger Swype VKB, Top-Pill Drag, Thumb-Tuck Laser Off & WiredMirror HID

Zero-brick, **OTA-resilient Position-Independent Code (PIC)** SpaceFlinger hook suite (`sf_hooks_pic.bin`, **20 hooks, 58 trampolines, 48 KB RX cave, 16 KB RW `.bss`**) patched **on-device** onto `/system_ext/lib64/libspaceflinger_jni_vulkan.so` by pure-C ARM64 [`aurahacks-patcher`](../patcher/README.md) via KernelSU bind-mount (zero `/system_ext` flashing, zero AVB tampering, zero vendor binaries in this repo).

> **For End Users**: You do **not** need to run Python scripts manually! Simply flash **`AuraHacks-Suite-v4.zip`** (or standalone `aura-curved-panels-v4.zip` / `aura-spatial-mouse-v4.zip`) from [GitHub Releases](https://github.com/JeffOwOSun/aurahacks/releases) in KernelSU Manager and reboot. See [`docs/GETTING_STARTED.md`](../docs/GETTING_STARTED.md).

---

## Architecture — Two Decoupled Plugins + Automatic OTA Self-Healing

`sf_hooks.c` links two cleanly decoupled plugins into one BTI-safe, zero-relocation ARM64 PIC binary (`sf_hooks_pic.bin`):

| Plugin | Standalone Module | Hooks | Capabilities |
|---|---|---|---|
| **`curved`** (`SF_PLUGIN_CURVED`) | `aura-curved-panels-v4.zip` | **11 hooks** (1–4, 13–17, 19–20) | Panel-anchored adaptive curvature (`0–150%`), curved `HighlightVisual` resize handles & `CurvedQuadCollider` arc-length hit unwrap, `2×–4K` panel precomposition supersampling (`4096×4096`), Top Collapsed Pill Direct Drag pose engine, Near-Field `0.32 m` min-distance unlock (`FreeformPositioning` Hook 20), Body-Anchored Follow Mode (`ReformHandler` Hooks 15 & 19) |
| **`input`** (`SF_PLUGIN_INPUT`) | `aura-spatial-mouse-v4.zip` | **9 hooks** (5–12, 18) | 26-joint 6DoF Double/Triple-Clap hand mute (tuned `10.5 cm` rebound, `7.2 cm` contact, `120–1050 ms` window, `150 ms` occlusion grace, Clap-1 haptic confirmation), **Thumb-Tucked Direct-Poke Hand Laser Auto-Off** (preserves 2-finger Direct Poke while turning off far-field hand ray), waist-origin 3DoF Absolute Laser + proximal fading 3D Vulkan beam + 2D optical FOV overshoot calibration + Auto-Sleep, 90 Hz direct touch-swipe scrolling, **WiredMirror USB HID forwarding + automatic Android cursor hide (`Node::SetEnabled(false)`)**, Larger/Higher Virtual Keyboard (`1.35×`, `+10 cm`, `-8 cm`, Hook 18) + Gboard Swype (`SOURCE_TOUCHSCREEN`), Top Collapsed Pill Direct Drag input gate |

**Single-Plugin Fail-Closed Isolation**: On every boot or Android XR OTA update, `aurahacks-patcher` dynamically resolves all 58 symbols from `.dynsym`/`.plt` (including Abseil `lts_*` wildcards and section-stripped ELF fallback) and runs **16 binary ABI checks** (`11` curved + `5` input). If a future Google OTA ever drifts a single struct offset in one plugin, that plugin safely disables itself while the other continues working normally — never crashing `com.android.systemui`.

---

## All 20 Hook Sites (`sf_pic_manifest.h`)

| # | Hook ID | Plugin | Target Function | Purpose |
|---:|---|---|---|---|
| 1 | `HOOK_PRECOMP` | `curved` | `PrecompositedPanelController::Update` | `1.0×–3.0×` (up to `4096×4096`) panel supersampling |
| 2 | `HOOK_MESH` | `curved` | `PanelRenderer::UpdateMesh(int)` | Cylindrical curved panel mesh generation |
| 3 | `HOOK_COLLIDER` | `curved` | `PanelCollider::HasIntersection` | Exact curved raycast hit-testing |
| 4 | `HOOK_UPDATE` | `curved` | `PanelRenderer::Update` | Panel-anchored curvature cache + live property hot-reload |
| 5 | `HOOK_CLAP` | `input` | `AxrifInputManager::updateSourceStates` (hands) | 26-joint 6DoF Double-Clap mute + Thumb-Tucked Direct-Poke laser auto-off |
| 6 | `HOOK_INPUT` | `input` | `InputTransitionManager::Update` | Prevent hand-mute fallback to head-gaze cursor |
| 7 | `HOOK_HANDDRAW` | `input` | `Hand::Update` | Hide 3D hand wireframe/glow while muted |
| 8 | `HOOK_GNAV` | `input` | `GestureNavigationInput::updateState` | Suppress palm Home/Back icon while muted |
| 9 | `HOOK_WM_ONGOING` | `input` | `InputDispatcher::dispatchOngoingGesture` | Top Pill Drag, Gboard Swype, WiredMirror HID & cursor-hide tracking |
| 10 | `HOOK_WM_HOVER` | `input` | `InputDispatcher::dispatchWithoutOngoingGesture` | Top Pill Drag, 90 Hz touch-swipe, VKB Swype, WiredMirror HID & cursor-hide |
| 11 | `HOOK_MOUSE` | `input` | `AxrifInputManager::updateSourceStates` (mouse) | Waist-origin 3DoF laser, optical FOV leash, wrist-twist depth & auto-sleep |
| 12 | `HOOK_LASER` | `input` | `MousePlatform::Update` | Proximal fading 3D Vulkan beam, handle hover UDP & WiredMirror cursor hide |
| 13 | `HOOK_HIGHLIGHT` | `curved` | `HighlightVisual::Update` | Curved resize highlight ring sync |
| 14 | `HOOK_RC_UPDATE` | `curved` | `ReformController::Update` | Curved `CurvedQuadCollider` interceptor sync |
| 15 | `HOOK_SET_OPTIONS` | `curved` | `ReformHandler::SetOptions` | Preserve curvature & near-field min distance across layout updates |
| 16 | `HOOK_RC_STATE` | `curved` | `ReformController::GetCurrentRenderState` | Cylindrical arc-length unwrap for resize hover state |
| 17 | `HOOK_RC_CURSOR` | `curved` | `ReformController::UpdateCursorPosition` | Cylindrical arc-length unwrap for curved corner resize cursor |
| 18 | `HOOK_VKB_LAYOUT` | `input` | `VkbLayoutHelper::ApplyHeadRelativeLayout` | Larger (`1.35×`), higher (`+10 cm`), closer (`-8 cm`) Virtual Keyboard |
| 19 | `HOOK_REFORM_UPDATE` | `curved` | `ReformHandler::Update` | Top Collapsed Pill Direct Drag pose engine, Follow Mode & near-bring |
| 20 | `HOOK_FREEFORM_MIN_DIST` | `curved` | `FreeformPositioning::ComputeUpdatedMoveState` | Unlock arm's-reach near-field window min distance (`0.75 m → 0.32 m`) |

---

## Developer Build & Unit Tests

```bash
# 1. Run all 18 offline Python + PIC compilation & base-invariance unit tests
python3 -m unittest discover -s spaceflinger_mods -p "test_*.py" -v

# 2. Build standalone v4.0 PIC blob (zero hardcoded VAs, verified BTI-c entries)
python3 spaceflinger_mods/build_spaceflinger_mods.py --build-pic build/sf_hooks_pic.bin

# 3. Run full 7-stage on-device C relocator test suite (Old O5 + Dec 14 OTA + stripped ELF + Abseil drift)
bash patcher/test_sf_patcher_c.sh
```

## Runtime CLI (`xr-panel`, Installed on Puck by Suite / Standalone Module)

Run these commands **inside a root shell on the Puck** (`adb shell 'su -c "<command>"'`):

```bash
xr-panel status
xr-panel strength 100                                       # 0..150% or off
xr-panel aspect 16:10                                       # uw (1.85) | 16:10 (1.50) | all (0)
xr-panel supersample 2.0                                    # 1.0..3.0x or off
xr-panel override com.google.android.apps.vr.wiredmirror 130 # auto | flat | 0..150
xr-panel override com.xreal.aurahacks flat
xr-panel hand off                                           # Mute hands immediately
xr-panel hand on                                            # Restore hands immediately
xr-panel clap on                                            # 26-joint 6DoF double-clap (default)
xr-panel clap triple                                        # Ultra-strict triple-clap
xr-panel clap off                                           # Disable clap toggle
xr-panel restore-stock                                      # Instant revert to stock SpaceFlinger
```
