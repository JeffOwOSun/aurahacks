#!/usr/bin/env bash
set -euo pipefail

# AuraHacks Instant Panic Button — stops the background input helper and restores 100% stock controls.

# Auto-detect common macOS / Linux / Git Bash platform-tools paths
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

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: 'adb' not found. Quickest zero-PC undo: simply reboot your XREAL Aura Puck!"
  echo "Or download platform-tools to ~/Downloads/platform-tools and re-run: bash stop_daemon.sh"
  exit 1
fi

# Auto-detect XREAL Aura Puck serial (NEVER falls back to unrelated Android devices!)
if [ -n "${ADB_SERIAL:-}" ]; then
  SERIAL="$ADB_SERIAL"
else
  ADB_LIST="$(adb devices -l 2>/dev/null || true)"
  SERIAL="$(echo "$ADB_LIST" | awk '/device / && (/axrpuck/ || /Android_XR_Puck/ || /product:axros/) {print $1; exit}')"
  if [ -z "$SERIAL" ]; then
    if echo "$ADB_LIST" | grep -q 'unauthorized'; then
      echo "Put on your glasses and tap 'Allow' on the USB debugging popup, then re-run: bash stop_daemon.sh"
      exit 1
    fi
    echo "ERROR: XREAL Aura Puck (axrpuck) not found in 'adb devices -l'."
    echo "Tip: You can also restore stock controls immediately without a computer by rebooting your Puck."
    echo "$ADB_LIST"
    exit 1
  fi
fi

ADB=(adb -s "$SERIAL")
DEV_NAME="$("${ADB[@]}" shell getprop ro.product.device | tr -d '\r\n')"
if [ "$DEV_NAME" != "axrpuck" ]; then
  echo "ERROR: Device $SERIAL is '$DEV_NAME' (expected 'axrpuck'). Refusing to touch another Android device."
  exit 1
fi

echo "Stopping AuraHacks background helper on $SERIAL..."
if "${ADB[@]}" shell 'su -c id' >/dev/null 2>&1; then
  "${ADB[@]}" shell 'su -c "pkill -x aura_inputd || true; setprop debug.aurahacks.hand_muted 0 || true"'
else
  "${ADB[@]}" shell 'pkill -x aura_inputd || true'
fi
"${ADB[@]}" shell am stopservice com.xreal.aurahacks/.AuraService >/dev/null 2>&1 || true
echo "Restoring stock touchpad & hand gestures..."
"${ADB[@]}" shell settings put system input_pointer 1
"${ADB[@]}" shell settings put system show_hand_ray 1
echo "Done! Stock XREAL Aura touchpad, temple buttons, and hand gestures are restored."
