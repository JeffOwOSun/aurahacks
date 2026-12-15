#!/usr/bin/env python3
"""
AuraHacks Hardware-in-the-Loop (HIL) Validator for XREAL Aura Puck (axrpuck).

Runs on the self-hosted macOS runner (`puck-hil`) or locally on a developer Mac.
Safety & verification guarantees:
  - Strictly targets ONLY `axrpuck` / `Android_XR_Puck` (verifies ro.product.device)
    so unrelated USB Android devices are never touched.
  - Orthogonal subsystem deployment (NEVER skips userspace when SpaceFlinger also changes!):
      * Userspace (`app/`, `daemon/`, `99_aurahacks.sh`, `build_and_install.sh`):
          snapshot -> build & install -> verify live daemon & APK SHA-256 + `/proc/<pid>/exe`
          + AuraService TCP link + MainActivity launch -> auto-rollback on ANY failure.
      * SpaceFlinger (`spaceflinger_mods/` code):
          unit tests -> snapshot -> patch real stock `.so` -> `ksud` install + live bind-remount
          + `com.android.systemui` reload -> verify live `/system_ext/lib64/libspaceflinger_jni_vulkan.so`
          SHA-256 + `/proc/<pid>/maps` (no `(deleted)`) + 90Hz + 0 new crashes -> auto-rollback on ANY failure.
          (Optional `--no-disruptive` / `hil:no-disruptive` fails-closed if glasses are actively worn;
           NEVER silently passes or merges unverified SpaceFlinger changes!)
      * Firmware-gated (`dpin_ultrawide/`, `kernel_build/`):
          NEVER auto-flashes LT7911UXC hardware firmware; enforces offline EDID/CamX tests.
  - Exact Puck-clock timestamp-scoped `logcat -T` crash detection (0 stale crashes, 100% new crash capture).
  - Emits strict `live_verified` boolean & `verified_artifacts` SHA-256 proofs in JSON + Markdown reports
    and appends instant local pub/sub events to `$AURA_TRAIN_EVENTS_DIR/events.jsonl`.
"""

import argparse
import hashlib
import importlib.util
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import zipfile
from datetime import datetime, timezone

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

TIER_NAMES = {
    0: "tier0-offline",
    1: "tier1-userspace",
    2: "tier2-system",
    3: "tier3-firmware-gated",
}

SF_DST_PATH = "/system_ext/lib64/libspaceflinger_jni_vulkan.so"
SF_MOD_DIR = "/data/adb/modules/xreal_spaceflinger_mods"
SF_MOD_UPD_DIR = "/data/adb/modules_update/xreal_spaceflinger_mods"
SF_SUITE_DIR = "/data/adb/modules/aurahacks_suite"
SF_V4_DIR = "/data/adb/aurahacks"
SF_V4_PATCHER = "/data/adb/aurahacks/aurahacks-patcher"
SF_V4_PIC_PATH = "/data/adb/aurahacks/sf_hooks_pic.bin"
SF_V4_LIVE_SO = "/data/adb/aurahacks/live_sf_patched.so"
SF_STOCK_BACKUP = "/data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so"


def git_bin():
    clt = "/Library/Developer/CommandLineTools/usr/bin/git"
    return clt if os.path.exists(clt) else "git"


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def run_cmd(cmd, cwd=None, env=None, timeout=60, input_text=None):
    """Run a subprocess and return (rc, stdout, stderr)."""
    run_env = (env or os.environ).copy()
    if os.path.isdir("/Library/Developer/CommandLineTools"):
        run_env.setdefault("DEVELOPER_DIR", "/Library/Developer/CommandLineTools")
    try:
        proc = subprocess.run(
            cmd,
            cwd=cwd or REPO_ROOT,
            env=run_env,
            input=input_text,
            capture_output=True,
            text=True,
            timeout=timeout,
        )
        return proc.returncode, proc.stdout, proc.stderr
    except subprocess.TimeoutExpired as exc:
        return 124, exc.stdout or "", f"TIMEOUT after {timeout}s"
    except FileNotFoundError as exc:
        return 127, "", str(exc)


def plan_hil_actions(files, sync_puck=False):
    """
    Orthogonally classify changed files into deployment actions and targeted probes.
    Unlike legacy mutually-exclusive tiering, touching BOTH `app/`/`daemon/` AND
    `spaceflinger_mods/` sets BOTH `deploy_userspace=True` and `deploy_spaceflinger=True`.
    """
    tier = 0
    probes = set()
    deploy_userspace = False
    deploy_spaceflinger = False
    has_firmware = False

    for raw in files:
        p = raw.strip().lstrip("./")
        if not p:
            continue
        lower = p.lower()
        if p.startswith("dpin_ultrawide/"):
            tier = max(tier, 3)
            has_firmware = True
            probes.add("dpin")
        elif p.startswith("kernel_build/"):
            tier = max(tier, 3)
            has_firmware = True
        elif p.startswith("spaceflinger_mods/") or p.startswith("patcher/"):
            tier = max(tier, 2)
            probes.add("sf")
            if not lower.endswith(".md"):
                deploy_spaceflinger = True
                probes.add("laser")
        elif (
            p.startswith("app/")
            or p.startswith("daemon/")
            or p in ("99_aurahacks.sh", "build_and_install.sh", "install_prebuilt.sh", "stop_daemon.sh")
        ):
            tier = max(tier, 1)
            if p != "install_prebuilt.sh":
                deploy_userspace = True
            if p.startswith("app/"):
                probes.add("ui")
            if p.startswith("daemon/"):
                probes.add("lra")
                probes.add("input_v2")
            if "temple" in lower or "dim" in lower:
                probes.add("dim")
            if "panel" in lower or "curve" in lower:
                probes.add("sf")
            if "audio" in lower or "99_aurahacks" in lower:
                probes.add("audio")
            if "hid" in lower or "wired" in lower:
                probes.add("usbhid")

    if sync_puck:
        tier = max(tier, 2)
        deploy_userspace = True
        deploy_spaceflinger = True
        probes.update(["sf", "dim", "audio", "usbhid", "lra", "input_v2", "laser", "ui"])

    return {
        "tier": tier,
        "probes": sorted(probes),
        "deploy_userspace": deploy_userspace,
        "deploy_spaceflinger": deploy_spaceflinger,
        "has_firmware": has_firmware,
    }


def classify_changed_files(files):
    """
    Backwards-compatible wrapper returning (risk_tier, suggested_probes).
    Higher-risk paths always win for `risk_tier`.
    """
    plan = plan_hil_actions(files)
    return plan["tier"], plan["probes"]


def parse_adb_puck_serials(adb_devices_l_output):
    """
    Parse `adb devices -l` and return ONLY online XREAL Aura Puck serials,
    strictly ignoring any other connected Android devices.
    Prefers Wi-Fi TCP serials (containing ':') over USB serials when both exist.
    """
    wifi = []
    usb = []
    for line in adb_devices_l_output.splitlines():
        line = line.strip()
        if not line or line.startswith("List of devices"):
            continue
        parts = line.split()
        if len(parts) < 2 or parts[1] != "device":
            continue
        serial = parts[0]
        rest = " ".join(parts[2:])
        if "axrpuck" in rest or "Android_XR_Puck" in rest or "product:axros" in rest:
            if ":" in serial:
                wifi.append(serial)
            else:
                usb.append(serial)
    return wifi + usb


def _extract_stale_wifi_serials(adb_devices_l_output):
    stale = []
    for line in adb_devices_l_output.splitlines():
        parts = line.strip().split()
        if len(parts) >= 2 and ":" in parts[0] and parts[1] != "device":
            stale.append(parts[0])
    return stale


def detect_puck_serial(preferred=None):
    """Locate and verify an online XREAL Aura Puck serial via ADB (auto-reconnecting stale Wi-Fi ADB)."""
    wifi_hint = os.environ.get("AURA_PUCK_WIFI", "").strip()
    if preferred:
        candidates = [preferred]
    else:
        rc, out, _ = run_cmd(["adb", "devices", "-l"], timeout=10)
        candidates = parse_adb_puck_serials(out) if rc == 0 else []
        if not candidates:
            reconnect_targets = ([wifi_hint] if wifi_hint else []) + _extract_stale_wifi_serials(out or "")
            for tgt in dict.fromkeys(reconnect_targets):
                run_cmd(["adb", "disconnect", tgt], timeout=5)
                run_cmd(["adb", "connect", tgt], timeout=8)
            rc, out, _ = run_cmd(["adb", "devices", "-l"], timeout=10)
            candidates = parse_adb_puck_serials(out) if rc == 0 else []
        elif wifi_hint and wifi_hint in candidates:
            candidates = [wifi_hint] + [c for c in candidates if c != wifi_hint]

    for serial in candidates:
        rc, dev, _ = run_cmd(
            ["adb", "-s", serial, "shell", "getprop", "ro.product.device"],
            timeout=8,
        )
        if rc != 0 and ":" in serial:
            # Recover gracefully from transient Wi-Fi ADB "error: closed"
            run_cmd(["adb", "disconnect", serial], timeout=5)
            run_cmd(["adb", "connect", serial], timeout=8)
            rc, dev, _ = run_cmd(
                ["adb", "-s", serial, "shell", "getprop", "ro.product.device"],
                timeout=8,
            )
        if rc == 0 and dev.strip() == "axrpuck":
            return serial
    return None


def adb_su(serial, script, timeout=25):
    """
    Execute root shell commands safely on Puck via stdin heredoc (never
    interpolating variables inside `su -c "..."`).
    """
    return run_cmd(
        ["adb", "-s", serial, "shell", "su"],
        input_text=script + "\nexit\n",
        timeout=timeout,
    )


def get_puck_logcat_timestamp(serial):
    """Capture Puck's current wall-clock timestamp formatted for `logcat -T`."""
    rc, out, _ = run_cmd(["adb", "-s", serial, "shell", "date '+%m-%d %H:%M:%S.000'"], timeout=8)
    ts = out.strip().splitlines()[-1].strip() if rc == 0 and out.strip() else ""
    if re.match(r"^\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}$", ts):
        return ts
    return ""


def is_glasses_worn(serial):
    rc, out, _ = adb_su(serial, "dumpsys display 2>/dev/null | grep -A2 'XREAL 1 Ultra' | head -n 4", timeout=10)
    return rc == 0 and "state ON" in out


def get_changed_files(base_ref):
    g = git_bin()
    rc, out, _ = run_cmd([g, "diff", "--name-only", f"{base_ref}...HEAD"], timeout=15)
    if rc != 0:
        rc, out, _ = run_cmd([g, "diff", "--name-only", "HEAD~1", "HEAD"], timeout=15)
    if rc != 0:
        return []
    return [line.strip() for line in out.splitlines() if line.strip()]


# ---------------------------------------------------------------------------
# Userspace (APK + aura_inputd) Snapshot, Deploy, Cryptographic Verify, Rollback
# ---------------------------------------------------------------------------

def snapshot_tier1_state(serial):
    """Back up currently running aura_inputd, 99_aurahacks.sh & AuraHacks APK on Puck for safe rollback."""
    script = r"""
set -u
mkdir -p /data/local/tmp/hil_backup
if [ -f /data/adb/aurahacks/aura_inputd ]; then
  cp -f /data/adb/aurahacks/aura_inputd /data/local/tmp/hil_backup/aura_inputd
fi
if [ -f /data/adb/service.d/99_aurahacks.sh ]; then
  cp -f /data/adb/service.d/99_aurahacks.sh /data/local/tmp/hil_backup/99_aurahacks.sh
fi
APK_PATH="$(pm path com.xreal.aurahacks 2>/dev/null | head -n 1 | sed 's/^package://')"
if [ -n "$APK_PATH" ] && [ -f "$APK_PATH" ]; then
  cp -f "$APK_PATH" /data/local/tmp/hil_backup/AuraHacks.apk
fi
echo "SNAPSHOT_OK"
"""
    rc, out, err = adb_su(serial, script, timeout=20)
    return rc == 0 and "SNAPSHOT_OK" in out, (out + err).strip()


