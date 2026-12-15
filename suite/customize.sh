#!/system/bin/sh
# KernelSU install-time setup for AuraHacks-Suite v4.0 (Zero-Blob Self-Healing)
SKIPUNZIP=0

DATA_DIR="/data/adb/aurahacks"
MOD_LIVE="/data/adb/modules/aurahacks_suite"

ui_print "********************************************************"
ui_print "  AuraHacks-Suite v4.0 (Zero-Blob Self-Healing XR Suite)"
ui_print "  4 Decoupled Modules + PIC SpaceFlinger + OTA Guardian"
ui_print "********************************************************"

mkdir -p "$DATA_DIR/cache" "$DATA_DIR/backups"

# 1. Install shared core binaries & PIC hooks blob into /data/adb/aurahacks
ui_print "- Installing aurahacks-patcher, sf_hooks_pic.bin, and aura_inputd..."
[ -f "$MODPATH/files/aurahacks-patcher" ] || abort "! Missing files/aurahacks-patcher in module zip"
[ -f "$MODPATH/files/sf_hooks_pic.bin" ]  || abort "! Missing files/sf_hooks_pic.bin in module zip"
[ -f "$MODPATH/files/aura_inputd" ]       || abort "! Missing files/aura_inputd in module zip"

cp -f "$MODPATH/files/aurahacks-patcher" "$DATA_DIR/aurahacks-patcher.new"
chmod 0755 "$DATA_DIR/aurahacks-patcher.new"
mv -f "$DATA_DIR/aurahacks-patcher.new" "$DATA_DIR/aurahacks-patcher"

cp -f "$MODPATH/files/sf_hooks_pic.bin" "$DATA_DIR/sf_hooks_pic.bin.new"
chmod 0644 "$DATA_DIR/sf_hooks_pic.bin.new"
mv -f "$DATA_DIR/sf_hooks_pic.bin.new" "$DATA_DIR/sf_hooks_pic.bin"

cp -f "$MODPATH/files/aura_inputd" "$DATA_DIR/aura_inputd.new"
chmod 0755 "$DATA_DIR/aura_inputd.new"
mv -f "$DATA_DIR/aura_inputd.new" "$DATA_DIR/aura_inputd"

cp -f "$MODPATH/post-fs-data.sh" "$DATA_DIR/core-post-fs-data.sh.new"
chmod 0755 "$DATA_DIR/core-post-fs-data.sh.new"
mv -f "$DATA_DIR/core-post-fs-data.sh.new" "$DATA_DIR/core-post-fs-data.sh"

if [ -f "$MODPATH/files/AuraHacks.apk" ]; then
    cp -f "$MODPATH/files/AuraHacks.apk" "$DATA_DIR/AuraHacks.apk"
    chmod 0644 "$DATA_DIR/AuraHacks.apk"
fi
if [ -f "$MODPATH/files/apk_version_code" ]; then
    cp -f "$MODPATH/files/apk_version_code" "$DATA_DIR/apk_version_code"
    chmod 0644 "$DATA_DIR/apk_version_code"
fi

# Seed default configs if missing (never clobber user toggles)
[ -f "$DATA_DIR/bypass.conf" ] || printf '1 80\n' > "$DATA_DIR/bypass.conf"
if [ ! -f "$DATA_DIR/modules.conf" ]; then
    cat > "$DATA_DIR/modules.conf" <<'EOF_MODCONF'
enable_hz=1
enable_dpin=1
enable_curved=1
enable_input=1
EOF_MODCONF
    chmod 0644 "$DATA_DIR/modules.conf"
fi

# 2. Permissions & KernelSU PATH symlinks for CLI wrappers
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/service.sh"      0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/uninstall.sh"    0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/files/aurahacks-patcher" 0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/files/aura_inputd"       0 0 0755 u:object_r:system_file:s0

for bin_name in xr-panel xr-hz xr-dpin-watch dpin-edid; do
    if [ -f "$MODPATH/system/bin/$bin_name" ]; then
        set_perm "$MODPATH/system/bin/$bin_name" 0 2000 0755 u:object_r:system_file:s0
        if [ -d /data/adb/ksu/bin ]; then
            ln -sf "$MOD_LIVE/system/bin/$bin_name" "/data/adb/ksu/bin/$bin_name"
        fi
    fi
done
if [ -d /data/adb/ksu/bin ]; then
    ln -sf "$DATA_DIR/aurahacks-patcher" /data/adb/ksu/bin/aurahacks-patcher
fi

