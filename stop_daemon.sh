#!/usr/bin/env bash
set -euo pipefail

# Auto-detect XREAL Aura Puck serial (safe when multiple Android devices are connected)
if [ -n "${ADB_SERIAL:-}" ]; then
  SERIAL="$ADB_SERIAL"
else
  SERIAL="$(adb devices -l | awk '/axrpuck|Android_XR_Puck/{print $1; exit}')"
fi
ADB=(adb)
if [ -n "$SERIAL" ]; then
  ADB=(adb -s "$SERIAL")
fi

echo "Stopping aura_inputd (releases all EVIOCGRAB hooks immediately)..."
if "${ADB[@]}" shell 'su -c id' >/dev/null 2>&1; then
  "${ADB[@]}" shell 'su -c "pkill -x aura_inputd || true"'
else
  "${ADB[@]}" shell 'pkill -x aura_inputd || true'
fi
"${ADB[@]}" shell am stopservice com.xreal.aurahacks/.AuraService || true
echo "Restoring stock hand gestures (input_pointer=1)..."
"${ADB[@]}" shell settings put system input_pointer 1
"${ADB[@]}" shell settings put system show_hand_ray 1
echo "All hooks released and stock behavior restored."