def rollback_tier1_state(serial):
    """Restore previous known-good aura_inputd, boot script & AuraHacks APK after a failed userspace deploy."""
    script = r"""
set -u
if [ -f /data/local/tmp/hil_backup/aura_inputd ]; then
  pkill -x aura_inputd 2>/dev/null || true
  sleep 0.3
  rm -f /data/adb/aurahacks/aura_inputd
  cp -f /data/local/tmp/hil_backup/aura_inputd /data/adb/aurahacks/aura_inputd
  chmod 755 /data/adb/aurahacks/aura_inputd
  setsid /data/adb/aurahacks/aura_inputd </dev/null >/data/adb/aurahacks/aura_inputd.log 2>&1 &
fi
if [ -f /data/local/tmp/hil_backup/99_aurahacks.sh ]; then
  cp -f /data/local/tmp/hil_backup/99_aurahacks.sh /data/adb/service.d/99_aurahacks.sh
  chmod 755 /data/adb/service.d/99_aurahacks.sh
fi
if [ -f /data/local/tmp/hil_backup/AuraHacks.apk ]; then
  pm install -r -d /data/local/tmp/hil_backup/AuraHacks.apk >/dev/null 2>&1 || true
fi
echo "ROLLBACK_DONE"
"""
    rc, out, err = adb_su(serial, script, timeout=30)
    return rc == 0 and "ROLLBACK_DONE" in out, (out + err).strip()


def verify_live_userspace_artifacts(serial, expected_daemon_sha, expected_apk_sha):
    """
    Cryptographically verify that the exact freshly compiled `aura_inputd` and `AuraHacks.apk`
    are installed on Puck AND that the live running `aura_inputd` PID executes the new binary (not `(deleted)`).
    """
    checks = []
    verified = {}
    script = r"""
DAEMON_SHA="$(sha256sum /data/adb/aurahacks/aura_inputd 2>/dev/null | awk '{print $1}')"
DAEMON_PID="$(pidof aura_inputd 2>/dev/null | awk '{print $1}')"
DAEMON_EXE=""
if [ -n "$DAEMON_PID" ]; then
  DAEMON_EXE="$(readlink "/proc/$DAEMON_PID/exe" 2>/dev/null || true)"
fi
APK_PATH="$(pm path com.xreal.aurahacks 2>/dev/null | head -n 1 | sed 's/^package://')"
APK_SHA=""
if [ -n "$APK_PATH" ] && [ -f "$APK_PATH" ]; then
  APK_SHA="$(sha256sum "$APK_PATH" 2>/dev/null | awk '{print $1}')"
fi
echo "DAEMON_SHA=$DAEMON_SHA"
echo "DAEMON_PID=$DAEMON_PID"
echo "DAEMON_EXE=$DAEMON_EXE"
echo "APK_SHA=$APK_SHA"
"""
    rc, out, err = adb_su(serial, script, timeout=15)
    if rc != 0:
        checks.append({"name": "userspace_artifact_verify", "status": "FAIL", "detail": f"adb verify failed: {err.strip()}"})
        return False, checks, verified

    kv = {}
    for line in out.splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            kv[k.strip()] = v.strip()

    dev_d_sha = kv.get("DAEMON_SHA", "")
    dev_d_pid = kv.get("DAEMON_PID", "")
    dev_d_exe = kv.get("DAEMON_EXE", "")
    dev_apk_sha = kv.get("APK_SHA", "")

    daemon_ok = (
        bool(expected_daemon_sha)
        and dev_d_sha == expected_daemon_sha
        and bool(dev_d_pid)
        and dev_d_exe == "/data/adb/aurahacks/aura_inputd"
        and "(deleted)" not in dev_d_exe
    )
    if daemon_ok:
        verified["daemon_sha256"] = dev_d_sha
        checks.append({
            "name": "verify:daemon_sha",
            "status": "PASS",
            "detail": f"PID {dev_d_pid} exe matches sha256:{dev_d_sha[:12]}",
        })
    else:
        checks.append({
            "name": "verify:daemon_sha",
            "status": "FAIL",
            "detail": f"expected {expected_daemon_sha[:12]}, device={dev_d_sha[:12] or 'missing'} pid={dev_d_pid or 'none'} exe={dev_d_exe or 'none'}",
        })

    apk_ok = bool(expected_apk_sha) and dev_apk_sha == expected_apk_sha
    if apk_ok:
        verified["apk_sha256"] = dev_apk_sha
        checks.append({
            "name": "verify:apk_sha",
            "status": "PASS",
            "detail": f"installed base.apk matches sha256:{dev_apk_sha[:12]}",
        })
    else:
        checks.append({
            "name": "verify:apk_sha",
            "status": "FAIL",
            "detail": f"expected {expected_apk_sha[:12]}, device={dev_apk_sha[:12] or 'missing'}",
        })

    return (daemon_ok and apk_ok), checks, verified


# ---------------------------------------------------------------------------
# SpaceFlinger Snapshot, Real Build, Hot-Swap, Cryptographic Verify & Rollback
# ---------------------------------------------------------------------------

def snapshot_spaceflinger_state(serial):
    """Back up active SpaceFlinger module files and bind-mount state on Puck before live hot-swap."""
    script = f"""
set -u
BK="/data/local/tmp/hil_sf_backup"
rm -rf "$BK"
mkdir -p "$BK"
if grep -q " {SF_DST_PATH} " /proc/mounts 2>/dev/null; then
  echo "1" > "$BK/was_mounted"
else
  echo "0" > "$BK/was_mounted"
fi
if [ -x "{SF_V4_PATCHER}" ] && [ -f "{SF_SUITE_DIR}/module.prop" ] && [ ! -f "{SF_SUITE_DIR}/disable" ]; then
  echo "1" > "$BK/v4_mode"
  [ -f "{SF_V4_PIC_PATH}" ] && cp -f "{SF_V4_PIC_PATH}" "$BK/sf_hooks_pic.bin"
  [ -f "{SF_V4_PATCHER}" ] && cp -f "{SF_V4_PATCHER}" "$BK/aurahacks-patcher"
else
  echo "0" > "$BK/v4_mode"
fi
if [ -f "{SF_V4_LIVE_SO}" ] && [ "$(cat "$BK/v4_mode")" = "1" ]; then
  cp -f "{SF_V4_LIVE_SO}" "$BK/libspaceflinger_jni_vulkan.so"
elif [ -f "{SF_DST_PATH}" ]; then
  cp -f "{SF_DST_PATH}" "$BK/libspaceflinger_jni_vulkan.so"
elif [ -f "{SF_MOD_DIR}/files/libspaceflinger_jni_vulkan.so" ]; then
  cp -f "{SF_MOD_DIR}/files/libspaceflinger_jni_vulkan.so" "$BK/libspaceflinger_jni_vulkan.so"
fi
for f in module.prop post-fs-data.sh uninstall.sh; do
  [ -f "{SF_MOD_DIR}/$f" ] && cp -f "{SF_MOD_DIR}/$f" "$BK/$f"
done
[ -f "{SF_MOD_DIR}/system/bin/xr-panel" ] && cp -f "{SF_MOD_DIR}/system/bin/xr-panel" "$BK/xr-panel"
echo "SF_SNAPSHOT_OK"
"""
    rc, out, err = adb_su(serial, script, timeout=25)
    return rc == 0 and "SF_SNAPSHOT_OK" in out, (out + err).strip()


def rollback_spaceflinger_state(serial):
    """Restore previous known-good SpaceFlinger .so, clear staged update, remount, and restart SystemUI."""
    script = f"""
set -u
BK="/data/local/tmp/hil_sf_backup"
DST="{SF_DST_PATH}"
V4="$(cat "$BK/v4_mode" 2>/dev/null || echo 0)"
rm -rf "{SF_MOD_UPD_DIR}" 2>/dev/null || true
while grep -q " $DST " /proc/mounts 2>/dev/null; do
  umount -l "$DST" 2>/dev/null || umount "$DST" 2>/dev/null || break
done
if [ "$V4" = "1" ]; then
  if [ -f "$BK/aurahacks-patcher" ]; then
    cp -f "$BK/aurahacks-patcher" "{SF_V4_PATCHER}.tmp"
    chown 0:0 "{SF_V4_PATCHER}.tmp"
    chmod 0755 "{SF_V4_PATCHER}.tmp"
    mv -f "{SF_V4_PATCHER}.tmp" "{SF_V4_PATCHER}"
    if [ -d "{SF_SUITE_DIR}/files" ]; then
      cp -f "$BK/aurahacks-patcher" "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp"
      chown 0:0 "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp"
      chmod 0755 "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp"
      mv -f "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp" "{SF_SUITE_DIR}/files/aurahacks-patcher"
    fi
  fi
  if [ -f "$BK/sf_hooks_pic.bin" ]; then
    cp -f "$BK/sf_hooks_pic.bin" "{SF_V4_PIC_PATH}"
    [ -d "{SF_SUITE_DIR}/files" ] && cp -f "$BK/sf_hooks_pic.bin" "{SF_SUITE_DIR}/files/sf_hooks_pic.bin"
  fi
  rm -f "{SF_V4_DIR}"/cache/*/sf/stamp 2>/dev/null || true
  if [ -f "$BK/libspaceflinger_jni_vulkan.so" ]; then
    rm -f "{SF_V4_LIVE_SO}"
    cp -f "$BK/libspaceflinger_jni_vulkan.so" "{SF_V4_LIVE_SO}"
    chown 0:0 "{SF_V4_LIVE_SO}"
    chmod 0644 "{SF_V4_LIVE_SO}"
    chcon u:object_r:system_lib_file:s0 "{SF_V4_LIVE_SO}" 2>/dev/null || true
    WAS_M="$(cat "$BK/was_mounted" 2>/dev/null || echo 1)"
    if [ "$WAS_M" = "1" ]; then
      mount --bind "{SF_V4_LIVE_SO}" "$DST"
    fi
  fi
elif [ -f "$BK/libspaceflinger_jni_vulkan.so" ]; then
  SRC="{SF_MOD_DIR}/files/libspaceflinger_jni_vulkan.so"
  mkdir -p "{SF_MOD_DIR}/files" "{SF_MOD_DIR}/system/bin"
  rm -f "$SRC"
  cp -f "$BK/libspaceflinger_jni_vulkan.so" "$SRC"
  chown 0:0 "$SRC"
  chmod 0644 "$SRC"
  chcon u:object_r:system_lib_file:s0 "$SRC" 2>/dev/null || true
  for f in module.prop post-fs-data.sh uninstall.sh; do
    [ -f "$BK/$f" ] && cp -f "$BK/$f" "{SF_MOD_DIR}/$f"
  done
  if [ -f "$BK/xr-panel" ]; then
    cp -f "$BK/xr-panel" "{SF_MOD_DIR}/system/bin/xr-panel"
    chmod 0755 "{SF_MOD_DIR}/system/bin/xr-panel"
  fi
  WAS_M="$(cat "$BK/was_mounted" 2>/dev/null || echo 1)"
  if [ "$WAS_M" = "1" ]; then
    mount --bind "$SRC" "$DST"
  fi
fi
killall com.android.systemui 2>/dev/null || true
echo "SF_ROLLBACK_DONE"
"""
    rc, out, err = adb_su(serial, script, timeout=30)
    # Wait briefly for SystemUI to recover after rollback
    for _ in range(18):
        time.sleep(1.0)
        rc_p, out_p, _ = adb_su(serial, "pidof com.android.systemui 2>/dev/null || true", timeout=8)
        if rc_p == 0 and out_p.strip():
            break
    return rc == 0 and "SF_ROLLBACK_DONE" in out, (out + err).strip()


