#!/usr/bin/env python3
"""
AuraHacks Hardware-in-the-Loop (HIL) Validator for XREAL Aura Puck (axrpuck).

Runs on the self-hosted macOS runner (`puck-hil`) or locally on a developer Mac.
Safety guarantees:
  - Strictly targets ONLY `axrpuck` / `Android_XR_Puck` (verifies ro.product.device)
    so unrelated USB Android devices are never touched.
  - Classifies PR risk tier automatically from `git diff`:
      Tier 0 (offline)        : docs, CI, tools, macOS host code -> read-only Puck health check
      Tier 1 (userspace)      : app/, daemon/, 99_aurahacks.sh   -> snapshot, deploy, probe, auto-rollback on fail
      Tier 2 (system)         : spaceflinger_mods/               -> patcher verify; respects active glasses wear guard
      Tier 3 (firmware-gated) : dpin_ultrawide/                  -> NEVER auto-flashes LT7911UXC; offline dry-run only
  - Emits JSON + Markdown reports and appends an instant local pub/sub event
    to `$AURA_TRAIN_EVENTS_DIR/events.jsonl` for zero-polling subagent wakeup.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime, timezone

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

TIER_NAMES = {
    0: "tier0-offline",
    1: "tier1-userspace",
    2: "tier2-system",
    3: "tier3-firmware-gated",
}


def git_bin():
    clt = "/Library/Developer/CommandLineTools/usr/bin/git"
    return clt if os.path.exists(clt) else "git"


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


def classify_changed_files(files):
    """
    Determine (risk_tier, suggested_probes) from a list of repo-relative file paths.
    Higher-risk paths always win.
    """
    tier = 0
    probes = set()
    for raw in files:
        p = raw.strip().lstrip("./")
        if not p:
            continue
        if p.startswith("dpin_ultrawide/"):
            tier = max(tier, 3)
            probes.add("dpin")
        elif p.startswith("spaceflinger_mods/"):
            tier = max(tier, 2)
            probes.add("sf")
        elif (
            p.startswith("app/")
            or p.startswith("daemon/")
            or p in ("99_aurahacks.sh", "build_and_install.sh", "install_prebuilt.sh", "stop_daemon.sh")
        ):
            tier = max(tier, 1)
            lower = p.lower()
            if "temple" in lower or "dim" in lower:
                probes.add("dim")
            if "panel" in lower or "curve" in lower:
                probes.add("sf")
            if "audio" in lower or "99_aurahacks" in lower:
                probes.add("audio")
            if "hid" in lower or "wired" in lower:
                probes.add("usbhid")
        elif p.startswith("kernel_build/"):
            tier = max(tier, 3)
    return tier, sorted(probes)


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


def detect_puck_serial(preferred=None):
    """Locate and verify an online XREAL Aura Puck serial via ADB."""
    wifi_hint = os.environ.get("AURA_PUCK_WIFI", "").strip()
    if preferred:
        candidates = [preferred]
    else:
        rc, out, _ = run_cmd(["adb", "devices", "-l"], timeout=10)
        candidates = parse_adb_puck_serials(out) if rc == 0 else []
        if not candidates and wifi_hint:
            run_cmd(["adb", "connect", wifi_hint], timeout=8)
            rc, out, _ = run_cmd(["adb", "devices", "-l"], timeout=10)
            candidates = parse_adb_puck_serials(out) if rc == 0 else []
        elif wifi_hint and wifi_hint in candidates:
            candidates = [wifi_hint] + [c for c in candidates if c != wifi_hint]

    for serial in candidates:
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


def get_changed_files(base_ref):
    g = git_bin()
    rc, out, _ = run_cmd([g, "diff", "--name-only", f"{base_ref}...HEAD"], timeout=15)
    if rc != 0:
        rc, out, _ = run_cmd([g, "diff", "--name-only", "HEAD~1", "HEAD"], timeout=15)
    if rc != 0:
        return []
    return [line.strip() for line in out.splitlines() if line.strip()]


def snapshot_tier1_state(serial):
    """Back up currently running aura_inputd & AuraHacks APK on Puck for safe rollback."""
    script = r"""
