#!/usr/bin/env bash
set -euo pipefail

# AuraHacks Prebuilt Userspace Installer (Zero Android SDK / Zero NDK required — only `adb`)
# Works directly inside an extracted `aurahacks-userspace-<tag>.zip` release bundle
# or inside a source checkout after `./build_and_install.sh --build-only`.

ROOT="$(cd "$(dirname "$0")" && pwd)"
PKG="com.xreal.aurahacks"

if [ -f "$ROOT/AuraHacks.apk" ] && [ -f "$ROOT/aura_inputd" ]; then
  APK_PATH="$ROOT/AuraHacks.apk"
  DAEMON_PATH="$ROOT/aura_inputd"
elif [ -f "$ROOT/build/AuraHacks.apk" ] && [ -f "$ROOT/build/aura_inputd" ]; then
  APK_PATH="$ROOT/build/AuraHacks.apk"
  DAEMON_PATH="$ROOT/build/aura_inputd"
else
  echo "ERROR: Prebuilt AuraHacks.apk and aura_inputd not found in $ROOT (or $ROOT/build)."
  echo "Download the latest aurahacks-userspace-*.zip from:"
  echo "  https://github.com/JeffOwOSun/aurahacks/releases/latest"
  echo "Or build from source with: ./build_and_install.sh"
  exit 1
fi

BOOT_SCRIPT="$ROOT/99_aurahacks.sh"

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: 'adb' not found in PATH. Install Android Platform-Tools first:"
  echo "  macOS:   brew install android-platform-tools"
  echo "  Linux:   sudo apt install adb"
  exit 1
fi

# Auto-detect XREAL Aura Puck serial (safe when multiple Android devices are connected)
if [ -n "${ADB_SERIAL:-}" ]; then
  SERIAL="$ADB_SERIAL"
else
  SERIAL="$(adb devices -l | awk '/axrpuck|Android_XR_Puck|product:axros/{print $1; exit}')"
fi
if [ -z "$SERIAL" ]; then
  echo "ERROR: XREAL Aura Puck (axrpuck) not found in 'adb devices -l'."
  echo "Enable USB Debugging on your Puck, connect via USB or Wireless ADB, and retry."
  adb devices -l
  exit 1
fi

ADB=(adb -s "$SERIAL")
DEV_NAME="$("${ADB[@]}" shell getprop ro.product.device | tr -d '\r\n')"
if [ "$DEV_NAME" != "axrpuck" ]; then
  echo "ERROR: Target device $SERIAL reported ro.product.device='$DEV_NAME' (expected 'axrpuck'). Refusing to proceed."
  exit 1
fi

echo "=== Target XREAL Aura Puck: $SERIAL ==="

echo "=== [1/4] Installing AuraHacks.apk & granting Android XR permissions ==="
"${ADB[@]}" install -r "$APK_PATH"
"${ADB[@]}" shell cmd appops set "$PKG" SYSTEM_ALERT_WINDOW allow
"${ADB[@]}" shell cmd appops set "$PKG" WRITE_SETTINGS allow
"${ADB[@]}" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS || true
"${ADB[@]}" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true

# Enable AuraAccessibilityService so HUD renders in head-following MIRROR_ACCESSIBILITY_OVERLAY
A11Y_SVC="${PKG}/.AuraAccessibilityService"
CUR_A11Y="$("${ADB[@]}" shell settings get secure enabled_accessibility_services | tr -d '\r\n')"
if [[ -z "$CUR_A11Y" || "$CUR_A11Y" == "null" ]]; then
  NEW_A11Y="$A11Y_SVC"
elif [[ "$CUR_A11Y" != *"$A11Y_SVC"* ]]; then
  NEW_A11Y="${CUR_A11Y}:${A11Y_SVC}"
else
  NEW_A11Y="$CUR_A11Y"
fi
"${ADB[@]}" shell "settings put secure enabled_accessibility_services '$NEW_A11Y'"
"${ADB[@]}" shell "settings put secure accessibility_enabled 1"
echo "Enabled head-following HUD layer: $A11Y_SVC"

# Prepend Quick Settings tiles if not already present
CUR_TILES="$("${ADB[@]}" shell settings get secure sysui_qs_tiles | tr -d '\r\n')"
HAND_TILE="custom(${PKG}/.HandGestureTileService)"
AIR_TILE="custom(${PKG}/.AirMouseTileService)"
CURVE_TILE="custom(${PKG}/.CurvedPanelTileService)"
NEW_TILES="$CUR_TILES"
if [[ "$NEW_TILES" != *"$AIR_TILE"* ]]; then
  NEW_TILES="${AIR_TILE},${NEW_TILES}"