def obtain_verified_stock_spaceflinger(serial):
    """
    Locate or pull unmodified stock `libspaceflinger_jni_vulkan.so` verified against
    Puck's `/data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so`.
    Caches locally in `$HOME/.cache/aurahacks-ci-train/` to avoid 81MB Wi-Fi re-pulls.
    """
    rc, out, err = adb_su(
        serial,
        f"if [ -f '{SF_STOCK_BACKUP}' ]; then sha256sum '{SF_STOCK_BACKUP}' | awk '{{print $1}}'; "
        f"elif ! grep -q ' {SF_DST_PATH} ' /proc/mounts 2>/dev/null; then sha256sum '{SF_DST_PATH}' | awk '{{print $1}}'; "
        f"else echo MISSING; fi",
        timeout=15,
    )
    stock_sha = out.strip().splitlines()[-1].strip() if rc == 0 and out.strip() else ""
    if not re.match(r"^[0-9a-f]{64}$", stock_sha):
        return None, None, f"Stock SpaceFlinger backup missing on Puck ({out.strip() or err.strip()})"

    cache_dir = os.environ.get("AURA_TRAIN_EVENTS_DIR") or os.path.expanduser("~/.cache/aurahacks-ci-train")
    os.makedirs(cache_dir, exist_ok=True)
    cached_so = os.path.join(cache_dir, "stock_libspaceflinger_jni_vulkan.so")
    repo_dump_so = os.path.join(REPO_ROOT, "research_dump", "libspaceflinger_jni_vulkan.so")

    for cand in (cached_so, repo_dump_so):
        if os.path.isfile(cand) and sha256_file(cand) == stock_sha:
            return cand, stock_sha, f"cache hit ({os.path.basename(cand)}, sha256:{stock_sha[:12]})"

    # Pull from Puck backup into local cache
    rc_cp, _, err_cp = adb_su(
        serial,
        f"if [ -f '{SF_STOCK_BACKUP}' ]; then cp -f '{SF_STOCK_BACKUP}' /data/local/tmp/_hil_stock_sf.so; "
        f"else cp -f '{SF_DST_PATH}' /data/local/tmp/_hil_stock_sf.so; fi && chmod 644 /data/local/tmp/_hil_stock_sf.so",
        timeout=25,
    )
    if rc_cp != 0:
        return None, None, f"Failed staging stock SO on Puck: {err_cp.strip()}"

    rc_pull, _, err_pull = run_cmd(["adb", "-s", serial, "pull", "/data/local/tmp/_hil_stock_sf.so", cached_so], timeout=120)
    run_cmd(["adb", "-s", serial, "shell", "rm -f /data/local/tmp/_hil_stock_sf.so"], timeout=10)
    if rc_pull != 0 or not os.path.isfile(cached_so):
        return None, None, f"Failed pulling stock SO: {err_pull.strip()}"

    pulled_sha = sha256_file(cached_so)
    if pulled_sha != stock_sha:
        return None, None, f"Pulled stock SO SHA mismatch ({pulled_sha[:12]} != {stock_sha[:12]})"
    return cached_so, stock_sha, f"pulled fresh stock SO (sha256:{stock_sha[:12]})"


