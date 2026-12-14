#!/system/bin/sh
# AuraHacks-Suite v4.0 uninstall cleanup
# Preserves stock boot backups (/data/adb/aurahacks/backups) and user *.conf files,
# and keeps shared core binaries intact if any standalone AuraHacks module remains installed.

OTHER_ACTIVE=0
for peer in aura_refresh_rate aura_dpin_ultrawide aura_curved_panels aura_spatial_mouse; do
    if [ -d "/data/adb/modules/$peer" ] && [ ! -f "/data/adb/modules/$peer/remove" ]; then
        OTHER_ACTIVE=1
        break
    fi
done

if [ "$OTHER_ACTIVE" = "0" ]; then
    pkill -x aura_inputd 2>/dev/null || true
    for bin_name in xr-panel xr-hz xr-dpin-watch dpin-edid aurahacks-patcher; do
        rm -f "/data/adb/ksu/bin/$bin_name"
    done
    rm -rf /data/adb/aurahacks/cache
    rm -f /data/adb/aurahacks/patch_status.json \
          /data/adb/aurahacks/aurahacks-patcher \
          /data/adb/aurahacks/sf_hooks_pic.bin \
          /data/adb/aurahacks/core-post-fs-data.sh \
          /data/adb/aurahacks/aura_inputd \
          /data/adb/aurahacks/AuraHacks.apk \
          /data/adb/aurahacks/apk_version_code
fi
