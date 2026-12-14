# AuraHacks Android XR Native Design System

> **Target Platform**: XREAL Aura Puck (`axrpuck`, Android 14 / API 34, Android XR / SpaceFlinger)
> **Design Foundation**: Material 3 Expressive for Android XR · Spatial Glass · System Settings Native Language
> **Implementation Constraint**: Pure Android Platform SDK (`android.*`, `javac --release 11`, `aapt2`, **zero** Jetpack Compose / AndroidX / AppCompat dependencies)
> **Interactive Reference Mockup**: [aurahacks_xr_mockup.html](mockups/aurahacks_xr_mockup.html)

---

## 1. Design Philosophy: Calm, Restrained, System-Native

AuraHacks runs floating in 3D space over a user's real-world passthrough or virtual workspace at ~1.2m–2.0m perceived optical distance on Micro-OLED lenses. Every visual decision exists to make AuraHacks feel **indistinguishable from Google's native Android XR System Settings**:

1. **Tonal Hierarchy Over Decorative Borders**: Depth comes from a disciplined 5-step dark neutral-slate tonal ramp (`#111318` → `#16181E` → `#1B1D22` → `#262930` → `#31353E`), never neon outlines, glowing cards, or rainbow buttons.
2. **One Restrained Accent Family**: Google Android XR Tonal Blue (`#A8C7FA` / `#004A77`) carries all interactive selection and primary intent. Semantic colors (sage green, warm amber, soft coral) appear *only* for real hardware/system health states, always muted inside low-contrast dark tonal containers.
3. **Optical Comfort on Micro-OLED**: Avoid harsh `#FFFFFF` text (causes optical halation/bloom on bright OLED waveguides) and pure `#000000` UI backgrounds (causes black smear during head rotation). Primary ink is `#E3E3E8` on `#111318` / `#1B1D22`.
4. **Spatial Ergonomics First**: Eye-gaze + hand-pinch and 3DoF wrist laser have higher angular jitter than a desktop mouse. Every interactive control enforces a **`56dp` minimum hit target**, **`≥14sp` minimum body typography**, and immediate **`+8%` white hover state-layer feedback** before pinch/click.
5. **Progressive Disclosure Over Text Walls**: Primary surfaces show only scannable controls with **at most 1-line concise Chinese subtitles** (retaining English technical identifiers). Advanced tuning parameters, CLI guides, and diagnostic details live inside collapsible **Expandable Rows** (collapsed by default).
6. **Modular Information Architecture**: Navigation reflects AuraHacks v4's decoupled architecture — **Overview**, **4 standalone feature modules** (`aura-refresh-rate`, `aura-dpin-ultrawide`, `aura-curved-panels`, `aura-spatial-mouse`), and **System & OTA Guardian** (`aurahacks-core`).

---

## 2. Information Architecture (6-Page Spatial Navigation)

Replacing the legacy 13-item emoji sidebar with 6 calm, system-native destinations:

| # | Rail Label (ZH) | Module Scope | Primary Controls | Progressive Disclosure (Collapsed) |
| :-: | :--- | :--- | :--- | :--- |
| 1 | **总览** | Overview | Conditional Pending-OTA Inline Banner · 2×2 Decoupled Module Status Grid · Top 3 Quick Toggles (`3DoF 激光`, `自动休眠`, `防手势误触`) · 3 Tonal Quick Actions (`曲面浮层`, `测试 LRA`, `镜框 HUD`) | — |
| 2 | **刷新率** | `aura-refresh-rate` | 4-way Segmented Mode Bar (`Auto` / `60 Hz` / `72 Hz` / `90 Hz`) · Live Output Readback · Boot Lock Status | `模块详情与自愈摘要` (`xr-hz`, `60_90_unlock`, SHA-256) |
| 3 | **有线显示** | `aura-dpin-ultrawide` | Preset C v2.0.1 Status Strip (`LT7911UXC`, `CamX 6-Mode`, `HDCP`) · 6-Row Native Resolution Table · Link to USB HID | `线材要求与固件部署指引` (`dpin-edid`, `aura-display`) |
| 4 | **曲面与锐度** | `aura-curved-panels` | Global Wrap Strength Slider (`0%–150%`) + 4 Preset Chips · Aspect Scope Segmented Bar · Supersampling Selector (`1.0×–3.0×`) · Per-Window Override List · Floating Overlay Trigger | `SpaceFlinger v4 核心机制` (Hook 13, 4K Clamp) |
| 5 | **指针与触控** | `aura-spatial-mouse` | 4 Grouped Categories: ① `3DoF 绝对激光指针` · ② `触控板与 LRA 线性马达` (incl. live IQS9150 pressure bar) · ③ `有线投屏直控电脑 (USB HID)` · ④ `手势防误触与镜框按键 HUD` | `高级指向与视野参数` (FOV Scale, Walk Sleep, Clutch, Invert X/Y) · `触控板进阶与浮窗叠加层` (Deadzone, Scroll/Pad Sens, Overlay Alpha/Y) |
| 6 | **系统与守护** | `aurahacks-core` | 5-Row Decoupled Self-Healing Health List (`hz`, `dpin`, `curved`, `input` + `aurahacks-core` KSU/HID; supports per-module `ok`/`partial`/`disabled`/`failed` isolation) · A/B Slot OTA Root Guardian + Safe Reboot · PMIC 80% Bypass Charging · Multi-Audio Focus · GitHub Releases Self-Updater | `权限诊断与 KernelSU Root 指引` (Live checks, Permission buttons, Unlock summary) |

