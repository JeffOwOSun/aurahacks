#!/usr/bin/env bash
set -euo pipefail

# AuraHacks Prebuilt Userspace Installer (Zero Android SDK / Zero NDK required — only `adb`)
# Works directly inside an extracted `aurahacks-userspace-<tag>.zip` release bundle
# or inside a source checkout after `./build_and_install.sh --build-only`.

ROOT="$(cd "$(dirname "$0")" && pwd)"
PKG="com.xreal.aurahacks"
VERBOSE=0
if [ "${1:-}" = "--verbose" ]; then
  VERBOSE=1
fi

# Auto-detect common macOS / Linux / Git Bash platform-tools paths so closing & reopening Terminal works
for _p in \
  "$HOME/Downloads/platform-tools" \
  "/opt/homebrew/bin" \
  "/usr/local/bin" \
  "$HOME/Library/Android/sdk/platform-tools" \
  "$HOME/Android/Sdk/platform-tools" \
  "/c/platform-tools"; do
  if [ -x "$_p/adb" ] && [[ ":$PATH:" != *":$_p:"* ]]; then
    export PATH="$_p:$PATH"
  fi
done

if [ -f "$ROOT/AuraHacks.apk" ] && [ -f "$ROOT/aura_inputd" ]; then
  APK_PATH="$ROOT/AuraHacks.apk"
  DAEMON_PATH="$ROOT/aura_inputd"
elif [ -f "$ROOT/build/AuraHacks.apk" ] && [ -f "$ROOT/build/aura_inputd" ]; then
  APK_PATH="$ROOT/build/AuraHacks.apk"
  DAEMON_PATH="$ROOT/build/aura_inputd"
else
  echo "ERROR: Prebuilt AuraHacks.apk and aura_inputd were not found in this folder."
  echo ""
  echo "Did you accidentally download 'Source code (zip)' from GitHub?"
  echo "  -> Go to https://github.com/JeffOwOSun/aurahacks/releases"
  echo "  -> Scroll to the bottom of the latest release, expand 'Assets',"
  echo "     and download ONLY:  aurahacks-userspace-v4.x.x.zip"
  echo ""
  echo "(Developers building from source: run ./build_and_install.sh instead.)"
  exit 1
fi

BOOT_SCRIPT="$ROOT/99_aurahacks.sh"

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: 'adb' (Android Debug Bridge) is not installed yet."
  echo ""
  echo "Quickest way to install adb:"
  echo "  macOS (Direct, no Homebrew): https://dl.google.com/android/repository/platform-tools-latest-darwin.zip"
  echo "        Unzip to ~/Downloads/platform-tools (this script finds it there automatically!)"
  echo "  macOS (with Homebrew):       brew install android-platform-tools"
  echo "  Linux (Ubuntu/Debian):       sudo apt install -y adb"
  echo "  Windows (Git Bash):          https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
  echo "        Extract to C:\\platform-tools (this script finds it there automatically!)"
  echo ""
  echo "Step-by-step beginner guide: https://github.com/JeffOwOSun/aurahacks/blob/main/docs/GETTING_STARTED.md"
  exit 1
fi

# Auto-detect XREAL Aura Puck serial (safe when multiple Android devices are connected)
if [ -n "${ADB_SERIAL:-}" ]; then
  SERIAL="$ADB_SERIAL"
else
  ADB_LIST="$(adb devices -l 2>/dev/null || true)"
  # Match an online axrpuck FIRST so unrelated unauthorized/offline phones never block setup
  SERIAL="$(echo "$ADB_LIST" | awk '/device / && (/axrpuck/ || /Android_XR_Puck/ || /product:axros/) {print $1; exit}')"
  if [ -z "$SERIAL" ]; then
    if echo "$ADB_LIST" | grep -q 'unauthorized'; then
      echo "ACTION REQUIRED: Your XREAL Aura Puck is waiting for you to tap 'Allow'!"
      echo "  1. Put on your XREAL Aura glasses (and unlock your PIN if locked)."
      echo "  2. Look for the 'Allow USB debugging?' popup (the RSA key fingerprint is normal)."
      echo "  3. Check 'Always allow from this computer' and tap Allow."
      echo "  4. Re-run: bash install_prebuilt.sh"
      echo ""
      echo "$ADB_LIST"
      exit 1
    fi
    if echo "$ADB_LIST" | grep -q 'offline'; then
      echo "Your Puck currently appears 'offline' in ADB."
      echo "  - Unplug and replug the USB-C cable (or re-run 'adb connect <ip:port>' for Wireless ADB),"
      echo "  - Wake the glasses, then re-run: bash install_prebuilt.sh"
      echo ""
      echo "$ADB_LIST"
      exit 1
    fi
  fi
