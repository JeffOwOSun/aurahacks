# AuraHacks Android XR Native Design System (v1.3)

> **Target Platform**: XREAL Aura Puck (Android 14 / API 34, Android XR / SpaceFlinger)
> **Design Foundation**: Material 3 Expressive for Android XR · Spatial Glass · System Settings Native Language
> **Implementation Constraint**: Pure Android Platform SDK (`android.*`, `javac --release 11`, `aapt2`, **zero** Jetpack Compose / AndroidX / AppCompat dependencies)
> **Interactive Reference Mockup**: [aurahacks_xr_mockup.html](mockups/aurahacks_xr_mockup.html)

---

## 1. Design Philosophy: Calm, Restrained, System-Native

AuraHacks runs floating in 3D space over a user's real-world passthrough or virtual workspace at ~1.2m–2.0m perceived optical distance on Micro-OLED lenses. Every visual decision exists to make AuraHacks feel **indistinguishable from Google's native Android XR System Settings**:

1. **Tonal Hierarchy Over Decorative Borders**: Depth comes from a disciplined 5-step dark neutral-slate tonal ramp (`#111318` → `#16181E` → `#1B1D22` → `#262930` → `#31353E`), never neon outlines, glowing cards, or rainbow buttons.
2. **One Restrained Accent Family**: Google Android XR Tonal Blue (`#A8C7FA` / `#004A77`) carries all interactive selection and primary intent. Semantic colors (sage green, warm amber, soft coral) appear *only* for real hardware/system health states, always muted inside low-contrast dark tonal containers.
3. **Optical Comfort on Micro-OLED**: Avoid harsh `#FFFFFF` text (causes optical halation/bloom on bright OLED waveguides) and pure `#000000` UI backgrounds (causes black smear during head rotation). Primary ink is `#E3E3E8` on `#111318` / `#1B1D22`.
4. **Spatial Ergonomics & Viewport Resilience**: Every primary control enforces generous pointer/gaze hit targets (`48dp–56dp` visual height inside `56dp` hit zones), `≥14sp` readable body typography, immediate `+8%` white hover feedback, and a scrollable Left Navigation Rail (`48dp` compact pill items, zero superfluous header status chips) so all 6 destinations remain 100% visible without clipping at any panel height.
5. **Every Element Has Honest Purpose & Zero Redundancy**: No duplicate overview jump cards mirroring the navigation rail, no decorative static spec boxes, and no fake-clickable resolution rows. Page 1 is a practical **快捷开关 (Quick Toggles)** dashboard; Page 3 (**有线显示**) leads with live computer signal status, a real **`原生 EDID` vs `增强 EDID`** switcher paired with a read-only 2-column comparison table, and direct USB mouse forwarding.
6. **Consumer-First Language & Progressive Disclosure**: Primary surfaces speak clear, human language — **zero internal IDs (`Task #12`), package names (`com.xreal.*`), module slugs (`aura-*`), hex SHA dumps, device paths (`/dev/hidg0`), or socket ports (`127.0.0.1:19837`)**. All engineering diagnostics and CLI commands live strictly inside collapsed **`诊断详情`** / **`线材要求与技术详情`** drawers.

---

## 2. Information Architecture (6-Page Spatial Navigation)

