#!/usr/bin/env bash
# Build AuraHacks v4.0 zero-blob self-healing KernelSU modules:
#   1. AuraHacks-Suite-v4.zip      (all-in-one: aurahacks_suite)
#   2. aura-refresh-rate-v4.zip    (standalone: aura_refresh_rate)
#   3. aura-dpin-ultrawide-v4.zip  (standalone: aura_dpin_ultrawide)
#   4. aura-curved-panels-v4.zip   (standalone: aura_curved_panels)
#   5. aura-spatial-mouse-v4.zip   (standalone: aura_spatial_mouse)
#
# All outputs go into <repo>/build/ (gitignored — NEVER commit binaries!):
#   - All 5 module ZIPs + SHA256SUMS.txt
#   - aurahacks-patcher (ARM64), sf_hooks_pic.bin, aura_inputd (ARM64), AuraHacks.apk
set -euo pipefail

SUITE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SUITE_DIR/.." && pwd)"
BUILD="$ROOT/build"
STAGE="$BUILD/suite_stage"
STANDALONE_ROOT="$BUILD/standalone_stage"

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
    echo "ERROR: Android SDK not found. Set ANDROID_HOME or install android-commandlinetools + ndk." >&2
    exit 1
fi

NDK="$(ls -d "$SDK/ndk/"* 2>/dev/null | sort -V | tail -n 1)"
NDK_BIN="$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin 2>/dev/null | head -n 1)"
CC="$NDK_BIN/aarch64-linux-android34-clang"
if [ -z "$NDK_BIN" ] || [ ! -x "$CC" ]; then
    echo "ERROR: Missing NDK aarch64-linux-android34-clang in $SDK" >&2
    exit 1
fi

sha256_file() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

echo "=== [1/6] Building aura_inputd (ARM64) and AuraHacks.apk ==="
"$ROOT/build_and_install.sh" --build-only

echo "=== [2/6] Building position-independent sf_hooks_pic.bin (v4.0 PIC) ==="
python3 "$ROOT/spaceflinger_mods/build_spaceflinger_mods.py" \
    --ndk-bin "$NDK_BIN" \
    --build-pic "$BUILD/sf_hooks_pic.bin"

echo "=== [3/6] Cross-compiling unified aurahacks-patcher (ARM64) ==="
make -C "$ROOT/patcher" android OUT_DIR="$BUILD" NDK_CLANG="$CC"
"$NDK_BIN/llvm-strip" --strip-unneeded "$BUILD/aurahacks-patcher" 2>/dev/null || true

echo "=== [4/6] Staging AuraHacks-Suite v4.0 all-in-one module tree ==="
rm -rf "$STAGE" "$STANDALONE_ROOT"
mkdir -p "$STAGE/files" "$STAGE/system/bin" "$STANDALONE_ROOT"

cp "$SUITE_DIR/module.prop"    "$STAGE/module.prop"
cp "$SUITE_DIR/customize.sh"   "$STAGE/customize.sh"
cp "$SUITE_DIR/post-fs-data.sh" "$STAGE/post-fs-data.sh"
cp "$SUITE_DIR/service.sh"     "$STAGE/service.sh"
cp "$SUITE_DIR/uninstall.sh"   "$STAGE/uninstall.sh"

cp "$BUILD/aurahacks-patcher"  "$STAGE/files/aurahacks-patcher"
cp "$BUILD/sf_hooks_pic.bin"   "$STAGE/files/sf_hooks_pic.bin"
cp "$BUILD/aura_inputd"        "$STAGE/files/aura_inputd"
cp "$BUILD/AuraHacks.apk"      "$STAGE/files/AuraHacks.apk"

APK_VC="$(sed -n 's/.*android:versionCode="\([0-9][0-9]*\)".*/\1/p' "$ROOT/app/AndroidManifest.xml" | head -n 1)"
if [ -z "$APK_VC" ]; then
    echo "ERROR: Could not extract android:versionCode from app/AndroidManifest.xml" >&2
    exit 1
fi
printf '%s\n' "$APK_VC" > "$STAGE/files/apk_version_code"

# Generate CLI wrapper: system/bin/xr-panel
cat > "$STAGE/system/bin/xr-panel" <<'EOF_XRPANEL'
#!/system/bin/sh
set -eu
DATA_DIR="/data/adb/aurahacks"
DST="/system_ext/lib64/libspaceflinger_jni_vulkan.so"
CONF_FILE="$DATA_DIR/panel.conf"
HAND_CONF_FILE="$DATA_DIR/hand.conf"
OV_FILE="$DATA_DIR/panel_overrides.conf"

mkdir -p "$DATA_DIR" 2>/dev/null || true

cmd="${1:-status}"
arg2="${2:-}"
arg3="${3:-}"

bump_ver() {
    V=$(getprop debug.aurahacks.panel_ver)
    case "$V" in
        ''|*[!0-9]*) V=1 ;;
    esac
    V=$((V + 1))
    setprop debug.aurahacks.panel_ver "$V"
}

save_global_conf() {
    STR=$(getprop debug.aurahacks.curve_str)
    ASP=$(getprop debug.aurahacks.curve_asp)
    SS=$(getprop debug.aurahacks.panel_ss)
    cat > "$CONF_FILE" <<EOF_CONF
strength=${STR:-85}
min_aspect=${ASP:-1.50}
supersample=${SS:-2.0}
EOF_CONF
}

save_hand_conf() {
    HM=$(getprop debug.aurahacks.hand_muted)
    CT=$(getprop debug.aurahacks.clap_toggle)
    case "$HM" in
        1*|t*|T*) HM_N=1 ;;
        *) HM_N=0 ;;
    esac
    case "$CT" in
        2*|3*) CT_N=2 ;;
        1*|t*|T*) CT_N=1 ;;
        *) CT_N=0 ;;
    esac
    cat > "$HAND_CONF_FILE" <<EOF_HAND
hand_muted=$HM_N
clap_toggle=$CT_N
EOF_HAND
}

lookup_pkg_override() {
    pkg="$1"
    [ -f "$OV_FILE" ] || return 1
    val=$(awk -F'=' -v p="$pkg" '$1 == p {print $2; exit}' "$OV_FILE" 2>/dev/null || true)
    [ -n "$val" ] && echo "$val" && return 0
    return 1
}