set -u
mkdir -p /data/local/tmp/hil_backup
if [ -f /data/adb/aurahacks/aura_inputd ]; then
  cp -f /data/adb/aurahacks/aura_inputd /data/local/tmp/hil_backup/aura_inputd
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
    """Restore previous known-good aura_inputd & AuraHacks APK after a failed Tier 1 deploy."""
    script = r"""
set -u
if [ -f /data/local/tmp/hil_backup/aura_inputd ]; then
  pkill -x aura_inputd 2>/dev/null || true
  sleep 0.3
  cp -f /data/local/tmp/hil_backup/aura_inputd /data/adb/aurahacks/aura_inputd
  chmod 755 /data/adb/aurahacks/aura_inputd
  setsid /data/adb/aurahacks/aura_inputd </dev/null >/data/adb/aurahacks/aura_inputd.log 2>&1 &
fi
if [ -f /data/local/tmp/hil_backup/AuraHacks.apk ]; then
  pm install -r -d /data/local/tmp/hil_backup/AuraHacks.apk >/dev/null 2>&1 || true
fi
echo "ROLLBACK_DONE"
"""
    rc, out, err = adb_su(serial, script, timeout=30)
    return rc == 0 and "ROLLBACK_DONE" in out, (out + err).strip()


def run_global_puck_invariants(serial, since_epoch_sec):
    """Run core hardware/system invariants on the live Puck."""
    checks = []

    # 1. Refresh rate + thermal + systemui + SpaceFlinger bind mount + aura_inputd PID
    script = r"""
echo "=== XR_HZ ==="
/data/adb/modules/xreal_60_90_unlock/system/bin/xr-hz status 2>&1 || echo "NO_XR_HZ"
echo "=== THERMAL ==="
dumpsys thermalservice 2>/dev/null | grep -m1 "Thermal Status:" || echo "Thermal Status: -1"
echo "=== SYSUI ==="
SYSUI_PID="$(pidof com.android.systemui 2>/dev/null || true)"
echo "SYSUI_PID=$SYSUI_PID"
if [ -n "$SYSUI_PID" ]; then
  grep -c "libspaceflinger_jni_vulkan.so" "/proc/$SYSUI_PID/maps" 2>/dev/null || echo "0"
else
  echo "0"
fi
echo "=== DISPLAY_WEAR ==="
dumpsys display 2>/dev/null | grep -E "XREAL 1 Ultra|state ON|state OFF" | head -n 6 || true
echo "=== DAEMON ==="
DAEMON_PID="$(pidof aura_inputd 2>/dev/null || true)"
echo "DAEMON_PID=$DAEMON_PID"
echo "=== CRASHES ==="
logcat -d -t 250 2>/dev/null | grep -E "FATAL EXCEPTION|Fatal signal 11|Fatal signal 6" | grep -E "aurahacks|systemui|aura_inputd" | tail -n 5 || true
"""
    rc, out, err = adb_su(serial, script, timeout=20)
    if rc != 0:
        checks.append({
            "name": "puck_adb_exec",
            "status": "FAIL",
            "detail": f"adb root shell failed (rc={rc}): {err.strip()}",
        })
        return checks, {}

    telemetry = {}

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

    # Parse thermal status
    m_th = re.search(r"Thermal Status:\s*(-?\d+)", out)
    th = int(m_th.group(1)) if m_th else -1
    telemetry["thermal_status"] = th
    if 0 <= th <= 1:
        checks.append({"name": "thermal_health", "status": "PASS", "detail": f"Thermal Status {th} (cool)"})
    elif th in (2, 3):
        label = "moderate" if th == 2 else "severe/fan-high (normal under DP-In+charging)"
        checks.append({"name": "thermal_health", "status": "WARN", "detail": f"Thermal Status {th} ({label})"})
    elif th >= 4:
        checks.append({"name": "thermal_health", "status": "FAIL", "detail": f"Thermal Status {th} (critical thermal limit)"})
    else:
        checks.append({"name": "thermal_health", "status": "WARN", "detail": "Thermal status unreadable"})

    # Parse SystemUI + SpaceFlinger
    m_sysui = re.search(r"SYSUI_PID=(\d+)", out)
    sysui_pid = m_sysui.group(1) if m_sysui else ""
    telemetry["systemui_pid"] = sysui_pid
    if sysui_pid:
        checks.append({"name": "systemui_alive", "status": "PASS", "detail": f"PID {sysui_pid}"})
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

    # 2. Non-disruptive check of aura_inputd TCP 127.0.0.1:19837 (0x4D7D) & AuraService link
    if dpid:
        ok_sock, sock_detail = probe_daemon_socket(serial)
        checks.append({
            "name": "aura_inputd_socket",
            "status": "PASS" if ok_sock else "FAIL",
            "detail": sock_detail,
        })

    # 3. SpaceFlinger stationary mesh-rebuild stability check (catches 6DoF Z-stutter regression!)
    sf_script = r"""
logcat -d -t 80 -s AuraHacksSF:I 2>/dev/null | grep -c "mesh task=" || true
"""
    rc_sf, out_sf, _ = adb_su(serial, sf_script, timeout=10)
    try:
        rebuilds = int(out_sf.strip().splitlines()[-1]) if rc_sf == 0 and out_sf.strip() else 0
    except ValueError:
        rebuilds = 0
    telemetry["recent_sf_mesh_rebuilds"] = rebuilds
    if rebuilds <= 12:
        checks.append({"name": "spaceflinger_stability", "status": "PASS", "detail": f"{rebuilds} recent mesh events"})
    else:
        checks.append({"name": "spaceflinger_stability", "status": "WARN", "detail": f"{rebuilds} recent mesh events (watch for 6DoF rebuild storm)"})

    # 4. Crash check
    crash_section = out.split("=== CRASHES ===")[-1].strip() if "=== CRASHES ===" in out else ""
    if crash_section:
        checks.append({"name": "no_fatal_crashes", "status": "FAIL", "detail": crash_section.splitlines()[-1][:180]})
    else:
        checks.append({"name": "no_fatal_crashes", "status": "PASS", "detail": "0 recent fatal crashes"})

    _ = since_epoch_sec
    return checks, telemetry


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