| # | Rail Label (ZH) | Backing Module (Internal) | Primary Consumer Controls | Progressive Disclosure (Collapsed `诊断详情`) |
| :-: | :--- | :--- | :--- | :--- |
| 1 | **快捷开关** | Quick Toggles (Cross-Module) | Conditional Pending-OTA Inline Banner · 8 Two-Way Synced High-Frequency Switches (`90 Hz 高刷输出`, `空间曲面屏`, `3DoF 激光指针`, `平放与静置自动休眠`, `防手势误触`, `有线投屏直控电脑`, `硬件旁路充电`, `多视频同时播放`) · Compact Quick Actions Row (`打开曲面与锐度浮层`, `重新锁定投屏屏幕`, `预览镜框菜单`) | — |
| 2 | **刷新率** | `aura-refresh-rate` | 4-way Segmented Mode Bar (`自动` / `60 Hz` / `72 Hz` / `90 Hz`) · Live Output Readback · Boot Persistence Toggle | `诊断详情` (`aura-refresh-rate`, `xr-hz` CLI, patch SHA summary) |
| 3 | **有线显示** | `aura-dpin-ultrawide` (+ linked USB mouse control) | **① Top Live Status Strip**: Current connected computer output (`当前已连接电脑 · 3440 × 1440 @ 90 Hz (21:9)` or waiting state) · **② Card 1 — EDID 规格切换 + 原生 vs 增强双列对比表**: Real `原生 EDID` / `增强 EDID（推荐）` segmented switcher (with safe unplug confirmation dialog) + explicitly **non-clickable** 2-column read-only capability comparison table (`1920×1080` through `3840×1080` + `HDCP 内容保护`) highlighting the active column + 1-line host-OS hint · **③ Card 2 — 有线投屏直控电脑**: USB mouse switch, `绝对定位`/`相对鼠标` mapping, `重新锁定当前屏幕` | `线材要求与技术详情` (DP Alt Mode 5A cable, HDCP retention, `dpin-edid`, `aura-display`, Spatial Mouse subsystem link note) |
| 4 | **曲面与锐度** | `aura-curved-panels` | **① 全局曲面**: Accurate top-down concave arc diagram (user at bottom looking UP, screen above curving around user) + Wrap Strength slider `0%–150%` + 4 preset chips + Window Scope · **② 窗口文字锐度**: Live clarity specimen preview + honest 2-line impact readout (`画面变化` & `功耗与帧率`) + 4-way preset bar (`1.0× 省电` / `1.5× 均衡` / `2.0× 推荐` / `3.0× 极致`) + floating overlay button · **③ 单窗口独立设置**: Real `40dp × 40dp` full-color App Icons (`PackageManager.getApplicationIcon(pkg)`) + human app names + clean resolution/aspect subtitles (zero `Task #`) | `诊断详情` (`aura-curved-panels`, SpaceFlinger v4 hooks/ABI isolation) |
| 5 | **指针与触控** | `aura-spatial-mouse` | 3 Grouped Categories: ① `激光指针` · ② `触控板与触觉反馈` (incl. clean pressure calibration bar) · ③ `手势与镜框按键` · plus clean 1-row cross-link to `有线显示 → 有线投屏直控电脑` | `高级指向设置` · `触控板进阶与实时浮窗` |
| 6 | **系统与守护** | `aurahacks-core` | System Update Root Guard (`当前系统` vs `待安装更新`) · Hardware Bypass Charging & Multi-Audio · 5-Row Human-Readable Feature Health List (`ok`/`partial`/`disabled`/`failed`) · Software Self-Update | `诊断详情与权限管理` (Permissions, A/B slot IDs, KMI, `patch_status.json` SHAs, `SHA256SUMS.txt`, Root CLI) |

---

## 3. Design Token Reference

### 3.1 Color Tokens — Surface & Tonal Container Ramp (Dark Spatial Glass)

| Token Name | Hex (Opaque) | Spatial Glass Alpha | Android Resource Name | Usage |
| :--- | :---: | :---: | :--- | :--- |
| `surface` | `#111318` | `#F0111318` (94%) | `@color/xr_surface` | Root `SpatialPanel` window canvas |
| `surfaceContainerLow` | `#16181E` | `#F516181E` (96%) | `@color/xr_surface_container_low` | Left Navigation Rail bed, recessed preview wells |
| `surfaceContainer` | `#1B1D22` | `#FF1B1D22` (100%) | `@color/xr_surface_container` | Grouped Preference Cards |
| `surfaceContainerHigh` | `#262930` | `#FF262930` (100%) | `@color/xr_surface_container_high` | Tonal Secondary Buttons, Segmented Track, Switch Off-Track, `SpatialDialog` |
| `surfaceContainerHighest` | `#31353E` | `#FF31353E` (100%) | `@color/xr_surface_container_highest` | Slider Inactive Track, Nested Sub-Cards, Pressed Tonal Fill |
| `surfaceRim` | `#FFFFFF` @ 10% | `#1AFFFFFF` | `@color/xr_surface_rim` | `1dp` specular rim around root `SpatialPanel` & `SpatialDialog` |

### 3.2 Color Tokens — Primary Tonal Accent (Single Accent Discipline)

