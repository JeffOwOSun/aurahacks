#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
BIN="$DIR/AuraDesk"

# Locate Apple's built-in swiftc (works even if Xcode.app license has not been clicked)
if [ -x /Library/Developer/CommandLineTools/usr/bin/swiftc ]; then
  SWIFTC="/Library/Developer/CommandLineTools/usr/bin/swiftc"
  SDK_PATH="/Library/Developer/CommandLineTools/SDKs/MacOSX.sdk"
else
  SWIFTC="$(command -v swiftc)"
  SDK_PATH="$(xcrun --show-sdk-path)"
fi

if [ ! -x "$BIN" ] || [ "$DIR/AuraDesk.swift" -nt "$BIN" ] || [ "$DIR/CGVirtualDisplayPrivate.h" -nt "$BIN" ]; then
  echo "=== Compiling AuraDesk locally from pure Swift source ==="
  "$SWIFTC" -O \
    -sdk "$SDK_PATH" \
    -import-objc-header "$DIR/CGVirtualDisplayPrivate.h" \
    -framework CoreGraphics \
    -framework CoreMedia \
    -framework CoreVideo \
    -framework ScreenCaptureKit \
    -framework VideoToolbox \
    -framework Foundation \
    "$DIR/AuraDesk.swift" \
    -o "$BIN"
  echo "Compiled -> $BIN"
fi

if [ "${1:-}" = "--build-only" ]; then
  exit 0
fi

# Auto-setup USB adb forward for ports 19850..19852 when Puck is plugged in (unless --host is specified)
USE_ADB=1
for arg in "$@"; do
  if [ "$arg" = "--host" ] || [ "$arg" = "-h" ] || [ "$arg" = "--help" ]; then
    USE_ADB=0
  fi
done

if [ "$USE_ADB" = "1" ] && command -v adb >/dev/null 2>&1; then
  SERIAL="${ADB_SERIAL:-$(adb devices -l | awk '/axrpuck|Android_XR_Puck/{print $1; exit}')}"
  if [ -n "$SERIAL" ]; then
    echo "=== Forwarding USB TCP ports 19850-19852 to Puck ($SERIAL) ==="
    for p in 19850 19851 19852; do
      adb -s "$SERIAL" forward "tcp:$p" "tcp:$p" >/dev/null
    done
    # Auto-launch Monitor 1 window on Puck if starting a session
    if [ "${NO_AUTO_LAUNCH:-0}" != "1" ]; then
      adb -s "$SERIAL" shell am start -n com.xreal.aurahacks/.VirtualMonitorActivity \
        --ei port 19850 --es label "Mac 超宽屏" >/dev/null 2>&1 || true
    fi
  else
    echo "NOTE: Puck not detected over USB ADB; assuming manual --host or later USB connection."
  fi
fi

exec "$BIN" "$@"