fi
if [ -z "$SERIAL" ]; then
  echo "ERROR: Could not find your XREAL Aura Puck (axrpuck)."
  echo ""
  echo "Quick checklist:"
  echo "  1. Plug your computer into the Puck's Host/Charging port (NOT the Glasses port)."
  echo "  2. On Apple Silicon Macs, click 'Allow' on macOS's 'Allow accessory to connect?' popup."
  echo "  3. Make sure your USB-C cable supports data (try another cable if needed)."
  echo "  4. On the glasses: Settings -> About device -> tap Build number 7 times ->"
  echo "     Settings -> System -> Developer options -> turn ON 'USB debugging'."
  echo ""
  echo "Full beginner guide: https://github.com/JeffOwOSun/aurahacks/blob/main/docs/GETTING_STARTED.md"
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

IS_ROOT=0
if "${ADB[@]}" shell 'su -c id' >/dev/null 2>&1; then
  IS_ROOT=1
fi

echo "=== [1/4] Installing AuraHacks.apk & granting Android XR permissions ==="
"${ADB[@]}" install -r "$APK_PATH"
"${ADB[@]}" shell cmd appops set "$PKG" SYSTEM_ALERT_WINDOW allow
"${ADB[@]}" shell cmd appops set "$PKG" WRITE_SETTINGS allow
"${ADB[@]}" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS || true
"${ADB[@]}" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true

# Enable AuraAccessibilityService so the 3-ring brightness/dimming/volume HUD follows your head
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
echo "Enabled head-following 3-ring HUD overlay service (AuraAccessibilityService)."

# Prepend Quick Settings tiles cleanly (avoiding 'null' corruption and skipping Root-only Curved tile on No-Root)
CUR_TILES="$("${ADB[@]}" shell settings get secure sysui_qs_tiles | tr -d '\r\n')"
if [[ -z "$CUR_TILES" || "$CUR_TILES" == "null" ]]; then
  CUR_TILES=""
fi
HAND_TILE="custom(${PKG}/.HandGestureTileService)"
AIR_TILE="custom(${PKG}/.AirMouseTileService)"
CURVE_TILE="custom(${PKG}/.CurvedPanelTileService)"
NEW_TILES="$CUR_TILES"
prepend_tile() {
  local tile="$1"
  if [[ "$NEW_TILES" != *"$tile"* ]]; then
    if [ -n "$NEW_TILES" ]; then
      NEW_TILES="${tile},${NEW_TILES}"
    else
      NEW_TILES="${tile}"
    fi
  fi
}
prepend_tile "$AIR_TILE"
prepend_tile "$HAND_TILE"
if [ "$IS_ROOT" = "1" ]; then
  prepend_tile "$CURVE_TILE"
fi
if [[ "$NEW_TILES" != "$CUR_TILES" ]]; then
  "${ADB[@]}" shell "settings put secure sysui_qs_tiles '$NEW_TILES'"
  if [ "$IS_ROOT" = "1" ]; then
    echo "Added Quick Settings tiles: Curved Panels, Hand Gestures, Spatial Pointer"
  else
    echo "Added Quick Settings tiles: Hand Gestures, Spatial Pointer"
  fi
fi

echo "=== [2/4] Deploying native ARM64 background helper (aura_inputd) ==="
"${ADB[@]}" push "$DAEMON_PATH" /data/local/tmp/aura_inputd >/dev/null
"${ADB[@]}" shell chmod 755 /data/local/tmp/aura_inputd