| Token Name | Hex | Contrast vs Pair | Android Resource Name | Usage |
| :--- | :---: | :---: | :--- | :--- |
| `primary` | `#A8C7FA` | 10.6:1 vs `onPrimary` | `@color/xr_primary` | Checked Switch Track, Slider Active Track & Handle, Primary Filled CTA, Active Table Column Header |
| `onPrimary` | `#062E6F` | 10.6:1 vs `primary` | `@color/xr_on_primary` | Text/icons on Primary Filled CTA, Checked Switch Thumb |
| `primaryContainer` | `#004A77` | 8.7:1 vs `onPrimaryContainer` | `@color/xr_primary_container` | Active Navigation Rail Pill, Selected Segmented Pill, Primary Tonal Button |
| `onPrimaryContainer` | `#D3E3FD` | 8.7:1 vs `primaryContainer` | `@color/xr_on_primary_container` | Active Navigation Icon & Label, Selected Segmented Label, Tonal CTA Ink |

### 3.3 Text, Icons, Outlines & Semantic Health States

- **Ink & Outlines**: `onSurface` `#E3E3E8`, `onSurfaceVariant` `#9EA3AE`, `onSurfaceMuted` `#757A86`, `outline` `#4A505C`, `outlineVariant` `rgba(255,255,255,0.075)`.
- **Semantic Tonal Pairs**:
  - Healthy: Fill `#172B21`, Ink `#8FD5A6`, Dot `#6DD58C`
  - Warning / Pending: Fill `#322613`, Ink `#F5C77E`, Dot `#F0B454`
  - Error / Blocked: Fill `#381C1E`, Ink `#F2B8B5`, Dot `#E88B86`
  - Neutral / Idle: Fill `#232730`, Ink `#B5BAC6`, Dot `#8E94A2`
- **Interaction State Layers**:
  - Hover / Gaze / Laser: `+8%` white (`#14FFFFFF`) + subtle `1.5dp` `#4DA8C7FA` halo on pills/cards
  - Focus: `+10%` white (`#1AFFFFFF`) + `2dp` `#A8C7FA` focus ring
  - Pressed: `+12%` white (`#1FFFFFFF`) + `RippleDrawable(0x26A8C7FA)`
  - Read-Only / Static (EDID Comparison Table): `0%` hover overlay, `clickable="false"`, `focusable="false"`, `cursor: default`

### 3.4 Shape, Spacing & Typography (`1280 × 800dp` Reference Panel)

- **Radii**: `32dp` (`SpatialPanel`), `28dp` (`SpatialDialog`), `24dp` (Cards & Alert Banner), `16dp` (Sub-wells & Comparison Table container), `10dp` (`40dp × 40dp` native App Icons), `999dp` (Pills / Switches / Buttons / Chips).
- **Navigation Rail**: `256dp–268dp` fixed width, **scrollable `rail-nav` (`overflow-y: auto`)**, **`48dp` visual height** per item (`4dp` vertical gap = `52dp` pitch) so all 6 destinations fit comfortably above the fold at every viewport height.
- **Typography Scale** (`Roboto` / `Noto Sans CJK SC`; monospace reserved strictly for collapsed diagnostic drawers):
  - `28sp` Medium (Page Title) · `20sp` Medium (Dialog Title / Hero Readout) · `16sp` Medium (Row Title / Button) · `15sp` Medium (Rail Label) · `14sp` Medium (Category Eyebrow / Segmented / Table Header) · `14sp` Regular (1-line Subtitles — **hard floor**) · `12.5sp` Medium (Status Chips / Active Column Pill / Collapsed Diagnostics).

---

## 4. Component Specifications

### 4.1 Left Navigation Rail (Clean Brand + Scroll-Safe 6 Items)
- **Brand Header**: Strictly the `32dp` monochrome AuraHacks glyph + `AuraHacks` (`18sp` Medium). **Zero telemetry or status badges under the brand title** (eliminates cryptic `已连接 · 90 Hz` clutter and saves `36dp` vertical space).
- **Nav List**: `ScrollView` / `overflow-y: auto` wrapping 6 `48dp`-tall full-pill items (`快捷开关`, `刷新率`, `有线显示`, `曲面与锐度`, `指针与触控`, `系统与守护`). Selected pill `#004A77` / `#D3E3FD` ink; trailing `8dp` amber dot on `系统与守护` only when pending OTA needs Root preservation.
- **Footer**: Quiet `XREAL Aura` label at bottom.

