#!/system/bin/sh
# AuraHacks-Suite v4.0 — Late-Start Boot Service
# Boots aura_inputd, configures multi-audio focus, restores panel/hand/bypass preferences,
# applies refresh-rate preference (if hz enabled), upgrades bundled AuraHacks.apk if newer,
# and launches AuraService.

MODDIR="${0%/*}"
DATA_DIR="/data/adb/aurahacks"
LOG="$DATA_DIR/boot.log"
PKG="com.xreal.aurahacks"

if [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
    exit 0
fi

mkdir -p "$DATA_DIR"
exec >> "$LOG" 2>&1
echo "=== [$(date)] AuraHacks-Suite v4.0 service.sh starting ==="

# Wait for Android boot completion
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 90 ]; do
    sleep 1
    i=$((i + 1))
done
sleep 2

# Read modules.conf toggles
EN_HZ=1; EN_CURVED=1; EN_INPUT=1
if [ -f "$DATA_DIR/modules.conf" ]; then
    while IFS='=' read -r mk mv; do
        case "$mk" in
            enable_hz)     [ "$mv" = "0" ] && EN_HZ=0 ;;
            enable_curved) [ "$mv" = "0" ] && EN_CURVED=0 ;;
            enable_input)  [ "$mv" = "0" ] && EN_INPUT=0 ;;
        esac
    done < "$DATA_DIR/modules.conf"
fi
[ -f "$DATA_DIR/disable_hz" ] && EN_HZ=0

# 1. Start persistent Root aura_inputd daemon in its own session (immune to adbd restarts)
if [ ! -x "$DATA_DIR/aura_inputd" ] && [ -f "$MODDIR/files/aura_inputd" ]; then
    cp -f "$MODDIR/files/aura_inputd" "$DATA_DIR/aura_inputd"
    chmod 0755 "$DATA_DIR/aura_inputd"
fi
if [ -x "$DATA_DIR/aura_inputd" ]; then
    pkill -x aura_inputd 2>/dev/null || true
    sleep 0.2
    setsid "$DATA_DIR/aura_inputd" </dev/null >"$DATA_DIR/aura_inputd.log" 2>&1 &
    echo "Started aura_inputd pid=$!"
else
    echo "WARN: $DATA_DIR/aura_inputd missing"
fi

# 2. Enable full multi-video playback & mixed audio
settings put system multi_audio_focus_enabled 1 </dev/null >/dev/null 2>&1 || true
service call audio 153 i32 1 </dev/null >/dev/null 2>&1 || true
if [ -x /data/adb/ksu/bin/resetprop ]; then
    /data/adb/ksu/bin/resetprop vendor.audio.offload.multiple.enabled true </dev/null >/dev/null 2>&1 || true
fi
printf '%s\n' '_ --disable-features=AudioFocusEnforcement,RequestSystemAudioFocus,AudioFocusSessionGrouping --enable-features=AndroidEnableBackgroundMediaLargeFormFactors' > /data/local/tmp/chrome-command-line 2>/dev/null || true
chmod 0644 /data/local/tmp/chrome-command-line 2>/dev/null || true
chcon u:object_r:shell_data_file:s0 /data/local/tmp/chrome-command-line 2>/dev/null || true

# 3. Restore /data/adb/aurahacks/{panel,hand,bypass}.conf
if [ "$EN_CURVED" = "1" ] && [ -f "$DATA_DIR/panel.conf" ]; then
    while IFS='=' read -r k v; do
        case "$k" in
            strength) [ -n "$v" ] && setprop debug.aurahacks.curve_str "$v" ;;
            min_aspect) [ -n "$v" ] && setprop debug.aurahacks.curve_asp "$v" ;;
            supersample) [ -n "$v" ] && setprop debug.aurahacks.panel_ss "$v" ;;
        esac
    done < "$DATA_DIR/panel.conf"
fi
if [ "$EN_INPUT" = "1" ] && [ -f "$DATA_DIR/hand.conf" ]; then
    while IFS='=' read -r k v; do
        case "$k" in
            hand_muted) [ -n "$v" ] && setprop debug.aurahacks.hand_muted "$v" ;;
            clap_toggle) [ -n "$v" ] && setprop debug.aurahacks.clap_toggle "$v" ;;
        esac
    done < "$DATA_DIR/hand.conf"
fi

BYP_EN=1
BYP_END=80
if [ -f "$DATA_DIR/bypass.conf" ]; then
    read -r BYP_EN BYP_END < "$DATA_DIR/bypass.conf"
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