---

## 3. Design Token Reference

### 3.1 Color Tokens — Surface & Tonal Container Ramp (Dark Spatial Glass)

| Token Name | Hex (Opaque) | Spatial Glass Alpha | Android Resource Name | Usage |
| :--- | :---: | :---: | :--- | :--- |
| `surface` | `#111318` | `#F0111318` (94%) | `@color/xr_surface` | Root `SpatialPanel` window canvas |
| `surfaceContainerLow` | `#16181E` | `#F516181E` (96%) | `@color/xr_surface_container_low` | Left Navigation Rail bed, recessed metric wells |
| `surfaceContainer` | `#1B1D22` | `#FF1B1D22` (100%) | `@color/xr_surface_container` | Grouped Preference Cards, 2×2 Overview Module Tiles |
| `surfaceContainerHigh` | `#262930` | `#FF262930` (100%) | `@color/xr_surface_container_high` | Tonal Secondary Buttons, Segmented Track, Switch Off-Track, `SpatialDialog` |
| `surfaceContainerHighest` | `#31353E` | `#FF31353E` (100%) | `@color/xr_surface_container_highest` | Slider Inactive Track, Nested Sub-Cards, Pressed Tonal Fill |
| `surfaceRim` | `#FFFFFF` @ 10% | `#1AFFFFFF` | `@color/xr_surface_rim` | `1dp` specular rim around root `SpatialPanel` & `SpatialDialog` |

### 3.2 Color Tokens — Primary Tonal Accent (Single Accent Discipline)

| Token Name | Hex | Contrast vs Pair | Android Resource Name | Usage |
| :--- | :---: | :---: | :--- | :--- |
| `primary` | `#A8C7FA` | 10.6:1 vs `onPrimary` | `@color/xr_primary` | Checked Switch Track, Slider Active Track & Handle, Primary Filled CTA, Focus Ring |
| `onPrimary` | `#062E6F` | 10.6:1 vs `primary` | `@color/xr_on_primary` | Text/icons on Primary Filled CTA, Checked Switch Thumb |
| `primaryContainer` | `#004A77` | 8.7:1 vs `onPrimaryContainer` | `@color/xr_primary_container` | Active Navigation Rail Pill, Selected Segmented Pill, Primary Tonal Button |
| `onPrimaryContainer` | `#D3E3FD` | 8.7:1 vs `primaryContainer` | `@color/xr_on_primary_container` | Active Navigation Icon & Label, Selected Segmented Label, Tonal CTA Ink |

### 3.3 Color Tokens — Text, Icons & Outlines

| Token Name | Hex | Opacity Equiv. | Android Resource Name | Usage |
| :--- | :---: | :---: | :--- | :--- |
| `onSurface` | `#E3E3E8` | ~90% cool white | `@color/xr_on_surface` | Page titles, preference labels, active values, primary icons |
| `onSurfaceVariant` | `#9EA3AE` | ~64% cool gray | `@color/xr_on_surface_variant` | 1-line subtitles, category eyebrows, inactive nav icons/text |
| `onSurfaceMuted` | `#757A86` | ~48% cool gray | `@color/xr_on_surface_muted` | Monospace SHA hashes, timestamps, secondary metadata |
| `outline` | `#444954` | — | `@color/xr_outline` | Unchecked Switch border (`2dp`), Outlined button stroke (`1dp`) |
| `outlineVariant` | `#2B2F38` | `rgba(255,255,255,0.08)` | `@color/xr_outline_variant` | Hairline `1dp` dividers between rows inside a Preference Card |