sync_task_overrides() {
    OV1=""
    OV2=""
    TASKS=$(am stack list 2>/dev/null | grep -E "taskId=[0-9]+:" || true)
    OLD_IFS="$IFS"
    IFS='
'
    for line in $TASKS; do
        tid=$(echo "$line" | sed -n 's/.*taskId=\([0-9][0-9]*\):.*/\1/p')
        pkg=$(echo "$line" | sed -n 's/.*taskId=[0-9][0-9]*:[[:space:]]*\([^/[:space:]]*\)\/.*/\1/p')
        [ -z "$tid" ] && continue
        val=""
        if [ -n "$pkg" ]; then
            val=$(lookup_pkg_override "$pkg" || true)
        fi
        if [ -z "$val" ]; then
            val=$(lookup_pkg_override "task:$tid" || true)
        fi
        if [ -n "$val" ]; then
            pair="${tid}:${val}"
            if [ ${#OV1} -eq 0 ]; then
                OV1="$pair"
            elif [ $((${#OV1} + 1 + ${#pair})) -le 90 ]; then
                OV1="${OV1},${pair}"
            elif [ ${#OV2} -eq 0 ]; then
                OV2="$pair"
            elif [ $((${#OV2} + 1 + ${#pair})) -le 90 ]; then
                OV2="${OV2},${pair}"
            fi
        fi
    done
    IFS="$OLD_IFS"
    setprop debug.aurahacks.curve_ov "$OV1"
    setprop debug.aurahacks.curve_ov2 "$OV2"
    bump_ver
}

show_status() {
    echo "=== AuraHacks v4.0 SpaceFlinger Panel Mods ==="
    if grep -q "$DST" /proc/mounts 2>/dev/null; then
        echo "Bind-mount    : ACTIVE ($DST)"
    else
        echo "Bind-mount    : INACTIVE (stock)"
    fi
    VER=$(getprop debug.aurahacks.panel_ver)
    SS=$(getprop debug.aurahacks.panel_ss)
    STR=$(getprop debug.aurahacks.curve_str)
    ASP=$(getprop debug.aurahacks.curve_asp)
    OV1=$(getprop debug.aurahacks.curve_ov)
    OV2=$(getprop debug.aurahacks.curve_ov2)
    HM=$(getprop debug.aurahacks.hand_muted)
    CT=$(getprop debug.aurahacks.clap_toggle)
    FOV_EN=$(getprop debug.aurahacks.fov_clamp)
    FOV_SC=$(getprop debug.aurahacks.fov_scale)
    LM=$(getprop debug.aurahacks.laser_mode)
    LB=$(getprop debug.aurahacks.laser_beam)
    case "$HM" in
        1*|t*|T*) HM_STR="MUTED (MOUSE lock, no head cursor)" ;;
        *) HM_STR="ON (RAYCAST_HANDS)" ;;
    esac
    case "$CT" in
        0*|f*|F*) CT_STR="OFF" ;;
        2*|3*) CT_STR="TRIPLE (ultra-strict 3-clap)" ;;
        *) CT_STR="ON (strict 3D double-clap)" ;;
    esac
    echo "Config ver    : ${VER:-0}"
    echo "Wrap strength : ${STR:-85 (default)}% (0=flat, 100=R==D, max 150)"
    echo "Min aspect    : ${ASP:-1.50 (default)} (1.85=uw, 1.50=16:10+, 0=all)"
    echo "Supersample   : ${SS:-2.0 (default)}x (clamped 4096x4096)"
    echo "Hand default  : $HM_STR (prop=${HM:-0})"
    echo "Clap toggle   : $CT_STR"
    echo "Optical FOV   : clamp=${FOV_EN:-1} scale=${FOV_SC:-88}%"
    echo "3DoF Laser    : mode=${LM:-1} beam=${LB:-1}"
    echo "Live overrides: ${OV1:-none}${OV2:+,$OV2}"
    if [ -f "$OV_FILE" ] && [ -s "$OV_FILE" ]; then
        echo "Saved rules   :"
        sed 's/^/  /' "$OV_FILE"
    fi
}

list_tasks() {
    echo "=== Active Home Space Tasks ==="
    TASKS=$(am stack list 2>/dev/null | grep -E "taskId=[0-9]+:" || true)
    OLD_IFS="$IFS"
    IFS='
'
    for line in $TASKS; do
        tid=$(echo "$line" | sed -n 's/.*taskId=\([0-9][0-9]*\):.*/\1/p')
        pkg=$(echo "$line" | sed -n 's/.*taskId=[0-9][0-9]*:[[:space:]]*\([^/[:space:]]*\)\/.*/\1/p')
        b=$(echo "$line" | sed -n 's/.*bounds=\(\[[0-9,]*\]\[[0-9,]*\]\).*/\1/p')
        vis=$(echo "$line" | sed -n 's/.*visible=\([a-z]*\).*/\1/p')
        [ -z "$tid" ] && continue
        ov=$(lookup_pkg_override "$pkg" || lookup_pkg_override "task:$tid" || echo "auto")
        printf "  task=%-4s vis=%-5s ov=%-6s bounds=%-22s pkg=%s\n" "$tid" "$vis" "$ov" "$b" "$pkg"
    done
    IFS="$OLD_IFS"
}

case "$cmd" in
    status) show_status ;;
    strength|curve)
        case "$arg2" in
            off|flat) setprop debug.aurahacks.curve_str 0 ;;
            "") echo "Usage: xr-panel strength <0..150 | off>"; exit 1 ;;
            *) setprop debug.aurahacks.curve_str "$arg2" ;;
        esac
        save_global_conf
        bump_ver
        show_status
        ;;
    aspect)
        case "$arg2" in
            all) setprop debug.aurahacks.curve_asp 0 ;;
            16:10|1610|wide) setprop debug.aurahacks.curve_asp 1.50 ;;
            uw|ultrawide) setprop debug.aurahacks.curve_asp 1.85 ;;
            "") echo "Usage: xr-panel aspect <uw | 16:10 | all | ratio>"; exit 1 ;;
            *) setprop debug.aurahacks.curve_asp "$arg2" ;;
        esac
        save_global_conf
        bump_ver
        show_status
        ;;
    supersample|ss)
        case "$arg2" in
            off|stock) setprop debug.aurahacks.panel_ss 1.0 ;;
            "") echo "Usage: xr-panel supersample <1.0..3.0 | off>"; exit 1 ;;
            *) setprop debug.aurahacks.panel_ss "$arg2" ;;
        esac
        save_global_conf
        bump_ver
        show_status
        ;;
    override|ov)
        if [ -z "$arg2" ] || [ -z "$arg3" ]; then
            echo "Usage: xr-panel override <package_name | taskId> <auto | flat | 0..150>"
            exit 1
        fi
        key="$arg2"
        case "$key" in
            *[!0-9]*) ;;
            *) key="task:$key" ;;
        esac
        touch "$OV_FILE"
        TMP_OV="$OV_FILE.tmp"
        awk -F'=' -v k="$key" '$1 != k && NF >= 2 {print $0}' "$OV_FILE" > "$TMP_OV" || true
        case "$arg3" in
            auto|clear|del|rm) ;;
            flat|off) echo "$key=0" >> "$TMP_OV" ;;
            *) echo "$key=$arg3" >> "$TMP_OV" ;;
        esac
        mv -f "$TMP_OV" "$OV_FILE"
        sync_task_overrides
        show_status
        ;;
    sync-tasks|sync)
        sync_task_overrides
        show_status
        ;;
    tasks) list_tasks ;;
    hand|hands)
        CUR_HM=$(getprop debug.aurahacks.hand_muted)
        case "$arg2" in
            off|mute|0)
                device_config delete com_android_xr disable_input_transitions_framework >/dev/null 2>&1 || true
                if [ "$CUR_HM" = "1" ]; then
                    setprop debug.aurahacks.hand_muted 11
                else
                    setprop debug.aurahacks.hand_muted 1
                fi
                ;;
            on|unmute|1)
                device_config delete com_android_xr disable_input_transitions_framework >/dev/null 2>&1 || true
                if [ "$CUR_HM" = "0" ]; then
                    setprop debug.aurahacks.hand_muted 00
                else
                    setprop debug.aurahacks.hand_muted 0
                fi
                ;;
            *) echo "Usage: xr-panel hand <on | off>"; exit 1 ;;
        esac
        save_hand_conf
        show_status
        ;;
    clap)
        case "$arg2" in
            on|double|1) setprop debug.aurahacks.clap_toggle 1 ;;
            triple|3|2) setprop debug.aurahacks.clap_toggle 2 ;;
            off|0) setprop debug.aurahacks.clap_toggle 0 ;;
            *) echo "Usage: xr-panel clap <on | triple | off>"; exit 1 ;;
        esac
        save_hand_conf
        show_status
        ;;
    fov)
        case "$arg2" in
            on) setprop debug.aurahacks.fov_clamp 1 ;;
            off) setprop debug.aurahacks.fov_clamp 0 ;;
            "") echo "Usage: xr-panel fov <on | off | 55..115>"; exit 1 ;;
            *) setprop debug.aurahacks.fov_clamp 1; setprop debug.aurahacks.fov_scale "$arg2" ;;
        esac
        show_status
        ;;
    restore-stock)
        echo "Disabling SpaceFlinger subsystem and restoring stock libspaceflinger_jni_vulkan.so..."
        touch "$DATA_DIR/disable_sf" 2>/dev/null || true
        umount "$DST" 2>/dev/null || true
        killall com.android.systemui 2>/dev/null || true
        echo "Stock SpaceFlinger restored! Remove $DATA_DIR/disable_sf and reboot to re-enable."
        ;;
    *)
        echo "Usage: xr-panel <status | strength <0..150|off> | aspect <uw|16:10|all|ratio> | supersample <1.0..3.0|off> | override <pkg|tid> <auto|flat|0..150> | tasks | sync-tasks | hand <on|off> | clap <on|triple|off> | fov <on|off|55..115> | restore-stock>"
        exit 1
        ;;