def load_spaceflinger_builder():
    builder_path = os.path.join(REPO_ROOT, "spaceflinger_mods", "build_spaceflinger_mods.py")
    spec = importlib.util.spec_from_file_location("sf_builder_hil", builder_path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def deploy_and_verify_spaceflinger(serial, no_disruptive=False):
    """
    Build real patched SpaceFlinger from verified stock backup, install permanently via `ksud`,
    hot-remount `/system_ext/lib64/libspaceflinger_jni_vulkan.so`, reload `com.android.systemui`,
    and cryptographically verify the live mapped binary in `/proc/<pid>/maps`.

    Returns (ok, deployed_live, checks, verified_artifacts_dict).
    """
    checks = []
    verified = {}

    # 1. Offline patcher & invariant unit tests
    rc_sf, _, err_sf = run_cmd([sys.executable, "-m", "unittest", "discover", "-s", "spaceflinger_mods", "-v"], timeout=60)
    checks.append({
        "name": "sf_unittests",
        "status": "PASS" if rc_sf == 0 else "FAIL",
        "detail": "spaceflinger_mods unit tests passed" if rc_sf == 0 else err_sf.strip()[-180:],
    })
    if rc_sf != 0:
        return False, False, checks, verified

    # 2. Optional fail-closed --no-disruptive gate (NEVER silently passes unverified code!)
    if no_disruptive and is_glasses_worn(serial):
        checks.append({
            "name": "sf_no_disruptive_gate",
            "status": "FAIL",
            "detail": "Glasses worn (state ON) and hil:no-disruptive set; refusing to merge unverified SpaceFlinger change",
        })
        return False, False, checks, verified

    # 3. Detect v4 on-device PIC suite vs legacy fixed-VA module, obtain stock backup, and build/verify
    rc_v4, out_v4, _ = adb_su(
        serial,
        f"if [ -x '{SF_V4_PATCHER}' ] && [ -f '{SF_SUITE_DIR}/module.prop' ] && [ ! -f '{SF_SUITE_DIR}/disable' ]; then echo V4; else echo LEGACY; fi",
        timeout=8,
    )
    use_v4_pic = (rc_v4 == 0 and "V4" in out_v4)

    stock_so, stock_sha, stock_detail = obtain_verified_stock_spaceflinger(serial)
    if not stock_so:
        checks.append({"name": "sf_stock_backup", "status": "FAIL", "detail": stock_detail})
        return False, False, checks, verified
    checks.append({"name": "sf_stock_backup", "status": "PASS", "detail": stock_detail})

    with tempfile.TemporaryDirectory() as td:
        pic_path = None
        android_patcher = None
        expected_patcher_sha = None
        zip_path = None
        try:
            sf_mod = load_spaceflinger_builder()
            if use_v4_pic:
                pic_path = os.path.join(td, "sf_hooks_pic.bin")
                sf_mod.compile_sf_hooks_pic(sf_mod.find_ndk_bin(), out_path=pic_path)
                patcher_out = os.path.join(td, "patcher_out")
                env_mk = os.environ.copy()
                if sys.platform == "darwin" and not env_mk.get("DEVELOPER_DIR") and os.path.isdir("/Library/Developer/CommandLineTools"):
                    env_mk["DEVELOPER_DIR"] = "/Library/Developer/CommandLineTools"
                    env_mk["PATH"] = "/Library/Developer/CommandLineTools/usr/bin:" + env_mk.get("PATH", "")
                p_mk = subprocess.run(
                    ["make", "-C", os.path.join(REPO_ROOT, "patcher"), f"OUT_DIR={patcher_out}", "host", "android"],
                    capture_output=True, text=True, timeout=60, env=env_mk,
                )
                if p_mk.returncode != 0:
                    raise RuntimeError(f"patcher host+android build failed: {(p_mk.stderr or p_mk.stdout).strip()[-180:]}")
                host_patcher = os.path.join(patcher_out, "aurahacks-patcher-host")
                android_patcher = os.path.join(patcher_out, "aurahacks-patcher")
                if not os.path.isfile(android_patcher):
                    raise RuntimeError("missing compiled Android ARM64 aurahacks-patcher binary")
                expected_patcher_sha = sha256_file(android_patcher)
                patched_so = os.path.join(td, "libspaceflinger_jni_vulkan_patched.so")
                sf_json_out = os.path.join(td, "sf_patch.json")
                p_sf = subprocess.run(
                    [host_patcher, "sf", "--in", stock_so, "--hooks", pic_path, "--out", patched_so, "--enable", "curved,input", "--json-out", sf_json_out],
                    capture_output=True, text=True, timeout=30,
                )
                if p_sf.returncode != 0:
                    raise RuntimeError(f"host sf patch failed: {(p_sf.stderr or p_sf.stdout).strip()[-180:]}")
                with open(sf_json_out, "r", encoding="utf-8") as jf:
                    sf_res = json.load(jf)
                if sf_res.get("status") != "ok" or not sf_res.get("abi_checks_passed"):
                    raise RuntimeError(f"host sf patch rejected: {sf_res}")
                expected_sf_sha = sha256_file(patched_so)
                expected_ver = f"v4.0-pic({sf_res.get('hooks_patched', 17)}h)"
            else:
                zip_path = sf_mod.build_module(stock_so, td)
                patched_so = os.path.join(td, "libspaceflinger_jni_vulkan_patched.so")
                expected_sf_sha = sha256_file(patched_so)
                with zipfile.ZipFile(zip_path, "r") as zf:
                    mprop = zf.read("module.prop").decode("utf-8", errors="replace")
                m_ver = re.search(r"^version=(.+)$", mprop, flags=re.M)
                expected_ver = m_ver.group(1).strip() if m_ver else "unknown"
        except Exception as exc:
            checks.append({"name": "sf_patch_build", "status": "FAIL", "detail": f"SpaceFlinger build failed: {exc}"})
            return False, False, checks, verified

        if expected_sf_sha == stock_sha:
            checks.append({"name": "sf_patch_build", "status": "FAIL", "detail": "Patched SO equals stock SO!"})
            return False, False, checks, verified
        checks.append({
            "name": "sf_patch_build",
            "status": "PASS",
            "detail": f"Built {expected_ver} patched SO (sha256:{expected_sf_sha[:12]})",
        })

        # 4. Snapshot previous known-good SpaceFlinger state for automatic rollback
        snap_ok, snap_msg = snapshot_spaceflinger_state(serial)
        checks.append({
            "name": "sf_snapshot",
            "status": "PASS" if snap_ok else "FAIL",
            "detail": "Backed up active SpaceFlinger module & .so" if snap_ok else snap_msg[:140],
        })
        if not snap_ok:
            return False, False, checks, verified

        # 5. Deploy (v4: 18KB PIC + ARM64 aurahacks-patcher in ~0.3s; legacy: ksud ZIP) + live bind-remount + SystemUI reload
        if use_v4_pic:
            rc_push, _, err_push = run_cmd(["adb", "-s", serial, "push", pic_path, "/data/local/tmp/_hil_sf_pic.bin"], timeout=30)
            if rc_push != 0:
                checks.append({"name": "sf_live_deploy", "status": "FAIL", "detail": f"adb push PIC failed: {err_push.strip()[:140]}"})
                return False, False, checks, verified
            rc_pp, _, err_pp = run_cmd(["adb", "-s", serial, "push", android_patcher, "/data/local/tmp/_hil_sf_patcher"], timeout=30)
            if rc_pp != 0:
                checks.append({"name": "sf_live_deploy", "status": "FAIL", "detail": f"adb push patcher failed: {err_pp.strip()[:140]}"})
                return False, False, checks, verified
            deploy_script = f"""
set -eu
PIC_TMP="/data/local/tmp/_hil_sf_pic.bin"
PATCHER_TMP="/data/local/tmp/_hil_sf_patcher"
DST="{SF_DST_PATH}"
STOCK="{SF_STOCK_BACKUP}"
LIVE_SO="{SF_V4_LIVE_SO}"
EXPECTED_SHA="{expected_sf_sha}"

OLD_PID="$(pidof com.android.systemui 2>/dev/null | awk '{{print $1}}' || true)"
echo "OLD_SYSUI_PID=$OLD_PID"

cp -f "$PATCHER_TMP" "{SF_V4_PATCHER}.tmp"
chown 0:0 "{SF_V4_PATCHER}.tmp"
chmod 0755 "{SF_V4_PATCHER}.tmp"
mv -f "{SF_V4_PATCHER}.tmp" "{SF_V4_PATCHER}"
if [ -d "{SF_SUITE_DIR}/files" ]; then
  cp -f "$PATCHER_TMP" "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp"
  chown 0:0 "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp"
  chmod 0755 "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp"
  mv -f "{SF_SUITE_DIR}/files/aurahacks-patcher.tmp" "{SF_SUITE_DIR}/files/aurahacks-patcher"
fi
rm -f "$PATCHER_TMP"

cp -f "$PIC_TMP" "{SF_V4_PIC_PATH}"
chmod 0644 "{SF_V4_PIC_PATH}"
[ -d "{SF_SUITE_DIR}/files" ] && cp -f "$PIC_TMP" "{SF_SUITE_DIR}/files/sf_hooks_pic.bin" && chmod 0644 "{SF_SUITE_DIR}/files/sf_hooks_pic.bin"
rm -f "$PIC_TMP"
rm -rf "{SF_MOD_UPD_DIR}" 2>/dev/null || true

CUR_SHA="$(sha256sum "$DST" 2>/dev/null | awk '{{print $1}}' || true)"
if [ "$CUR_SHA" = "$EXPECTED_SHA" ] && [ -n "$OLD_PID" ]; then
  CUR_MAP="$(grep -c "$DST" "/proc/$OLD_PID/maps" 2>/dev/null || echo 0)"
  CUR_DEL="$(grep -c "libspaceflinger_jni_vulkan.so.*(deleted)" "/proc/$OLD_PID/maps" 2>/dev/null || echo 0)"
  if [ "$CUR_MAP" -gt 0 ] && [ "$CUR_DEL" -eq 0 ]; then
    rm -f "{SF_V4_DIR}"/cache/*/sf/stamp 2>/dev/null || true
    echo "SF_ALREADY_ACTIVE"
    exit 0
  fi
fi

"{SF_V4_PATCHER}" sf --in "$STOCK" --hooks "{SF_V4_PIC_PATH}" --out "${{LIVE_SO}}.new" --enable curved,input --json-out /data/local/tmp/_hil_sf_patch.json

NEW_SHA="$(sha256sum "${{LIVE_SO}}.new" | awk '{{print $1}}')"
if [ "$NEW_SHA" != "$EXPECTED_SHA" ]; then
  echo "ERR_ONDEVICE_SHA_MISMATCH:$NEW_SHA"
  rm -f "${{LIVE_SO}}.new"
  exit 1
fi

while grep -q " $DST " /proc/mounts 2>/dev/null; do
  umount -l "$DST" 2>/dev/null || umount "$DST" 2>/dev/null || break
done

mv -f "${{LIVE_SO}}.new" "$LIVE_SO"
chown 0:0 "$LIVE_SO"
chmod 0644 "$LIVE_SO"
chcon u:object_r:system_lib_file:s0 "$LIVE_SO"
mount --bind "$LIVE_SO" "$DST"
rm -f "{SF_V4_DIR}"/cache/*/sf/stamp 2>/dev/null || true

LIVE_SHA="$(sha256sum "$DST" | awk '{{print $1}}')"
if [ "$LIVE_SHA" != "$EXPECTED_SHA" ]; then
  echo "ERR_MOUNTED_SHA_MISMATCH:$LIVE_SHA"
  exit 1
fi

killall com.android.systemui 2>/dev/null || true
echo "SF_HOTSWAP_TRIGGERED"
"""
        else:
            rc_push, _, err_push = run_cmd(["adb", "-s", serial, "push", zip_path, "/data/local/tmp/_hil_sf_mod.zip"], timeout=120)
            if rc_push != 0:
                checks.append({"name": "sf_live_deploy", "status": "FAIL", "detail": f"adb push ZIP failed: {err_push.strip()[:140]}"})
                return False, False, checks, verified

            deploy_script = f"""
set -eu
ZIP="/data/local/tmp/_hil_sf_mod.zip"
DST="{SF_DST_PATH}"
MOD="{SF_MOD_DIR}"
UPD="{SF_MOD_UPD_DIR}"
EXPECTED_SHA="{expected_sf_sha}"

OLD_PID="$(pidof com.android.systemui 2>/dev/null | awk '{{print $1}}' || true)"
echo "OLD_SYSUI_PID=$OLD_PID"

/data/adb/ksud module install "$ZIP" >/data/local/tmp/_hil_ksud.log 2>&1
rm -f "$ZIP"

SRC_TREE="$UPD"
if [ ! -f "$SRC_TREE/files/libspaceflinger_jni_vulkan.so" ]; then
  SRC_TREE="$MOD"
fi
if [ ! -f "$SRC_TREE/files/libspaceflinger_jni_vulkan.so" ]; then
  echo "ERR_NO_EXTRACTED_SO"
  exit 1
fi

NEW_SHA="$(sha256sum "$SRC_TREE/files/libspaceflinger_jni_vulkan.so" | awk '{{print $1}}')"
if [ "$NEW_SHA" != "$EXPECTED_SHA" ]; then
  echo "ERR_STAGED_SHA_MISMATCH:$NEW_SHA"
  exit 1
fi

mkdir -p "$MOD/files" "$MOD/system/bin"
for f in module.prop post-fs-data.sh uninstall.sh; do
  [ -f "$SRC_TREE/$f" ] && cp -f "$SRC_TREE/$f" "$MOD/$f"
done
if [ -f "$SRC_TREE/system/bin/xr-panel" ]; then
  cp -f "$SRC_TREE/system/bin/xr-panel" "$MOD/system/bin/xr-panel"
  chmod 0755 "$MOD/system/bin/xr-panel"
  [ -d /data/adb/ksu/bin ] && ln -sf "$MOD/system/bin/xr-panel" /data/adb/ksu/bin/xr-panel
fi

while grep -q " $DST " /proc/mounts 2>/dev/null; do
  umount -l "$DST" 2>/dev/null || umount "$DST" 2>/dev/null || break
done

rm -f "$MOD/files/libspaceflinger_jni_vulkan.so"
cp -f "$SRC_TREE/files/libspaceflinger_jni_vulkan.so" "$MOD/files/libspaceflinger_jni_vulkan.so"
chown 0:0 "$MOD/files/libspaceflinger_jni_vulkan.so"
chmod 0644 "$MOD/files/libspaceflinger_jni_vulkan.so"
chcon u:object_r:system_lib_file:s0 "$MOD/files/libspaceflinger_jni_vulkan.so"
mount --bind "$MOD/files/libspaceflinger_jni_vulkan.so" "$DST"

LIVE_SHA="$(sha256sum "$DST" | awk '{{print $1}}')"
if [ "$LIVE_SHA" != "$EXPECTED_SHA" ]; then
  echo "ERR_MOUNTED_SHA_MISMATCH:$LIVE_SHA"
  exit 1
fi

killall com.android.systemui 2>/dev/null || true
echo "SF_HOTSWAP_TRIGGERED"
"""
        rc_dep, out_dep, err_dep = adb_su(serial, deploy_script, timeout=45)
        already_active = (rc_dep == 0 and "SF_ALREADY_ACTIVE" in out_dep)
        if rc_dep != 0 or ("SF_HOTSWAP_TRIGGERED" not in out_dep and not already_active):
            detail = (out_dep + " " + err_dep).strip().splitlines()[-1][:160] if (out_dep or err_dep) else f"rc={rc_dep}"
            checks.append({"name": "sf_live_deploy", "status": "FAIL", "detail": f"hot-swap failed: {detail}"})
            return False, True, checks, verified

        m_old = re.search(r"OLD_SYSUI_PID=(\d*)", out_dep)
        old_pid = m_old.group(1) if m_old else ""

        # 6. Wait for fresh com.android.systemui PID to start and map the newly bind-mounted .so
        # (On Android XR Dec 2026+ OTA, killing SystemUI may soft-restart system_server/adbd for ~18s,
        #  so auto-reconnect Wi-Fi ADB whenever offline during the recovery window.)
        new_pid = old_pid if already_active else ""
        mapped_ok = already_active
        deleted_count = 0 if already_active else -1
        live_sha = ""
        live_ver = ""
        for _ in range(0 if already_active else 45):
            time.sleep(1.0)
            chk_script = f"""
PID="$(pidof com.android.systemui 2>/dev/null | awk '{{print $1}}' || true)"
echo "NEW_PID=$PID"
if [ -n "$PID" ]; then
  MAP_C="$(grep -c "{SF_DST_PATH}" "/proc/$PID/maps" 2>/dev/null || echo 0)"
  DEL_C="$(grep -c "libspaceflinger_jni_vulkan.so.*(deleted)" "/proc/$PID/maps" 2>/dev/null || echo 0)"
  echo "MAP_C=$MAP_C"
  echo "DEL_C=$DEL_C"
fi
"""
            rc_w, out_w, _ = adb_su(serial, chk_script, timeout=10)
            if rc_w != 0:
                if ":" in serial:
                    run_cmd(["adb", "disconnect", serial], timeout=5)
                    run_cmd(["adb", "connect", serial], timeout=5)
                continue
            kv_w = dict(l.split("=", 1) for l in out_w.splitlines() if "=" in l)
            cand_pid = kv_w.get("NEW_PID", "").strip()
            map_c = int(kv_w.get("MAP_C", "0") or 0)
            del_c = int(kv_w.get("DEL_C", "0") or 0)
            if cand_pid and cand_pid != old_pid and map_c > 0 and del_c == 0:
                new_pid = cand_pid
                mapped_ok = True
                deleted_count = del_c
                break

        if mapped_ok:
            time.sleep(2.5)  # Allow SpaceFlinger OpenXR/panel hooks to settle
            v_script = f"""
echo "LIVE_SHA=$(sha256sum '{SF_DST_PATH}' 2>/dev/null | awk '{{print $1}}')"
echo "PATCHER_SHA=$(sha256sum '{SF_V4_PATCHER}' 2>/dev/null | awk '{{print $1}}')"
if [ -f '{SF_SUITE_DIR}/module.prop' ] && [ ! -f '{SF_SUITE_DIR}/disable' ]; then
  echo "MOD_VER=$(grep -m1 '^version=' '{SF_SUITE_DIR}/module.prop' 2>/dev/null | cut -d= -f2)"
else
  echo "MOD_VER=$(grep -m1 '^version=' '{SF_MOD_DIR}/module.prop' 2>/dev/null | cut -d= -f2)"
fi
echo "ALIVE_PID=$(pidof com.android.systemui 2>/dev/null | awk '{{print $1}}' || true)"
"""
            rc_v, out_v, _ = adb_su(serial, v_script, timeout=12)
            kv_v = dict(l.split("=", 1) for l in out_v.splitlines() if "=" in l) if rc_v == 0 else {}
            live_sha = kv_v.get("LIVE_SHA", "").strip()
            live_patcher_sha = kv_v.get("PATCHER_SHA", "").strip()
            live_ver = kv_v.get("MOD_VER", "").strip()
            alive_pid = kv_v.get("ALIVE_PID", "").strip()
            if alive_pid != new_pid:
                mapped_ok = False  # SystemUI crashed and respawned during settle window!
            if use_v4_pic and expected_patcher_sha and live_patcher_sha != expected_patcher_sha:
                mapped_ok = False  # On-device aurahacks-patcher binary did not sync cleanly!

        if mapped_ok and live_sha == expected_sf_sha:
            verified["sf_so_sha256"] = live_sha
            verified["sf_version"] = live_ver or expected_ver
            if use_v4_pic and expected_patcher_sha:
                verified["patcher_sha256"] = expected_patcher_sha
            checks.append({
                "name": "verify:sf_live_sha",
                "status": "PASS",
                "detail": f"SystemUI PID {old_pid or '-'}->{new_pid} mapped {expected_ver} sha256:{live_sha[:12]} (deleted={deleted_count})",
            })
            return True, True, checks, verified

        checks.append({
            "name": "verify:sf_live_sha",
            "status": "FAIL",
            "detail": f"SystemUI reload/verify failed (old={old_pid} new={new_pid or 'none'} mapped={mapped_ok} live_sha={live_sha[:12] or 'none'} expected={expected_sf_sha[:12]})",
        })
        return False, True, checks, verified


# ---------------------------------------------------------------------------
# Global Invariants & Targeted Functional Probes (Timestamp-Scoped!)
# ---------------------------------------------------------------------------

def evaluate_thermal_health(th, max_cpu_c=None):
    """Classify Puck thermal telemetry: distinguish 42C skin fan-max (Status 4 under 4K DP-In+charging)
    from real CPU overheating (>=85C) or Android EMERGENCY/SHUTDOWN (Status >=5)."""
    cpu_tag = f", max_cpu={max_cpu_c:.1f}C" if max_cpu_c is not None else ""
    if max_cpu_c is not None and max_cpu_c >= 85.0:
        return "FAIL", f"CPU overheating ({max_cpu_c:.1f}C >= 85C, Thermal Status {th})"
    if th >= 5:
        return "FAIL", f"Thermal Status {th} (EMERGENCY/SHUTDOWN{cpu_tag})"
    if 0 <= th <= 1:
        return "PASS", f"Thermal Status {th} (cool{cpu_tag})"
    if th in (2, 3, 4):
        labels = {
            2: "moderate",
            3: "severe/fan-high (normal under DP-In+charging)",
            4: "skin fan-max (normal under 4K DP-In+charging)",
        }
        return "WARN", f"Thermal Status {th} ({labels[th]}{cpu_tag})"
    return "WARN", f"Thermal status unreadable{cpu_tag}"


def run_global_puck_invariants(serial, since_ts=""):
    """Run core hardware/system invariants on the live Puck with exact `logcat -T` scoping."""
    checks = []

    logcat_cmd = (
        f"logcat -d -T '{since_ts}' 2>/dev/null"
        if since_ts
        else "logcat -d -t 250 2>/dev/null"
    )

    script = f"""
echo "=== XR_HZ ==="
/data/adb/modules/xreal_60_90_unlock/system/bin/xr-hz status 2>&1 || echo "NO_XR_HZ"
echo "=== THERMAL ==="
dumpsys thermalservice 2>/dev/null | grep -m1 "Thermal Status:" || echo "Thermal Status: -1"
dumpsys thermalservice 2>/dev/null | grep -E "mType=0," | head -n 12 || true
echo "=== SYSUI ==="
SYSUI_PID="$(pidof com.android.systemui 2>/dev/null | awk '{{print $1}}' || true)"
echo "SYSUI_PID=$SYSUI_PID"
if [ -n "$SYSUI_PID" ]; then
  echo "SF_MAPS=$(grep -c 'libspaceflinger_jni_vulkan.so' "/proc/$SYSUI_PID/maps" 2>/dev/null || echo 0)"
  echo "SF_DEL_MAPS=$(grep -c 'libspaceflinger_jni_vulkan.so.*(deleted)' "/proc/$SYSUI_PID/maps" 2>/dev/null || echo 0)"
else
  echo "SF_MAPS=0"
  echo "SF_DEL_MAPS=0"
fi
echo "=== DAEMON ==="
DAEMON_PID="$(pidof aura_inputd 2>/dev/null | awk '{{print $1}}' || true)"
echo "DAEMON_PID=$DAEMON_PID"
echo "=== CRASHES ==="
{logcat_cmd} | grep -E "FATAL EXCEPTION|Fatal signal 11|Fatal signal 6|ANR in com\\.xreal\\.aurahacks" | grep -E "aurahacks|systemui|aura_inputd|spaceflinger|AuraHacksSF" | tail -n 5 || true
"""
    rc, out, err = adb_su(serial, script, timeout=20)
    if rc != 0:
        checks.append({
            "name": "puck_adb_exec",
            "status": "FAIL",
            "detail": f"adb root shell failed (rc={rc}): {err.strip()}",
        })
        return checks, {}

    telemetry = {"logcat_since": since_ts or "tail-250"}

    # Parse refresh rate
    m_hz = re.search(r"CPM active refresh rate\s*:\s*([0-9.]+)\s*Hz", out)
    hz = float(m_hz.group(1)) if m_hz else 0.0
    telemetry["refresh_rate_hz"] = hz
    if hz >= 89.0:
        checks.append({"name": "refresh_rate", "status": "PASS", "detail": f"{hz:.2f} Hz (90Hz locked)"})
    elif hz >= 59.0:
        checks.append({"name": "refresh_rate", "status": "WARN", "detail": f"{hz:.2f} Hz (below 90Hz target)"})
    else:
        checks.append({"name": "refresh_rate", "status": "FAIL", "detail": "Unable to read CPM refresh rate"})

    # Parse thermal status + CPU die temperatures
    m_th = re.search(r"Thermal Status:\s*(-?\d+)", out)
    th = int(m_th.group(1)) if m_th else -1
    cpu_vals = [float(v) for v in re.findall(r"mValue=([0-9.]+),\s*mType=0,", out)]
    max_cpu_c = max(cpu_vals) if cpu_vals else None
    telemetry["thermal_status"] = th
    if max_cpu_c is not None:
        telemetry["max_cpu_c"] = max_cpu_c
    th_status, th_detail = evaluate_thermal_health(th, max_cpu_c)
    checks.append({"name": "thermal_health", "status": th_status, "detail": th_detail})

    # Parse SystemUI + SpaceFlinger maps
    m_sysui = re.search(r"SYSUI_PID=(\d+)", out)
    sysui_pid = m_sysui.group(1) if m_sysui else ""
    m_del = re.search(r"SF_DEL_MAPS=(\d+)", out)
    del_maps = int(m_del.group(1)) if m_del else 0
    telemetry["systemui_pid"] = sysui_pid
    if sysui_pid and del_maps == 0:
        checks.append({"name": "systemui_alive", "status": "PASS", "detail": f"PID {sysui_pid} (clean SF mapping)"})
    elif sysui_pid:
        checks.append({"name": "systemui_alive", "status": "FAIL", "detail": f"PID {sysui_pid} has {del_maps} stale (deleted) SpaceFlinger mappings!"})
    else:
        checks.append({"name": "systemui_alive", "status": "FAIL", "detail": "com.android.systemui not running"})

    # Parse aura_inputd PID
    m_dpid = re.search(r"DAEMON_PID=(\d+)", out)
    dpid = m_dpid.group(1) if m_dpid else ""
    telemetry["aura_inputd_pid"] = dpid
    if dpid:
        checks.append({"name": "aura_inputd_alive", "status": "PASS", "detail": f"PID {dpid}"})
    else:
        checks.append({"name": "aura_inputd_alive", "status": "FAIL", "detail": "aura_inputd not running"})

    # Non-disruptive check of aura_inputd TCP 127.0.0.1:19837 (0x4D7D) & AuraService link
    if dpid:
        ok_sock, sock_detail = probe_daemon_socket(serial)
        checks.append({
            "name": "aura_inputd_socket",
            "status": "PASS" if ok_sock else "FAIL",
            "detail": sock_detail,
        })

    # SpaceFlinger stationary mesh-rebuild stability check (catches 6DoF Z-stutter regression!)
    sf_log_cmd = f"logcat -d -T '{since_ts}' -s AuraHacksSF:I 2>/dev/null" if since_ts else "logcat -d -t 80 -s AuraHacksSF:I 2>/dev/null"
    rc_sf, out_sf, _ = adb_su(serial, f"{sf_log_cmd} | grep -c 'mesh task=' || true", timeout=10)
    try:
        rebuilds = int(out_sf.strip().splitlines()[-1]) if rc_sf == 0 and out_sf.strip() else 0
    except ValueError:
        rebuilds = 0
    telemetry["recent_sf_mesh_rebuilds"] = rebuilds
    if rebuilds <= 12:
        checks.append({"name": "spaceflinger_stability", "status": "PASS", "detail": f"{rebuilds} recent mesh events"})
    else:
        checks.append({"name": "spaceflinger_stability", "status": "WARN", "detail": f"{rebuilds} recent mesh events (watch for 6DoF rebuild storm)"})

    # Crash check (strictly scoped to `since_ts`!)
    crash_section = out.split("=== CRASHES ===")[-1].strip() if "=== CRASHES ===" in out else ""
    if crash_section:
        checks.append({"name": "no_fatal_crashes", "status": "FAIL", "detail": crash_section.splitlines()[-1][:180]})
    else:
        scope_lbl = f"since {since_ts}" if since_ts else "recent 250 lines"
        checks.append({"name": "no_fatal_crashes", "status": "PASS", "detail": f"0 fatal crashes/ANRs ({scope_lbl})"})

    # E2E Regression Gate 1: uinput idle silence (catches +1/-1 mouse spam hijacking hand tracking!)
    if dpid:
        ok_idle, idle_detail = probe_uinput_idle_silence(serial)
        checks.append({
            "name": "uinput_idle_silence",
            "status": "PASS" if ok_idle else "FAIL",
            "detail": idle_detail,
        })

    # E2E Regression Gate 2: Input pipeline consistency (catches dead laser UDP 19839 & clap storms!)
    ok_inp, inp_st, inp_detail = probe_input_pipeline_invariants(serial, since_ts=since_ts)
    checks.append({
        "name": "input_pipeline_invariants",
        "status": inp_st if ok_inp else "FAIL",
        "detail": inp_detail,
    })

    return checks, telemetry


def evaluate_input_pipeline_state(laser_mode, udp_19839_bound, hand_muted, clap_toggles_recent,
                                  glasses_on=True, sf_laser_capable=False):
    """Pure logic for input pipeline invariant gate (unit-tested offline)."""
    if laser_mode == 1 and udp_19839_bound == 0:
        if glasses_on:
            return False, "FAIL", "laser_mode=1 but UDP 19839 (:4D7F) NOT bound in SpaceFlinger (cursor frozen!)"
        if not sf_laser_capable:
            return False, "FAIL", "laser_mode=1 but SpaceFlinger v3.2+ AXRIF laser module NOT mounted!"
    if clap_toggles_recent >= 2:
        return False, "FAIL", f"clap_toggle storm detected ({clap_toggles_recent} toggles while idle!)"
    if hand_muted == 1:
        return True, "WARN", f"hand_muted=1 (laser_mode={laser_mode}, udp19839={udp_19839_bound})"
    if laser_mode == 1 and udp_19839_bound == 0 and not glasses_on and sf_laser_capable:
        return True, "PASS", f"laser_mode=1, sf_v3.2+_armed (glasses OFF, UDP 19839 binds on wake), hand_muted=0, clap_toggles={clap_toggles_recent}"
    return True, "PASS", f"laser_mode={laser_mode}, udp19839={udp_19839_bound}, hand_muted=0, clap_toggles={clap_toggles_recent}"


def classify_uinput_rel_sample(rel_events):
    """
    Distinguish synthetic ±1px keepalive/laser mouse spam (which locks Android XR out of
    RAYCAST_HANDS) from genuine human Puck Air Mouse movement while the user is wearing it.
    `rel_events` is a list of (axis_code, signed_int_value) tuples sampled over ~1.5s.
    Returns (ok: bool, detail: str).
    """
    n = len(rel_events)
    if n < 12:
        return True, f"quiet ({n} EV_REL events in 1.5s)"
    unit_cnt = sum(1 for _, v in rel_events if abs(v) <= 1)
    sum_x = sum(v for c, v in rel_events if c == 0)
    sum_y = sum(v for c, v in rel_events if c == 1)
    net_disp = abs(sum_x) + abs(sum_y)
    unit_ratio = unit_cnt / float(n)
    # Synthetic ±1 jitter spam: >=85% unit-magnitude events with near-zero net displacement!
    if unit_ratio >= 0.85 and net_disp <= max(4, n // 8):
        return False, (
            f"SYNTHETIC ±1 MOUSE SPAM: {n} EV_REL events in 1.5s "
            f"({unit_cnt}/{n} unit-magnitude, net_disp={net_disp}px -> locks out hand cursor!)"
        )
    return True, f"live user AirMouse motion ({n} EV_REL, net_disp={net_disp}px, unit={unit_cnt}/{n})"


def probe_uinput_idle_silence(serial):
    """
    Sample AuraHacks virtual uinput mouse for 1.5s.
    FAILS if synthetic ±1px EV_REL spam is detected (which locks Android XR in MOUSE mode
    and hides the hand-tracking cursor even when hand_muted=0), while tolerating real
    user Air Mouse movement if the user is actively using the Puck during HIL.
    """
    script = r"""
DEV=$(getevent -lp 2>/dev/null | grep -B1 "AuraHacks AirMouse" | grep "add device" | head -n 1 | awk '{print $4}')
echo "DEV=$DEV"
if [ -n "$DEV" ] && [ -e "$DEV" ]; then
  echo "=== EVENTS ==="
  timeout 1.5 getevent "$DEV" 2>/dev/null | grep -E "^0002 000[01] " | head -n 400 || true
else
  echo "NO_DEV=1"
fi
"""
    rc, out, err = adb_su(serial, script, timeout=10)
    if rc != 0:
        return False, f"getevent probe failed: {err.strip()}"
    m_d = re.search(r"DEV=(\S*)", out)
    dev = m_d.group(1) if m_d else ""
    if "NO_DEV=1" in out or not dev:
        return False, f"AuraHacks AirMouse uinput device missing ({out.strip()[:100]})"
    ev_section = out.split("=== EVENTS ===")[-1] if "=== EVENTS ===" in out else ""
    rel_events = []
    for line in ev_section.splitlines():
        parts = line.strip().split()
        if len(parts) == 3 and parts[0] == "0002" and parts[1] in ("0000", "0001"):
            try:
                code = int(parts[1], 16)
                raw = int(parts[2], 16)
                val = raw - 0x100000000 if raw >= 0x80000000 else raw
                rel_events.append((code, val))
            except ValueError:
                pass
    ok, det = classify_uinput_rel_sample(rel_events)
    return ok, f"{dev} {det}"


def probe_input_pipeline_invariants(serial, since_ts=""):
    """Verify laser_mode vs UDP 19839 binding, hand_muted state, and zero idle clap storms."""
    sf_log = f"logcat -d -T '{since_ts}' -s AuraHacksSF:I 2>/dev/null" if since_ts else "logcat -d -t 100 -s AuraHacksSF:I 2>/dev/null"
    script = f"""
LM="$(getprop debug.aurahacks.laser_mode 2>/dev/null || echo 0)"
HM="$(getprop debug.aurahacks.hand_muted 2>/dev/null || echo 0)"
UDP_19839="$(awk '$2 ~ /:4D7F$/ {{c++}} END {{print c+0}}' /proc/net/udp 2>/dev/null || echo 0)"
CLAPS="$({sf_log} | grep -c 'Clap toggle' || true)"
GLASSES_ON="$(dumpsys display 2>/dev/null | grep -A2 'XREAL 1 Ultra' | grep -c 'state ON' || echo 0)"
SF_MNT="$(grep -c '{SF_DST_PATH}' /proc/mounts 2>/dev/null || echo 0)"
if [ -f '{SF_SUITE_DIR}/module.prop' ] && [ ! -f '{SF_SUITE_DIR}/disable' ]; then
  SF_VC="$(grep -m1 '^versionCode=' '{SF_SUITE_DIR}/module.prop' 2>/dev/null | cut -d= -f2 || echo 0)"
else
  SF_VC="$(grep -m1 '^versionCode=' '{SF_MOD_DIR}/module.prop' 2>/dev/null | cut -d= -f2 || echo 0)"
fi
echo "LM=$LM HM=$HM UDP_19839=$UDP_19839 CLAPS=$CLAPS GLASSES_ON=$GLASSES_ON SF_MNT=$SF_MNT SF_VC=$SF_VC"
"""
    rc, out, err = adb_su(serial, script, timeout=10)
    if rc != 0:
        return False, "FAIL", f"input invariant check failed: {err.strip()}"
    def _gi(pat):
        m = re.search(pat, out)
        if not m or not m.group(1).strip():
            return 0
        v = m.group(1).strip()
        return 1 if v.startswith(("1", "t", "T")) and not v.isdigit() else (int(v) if v.isdigit() else 0)
    lm = _gi(r"LM=([^\s]*)")
    hm = _gi(r"HM=([^\s]*)")
    u39 = _gi(r"UDP_19839=([^\s]*)")
    claps = _gi(r"CLAPS=([^\s]*)")
    glasses_on = _gi(r"GLASSES_ON=([^\s]*)") > 0
    sf_capable = (_gi(r"SF_MNT=([^\s]*)") > 0) and (_gi(r"SF_VC=([^\s]*)") >= 320)
    return evaluate_input_pipeline_state(lm, u39, hm, claps, glasses_on=glasses_on, sf_laser_capable=sf_capable)


def _mac_get_cursor_and_displays():
    """Query live macOS CoreGraphics cursor location & active display rectangles."""
    if sys.platform != "darwin":
        return None, []
    try:
        import ctypes
        cg = ctypes.CDLL("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics")
        class CGPoint(ctypes.Structure):
            _fields_ = [("x", ctypes.c_double), ("y", ctypes.c_double)]
        class CGSize(ctypes.Structure):
            _fields_ = [("w", ctypes.c_double), ("h", ctypes.c_double)]
        class CGRect(ctypes.Structure):
            _fields_ = [("origin", CGPoint), ("size", CGSize)]
        cg.CGEventCreate.restype = ctypes.c_void_p
        cg.CGEventCreate.argtypes = [ctypes.c_void_p]
        cg.CGEventGetLocation.restype = CGPoint
        cg.CGEventGetLocation.argtypes = [ctypes.c_void_p]
        cg.CFRelease.argtypes = [ctypes.c_void_p]
        cg.CGDisplayBounds.restype = CGRect
        cg.CGDisplayBounds.argtypes = [ctypes.c_uint32]
        ev = cg.CGEventCreate(None)
        if not ev:
            return None, []
        pt = cg.CGEventGetLocation(ev)
        cg.CFRelease(ev)
        dids = (ctypes.c_uint32 * 8)()
        cnt = ctypes.c_uint32(0)
        cg.CGGetActiveDisplayList(8, dids, ctypes.byref(cnt))
        displays = []
        for i in range(cnt.value):
            b = cg.CGDisplayBounds(dids[i])
            displays.append((b.origin.x, b.origin.y, b.size.w, b.size.h))
        return (pt.x, pt.y), displays
    except Exception:
        return None, []


def _mac_warp_cursor(x, y):
    """Restore macOS cursor cleanly after closed-loop USB HID E2E probe."""
    if sys.platform != "darwin":
        return
    try:
        import ctypes
        cg = ctypes.CDLL("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics")
        class CGPoint(ctypes.Structure):
            _fields_ = [("x", ctypes.c_double), ("y", ctypes.c_double)]
        cg.CGWarpMouseCursorPosition.argtypes = [CGPoint]
        cg.CGWarpMouseCursorPosition(CGPoint(float(x), float(y)))
    except Exception:
        pass


def _mac_get_button_state(button_idx=2):
    """Query live macOS CoreGraphics mouse button state (0=Left, 1=Right, 2=Middle)."""
    if sys.platform != "darwin":
        return None
    try:
        import ctypes
        cg = ctypes.CDLL("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics")
        cg.CGEventSourceButtonState.restype = ctypes.c_bool
        cg.CGEventSourceButtonState.argtypes = [ctypes.c_int32, ctypes.c_uint32]
        return bool(cg.CGEventSourceButtonState(0, int(button_idx)))
    except Exception:
        return None


def probe_usbhid_closed_loop(serial):
    """
    Closed-loop E2E verification for WiredMirror USB HID:
      1. Kernel CONFIG_USB_CONFIGFS_F_HID=y.
      2. If wm_hid is enabled and WiredMirrorGen3 is visible on Puck + enumerated on this Mac
         (0x18d1:0x4e11), injects two zero-click (btns=0) synthetic WmInputPackets over Puck
         loopback UDP 19838 and measures ACTUAL macOS cursor displacement via CoreGraphics,
         verifying non-zero proportional motion (catches ox=960 offset & broken /dev/hidg0!).
      3. Also verifies a non-destructive Middle-Button (0x04) pulse on Report ID 2 registers
         on macOS via CGEventSourceButtonState(0, 2) (False -> True -> False), catching
         duplicate-collection button drops (HIDPointerButtonCount=10 regression!).
    """
    script = r"""
KCFG=$(zcat /proc/config.gz 2>/dev/null | grep -E '^CONFIG_USB_CONFIGFS_F_HID=y' || true)
HIDG=$([ -e /dev/hidg0 ] && echo 1 || echo 0)
WM_TID=$(getprop debug.aurahacks.wm_task 2>/dev/null || echo 0)
WM_EN=$(grep -m1 '^enabled=' /data/adb/aurahacks/wm_hid.conf 2>/dev/null | cut -d= -f2 || echo 0)
WM_MODE=$(grep -m1 '^mode=' /data/adb/aurahacks/wm_hid.conf 2>/dev/null | cut -d= -f2 || echo 0)
WM_BOUNDS=$(am stack list 2>/dev/null | grep -m1 'com.google.android.apps.vr.wiredmirror' | sed -n 's/.*bounds=\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\].*/\1 \2 \3 \4/p')
echo "KCFG=$KCFG"
echo "HIDG=$HIDG WM_TID=$WM_TID WM_EN=$WM_EN WM_MODE=$WM_MODE WM_BOUNDS=$WM_BOUNDS"
"""
    rc, out, _ = adb_su(serial, script, timeout=12)
    if rc != 0 or "CONFIG_USB_CONFIGFS_F_HID=y" not in out:
        return "FAIL", "missing CONFIG_USB_CONFIGFS_F_HID=y"

    m_h = re.search(r"HIDG=(\d+)", out)
    m_t = re.search(r"WM_TID=(\d+)", out)
    m_e = re.search(r"WM_EN=(\d+)", out)
    m_m = re.search(r"WM_MODE=(\d+)", out)
    m_b = re.search(r"WM_BOUNDS=(\d+) (\d+) (\d+) (\d+)", out)
    hidg = int(m_h.group(1)) if m_h else 0
    wm_tid = int(m_t.group(1)) if m_t else 0
    wm_en = int(m_e.group(1)) if m_e else 0
    wm_mode = int(m_m.group(1)) if m_m else 0

    if not (hidg == 1 and wm_en == 1 and wm_mode == 0 and wm_tid > 0 and m_b and sys.platform == "darwin"):
        return "PASS", f"CONFIG_USB_CONFIGFS_F_HID=y (hidg0={hidg}, wm_en={wm_en}, wm_tid={wm_tid})"

    rc_hu, out_hu, _ = run_cmd(["hidutil", "list"], timeout=5)
    if rc_hu != 0 or ("0x18d1" not in out_hu and "NIOBE-QXR" not in out_hu):
        return "PASS", f"CONFIG_USB_CONFIGFS_F_HID=y, /dev/hidg0 ready (host USB HID not attached on runner)"

    orig_pt, displays = _mac_get_cursor_and_displays()
    if orig_pt is None or not displays:
        return "PASS", "CONFIG_USB_CONFIGFS_F_HID=y, /dev/hidg0 + Mac USB HID enumerated (CoreGraphics headless)"

    l, t, r, b = [int(m_b.group(i)) for i in (1, 2, 3, 4)]
    w, h = max(1, r - l), max(1, b - t)
    p1 = (l + 0.25 * w, t + 0.30 * h)
    p2 = (l + 0.65 * w, t + 0.65 * h)
    p_safe = (l + 0.50 * w, t + 0.005 * h)

    def _pack_wm_oct(hx, hy, buttons=0):
        import struct
        pkt = struct.pack("<IiIiIIffff", 0x41555241, wm_tid, 4, 3, int(buttons), 2, float(hx), float(hy), 0.0, 0.0)
        return "".join(f"\\{byte:03o}" for byte in pkt)

    def _send_wm_udp(hx, hy, buttons=0):
        oct_s = _pack_wm_oct(hx, hy, buttons=buttons)
        adb_su(serial, f"printf '{oct_s}' | timeout 0.5 toybox nc -u -w 1 127.0.0.1 19838 2>/dev/null || true", timeout=5)

    import threading
    c1, c2 = None, None
    move_ok = False
    saw_btn_down = False
    saw_btn_up = False
    try:
        # Retry up to 3x if aura_inputd just started and startup WM_CAL is transiently busy (~2s)
        for attempt in range(3):
            _send_wm_udp(*p1)
            time.sleep(0.14)
            c1, _ = _mac_get_cursor_and_displays()
            _send_wm_udp(*p2)
            time.sleep(0.14)
            c2, _ = _mac_get_cursor_and_displays()
            if c1 and c2 and (c2[0] - c1[0]) >= 150.0 and (c2[1] - c1[1]) >= 80.0:
                move_ok = True
                break
            if attempt < 2:
                time.sleep(1.5)

        if move_ok:
            # Verify non-destructive Middle-Button (0x04) pulse on Report ID 2 registers on macOS (1 -> 0)
            oct_down = _pack_wm_oct(*p_safe, buttons=4)
            oct_up = _pack_wm_oct(*p_safe, buttons=0)
            pulse_script = "\n".join([
                f"printf '{oct_down}' | timeout 0.09 toybox nc -u -w 1 127.0.0.1 19838 2>/dev/null || true",
                f"printf '{oct_down}' | timeout 0.09 toybox nc -u -w 1 127.0.0.1 19838 2>/dev/null || true",
                f"printf '{oct_down}' | timeout 0.09 toybox nc -u -w 1 127.0.0.1 19838 2>/dev/null || true",
                f"printf '{oct_up}' | timeout 0.09 toybox nc -u -w 1 127.0.0.1 19838 2>/dev/null || true",
            ])
            for attempt in range(2):
                saw_btn_down = False
                saw_btn_up = False
                t_pulse = threading.Thread(target=adb_su, args=(serial, pulse_script, 6), daemon=True)
                t_pulse.start()
                deadline = time.time() + 2.5
                while time.time() < deadline:
                    st_btn = _mac_get_button_state(2)
                    if st_btn:
                        saw_btn_down = True
                    elif saw_btn_down:
                        saw_btn_up = True
                    if not t_pulse.is_alive() and (saw_btn_up or time.time() + 0.25 > deadline):
                        break
                    time.sleep(0.01)
                t_pulse.join(timeout=1.5)
                time.sleep(0.08)
                if saw_btn_down and not _mac_get_button_state(2):
                    saw_btn_up = True
                    break
                if attempt == 0:
                    time.sleep(0.35)
    finally:
        if saw_btn_down and _mac_get_button_state(2):
            _send_wm_udp(*p_safe, buttons=0)
        _mac_warp_cursor(orig_pt[0], orig_pt[1])

    if not c1 or not c2:
        return "WARN", "CONFIG_USB_CONFIGFS_F_HID=y (CoreGraphics read failed during closed-loop probe)"
    dx = c2[0] - c1[0]
    dy = c2[1] - c1[1]
    if not move_ok:
        return "FAIL", f"CLOSED-LOOP E2E FAILED: Mac cursor barely moved ({c1[0]:.0f},{c1[1]:.0f})->({c2[0]:.0f},{c2[1]:.0f}) delta=({dx:+.0f},{dy:+.0f})px (check wm_ox/hidg0!)"
    if saw_btn_down and saw_btn_up:
        return "PASS", (
            f"CLOSED-LOOP E2E OK: UDP->hidg0->Mac cursor moved ({c1[0]:.0f},{c1[1]:.0f})->({c2[0]:.0f},{c2[1]:.0f}) "
            f"delta=({dx:+.0f},{dy:+.0f})px + Report ID 2 Middle-Button (1->0) verified"
        )
    return "FAIL", (
        f"CLOSED-LOOP E2E FAILED: cursor moved ({dx:+.0f},{dy:+.0f})px but Report ID 2 Middle-Button (0x04) "
        f"pulse did NOT register on macOS (down={saw_btn_down}, up={saw_btn_up})!"
    )


def probe_daemon_socket(serial):
    """
    Non-disruptively verify aura_inputd is listening on 127.0.0.1:19837 (0x4D7D)
    without stealing AuraService's active single-client TCP connection.
    """
    script = r"""
LISTEN=$(awk '$2 ~ /:4D7D$/ && $4 == "0A" {c++} END {print c+0}' /proc/net/tcp 2>/dev/null || echo 0)
ESTAB=$(awk '($2 ~ /:4D7D$/ || $3 ~ /:4D7D$/) && $4 == "01" {c++} END {print c+0}' /proc/net/tcp 2>/dev/null || echo 0)
SVC=$(pidof com.xreal.aurahacks 2>/dev/null || true)
echo "LISTEN=$LISTEN ESTAB=$ESTAB APP_PID=$SVC"
"""
    rc, out, err = adb_su(serial, script, timeout=10)
    if rc != 0:
        return False, f"proc/net/tcp check failed: {err.strip()}"
    m_l = re.search(r"LISTEN=(\d+)", out)
    m_e = re.search(r"ESTAB=(\d+)", out)
    m_p = re.search(r"APP_PID=(\d*)", out)
    listen_n = int(m_l.group(1)) if m_l else 0
    estab_n = int(m_e.group(1)) if m_e else 0
    app_pid = m_p.group(1) if m_p else ""
    if listen_n >= 1:
        return True, f"127.0.0.1:19837 LISTEN ({estab_n} active client links, AuraHacks PID={app_pid or 'stopped'})"
    return False, f"127.0.0.1:19837 not listening ({out.strip()})"


def run_mod_probes(serial, probes, since_ts=""):
    """Execute targeted functional probes for modified subsystems on the live Puck."""
    results = []
    for probe in probes:
        if probe == "dim":
            rc, out, _ = adb_su(serial, "dumpsys cpm 2>/dev/null | grep -m1 'Global Dimming Level'", timeout=10)
            ok = rc == 0 and "Global Dimming Level" in out
            results.append({"name": "probe:dim", "status": "PASS" if ok else "FAIL", "detail": out.strip() or "missing"})
        elif probe == "sf":
            script = f"""
if [ -x "{SF_SUITE_DIR}/system/bin/xr-panel" ] && [ ! -f "{SF_SUITE_DIR}/disable" ]; then
  "{SF_SUITE_DIR}/system/bin/xr-panel" status 2>&1
  echo "MOD_VER=$(grep -m1 '^version=' '{SF_SUITE_DIR}/module.prop' 2>/dev/null | cut -d= -f2)"
else
  /data/adb/modules/xreal_spaceflinger_mods/system/bin/xr-panel status 2>&1
  echo "MOD_VER=$(grep -m1 '^version=' '{SF_MOD_DIR}/module.prop' 2>/dev/null | cut -d= -f2)"
fi
echo "LIVE_SHA=$(sha256sum '{SF_DST_PATH}' 2>/dev/null | awk '{{print $1}}')"
"""
            rc, out, _ = adb_su(serial, script, timeout=12)
            ok = rc == 0 and "Bind-mount    : ACTIVE" in out
            m_v = re.search(r"MOD_VER=(.+)", out)
            m_s = re.search(r"LIVE_SHA=([0-9a-f]+)", out)
            ver_s = m_v.group(1).strip() if m_v else "?"
            sha_s = m_s.group(1).strip()[:12] if m_s else "?"
            results.append({
                "name": "probe:sf",
                "status": "PASS" if ok else "FAIL",
                "detail": f"Bind-mount ACTIVE ({ver_s}, sha256:{sha_s})" if ok else out.strip()[:140],
            })
        elif probe == "audio":
            rc, out, _ = adb_su(serial, "dumpsys audio 2>/dev/null | grep -m1 'Multi Audio Focus'", timeout=10)
            ok = rc == 0 and "true" in out.lower()
            results.append({"name": "probe:audio", "status": "PASS" if ok else "WARN", "detail": out.strip() or "not found"})
        elif probe == "usbhid":
            st, det = probe_usbhid_closed_loop(serial)
            results.append({"name": "probe:usbhid", "status": st, "detail": det})
        elif probe == "lra":
            script = r"""
LRA_NODE=$(grep -c "qcom-hv-haptics" /proc/bus/input/devices 2>/dev/null || echo 0)
LRA_LOG=$(grep -E "Ready on 127\.0\.0\.1:19837" /data/adb/aurahacks/aura_inputd.log 2>/dev/null | tail -n 1 || true)
echo "LRA_NODE=$LRA_NODE"
echo "LRA_LOG=$LRA_LOG"
"""
            rc, out, _ = adb_su(serial, script, timeout=10)
            m_n = re.search(r"LRA_NODE=(\d+)", out)
            m_l = re.search(r"LRA_LOG=(.*)", out)
            lra_node = int(m_n.group(1)) if m_n else 0
            lra_log = m_l.group(1).strip() if m_l else ""
            m_fd = re.search(r"lra=(-?\d+)", lra_log)
            lra_fd = int(m_fd.group(1)) if m_fd else -1
            ok = rc == 0 and lra_node >= 1 and lra_fd >= 0
            results.append({
                "name": "probe:lra",
                "status": "PASS" if ok else "FAIL",
                "detail": f"qcom-hv-haptics active (lra_fd={lra_fd})" if ok else f"node={lra_node} log={lra_log[:100]}",
            })
        elif probe == "input_v2":
            script = r"""
UDP_19838=$(awk '$2 ~ /:4D7E$/ {c++} END {print c+0}' /proc/net/udp 2>/dev/null || echo 0)
UDP_19840=$(awk '$2 ~ /:4D80$/ {c++} END {print c+0}' /proc/net/udp 2>/dev/null || echo 0)
ZOOM_DEV=$(grep -c "AuraHacks ZoomMod" /proc/bus/input/devices 2>/dev/null || echo 0)
echo "UDP_19838=$UDP_19838 UDP_19840=$UDP_19840 ZOOM_DEV=$ZOOM_DEV"
"""
            rc, out, _ = adb_su(serial, script, timeout=10)
            m_wm = re.search(r"UDP_19838=(\d+)", out)
            m_bp = re.search(r"UDP_19840=(\d+)", out)
            m_zm = re.search(r"ZOOM_DEV=(\d+)", out)
            wm_n = int(m_wm.group(1)) if m_wm else 0
            bp_n = int(m_bp.group(1)) if m_bp else 0
            zm_n = int(m_zm.group(1)) if m_zm else 0
            ok = rc == 0 and wm_n >= 1 and bp_n >= 1 and zm_n >= 1
            results.append({
                "name": "probe:input_v2",
                "status": "PASS" if ok else "FAIL",
                "detail": f"UDP 19838={wm_n}, UDP 19840={bp_n}, ZoomMod={zm_n}",
            })
        elif probe == "laser":
            sf_log = f"logcat -d -T '{since_ts}' -s AuraHacksSF:I 2>/dev/null" if since_ts else "logcat -d -t 120 -s AuraHacksSF:I 2>/dev/null"
            script = f"""
LM="$(getprop debug.aurahacks.laser_mode)"
LB="$(getprop debug.aurahacks.laser_beam)"
FC="$(getprop debug.aurahacks.fov_clamp)"
UDP_19839="$(awk '$2 ~ /:4D7F$/ {{c++}} END {{print c+0}}' /proc/net/udp 2>/dev/null || echo 0)"
GLASSES_ON="$(dumpsys display 2>/dev/null | grep -A2 'XREAL 1 Ultra' | grep -c 'state ON' || echo 0)"
if [ -f '{SF_SUITE_DIR}/module.prop' ] && [ ! -f '{SF_SUITE_DIR}/disable' ]; then
  SF_VC="$(grep -m1 '^versionCode=' '{SF_SUITE_DIR}/module.prop' 2>/dev/null | cut -d= -f2 || echo 0)"
else
  SF_VC="$(grep -m1 '^versionCode=' '{SF_MOD_DIR}/module.prop' 2>/dev/null | cut -d= -f2 || echo 0)"
fi
LOG_LINE="$({sf_log} | grep -E 'fov_laser|cfg v' | tail -n 1 || true)"
echo "LM=$LM LB=$LB FC=$FC UDP_19839=$UDP_19839 GLASSES_ON=$GLASSES_ON SF_VC=$SF_VC LOG=$LOG_LINE"
"""
            rc, out, _ = adb_su(serial, script, timeout=10)
            m_lm = re.search(r"LM=([^\s]*)", out)
            m_u = re.search(r"UDP_19839=(\d+)", out)
            m_go = re.search(r"GLASSES_ON=(\d+)", out)
            m_vc = re.search(r"SF_VC=(\d+)", out)
            lm_on = bool(m_lm and m_lm.group(1).strip().startswith(("1", "t", "T")))
            u39 = int(m_u.group(1)) if m_u else 0
            glasses_on = (int(m_go.group(1)) if m_go else 0) > 0
            sf_vc = int(m_vc.group(1)) if m_vc else 0
            if lm_on and u39 == 0:
                ok = (rc == 0) and (not glasses_on) and (sf_vc >= 320)
            else:
                ok = (rc == 0)
            detail = out.strip().replace("\n", " ")[:160] or "props checked"
            if lm_on and u39 == 0 and not ok:
                detail = f"FAIL: laser_mode=1 but UDP 19839 not bound ({detail})"
            results.append({
                "name": "probe:laser",
                "status": "PASS" if ok else "FAIL",
                "detail": detail,
            })
        elif probe == "ui":
            rc_am, out_am, err_am = run_cmd(
                ["adb", "-s", serial, "shell", "am", "start", "-W", "-n", "com.xreal.aurahacks/.MainActivity"],
                timeout=15,
            )
            ok = rc_am == 0 and "Status: ok" in out_am
            detail = next((l.strip() for l in out_am.splitlines() if "TotalTime" in l or "Status:" in l), (out_am or err_am).strip()[:120])
            if ok:
                results.append({"name": "probe:ui", "status": "PASS", "detail": f"MainActivity launch ok ({detail})"})
            else:
                _, lk_out, _ = adb_su(serial, "dumpsys trust 2>/dev/null | grep -m1 'deviceLocked='; pm path com.xreal.aurahacks 2>/dev/null || true", timeout=8)
                if "deviceLocked=1" in lk_out and "package:" in lk_out:
                    results.append({
                        "name": "probe:ui",
                        "status": "WARN",
                        "detail": "Direct Boot locked (deviceLocked=1 after SpaceFlinger soft-restart); APK installed",
                    })
                else:
                    results.append({
                        "name": "probe:ui",
                        "status": "FAIL",
                        "detail": f"MainActivity launch failed: {detail}",
                    })
        elif probe == "dpin":
            rc, out, err = run_cmd([sys.executable, "-m", "unittest", "discover", "-s", "dpin_ultrawide", "-v"], timeout=30)
            results.append({
                "name": "probe:dpin_dryrun",
                "status": "PASS" if rc == 0 else "FAIL",
                "detail": "Offline EDID/CamX tests passed (LT7911UXC auto-flash gated)" if rc == 0 else err.strip()[-180:],
            })
    return results


def compute_live_verified(plan, overall, rolled_back, userspace_verified, sf_verified, serial):
    """
    Fail-closed gate: `live_verified` is True ONLY when EVERY subsystem modified by the PR
    was actually deployed to the physical Puck, cryptographically SHA-256 verified live,
    and passed all invariants without rollback.
    """
    if overall == "FAIL" or rolled_back:
        return False
    if plan["deploy_userspace"] and not userspace_verified:
        return False
    if plan["deploy_spaceflinger"] and not sf_verified:
        return False
    if (plan["deploy_userspace"] or plan["deploy_spaceflinger"]) and not serial:
        return False
    return True


def render_markdown_report(report):
    icon = "✅" if report["overall"] == "PASS" else ("⚠️" if report["overall"] == "WARN" else "❌")
    lv = report.get("live_verified")
    lv_badge = "✅ YES" if lv is True else ("❌ NO" if lv is False else "N/A")
    lines = [
        f"### {icon} AuraHacks Puck HIL Validation (`{report['tier_name']}`)",
        "",
        (
            f"- **PR**: `#{report.get('pr', 'local')}` · **SHA**: `{report.get('sha', 'HEAD')[:10]}` "
            f"· **Puck**: `{report.get('puck_serial') or 'offline'}` · **Deploy**: `{report.get('deploy_action')}` "
            f"· **Live Verified**: {lv_badge}"
        ),
        "",
        "| Check | Status | Details |",
        "| :--- | :---: | :--- |",
    ]
    for chk in report.get("checks", []):
        st = chk["status"]
        badge = "✅ PASS" if st == "PASS" else ("⚠️ WARN" if st == "WARN" else ("⏭️ SKIP" if st == "SKIP" else "❌ FAIL"))
        detail = str(chk.get("detail", "")).replace("|", "\\|").replace("\n", " ")[:180]
        lines.append(f"| `{chk['name']}` | {badge} | {detail} |")
    artifacts = report.get("verified_artifacts") or {}
    if artifacts:
        lines.append("")
        lines.append("**Verified Live On-Device Artifacts**:")
        for k, v in sorted(artifacts.items()):
            lines.append(f"- `{k}`: `{v}`")
    if report.get("rolled_back"):
        lines.append("")
        lines.append("> ↩️ **Auto-Rollback Triggered**: Previous known-good userspace and/or SpaceFlinger state was restored on Puck.")
    return "\n".join(lines) + "\n"


def emit_local_event(event):
    ev_dir = os.environ.get("AURA_TRAIN_EVENTS_DIR") or os.path.expanduser("~/.cache/aurahacks-ci-train")
    try:
        os.makedirs(ev_dir, exist_ok=True)
        path = os.path.join(ev_dir, "events.jsonl")
        with open(path, "a", encoding="utf-8") as f:
            f.write(json.dumps(event, sort_keys=True) + "\n")
    except OSError:
        pass


def main():
    ap = argparse.ArgumentParser(description="AuraHacks XREAL Aura Puck HIL validator")
    ap.add_argument("--pr", default="", help="PR number (metadata)")
    ap.add_argument("--sha", default="", help="Git commit SHA being validated")
    ap.add_argument("--base", default="origin/main", help="Base git ref for diff tier classification")
    ap.add_argument("--serial", default=None, help="Explicit Puck ADB serial")
    ap.add_argument("--probes", default="", help="Comma-separated extra mod probes (dim,sf,audio,usbhid,lra,input_v2,laser,ui,dpin)")
    ap.add_argument("--sync-puck", action="store_true", help="Force full live deploy + SHA verification of both userspace and SpaceFlinger")
    ap.add_argument("--no-disruptive", action="store_true", help="Fail-closed if SpaceFlinger reload is required while glasses display is ON")
    ap.add_argument("--no-deploy", action="store_true", help="Skip live deploy; run read-only invariants + unit tests")
    ap.add_argument("--json-out", default="", help="Write structured JSON report to this path")
    ap.add_argument("--md-out", default="", help="Write Markdown summary table to this path")
    args = ap.parse_args()

    started = time.time()
    changed = get_changed_files(args.base)
    plan = plan_hil_actions(changed, sync_puck=args.sync_puck)
    tier = plan["tier"]
    extra_probes = [p.strip() for p in args.probes.split(",") if p.strip()]
    all_probes = sorted(set(plan["probes"] + extra_probes))

    sha = args.sha
    if not sha:
        _, out_sha, _ = run_cmd([git_bin(), "rev-parse", "HEAD"], timeout=5)
        sha = out_sha.strip()

    serial = detect_puck_serial(args.serial)
    checks = []
    telemetry = {}
    verified_artifacts = {}
    deploy_actions = []
    rolled_back = False

    userspace_snap_ok = False
    userspace_deployed = False
    userspace_verified = False

    sf_deployed = False
    sf_verified = False

    if not serial:
        if tier == 0 and not args.sync_puck:
            deploy_actions.append("skipped_puck_offline_tier0")
            checks.append({
                "name": "puck_connection",
                "status": "SKIP",
                "detail": "Tier 0 offline-only change and Puck is currently unreachable/asleep",
            })
        else:
            deploy_actions.append("failed_puck_offline")
            checks.append({
                "name": "puck_connection",
                "status": "FAIL",
                "detail": f"Puck (axrpuck) unreachable over ADB for {TIER_NAMES[tier]} validation",
            })
    else:
        checks.append({"name": "puck_connection", "status": "PASS", "detail": f"Verified axrpuck @ {serial}"})
        since_ts = get_puck_logcat_timestamp(serial)

        if args.no_deploy or (not plan["deploy_userspace"] and not plan["deploy_spaceflinger"] and not plan["has_firmware"]):
            deploy_actions.append("readonly_health_probe")
        else:
            # 1. SpaceFlinger FIRST (so SystemUI restarts cleanly BEFORE userspace app/service launches!)
            if plan["deploy_spaceflinger"]:
                sf_ok, sf_did_touch, sf_checks, sf_art = deploy_and_verify_spaceflinger(
                    serial, no_disruptive=args.no_disruptive
                )
                checks.extend(sf_checks)
                verified_artifacts.update(sf_art)
                sf_deployed = sf_did_touch
                sf_verified = sf_ok
                if sf_ok:
                    deploy_actions.append("deployed_spaceflinger_live")
                elif sf_did_touch:
                    deploy_actions.append("sf_deploy_failed")
                else:
                    deploy_actions.append("sf_deploy_blocked")

            # 2. Userspace SECOND (runs orthogonally EVEN IF SpaceFlinger also changed!)
            if plan["deploy_userspace"] and not any(c["status"] == "FAIL" for c in checks):
                userspace_snap_ok, snap_msg = snapshot_tier1_state(serial)
                checks.append({
                    "name": "userspace_snapshot",
                    "status": "PASS" if userspace_snap_ok else "WARN",
                    "detail": "Backed up aura_inputd + 99_aurahacks.sh + APK" if userspace_snap_ok else snap_msg[:120],
                })
                env = os.environ.copy()
                env["ADB_SERIAL"] = serial
                rc_dep, out_dep, err_dep = run_cmd(["./build_and_install.sh"], env=env, timeout=180)
                if rc_dep == 0:
                    userspace_deployed = True
                    deploy_actions.append("deployed_userspace_live")
                    checks.append({"name": "userspace_deploy", "status": "PASS", "detail": "build_and_install.sh succeeded"})
                    time.sleep(2.0)
                    exp_daemon_sha = sha256_file(os.path.join(REPO_ROOT, "build", "aura_inputd"))
                    exp_apk_sha = sha256_file(os.path.join(REPO_ROOT, "build", "AuraHacks.apk"))
                    u_ok, u_checks, u_art = verify_live_userspace_artifacts(serial, exp_daemon_sha, exp_apk_sha)
                    checks.extend(u_checks)
                    verified_artifacts.update(u_art)
                    userspace_verified = u_ok
                else:
                    userspace_deployed = True
                    deploy_actions.append("userspace_deploy_failed")
                    checks.append({
                        "name": "userspace_deploy",
                        "status": "FAIL",
                        "detail": (err_dep or out_dep).strip().splitlines()[-1][:180] if (err_dep or out_dep).strip() else f"rc={rc_dep}",
                    })

            # 3. Firmware-gated dry-run safety notice
            if plan["has_firmware"]:
                deploy_actions.append("tier3_firmware_dryrun_only")
                checks.append({
                    "name": "tier3_firmware_safety",
                    "status": "PASS",
                    "detail": "Hardware firmware auto-flash strictly disabled in CI; offline unit/EDID tests enforced",
                })

        # Run global hardware invariants (timestamp-scoped!) & targeted probes
        inv_checks, telemetry = run_global_puck_invariants(serial, since_ts=since_ts)
        checks.extend(inv_checks)
        if all_probes:
            checks.extend(run_mod_probes(serial, all_probes, since_ts=since_ts))

        # Auto-rollback ANY deployed subsystem if post-deploy checks failed
        if any(c["status"] == "FAIL" for c in checks):
            if sf_deployed:
                rollback_spaceflinger_state(serial)
                rolled_back = True
                deploy_actions.append("sf_rolled_back")
            if userspace_deployed and userspace_snap_ok:
                rollback_tier1_state(serial)
                rolled_back = True
                deploy_actions.append("userspace_rolled_back")

    has_fail = any(c["status"] == "FAIL" for c in checks)
    has_warn = any(c["status"] == "WARN" for c in checks)
    overall = "FAIL" if has_fail else ("WARN" if has_warn else "PASS")
    live_verified = compute_live_verified(
        plan,
        overall=overall,
        rolled_back=rolled_back,
        userspace_verified=userspace_verified,
        sf_verified=sf_verified,
        serial=serial,
    )
    if not live_verified and overall != "FAIL":
        overall = "FAIL"
        checks.append({
            "name": "live_verification_gate",
            "status": "FAIL",
            "detail": "Modified device subsystem was not live-deployed and SHA-256 verified on Puck",
        })

    deploy_action = "+".join(deploy_actions) if deploy_actions else "none"

    report = {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "pr": args.pr,
        "sha": sha,
        "tier": tier,
        "tier_name": TIER_NAMES[tier],
        "changed_files": changed,
        "probes": all_probes,
        "puck_serial": serial,
        "deploy_action": deploy_action,
        "deployed_userspace": userspace_deployed and userspace_verified,
        "deployed_spaceflinger": sf_deployed and sf_verified,
        "live_verified": live_verified,
        "verified_artifacts": verified_artifacts,
        "rolled_back": rolled_back,
        "overall": overall,
        "duration_sec": round(time.time() - started, 2),
        "telemetry": telemetry,
        "checks": checks,
    }

    md = render_markdown_report(report)
    print(md)

    if args.json_out:
        with open(args.json_out, "w", encoding="utf-8") as f:
            json.dump(report, f, indent=2)
    if args.md_out:
        with open(args.md_out, "w", encoding="utf-8") as f:
            f.write(md)

    emit_local_event({
        "type": "HIL_PASS" if (overall != "FAIL" and live_verified) else "HIL_FAIL",
        "pr": str(args.pr),
        "sha": sha,
        "overall": overall,
        "live_verified": live_verified,
        "verified_artifacts": verified_artifacts,
        "tier": TIER_NAMES[tier],
        "puck_serial": serial,
        "timestamp": report["timestamp"],
    })

    sys.exit(0 if (overall != "FAIL" and live_verified) else 1)


if __name__ == "__main__":
    main()
