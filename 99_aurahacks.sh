#!/system/bin/sh
# AuraHacks KernelSU boot auto-start (Root daemon + Bypass Charging + Multi Audio Focus + AuraService)
# Yield cleanly if AuraHacks-Suite v4 (suite/service.sh) is active to prevent dual-startup conflicts
if [ -d /data/adb/modules/aurahacks_suite ] && [ ! -f /data/adb/modules/aurahacks_suite/disable ] && [ ! -f /data/adb/modules/aurahacks_suite/remove ]; then
  exit 0
fi

LOG=/data/adb/aurahacks/boot.log
exec >> "$LOG" 2>&1
echo "=== [$(date)] 99_aurahacks.sh starting ==="

# Wait for Android boot completion
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 90 ]; do
  sleep 1
  i=$((i + 1))
done
sleep 2

# 1. Start persistent Root aura_inputd daemon in its own session (immune to adbd restarts)
pkill -x aura_inputd 2>/dev/null || true
sleep 0.2
setsid /data/adb/aurahacks/aura_inputd </dev/null >/data/adb/aurahacks/aura_inputd.log 2>&1 &
echo "Started aura_inputd pid=$!"

# 2. Enable full 3-layer simultaneous multi-video playback & mixed audio:
#    (a) Android system Multi Audio Focus (AudioService tx 153)
#    (b) Multi-stream hardware audio offload (removes Qualcomm single-offload bottleneck)
#    (c) Chrome multi-window AudioFocusEnforcement bypass (lets 2+ Chrome windows play simultaneously)
settings put system multi_audio_focus_enabled 1 </dev/null >/dev/null 2>&1 || true
service call audio 153 i32 1 </dev/null >/dev/null 2>&1 || true
if [ -x /data/adb/ksu/bin/resetprop ]; then
  /data/adb/ksu/bin/resetprop vendor.audio.offload.multiple.enabled true </dev/null >/dev/null 2>&1 || true
fi
printf '%s\n' '_ --disable-features=AudioFocusEnforcement,RequestSystemAudioFocus,AudioFocusSessionGrouping --enable-features=AndroidEnableBackgroundMediaLargeFormFactors' > /data/local/tmp/chrome-command-line 2>/dev/null || true
chmod 644 /data/local/tmp/chrome-command-line 2>/dev/null || true
chcon u:object_r:shell_data_file:s0 /data/local/tmp/chrome-command-line 2>/dev/null || true

# 3. Restore hardware bypass charging preference (default: ON @ 80% + 500mA slow cap)
BYP_EN=1
BYP_END=80
if [ -f /data/adb/aurahacks/bypass.conf ]; then
  read -r BYP_EN BYP_END < /data/adb/aurahacks/bypass.conf
fi
if [ "$BYP_EN" = "1" ]; then
  START_PCT=$((BYP_END - 10))
  [ "$START_PCT" -lt 40 ] && START_PCT=40
  echo "$START_PCT" > /sys/class/power_supply/battery/charge_control_start_threshold 2>/dev/null || true
  echo "$BYP_END"   > /sys/class/power_supply/battery/charge_control_end_threshold 2>/dev/null || true
  echo 1            > /sys/class/qcom-battery/charge_control_en 2>/dev/null || true
  echo 500000       > /sys/class/qcom-battery/restrict_cur 2>/dev/null || true
  echo 1            > /sys/class/qcom-battery/restrict_chg 2>/dev/null || true
  echo "Applied hardware bypass charging: end=${BYP_END}% start=${START_PCT}% restrict=500mA"
fi

# 4. Restore user's persisted refresh rate preference from hz.conf (default: 90 Hz)
if [ -x /data/adb/ksu/bin/xr-hz ] && [ ! -f /data/adb/aurahacks/disable_hz ]; then
  HZ_MODE="90"
  if [ -f /data/adb/aurahacks/hz.conf ]; then
    read -r HZ_MODE < /data/adb/aurahacks/hz.conf
  fi
  case "$HZ_MODE" in
    60|72|90|auto)
      /data/adb/ksu/bin/xr-hz "$HZ_MODE" </dev/null >/dev/null 2>&1 || true
      echo "Applied refresh rate preference: $HZ_MODE"
      ;;
  esac
fi

# 5. Auto-launch AuraService so HUD & Air Mouse IMU work immediately on boot
am start-foreground-service -n com.xreal.aurahacks/.AuraService -a com.xreal.aurahacks.START </dev/null >/dev/null 2>&1 || true
echo "=== [$(date)] 99_aurahacks.sh done ==="