esac
EOF_XRPANEL

# Generate CLI wrapper: system/bin/xr-hz
cat > "$STAGE/system/bin/xr-hz" <<'EOF_XRHZ'
#!/system/bin/sh
# xr-hz: Query or control XREAL Aura display refresh rate via CPM (IXrRuntimeServer)
set -e

STATE_DIR="/dev/.xr_60_90_unlock_state"
STATE_ENV="$STATE_DIR/state.env"
MANUAL_FILE="$STATE_DIR/manual_hz"
PID_FILE="$STATE_DIR/watcher.pid"
HZ_CONF="/data/adb/aurahacks/hz.conf"

DPIN_WATCH="/data/adb/ksu/bin/xr-dpin-watch"
[ -x "$DPIN_WATCH" ] || DPIN_WATCH="/data/adb/modules/aurahacks_suite/system/bin/xr-dpin-watch"
[ -x "$DPIN_WATCH" ] || DPIN_WATCH="/data/adb/modules/aura_refresh_rate/system/bin/xr-dpin-watch"

read_cpm_hz() {
    service call cpm 47 2>/dev/null | awk '
    /Parcel\(/ {
        for (i = 1; i <= NF; i++) {
            if ($i ~ /^[0-9a-fA-F]{8}$/ && $i != "00000000") {
                hex = $i
                val = 0
                for (j = 1; j <= 8; j++) {
                    c = substr(hex, j, 1)
                    d = index("0123456789abcdef", tolower(c)) - 1
                    val = val * 16 + d
                }
                sign = int(val / 2147483648) ? -1 : 1
                ex = int(val / 8388608) % 256
                mant = val % 8388608
                if (ex == 0) {
                    printf "0.0\n"
                } else {
                    f = sign * (1 + mant / 8388608.0) * (2 ^ (ex - 127))
                    printf "%.2f\n", f
                }
                exit
            }
        }
    }'
}

show_status() {
    hz="$(read_cpm_hz || true)"
    if [ -f "$MANUAL_FILE" ]; then
        pin="$(cat "$MANUAL_FILE" 2>/dev/null || true)"
        echo "CPM active refresh rate : ${hz:-unknown} Hz (manual lock: ${pin} Hz)"
    else
        echo "CPM active refresh rate : ${hz:-unknown} Hz (auto policy)"
    fi
    if [ -f "$STATE_ENV" ]; then
        DPIN_FPS="0"; CAM_OPEN="0"; TARGET_HZ="0"; APPLIED_MODE="idle"
        # shellcheck disable=SC1090
        . "$STATE_ENV"
        WATCH_STATE="stopped"
        if [ -f "$PID_FILE" ]; then
            WPID="$(cat "$PID_FILE" 2>/dev/null || true)"
            if [ -n "$WPID" ] && kill -0 "$WPID" 2>/dev/null; then
                WATCH_STATE="pid $WPID"
            fi
        fi
        if [ "$CAM_OPEN" = "1" ] && [ "$DPIN_FPS" != "0" ]; then
            echo "DP-In (WiredMirror)     : streaming ${DPIN_FPS} fps -> target ${TARGET_HZ} Hz [${APPLIED_MODE}, watcher: ${WATCH_STATE}]"
        elif [ "$DPIN_FPS" != "0" ]; then
            echo "DP-In (WiredMirror)     : cable ready (${DPIN_FPS} fps, app paused/closed) [${APPLIED_MODE}, watcher: ${WATCH_STATE}]"
        else
            echo "DP-In (WiredMirror)     : disconnected [watcher: ${WATCH_STATE}]"
        fi
    fi
    dumpsys display 2>/dev/null | grep -E '(XREAL|3840 x 1200|HDMI).*modeId' | sed 's/^  */DisplayManager          : /' | head -n 1 || true
}

cmd="${1:-status}"
case "$cmd" in
    status)
        show_status
        ;;
    60|72|90)
        mkdir -p "$STATE_DIR" /data/adb/aurahacks
        echo "$cmd" > "$MANUAL_FILE"
        echo "$cmd" > "$HZ_CONF" 2>/dev/null || true
        service call cpm 53 i32 0 >/dev/null 2>&1 || true
        service call cpm 49 f "$cmd" >/dev/null
        if [ -f "$STATE_ENV" ]; then
            sed -i 's/^APPLIED_MODE=.*/APPLIED_MODE="manual_override"/' "$STATE_ENV" 2>/dev/null || true
        fi
        sleep 1
        show_status
        ;;
    auto|0|reset)
        rm -f "$MANUAL_FILE"
        mkdir -p /data/adb/aurahacks
        echo "auto" > "$HZ_CONF" 2>/dev/null || true
        service call cpm 49 f 0 >/dev/null
        if [ -x "$DPIN_WATCH" ]; then
            "$DPIN_WATCH" --reapply >/dev/null 2>&1 || true
        else
            service call cpm 53 i32 0 >/dev/null 2>&1 || true
        fi
        sleep 1
        show_status
        ;;
    *)
        echo "Usage: xr-hz [status | 60 | 72 | 90 | auto]" >&2
        exit 1
        ;;
esac
EOF_XRHZ

# Generate CLI wrapper: system/bin/xr-dpin-watch
cat > "$STAGE/system/bin/xr-dpin-watch" <<'EOF_DPINWATCH'
#!/system/bin/sh
# xr-dpin-watch: Event-driven DP-In refresh-rate & aspect-ratio auto-matcher (0% idle CPU)
STATE_DIR="/dev/.xr_60_90_unlock_state"
STATE_ENV="$STATE_DIR/state.env"
MANUAL_FILE="$STATE_DIR/manual_hz"
PID_FILE="$STATE_DIR/watcher.pid"
STREAM_INFO="/sys/devices/platform/soc/soc:lt7911uxc/lt7911_stream_info"

mkdir -p "$STATE_DIR"

map_fps_to_hz() {
    awk -v f="${1:-0}" 'BEGIN {
        fps = f + 0.0
        if (fps <= 0.0) { print 0; exit }
        if ((fps >= 55.0 && fps <= 63.5) || (fps >= 28.5 && fps <= 31.5) || (fps >= 117.0 && fps <= 122.0)) { print 60; exit }
        if ((fps >= 85.0 && fps <= 95.0) || (fps >= 43.5 && fps <= 46.5)) { print 90; exit }
        if ((fps >= 69.0 && fps <= 76.0) || (fps >= 23.0 && fps <= 25.5) || (fps >= 47.0 && fps <= 49.0)) { print 72; exit }
        print 0
    }'
}

read_stream_dims() {
    if [ -r "$STREAM_INFO" ]; then
        SYS_STATE="$(awk -F= '/^STATE=/{print $2}' "$STREAM_INFO" 2>/dev/null || true)"
        SYS_FPS="$(awk -F= '/^FPS=/{print $2}' "$STREAM_INFO" 2>/dev/null || true)"
        SYS_W="$(awk -F= '/^WIDTH=/{print $2}' "$STREAM_INFO" 2>/dev/null || true)"
        SYS_H="$(awk -F= '/^HEIGHT=/{print $2}' "$STREAM_INFO" 2>/dev/null || true)"
        case "$SYS_STATE" in
            VIDEO_READY|VIDEO_AUDIO_READY|DP_TRAINING_SUCCESS|HDR_STR_READY)
                if awk -v f="${SYS_FPS:-0}" 'BEGIN{exit !(f+0 > 0)}'; then
                    DPIN_FPS="$SYS_FPS"
                fi
                if [ "${SYS_W:-0}" -ge 640 ] 2>/dev/null && [ "${SYS_H:-0}" -ge 360 ] 2>/dev/null; then
                    DPIN_W="$SYS_W"
                    DPIN_H="$SYS_H"
                fi
                ;;
        esac
    fi
}