### 3.4 Color Tokens — Semantic Health States (Restrained Tonal Pairs)

Never use pure saturated RGB (`#00FF00`, `#FFAA00`, `#FF0000`) or glowing neon borders. All status chips and inline banners use muted dark tonal containers with soft pastel foregrounds:

| Semantic Role | Container Fill | Foreground Ink | Status Dot | Android Resource Prefix | Usage |
| :--- | :---: | :---: | :---: | :--- | :--- |
| **Healthy / Active** | `#172B21` | `#8FD5A6` | `#6DD58C` | `xr_status_ok_*` | Daemon connected, module self-healed, KMI compatible, bypass active |
| **Warning / Pending** | `#322613` | `#F5C77E` | `#F0B454` | `xr_status_warn_*` | Pending OTA awaiting Root preservation, fallback software mode |
| **Error / Blocked** | `#381C1E` | `#F2B8B5` | `#E88B86` | `xr_status_err_*` | KMI mismatch (migration blocked), patch rollback, missing permission |
| **Neutral / Info** | `#232730` | `#B5BAC6` | `#8E94A2` | `xr_status_neutral_*` | Module idle, off/standby, informational tag (`Preset C`, `v4.0`) |

### 3.5 Interaction State Layers (Gaze + 3DoF Laser + Hand Pinch)

Because Android XR uses multi-modal spatial pointing (eye-gaze, hand ray, 3DoF Puck laser, touch), **every interactive view must visibly respond on hover before click/pinch**:

| Interaction State | State Layer Overlay | Additional Spatial Cue | Android View State |
| :--- | :--- | :--- | :--- |
| **Rest** | `0%` | Base tonal surface | Default |
| **Hover / Gaze / Laser** | `#14FFFFFF` (`+8%` white) | Subtle `1.5dp` outer focus halo (`#4DA8C7FA`, 30% `primary`) on cards/pills | `android:state_hovered="true"` |
| **Focus (D-Pad / A11y)** | `#1AFFFFFF` (`+10%` white) | `2dp` crisp focus ring (`#A8C7FA`) | `android:state_focused="true"` |
| **Pressed / Pinch-Down** | `#1FFFFFFF` (`+12%` white) | `RippleDrawable` (`#26A8C7FA`); optional `0.985×` press scale (`80ms`) | `android:state_pressed="true"` |
| **Disabled** | Container `12%` `#E3E3E8`, Ink `38%` `#E3E3E8` | Non-interactive, no hover highlight | `android:state_enabled="false"` |

### 3.6 Shape & Corner Radius Tokens (Material 3 Expressive for XR)

| Token | Radius | Mapping |
| :--- | :---: | :--- |
| `shapePanel` | `32dp` | Floating `SpatialPanel` outer window (`extraLargeIncreased`) |
| `shapeDialog` | `28dp` | `SpatialDialog` modal surface (`extraLarge`) |
| `shapeCard` | `24dp` | Grouped Settings Card, 2×2 Overview Module Card, Inline Alert Banner |
| `shapeSubCard` | `16dp` | Nested sub-containers (A/B Slot tiles, Telemetry strips, Inner code blocks) |
| `shapePill` | `999dp` (Full) | Navigation Rail active indicator, Buttons, Segmented Controls, Switches, Filter Chips, Status Chips |

### 3.7 Spatial Spacing & Layout Grid (`1280 × 800dp` 16:10 Reference Panel)

- **Base Grid**: `4dp` micro-grid, `8dp` standard rhythm.
- **Panel Outer Frame**: `1280dp × 800dp` (16:10 native XREAL Aura aspect ratio; scales fluidly down to `960dp × 600dp`).
- **Left Navigation Rail**: `264dp` fixed width (`16dp` horizontal padding, `24dp` top padding, `4dp` gap between `56dp`-tall rail items).
- **Content Pane**: Flex `1` (`max-width: 840dp` centered or `32dp` horizontal inset, `28dp` top padding, `40dp` bottom scroll clearance).
- **Card Padding**: `20dp` horizontal, `16dp` vertical for summary/grid cards; `0dp` vertical for grouped preference lists where each row provides `20dp` horizontal × `14dp` vertical padding.
- **Section Gap**: `24dp` between distinct `PreferenceCategory` groups; `16dp` grid gutter on the 2×2 Overview grid.
- **Minimum Hit Target**: **`56dp × 56dp`** for all buttons, rail items, preference rows, sliders, and segmented choices (visual pill may be `44dp–48dp` centered inside a `56dp` hit box with `4dp–6dp` invisible hit-slop).