### 4.2 Quick Toggles Page (`快捷开关` — Page 1)
- Replaces redundant overview jump cards with a single scannable, high-utility **高频开关** preference card containing 8 real two-way synced M3 Pill Switches (refresh rate 90Hz/Auto, curved panels 85%/Flat, 3DoF laser, auto-sleep, hand-gesture lock, wired mouse forwarding, bypass charging, multi-video audio), followed by a compact **快捷操作** action pill row.

### 4.3 EDID Switcher & Non-Clickable 2-Column Comparison Table (`有线显示` — Page 3)
- **Top Status Strip**: Single clean live-signal card (`当前已连接电脑 · 3440 × 1440 @ 90 Hz (21:9)` or `未连接电脑`).
- **Card 1 (`EDID 规格与能力对比`)**:
  - Top control: 2-way `XrSegmentedBar` (`原生 EDID` vs `增强 EDID（推荐）`), triggering a safe `XrSpatialDialog` unplug-cable confirmation before switching.
  - Read-Only 2-Column Comparison Table directly underneath inside the same card (`16dp` rounded sub-container, `#16181E` background, `1dp` `outlineVariant` row hairlines, **`clickable="false"`, `pointer-events: none`**, ZERO row hover highlights):
    - 3 visual columns: `分辨率 / 特性` (left) | `原生 EDID` (center) | `增强 EDID` (right).
    - The currently active EDID column receives a calm tonal wash (`rgba(0, 74, 119, 0.18)`), `#A8C7FA` column header ink, and a subtle `当前生效` pill tag in its header cell; the inactive column stays muted (`#757A86`).
    - 7 rows: `1920 × 1080 (16:9)`, `1920 × 1200 (16:10)`, `2560 × 1600 (16:10 · 推荐)`, `3440 × 1440 (21:9 超宽)`, `3840 × 2160 (4K · HiDPI)`, `3840 × 1080 (32:9 双屏)`, and `HDCP 内容保护` (`支持` | `完整保留`).
  - Helper caption: `实际输出分辨率请在 Mac / Windows 的「显示器设置」中切换。`

### 4.4 Top-Down Spatial Curvature Diagram (`CurvedDiagramView` — Page 4)
- **Orientation**: **User sits at the BOTTOM (`cx = 92, cy = 59.5`) facing UPWARD**; **the screen sits ABOVE the user and bends CONCAVE around the user (`⌒`, NEVER `◡`)**.
- **Panel-Anchored Bézier Math** (`viewBox="0 0 184 72"`):
  - $t = \text{strength} / 150$, $\text{sag} = 24t$, $\text{inset} = 8t$.
  - Endpoints $(22 + \text{inset},\ 16 + \text{sag})$ and $(162 - \text{inset},\ 16 + \text{sag})$; control point $(92,\ 16 - \text{sag})$; midpoint fixed at $(92, 16)$ for all $0\%\text{–}150\%$.
  - Translucent FOV cone + two dashed sightlines from user visor `(92, 53)` to both screen wings update live with the slider.

### 4.5 Live Text Sharpness Preview & Native App Icons (Page 4)
- **`窗口文字锐度`**: Left miniature zoomed-in text specimen (`Aa 清晰字迹` / `14:30 · 2560×1600`, transitioning crispness across `1.0×` → `3.0×`) + Right honest 2-line dynamic impact readout (`画面变化` & `功耗与帧率`) above 4-way segmented selector (`1.0× 省电` / `1.5× 均衡` / `2.0× 推荐` / `3.0× 极致`).
- **`单窗口独立设置`**: Leading **`40dp × 40dp` (`10dp` rounded clip) full-color native App Icons** via `PackageManager.getApplicationIcon(pkg)` + human app name + clean resolution/aspect subtitle (zero `Task #`). *(Full-color native app icons are user content, not UI chrome, matching native Android XR Settings.)*