if [ "$IS_ROOT" = "1" ]; then
  echo "=== [3/4] KernelSU Root detected — starting Root helper & boot auto-start ==="
  SUITE_ACTIVE="$("${ADB[@]}" shell 'su -c "[ -d /data/adb/modules/aurahacks_suite ] && [ ! -f /data/adb/modules/aurahacks_suite/disable ] && echo 1 || echo 0"' | tr -d '\r\n')"
  if [ "$SUITE_ACTIVE" != "1" ] && [ -f "$BOOT_SCRIPT" ]; then
    "${ADB[@]}" push "$BOOT_SCRIPT" /data/local/tmp/99_aurahacks.sh >/dev/null
  fi
  "${ADB[@]}" shell "su -c '
    mkdir -p /data/adb/aurahacks /data/adb/service.d
    pkill -x aura_inputd 2>/dev/null || true
    sleep 0.3
    cp /data/local/tmp/aura_inputd /data/adb/aurahacks/aura_inputd
    chmod 755 /data/adb/aurahacks/aura_inputd
    if [ \"$SUITE_ACTIVE\" != \"1\" ] && [ -f /data/local/tmp/99_aurahacks.sh ]; then
      cp -f /data/local/tmp/99_aurahacks.sh /data/adb/service.d/99_aurahacks.sh
      chmod 755 /data/adb/service.d/99_aurahacks.sh
    fi
    [ -f /data/adb/aurahacks/bypass.conf ] || echo \"1 80\" > /data/adb/aurahacks/bypass.conf
    setsid /data/adb/aurahacks/aura_inputd </dev/null >/data/adb/aurahacks/aura_inputd.log 2>&1 &
    settings put system multi_audio_focus_enabled 1 </dev/null >/dev/null 2>&1 || true
    service call audio 153 i32 1 </dev/null >/dev/null 2>&1 || true
  '"
  if [ "$SUITE_ACTIVE" = "1" ]; then
    echo "Updated Root helper cleanly (AuraHacks-Suite v4 handles permanent boot auto-start)."
  else
    echo "Deployed Root helper + KernelSU service.d permanent auto-start!"
  fi
else
  echo "=== [3/4] No-Root mode — starting background helper ==="
  "${ADB[@]}" shell "pkill -x aura_inputd || true"
  sleep 0.3
  "${ADB[@]}" shell "setsid /data/local/tmp/aura_inputd </dev/null >/data/local/tmp/aura_inputd.log 2>&1 &"
  "${ADB[@]}" shell "settings put system multi_audio_focus_enabled 1" || true
  echo "Started No-Root helper (note: re-run 'bash install_prebuilt.sh' after a Puck reboot, or unlock Root for automatic startup)."
fi

echo "=== [4/4] Launching AuraHacks Control Center & verifying ==="
sleep 0.6
"${ADB[@]}" shell am start -n "${PKG}/.MainActivity" >/dev/null
sleep 1.2

DAEMON_PID="$("${ADB[@]}" shell 'pidof aura_inputd 2>/dev/null || true' | tr -d '\r\n')"
if [ -n "$DAEMON_PID" ]; then
  echo "OK: Background helper is running (PID $DAEMON_PID)."
else
  echo "WARNING: Background helper did not stay running — showing recent log:"
  VERBOSE=1
fi

if [ "$VERBOSE" = "1" ]; then
  if [ "$IS_ROOT" = "1" ]; then
    "${ADB[@]}" shell 'su -c "tail -n 15 /data/adb/aurahacks/aura_inputd.log 2>/dev/null || true"'
  else
    "${ADB[@]}" shell 'tail -n 15 /data/local/tmp/aura_inputd.log 2>/dev/null || true'
  fi
fi

echo ""
echo "=================================================================="
echo "Done! AuraHacks v4.0 is live on your XREAL Aura Puck."
echo "Next steps:"
echo "  1. You can safely unplug the USB-C cable from your computer now!"
echo "  2. Put on your glasses — the AuraHacks Control Center is open."
echo "     (If you don't see it, open 'AuraHacks' from your Apps list.)"
echo "  3. Switch language anytime in System -> App language (EN / 中文)."
echo "  4. Instant undo anytime: reboot the Puck, or run: bash stop_daemon.sh"
echo "=================================================================="