### 3.8 Typography Scale (XR Distance-Optimized, Mixed ZH + EN)

Font stack: `Roboto` / `Noto Sans CJK SC` (`Typeface.create("sans-serif", ...)` / `"sans-serif-medium"` on Android 14). Monospace telemetry/SHAs use `Typeface.MONOSPACE` (`Roboto Mono`).

| Role | Size | Weight | Line Height | Letter Spacing | Usage |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `headlineLarge` | `28sp` | Medium (500) | `36sp` | `-0.01em` | Spatial Page Title (`总览`, `空间指针与触控`) |
| `titleLarge` | `20sp` | Medium (500) | `26sp` | `0` | `SpatialDialog` Title, Overview Metric Hero Value |
| `titleMedium` | `16sp` | Medium (500) | `22sp` | `0.005em` | Preference Row Title, Module Card Title, Button Label |
| `titleSmall` | `14sp` | Medium (500) | `20sp` | `0.02em` | Category Eyebrow (`PreferenceCategory`), Rail Label (`15sp`), Segmented Label, Chip Label |
| `bodyMedium` | `14sp` | Regular (400) | `20sp` | `0.01em` | **1-line Preference Subtitle**, Dialog Body, Readback Values (**hard floor: 14sp**) |
| `labelMedium` | `12sp` | Medium (500) | `16sp` | `0.03em` | Compact Status Chips (`已自愈`, `v4.0`), Monospace SHA / Module IDs (`aura-refresh-rate`) |

> **Hard Floor Rule**: Interactive body copy and subtitles must never drop below `14sp`. Only non-interactive metadata pills and monospace IDs may use `12sp`–`13sp`.

---

## 4. Component Specifications

### 4.1 Left Navigation Rail (Android XR Settings Pattern)
- **Width**: `264dp` fixed (`surfaceContainerLow` `#16181E`, separated from detail pane by a single `1dp` `outlineVariant` divider or clean `0dp` tonal step).
- **Top Brand Header**: `20dp` top/side inset. Monochrome `28dp` AuraHacks vector glyph + `AuraHacks` (`18sp` Medium `#E3E3E8`) + subtle single-line connection status chip below (`● 已连接 · 90 Hz` in `12sp`, never flashing).
- **Rail Item**: `56dp` height, `999dp` pill corner radius, `16dp` left/right inner padding, `14dp` icon-to-label gap.
  - **Leading Icon**: `24dp` Material Symbols Rounded monochrome vector (no emojis).
  - **Label**: `15sp` single line (NO second-line subtitle clutter in the rail!).
  - **Trailing Cue (Optional)**: `8dp` amber status dot (`#F0B454`) *only* on `系统与守护` when a pending OTA awaits Root preservation.
  - **Selected State**: `#004A77` (`primaryContainer`) fill, `#D3E3FD` (`onPrimaryContainer`) icon + Medium text. No harsh glowing stroke.
  - **Hover State**: `+8%` white overlay (`#14FFFFFF`).

### 4.2 Spatial Page Header
- Height: `wrap_content`, `24dp` bottom margin.
- Left: Page Title (`28sp` Medium `#E3E3E8`) + optional 1-line module descriptor (`14sp` `#9EA3AE`, e.g., `独立模块 · aura-refresh-rate`).
- Right: Single restrained **Status Chip** (`已激活`, `Preset C v2.0.1`, `SpaceFlinger v4`) — maximum 1 chip in the header.

### 4.3 Grouped Settings List (`PreferenceCategory` + Preference Card)
Directly mirrors Google Android 14/15/XR Settings:
- **Category Eyebrow**: Sits *outside and above* the card (`14sp` Medium `#A8C7FA` or `#9EA3AE`, `16dp` left inset, `10dp` bottom margin).
- **Card Container**: `surfaceContainer` (`#1B1D22`), `24dp` corner radius, `0dp` harsh border (or subtle `1dp` `#0DFFFFFF` hairline for Spatial Glass legibility).
- **Preference Row**:
  - Minimum height: `64dp` (single-line) or `72dp` (with 1-line subtitle).
  - Padding: `20dp` horizontal, `14dp` vertical.
  - Internal Dividers: `1dp` `#2B2F38` inset `20dp` from left and right edges (never touching card corners).
  - Left column: Optional `24dp` monochrome icon (`#9EA3AE`, `16dp` right margin) + Title (`16sp` `#E3E3E8`) + **max 1-line** Subtitle (`14sp` `#9EA3AE`, `2dp` top gap, `ellipsize="end"`).
  - Right column: Control widget (`XrSwitch`, `StatusChip`, value text + chevron `>`, or compact tonal button). Entire row is clickable for switches/navigation and exhibits `+8%` white hover feedback.