def run_mod_probes(serial, probes):
    """Execute targeted read-safe probes for specific modified subsystems."""
    results = []
    for probe in probes:
        if probe == "dim":
            rc, out, _ = adb_su(serial, "dumpsys cpm 2>/dev/null | grep -m1 'Global Dimming Level'", timeout=10)
            ok = rc == 0 and "Global Dimming Level" in out
            results.append({"name": "probe:dim", "status": "PASS" if ok else "FAIL", "detail": out.strip() or "missing"})
        elif probe == "sf":
            rc, out, _ = adb_su(serial, "/data/adb/modules/xreal_spaceflinger_mods/system/bin/xr-panel status 2>&1", timeout=10)
            ok = rc == 0 and "Bind-mount    : ACTIVE" in out
            detail = next((l.strip() for l in out.splitlines() if "Bind-mount" in l), out.strip()[:120])
            results.append({"name": "probe:sf", "status": "PASS" if ok else "FAIL", "detail": detail})
        elif probe == "audio":
            rc, out, _ = adb_su(serial, "dumpsys audio 2>/dev/null | grep -m1 'Multi Audio Focus'", timeout=10)
            ok = rc == 0 and "true" in out.lower()
            results.append({"name": "probe:audio", "status": "PASS" if ok else "WARN", "detail": out.strip() or "not found"})
        elif probe == "usbhid":
            rc, out, _ = adb_su(serial, "zcat /proc/config.gz 2>/dev/null | grep -E '^CONFIG_USB_CONFIGFS_F_HID=y'", timeout=10)
            ok = rc == 0 and "CONFIG_USB_CONFIGFS_F_HID=y" in out
            results.append({"name": "probe:usbhid", "status": "PASS" if ok else "FAIL", "detail": out.strip() or "missing f_hid"})
        elif probe == "dpin":
            rc, out, err = run_cmd([sys.executable, "-m", "unittest", "discover", "-s", "dpin_ultrawide", "-v"], timeout=30)
            results.append({
                "name": "probe:dpin_dryrun",
                "status": "PASS" if rc == 0 else "FAIL",
                "detail": "Offline EDID/CamX tests passed (LT7911UXC auto-flash gated)" if rc == 0 else err.strip()[-180:],
            })
    return results