seed_initial_state() {
    WM_UID="10102"
    CAM_OPEN="0"
    DPIN_FPS="0"
    DPIN_W="0"
    DPIN_H="0"
    LAST_ASPECT_KEY="${LAST_ASPECT_KEY:-}"
    if dumpsys media.camera 2>/dev/null | grep -q 'Camera ID: 5,.*Client Package Name: com.google.android.apps.vr.wiredmirror'; then
        CAM_OPEN="1"
    fi
    DETECTED_UID="$(stat -c '%u' /data/user/0/com.google.android.apps.vr.wiredmirror 2>/dev/null || true)"
    if [ -n "$DETECTED_UID" ] && [ "$DETECTED_UID" -gt 0 ] 2>/dev/null; then
        WM_UID="$DETECTED_UID"
    fi
    read_stream_dims
}

write_state_env() {
    TMP_ENV="$STATE_ENV.tmp.$$"
    {
        echo "DPIN_FPS=\"$DPIN_FPS\""
        echo "DPIN_W=\"${DPIN_W:-0}\""
        echo "DPIN_H=\"${DPIN_H:-0}\""
        echo "CAM_OPEN=\"$CAM_OPEN\""
        echo "WM_UID=\"$WM_UID\""
        echo "TARGET_HZ=\"$TARGET_HZ\""
        echo "APPLIED_MODE=\"$APPLIED_MODE\""
        echo "LAST_ASPECT_KEY=\"${LAST_ASPECT_KEY:-}\""
    } > "$TMP_ENV"
    mv -f "$TMP_ENV" "$STATE_ENV"
}

sync_wiredmirror_aspect() {
    FORCE_AR="${1:-0}"
    [ "${DPIN_W:-0}" -ge 640 ] 2>/dev/null || return 0
    [ "${DPIN_H:-0}" -ge 360 ] 2>/dev/null || return 0
    WM_LINE="$(am stack list 2>/dev/null | grep -E 'com\.google\.android\.apps\.vr\.wiredmirror' | head -n 1 || true)"
    [ -n "$WM_LINE" ] || return 0
    TASK_ID="$(printf '%s\n' "$WM_LINE" | sed -n 's/.*taskId=\([0-9][0-9]*\).*/\1/p')"
    [ -n "$TASK_ID" ] || return 0

    WANT_KEY="${TASK_ID}:${DPIN_W}x${DPIN_H}"
    NEED_RESIZE="0"
    if [ "$FORCE_AR" = "1" ] || [ "$WANT_KEY" != "${LAST_ASPECT_KEY:-}" ]; then
        NEED_RESIZE="1"
    else
        CUR_WH="$(printf '%s\n' "$WM_LINE" | awk '
            match($0, /bounds=\[-?[0-9]+,-?[0-9]+\]\[-?[0-9]+,-?[0-9]+\]/) {
                s = substr($0, RSTART + 8, RLENGTH - 9)
                gsub(/\]\[/, ",", s)
                split(s, a, ",")
                print (a[3] - a[1]), (a[4] - a[2])
            }')"
        if [ -n "$CUR_WH" ]; then
            CW="${CUR_WH%% *}"
            CH="${CUR_WH##* }"
            if [ "${CW:-0}" -gt 100 ] 2>/dev/null && [ "${CH:-0}" -gt 100 ] 2>/dev/null; then
                if awk -v cw="$CW" -v ch="$CH" -v dw="$DPIN_W" -v dh="$DPIN_H" 'BEGIN {
                    ca = cw / ch; da = dw / dh; d = ca - da; if (d < 0) d = -d;
                    exit !(d / da > 0.025)
                }'; then
                    NEED_RESIZE="1"
                fi
            fi
        fi
    fi
    [ "$NEED_RESIZE" = "1" ] || return 0

    MAX_W=3408; MAX_H=2364; MIN_W=513; MIN_H=792
    TW="$DPIN_W"; TH="$DPIN_H"
    if [ "$TW" -gt "$MAX_W" ]; then
        TH=$(( (TH * MAX_W + TW / 2) / TW ))
        TW="$MAX_W"
    fi
    if [ "$TH" -gt "$MAX_H" ]; then
        TW=$(( (TW * MAX_H + TH / 2) / TH ))
        TH="$MAX_H"
    fi
    if [ "$TH" -lt "$MIN_H" ]; then
        TW=$(( (TW * MIN_H + TH / 2) / TH ))
        TH="$MIN_H"
        [ "$TW" -gt "$MAX_W" ] && TW="$MAX_W"
    fi
    if [ "$TW" -lt "$MIN_W" ]; then
        TH=$(( (TH * MIN_W + TW / 2) / TW ))
        TW="$MIN_W"
        [ "$TH" -gt "$MAX_H" ] && TH="$MAX_H"
    fi
    TOP=32
    BOTTOM=$(( TOP + TH ))
    if am task resize "$TASK_ID" 0 "$TOP" "$TW" "$BOTTOM" >/dev/null 2>&1; then
        LAST_ASPECT_KEY="$WANT_KEY"
        write_state_env
    fi
}

apply_state() {
    FORCE="${1:-0}"
    if [ "$CAM_OPEN" = "1" ]; then
        TARGET_HZ="$(map_fps_to_hz "$DPIN_FPS")"
    else
        TARGET_HZ="0"
    fi
    if [ -f "$MANUAL_FILE" ]; then
        if [ "$APPLIED_MODE" = "vote_60" ]; then
            service call cpm 53 i32 0 >/dev/null 2>&1 || true
        fi
        APPLIED_MODE="manual_override"
        write_state_env
        return
    fi
    DESIRED_MODE="idle"
    case "$TARGET_HZ" in
        60) DESIRED_MODE="vote_60" ;;
        90) DESIRED_MODE="pin_90" ;;
        *) DESIRED_MODE="idle" ;;
    esac
    if [ "$FORCE" != "1" ] && [ "$DESIRED_MODE" = "$APPLIED_MODE" ]; then
        write_state_env
        return
    fi
    case "$DESIRED_MODE" in
        vote_60)
            [ "$APPLIED_MODE" = "pin_90" ] && service call cpm 49 f 0 >/dev/null 2>&1 || true
            service call cpm 53 i32 1 i32 1 i32 28 i32 "$WM_UID" f 60 i32 1 i32 0 f 1 i32 1 >/dev/null 2>&1 || true
            ;;
        pin_90)
            [ "$APPLIED_MODE" = "vote_60" ] && service call cpm 53 i32 0 >/dev/null 2>&1 || true
            service call cpm 49 f 90 >/dev/null 2>&1 || true
            ;;
        idle)
            if [ "$APPLIED_MODE" = "vote_60" ] || [ "$FORCE" = "1" ]; then
                service call cpm 53 i32 0 >/dev/null 2>&1 || true
            fi
            [ "$APPLIED_MODE" = "pin_90" ] && service call cpm 49 f 0 >/dev/null 2>&1 || true
            ;;
    esac
    APPLIED_MODE="$DESIRED_MODE"
    write_state_env
}

if [ "${1:-}" = "--reapply" ]; then
    if [ -f "$STATE_ENV" ]; then
        # shellcheck disable=SC1090
        . "$STATE_ENV"
    else
        seed_initial_state
    fi
    APPLIED_MODE="reapply"
    if dumpsys media.camera 2>/dev/null | grep -q 'Camera ID: 5,.*Client Package Name: com.google.android.apps.vr.wiredmirror'; then
        CAM_OPEN="1"
    else
        CAM_OPEN="0"
    fi
    read_stream_dims
    apply_state 1
    [ "$CAM_OPEN" = "1" ] && sync_wiredmirror_aspect 0
    exit 0