### 4.4 Material 3 Pill Switch (`XrSwitch`)
- **Outer Hit Area**: `56dp × 56dp` minimum (in addition to full-row tap on switch preference rows).
- **Track**: `52dp × 32dp`, `16dp` (full pill) radius.
  - **OFF**: Fill `#262930` (`surfaceContainerHigh`), `2dp` stroke `#8E9199` (`outline`).
  - **ON**: Fill `#A8C7FA` (`primary`), no stroke.
- **Thumb (Handle)**:
  - **OFF**: `16dp` circle, fill `#8E9199` (`#9EA3AE`), centered vertically at `8dp` from left edge.
  - **ON**: `24dp` circle, fill `#062E6F` (`onPrimary`), centered vertically at `4dp` from right edge, optional `14dp` crisp checkmark glyph in `#A8C7FA`.
  - **Pressed**: Expands to `28dp` (`150ms` cubic-bezier spring).

### 4.5 Segmented Choice Bar (`XrSegmentedBar`)
Used for mutually exclusive options (e.g., Refresh Rate `Auto / 60 / 72 / 90 Hz`, Handedness `右手 / 左手`, HID Mode `绝对定位 / 相对鼠标`, Aspect Scope, Supersampling, Dimming Levels):
- **Container**: Full-pill (`999dp`) outer track, `48dp` visual height (`56dp` hit target with `4dp` vertical padding), `#262930` (`surfaceContainerHigh`) fill, `4dp` inner padding (`1dp` `#3A3F4A` subtle border optional).
- **Segment Item**: Equal-weight `flex: 1`, `40dp` height, `999dp` radius, `14sp` Medium.
  - **Unselected**: Transparent fill, `#C4C7D0` ink. Hover adds `+8%` white.
  - **Selected**: `#004A77` (`primaryContainer`) fill, `#D3E3FD` (`onPrimaryContainer`) ink + leading `16dp` monochrome checkmark icon.
- **Zero Rainbow Colors**: Every segment shares the exact same tonal token regardless of whether it is `Auto`, `60 Hz`, or `90 Hz`.

### 4.6 Spatial Slider with Subtle Tick Marks (`XrSlider`)
Used for continuous or stepped numeric parameters (Wrap Strength, Laser Sensitivity, LRA Strength, Force Threshold, Bypass Limit, etc.):
- **Hit Target**: `56dp` vertical touch/laser drag height.
- **Header Row**: Label (`16sp` `#E3E3E8`) on left + live formatted value pill/text (`14sp` Medium `#A8C7FA`, tabular numerals `fontFeatureSettings="tnum"`) on right.
- **Track (M3 Expressive Style)**:
  - **Active Track**: `12dp` height, `6dp` rounded left cap (`2dp` inner gap before handle), fill `#A8C7FA` (`primary`).
  - **Inactive Track**: `12dp` height, `6dp` rounded right cap (`2dp` inner gap after handle), fill `#31353E` (`surfaceContainerHighest`).
  - **Subtle Tick Dots** (for stepped/preset sliders): `4dp` circles centered on the track (`#062E6F` @ 55% on active track, `#9EA3AE` @ 45% on inactive track).
- **Handle**: Vertical pill `4dp × 32dp` (`2dp` radius) in `#A8C7FA` (widens to `6dp` or gains `40dp` `+10%` halo on hover/drag) — unmistakable under 3DoF laser and eye-gaze!

### 4.7 Buttons & Action Hierarchy (Max 3 Visual Styles)
All buttons are **full-pill (`999dp`)**, `48dp` visual height inside a `56dp` hit zone, `24dp` horizontal padding, `14sp–15sp` Medium text, optional `18dp` leading monochrome vector icon (`8dp` gap).