# 3. Cleanly disable legacy & redundant standalone modules to avoid duplicate UI entries / mounts
for legacy in xreal_spaceflinger_mods xreal_dpin_ultrawide xreal_60_90_unlock aura_refresh_rate aura_dpin_ultrawide aura_curved_panels aura_spatial_mouse; do
    if [ -d "/data/adb/modules_update/$legacy" ]; then
        rm -rf "/data/adb/modules_update/$legacy"
        ui_print "- Cleared staged legacy module update: $legacy"
    fi
    if [ -d "/data/adb/modules/$legacy" ] && [ ! -f "/data/adb/modules/$legacy/disable" ]; then
        touch "/data/adb/modules/$legacy/disable"
        ui_print "- Disabled legacy standalone module: $legacy"
    fi
done
if [ -f /data/adb/service.d/99_aurahacks.sh ]; then
    mv -f /data/adb/service.d/99_aurahacks.sh "$DATA_DIR/99_aurahacks.sh.legacy"
    ui_print "- Migrated legacy /data/adb/service.d/99_aurahacks.sh into AuraHacks-Suite"
fi

# 4. Read active module toggles from modules.conf
EN_HZ=1; EN_DPIN=1; EN_CURVED=1; EN_INPUT=1
if [ -f "$DATA_DIR/modules.conf" ]; then
    while IFS='=' read -r mk mv; do
        case "$mk" in
            enable_hz)     [ "$mv" = "0" ] && EN_HZ=0 ;;
            enable_dpin)   [ "$mv" = "0" ] && EN_DPIN=0 ;;
            enable_curved) [ "$mv" = "0" ] && EN_CURVED=0 ;;
            enable_input)  [ "$mv" = "0" ] && EN_INPUT=0 ;;
        esac
    done < "$DATA_DIR/modules.conf"
fi
[ -f "$DATA_DIR/disable_hz" ]     && EN_HZ=0
[ -f "$DATA_DIR/disable_dpin" ]   && EN_DPIN=0
[ -f "$DATA_DIR/disable_sf" ]     && { EN_CURVED=0; EN_INPUT=0; }
[ -f "$DATA_DIR/disable_curved" ] && EN_CURVED=0
[ -f "$DATA_DIR/disable_input" ]  && EN_INPUT=0

SF_ENABLE=""
if [ "$EN_CURVED" = "1" ] && [ "$EN_INPUT" = "1" ]; then
    SF_ENABLE="curved,input"
elif [ "$EN_CURVED" = "1" ]; then
    SF_ENABLE="curved"
elif [ "$EN_INPUT" = "1" ]; then
    SF_ENABLE="input"
fi

# 5. Pre-patch current OS into fingerprint cache when stock targets are unmounted
FP="$(getprop ro.build.fingerprint 2>/dev/null || true)"
[ -n "$FP" ] || FP="unknown"
FP_KEY="$(printf '%s' "$FP" | sha256sum | cut -c1-16)"
CACHE_DIR="$DATA_DIR/cache/$FP_KEY"
mkdir -p "$CACHE_DIR/sf" "$CACHE_DIR/dpin" "$CACHE_DIR/hz"

PATCHER="$DATA_DIR/aurahacks-patcher"
HOOKS_BIN="$DATA_DIR/sf_hooks_pic.bin"
PATCHER_SHA="$(sha256sum "$PATCHER" 2>/dev/null | awk '{print $1}')"
HOOKS_SHA="$(sha256sum "$HOOKS_BIN" 2>/dev/null | awk '{print $1}')"

is_mounted() {
    grep -q " $1 " /proc/mounts 2>/dev/null
}

ui_print "- Pre-patching current OS ($FP_KEY)..."

# SpaceFlinger pre-patch (curved / input)
SF_SYS="/system_ext/lib64/libspaceflinger_jni_vulkan.so"
if [ -z "$SF_ENABLE" ]; then
    ui_print "  * SpaceFlinger (curved/input): disabled in modules.conf"
elif is_mounted "$SF_SYS"; then
    ui_print "  * SpaceFlinger ($SF_ENABLE) currently bind-mounted; will self-patch cleanly on reboot"
elif [ -f "$SF_SYS" ]; then
    SF_SSHA="$(sha256sum "$SF_SYS" 2>/dev/null | awk '{print $1}')"
    if "$PATCHER" sf --in "$SF_SYS" --hooks "$HOOKS_BIN" --enable "$SF_ENABLE" \
        --out "$CACHE_DIR/sf/libspaceflinger_jni_vulkan.so" \
        --json-out "$CACHE_DIR/sf/result.json" >/dev/null 2>&1; then
        printf '%s:%s:%s:%s' "$SF_SSHA" "$HOOKS_SHA" "$PATCHER_SHA" "$SF_ENABLE" > "$CACHE_DIR/sf/stamp"
        sha256sum "$CACHE_DIR/sf/libspaceflinger_jni_vulkan.so" | awk '{print $1}' > "$CACHE_DIR/sf/patched.sha256"
        ui_print "  * SpaceFlinger v4 ($SF_ENABLE): OK (cached)"
    else
        rm -f "$CACHE_DIR/sf/libspaceflinger_jni_vulkan.so"
        ui_print "  * SpaceFlinger v4 ($SF_ENABLE): SKIPPED (fail-closed; stock stays safe)"
    fi