fi

if [ -f "$PID_FILE" ]; then
    OLD_PID="$(cat "$PID_FILE" 2>/dev/null || true)"
    if [ -n "$OLD_PID" ] && [ "$OLD_PID" != "$$" ] && kill -0 "$OLD_PID" 2>/dev/null; then
        kill "$OLD_PID" 2>/dev/null || true
    fi
fi
echo "$$" > "$PID_FILE"

APPLIED_MODE="idle"
LAST_ASPECT_KEY=""
seed_initial_state
apply_state 1
[ "$CAM_OPEN" = "1" ] && sync_wiredmirror_aspect 0

while true; do
    logcat -b main,system -v brief -T 1 DisplayPortInManagerService:V Camera2ClientBase:I *:S 2>/dev/null | \
    while IFS= read -r line; do
        if [ -f "$STATE_ENV" ]; then
            # shellcheck disable=SC1090
            . "$STATE_ENV"
        fi
        case "$line" in
            *"DisplayPortInManagerService"*": Received DP-In UEvent:"*)
                EV_STATE="$(printf '%s\n' "$line" | sed -n 's/.*STATE=\([^,}]*\).*/\1/p')"
                EV_FPS="$(printf '%s\n' "$line" | sed -n 's/.*FPS=\([0-9.]*\).*/\1/p')"
                EV_W="$(printf '%s\n' "$line" | sed -n 's/.*WIDTH=\([0-9]*\).*/\1/p')"
                EV_H="$(printf '%s\n' "$line" | sed -n 's/.*HEIGHT=\([0-9]*\).*/\1/p')"
                case "$EV_STATE" in
                    VIDEO_READY|VIDEO_AUDIO_READY)
                        if [ -n "$EV_FPS" ] && awk -v f="$EV_FPS" 'BEGIN{exit !(f+0 > 0)}'; then
                            DPIN_FPS="$EV_FPS"
                        fi
                        if [ "${EV_W:-0}" -ge 640 ] 2>/dev/null && [ "${EV_H:-0}" -ge 360 ] 2>/dev/null; then
                            DPIN_W="$EV_W"
                            DPIN_H="$EV_H"
                        else
                            read_stream_dims
                        fi
                        apply_state 0
                        sync_wiredmirror_aspect 0
                        ;;
                    DISCONNECT|VIDEO_OR_AUDIO_NOT_READY|DP_TRAINING_FAILED|UNKNOWN)
                        DPIN_FPS="0"
                        DPIN_W="0"
                        DPIN_H="0"
                        LAST_ASPECT_KEY=""
                        apply_state 0
                        ;;
                esac
                ;;
            *"Camera2ClientBase"*": Camera 5: Opened. Client: com.google.android.apps.vr.wiredmirror"*)
                CAM_OPEN="1"
                EV_UID="$(printf '%s\n' "$line" | sed -n 's/.*UID \([0-9]*\).*/\1/p')"
                [ -n "$EV_UID" ] && WM_UID="$EV_UID"
                read_stream_dims
                apply_state 0
                sync_wiredmirror_aspect 0
                ;;
            *"Camera2ClientBase"*"Camera Id 5 completed. Client was: com.google.android.apps.vr.wiredmirror"*)
                CAM_OPEN="0"
                apply_state 0
                ;;
        esac
    done
    sleep 2
    seed_initial_state
    apply_state 0
    [ "$CAM_OPEN" = "1" ] && sync_wiredmirror_aspect 0
done
EOF_DPINWATCH

# Generate CLI wrapper: system/bin/dpin-edid
cat > "$STAGE/system/bin/dpin-edid" <<'EOF_DPINEDID'
#!/system/bin/sh
set -eu
SYS_DIR="/sys/devices/platform/soc/soc:lt7911uxc"
DATA_DIR="/data/adb/aurahacks"
FW_DST="/vendor/firmware/lt7911_fw.bin"
STAGE="/dev/.aurahacks_stage"

FP="$(getprop ro.build.fingerprint 2>/dev/null || true)"
[ -n "$FP" ] || FP="unknown"
FP_KEY="$(printf '%s' "$FP" | sha256sum | cut -c1-16)"
CACHED_FW="$DATA_DIR/cache/$FP_KEY/dpin/lt7911_fw.bin"

cmd="${1:-status}"

show_status() {
    echo "=== LT7911UXC Hardware Status ==="
    cat "$SYS_DIR/firmware_upgrade" 2>/dev/null || echo "(unavailable)"
    echo "=== Active Mounted Firmware SHA-256 ==="
    sha256sum "$FW_DST" 2>/dev/null || true
    [ -f "$CACHED_FW" ] && echo "Cached Preset C FW: $(sha256sum "$CACHED_FW")"
    echo "=== Active DP-In Bind Mounts ==="
    mount | grep -E "lt7911|chiusecaseselector|chi\.override|camxoverridesettings|extensions\.xr" || true
    echo "=== Live Stream & DP Link Info ==="
    cat "$SYS_DIR/lt7911_stream_info" 2>/dev/null || true
    cat "$SYS_DIR/lt7911_dp_traning" 2>/dev/null | head -n 6 || true
    echo "=== Camera 5 RAW Stream Sizes ==="
    dumpsys media.camera >/data/local/tmp/_dpin_cam_dump.txt 2>/dev/null || true
    grep -E "opaqueRawSize|availableRawSizes|\[36 (3840|5120|6880|7680)" /data/local/tmp/_dpin_cam_dump.txt | head -n 20 || true
    rm -f /data/local/tmp/_dpin_cam_dump.txt
}

do_sharpen() {
    W=0; H=0
    if [ -r "$SYS_DIR/lt7911_stream_info" ]; then
        W=$(awk -F= '/^WIDTH=/{print $2}' "$SYS_DIR/lt7911_stream_info" 2>/dev/null || echo 0)
        H=$(awk -F= '/^HEIGHT=/{print $2}' "$SYS_DIR/lt7911_stream_info" 2>/dev/null || echo 0)
    fi
    [ "$W" -le 0 ] 2>/dev/null && W=3440
    [ "$H" -le 0 ] 2>/dev/null && H=1440
    TASK_ID=$(am stack list 2>/dev/null | grep -E "com\.google\.android\.apps\.vr\.wiredmirror" | sed -n 's/.*taskId=\([0-9][0-9]*\).*/\1/p' | head -n 1 || true)
    if [ -z "$TASK_ID" ]; then
        echo "WiredMirrorGen3 task not running."
        exit 1
    fi
    MAX_W=3408; MAX_H=2364; MIN_W=513; MIN_H=792
    TW="$W"; TH="$H"
    if [ "$TW" -gt "$MAX_W" ]; then
        TH=$(( (TH * MAX_W + TW / 2) / TW ))
        TW="$MAX_W"
    fi
    if [ "$TH" -gt "$MAX_H" ]; then
        TW=$(( (TW * MAX_H + TH / 2) / TH ))
        TH="$MAX_H"
    fi
    if [ "$TH" -lt "$MIN_H" ]; then
        TW=$(( (TW * MIN_H + TH / 2) / TH ))
        TH="$MIN_H"
        [ "$TW" -gt "$MAX_W" ] && TW="$MAX_W"
    fi
    if [ "$TW" -lt "$MIN_W" ]; then
        TH=$(( (TH * MIN_W + TW / 2) / TW ))
        TW="$MIN_W"
        [ "$TH" -gt "$MAX_H" ] && TH="$MAX_H"
    fi
    TOP=32
    BOTTOM=$(( TOP + TH ))
    echo "Resizing WiredMirrorGen3 task #$TASK_ID for ${W}x${H} -> 0 $TOP $TW $BOTTOM"
    am task resize "$TASK_ID" 0 "$TOP" "$TW" "$BOTTOM"
}