| Variant | Fill | Border | Ink | When to Use |
| :--- | :---: | :---: | :---: | :--- |
| **Primary Filled** | `#A8C7FA` | None | `#062E6F` | Max 1 per screen/dialog for primary commitment (e.g. `保留 Root 并准备重启`, Dialog confirm) |
| **Filled Tonal** | `#004A77` | None | `#D3E3FD` | Key module actions (`打开曲面浮层`, `校验并安装`, `自动锁定当前屏`) |
| **Secondary Tonal / Outlined** | `#262930` (or transparent) | None (or `1dp #444954`) | `#E3E3E8` | Utility & secondary actions (`测试 LRA 震感`, `刷新状态`, `检查更新`, `取消`) |

### 4.8 Status Chips & Inline Alert Banner
- **Status Chip**: `28dp` height, `12dp` horizontal padding, `999dp` pill radius, `12sp` Medium text + optional `6dp` leading dot. Uses exact Semantic Tonal Pairs (§3.4). Zero hard `1dp` bright neon borders.
- **Inline Alert Banner** (Pending OTA on Overview & System pages):
  - Container: `surface` Warning fill `#322613`, `24dp` corner radius, `1dp` subtle border `rgba(245, 199, 126, 0.22)`, `20dp` padding.
  - Layout: `24dp` monochrome warning icon (`#F5C77E`) + crisp title (`15sp` Medium `#F5C77E`) + 1-line description (`14sp` `#E7D4B5`) + trailing pill action button (`前往处理`, `#4D3A1C` fill, `#FBE3B8` ink).

### 4.9 Progressive Disclosure (Expandable Settings Row)
- Visuals: Standard `64dp` preference row at the bottom of a card (or standalone `24dp` card) with title (`15sp` Medium `#E3E3E8`), 1-line summary of what's inside (`14sp` `#9EA3AE`, e.g., `死区、滚动惯性、光标速度与触控板浮窗`), and trailing `24dp` monochrome chevron (`keyboard_arrow_down`) that rotates smoothly `180°` when open.
- Expanded Body: Reveals smoothly inside the same card with `1dp` top hairline (`#2B2F38`), keeping visual grouping unbroken.

### 4.10 Spatial Confirmation Dialog (`SpatialDialog`)
Used for destructive or reboot actions (OTA Reboot, Self-Update Install):
- Scrim: `#99000000` (60% dark dim over the panel).
- Container: `480dp` max width, `#262930` (`surfaceContainerHigh`), `28dp` corner radius, `1dp` `#1AFFFFFF` spatial rim, `24dp` padding.
- Structure: `24dp` monochrome icon (`#A8C7FA`) → Title (`20sp` Medium `#E3E3E8`) → Structured key-value summary well (`#1B1D22`, `16dp` radius) + concise 2-line confirmation copy (`14sp` `#9EA3AE`) → Right-aligned pill buttons (`暂不重启` Secondary + `立即重启` Primary Filled).

---

## 5. Anti-"Vibe Coding" Checklist (Mandatory UI Review Gate)

Every UI PR or new overlay screen MUST pass all 10 gates before merge:

- [ ] **ZERO Emojis in UI Chrome**: No `⚡`, `✦`, `✋`, `◎`, `◐`, `🖱`, `🖥`, `🔋`, `♫`, `🛡`, `🔑`, `⚠️`, `🔄`, `⏳`, `✓`, `✗` in titles, nav items, buttons, badges, or banners. Use `24dp` monochrome Material Symbols `VectorDrawable`s.
- [ ] **ZERO Rainbow / Random Button Colors**: Never assign arbitrary per-button RGB fills (`purple`, `teal`, `cyan`, `deep blue`, `orange`). Strictly use the 3 button variants in §4.7.
- [ ] **ZERO Saturated Neon Glows or Bright Borders**: Never stroke dark cards with `#38BDF8`, `#FBBF24`, or glowing CSS `box-shadow` accents. Use tonal elevation steps + max `10%` white subtle rims.
- [ ] **Max 1-Line Subtitles on Primary Controls**: Every visible Switch/Slider/Navigation row subtitle fits cleanly on **1 line** (`≤ 26` CJK chars + English technical terms). Move multi-sentence explanations into collapsed Expandable Rows.
- [ ] **Minimum `14sp` Readable Body Text**: No `10.3sp`, `11.5sp`, or `12sp` paragraph walls.
- [ ] **Minimum `56dp` Interactive Hit Targets**: Every clickable row, nav pill, switch, slider, segmented button, and dialog button has `≥56dp` hit height.
- [ ] **Mandatory Spatial Hover States**: Every interactive element sets a `StateListDrawable` / `RippleDrawable` responding to `android:state_hovered="true"` (`+8%` white).
- [ ] **Consistent Corner Radii**: Only `32dp` (panel), `28dp` (dialog), `24dp` (cards), `16dp` (nested wells), and `999dp` (pills). No random `10dp` / `14dp` mixes.
- [ ] **Bilingual Consistency**: Crisp Chinese UI labels (`刷新率`, `旁路充电`, `空间曲面`) paired with canonical English technical nouns (`3DoF`, `LRA`, `DP-In`, `USB HID`, `KMI`, `SpaceFlinger`, `KernelSU`, `SHA-256`).
- [ ] **Generous Negative Space**: At least 30% open tonal surface per viewport; never pack more than 2 primary controls side-by-side without `12dp+` spacing.