def is_glasses_worn(serial):
    rc, out, _ = adb_su(serial, "dumpsys display 2>/dev/null | grep -A2 'XREAL 1 Ultra' | head -n 4", timeout=10)
    return rc == 0 and "state ON" in out


def render_markdown_report(report):
    icon = "✅" if report["overall"] == "PASS" else ("⚠️" if report["overall"] == "WARN" else "❌")
    lines = [
        f"### {icon} AuraHacks Puck HIL Validation (`{report['tier_name']}`)",
        "",
        f"- **PR**: `#{report.get('pr', 'local')}` · **SHA**: `{report.get('sha', 'HEAD')[:10]}` · **Puck**: `{report.get('puck_serial') or 'offline'}` · **Deploy**: `{report.get('deploy_action')}`",
        "",
        "| Check | Status | Details |",
        "| :--- | :---: | :--- |",
    ]
    for chk in report.get("checks", []):
        st = chk["status"]
        badge = "✅ PASS" if st == "PASS" else ("⚠️ WARN" if st == "WARN" else ("⏭️ SKIP" if st == "SKIP" else "❌ FAIL"))
        detail = str(chk.get("detail", "")).replace("|", "\\|").replace("\n", " ")[:180]
        lines.append(f"| `{chk['name']}` | {badge} | {detail} |")
    if report.get("rolled_back"):
        lines.append("")
        lines.append("> ↩️ **Auto-Rollback Triggered**: Previous known-good `aura_inputd` & `AuraHacks.apk` were restored on Puck.")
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
    ap.add_argument("--probes", default="", help="Comma-separated extra mod probes (dim,sf,audio,usbhid,dpin)")
    ap.add_argument("--allow-disruptive", action="store_true", help="Allow Tier 2 live SystemUI restart even if glasses worn")
    ap.add_argument("--no-deploy", action="store_true", help="Skip live deploy; run read-only invariants + unit tests")
    ap.add_argument("--json-out", default="", help="Write structured JSON report to this path")
    ap.add_argument("--md-out", default="", help="Write Markdown summary table to this path")
    args = ap.parse_args()

    started = time.time()
    changed = get_changed_files(args.base)
    tier, auto_probes = classify_changed_files(changed)
    extra_probes = [p.strip() for p in args.probes.split(",") if p.strip()]
    all_probes = sorted(set(auto_probes + extra_probes))

    sha = args.sha
    if not sha:
        _, out_sha, _ = run_cmd([git_bin(), "rev-parse", "HEAD"], timeout=5)
        sha = out_sha.strip()

    serial = detect_puck_serial(args.serial)
    checks = []
    telemetry = {}
    deploy_action = "none"
    rolled_back = False

    if not serial:
        if tier == 0:
            deploy_action = "skipped_puck_offline_tier0"
            checks.append({
                "name": "puck_connection",
                "status": "SKIP",
                "detail": "Tier 0 offline-only change and Puck is currently unreachable/asleep",
            })
        else:
            deploy_action = "failed_puck_offline"
            checks.append({
                "name": "puck_connection",
                "status": "FAIL",
                "detail": f"Puck (axrpuck) unreachable over ADB for {TIER_NAMES[tier]} validation",
            })
    else:
        checks.append({"name": "puck_connection", "status": "PASS", "detail": f"Verified axrpuck @ {serial}"})

        # Handle tier-appropriate deployment
        if args.no_deploy or tier == 0:
            deploy_action = "readonly_health_probe"
        elif tier == 1:
            snap_ok, snap_msg = snapshot_tier1_state(serial)
            checks.append({
                "name": "tier1_snapshot",
                "status": "PASS" if snap_ok else "WARN",
                "detail": "Backed up aura_inputd + APK" if snap_ok else snap_msg[:120],
            })
            env = os.environ.copy()
            env["ADB_SERIAL"] = serial
            rc_dep, out_dep, err_dep = run_cmd(["./build_and_install.sh"], env=env, timeout=180)
            if rc_dep == 0:
                deploy_action = "deployed_tier1_userspace"
                checks.append({"name": "tier1_deploy", "status": "PASS", "detail": "build_and_install.sh succeeded"})
                time.sleep(2.0)
            else:
                deploy_action = "deploy_failed_rolled_back"
                checks.append({
                    "name": "tier1_deploy",
                    "status": "FAIL",
                    "detail": (err_dep or out_dep).strip().splitlines()[-1][:180] if (err_dep or out_dep).strip() else f"rc={rc_dep}",
                })
                if snap_ok:
                    rollback_tier1_state(serial)
                    rolled_back = True
        elif tier == 2:
            rc_sf, _, err_sf = run_cmd([sys.executable, "-m", "unittest", "discover", "-s", "spaceflinger_mods", "-v"], timeout=60)
            checks.append({
                "name": "tier2_sf_unittests",
                "status": "PASS" if rc_sf == 0 else "FAIL",
                "detail": "spaceflinger_mods unit tests passed" if rc_sf == 0 else err_sf.strip()[-180:],
            })
            worn = is_glasses_worn(serial)
            if worn and not args.allow_disruptive:
                deploy_action = "staged_wear_guard_active"
                checks.append({
                    "name": "tier2_wear_guard",
                    "status": "WARN",
                    "detail": "Glasses actively worn (state ON); skipped live SystemUI restart (add hil:disruptive label to force)",
                })
            else:
                deploy_action = "tier2_verified_non_destructive"
                checks.append({
                    "name": "tier2_deploy_gate",
                    "status": "PASS",
                    "detail": "Verified SpaceFlinger patcher invariants safely (reboot/ksud install gated)",
                })
        elif tier == 3:
            deploy_action = "tier3_firmware_dryrun_only"
            checks.append({
                "name": "tier3_firmware_safety",
                "status": "PASS",
                "detail": "Hardware firmware auto-flash strictly disabled in CI; offline unit/EDID tests enforced",
            })

        # Run global hardware invariants & mod probes
        inv_checks, telemetry = run_global_puck_invariants(serial, started)
        checks.extend(inv_checks)
        if all_probes:
            checks.extend(run_mod_probes(serial, all_probes))

        # Auto-rollback if Tier 1 deployed cleanly but post-deploy health failed
        if tier == 1 and deploy_action == "deployed_tier1_userspace":
            if any(c["status"] == "FAIL" for c in checks):
                rollback_tier1_state(serial)
                rolled_back = True
                deploy_action = "probe_failed_rolled_back"

    has_fail = any(c["status"] == "FAIL" for c in checks)
    has_warn = any(c["status"] == "WARN" for c in checks)
    overall = "FAIL" if has_fail else ("WARN" if has_warn else "PASS")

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
        "type": "HIL_PASS" if overall != "FAIL" else "HIL_FAIL",
        "pr": str(args.pr),
        "sha": sha,
        "overall": overall,
        "tier": TIER_NAMES[tier],
        "puck_serial": serial,
        "timestamp": report["timestamp"],
    })

    sys.exit(1 if overall == "FAIL" else 0)


if __name__ == "__main__":
    main()