do_flash() {
    label="$1"
    echo "=== Flashing LT7911UXC SPI ($label) via hardware I2C-SPI bridge ==="
    echo "NOTE: USB-C host/DP cable MUST be unplugged (run over Wireless ADB)."
    dmesg -c >/dev/null 2>&1 || true
    if ! echo 2 > "$SYS_DIR/firmware_upgrade"; then
        echo "ERROR: Write rejected (make sure USB-C DP cable is unplugged!)"
        dmesg | grep -i lt7911 | tail -n 10 || true
        exit 1
    fi
    i=0
    while [ "$i" -lt 20 ]; do
        sleep 1
        i=$((i + 1))
        if dmesg | grep -q "LT7911 power down complete"; then
            break
        fi
    done
    sleep 1
    dmesg | grep -iE "lt7911|upgrade|crc|verify|flash|error|fail" | tail -n 20 || true
    cat "$SYS_DIR/firmware_upgrade" 2>/dev/null || true
}

case "$cmd" in
    status) show_status ;;
    sharpen) do_sharpen ;;
    flash-uw)
        [ -f "$CACHED_FW" ] || { echo "ERROR: Cached Preset C firmware not found at $CACHED_FW"; exit 1; }
        rm -f "$DATA_DIR/disable_dpin" 2>/dev/null || true
        if ! cmp -s "$CACHED_FW" "$FW_DST" 2>/dev/null; then
            umount "$FW_DST" 2>/dev/null || true
            mkdir -p "$STAGE"
            mount -o remount,rw,suid,exec "$STAGE" 2>/dev/null || true
            cp -f "$CACHED_FW" "$STAGE/lt7911_fw.bin"
            chown 0:0 "$STAGE/lt7911_fw.bin"
            chmod 0644 "$STAGE/lt7911_fw.bin"
            chcon u:object_r:vendor_firmware_file:s0 "$STAGE/lt7911_fw.bin"
            mount --bind "$STAGE/lt7911_fw.bin" "$FW_DST"
            mount -o remount,ro,suid,exec "$STAGE" 2>/dev/null || true
        fi
        do_flash "Preset C: 4-lane HBR2 Ultrawide/4K/16:10"
        echo "enhanced" > "$DATA_DIR/dpin_edid_flashed" 2>/dev/null || true
        ;;
    restore-stock)
        echo "=== Restoring 100% Stock LT7911UXC Firmware & CamX SensorModule ==="
        umount "$FW_DST" 2>/dev/null || true
        umount /vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin 2>/dev/null || true
        umount /vendor/lib64/com.qti.chiusecaseselector.so 2>/dev/null || true
        umount /vendor/etc/camera/camxoverridesettings.txt 2>/dev/null || true
        touch "$DATA_DIR/disable_dpin" 2>/dev/null || true
        rm -f "$DATA_DIR/dpin_edid_flashed" 2>/dev/null || true
        do_flash "STOCK 1920x1080@60/72Hz"
        echo "Stock firmware restored! Reboot Puck to restore stock CamX sensormodule."
        ;;
    *)
        echo "Usage: dpin-edid <status | sharpen | flash-uw | restore-stock>"
        exit 1
        ;;
esac
EOF_DPINEDID

chmod 0755 \
    "$STAGE/customize.sh" \
    "$STAGE/post-fs-data.sh" \
    "$STAGE/service.sh" \
    "$STAGE/uninstall.sh" \
    "$STAGE/files/aurahacks-patcher" \
    "$STAGE/files/aura_inputd" \
    "$STAGE/system/bin/xr-panel" \
    "$STAGE/system/bin/xr-hz" \
    "$STAGE/system/bin/xr-dpin-watch" \
    "$STAGE/system/bin/dpin-edid"

# Verify POSIX sh syntax on all suite scripts
for shf in \
    "$STAGE/customize.sh" \
    "$STAGE/post-fs-data.sh" \
    "$STAGE/service.sh" \
    "$STAGE/uninstall.sh" \
    "$STAGE/system/bin/xr-panel" \
    "$STAGE/system/bin/xr-hz" \
    "$STAGE/system/bin/xr-dpin-watch" \
    "$STAGE/system/bin/dpin-edid"; do
    sh -n "$shf"
done

echo "=== [5/6] Staging 4 standalone zero-blob feature modules ==="

# Helper to package one standalone module sharing /data/adb/aurahacks/aurahacks-patcher & core-post-fs-data.sh
build_standalone_module() {
    local mod_id="$1"
    local zip_name="$2"
    local mod_name="$3"
    local mod_desc="$4"
    local upd_json="$5"
    local legacy_id="$6"
    local feature_key="$7"  # hz | dpin | curved | input

    local sdir="$STANDALONE_ROOT/$mod_id"
    rm -rf "$sdir"
    mkdir -p "$sdir/files" "$sdir/system/bin"

    cat > "$sdir/module.prop" <<EOF_PROP
id=$mod_id
name=$mod_name
version=v4.0.0
versionCode=400
author=AuraHacks
updateJson=$upd_json
description=$mod_desc
EOF_PROP

    # Shared core patcher + shared composable post-fs-data orchestrator
    cp "$BUILD/aurahacks-patcher"  "$sdir/files/aurahacks-patcher"
    cp "$SUITE_DIR/post-fs-data.sh" "$sdir/files/core-post-fs-data.sh"

    # Thin post-fs-data.sh delegates to shared core-post-fs-data.sh (boot-once guarded!)
    cat > "$sdir/post-fs-data.sh" <<'EOF_SA_PFSD'
#!/system/bin/sh
MODDIR="${0%/*}"
[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0
CORE="/data/adb/aurahacks/core-post-fs-data.sh"
if [ ! -x "$CORE" ] && [ -f "$MODDIR/files/core-post-fs-data.sh" ]; then
    mkdir -p /data/adb/aurahacks
    cp -f "$MODDIR/files/core-post-fs-data.sh" "$CORE"
    chmod 0755 "$CORE"
fi
[ -x "$CORE" ] && exec "$CORE"
exit 0
EOF_SA_PFSD

    local cli_list=""
    local need_hooks="0"
    local need_daemon="0"

    case "$feature_key" in
        hz)
            cp "$STAGE/system/bin/xr-hz"         "$sdir/system/bin/xr-hz"
            cp "$STAGE/system/bin/xr-dpin-watch" "$sdir/system/bin/xr-dpin-watch"
            cli_list="xr-hz xr-dpin-watch"
            cat > "$sdir/service.sh" <<'EOF_HZ_SVC'
#!/system/bin/sh
MODDIR="${0%/*}"
DATA_DIR="/data/adb/aurahacks"
[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0
[ -d /data/adb/modules/aurahacks_suite ] && [ ! -f /data/adb/modules/aurahacks_suite/disable ] && exit 0
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 90 ]; do
    sleep 1; i=$((i + 1))
done
sleep 2
HZ_MODE="90"
[ -f "$DATA_DIR/hz.conf" ] && read -r HZ_MODE < "$DATA_DIR/hz.conf"
if [ -x "$MODDIR/system/bin/xr-hz" ]; then
    case "$HZ_MODE" in
        60|72|90|auto) "$MODDIR/system/bin/xr-hz" "$HZ_MODE" </dev/null >/dev/null 2>&1 || true ;;
    esac
fi
if [ -x "$MODDIR/system/bin/xr-dpin-watch" ]; then
    setsid "$MODDIR/system/bin/xr-dpin-watch" </dev/null >>"$DATA_DIR/dpin_watch.log" 2>&1 &
fi
EOF_HZ_SVC
            ;;
        dpin)
            cp "$STAGE/system/bin/dpin-edid"     "$sdir/system/bin/dpin-edid"
            cp "$STAGE/system/bin/xr-dpin-watch" "$sdir/system/bin/xr-dpin-watch"
            cli_list="dpin-edid xr-dpin-watch"
            cat > "$sdir/service.sh" <<'EOF_DPIN_SVC'
