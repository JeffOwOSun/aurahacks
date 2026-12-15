#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
BUILD="$ROOT/build"

# Auto-detect Android SDK & NDK across macOS (Homebrew / Android Studio) and Linux
if [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME" ]; then
  SDK="$ANDROID_HOME"
elif [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "$ANDROID_SDK_ROOT" ]; then
  SDK="$ANDROID_SDK_ROOT"
elif [ -d "/opt/homebrew/share/android-commandlinetools" ]; then
  SDK="/opt/homebrew/share/android-commandlinetools"
elif [ -d "$HOME/Library/Android/sdk" ]; then
  SDK="$HOME/Library/Android/sdk"
elif [ -d "$HOME/Android/Sdk" ]; then
  SDK="$HOME/Android/Sdk"
else
  echo "ERROR: Android SDK not found. Set ANDROID_HOME or install android-commandlinetools + ndk."
  exit 1
fi

BT="$(ls -d "$SDK/build-tools/"* 2>/dev/null | sort -V | tail -n 1)"
PLATFORM="$(ls -d "$SDK/platforms/android-"*/android.jar 2>/dev/null | sort -V | tail -n 1)"
NDK="$(ls -d "$SDK/ndk/"* 2>/dev/null | sort -V | tail -n 1)"
CC="$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang 2>/dev/null | head -n 1)"
if [ -z "$BT" ] || [ -z "$PLATFORM" ] || [ -z "$CC" ]; then
  echo "ERROR: Missing Android build-tools, platform android.jar, or NDK clang in $SDK"
  exit 1
fi
KEYSTORE="$HOME/.android/debug.keystore"
PKG="com.xreal.aurahacks"

BUILD_ONLY=0
if [ "${1:-}" = "--build-only" ]; then
  BUILD_ONLY=1
fi

if [ "$BUILD_ONLY" = "0" ]; then
  # Auto-detect XREAL Aura Puck serial (safe when multiple Android devices are connected)
  if [ -n "${ADB_SERIAL:-}" ]; then
    SERIAL="$ADB_SERIAL"
  else
    SERIAL="$(adb devices -l | awk '/device / && (/axrpuck/ || /Android_XR_Puck/ || /product:axros/) {print $1; exit}')"
  fi
  if [ -z "$SERIAL" ]; then
    echo "ERROR: XREAL Aura Puck (axrpuck) not found in 'adb devices -l'"
    adb devices -l
    exit 1
  fi
  ADB=(adb -s "$SERIAL")
  DEV_NAME="$("${ADB[@]}" shell getprop ro.product.device | tr -d '\r\n')"
  if [ "$DEV_NAME" != "axrpuck" ]; then
    echo "ERROR: Target device $SERIAL reported ro.product.device='$DEV_NAME' (expected 'axrpuck'). Refusing to proceed."
    exit 1
  fi
  echo "=== Target Puck: $SERIAL ==="
else
  echo "=== Build-only mode (skipping ADB device deployment) ==="
fi

rm -rf "$BUILD"
mkdir -p "$BUILD/res_flat" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "=== [1/6] Compiling native ARM64 daemon (aura_inputd) ==="
"$CC" -O2 -Wall -Wextra -Werror "$ROOT/daemon/aura_inputd.c" -lm -o "$BUILD/aura_inputd"

echo "=== [2/6] Compiling Android resources & Java sources ==="
"$BT/aapt2" compile --dir "$ROOT/app/res" -o "$BUILD/res.zip"
"$BT/aapt2" link \
  -o "$BUILD/app_unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$ROOT/app/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 34 \
  --target-sdk-version 34 \
  "$BUILD/res.zip"

find "$ROOT/app/src" "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
javac --release 11 -classpath "$PLATFORM" -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "=== [3/6] Dexing, packaging & signing APK ==="
"$BT/d8" --min-api 34 --lib "$PLATFORM" --output "$BUILD/dex" $(find "$BUILD/classes" -name "*.class")
cp "$BUILD/app_unsigned.apk" "$BUILD/app_dex.apk"
(cd "$BUILD/dex" && zip -q -u "$BUILD/app_dex.apk" classes.dex)
"$BT/zipalign" -f 4 "$BUILD/app_dex.apk" "$BUILD/app_aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass android -alias androiddebugkey \
    -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out "$BUILD/AuraHacks.apk" "$BUILD/app_aligned.apk"
"$BT/apksigner" verify "$BUILD/AuraHacks.apk"

if [ "$BUILD_ONLY" = "1" ]; then
  ls -lh "$BUILD/aura_inputd" "$BUILD/AuraHacks.apk"
  echo "Build-only succeeded!"
  exit 0
fi

echo "=== [4/6] Deploying native ARM64 daemon (aura_inputd) ==="
# Deploy the new aura_inputd BEFORE installing the APK so a newly upgraded AuraService
# never connects to a stale previous-version daemon on its first migration handshake!
"${ADB[@]}" push "$BUILD/aura_inputd" /data/local/tmp/aura_inputd
"${ADB[@]}" shell chmod 755 /data/local/tmp/aura_inputd

IS_ROOT=0
if "${ADB[@]}" shell 'su -c id' >/dev/null 2>&1; then
  IS_ROOT=1
  SUITE_ACTIVE="$("${ADB[@]}" shell 'su -c "[ -d /data/adb/modules/aurahacks_suite ] && [ ! -f /data/adb/modules/aurahacks_suite/disable ] && echo 1 || echo 0"' | tr -d '\r\n')"
  if [ "$SUITE_ACTIVE" != "1" ]; then
    "${ADB[@]}" push "$ROOT/99_aurahacks.sh" /data/local/tmp/99_aurahacks.sh
  fi
  "${ADB[@]}" shell "su -c '
    mkdir -p /data/adb/aurahacks /data/adb/service.d
    pkill -x aura_inputd 2>/dev/null || true
    sleep 0.3
    rm -f /data/adb/aurahacks/aura_inputd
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
  echo "Deployed Root daemon!"
else
  "${ADB[@]}" shell "pkill -x aura_inputd || true"
  sleep 0.3
  "${ADB[@]}" shell "setsid /data/local/tmp/aura_inputd </dev/null >/data/local/tmp/aura_inputd.log 2>&1 &"
  "${ADB[@]}" shell "settings put system multi_audio_focus_enabled 1" || true
  echo "Started non-root daemon (re-run after reboot, or unlock Root for permanent auto-start)."
fi

echo "=== [5/6] Installing APK & granting permissions on Puck ==="
"${ADB[@]}" install -r "$BUILD/AuraHacks.apk"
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

# Prepend our Quick Settings tiles if not already present (alongside Wi-Fi / BT / Recenter)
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
  echo "Added Quick Settings tiles: Curved Panels, Hand Gestures, Spatial Pointer"
fi

echo "=== [6/6] Starting AuraHacks app & live verification ==="
sleep 0.6
"${ADB[@]}" shell am start -n "${PKG}/.MainActivity"
sleep 1.2
if [ "$IS_ROOT" = "1" ]; then
  "${ADB[@]}" shell 'su -c "
    ps -A | grep -E \"aura_inputd|aurahacks\" || true
    echo \"=== DAEMON LOG ===\"
    tail -n 20 /data/adb/aurahacks/aura_inputd.log 2>/dev/null || cat /data/local/tmp/aura_inputd.log
    echo \"=== MULTI AUDIO FOCUS ===\"
    dumpsys audio | grep -i \"Multi Audio Focus\" | head -n 3
    echo \"=== BYPASS CHARGING STATUS ===\"
    echo \"charge_control_en=\$(cat /sys/class/qcom-battery/charge_control_en 2>/dev/null) end=\$(cat /sys/class/power_supply/battery/charge_control_end_threshold 2>/dev/null)% restrict=\$(cat /sys/class/qcom-battery/restrict_chg 2>/dev/null) cur_cap=\$(cat /sys/class/qcom-battery/restrict_cur 2>/dev/null)uA status=\$(cat /sys/class/power_supply/battery/status 2>/dev/null)\"
  "'
  echo "Done! Root daemon & AuraService are live."
else
  "${ADB[@]}" shell 'ps -A | grep -E "aura_inputd|aurahacks" || true'
  "${ADB[@]}" shell 'tail -n 15 /data/local/tmp/aura_inputd.log 2>/dev/null || true'
  echo "Done! Non-root AuraHacks is live."
fi