---

## 6. Pure Android View / Canvas / Drawable Implementation Blueprint

Because AuraHacks compiles directly with `aapt2` + `javac --release 11` against Android 14 `android.jar` (**zero Compose / AppCompat / Material library jars**), the engineering team should implement this Design System via a lightweight `com.xreal.aurahacks.ui` package + XML resources:

### 6.1 Resource Files (`app/res/`)

1. **`app/res/values/colors.xml`** — Define every token from §3.1–§3.4 (`xr_surface` `#111318`, `xr_surface_container` `#1B1D22`, `xr_primary` `#A8C7FA`, `xr_primary_container` `#004A77`, etc.).
2. **`app/res/values/styles.xml`** — Replace `Theme.DeviceDefault.NoActionBar` with `Theme.AuraXR`:
   ```xml
   <style name="Theme.AuraXR" parent="@android:style/Theme.DeviceDefault.NoActionBar">
       <item name="android:windowBackground">@color/xr_surface</item>
       <item name="android:colorBackground">@color/xr_surface</item>
       <item name="android:colorAccent">@color/xr_primary</item>
       <item name="android:textColorPrimary">@color/xr_on_surface</item>
       <item name="android:textColorSecondary">@color/xr_on_surface_variant</item>
       <item name="android:statusBarColor">@color/xr_surface</item>
       <item name="android:navigationBarColor">@color/xr_surface</item>
   </style>
   ```
3. **`app/res/drawable/ic_xr_*.xml`** — Monochrome `24dp × 24dp` `VectorDrawable` icons (Material Symbols Rounded paths, `android:fillColor="#FFFFFFFF"`, tinted dynamically via `Drawable.setTint(color)`):
   - Navigation (6): `ic_xr_dashboard`, `ic_xr_speed`, `ic_xr_monitor`, `ic_xr_panorama_wide`, `ic_xr_near_me`, `ic_xr_verified_user`
   - Inline/Controls: `ic_xr_vibration`, `ic_xr_touch_app`, `ic_xr_pan_tool`, `ic_xr_glasses`, `ic_xr_usb`, `ic_xr_bolt`, `ic_xr_volume_up`, `ic_xr_system_update`, `ic_xr_refresh`, `ic_xr_chevron_down`, `ic_xr_chevron_right`, `ic_xr_check`, `ic_xr_warning`, `ic_xr_restart`

### 6.2 Reusable `XrTokens.java` & Spatial Interactive Drawables

Build a single stateless helper `XrDrawables.java` to eliminate ad-hoc `GradientDrawable` boilerplate:

- **`makeInteractivePill(int baseColor, int strokeColor, int strokePx, float radiusPx)`**:
  - Wraps a `StateListDrawable` inside a `RippleDrawable(ColorStateList.valueOf(0x26A8C7FA), content, mask)`:
    - `state_hovered`: `LayerDrawable` = `[baseRoundedRect, overlay(#14FFFFFF)]` + optional `1.5dp` `#4DA8C7FA` focus halo.
    - `state_focused`: `LayerDrawable` = `[baseRoundedRect, overlay(#1AFFFFFF)]` + `2dp` `#A8C7FA` ring.
    - Default: `baseRoundedRect`.
  - Crucially, call `view.setFocusable(true)` and `view.setHovered(false)` support; Android XR's pointer/gaze dispatcher automatically drives `View.onHoverEvent()` → `state_hovered`!
- **`makeCardBackground(ctx)`**: `GradientDrawable` with `COLOR_SURFACE_CONTAINER` (`#1B1D22`), `24dp` radius, subtle `1dp` `#0FFFFFFF` hairline.
- **Spatial Window Clipping**: On the root `LinearLayout` inside `MainActivity`, set `setClipToOutline(true)` with a `ViewOutlineProvider` rounded to `32dp` when running in window/freeform mode (SpaceFlinger already clips XR panels at `32dp`, and setting matching corner outline guarantees visual parity in the Android XR Emulator too).