#!/system/bin/sh
MODDIR="${0%/*}"
DATA_DIR="/data/adb/aurahacks"
[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0
[ -d /data/adb/modules/aurahacks_suite ] && [ ! -f /data/adb/modules/aurahacks_suite/disable ] && exit 0
[ -d /data/adb/modules/aura_refresh_rate ] && [ ! -f /data/adb/modules/aura_refresh_rate/disable ] && exit 0
mkdir -p "$DATA_DIR"
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 90 ]; do
    sleep 1; i=$((i + 1))
done
sleep 2
if [ -x "$MODDIR/system/bin/xr-dpin-watch" ]; then
    setsid "$MODDIR/system/bin/xr-dpin-watch" </dev/null >>"$DATA_DIR/dpin_watch.log" 2>&1 &
fi
EOF_DPIN_SVC
            ;;
        curved)
            cp "$BUILD/sf_hooks_pic.bin"         "$sdir/files/sf_hooks_pic.bin"
            cp "$STAGE/system/bin/xr-panel"      "$sdir/system/bin/xr-panel"
            cli_list="xr-panel"
            need_hooks="1"
            ;;
        input)
            cp "$BUILD/sf_hooks_pic.bin"         "$sdir/files/sf_hooks_pic.bin"
            cp "$BUILD/aura_inputd"              "$sdir/files/aura_inputd"
            cp "$BUILD/AuraHacks.apk"            "$sdir/files/AuraHacks.apk"
            cp "$STAGE/files/apk_version_code"   "$sdir/files/apk_version_code"
            cp "$STAGE/system/bin/xr-panel"      "$sdir/system/bin/xr-panel"
            cli_list="xr-panel"
            need_hooks="1"
            need_daemon="1"
            cat > "$sdir/service.sh" <<'EOF_IN_SVC'
#!/system/bin/sh
MODDIR="${0%/*}"
DATA_DIR="/data/adb/aurahacks"
PKG="com.xreal.aurahacks"
[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0
[ -d /data/adb/modules/aurahacks_suite ] && [ ! -f /data/adb/modules/aurahacks_suite/disable ] && exit 0
mkdir -p "$DATA_DIR"
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 90 ]; do
    sleep 1; i=$((i + 1))
done
sleep 2
if [ ! -x "$DATA_DIR/aura_inputd" ] && [ -f "$MODDIR/files/aura_inputd" ]; then
    cp -f "$MODDIR/files/aura_inputd" "$DATA_DIR/aura_inputd"
    chmod 0755 "$DATA_DIR/aura_inputd"
fi
if [ -x "$DATA_DIR/aura_inputd" ]; then
    pkill -x aura_inputd 2>/dev/null || true
    sleep 0.2
    setsid "$DATA_DIR/aura_inputd" </dev/null >"$DATA_DIR/aura_inputd.log" 2>&1 &
fi
BUNDLED_APK="$MODDIR/files/AuraHacks.apk"
BUNDLED_VC_FILE="$MODDIR/files/apk_version_code"
if [ -f "$BUNDLED_APK" ] && [ -f "$BUNDLED_VC_FILE" ]; then
    BUNDLED_VC="$(tr -cd '0-9' < "$BUNDLED_VC_FILE")"
    INST_VC="$(dumpsys package "$PKG" 2>/dev/null | sed -n 's/.*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n 1)"
    [ -n "$BUNDLED_VC" ] || BUNDLED_VC=0
    [ -n "$INST_VC" ] || INST_VC=0
    if [ "$BUNDLED_VC" -gt "$INST_VC" ]; then
        TMP_APK="/data/local/tmp/_aurahacks_bundled.apk"
        cp -f "$BUNDLED_APK" "$TMP_APK" && chmod 0644 "$TMP_APK"
        if pm install -r "$TMP_APK" </dev/null >/dev/null 2>&1; then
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
            for tile in "custom(${PKG}/.AirMouseTileService)" "custom(${PKG}/.HandGestureTileService)"; do
                case "$NEW_TILES" in
                    *"$tile"*) ;;
                    "") NEW_TILES="$tile" ;;
                    *) NEW_TILES="${tile},${NEW_TILES}" ;;
                esac
            done
            [ "$NEW_TILES" != "$CUR_TILES" ] && settings put secure sysui_qs_tiles "$NEW_TILES" >/dev/null 2>&1 || true
        fi
        rm -f "$TMP_APK"
    fi
fi
am start-foreground-service -n "${PKG}/.AuraService" -a "${PKG}.START" </dev/null >/dev/null 2>&1 || true
EOF_IN_SVC
            ;;
    esac

    cat > "$sdir/customize.sh" <<EOF_SA_CUST
#!/system/bin/sh
SKIPUNZIP=0
DATA_DIR="/data/adb/aurahacks"
MOD_ID="$mod_id"
MOD_LIVE="/data/adb/modules/$mod_id"
LEGACY_ID="$legacy_id"

ui_print "********************************************************"
ui_print "  $mod_name (v4.0 Zero-Blob)"
ui_print "********************************************************"

mkdir -p "\$DATA_DIR/cache" "\$DATA_DIR/backups"

cp -f "\$MODPATH/files/aurahacks-patcher" "\$DATA_DIR/aurahacks-patcher.new"
chmod 0755 "\$DATA_DIR/aurahacks-patcher.new"
mv -f "\$DATA_DIR/aurahacks-patcher.new" "\$DATA_DIR/aurahacks-patcher"

cp -f "\$MODPATH/files/core-post-fs-data.sh" "\$DATA_DIR/core-post-fs-data.sh.new"
chmod 0755 "\$DATA_DIR/core-post-fs-data.sh.new"
mv -f "\$DATA_DIR/core-post-fs-data.sh.new" "\$DATA_DIR/core-post-fs-data.sh"

if [ "$need_hooks" = "1" ] && [ -f "\$MODPATH/files/sf_hooks_pic.bin" ]; then
    cp -f "\$MODPATH/files/sf_hooks_pic.bin" "\$DATA_DIR/sf_hooks_pic.bin.new"
    chmod 0644 "\$DATA_DIR/sf_hooks_pic.bin.new"
    mv -f "\$DATA_DIR/sf_hooks_pic.bin.new" "\$DATA_DIR/sf_hooks_pic.bin"
fi

if [ "$need_daemon" = "1" ] && [ -f "\$MODPATH/files/aura_inputd" ]; then
    cp -f "\$MODPATH/files/aura_inputd" "\$DATA_DIR/aura_inputd.new"
    chmod 0755 "\$DATA_DIR/aura_inputd.new"
    mv -f "\$DATA_DIR/aura_inputd.new" "\$DATA_DIR/aura_inputd"
fi

set_perm_recursive "\$MODPATH" 0 0 0755 0644
set_perm "\$MODPATH/post-fs-data.sh" 0 0 0755 u:object_r:system_file:s0
set_perm "\$MODPATH/uninstall.sh"    0 0 0755 u:object_r:system_file:s0
[ -f "\$MODPATH/service.sh" ] && set_perm "\$MODPATH/service.sh" 0 0 0755 u:object_r:system_file:s0

for bin_name in $cli_list; do
    if [ -f "\$MODPATH/system/bin/\$bin_name" ]; then
        set_perm "\$MODPATH/system/bin/\$bin_name" 0 2000 0755 u:object_r:system_file:s0
        if [ -d /data/adb/ksu/bin ]; then
            ln -sf "\$MOD_LIVE/system/bin/\$bin_name" "/data/adb/ksu/bin/\$bin_name"
        fi
    fi
done
if [ -d /data/adb/ksu/bin ]; then
    ln -sf "\$DATA_DIR/aurahacks-patcher" /data/adb/ksu/bin/aurahacks-patcher
fi