fi

# DP-In Preset C pre-patch
DP_FW="/vendor/firmware/lt7911_fw.bin"
DP_SM="/vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin"
DP_CHI="/vendor/lib64/com.qti.chiusecaseselector.so"
DP_OVR="/vendor/etc/camera/camxoverridesettings.txt"
if [ "$EN_DPIN" != "1" ]; then
    ui_print "  * DP-In Preset C: disabled in modules.conf"
elif is_mounted "$DP_FW" || is_mounted "$DP_SM" || is_mounted "$DP_CHI" || is_mounted "$DP_OVR"; then
    ui_print "  * DP-In Preset C currently bind-mounted; will self-patch cleanly on reboot"
elif [ -f "$DP_FW" ] && [ -f "$DP_SM" ] && [ -f "$DP_CHI" ] && [ -f "$DP_OVR" ]; then
    DP_SSHA="$(sha256sum "$DP_FW" "$DP_SM" "$DP_CHI" "$DP_OVR" 2>/dev/null | sha256sum | awk '{print $1}')"
    if "$PATCHER" dpin --preset C \
        --in-fw "$DP_FW" --in-sm "$DP_SM" --in-chi "$DP_CHI" --in-ovr "$DP_OVR" \
        --out-dir "$CACHE_DIR/dpin" --json-out "$CACHE_DIR/dpin/result.json" >/dev/null 2>&1; then
        printf '%s:%s' "$DP_SSHA" "$PATCHER_SHA" > "$CACHE_DIR/dpin/stamp"
        sha256sum \
            "$CACHE_DIR/dpin/lt7911_fw.bin" \
            "$CACHE_DIR/dpin/com.qti.sensormodule.longxunlt7911uxc.bin" \
            "$CACHE_DIR/dpin/com.qti.chiusecaseselector.so" \
            "$CACHE_DIR/dpin/camxoverridesettings.txt" | sha256sum | awk '{print $1}' > "$CACHE_DIR/dpin/patched.sha256"
        ui_print "  * DP-In Ultrawide/4K Preset C: OK (cached)"
    else
        ui_print "  * DP-In Ultrawide/4K Preset C: SKIPPED (fail-closed)"
    fi
fi

# 60/72/90Hz unlock pre-patch
HZ_SF="/system/bin/surfaceflinger"
HZ_LIB="/system/lib64/libsurfaceflinger.so"
HZ_POL="/product/etc/xr/runtime_policy_config.json"
if [ "$EN_HZ" != "1" ]; then
    ui_print "  * 60/72/90Hz Unlock: disabled in modules.conf"
elif is_mounted "$HZ_SF" || is_mounted "$HZ_LIB" || is_mounted "$HZ_POL"; then
    ui_print "  * 60/72/90Hz unlock currently bind-mounted; will self-patch cleanly on reboot"
elif [ -f "$HZ_SF" ] && [ -f "$HZ_LIB" ] && [ -f "$HZ_POL" ]; then
    HZ_SSHA="$(sha256sum "$HZ_SF" "$HZ_LIB" "$HZ_POL" 2>/dev/null | sha256sum | awk '{print $1}')"
    if "$PATCHER" hz \
        --in-sf "$HZ_SF" --in-libsf "$HZ_LIB" --in-policy "$HZ_POL" \
        --out-dir "$CACHE_DIR/hz" --json-out "$CACHE_DIR/hz/result.json" >/dev/null 2>&1; then
        printf '%s:%s' "$HZ_SSHA" "$PATCHER_SHA" > "$CACHE_DIR/hz/stamp"
        sha256sum \
            "$CACHE_DIR/hz/surfaceflinger" \
            "$CACHE_DIR/hz/libsurfaceflinger.so" \
            "$CACHE_DIR/hz/runtime_policy_config.json" | sha256sum | awk '{print $1}' > "$CACHE_DIR/hz/patched.sha256"
        ui_print "  * 60/72/90Hz Refresh Unlock: OK (cached)"
    else
        ui_print "  * 60/72/90Hz Refresh Unlock: SKIPPED (fail-closed)"
    fi
fi

ui_print "- AuraHacks-Suite v4.0 installed! Reboot Puck to activate."