# 4. Display refresh rate policy (only when hz module is enabled)
if [ "$EN_HZ" = "1" ]; then
    HZ_MODE="90"
    if [ -f "$DATA_DIR/hz_boot_lock" ] && [ "$(cat "$DATA_DIR/hz_boot_lock" 2>/dev/null | tr -cd '0-9')" = "0" ]; then
        HZ_MODE="auto"
    elif [ -f "$DATA_DIR/hz.conf" ]; then
        read -r HZ_MODE < "$DATA_DIR/hz.conf"
    fi
    if [ -x "$MODDIR/system/bin/xr-hz" ]; then
        case "$HZ_MODE" in
            60|72|90|auto)
                "$MODDIR/system/bin/xr-hz" "$HZ_MODE" </dev/null >/dev/null 2>&1 || true
                echo "Applied refresh rate mode: $HZ_MODE"
                ;;
        esac
    fi
    if [ -x "$MODDIR/system/bin/xr-dpin-watch" ]; then
        setsid "$MODDIR/system/bin/xr-dpin-watch" </dev/null >>"$DATA_DIR/dpin_watch.log" 2>&1 &
    fi
fi

# 5. Install or upgrade bundled AuraHacks.apk if its versionCode is newer than installed
BUNDLED_APK="$MODDIR/files/AuraHacks.apk"
BUNDLED_VC_FILE="$MODDIR/files/apk_version_code"
if [ -f "$BUNDLED_APK" ] && [ -f "$BUNDLED_VC_FILE" ]; then
    BUNDLED_VC="$(tr -cd '0-9' < "$BUNDLED_VC_FILE")"
    INST_VC="$(dumpsys package "$PKG" 2>/dev/null | sed -n 's/.*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n 1)"
    [ -n "$BUNDLED_VC" ] || BUNDLED_VC=0
    [ -n "$INST_VC" ] || INST_VC=0
    if [ "$BUNDLED_VC" -gt "$INST_VC" ]; then
        echo "Upgrading $PKG (installed versionCode=$INST_VC -> bundled versionCode=$BUNDLED_VC)..."
        TMP_APK="/data/local/tmp/_aurahacks_bundled.apk"
        cp -f "$BUNDLED_APK" "$TMP_APK"
        chmod 0644 "$TMP_APK"
        if pm install -r "$TMP_APK" </dev/null; then
            echo "Installed bundled AuraHacks.apk (versionCode=$BUNDLED_VC)"
            cmd appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true
            cmd appops set "$PKG" WRITE_SETTINGS allow >/dev/null 2>&1 || true
            pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1 || true
            pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

            A11Y_SVC="${PKG}/.AuraAccessibilityService"
            CUR_A11Y="$(settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r\n')"
            case "$CUR_A11Y" in
                ""|"null") NEW_A11Y="$A11Y_SVC" ;;
                *"$A11Y_SVC"*) NEW_A11Y="$CUR_A11Y" ;;
                *) NEW_A11Y="${CUR_A11Y}:${A11Y_SVC}" ;;
            esac
            settings put secure enabled_accessibility_services "$NEW_A11Y" >/dev/null 2>&1 || true
            settings put secure accessibility_enabled 1 >/dev/null 2>&1 || true

            CUR_TILES="$(settings get secure sysui_qs_tiles 2>/dev/null | tr -d '\r\n')"
            [ "$CUR_TILES" = "null" ] && CUR_TILES=""
            NEW_TILES="$CUR_TILES"
            for tile in \
                "custom(${PKG}/.AirMouseTileService)" \
                "custom(${PKG}/.HandGestureTileService)" \
                "custom(${PKG}/.CurvedPanelTileService)"; do
                case "$NEW_TILES" in
                    *"$tile"*) ;;
                    "") NEW_TILES="$tile" ;;
                    *) NEW_TILES="${tile},${NEW_TILES}" ;;
                esac
            done
            if [ "$NEW_TILES" != "$CUR_TILES" ]; then
                settings put secure sysui_qs_tiles "$NEW_TILES" >/dev/null 2>&1 || true
            fi
        else
            echo "WARN: pm install failed for bundled AuraHacks.apk"
        fi
        rm -f "$TMP_APK"
    else
        echo "$PKG already up to date (installed=$INST_VC >= bundled=$BUNDLED_VC)"
    fi
fi

# 6. Auto-launch AuraService so HUD, Air Mouse IMU, and OTA Guardian work immediately on boot
am start-foreground-service -n "${PKG}/.AuraService" -a "${PKG}.START" </dev/null >/dev/null 2>&1 || true
echo "=== [$(date)] AuraHacks-Suite v4.0 service.sh done ==="