if [ -n "\$LEGACY_ID" ] && [ -d "/data/adb/modules_update/\$LEGACY_ID" ]; then
    rm -rf "/data/adb/modules_update/\$LEGACY_ID"
    ui_print "- Cleared staged legacy module update: \$LEGACY_ID"
fi
if [ -n "\$LEGACY_ID" ] && [ -d "/data/adb/modules/\$LEGACY_ID" ] && [ ! -f "/data/adb/modules/\$LEGACY_ID/disable" ]; then
    touch "/data/adb/modules/\$LEGACY_ID/disable"
    ui_print "- Disabled legacy module: \$LEGACY_ID"
fi

ui_print "- Installed \$MOD_ID! Reboot Puck to self-patch & activate."
EOF_SA_CUST

    cat > "$sdir/uninstall.sh" <<EOF_SA_UNINST
#!/system/bin/sh
SELF_ID="$mod_id"
OTHER_ACTIVE=0
for peer in aurahacks_suite aura_refresh_rate aura_dpin_ultrawide aura_curved_panels aura_spatial_mouse; do
    [ "\$peer" = "\$SELF_ID" ] && continue
    if [ -d "/data/adb/modules/\$peer" ] && [ ! -f "/data/adb/modules/\$peer/remove" ]; then
        OTHER_ACTIVE=1
        break
    fi
done
if [ "\$OTHER_ACTIVE" = "0" ]; then
    pkill -x aura_inputd 2>/dev/null || true
    for bin_name in xr-panel xr-hz xr-dpin-watch dpin-edid aurahacks-patcher; do
        rm -f "/data/adb/ksu/bin/\$bin_name"
    done
    rm -rf /data/adb/aurahacks/cache
    rm -f /data/adb/aurahacks/patch_status.json \
          /data/adb/aurahacks/aurahacks-patcher \
          /data/adb/aurahacks/sf_hooks_pic.bin \
          /data/adb/aurahacks/core-post-fs-data.sh \
          /data/adb/aurahacks/aura_inputd
fi
EOF_SA_UNINST

    chmod 0755 "$sdir/customize.sh" "$sdir/post-fs-data.sh" "$sdir/uninstall.sh" \
        "$sdir/files/aurahacks-patcher" "$sdir/files/core-post-fs-data.sh"
    [ -f "$sdir/service.sh" ] && chmod 0755 "$sdir/service.sh"
    [ -f "$sdir/files/aura_inputd" ] && chmod 0755 "$sdir/files/aura_inputd"
    for b in $cli_list; do
        chmod 0755 "$sdir/system/bin/$b"
        sh -n "$sdir/system/bin/$b"
    done

    sh -n "$sdir/customize.sh"
    sh -n "$sdir/post-fs-data.sh"
    sh -n "$sdir/uninstall.sh"
    [ -f "$sdir/service.sh" ] && sh -n "$sdir/service.sh"

    local out_zip="$BUILD/$zip_name"
    rm -f "$out_zip"
    (cd "$sdir" && zip -q -r -9 "$out_zip" .)
}

build_standalone_module \
    "aura_refresh_rate" \
    "aura-refresh-rate-v4.zip" \
    "AuraHacks Refresh Rate (60/72/90Hz)" \
    "Standalone zero-blob 60/72/90Hz refresh-rate unlock for XREAL Aura: on-device self-healing patcher for surfaceflinger, libsurfaceflinger.so, and runtime_policy_config.json with xr-hz CLI and OTA fingerprint cache." \
    "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/updates/aura-refresh-rate.json" \
    "xreal_60_90_unlock" \
    "hz"

build_standalone_module \
    "aura_dpin_ultrawide" \
    "aura-dpin-ultrawide-v4.zip" \
    "AuraHacks Wired Display (DP-In 4K60 & Ultrawide)" \
    "Standalone zero-blob Wired Display DP-In Preset C unlock (3840x2160@60Hz + 2560x1600/3440x1440/3840x1080): on-device self-healing patcher for LT7911UXC firmware, CamX sensormodule, chiusecaseselector, and xr-dpin-watch." \
    "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/updates/aura-dpin-ultrawide.json" \
    "xreal_dpin_ultrawide" \
    "dpin"

build_standalone_module \
    "aura_curved_panels" \
    "aura-curved-panels-v4.zip" \
    "AuraHacks Curved Panels & 4K Sharpness" \
    "Standalone zero-blob SpaceFlinger v4.0 visual plugin (11 hooks: 1-4, 13-17, 19-20): adaptive panel curvature (0-150%), native curved resize handles, 4K panel supersampling, Top Collapsed Pill direct drag, near-field 0.32m 2-finger direct poke unlock, and live hot-reload via xr-panel." \
    "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/updates/aura-curved-panels.json" \
    "xreal_spaceflinger_mods" \
    "curved"

build_standalone_module \
    "aura_spatial_mouse" \
    "aura-spatial-mouse-v4.zip" \
    "AuraHacks Spatial Pointer & Touch" \
    "Standalone zero-blob SpaceFlinger v4.0 input plugin (9 hooks: 5-12, 18) + aura_inputd: 3DoF waist-level laser pointer, 3D Vulkan beam, auto-sleep, wrist-twist drag depth, 90Hz direct touch-swipe, larger Swype keyboard, tuned 6DoF double-clap hand mute, thumb-tuck direct-poke laser auto-off, HV-LRA haptics, and WiredMirror USB HID forwarding with automatic Android cursor hide." \
    "https://raw.githubusercontent.com/JeffOwOSun/aurahacks/main/updates/aura-spatial-mouse.json" \
    "xreal_spaceflinger_mods" \
    "input"

echo "=== [6/6] Packaging AuraHacks-Suite-v4.zip & SHA256SUMS.txt ==="
SUITE_ZIP="$BUILD/AuraHacks-Suite-v4.zip"
rm -f "$SUITE_ZIP"
(cd "$STAGE" && zip -q -r -9 "$SUITE_ZIP" .)

{
    printf '%s  %s\n' "$(sha256_file "$SUITE_ZIP")"                          "AuraHacks-Suite-v4.zip"
    printf '%s  %s\n' "$(sha256_file "$BUILD/aura-refresh-rate-v4.zip")"     "aura-refresh-rate-v4.zip"
    printf '%s  %s\n' "$(sha256_file "$BUILD/aura-dpin-ultrawide-v4.zip")"   "aura-dpin-ultrawide-v4.zip"
    printf '%s  %s\n' "$(sha256_file "$BUILD/aura-curved-panels-v4.zip")"    "aura-curved-panels-v4.zip"
    printf '%s  %s\n' "$(sha256_file "$BUILD/aura-spatial-mouse-v4.zip")"    "aura-spatial-mouse-v4.zip"
    printf '%s  %s\n' "$(sha256_file "$BUILD/AuraHacks.apk")"                "AuraHacks.apk"
    printf '%s  %s\n' "$(sha256_file "$BUILD/aurahacks-patcher")"            "aurahacks-patcher"
    printf '%s  %s\n' "$(sha256_file "$BUILD/sf_hooks_pic.bin")"             "sf_hooks_pic.bin"
    printf '%s  %s\n' "$(sha256_file "$BUILD/aura_inputd")"                  "aura_inputd"
} > "$BUILD/SHA256SUMS.txt"

ls -lh \
    "$SUITE_ZIP" \
    "$BUILD/aura-refresh-rate-v4.zip" \
    "$BUILD/aura-dpin-ultrawide-v4.zip" \
    "$BUILD/aura-curved-panels-v4.zip" \
    "$BUILD/aura-spatial-mouse-v4.zip" \
    "$BUILD/AuraHacks.apk" \
    "$BUILD/aurahacks-patcher" \
    "$BUILD/sf_hooks_pic.bin" \
    "$BUILD/aura_inputd"
echo "--- SHA256SUMS.txt ---"
cat "$BUILD/SHA256SUMS.txt"
echo "AURAHACKS_SUITE_V4_BUILD_PASSED"
