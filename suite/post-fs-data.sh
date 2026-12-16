#!/system/bin/sh
# AuraHacks v4.0 — Shared Self-Healing Early-Boot Patcher & Mount Orchestrator
# Runs synchronously during KernelSU `post-fs-data` before SurfaceFlinger & SystemUI start.
#
# Supports BOTH:
#   - All-in-one `aurahacks_suite` (all 4 features enabled by default, toggled via modules.conf)
#   - Any subset/combination of the 4 standalone modules:
#       * `aura_refresh_rate`   (hz)
#       * `aura_dpin_ultrawide` (dpin)
#       * `aura_curved_panels`  (curved: SpaceFlinger Hooks 1-4, 13-17, 19-20)
#       * `aura_spatial_mouse`  (input:  SpaceFlinger Hooks 5-12, 18 + aura_inputd)
#
# Safety guarantees:
#   1. Zero proprietary blobs; patches live unmounted stock OS binaries directly on device.
#   2. Boot-once guard (/dev/.aurahacks_pfsd_ran) makes installing multiple standalone modules
#      100% race-free and composable (e.g., curved + input patch libspaceflinger ONCE together).
#   3. Strict fail-closed per-module isolation: if `curved`, `input`, `dpin`, or `hz` fails on
#      a future OTA, ONLY that failing plugin/subsystem is skipped (zero bootloop!).
#   4. Stages executables/vendor/policy files in `suid,exec` tmpfs (/dev/.aurahacks_stage,
#      remounted `ro,suid,exec`) with exact SELinux contexts.

MODDIR="${0%/*}"
DATA_DIR="/data/adb/aurahacks"
LOG="$DATA_DIR/post-fs-data.log"
STAGE="/dev/.aurahacks_stage"
BOOT_GUARD="/dev/.aurahacks_pfsd_ran"
PATCHER="$DATA_DIR/aurahacks-patcher"
HOOKS_BIN="$DATA_DIR/sf_hooks_pic.bin"
STATUS_JSON="$DATA_DIR/patch_status.json"
MOD_CONF="$DATA_DIR/modules.conf"