### 6.3 Pure-SDK Custom Views (`app/src/com/xreal/aurahacks/ui/`)

| Custom View Class | Base Class | Exact Canvas / Geometry Implementation |
| :--- | :--- | :--- |
| **`XrSwitch`** | `View` (implements `Checkable`) | Measures `56dp × 56dp` hit area; draws `52dp × 32dp` centered pill track (`Canvas.drawRoundRect`), interpolates thumb radius (`8dp` off → `12dp` on → `14dp` pressed) and X-center via `ValueAnimator` (`160ms`, `DecelerateInterpolator`), draws vector checkmark inside ON thumb. Calls `setHovered()` invalidation for `+8%` halo. |
| **`XrSlider`** | `View` (touch + hover drag) | Measures `MATCH_PARENT × 56dp`; draws `12dp`-tall rounded active track (`#A8C7FA`) and inactive track (`#31353E`) with `4dp` gap on each side of the `4dp × 32dp` vertical pill thumb (`#A8C7FA`). Draws optional `4dp` tick dots at preset stops. Handles `ACTION_DOWN/MOVE/UP` + `requestDisallowInterceptTouchEvent(true)` so parent `ScrollView` never steals horizontal drags. |
| **`XrSegmentedBar`** | `LinearLayout` | Horizontal `48dp` visual pill (`56dp` outer vertical hit padding), `#262930` background, equal-weight `TextView` children with `CompoundDrawable` (`ic_xr_check` visible on active item only), active item switches background to `#004A77` pill (`999dp`). |
| **`XrPreferenceRow`** | `LinearLayout` | Factory for Switch rows, Value/Chevron rows, and Action rows. Enforces `minHeight = 64dp` (`72dp` with subtitle), `20dp` horizontal padding, `maxLines = 1` + `TruncateAt.END` on subtitle, full-row hover `StateListDrawable` + `RippleDrawable`. |
| **`XrExpandableSection`** | `LinearLayout` | Header `XrPreferenceRow` with `ImageView` chevron (`animate().rotation(expanded ? 180f : 0f).setDuration(180)`), toggling child container `View.VISIBLE` / `View.GONE` (optionally with `TransitionManager.beginDelayedTransition(parent)` — native since API 19!). |
| **`XrStatusChip`** | `TextView` | `28dp` height pill, `12sp` Medium, leading `6dp` `GradientDrawable` oval dot (`setCompoundDrawables`), binds directly to `StatusTone { OK, WARN, ERROR, NEUTRAL }`. |
| **`XrSpatialDialog`** | `Dialog` | `Window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT))`, custom `LinearLayout` with `#262930` `28dp` rounded card + `1dp` `#1AFFFFFF` rim + `480dp` max width + full-pill M3 action row. Replaces raw system `AlertDialog.Builder`. |

### 6.4 Overlay Consistency (`CurvedPanelSheet`, `TempleHudView`, `TouchpadOverlayView`)

To keep the entire AuraHacks experience visually unified outside `MainActivity`:
- **`CurvedPanelSheet`**: Migrate from `#E8131A26` / `#4D8AB4F8` glowing blue border to `#F01B1D22` + `1dp` `#1AFFFFFF` spatial rim, `28dp` corner radius, `XrSlider`, and `XrSegmentedBar`.
- **`TempleHudView`**: Keep the ultra-clean pill HUD aesthetic, adopting `#F01B1D22` surface, `#A8C7FA` active indicator bar, and monochrome `20dp` icons (`brightness`, `dimming`, `volume`) with zero emojis.
- **`TouchpadOverlayView`**: Replace saturated cyan accents with `#A8C7FA` soft blue finger dot and `#F5C77E` subtle pressure threshold ring.

---

## 7. Verification Against Interactive Mockup

Open [docs/design/mockups/aurahacks_xr_mockup.html](mockups/aurahacks_xr_mockup.html) directly in any modern browser (zero external CDN requests, 100% self-contained) to validate:
- Full `1280 × 800` 16:10 floating Android XR `SpatialPanel` over a calm dark passthrough room simulation.
- All 6 Navigation Rail destinations, interactive switches, tick-marked sliders, segmented pills, progressive disclosure expandable rows, interactive Pending-OTA state preview toggle, live pressure bar demo, and M3 `SpatialDialog` modal preview.
- Subtle pointer-hover state layers (`+8%` white + spatial halo) mimicking eye-gaze and 3DoF laser focus.