### 4.6 Core Controls
- **M3 Pill Switch (`XrSwitch`)**: `52dp × 32dp` track, `16dp → 24dp → 28dp` thumb morph + centered `#A8C7FA` checkmark.
- **Segmented Bar (`XrSegmentedBar`)**: `52dp` full-pill `#262930` track, `#004A77` selected pill with leading checkmark.
- **Spatial Slider (`XrSlider`)**: `56dp` drag zone, `12dp` track, `4dp` tick dots, clamped `6dp × 30dp` vertical pill handle.
- **Buttons (3 Variants Only)**: Primary Filled (`#A8C7FA`/`#062E6F`), Filled Tonal (`#004A77`/`#D3E3FD`), Secondary/Outlined (`#262930`/`#E3E3E8`).
- **Progressive Disclosure (`诊断详情`)**: Collapsed by default; sole home for technical IDs & CLI guides.
- **Spatial Confirmation Dialog (`SpatialDialog`)**: `28dp` radius, `#262930`, `460dp` max width, structured human KV summary, right-aligned pill actions.

---

## 5. Anti-"Vibe Coding" Checklist (11 Mandatory UI Review Gates)

- [ ] **1. ZERO Emojis in UI Chrome** *(native full-color `40dp` App Icons in app lists are user content, not chrome)*.
- [ ] **2. ZERO Rainbow / Random Button Colors** (strictly the 3 tonal variants).
- [ ] **3. ZERO Saturated Neon Glows or Bright Borders** (tonal surfaces + max `10%` white rims).
- [ ] **4. Max 1-Line Subtitles on Primary Controls**.
- [ ] **5. Minimum `14sp` Readable Body Text**.
- [ ] **6. Generous Spatial Hit Targets & Scroll-Safe Rail** (`48dp–56dp` pills, `ScrollView` rail, zero clipped nav items, zero cryptic brand telemetry pills).
- [ ] **7. Honest Affordances & Mandatory Hover States** (`+8%` white hover on interactive views; **zero** hover/click handlers on read-only EDID comparison rows).
- [ ] **8. Consistent Corner Radii** (`32dp` / `28dp` / `24dp` / `16dp` / `10dp` / `999dp`).
- [ ] **9. Calm Bilingual Copy** (natural Chinese UI + familiar user-facing English nouns like `EDID`, `3DoF`, `4K`, `USB-C`, `HiDPI`, `HDCP`, `Root`, `Mac`, `Windows`).
- [ ] **10. Generous Negative Space & Zero Duplicate Navigation** (Page 1 = Quick Toggles, not duplicate rail jump cards).
- [ ] **11. Zero Internal System IDs in Primary UI** (NO `Task #12`, `com.xreal.*`, `WiredMirrorGen3`, `aura-*`, `axrpuck`, `Preset C`, `KMI`, `UP1A.*`, `_a`/`_b`, `LT7911UXC`, `PM8550B`, `IQS9150`, `/dev/hidg0`, `/data/adb/...`, `127.0.0.1:19837`, `SHA256SUMS.txt`, `99_aurahacks.sh`, hook counts, or hex SHAs outside collapsed `诊断详情` drawers!).

---

## 6. Pure Android View / Canvas / Drawable Implementation Blueprint

Compiles directly with `aapt2` + `javac --release 11` against Android 14 `android.jar` (zero Compose/AppCompat):

- **`app/res/values/{colors,styles}.xml`** + **22 monochrome `ic_xr_*.xml` `VectorDrawable`s**.
- **`UiLabels.java`**: Loads cached full-color `40dp × 40dp` (`10dp` clipped) App Icons via `PackageManager.getApplicationIcon(pkg)` (`QUERY_ALL_PACKAGES` already declared), maps `com.xreal.wiredmirror*` → `"Mac 有线投屏"`, formats clean resolution/aspect subtitles omitting `Task #id`.
- **Custom Pure-SDK Views (`com.xreal.aurahacks.ui`)**: `XrDrawables`, `XrSwitch`, `XrSlider`, `XrSegmentedBar`, `XrPreferenceRow`, `XrExpandableSection`, `XrStatusChip`, `XrSpatialDialog`, `CurvedDiagramView` (exact §4.4 concave Bézier + FOV cone), and `EdidCompareTableView` (read-only 3-column `TableLayout` with active-column tonal highlight, `clickable=false`).
- **Overlay Parity**: Apply the same Material 3 Spatial Dark tokens, `XrSlider`, `XrSegmentedBar`, Rule #11, and `40dp` native App Icons to `CurvedPanelSheet`, `TempleHudView`, and `TouchpadOverlayView`.