if [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
    exit 0
fi

# When multiple standalone AuraHacks modules are installed, run the shared orchestrator once
# per boot after inspecting the union of all enabled AuraHacks modules.
if [ -f "$BOOT_GUARD" ] && [ "${AURAHACKS_FORCE_PFSD:-0}" != "1" ]; then
    exit 0
fi
: > "$BOOT_GUARD" 2>/dev/null || true

mkdir -p "$DATA_DIR"

mod_active() {
    [ -d "/data/adb/modules/$1" ] \
        && [ ! -f "/data/adb/modules/$1/disable" ] \
        && [ ! -f "/data/adb/modules/$1/remove" ]
}

json_esc() {
    printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g' | tr '\r\n' '  '
}

json_top_field() {
    # Extract top-level string key "$2" from single-line JSON file "$1",
    # ignoring nested objects (curved/input/files) so greedy sed never mismatches.
    [ -f "$1" ] || return 0
    sed 's/,"curved":{.*//; s/,"input":{.*//; s/,"files":{.*//' "$1" \
        | sed -n "s/.*\"$2\":\"\([^\"]*\)\".*/\1/p" | head -n 1
}

json_nested_field() {
    # Extract string key "$3" inside flat nested object "$2":{...} from single-line JSON file "$1"
    [ -f "$1" ] || return 0
    sed -n "s/.*\"$2\":{\([^}]*\)}.*/\1/p" "$1" | head -n 1 \
        | sed -n "s/.*\"$3\":\"\([^\"]*\)\".*/\1/p" | head -n 1
}

file_sha() {
    sha256sum "$1" 2>/dev/null | awk '{print $1}'
}

{
    echo "=== AuraHacks v4.0 post-fs-data ($(date)) ==="

    # 1. Determine active feature mask across all-in-one suite and standalone modules
    SUITE_ACTIVE=0
    if mod_active aurahacks_suite || [ "$MODDIR" = "/data/adb/modules/aurahacks_suite" ]; then
        SUITE_ACTIVE=1
    fi

    if [ "$SUITE_ACTIVE" = "1" ]; then
        EN_HZ=1
        EN_DPIN=1
        EN_CURVED=1
        EN_INPUT=1
    else
        EN_HZ=0;     mod_active aura_refresh_rate   && EN_HZ=1
        EN_DPIN=0;   mod_active aura_dpin_ultrawide && EN_DPIN=1
        EN_CURVED=0; mod_active aura_curved_panels  && EN_CURVED=1
        EN_INPUT=0;  mod_active aura_spatial_mouse  && EN_INPUT=1
    fi

    # Overlay /data/adb/aurahacks/modules.conf (enable_hz, enable_dpin, enable_curved, enable_input)
    if [ -f "$MOD_CONF" ]; then
        while IFS='=' read -r mk mv; do
            case "$mk" in
                enable_hz)     [ "$mv" = "0" ] && EN_HZ=0 ;;
                enable_dpin)   [ "$mv" = "0" ] && EN_DPIN=0 ;;
                enable_curved) [ "$mv" = "0" ] && EN_CURVED=0 ;;
                enable_input)  [ "$mv" = "0" ] && EN_INPUT=0 ;;
            esac
        done < "$MOD_CONF"
    fi

    # Honor legacy per-subsystem opt-out flag files
    [ -f "$DATA_DIR/disable_hz" ]     && EN_HZ=0
    [ -f "$DATA_DIR/disable_dpin" ]   && EN_DPIN=0
    [ -f "$DATA_DIR/disable_sf" ]     && { EN_CURVED=0; EN_INPUT=0; }
    [ -f "$DATA_DIR/disable_curved" ] && EN_CURVED=0
    [ -f "$DATA_DIR/disable_input" ]  && EN_INPUT=0

    echo "Module mask: suite=$SUITE_ACTIVE hz=$EN_HZ dpin=$EN_DPIN curved=$EN_CURVED input=$EN_INPUT"

    # 2. Refresh /data/adb/ksu/bin symlinks from active module directories
    if [ -d /data/adb/ksu/bin ]; then
        for m_id in aurahacks_suite aura_refresh_rate aura_dpin_ultrawide aura_curved_panels aura_spatial_mouse; do
            mod_active "$m_id" || continue
            for bin_name in xr-panel xr-hz xr-dpin-watch dpin-edid; do
                if [ -x "/data/adb/modules/$m_id/system/bin/$bin_name" ]; then
                    ln -sf "/data/adb/modules/$m_id/system/bin/$bin_name" "/data/adb/ksu/bin/$bin_name"
                fi
            done
        done
        if [ -x "$PATCHER" ]; then
            ln -sf "$PATCHER" /data/adb/ksu/bin/aurahacks-patcher
        fi
    fi

    # 3. Restore persisted SpaceFlinger properties before SystemUI starts (when curved or input active)
    if [ "$EN_CURVED" = "1" ] || [ "$EN_INPUT" = "1" ]; then
        PANEL_CONF="$DATA_DIR/panel.conf"
        HAND_CONF="$DATA_DIR/hand.conf"
        P_STR="85"
        P_ASP="1.50"
        P_SS="2.0"
        P_HM="0"
        P_CT="1"
        if [ -f "$PANEL_CONF" ]; then
            while IFS='=' read -r k v; do
                case "$k" in
                    strength) [ -n "$v" ] && P_STR="$v" ;;
                    min_aspect) [ -n "$v" ] && P_ASP="$v" ;;
                    supersample) [ -n "$v" ] && P_SS="$v" ;;
                esac
            done < "$PANEL_CONF"
        fi
        if [ -f "$HAND_CONF" ]; then
            while IFS='=' read -r k v; do
                case "$k" in
                    hand_muted) [ -n "$v" ] && P_HM="$v" ;;
                    clap_toggle) [ -n "$v" ] && P_CT="$v" ;;
                esac
            done < "$HAND_CONF"
        fi
        setprop debug.aurahacks.curve_str "$P_STR"
        setprop debug.aurahacks.curve_asp "$P_ASP"
        setprop debug.aurahacks.panel_ss "$P_SS"
        setprop debug.aurahacks.hand_muted "$P_HM"
        setprop debug.aurahacks.clap_toggle "$P_CT"
        setprop debug.aurahacks.laser_mode "1"
        setprop debug.aurahacks.laser_beam "1"
        setprop debug.aurahacks.fov_clamp "1"
        setprop debug.aurahacks.panel_ver "1"
        echo "Restored debug.aurahacks.* (str=$P_STR asp=$P_ASP ss=$P_SS hm=$P_HM ct=$P_CT)"
    fi

    # 4. Compute OS fingerprint cache key
    FP="$(getprop ro.build.fingerprint 2>/dev/null || true)"
    [ -n "$FP" ] || FP="unknown"
    FP_KEY="$(printf '%s' "$FP" | sha256sum | cut -c1-16)"
    CACHE_ROOT="$DATA_DIR/cache"
    CACHE_DIR="$CACHE_ROOT/$FP_KEY"
    mkdir -p "$CACHE_DIR/sf" "$CACHE_DIR/dpin" "$CACHE_DIR/hz"
    echo "Build FP: $FP (cache key=$FP_KEY)"

    # Ensure patcher and PIC hooks blob are present (sync from module bundle if missing)
    if [ ! -x "$PATCHER" ] && [ -f "$MODDIR/files/aurahacks-patcher" ]; then
        cp -f "$MODDIR/files/aurahacks-patcher" "$PATCHER"
        chmod 0755 "$PATCHER"
    fi
    if [ ! -f "$HOOKS_BIN" ] && [ -f "$MODDIR/files/sf_hooks_pic.bin" ]; then
        cp -f "$MODDIR/files/sf_hooks_pic.bin" "$HOOKS_BIN"
        chmod 0644 "$HOOKS_BIN"
    fi

    PATCHER_SHA="$(file_sha "$PATCHER")"
    HOOKS_SHA="$(file_sha "$HOOKS_BIN")"

    # 5. Prepare suid,exec tmpfs staging mount only when dpin or hz is enabled
    STAGE_READY="1"
    if [ "$EN_DPIN" = "1" ] || [ "$EN_HZ" = "1" ]; then
        mkdir -p "$STAGE"
        umount "$STAGE" 2>/dev/null || true
        mount -t tmpfs -o size=48M,mode=0755,suid,exec tmpfs "$STAGE"
        STAGE_READY="$?"
        echo "Mounted tmpfs $STAGE (rc=$STAGE_READY)"
    fi

    # Per-module status fields
    SF_STATUS="disabled";     SF_REASON="";     SF_STOCK_SHA="";     SF_PATCHED_SHA=""
    CURVED_STATUS="disabled"; CURVED_REASON=""; CURVED_STOCK_SHA=""; CURVED_PATCHED_SHA=""
    INPUT_STATUS="disabled";  INPUT_REASON="";  INPUT_STOCK_SHA="";  INPUT_PATCHED_SHA=""
    DPIN_STATUS="disabled";   DPIN_REASON="";   DPIN_STOCK_SHA="";   DPIN_PATCHED_SHA=""
    HZ_STATUS="disabled";     HZ_REASON="";     HZ_STOCK_SHA="";     HZ_PATCHED_SHA=""

    # =========================================================================
    # Subsystems A1 & A2: SpaceFlinger v4 (`curved` + `input` decoupled plugins)
    # =========================================================================
    SF_ENABLE=""
    if [ "$EN_CURVED" = "1" ] && [ "$EN_INPUT" = "1" ]; then
        SF_ENABLE="curved,input"
    elif [ "$EN_CURVED" = "1" ]; then
        SF_ENABLE="curved"
    elif [ "$EN_INPUT" = "1" ]; then
        SF_ENABLE="input"
    fi

    SF_SYS="/system_ext/lib64/libspaceflinger_jni_vulkan.so"
    SF_CACHE="$CACHE_DIR/sf/libspaceflinger_jni_vulkan.so"
    SF_STAMP="$CACHE_DIR/sf/stamp"
    SF_PSHA="$CACHE_DIR/sf/patched.sha256"
    SF_RES="$CACHE_DIR/sf/result.json"

    if [ -z "$SF_ENABLE" ]; then
        SF_STATUS="disabled"
        SF_REASON="curved and input modules disabled"
        CURVED_STATUS="disabled"; CURVED_REASON="disabled"
        INPUT_STATUS="disabled";  INPUT_REASON="disabled"
    elif [ ! -f "$SF_SYS" ]; then
        SF_STATUS="skipped"
        SF_REASON="stock libspaceflinger_jni_vulkan.so missing"
        [ "$EN_CURVED" = "1" ] && { CURVED_STATUS="skipped"; CURVED_REASON="$SF_REASON"; }
        [ "$EN_INPUT" = "1" ]  && { INPUT_STATUS="skipped";  INPUT_REASON="$SF_REASON"; }
    elif [ ! -x "$PATCHER" ] || [ ! -f "$HOOKS_BIN" ]; then
        SF_STATUS="failed"
        SF_REASON="aurahacks-patcher or sf_hooks_pic.bin missing"
        [ "$EN_CURVED" = "1" ] && { CURVED_STATUS="failed"; CURVED_REASON="$SF_REASON"; }
        [ "$EN_INPUT" = "1" ]  && { INPUT_STATUS="failed";  INPUT_REASON="$SF_REASON"; }
    else
        SF_STOCK_SHA="$(file_sha "$SF_SYS")"
        SF_WANT="${SF_STOCK_SHA}:${HOOKS_SHA}:${PATCHER_SHA}:${SF_ENABLE}"
        SF_HAVE="$(cat "$SF_STAMP" 2>/dev/null || true)"
        SF_HIT=0
        if [ -f "$SF_CACHE" ] && [ "$SF_HAVE" = "$SF_WANT" ] && [ -f "$SF_PSHA" ]; then
            SF_HIT=1
            SF_PATCHED_SHA="$(cat "$SF_PSHA" 2>/dev/null || true)"
            RAW_SF_ST="$(json_top_field "$SF_RES" status)"
            SF_REASON="$(json_top_field "$SF_RES" reason)"
            if [ "$RAW_SF_ST" = "partial" ]; then
                SF_STATUS="partial"
            else
                SF_STATUS="cached"
            fi
            echo "[sf] Cache hit (enable=$SF_ENABLE status=$SF_STATUS sha=$SF_PATCHED_SHA)"
        else
            echo "[sf] Cache miss; running on-device SpaceFlinger v4 PIC patcher (--enable $SF_ENABLE)..."
            rm -f "$SF_CACHE" "$SF_STAMP" "$SF_PSHA" "$SF_RES"
            if "$PATCHER" sf --in "$SF_SYS" --hooks "$HOOKS_BIN" --enable "$SF_ENABLE" \
                --out "$SF_CACHE" --json-out "$SF_RES"; then
                if [ -f "$SF_CACHE" ]; then
                    SF_PATCHED_SHA="$(file_sha "$SF_CACHE")"
                    printf '%s' "$SF_WANT" > "$SF_STAMP"
                    printf '%s' "$SF_PATCHED_SHA" > "$SF_PSHA"
                    RAW_SF_ST="$(json_top_field "$SF_RES" status)"
                    SF_REASON="$(json_top_field "$SF_RES" reason)"
                    if [ "$RAW_SF_ST" = "partial" ]; then
                        SF_STATUS="partial"
                    else
                        SF_STATUS="ok"
                    fi
                    echo "[sf] Patched OK (enable=$SF_ENABLE status=$SF_STATUS sha=$SF_PATCHED_SHA)"
                else
                    SF_STATUS="failed"
                    SF_REASON="patcher exited 0 without output binary"
                fi
            else
                rm -f "$SF_CACHE"
                SF_STATUS="failed"
                SF_REASON="$(json_top_field "$SF_RES" reason)"
                [ -n "$SF_REASON" ] || SF_REASON="sf ABI/hook verification failed (fail-closed)"
                echo "[sf] FAIL-CLOSED: $SF_REASON (leaving stock SpaceFlinger intact)"
            fi
        fi

        # Populate independent per-plugin `curved` and `input` statuses from result.json
        if [ "$EN_CURVED" = "1" ]; then
            CURVED_STOCK_SHA="$SF_STOCK_SHA"
            C_RAW="$(json_nested_field "$SF_RES" curved status)"
            CURVED_REASON="$(json_nested_field "$SF_RES" curved reason)"
            if [ "$C_RAW" = "ok" ]; then
                CURVED_STATUS="$( [ "$SF_HIT" = "1" ] && echo cached || echo ok )"
                CURVED_PATCHED_SHA="$SF_PATCHED_SHA"
            elif [ -n "$C_RAW" ]; then
                CURVED_STATUS="$C_RAW"
            elif [ "$SF_STATUS" = "ok" ] || [ "$SF_STATUS" = "cached" ]; then
                CURVED_STATUS="$SF_STATUS"
                CURVED_PATCHED_SHA="$SF_PATCHED_SHA"
            else
                CURVED_STATUS="failed"
                [ -n "$CURVED_REASON" ] || CURVED_REASON="$SF_REASON"
            fi
        else
            CURVED_STATUS="disabled"
            CURVED_REASON="disabled"
        fi

        if [ "$EN_INPUT" = "1" ]; then
            INPUT_STOCK_SHA="$SF_STOCK_SHA"
            I_RAW="$(json_nested_field "$SF_RES" input status)"
            INPUT_REASON="$(json_nested_field "$SF_RES" input reason)"
            if [ "$I_RAW" = "ok" ]; then
                INPUT_STATUS="$( [ "$SF_HIT" = "1" ] && echo cached || echo ok )"
                INPUT_PATCHED_SHA="$SF_PATCHED_SHA"
            elif [ -n "$I_RAW" ]; then
                INPUT_STATUS="$I_RAW"
            elif [ "$SF_STATUS" = "ok" ] || [ "$SF_STATUS" = "cached" ]; then
                INPUT_STATUS="$SF_STATUS"
                INPUT_PATCHED_SHA="$SF_PATCHED_SHA"
            else
                INPUT_STATUS="failed"
                [ -n "$INPUT_REASON" ] || INPUT_REASON="$SF_REASON"
            fi
        else
            INPUT_STATUS="disabled"
            INPUT_REASON="disabled"
        fi

        # Mount on ok, cached, OR partial (healthy plugin remains active even if peer drifted!)
        if [ "$SF_STATUS" = "ok" ] || [ "$SF_STATUS" = "cached" ] || [ "$SF_STATUS" = "partial" ]; then
            chown 0:0 "$SF_CACHE"
            chmod 0644 "$SF_CACHE"
            chcon u:object_r:system_lib_file:s0 "$SF_CACHE"
            if mount --bind "$SF_CACHE" "$SF_SYS"; then
                echo "[sf] Bind-mounted $SF_CACHE -> $SF_SYS (curved=$CURVED_STATUS input=$INPUT_STATUS)"
            else
                SF_STATUS="failed"
                SF_REASON="mount --bind failed for libspaceflinger_jni_vulkan.so"
                [ "$EN_CURVED" = "1" ] && { CURVED_STATUS="failed"; CURVED_REASON="$SF_REASON"; }
                [ "$EN_INPUT" = "1" ]  && { INPUT_STATUS="failed";  INPUT_REASON="$SF_REASON"; }
                echo "[sf] ERROR: $SF_REASON"
            fi
        fi
    fi

    # =========================================================================
    # Subsystem B: DP-In Ultrawide / 4K Preset C (`aura_dpin_ultrawide`)
    # =========================================================================
    DP_FW="/vendor/firmware/lt7911_fw.bin"
    DP_SM="/vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin"
    DP_CHI="/vendor/lib64/com.qti.chiusecaseselector.so"
    DP_OVR="/vendor/etc/camera/camxoverridesettings.txt"
    DP_CHI_OVR="/vendor/lib64/hw/com.qti.chi.override.so"
    DP_XR_EXT="/system_ext/framework/com.android.extensions.xr.jar"
    DP_DIR="$CACHE_DIR/dpin"
    DP_STAMP="$DP_DIR/stamp"
    DP_PSHA="$DP_DIR/patched.sha256"
    DP_RES="$DP_DIR/result.json"

    if [ "$EN_DPIN" != "1" ]; then
        DPIN_STATUS="disabled"
        DPIN_REASON="disabled"
    elif [ "$STAGE_READY" != "0" ]; then
        DPIN_STATUS="failed"
        DPIN_REASON="tmpfs stage unavailable"
    elif [ ! -f "$DP_FW" ] || [ ! -f "$DP_SM" ] || [ ! -f "$DP_CHI" ] || [ ! -f "$DP_OVR" ]; then
        DPIN_STATUS="skipped"
        DPIN_REASON="one or more stock DP-In vendor files missing"
    elif [ ! -x "$PATCHER" ]; then
        DPIN_STATUS="failed"
        DPIN_REASON="aurahacks-patcher missing"
    else
        DP_HAS_CHI_OVR=0
        DP_HAS_XR_EXT=0
        [ -f "$DP_CHI_OVR" ] && DP_HAS_CHI_OVR=1
        [ -f "$DP_XR_EXT" ] && DP_HAS_XR_EXT=1

        set -- "$DP_FW" "$DP_SM" "$DP_CHI" "$DP_OVR"
        [ "$DP_HAS_CHI_OVR" = "1" ] && set -- "$@" "$DP_CHI_OVR"
        [ "$DP_HAS_XR_EXT" = "1" ] && set -- "$@" "$DP_XR_EXT"
        DPIN_STOCK_SHA="$(sha256sum "$@" 2>/dev/null | sha256sum | awk '{print $1}')"
        DP_WANT="${DPIN_STOCK_SHA}:${PATCHER_SHA}:v2"
        DP_HAVE="$(cat "$DP_STAMP" 2>/dev/null || true)"
        DP_CACHE_OK=0
        if [ "$DP_HAVE" = "$DP_WANT" ] \
           && [ -f "$DP_DIR/lt7911_fw.bin" ] \
           && [ -f "$DP_DIR/com.qti.sensormodule.longxunlt7911uxc.bin" ] \
           && [ -f "$DP_DIR/com.qti.chiusecaseselector.so" ] \
           && [ -f "$DP_DIR/camxoverridesettings.txt" ] \
           && [ -f "$DP_PSHA" ]; then
            if [ "$DP_HAS_XR_EXT" != "1" ] || [ -f "$DP_DIR/com.android.extensions.xr.jar" ]; then
                DP_CACHE_OK=1
            fi
        fi
        if [ "$DP_CACHE_OK" = "1" ]; then
            DPIN_STATUS="cached"
            DPIN_PATCHED_SHA="$(cat "$DP_PSHA" 2>/dev/null || true)"
            echo "[dpin] Cache hit ($DPIN_PATCHED_SHA)"
        else
            echo "[dpin] Cache miss; running on-device DP-In Preset C patcher..."
            rm -f "$DP_DIR/lt7911_fw.bin" \
                  "$DP_DIR/com.qti.sensormodule.longxunlt7911uxc.bin" \
                  "$DP_DIR/com.qti.chiusecaseselector.so" \
                  "$DP_DIR/camxoverridesettings.txt" \
                  "$DP_DIR/com.qti.chi.override.so" \
                  "$DP_DIR/com.android.extensions.xr.jar" \
                  "$DP_STAMP" "$DP_PSHA" "$DP_RES"
            set -- "$PATCHER" dpin --preset C \
                --in-fw "$DP_FW" --in-sm "$DP_SM" --in-chi "$DP_CHI" --in-ovr "$DP_OVR" \
                --out-dir "$DP_DIR" --json-out "$DP_RES"
            [ "$DP_HAS_CHI_OVR" = "1" ] && set -- "$@" --in-chi-override "$DP_CHI_OVR"
            [ "$DP_HAS_XR_EXT" = "1" ] && set -- "$@" --in-xr-ext "$DP_XR_EXT"
            if "$@"; then
                if [ -f "$DP_DIR/lt7911_fw.bin" ] \
                   && [ -f "$DP_DIR/com.qti.sensormodule.longxunlt7911uxc.bin" ] \
                   && [ -f "$DP_DIR/com.qti.chiusecaseselector.so" ] \
                   && [ -f "$DP_DIR/camxoverridesettings.txt" ]; then
                    set -- "$DP_DIR/lt7911_fw.bin" \
                        "$DP_DIR/com.qti.sensormodule.longxunlt7911uxc.bin" \
                        "$DP_DIR/com.qti.chiusecaseselector.so" \
                        "$DP_DIR/camxoverridesettings.txt"
                    [ -f "$DP_DIR/com.qti.chi.override.so" ] && set -- "$@" "$DP_DIR/com.qti.chi.override.so"
                    [ -f "$DP_DIR/com.android.extensions.xr.jar" ] && set -- "$@" "$DP_DIR/com.android.extensions.xr.jar"
                    DPIN_PATCHED_SHA="$(sha256sum "$@" 2>/dev/null | sha256sum | awk '{print $1}')"
                    printf '%s' "$DP_WANT" > "$DP_STAMP"
                    printf '%s' "$DPIN_PATCHED_SHA" > "$DP_PSHA"
                    DPIN_STATUS="ok"
                    echo "[dpin] Patched OK ($DPIN_PATCHED_SHA)"
                else
                    DPIN_STATUS="failed"
                    DPIN_REASON="dpin patcher exited 0 with missing outputs"
                fi
            else
                DPIN_STATUS="failed"
                DPIN_REASON="$(json_top_field "$DP_RES" reason)"
                [ -n "$DPIN_REASON" ] || DPIN_REASON="dpin patcher failed (fail-closed)"
                echo "[dpin] FAIL-CLOSED: $DPIN_REASON"
            fi
        fi

        if [ "$DPIN_STATUS" = "ok" ] || [ "$DPIN_STATUS" = "cached" ]; then
            DP_MOUNT_ERR=0
            DP_MOUNT_CNT=4
            cp -f "$DP_DIR/com.qti.sensormodule.longxunlt7911uxc.bin" "$STAGE/com.qti.sensormodule.longxunlt7911uxc.bin"
            chown 0:0 "$STAGE/com.qti.sensormodule.longxunlt7911uxc.bin"
            chmod 0644 "$STAGE/com.qti.sensormodule.longxunlt7911uxc.bin"
            chcon u:object_r:vendor_file:s0 "$STAGE/com.qti.sensormodule.longxunlt7911uxc.bin"
            mount --bind "$STAGE/com.qti.sensormodule.longxunlt7911uxc.bin" "$DP_SM" || DP_MOUNT_ERR=1

            cp -f "$DP_DIR/lt7911_fw.bin" "$STAGE/lt7911_fw.bin"
            chown 0:0 "$STAGE/lt7911_fw.bin"
            chmod 0644 "$STAGE/lt7911_fw.bin"
            chcon u:object_r:vendor_firmware_file:s0 "$STAGE/lt7911_fw.bin"
            mount --bind "$STAGE/lt7911_fw.bin" "$DP_FW" || DP_MOUNT_ERR=1

            cp -f "$DP_DIR/com.qti.chiusecaseselector.so" "$STAGE/com.qti.chiusecaseselector.so"
            chown 0:0 "$STAGE/com.qti.chiusecaseselector.so"
            chmod 0644 "$STAGE/com.qti.chiusecaseselector.so"
            chcon u:object_r:vendor_file:s0 "$STAGE/com.qti.chiusecaseselector.so"
            mount --bind "$STAGE/com.qti.chiusecaseselector.so" "$DP_CHI" || DP_MOUNT_ERR=1

            cp -f "$DP_DIR/camxoverridesettings.txt" "$STAGE/camxoverridesettings.txt"
            chown 0:0 "$STAGE/camxoverridesettings.txt"
            chmod 0644 "$STAGE/camxoverridesettings.txt"
            chcon u:object_r:vendor_configs_file:s0 "$STAGE/camxoverridesettings.txt"
            mount --bind "$STAGE/camxoverridesettings.txt" "$DP_OVR" || DP_MOUNT_ERR=1

            if [ -f "$DP_DIR/com.qti.chi.override.so" ] && [ -f "$DP_CHI_OVR" ]; then
                cp -f "$DP_DIR/com.qti.chi.override.so" "$STAGE/com.qti.chi.override.so"
                chown 0:0 "$STAGE/com.qti.chi.override.so"
                chmod 0644 "$STAGE/com.qti.chi.override.so"
                chcon u:object_r:vendor_file:s0 "$STAGE/com.qti.chi.override.so"
                mount --bind "$STAGE/com.qti.chi.override.so" "$DP_CHI_OVR" || DP_MOUNT_ERR=1
                DP_MOUNT_CNT=$((DP_MOUNT_CNT + 1))
            fi

            if [ -f "$DP_DIR/com.android.extensions.xr.jar" ] && [ -f "$DP_XR_EXT" ]; then
                cp -f "$DP_DIR/com.android.extensions.xr.jar" "$STAGE/com.android.extensions.xr.jar"
                chown 0:0 "$STAGE/com.android.extensions.xr.jar"
                chmod 0644 "$STAGE/com.android.extensions.xr.jar"
                chcon u:object_r:system_file:s0 "$STAGE/com.android.extensions.xr.jar"
                mount --bind "$STAGE/com.android.extensions.xr.jar" "$DP_XR_EXT" || DP_MOUNT_ERR=1
                DP_MOUNT_CNT=$((DP_MOUNT_CNT + 1))
            fi

            if [ "$DP_MOUNT_ERR" != "0" ]; then
                DPIN_STATUS="failed"
                DPIN_REASON="one or more DP-In bind mounts failed"
                echo "[dpin] ERROR: $DPIN_REASON"
            else
                echo "[dpin] Bind-mounted all $DP_MOUNT_CNT Preset C files cleanly"
            fi
        fi
    fi

    # =========================================================================
    # Subsystem C: 60/72/90Hz Refresh Rate Unlock (`aura_refresh_rate`)
    # =========================================================================
    HZ_SF="/system/bin/surfaceflinger"
    HZ_LIB="/system/lib64/libsurfaceflinger.so"
    HZ_POL="/product/etc/xr/runtime_policy_config.json"
    HZ_DIR="$CACHE_DIR/hz"
    HZ_STAMP="$HZ_DIR/stamp"
    HZ_PSHA="$HZ_DIR/patched.sha256"
    HZ_RES="$HZ_DIR/result.json"

    if [ "$EN_HZ" != "1" ]; then
        HZ_STATUS="disabled"
        HZ_REASON="disabled"
    elif [ "$STAGE_READY" != "0" ]; then
        HZ_STATUS="failed"
        HZ_REASON="tmpfs stage unavailable"
    elif [ ! -f "$HZ_SF" ] || [ ! -f "$HZ_LIB" ] || [ ! -f "$HZ_POL" ]; then
        HZ_STATUS="skipped"
        HZ_REASON="one or more stock surfaceflinger/policy files missing"
    elif [ ! -x "$PATCHER" ]; then
        HZ_STATUS="failed"
        HZ_REASON="aurahacks-patcher missing"
    else
        HZ_STOCK_SHA="$(sha256sum "$HZ_SF" "$HZ_LIB" "$HZ_POL" 2>/dev/null | sha256sum | awk '{print $1}')"
        HZ_WANT="${HZ_STOCK_SHA}:${PATCHER_SHA}"
        HZ_HAVE="$(cat "$HZ_STAMP" 2>/dev/null || true)"
        if [ "$HZ_HAVE" = "$HZ_WANT" ] \
           && [ -f "$HZ_DIR/surfaceflinger" ] \
           && [ -f "$HZ_DIR/libsurfaceflinger.so" ] \
           && [ -f "$HZ_DIR/runtime_policy_config.json" ] \
           && [ -f "$HZ_PSHA" ]; then
            HZ_STATUS="cached"
            HZ_PATCHED_SHA="$(cat "$HZ_PSHA" 2>/dev/null || true)"
            echo "[hz] Cache hit ($HZ_PATCHED_SHA)"
        else
            echo "[hz] Cache miss; running on-device 60/90Hz patcher..."
            rm -f "$HZ_DIR/surfaceflinger" \
                  "$HZ_DIR/libsurfaceflinger.so" \
                  "$HZ_DIR/runtime_policy_config.json" \
                  "$HZ_STAMP" "$HZ_PSHA" "$HZ_RES"
            if "$PATCHER" hz \
                --in-sf "$HZ_SF" --in-libsf "$HZ_LIB" --in-policy "$HZ_POL" \
                --out-dir "$HZ_DIR" --json-out "$HZ_RES"; then
                if [ -f "$HZ_DIR/surfaceflinger" ] \
                   && [ -f "$HZ_DIR/libsurfaceflinger.so" ] \
                   && [ -f "$HZ_DIR/runtime_policy_config.json" ]; then
                    HZ_PATCHED_SHA="$(sha256sum \
                        "$HZ_DIR/surfaceflinger" \
                        "$HZ_DIR/libsurfaceflinger.so" \
                        "$HZ_DIR/runtime_policy_config.json" 2>/dev/null | sha256sum | awk '{print $1}')"
                    printf '%s' "$HZ_WANT" > "$HZ_STAMP"
                    printf '%s' "$HZ_PATCHED_SHA" > "$HZ_PSHA"
                    HZ_STATUS="ok"
                    echo "[hz] Patched OK ($HZ_PATCHED_SHA)"
                else
                    HZ_STATUS="failed"
                    HZ_REASON="hz patcher exited 0 with missing outputs"
                fi
            else
                HZ_STATUS="failed"
                HZ_REASON="$(json_top_field "$HZ_RES" reason)"
                [ -n "$HZ_REASON" ] || HZ_REASON="hz signature scan failed (fail-closed)"
                echo "[hz] FAIL-CLOSED: $HZ_REASON"
            fi
        fi

        if [ "$HZ_STATUS" = "ok" ] || [ "$HZ_STATUS" = "cached" ]; then
            HZ_MOUNT_ERR=0
            cp -f "$HZ_DIR/runtime_policy_config.json" "$STAGE/runtime_policy_config.json"
            chown 0:0 "$STAGE/runtime_policy_config.json"
            chmod 0644 "$STAGE/runtime_policy_config.json"
            chcon u:object_r:system_file:s0 "$STAGE/runtime_policy_config.json"
            mount --bind "$STAGE/runtime_policy_config.json" "$HZ_POL" || HZ_MOUNT_ERR=1

            cp -f "$HZ_DIR/libsurfaceflinger.so" "$STAGE/libsurfaceflinger.so"
            chown 0:0 "$STAGE/libsurfaceflinger.so"
            chmod 0644 "$STAGE/libsurfaceflinger.so"
            chcon u:object_r:system_lib_file:s0 "$STAGE/libsurfaceflinger.so"
            mount --bind "$STAGE/libsurfaceflinger.so" "$HZ_LIB" || HZ_MOUNT_ERR=1

            cp -f "$HZ_DIR/surfaceflinger" "$STAGE/surfaceflinger"
            chown 0:2000 "$STAGE/surfaceflinger"
            chmod 0755 "$STAGE/surfaceflinger"
            chcon u:object_r:surfaceflinger_exec:s0 "$STAGE/surfaceflinger"
            mount --bind "$STAGE/surfaceflinger" "$HZ_SF" || HZ_MOUNT_ERR=1

            if [ "$HZ_MOUNT_ERR" != "0" ]; then
                HZ_STATUS="failed"
                HZ_REASON="one or more 60/90Hz bind mounts failed"
                echo "[hz] ERROR: $HZ_REASON"
            else
                echo "[hz] Staged & bind-mounted surfaceflinger, libsurfaceflinger.so, and policy cleanly"
            fi
        fi
    fi

    # Lock staging tmpfs read-only while preserving suid,exec for SELinux domain transitions
    if [ "$STAGE_READY" = "0" ]; then
        mount -o remount,ro,suid,exec "$STAGE" 2>/dev/null || true
    fi

    # 6. Write /data/adb/aurahacks/patch_status.json atomically (4 decoupled modules + summary sf)
    E_FP="$(json_esc "$FP")"
    E_SF_R="$(json_esc "$SF_REASON")"
    E_CV_R="$(json_esc "$CURVED_REASON")"
    E_IN_R="$(json_esc "$INPUT_REASON")"
    E_DP_R="$(json_esc "$DPIN_REASON")"
    E_HZ_R="$(json_esc "$HZ_REASON")"

    TMP_STATUS="${STATUS_JSON}.tmp.$$"
    printf '{"build_fp":"%s","sf":{"status":"%s","reason":"%s","stock_sha":"%s","patched_sha":"%s","build_fp":"%s"},"curved":{"status":"%s","reason":"%s","stock_sha":"%s","patched_sha":"%s","build_fp":"%s"},"input":{"status":"%s","reason":"%s","stock_sha":"%s","patched_sha":"%s","build_fp":"%s"},"dpin":{"status":"%s","reason":"%s","stock_sha":"%s","patched_sha":"%s","build_fp":"%s"},"hz":{"status":"%s","reason":"%s","stock_sha":"%s","patched_sha":"%s","build_fp":"%s"}}\n' \
        "$E_FP" \
        "$SF_STATUS" "$E_SF_R" "$SF_STOCK_SHA" "$SF_PATCHED_SHA" "$E_FP" \
        "$CURVED_STATUS" "$E_CV_R" "$CURVED_STOCK_SHA" "$CURVED_PATCHED_SHA" "$E_FP" \
        "$INPUT_STATUS" "$E_IN_R" "$INPUT_STOCK_SHA" "$INPUT_PATCHED_SHA" "$E_FP" \
        "$DPIN_STATUS" "$E_DP_R" "$DPIN_STOCK_SHA" "$DPIN_PATCHED_SHA" "$E_FP" \
        "$HZ_STATUS" "$E_HZ_R" "$HZ_STOCK_SHA" "$HZ_PATCHED_SHA" "$E_FP" \
        > "$TMP_STATUS"
    chmod 0644 "$TMP_STATUS"
    mv -f "$TMP_STATUS" "$STATUS_JSON"
    echo "Wrote $STATUS_JSON"

    # 7. Prune stale cache directories from previous OS fingerprints to save disk space
    if [ -n "$FP_KEY" ] && [ -d "$CACHE_ROOT" ]; then
        for old_dir in "$CACHE_ROOT"/*; do
            [ -d "$old_dir" ] || continue
            base_name="${old_dir##*/}"
            if [ "$base_name" != "$FP_KEY" ]; then
                echo "Pruning stale OTA cache dir: $old_dir"
                rm -rf "$old_dir"
            fi
        done
    fi

    echo "=== AuraHacks v4.0 post-fs-data done (sf=$SF_STATUS curved=$CURVED_STATUS input=$INPUT_STATUS dpin=$DPIN_STATUS hz=$HZ_STATUS) ==="
} > "$LOG" 2>&1