fi
if [[ "$NEW_TILES" != *"$HAND_TILE"* ]]; then
  NEW_TILES="${HAND_TILE},${NEW_TILES}"
fi
if [[ "$NEW_TILES" != *"$CURVE_TILE"* ]]; then
  NEW_TILES="${CURVE_TILE},${NEW_TILES}"
fi
if [[ "$NEW_TILES" != "$CUR_TILES" ]]; then
  "${ADB[@]}" shell "settings put secure sysui_qs_tiles '$NEW_TILES'"
  echo "Added Quick Settings tiles: 曲面与锐度, 手势开关, 空鼠增强"
fi

echo "=== [2/4] Deploying native ARM64 daemon (aura_inputd) ==="
"${ADB[@]}" push "$DAEMON_PATH" /data/local/tmp/aura_inputd
"${ADB[@]}" shell chmod 755 /data/local/tmp/aura_inputd

IS_ROOT=0
if "${ADB[@]}" shell 'su -c id' >/dev/null 2>&1; then
  IS_ROOT=1
fi

if [ "$IS_ROOT" = "1" ]; then
  echo "=== [3/4] KernelSU Root detected — installing permanent boot auto-start ==="
  if [ -f "$BOOT_SCRIPT" ]; then
    "${ADB[@]}" push "$BOOT_SCRIPT" /data/local/tmp/99_aurahacks.sh
  fi
  "${ADB[@]}" shell 'su -c "
    mkdir -p /data/adb/aurahacks /data/adb/service.d
    pkill -x aura_inputd 2>/dev/null || true
    sleep 0.3
    cp /data/local/tmp/aura_inputd /data/adb/aurahacks/aura_inputd
    chmod 755 /data/adb/aurahacks/aura_inputd
    if [ -f /data/local/tmp/99_aurahacks.sh ]; then
      cp -f /data/local/tmp/99_aurahacks.sh /data/adb/service.d/99_aurahacks.sh
      chmod 755 /data/adb/service.d/99_aurahacks.sh
    fi
    [ -f /data/adb/aurahacks/bypass.conf ] || echo \"1 80\" > /data/adb/aurahacks/bypass.conf
    setsid /data/adb/aurahacks/aura_inputd </dev/null >/data/adb/aurahacks/aura_inputd.log 2>&1 &
    settings put system multi_audio_focus_enabled 1 </dev/null >/dev/null 2>&1 || true
    service call audio 153 i32 1 </dev/null >/dev/null 2>&1 || true
  "'
  echo "Deployed Root daemon + KernelSU service.d permanent auto-start!"
else
  echo "=== [3/4] Non-root mode — starting ADB shell aura_inputd daemon ==="
  "${ADB[@]}" shell "pkill -x aura_inputd || true"
  sleep 0.3
  "${ADB[@]}" shell "setsid /data/local/tmp/aura_inputd </dev/null >/data/local/tmp/aura_inputd.log 2>&1 &"
  "${ADB[@]}" shell "settings put system multi_audio_focus_enabled 1" || true
  echo "Started non-root daemon (re-run ./install_prebuilt.sh after a Puck reboot, or unlock KernelSU for permanent boot auto-start)."
fi

echo "=== [4/4] Launching AuraHacks Control Center & verifying ==="
sleep 0.6
"${ADB[@]}" shell am start -n "${PKG}/.MainActivity"
sleep 1.2

if [ "$IS_ROOT" = "1" ]; then
  "${ADB[@]}" shell 'su -c "
    ps -A | grep -E \"aura_inputd|aurahacks\" || true
    echo \"=== DAEMON LOG ===\"
    tail -n 15 /data/adb/aurahacks/aura_inputd.log 2>/dev/null || true
    echo \"=== MULTI AUDIO FOCUS ===\"
    dumpsys audio | grep -i \"Multi Audio Focus\" | head -n 3 || true
  "'
else
  "${ADB[@]}" shell 'ps -A | grep -E "aura_inputd|aurahacks" || true'
  "${ADB[@]}" shell 'tail -n 15 /data/local/tmp/aura_inputd.log 2>/dev/null || true'
fi

echo ""
echo "Done! AuraHacks is live on your XREAL Aura Puck."
echo "Instant safety escape anytime: ./stop_daemon.sh"
